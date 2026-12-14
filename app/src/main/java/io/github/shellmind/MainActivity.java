package io.github.shellmind;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.InputType;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import android.graphics.Insets;
import android.os.Build;
import android.view.WindowInsets;
import java.io.File;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import rikka.shizuku.Shizuku;

/**
 * ShellMind 全景界面：
 * 包含 6 大模块化标签页：
 * 1. 💬 AI 对话（本地秒执行 + 多模型容灾对话 + 撤回 + 插话 + 语音直听 + 附图）
 * 2. 🖥 电脑联动（实时连接状态检测、一键搜寻、6 位配对码、远程遥控与拍板）
 * 3. 🎛 快捷操作（常用系统开关 + 连续语音对话 + 本机 AI 能力 + 内置权限共享）
 * 4. 🗂 能力清单（人话本机能力卡片 + 直接试一下 + 应用配方）
 * 5. 📒 备忘习惯（随手临时备忘 + 长期个人习惯与偏好）
 * 6. 🩺 体检授权（设备准备度卡片 + 电脑授权命令 + 模块开关 + 备份导出）
 */
public class MainActivity extends Activity implements CommandCoordinator.UiSink {

    private static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta";
    private static final String EXO_SPINNER_ITEM = "🖥 用电脑里的 AI";
    private static final int REQ_PICK_IMAGE = 2001;
    private static final int REQ_RECORD_AUDIO = 2002;
    private static final int REQ_POST_NOTIFICATIONS = 2003;
    private static final int REQ_CAPTURE_CAMERA = 2004;
    private static final int CAMERA_MODE_CHAT = 1;
    private static final int CAMERA_MODE_EXO = 2;
    private static final String[] THINK_LEVELS = {"LOW", "HIGH", "XHIGH"};
    private static final String[] TTS_MODES = {
            ConfigManager.TTS_OFF,
            ConfigManager.TTS_HEADSET_ONLY,
            ConfigManager.TTS_VOICE_WAKE_ONLY,
            ConfigManager.TTS_ALWAYS
    };
    private static final String[][] TABS = {
            {"chat", "💬 AI 对话"},
            {"exo", "🖥 电脑联动"},
            {"console", "🎛 快捷操作"},
            {"assets", "🗂 能力清单"},
            {"memory", "📒 备忘习惯"},
            {"doctor", "🩺 体检授权"}
    };

    private static final String[][] ASSET_FILTERS = {
            {"all", "全部"},
            {"self", "应用状态"},
            {"oem", "手机自带 AI"},
            {"portals", "应用直达"},
            {"learned", "已学动作"},
            {"recipes", "🧩 应用配方"}
    };

    private LinearLayout rootContainer, topBar, tabBar, mainSplitContainer, chatPane, harnessSessionBar, bottomBar, layoutMessages, layoutTabPanel;
    private LinearLayout bgProgressBanner, handoffResumeBanner, realtimeApprovalContainer;
    private TextView tvBgProgressPill, activePendingStatusView, tvBrand;
    private Button btnHandoffContinue;
    private final java.util.Map<String, View> activeApprovalInlineViews = new java.util.LinkedHashMap<>();
    private View accentBar, accentDivider, splitDivider;
    private Spinner spinnerModel;
    private Button btnMode, btnHudToggle, btnLogs, btnSettings, btnSessionList, btnNewSession, btnUndoQuick, btnAttachImage, btnVoiceInput, btnSend;
    private TextView tvSessionTitle;
    private ScrollView scrollView, scrollTabPanel;
    private EditText etInput;

    private WorkspaceLayoutConfig workspaceConfig;
    private ScreenLayoutSpec currentLayoutSpec;
    private String activeSideTab = "console";
    private int systemBarVerticalInsetPx = 0;
    private int lastRootWidthPx = -1;
    private int lastRootHeightPx = -1;
    private boolean suppressNextPanelDropAnim = false;
    private final Runnable viewportRelayoutRunnable = this::recomputeViewportAndApply;

    private static volatile boolean sChatForegroundVisible = false;
    private static volatile boolean sActivityVisible = false;

    public static boolean isChatForegroundVisible() {
        return sChatForegroundVisible;
    }

    public static boolean isActivityVisible() {
        return sActivityVisible;
    }

    private PrivilegeExecutor.Mode currentMode = PrivilegeExecutor.Mode.SHIZUKU;
    private ThemeManager theme;
    private String activeTab = "chat";
    private String activeAssetFilter = "all";
    private final List<String> auditLogs = Collections.synchronizedList(new ArrayList<>());
    private final List<CountDownLatch> pendingLatches = new CopyOnWriteArrayList<>();
    private final List<String> spinnerModelItems = new ArrayList<>();
    private final List<String> spinnerDisplayLabels = new ArrayList<>();
    private volatile String pendingImageJpegB64 = null;
    private volatile boolean pendingSandboxUploadAfterPick = false;
    private volatile Uri pendingCameraUri = null;
    private volatile int pendingCameraMode = 0;
    private volatile boolean startVoiceAfterRecordPerm = false;
    private volatile boolean pendingAutoOpenWirelessPairAfterNotifPerm = false;
    private volatile boolean activityVisible = false;
    private volatile int consecutiveSilentVoiceTimeouts = 0;
    private volatile boolean manualVoiceStop = false;
    private boolean suppressModelSpinnerEvent = false;
    private volatile boolean busy = false;
    private boolean exoManualDrawerExpanded = false;
    private boolean exoDevManualExpanded = false;
    private boolean exoSettingsOpen = false;
    private boolean exoSettingsManualOverride = false;
    private boolean exoAdvancedDrawerOpen = false;
    private volatile String exoDiscoveredTargetUrl = "";
    private volatile AtomicBoolean activePairApprovalCancel = null;
    private volatile AlertDialog activePairApprovalWaitDialog = null;
    private volatile String activeIncomingPairDialogReqId = "";
    private final java.util.concurrent.atomic.AtomicInteger exoProbeGen =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private String exoRemoteInputDraft = "";
    private String exoRoleTargetDraft = "@coordinator";
    private String exoTicketDraft = "";
    private String exoLastDynSummary = "";
    private ExoRemoteClient.ProbeStatus lastExoProbeStatus = null;
    private String lastRenderedSessionId = null;
    private long lastRenderedUpdatedAt = -1L;
    private int lastRenderedMsgCount = -1;
    private int lastRenderedTimelineCount = -1;
    private long lastRenderedLastEventTs = -1L;
    private String lastRenderedStatus = null;
    private String lastTrackedUserPrompt = "";
    private String pendingHandoffResumePrompt = "";
    private String lastFailedPhotoWakePrompt = "";
    private String lastFailedPhotoWakeError = "";
    private String exoDialogueFeedCache = "点击「🔄 刷新对话流」拉取电脑端角色协作消息…";

    private final Shizuku.OnBinderReceivedListener binderReceivedListener = () -> {
        PrivilegeExecutor.ensureUserServiceAsync();
        runOnUiThread(this::updateModeButton);
    };

    private final Shizuku.OnBinderDeadListener binderDeadListener = () -> runOnUiThread(this::updateModeButton);

    private final Shizuku.OnRequestPermissionResultListener permResultListener = (requestCode, grantResult) -> {
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            PrivilegeExecutor.ensureUserServiceAsync();
            currentMode = PrivilegeExecutor.Mode.SHIZUKU;
        }
        runOnUiThread(this::updateModeButton);
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);

        PrivilegeExecutor.init(this);
        CommandCoordinator.attachSink(this);
        new Thread(() -> DeviceAssetCard.ensureLoaded(getApplicationContext())).start();

        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener);
            Shizuku.addBinderDeadListener(binderDeadListener);
            Shizuku.addRequestPermissionResultListener(permResultListener);
        } catch (Throwable ignored) {}

        rootContainer = findViewById(R.id.rootContainer);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && rootContainer != null) {
            rootContainer.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets sysBars = insets.getInsets(WindowInsets.Type.systemBars());
                systemBarVerticalInsetPx = sysBars.top + sysBars.bottom;
                Insets bars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(bars.left, bars.top, bars.right, bars.bottom);
                return WindowInsets.CONSUMED;
            });
        }
        topBar = findViewById(R.id.topBar);
        tvBrand = findViewById(R.id.tvBrand);
        tabBar = findViewById(R.id.tabBar);
        mainSplitContainer = findViewById(R.id.mainSplitContainer);
        chatPane = findViewById(R.id.chatPane);
        splitDivider = findViewById(R.id.splitDivider);
        scrollTabPanel = findViewById(R.id.scrollTabPanel);
        harnessSessionBar = findViewById(R.id.harnessSessionBar);
        btnSessionList = findViewById(R.id.btnSessionList);
        tvSessionTitle = findViewById(R.id.tvSessionTitle);
        btnNewSession = findViewById(R.id.btnNewSession);
        bottomBar = findViewById(R.id.bottomBar);
        accentBar = findViewById(R.id.accentBar);
        accentDivider = findViewById(R.id.accentDivider);
        spinnerModel = findViewById(R.id.spinnerModel);
        btnMode = findViewById(R.id.btnMode);
        btnHudToggle = findViewById(R.id.btnHudToggle);
        btnLogs = findViewById(R.id.btnLogs);
        btnSettings = findViewById(R.id.btnSettings);
        btnUndoQuick = findViewById(R.id.btnUndoQuick);
        btnAttachImage = findViewById(R.id.btnAttachImage);
        btnVoiceInput = findViewById(R.id.btnVoiceInput);
        btnSend = findViewById(R.id.btnSend);
        scrollView = findViewById(R.id.scrollView);
        layoutMessages = findViewById(R.id.layoutMessages);
        layoutTabPanel = findViewById(R.id.layoutTabPanel);
        etInput = findViewById(R.id.etInput);

        workspaceConfig = WorkspaceLayoutConfig.load(this);
        activeSideTab = resolveValidSideTabId();
        currentLayoutSpec = computeCurrentScreenLayoutSpec();

        if (rootContainer != null) {
            rootContainer.addOnLayoutChangeListener((v, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
                int w = right - left;
                int h = bottom - top;
                if (w <= 0 || h <= 0) return;
                if (w != lastRootWidthPx || h != lastRootHeightPx) {
                    lastRootWidthPx = w;
                    lastRootHeightPx = h;
                    v.removeCallbacks(viewportRelayoutRunnable);
                    v.postDelayed(viewportRelayoutRunnable, 40L);
                }
            });
        }

        setupChatOverlayBanners();

        if (btnSessionList != null) btnSessionList.setOnClickListener(v -> showSessionManagerDialog());
        if (tvSessionTitle != null) tvSessionTitle.setOnClickListener(v -> showSessionManagerDialog());
        if (btnNewSession != null) btnNewSession.setOnClickListener(v -> createAndSwitchNewSession());

        ModelProfileManager.syncPrimaryFromPrefs(this);
        refreshModelSpinner();
        spinnerModel.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            @Override
            public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (suppressModelSpinnerEvent) return;
                if (position < 0 || position >= spinnerModelItems.size()) return;
                String chosen = spinnerModelItems.get(position);
                if (EXO_SPINNER_ITEM.equals(chosen)) {
                    ConfigManager.setExoRouteMode(MainActivity.this, "prefer_exo");
                    toast("已切换为用电脑里的 AI（优先由电脑端回答）");
                    if (isModuleVisible("exo")) renderActiveTabPanel();
                } else if (ModelProfileManager.CUSTOM_SPINNER_ITEM.equals(chosen)) {
                    refreshModelSpinner();
                    showCustomModelSwitcherDialog();
                } else {
                    ModelProfileManager.selectPrimaryModel(MainActivity.this, chosen);
                    ConfigManager.setExoRouteMode(MainActivity.this, "auto");
                    if (ModelProfileManager.getApiKeyForSlot(MainActivity.this, "primary").isEmpty()) {
                        toastLong("提示：手机还没填模型密钥，可点右上角 ⚙ 填写，或直接选「🖥 用电脑里的 AI」连电脑用");
                    }
                    if (isModuleVisible("exo")) renderActiveTabPanel();
                }
            }
            @Override public void onNothingSelected(AdapterView<?> parent) {}
        });

        btnAttachImage.setOnClickListener(v -> openAttachmentMenu());
        if (btnVoiceInput != null) {
            btnVoiceInput.setOnClickListener(v -> handleVoiceButtonClick());
        }

        currentMode = PrivilegeExecutor.detectBestMode();
        applyTheme();
        updateModeButton();
        applyResponsiveLayoutChrome();
        applySplitPaneLayout(false);
        rebuildTabStrip();

        btnMode.setOnClickListener(v -> {
            boolean hasSeed = PrivilegeSeedManager.hasWriteSecureSettings(this);
            boolean shiReady = PrivilegeExecutor.isShizukuGranted();
            if (hasSeed && shiReady) {
                toast("✅ 完整就绪：永久授权与后台副屏均已激活");
            } else {
                switchTab("doctor");
                if (hasSeed) {
                    toastLong("请前往「🎛 快捷操作」或按体检引导激活后台副屏");
                } else {
                    toastLong("请按「🩺 体检授权」页面引导开启系统权限");
                }
            }
        });

        btnHudToggle.setOnClickListener(v -> {
            if (!Settings.canDrawOverlays(this)) {
                openOverlayPermissionSettings();
                return;
            }
            OverlayHudManager.toggleHud(this);
            toast(OverlayHudManager.isShowingAny()
                    ? "正在收起悬浮球" : "已开启悬浮球");
        });

        btnUndoQuick.setOnClickListener(v -> {
            String msg = StateSnapshotManager.undoLast(this);
            switchTab("chat");
            addSystemNote(msg);
        });

        btnLogs.setOnClickListener(v -> showAuditLogs());
        btnSettings.setOnClickListener(v -> showSettingsDialog());
        btnSend.setOnClickListener(v -> submitInputFromWorkbench());

        CommandCoordinator.reloadActiveSessionIntoMemory(this);
        renderActiveHarnessTimeline();
        handleIncomingTabIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        handleIncomingTabIntent(intent);
    }

    private void handleIncomingTabIntent(Intent intent) {
        if (intent != null && intent.hasExtra("tab")) {
            String tab = intent.getStringExtra("tab");
            if ("tab_exo".equals(tab)) {
                tab = "exo";
            }
            if (tab != null && !tab.isEmpty()) {
                switchTab(tab);
            }
        }
        if (intent != null && intent.hasExtra("pairRequestId")) {
            String pairReqId = intent.getStringExtra("pairRequestId");
            if (pairReqId != null && !pairReqId.trim().isEmpty()) {
                MobileCompanionServer.IncomingPairRequest req =
                        MobileCompanionServer.getActivePendingPairRequest(pairReqId.trim());
                if (req != null) {
                    showIncomingPairApprovalDialog(req);
                }
            }
        }
        syncActiveRealtimeApprovalsUi();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        if (rootContainer != null) {
            rootContainer.removeCallbacks(viewportRelayoutRunnable);
            rootContainer.post(viewportRelayoutRunnable);
        } else {
            recomputeViewportAndApply();
        }
    }

    private void updateChatForegroundVisible() {
        sChatForegroundVisible = activityVisible && isChatPaneVisible();
    }

    private boolean isDualPaneActive() {
        return currentLayoutSpec != null && currentLayoutSpec.dualPane;
    }

    private boolean isChatPaneVisible() {
        return isDualPaneActive() || "chat".equals(activeTab);
    }

    private boolean isModulePaneVisible() {
        return isDualPaneActive() || !"chat".equals(activeTab);
    }

    private String getEffectiveModuleTabId() {
        if (isDualPaneActive()) {
            return resolveValidSideTabId();
        }
        return "chat".equals(activeTab) ? "" : activeTab;
    }

    private boolean isModuleVisible(String tabId) {
        if (tabId == null || tabId.isEmpty()) return false;
        String eff = getEffectiveModuleTabId();
        return tabId.equals(eff);
    }

    private String resolveValidSideTabId() {
        if (workspaceConfig == null) {
            workspaceConfig = WorkspaceLayoutConfig.load(this);
        }
        String curMod = WorkspaceLayoutConfig.fromMainTabId(activeSideTab);
        if (curMod != null && workspaceConfig.isModuleVisible(curMod)) {
            return WorkspaceLayoutConfig.toMainTabId(curMod);
        }
        String prefSide = workspaceConfig.getSideModule();
        activeSideTab = WorkspaceLayoutConfig.toMainTabId(prefSide);
        return activeSideTab;
    }

    private ScreenLayoutSpec computeCurrentScreenLayoutSpec() {
        android.util.DisplayMetrics dm = getResources().getDisplayMetrics();
        float density = dm.density > 0f ? dm.density : 1f;
        float fontScale = getResources().getConfiguration().fontScale;
        if (fontScale <= 0.1f) fontScale = 1.0f;

        int wPx = (rootContainer != null && rootContainer.getWidth() > 0)
                ? rootContainer.getWidth()
                : dm.widthPixels;
        View decor = getWindow() != null ? getWindow().getDecorView() : null;
        int hPx;
        if (decor != null && decor.getHeight() > 0) {
            hPx = Math.max(1, decor.getHeight() - systemBarVerticalInsetPx);
        } else if (rootContainer != null && rootContainer.getHeight() > 0) {
            hPx = rootContainer.getHeight();
        } else {
            hPx = dm.heightPixels;
        }

        float measuredCharPx = measureReferenceCharWidthPx(dm, density, fontScale);
        String pref = workspaceConfig != null
                ? workspaceConfig.getDualPanePref()
                : ScreenLayoutSpec.PREF_AUTO;
        return ScreenLayoutSpec.computeFromMetrics(wPx, hPx, density, fontScale, measuredCharPx, pref);
    }

    private float measureReferenceCharWidthPx(android.util.DisplayMetrics dm, float density, float fontScale) {
        try {
            TextPaint paint = new TextPaint();
            paint.setTypeface(Typeface.DEFAULT);
            float textPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14f, dm);
            paint.setTextSize(textPx > 0f ? textPx : 14f * density * fontScale);
            float measured = paint.measureText("汉");
            if (measured > 0.5f) {
                return measured;
            }
        } catch (Throwable ignored) {}
        return 14f * density * fontScale;
    }

    private void recomputeViewportAndApply() {
        if (isFinishing() || isDestroyed()) return;
        ScreenLayoutSpec next = computeCurrentScreenLayoutSpec();
        boolean bucketChanged = !next.equalsBucket(currentLayoutSpec);
        currentLayoutSpec = next;
        updateChatPaneMaxWidthPadding();
        if (!bucketChanged) {
            return;
        }
        applyResponsiveLayoutChrome();
        applySplitPaneLayout(false);
        rebuildTabStrip();
        if (isModulePaneVisible()) {
            renderActiveTabPanel();
        }
    }

    private void applyResponsiveLayoutChrome() {
        boolean compact = currentLayoutSpec != null && currentLayoutSpec.compactTopBar;
        boolean narrow = currentLayoutSpec != null && currentLayoutSpec.narrowWidth;
        if (topBar != null) {
            if (compact) {
                topBar.setPadding(dp(5), dp(3), dp(5), dp(3));
            } else {
                topBar.setPadding(dp(8), dp(6), dp(8), dp(6));
            }
        }
        if (tabBar != null) {
            if (compact) {
                tabBar.setPadding(dp(5), dp(2), dp(5), dp(3));
            } else {
                tabBar.setPadding(dp(8), dp(4), dp(8), dp(6));
            }
        }
        if (btnHudToggle != null) {
            btnHudToggle.setVisibility(compact ? View.GONE : View.VISIBLE);
        }
        if (btnLogs != null) {
            btnLogs.setVisibility(compact ? View.GONE : View.VISIBLE);
        }
        if (tvBrand != null) {
            tvBrand.setVisibility(narrow ? View.GONE : View.VISIBLE);
        }
        updateChatPaneMaxWidthPadding();
    }

    private void updateChatPaneMaxWidthPadding() {
        if (chatPane == null) return;
        if (!isDualPaneActive() && currentLayoutSpec != null && currentLayoutSpec.chatMaxWidthDp > 0) {
            int totalW = (rootContainer != null && rootContainer.getWidth() > 0)
                    ? rootContainer.getWidth()
                    : dp(currentLayoutSpec.widthDp);
            int maxPx = dp(currentLayoutSpec.chatMaxWidthDp);
            int side = Math.max(0, (totalW - maxPx) / 2);
            chatPane.setPadding(side, 0, side, 0);
        } else if (chatPane.getPaddingLeft() != 0 || chatPane.getPaddingRight() != 0) {
            chatPane.setPadding(0, 0, 0, 0);
        }
    }

    private void applySplitPaneLayout(boolean animateModulePane) {
        if (chatPane == null || scrollTabPanel == null) return;
        boolean dual = isDualPaneActive();
        if (dual) {
            activeSideTab = resolveValidSideTabId();
            chatPane.setVisibility(View.VISIBLE);
            chatPane.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, currentLayoutSpec.leftPaneWeight));
            if (splitDivider != null) splitDivider.setVisibility(View.VISIBLE);
            scrollTabPanel.setVisibility(View.VISIBLE);
            scrollTabPanel.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, currentLayoutSpec.rightPaneWeight));
            if (harnessSessionBar != null) harnessSessionBar.setVisibility(View.VISIBLE);
            if (layoutMessages != null) layoutMessages.setVisibility(View.VISIBLE);
            if (bottomBar != null) bottomBar.setVisibility(View.VISIBLE);
            if (layoutTabPanel != null) layoutTabPanel.setVisibility(View.VISIBLE);
            refreshTimelineFromDiskIfStale();
            renderActiveTabPanel();
            if (animateModulePane && !suppressNextPanelDropAnim
                    && workspaceConfig != null && workspaceConfig.isCraneAnimEnabled()) {
                ModuleCraneAnimator.playSwapDrop(layoutTabPanel, false);
            }
        } else {
            if (splitDivider != null) splitDivider.setVisibility(View.GONE);
            if ("chat".equals(activeTab)) {
                chatPane.setVisibility(View.VISIBLE);
                chatPane.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                scrollTabPanel.setVisibility(View.GONE);
                if (harnessSessionBar != null) harnessSessionBar.setVisibility(View.VISIBLE);
                if (layoutMessages != null) layoutMessages.setVisibility(View.VISIBLE);
                if (bottomBar != null) bottomBar.setVisibility(View.VISIBLE);
                refreshTimelineFromDiskIfStale();
            } else {
                chatPane.setVisibility(View.GONE);
                if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
                scrollTabPanel.setVisibility(View.VISIBLE);
                scrollTabPanel.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                if (layoutTabPanel != null) layoutTabPanel.setVisibility(View.VISIBLE);
                renderActiveTabPanel();
                if (animateModulePane && !suppressNextPanelDropAnim
                        && workspaceConfig != null && workspaceConfig.isCraneAnimEnabled()) {
                    ModuleCraneAnimator.playSwapDrop(layoutTabPanel, false);
                }
            }
        }
        updateChatForegroundVisible();
    }

    /**
     * 供 CommandCoordinator 实时热更新工作台布局并播放顶部吊装咔哒动画。
     */
    public void applyWorkspaceLayoutFromAi(
            final WorkspaceLayoutConfig cfg,
            final String highlightModuleId,
            final String actionNote
    ) {
        if (cfg == null) return;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            workspaceConfig = cfg.copy();
            WorkspaceLayoutConfig.save(this, workspaceConfig);
            ModuleCraneAnimator.cancelAndReset(layoutTabPanel);
            ModuleCraneAnimator.cancelAndReset(tabBar);

            currentLayoutSpec = computeCurrentScreenLayoutSpec();
            applyResponsiveLayoutChrome();

            String normHighlight = WorkspaceLayoutConfig.normalizeModuleId(highlightModuleId);
            if (normHighlight != null && workspaceConfig.isModuleVisible(normHighlight)) {
                String targetTab = WorkspaceLayoutConfig.toMainTabId(normHighlight);
                activeSideTab = targetTab;
                if (!isDualPaneActive()) {
                    activeTab = targetTab;
                }
            } else {
                activeSideTab = resolveValidSideTabId();
                if (!isDualPaneActive() && !"chat".equals(activeTab)) {
                    String curMod = WorkspaceLayoutConfig.fromMainTabId(activeTab);
                    if (curMod != null && !workspaceConfig.isModuleVisible(curMod)) {
                        activeTab = "chat";
                    }
                }
            }

            applySplitPaneLayout(false);
            rebuildTabStrip();

            if (workspaceConfig.isCraneAnimEnabled()) {
                boolean withHaptic = ConfigManager.isHapticEnabled(this);
                if (scrollTabPanel != null && scrollTabPanel.getVisibility() == View.VISIBLE && layoutTabPanel != null) {
                    ModuleCraneAnimator.playDropAndSnap(layoutTabPanel, withHaptic);
                } else if (tabBar != null) {
                    ModuleCraneAnimator.playDropAndSnap(tabBar, withHaptic);
                }
            }
            if (actionNote != null && !actionNote.trim().isEmpty()) {
                toast(actionNote.trim());
            }
        });
    }

    @Override
    public void onWorkspaceLayoutUpdated(WorkspaceLayoutConfig cfg, String highlightModuleId, String actionNote) {
        applyWorkspaceLayoutFromAi(cfg, highlightModuleId, actionNote);
    }

    @Override
    public ScreenLayoutSpec getCurrentScreenLayoutSpec() {
        return currentLayoutSpec != null ? currentLayoutSpec : computeCurrentScreenLayoutSpec();
    }

    @Override
    protected void onResume() {
        super.onResume();
        OverlayHudManager.collapseToCapsuleIfExpanded(this);
        activityVisible = true;
        sActivityVisible = true;
        updateChatForegroundVisible();
        UiLayoutInspector.registerForeground(this);
        CommandCoordinator.attachSink(this);
        PrivilegeExecutor.ensureUserServiceAsync();
        if (!ConfigManager.isCleanShieldStealthActive(this)) {
            ExoRemoteClient.startOrEnsureMobileWorkerLoop(getApplicationContext());
            ExoRemoteClient.registerNetworkChangeListener(getApplicationContext(), () -> runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || !activityVisible) return;
                if (ConfigManager.isCleanShieldStealthActive(MainActivity.this)) return;
                if (isModuleVisible("exo") && activeExoProbeRunner != null) {
                    activeExoProbeRunner.run();
                }
            }));
        }
        updateModeButton();
        refreshTimelineFromDiskIfStale();
        syncActiveRealtimeApprovalsUi();
        showNextPendingIncomingPairRequestIfAny();
        if (isModulePaneVisible()) {
            renderActiveTabPanel();
        }
    }

    @Override
    protected void onPause() {
        activityVisible = false;
        sActivityVisible = false;
        updateChatForegroundVisible();
        cancelActivePairApprovalPoll();
        if (rootContainer != null) rootContainer.removeCallbacks(viewportRelayoutRunnable);
        ModuleCraneAnimator.cancelAndReset(layoutTabPanel);
        ModuleCraneAnimator.cancelAndReset(tabBar);
        ExoRemoteClient.unregisterNetworkChangeListener(getApplicationContext());
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        activityVisible = false;
        sActivityVisible = false;
        updateChatForegroundVisible();
        cancelActivePairApprovalPoll();
        if (rootContainer != null) rootContainer.removeCallbacks(viewportRelayoutRunnable);
        ModuleCraneAnimator.cancelAndReset(layoutTabPanel);
        ModuleCraneAnimator.cancelAndReset(tabBar);
        ExoRemoteClient.unregisterNetworkChangeListener(getApplicationContext());
        for (CountDownLatch l : pendingLatches) {
            l.countDown();
        }
        pendingLatches.clear();
        UiLayoutInspector.clearForeground(this);
        CommandCoordinator.detachSink(this);
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener);
            Shizuku.removeBinderDeadListener(binderDeadListener);
            Shizuku.removeRequestPermissionResultListener(permResultListener);
        } catch (Throwable ignored) {}
        super.onDestroy();
    }

    // ==================== Tab 导航与自适应双栏/多列工作台 ====================

    private void rebuildTabStrip() {
        if (tabBar == null) return;
        tabBar.removeAllViews();
        if (workspaceConfig == null) {
            workspaceConfig = WorkspaceLayoutConfig.load(this);
        }
        if (currentLayoutSpec == null) {
            currentLayoutSpec = computeCurrentScreenLayoutSpec();
        }

        boolean dual = isDualPaneActive();
        boolean compact = currentLayoutSpec.compactTopBar;
        int cols = Math.max(1, currentLayoutSpec.tabCols);

        List<String[]> items = new ArrayList<>();
        if (!dual) {
            items.add(new String[]{"chat", "💬 AI 对话"});
        }
        for (String modId : workspaceConfig.getVisibleModules()) {
            items.add(new String[]{
                    WorkspaceLayoutConfig.toMainTabId(modId),
                    WorkspaceLayoutConfig.getModuleDisplayTitle(modId)
            });
        }
        if (currentLayoutSpec.supportsDualPaneToggle()) {
            items.add(new String[]{"__toggle_dual__", dual ? "▭ 单栏" : "◫ 双栏"});
        }

        String selectedTab = dual ? resolveValidSideTabId() : activeTab;
        int total = items.size();
        int rows = (total + cols - 1) / cols;

        for (int row = 0; row < rows; row++) {
            LinearLayout rowLayout = new LinearLayout(this);
            rowLayout.setOrientation(LinearLayout.HORIZONTAL);
            rowLayout.setBaselineAligned(false);
            rowLayout.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (row > 0) rlp.topMargin = dp(compact ? 3 : 4);
            rowLayout.setLayoutParams(rlp);

            int rowCount = Math.min(cols, total - row * cols);
            int slots = (rows > 1) ? cols : rowCount;
            for (int col = 0; col < slots; col++) {
                int idx = row * cols + col;
                if (idx >= total) {
                    View spacer = new View(this);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                    if (col < slots - 1) slp.setMarginEnd(dp(4));
                    spacer.setLayoutParams(slp);
                    rowLayout.addView(spacer);
                    continue;
                }
                final String id = items.get(idx)[0];
                final String label = items.get(idx)[1];
                boolean isToggle = "__toggle_dual__".equals(id);
                boolean sel = !isToggle && id.equals(selectedTab);
                Button b = makeActionBtn(label,
                        isToggle ? "#17253B" : (sel ? theme.accent : "#181C28"),
                        isToggle ? "#38BDF8" : (sel ? "#FFFFFF" : "#CBD5E1"));
                b.setTextSize(compact ? 11f : 11.5f);
                applyBtnHeightSpec(b, compact ? 30 : 34, 4, compact ? 4 : 5);
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                if (col < slots - 1) lp.setMarginEnd(dp(4));
                b.setLayoutParams(lp);
                if (isToggle) {
                    b.setOnClickListener(v -> toggleDualPaneFromTopBar());
                } else {
                    b.setOnClickListener(v -> switchTab(id));
                }
                rowLayout.addView(b);
            }
            tabBar.addView(rowLayout);
        }
    }

    private void toggleDualPaneFromTopBar() {
        if (workspaceConfig == null) workspaceConfig = WorkspaceLayoutConfig.load(this);
        boolean currentlyDual = isDualPaneActive();
        workspaceConfig.setDualPanePref(currentlyDual
                ? ScreenLayoutSpec.PREF_SINGLE
                : ScreenLayoutSpec.PREF_DUAL);
        WorkspaceLayoutConfig.save(this, workspaceConfig);
        currentLayoutSpec = computeCurrentScreenLayoutSpec();
        applyResponsiveLayoutChrome();
        applySplitPaneLayout(true);
        rebuildTabStrip();
        toast(isDualPaneActive() ? "已切换为左右双栏工作台" : "已切换为单栏视图");
    }

    private void switchTab(String rawTabId) {
        if (rawTabId == null || rawTabId.trim().isEmpty()) return;
        String tabId = rawTabId.trim();
        if ("apps".equalsIgnoreCase(tabId)) {
            tabId = "assets";
        } else if ("tab_exo".equalsIgnoreCase(tabId)) {
            tabId = "exo";
        }

        if (isDualPaneActive()) {
            if ("chat".equals(tabId)) {
                activeTab = "chat";
                updateChatForegroundVisible();
                refreshTimelineFromDiskIfStale();
                return;
            }
            if ("exo".equals(activeSideTab) && !"exo".equals(tabId)) {
                cancelActivePairApprovalPoll();
            }
            boolean changed = !tabId.equals(activeSideTab);
            activeSideTab = tabId;
            activeTab = tabId;
            String mod = WorkspaceLayoutConfig.fromMainTabId(tabId);
            if (mod != null && workspaceConfig != null && workspaceConfig.isModuleVisible(mod)) {
                workspaceConfig.setSideModule(mod);
                WorkspaceLayoutConfig.save(this, workspaceConfig);
            }
            updateChatForegroundVisible();
            rebuildTabStrip();
            renderActiveTabPanel();
            if (changed && !suppressNextPanelDropAnim
                    && workspaceConfig != null && workspaceConfig.isCraneAnimEnabled()) {
                ModuleCraneAnimator.playSwapDrop(layoutTabPanel, false);
            }
            return;
        }

        if ("exo".equals(activeTab) && !"exo".equals(tabId)) {
            cancelActivePairApprovalPoll();
        }
        activeTab = tabId;
        updateChatForegroundVisible();
        rebuildTabStrip();
        applySplitPaneLayout(false);
    }

    private void renderActiveTabPanel() {
        if (layoutTabPanel == null) return;
        String tabToRender = getEffectiveModuleTabId();
        if (tabToRender == null || tabToRender.isEmpty() || "chat".equals(tabToRender)) {
            return;
        }
        layoutTabPanel.removeAllViews();
        if (getCurrentFocus() != null && !isDualPaneActive()) {
            getCurrentFocus().clearFocus();
        }
        boolean allowEditFocus = "memory".equals(tabToRender) || "exo".equals(tabToRender);
        layoutTabPanel.setDescendantFocusability(
                allowEditFocus ? ViewGroup.FOCUS_BEFORE_DESCENDANTS : ViewGroup.FOCUS_BLOCK_DESCENDANTS);

        if ("assets".equals(tabToRender)) {
            renderCapabilitiesTab();
        } else if ("console".equals(tabToRender)) {
            renderConsoleTab();
        } else if ("memory".equals(tabToRender)) {
            renderMemoryTab();
        } else if ("exo".equals(tabToRender)) {
            renderExoTab();
        } else if ("doctor".equals(tabToRender)) {
            renderDoctorTab();
        }
        if (scrollTabPanel != null) {
            scrollTabPanel.post(() -> scrollTabPanel.scrollTo(0, 0));
        }
    }

    private int getCurrentCardCols() {
        return currentLayoutSpec != null ? Math.max(1, currentLayoutSpec.cardCols) : 1;
    }

    /**
     * 自适应多列卡片网格：单列时纵向直排，多列时按列等宽排布并自动随文字撑高。
     */
    private void addResponsiveCardGrid(LinearLayout parent, List<View> cards, int cols) {
        if (parent == null || cards == null || cards.isEmpty()) return;
        int safeCols = Math.max(1, cols);
        if (safeCols == 1 || cards.size() == 1) {
            for (View card : cards) {
                parent.addView(card);
            }
            return;
        }
        int total = cards.size();
        for (int i = 0; i < total; i += safeCols) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, dp(4), 0, dp(4));
            row.setLayoutParams(rlp);

            for (int c = 0; c < safeCols; c++) {
                int idx = i + c;
                if (idx < total) {
                    View card = cards.get(idx);
                    LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                    if (c > 0) clp.setMarginStart(dp(8));
                    card.setLayoutParams(clp);
                    row.addView(card);
                } else {
                    View spacer = new View(this);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                    slp.setMarginStart(dp(8));
                    spacer.setLayoutParams(slp);
                    row.addView(spacer);
                }
            }
            parent.addView(row);
        }
    }

    /**
     * Tab 4: 🗂 能力清单（人话能力卡片 + 快捷直达「试一下」+ 应用配方）
     */
    private void renderCapabilitiesTab() {
        LinearLayout mdCard = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setBaselineAligned(false);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvT = makeSectionHeader("🗂 本机能力清单（自动扫描）");
        tvT.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button btnRescan = makeActionBtn("🔄 重扫", "#1E293B", "#38BDF8");
        applyBtnHeightSpec(btnRescan, 32, 10, 5);
        btnRescan.setMinWidth(dp(72));
        btnRescan.setMinimumWidth(dp(72));
        btnRescan.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnRescan.setOnClickListener(v -> {
            DeviceAssetCard.rescanAndPersist(this);
            renderActiveTabPanel();
            toast("已重新扫描本机能力清单");
        });
        topRow.addView(tvT);
        topRow.addView(btnRescan);
        mdCard.addView(topRow);

        HorizontalScrollView filterScroll = new HorizontalScrollView(this);
        filterScroll.setHorizontalScrollBarEnabled(false);
        filterScroll.setPadding(0, dp(8), 0, dp(4));
        LinearLayout filterRow = new LinearLayout(this);
        filterRow.setOrientation(LinearLayout.HORIZONTAL);
        filterRow.setBaselineAligned(false);
        filterRow.setGravity(Gravity.CENTER_VERTICAL);
        for (String[] f : ASSET_FILTERS) {
            final String fid = f[0];
            boolean sel = fid.equals(activeAssetFilter);
            Button fb = makeActionBtn(f[1], sel ? theme.accent : "#181C28", sel ? "#FFFFFF" : "#CBD5E1");
            fb.setTextSize(11.5f);
            applyBtnHeightSpec(fb, 30, 10, 5);
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            flp.setMarginEnd(dp(6));
            fb.setLayoutParams(flp);
            fb.setOnClickListener(v -> {
                activeAssetFilter = fid;
                renderActiveTabPanel();
            });
            filterRow.addView(fb);
        }
        filterScroll.addView(filterRow);
        mdCard.addView(filterScroll);

        LinearLayout mdBox = new LinearLayout(this);
        mdBox.setOrientation(LinearLayout.VERTICAL);
        mdBox.setPadding(0, dp(6), 0, 0);
        if (!"recipes".equals(activeAssetFilter)) {
            MarkdownRenderer.renderInto(this, mdBox,
                    DeviceAssetCard.renderHumanFriendlyCapabilities(this, activeAssetFilter), theme, 13f, "#E2E8F0");
            mdCard.addView(mdBox);
        }
        layoutTabPanel.addView(mdCard);

        if (!"recipes".equals(activeAssetFilter) && !"self".equals(activeAssetFilter)) {
            renderCapabilityQuickTryCard();
        }

        if ("recipes".equals(activeAssetFilter) || "learned".equals(activeAssetFilter) || "all".equals(activeAssetFilter)) {
            renderAppRecipesSection();
        }
    }

    private void renderCapabilityQuickTryCard() {
        JSONObject root = DeviceAssetCard.ensureLoaded(this);
        LinearLayout tryCard = makeCard(theme.card, "#26334D", theme.cornerRadiusDp);
        tryCard.addView(makeSectionHeader("⚡ 直接试一下"));
        int added = 0;

        boolean showPortals = "all".equals(activeAssetFilter) || "portals".equals(activeAssetFilter);
        boolean showLearned = "all".equals(activeAssetFilter) || "learned".equals(activeAssetFilter);
        boolean showOem = "oem".equals(activeAssetFilter);
        int cardCols = getCurrentCardCols();
        List<View> quickCards = new ArrayList<>();

        if (showLearned) {
            JSONObject routes = root.optJSONObject("verifiedRoutes");
            JSONArray names = routes != null ? routes.names() : null;
            if (names != null) {
                for (int i = 0; i < names.length() && added < 6; i++) {
                    final String key = names.optString(i, "").trim();
                    JSONObject r = routes.optJSONObject(key);
                    final String spec = r != null ? r.optString("actionSpec", "").trim() : "";
                    if (key.isEmpty() || spec.isEmpty()) continue;
                    Runnable action = () -> {
                        boolean ok = DeviceAssetCard.launchActionSpec(MainActivity.this, spec);
                        toast(ok ? "已执行：" + key : "未能直接打开，可在 AI 对话中执行");
                    };
                    if (cardCols >= 2) {
                        quickCards.add(makeQuickTryTile("🧠 " + key, action));
                    } else {
                        addTryActionRow(tryCard, "🧠 " + key, action);
                    }
                    added++;
                }
            }
        }

        if (showPortals) {
            JSONArray portals = root.optJSONArray("appPortals");
            if (portals != null) {
                for (int i = 0; i < portals.length() && added < 8; i++) {
                    JSONObject p = portals.optJSONObject(i);
                    if (p == null) continue;
                    final String pName = p.optString("name", "").trim();
                    final String uriTpl = p.optString("uriTemplate", "").trim();
                    if (pName.isEmpty() || uriTpl.isEmpty() || uriTpl.contains("{query}")) continue;
                    Runnable action = () -> {
                        boolean ok = DeviceAssetCard.launchUriPortal(MainActivity.this, uriTpl);
                        toast(ok ? "已打开：" + pName : "未能打开：" + pName);
                    };
                    if (cardCols >= 2) {
                        quickCards.add(makeQuickTryTile("🚀 " + pName, action));
                    } else {
                        addTryActionRow(tryCard, "🚀 " + pName, action);
                    }
                    added++;
                }
            }
            JSONArray shortcuts = root.optJSONArray("staticShortcuts");
            if (shortcuts != null) {
                for (int i = 0; i < shortcuts.length() && added < 10; i++) {
                    JSONObject sc = shortcuts.optJSONObject(i);
                    if (sc == null) continue;
                    final String label = (sc.optString("appLabel", "") + " · " + sc.optString("label", "")).trim();
                    final String spec = sc.optString("actionSpec", "").trim();
                    if (label.isEmpty() || spec.isEmpty()) continue;
                    Runnable action = () -> {
                        boolean ok = DeviceAssetCard.launchActionSpec(MainActivity.this, spec);
                        toast(ok ? "已打开：" + label : "未能打开：" + label);
                    };
                    if (cardCols >= 2) {
                        quickCards.add(makeQuickTryTile("⚡ " + label, action));
                    } else {
                        addTryActionRow(tryCard, "⚡ " + label, action);
                    }
                    added++;
                }
            }
        }

        if (showOem) {
            JSONArray oemMatrix = OemPrivilegeDiscovery.discoverAll(this);
            for (int i = 0; i < oemMatrix.length() && added < 6; i++) {
                JSONObject item = oemMatrix.optJSONObject(i);
                if (item == null || !item.optBoolean("callable", false)) continue;
                final String role = item.optString("role", OemPrivilegeDiscovery.ROLE_AGENT_GUI);
                final String label = item.optString("name", item.optString("pkg"));
                Runnable action = () -> new Thread(() -> {
                    String msg = OemPrivilegeDiscovery.invokeByRole(getApplicationContext(), role, "");
                    runOnUiThread(() -> toastLong(msg));
                }).start();
                if (cardCols >= 2) {
                    quickCards.add(makeQuickTryTile("🤖 " + label, action));
                } else {
                    addTryActionRow(tryCard, "🤖 " + label, action);
                }
                added++;
            }
        }

        if (added == 0) {
            Runnable torchAction = () -> runQuickLocal("打开手电筒");
            Runnable docAction = () -> switchTab("doctor");
            if (cardCols >= 2) {
                quickCards.add(makeQuickTryTile("🔦 打开手电筒（支持一键撤回）", torchAction));
                quickCards.add(makeQuickTryTile("🩺 检查设备权限准备度", docAction));
            } else {
                addTryActionRow(tryCard, "🔦 打开手电筒（支持一键撤回）", torchAction);
                addTryActionRow(tryCard, "🩺 检查设备权限准备度", docAction);
            }
        }
        if (cardCols >= 2 && !quickCards.isEmpty()) {
            addResponsiveCardGrid(tryCard, quickCards, cardCols);
        }
        layoutTabPanel.addView(tryCard);
    }

    private LinearLayout makeQuickTryTile(String title, Runnable onTry) {
        LinearLayout tile = makeCard("#151926", "#273046", 10);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(Color.parseColor("#E2E8F0"));
        tv.setTextSize(12.2f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginEnd(dp(6));
        tv.setLayoutParams(tlp);

        Button btnTry = makeActionBtn("试一下", "#1E293B", "#38BDF8");
        btnTry.setTextSize(11.5f);
        applyBtnHeightSpec(btnTry, 30, 10, 5);
        btnTry.setMinWidth(dp(60));
        btnTry.setMinimumWidth(dp(60));
        btnTry.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnTry.setOnClickListener(v -> onTry.run());

        row.addView(tv);
        row.addView(btnTry);
        tile.addView(row);
        return tile;
    }

    private void addTryActionRow(LinearLayout parent, String title, Runnable onTry) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(5), 0, dp(3));

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(Color.parseColor("#E2E8F0"));
        tv.setTextSize(12.5f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginEnd(dp(8));
        tv.setLayoutParams(tlp);

        Button btnTry = makeActionBtn("试一下", "#1E293B", "#38BDF8");
        btnTry.setTextSize(11.5f);
        applyBtnHeightSpec(btnTry, 30, 10, 5);
        btnTry.setMinWidth(dp(64));
        btnTry.setMinimumWidth(dp(64));
        btnTry.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnTry.setOnClickListener(v -> onTry.run());

        row.addView(tv);
        row.addView(btnTry);
        parent.addView(row);
    }

    private void renderAppRecipesSection() {
        LinearLayout recipeCard = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setBaselineAligned(false);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvTitle = makeSectionHeader("🧩 已记住的应用直达配方");
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button btnAdd = makeActionBtn("➕ 新增/编辑配方", theme.accent, "#FFFFFF");
        btnAdd.setTextSize(11.5f);
        applyBtnHeightSpec(btnAdd, 30, 10, 5);
        btnAdd.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnAdd.setOnClickListener(v -> showRecipeEditorDialog(null));
        headerRow.addView(tvTitle);
        headerRow.addView(btnAdd);
        recipeCard.addView(headerRow);

        TextView tvSub = new TextView(this);
        tvSub.setText("在后台副屏查过新应用后会自动记下直达路径，下次直接 2 秒打开，也可手动添加或修改。");
        tvSub.setTextColor(Color.parseColor("#94A3B8"));
        tvSub.setTextSize(11.5f);
        tvSub.setPadding(0, dp(4), 0, dp(6));
        recipeCard.addView(tvSub);

        JSONArray recipes = AppRecipeVault.listRecipesFull(this);
        if (recipes.length() == 0) {
            TextView tvEmpty = new TextView(this);
            tvEmpty.setText("暂无已保存的应用配方，点击右上角「➕ 新增/编辑配方」可手动添加。");
            tvEmpty.setTextColor(Color.parseColor("#64748B"));
            tvEmpty.setTextSize(12f);
            tvEmpty.setPadding(0, dp(4), 0, dp(4));
            recipeCard.addView(tvEmpty);
        } else {
            List<View> recipeCards = new ArrayList<>();
            for (int i = 0; i < recipes.length(); i++) {
                final JSONObject r = recipes.optJSONObject(i);
                if (r == null) continue;
                final String pkg = r.optString("pkg", "");
                final String appName = r.optString("appName", pkg);
                final String entryUri = r.optString("entryUriTemplate", "");
                final String stepsNote = r.optString("verifiedStepsNote", "");
                JSONArray hintsArr = r.optJSONArray("dismissHints");
                StringBuilder hintsSb = new StringBuilder();
                if (hintsArr != null) {
                    for (int h = 0; h < hintsArr.length(); h++) {
                        String hv = hintsArr.optString(h, "").trim();
                        if (!hv.isEmpty()) {
                            if (hintsSb.length() > 0) hintsSb.append(", ");
                            hintsSb.append(hv);
                        }
                    }
                }

                LinearLayout itemCard = makeCard("#151926", "#273046", 10);
                TextView tvName = new TextView(this);
                tvName.setText("📦 " + (appName.isEmpty() ? pkg : appName));
                tvName.setTextColor(Color.parseColor("#F8FAFC"));
                tvName.setTextSize(13f);
                tvName.setTypeface(null, Typeface.BOLD);
                itemCard.addView(tvName);

                StringBuilder meta = new StringBuilder();
                if (!entryUri.isEmpty()) meta.append("直达模板: ").append(entryUri).append('\n');
                if (hintsSb.length() > 0) meta.append("弹窗消除词: ").append(hintsSb).append('\n');
                if (!stepsNote.isEmpty()) meta.append("验证步骤: ").append(stepsNote);
                if (meta.length() > 0) {
                    TextView tvMeta = new TextView(this);
                    tvMeta.setText(meta.toString().trim());
                    tvMeta.setTextColor(Color.parseColor("#CBD5E1"));
                    tvMeta.setTextSize(11.8f);
                    tvMeta.setPadding(0, dp(4), 0, dp(4));
                    itemCard.addView(tvMeta);
                }

                LinearLayout btnRow = new LinearLayout(this);
                btnRow.setOrientation(LinearLayout.HORIZONTAL);
                btnRow.setBaselineAligned(false);
                btnRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                btnRow.setPadding(0, dp(4), 0, 0);

                Button btnEdit = makeActionBtn("✏ 编辑", "#1E293B", "#38BDF8");
                btnEdit.setTextSize(11.5f);
                applyBtnHeightSpec(btnEdit, 30, 10, 5);
                btnEdit.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                btnEdit.setOnClickListener(v -> showRecipeEditorDialog(r));

                Button btnDel = makeActionBtn("🗑 删除", "#2D1820", "#F87171");
                btnDel.setTextSize(11.5f);
                applyBtnHeightSpec(btnDel, 30, 10, 5);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                dlp.setMarginStart(dp(6));
                btnDel.setLayoutParams(dlp);
                btnDel.setOnClickListener(v -> {
                    boolean ok = AppRecipeVault.deleteRecipe(MainActivity.this, pkg);
                    Toast.makeText(getApplicationContext(),
                            ok ? "已删除配方: " + pkg : "删除失败: " + pkg, Toast.LENGTH_SHORT).show();
                    renderActiveTabPanel();
                });

                btnRow.addView(btnEdit);
                btnRow.addView(btnDel);
                itemCard.addView(btnRow);
                recipeCards.add(itemCard);
            }
            addResponsiveCardGrid(recipeCard, recipeCards, getCurrentCardCols());
        }
        layoutTabPanel.addView(recipeCard);
    }

    private void showRecipeEditorDialog(JSONObject existing) {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(14), dp(18), dp(10));
        box.setBackgroundColor(ThemeManager.parseColorSafe(theme.surface, Color.parseColor("#11131A")));
        sv.addView(box);

        String initPkg = existing != null ? existing.optString("pkg", "") : "";
        String initName = existing != null ? existing.optString("appName", "") : "";
        String initUri = existing != null ? existing.optString("entryUriTemplate", "") : "";
        String initNote = existing != null ? existing.optString("verifiedStepsNote", "") : "";
        StringBuilder initHints = new StringBuilder();
        if (existing != null) {
            JSONArray ha = existing.optJSONArray("dismissHints");
            if (ha != null) {
                for (int i = 0; i < ha.length(); i++) {
                    String s = ha.optString(i, "").trim();
                    if (!s.isEmpty()) {
                        if (initHints.length() > 0) initHints.append(", ");
                        initHints.append(s);
                    }
                }
            }
        }

        box.addView(makeFieldLabel("应用标识包名（进阶填写，如 com.example.shop）"));
        EditText etPkg = makeStyledEdit(initPkg, "com.example.app", false);
        box.addView(etPkg);

        box.addView(makeFieldLabel("应用显示名"));
        EditText etName = makeStyledEdit(initName, "应用名称", false);
        box.addView(etName);

        box.addView(makeFieldLabel("直达页面链接模板（选填，支持 {query} 搜索词）"));
        EditText etUri = makeStyledEdit(initUri, "scheme://search?q={query}", false);
        box.addView(etUri);

        box.addView(makeFieldLabel("弹窗自动消除词（英文逗号分隔）"));
        EditText etHints = makeStyledEdit(initHints.toString(), "跳过, 暂不, 关闭", false);
        box.addView(etHints);

        box.addView(makeFieldLabel("已验证操作步骤备注"));
        EditText etSteps = makeStyledEdit(initNote, "描述如何直达或避坑", false);
        etSteps.setSingleLine(false);
        etSteps.setMinLines(2);
        box.addView(etSteps);

        new AlertDialog.Builder(this)
                .setTitle(existing == null ? "➕ 新增应用配方" : "✏ 编辑应用配方")
                .setView(sv)
                .setPositiveButton("💾 保存配方", (d, w) -> {
                    String pkg = etPkg.getText().toString().trim();
                    String appName = etName.getText().toString().trim();
                    String uri = etUri.getText().toString().trim();
                    String hintsRaw = etHints.getText().toString();
                    String note = etSteps.getText().toString().trim();

                    JSONArray hintsArr = new JSONArray();
                    for (String part : hintsRaw.split("[,，]")) {
                        String p = part.trim();
                        if (!p.isEmpty()) hintsArr.put(p);
                    }
                    try {
                        JSONObject raw = new JSONObject()
                                .put("pkg", pkg)
                                .put("appName", appName.isEmpty() ? pkg : appName)
                                .put("entryUriTemplate", uri)
                                .put("dismissHints", hintsArr)
                                .put("verifiedStepsNote", note);
                        JSONObject saved = AppRecipeVault.saveRecipe(MainActivity.this, raw);
                        if (saved == null) {
                            Toast.makeText(getApplicationContext(),
                                    "保存失败：请填写正确的应用标识包名", Toast.LENGTH_LONG).show();
                        } else {
                            Toast.makeText(getApplicationContext(),
                                    "已保存配方: " + saved.optString("appName"), Toast.LENGTH_SHORT).show();
                            renderActiveTabPanel();
                        }
                    } catch (Throwable t) {
                        Toast.makeText(getApplicationContext(), "保存异常: " + t.getMessage(), Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * Tab 3: 🎛 控制台（硬件直控 + 跨品牌动态 OEM 调试入口 + Shizuku 隐身供血中枢 & 脱机 TLS 自复活探针）
     */
    private void renderConsoleTab() {
        LinearLayout ctrlCard = makeCard(theme.card, theme.accent, theme.cornerRadiusDp);
        ctrlCard.addView(makeSectionHeader("⚡ 常用系统快捷开关（均支持一键撤回）"));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(0, dp(6), 0, 0);
        addFlexBtn(row1, "🔦 开启手电筒", "#1B2E25", "#4ADE80",
                v -> runQuickLocal("打开手电筒"));
        addFlexBtn(row1, "🔦 关闭手电筒", "#232736", "#CBD5E1",
                v -> runQuickLocal("关闭手电筒"));
        ctrlCard.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(6), 0, 0);
        addFlexBtn(row2, "🌙 开启勿扰", "#1E2538", "#38BDF8",
                v -> runQuickLocal("开启勿扰"));
        addFlexBtn(row2, "☀ 关闭勿扰", "#1E2538", "#CBD5E1",
                v -> runQuickLocal("关闭勿扰"));
        addFlexBtn(row2, "↩ 撤回上步", "#2C2415", "#FBBF24", v -> {
            Toast.makeText(getApplicationContext(), StateSnapshotManager.undoLast(this), Toast.LENGTH_SHORT).show();
            DeviceAssetCard.rescanAndPersist(this);
            renderActiveTabPanel();
        });
        ctrlCard.addView(row2);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setPadding(0, dp(6), 0, 0);
        addFlexBtn(row3, "🛡 防检测隐身模式", "#162A22", "#4ADE80",
                v -> runQuickLocal("开启防检测隐身模式"));
        addFlexBtn(row3, "🔓 退出隐身恢复调试", "#17253B", "#38BDF8",
                v -> runQuickLocal("关闭防检测隐身模式"));
        ctrlCard.addView(row3);

        LinearLayout row4 = new LinearLayout(this);
        row4.setOrientation(LinearLayout.HORIZONTAL);
        row4.setPadding(0, dp(6), 0, 0);
        addFlexBtn(row4, "🎯 3秒学习原厂助手", "#251E34", "#C084FC", v -> {
            Toast.makeText(getApplicationContext(), "请在 3 秒内呼出你的原厂语音助手窗口...", Toast.LENGTH_LONG).show();
            new Thread(() -> {
                String res = StockAssistantScaffold.learnForegroundAssistantAfterDelay(getApplicationContext(), 3200);
                runOnUiThread(() -> {
                    Toast.makeText(getApplicationContext(), res, Toast.LENGTH_LONG).show();
                    renderActiveTabPanel();
                });
            }).start();
        });
        ctrlCard.addView(row4);

        LinearLayout contRow = new LinearLayout(this);
        contRow.setOrientation(LinearLayout.HORIZONTAL);
        contRow.setBaselineAligned(false);
        contRow.setGravity(Gravity.CENTER_VERTICAL);
        contRow.setPadding(0, dp(10), 0, dp(2));

        LinearLayout contTextCol = new LinearLayout(this);
        contTextCol.setOrientation(LinearLayout.VERTICAL);
        contTextCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvContTitle = new TextView(this);
        tvContTitle.setText("🗣 连续语音对话");
        tvContTitle.setTextColor(Color.parseColor("#F1F5F9"));
        tvContTitle.setTextSize(12.5f);
        tvContTitle.setTypeface(null, Typeface.BOLD);

        TextView tvContDesc = new TextView(this);
        tvContDesc.setText("说完自动播报简短回复，停顿片刻继续听下一句（连续 2 次没说话自动停止）");
        tvContDesc.setTextColor(Color.parseColor("#94A3B8"));
        tvContDesc.setTextSize(11f);
        contTextCol.addView(tvContTitle);
        contTextCol.addView(tvContDesc);

        Switch swContVoice = new Switch(this);
        swContVoice.setChecked(ConfigManager.isContinuousVoiceMode(this));
        swContVoice.setOnCheckedChangeListener((btn, checked) -> {
            ConfigManager.setContinuousVoiceMode(this, checked);
            if (!checked) {
                manualVoiceStop = true;
                CommandCoordinator.cancelPendingContinuousVoiceTurn();
            }
            Toast.makeText(getApplicationContext(),
                    checked ? "🗣 已开启连续语音对话" : "🔇 已关闭连续语音对话",
                    Toast.LENGTH_SHORT).show();
        });
        contRow.addView(contTextCol);
        contRow.addView(swContVoice);
        ctrlCard.addView(contRow);

        TextView tvHwTip = new TextView(this);
        tvHwTip.setText("提示：机型专属开关无需手动设置，直接在「💬 AI 对话」里下指令跑通后会自动记入「已学动作」，下次本地秒执行。");
        tvHwTip.setTextColor(Color.parseColor("#64748B"));
        tvHwTip.setTextSize(11f);
        tvHwTip.setPadding(0, dp(6), 0, 0);
        ctrlCard.addView(tvHwTip);

        List<View> consoleCards = new ArrayList<>();
        consoleCards.add(ctrlCard);

        // 动态跨品牌 OEM 特权协同调试区（日常由 AI 对话自动调度）
        LinearLayout oemCard = makeCard(theme.card, "#C084FC", theme.cornerRadiusDp);
        oemCard.addView(makeSectionHeader("🤖 手机自带系统 AI 入口（自动扫描）"));
        TextView oemHint = new TextView(this);
        oemHint.setText("日常只需在「💬 AI 对话」正常聊天即可自动调用，无需手动点按钮；下方仅展示本机探测到的系统 AI 入口。");
        oemHint.setTextColor(Color.parseColor("#94A3B8"));
        oemHint.setTextSize(11.5f);
        oemHint.setPadding(0, dp(4), 0, dp(6));
        oemCard.addView(oemHint);

        JSONArray oemMatrix = OemPrivilegeDiscovery.discoverAll(this);
        if (oemMatrix.length() == 0) {
            TextView tvEmptyOem = new TextView(this);
            tvEmptyOem.setText("当前机型未探测到厂商预装高权限 AI 包，将全量走 ShellMind 自有底层通道。");
            tvEmptyOem.setTextColor(Color.parseColor("#94A3B8"));
            tvEmptyOem.setTextSize(12f);
            oemCard.addView(tvEmptyOem);
        } else {
            for (int i = 0; i < oemMatrix.length(); i++) {
                JSONObject item = oemMatrix.optJSONObject(i);
                if (item == null) continue;
                final String role = item.optString("role", OemPrivilegeDiscovery.ROLE_AGENT_GUI);
                final String label = item.optString("name", item.optString("pkg"));
                boolean callable = item.optBoolean("callable", false);

                LinearLayout oRow = new LinearLayout(this);
                oRow.setOrientation(LinearLayout.HORIZONTAL);
                oRow.setBaselineAligned(false);
                oRow.setGravity(Gravity.CENTER_VERTICAL);
                oRow.setPadding(0, dp(4), 0, dp(4));

                TextView tvO = new TextView(this);
                tvO.setText("• " + label + " · " + mapOemRolePlain(role));
                tvO.setTextColor(Color.parseColor("#E2E8F0"));
                tvO.setTextSize(11.5f);
                tvO.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                oRow.addView(tvO);

                if (callable) {
                    Button btnInvoke = makeActionBtn("试一下", "#1F2238", "#C084FC");
                    applyBtnHeightSpec(btnInvoke, 32, 10, 5);
                    btnInvoke.setMinWidth(dp(64));
                    btnInvoke.setMinimumWidth(dp(64));
                    btnInvoke.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    btnInvoke.setOnClickListener(v -> new Thread(() -> {
                        String msg = OemPrivilegeDiscovery.invokeByRole(getApplicationContext(), role, "");
                        runOnUiThread(() -> Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show());
                    }).start());
                    oRow.addView(btnInvoke);
                }
                oemCard.addView(oRow);
            }
        }
        consoleCards.add(oemCard);

        // 后台小屏幕与权限共享
        LinearLayout shzCard = makeCard(theme.card, "#38BDF8", theme.cornerRadiusDp);
        boolean hubAlive = ShizukuCompatHub.isHubAlive();
        shzCard.addView(makeSectionHeader("🔌 后台小屏幕与权限共享 · " + (hubAlive ? "🟢 后台小屏幕已就绪" : "⚪ 待命（进游戏不驻留）")));

        TextView tvShzHint = new TextView(this);
        tvShzHint.setText("不用装额外工具就能开启后台小屏幕（在后台查软件，不打断当前屏幕）；勾选下方应用可共享权限。玩游戏或开银行软件前点「🛡 防检测隐身模式」可立即关掉，需要时点「🔓 退出隐身恢复调试」恢复。");
        tvShzHint.setTextColor(Color.parseColor("#94A3B8"));
        tvShzHint.setTextSize(11.5f);
        tvShzHint.setPadding(0, dp(4), 0, dp(6));
        shzCard.addView(tvShzHint);

        LinearLayout reviveRow = new LinearLayout(this);
        reviveRow.setOrientation(LinearLayout.HORIZONTAL);
        reviveRow.setPadding(0, dp(2), 0, dp(8));
        addFlexBtn(reviveRow, "⚡ 本机无线调试唤醒", "#152936", "#38BDF8", v -> {
            Toast.makeText(getApplicationContext(), "正在唤醒后台小屏幕与权限共享…", Toast.LENGTH_SHORT).show();
            new Thread(() -> {
                SelfAdbReviver.ReviveResult r = SelfAdbReviver.autoEnsureShizukuHub(getApplicationContext(), true);
                runOnUiThread(() -> {
                    Toast.makeText(getApplicationContext(), r.detail, Toast.LENGTH_LONG).show();
                    updateModeButton();
                    renderActiveTabPanel();
                });
            }).start();
        });
        addFlexBtn(reviveRow, "📋 复制电脑启动命令", "#1E2538", "#CBD5E1", v -> {
            String cmd = "adb shell \"" + ShizukuCompatHub.buildAppProcessBootCommand(this) + "\"";
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("shizuku_hub_boot", cmd));
            }
            Toast.makeText(getApplicationContext(), "已复制内置权限共享启动命令到剪贴板", Toast.LENGTH_SHORT).show();
        });
        shzCard.addView(reviveRow);

        Button btnPurePhonePairConsole = makeActionBtn("📱 纯手机 6 位码配对无线调试（免电脑首次激活）", "#162A22", "#4ADE80");
        applyBtnHeightSpec(btnPurePhonePairConsole, 38, 10, 7);
        LinearLayout.LayoutParams pplp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pplp.setMargins(0, 0, 0, dp(8));
        btnPurePhonePairConsole.setLayoutParams(pplp);
        btnPurePhonePairConsole.setOnClickListener(v -> startWirelessAdbPairingWithPermissionCheck());
        shzCard.addView(btnPurePhonePairConsole);

        List<ShizukuCompatHub.ClientAppInfo> shzClients = ShizukuCompatHub.scanShizukuClientApps(this);
        for (ShizukuCompatHub.ClientAppInfo client : shzClients) {
            if ("io.github.shellmind".equals(client.packageName)) continue;
            LinearLayout cRow = new LinearLayout(this);
            cRow.setOrientation(LinearLayout.HORIZONTAL);
            cRow.setBaselineAligned(false);
            cRow.setGravity(Gravity.CENTER_VERTICAL);
            cRow.setPadding(0, dp(4), 0, dp(4));

            TextView tvC = new TextView(this);
            tvC.setText("• " + client.label);
            tvC.setTextColor(Color.parseColor("#E2E8F0"));
            tvC.setTextSize(12f);
            tvC.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Switch swC = new Switch(this);
            swC.setChecked(client.allowed);
            swC.setOnCheckedChangeListener((btn, checked) ->
                    ShizukuCompatHub.setClientAllowed(this, client.packageName, checked));

            cRow.addView(tvC);
            cRow.addView(swC);
            shzCard.addView(cRow);
        }
        consoleCards.add(shzCard);
        addResponsiveCardGrid(layoutTabPanel, consoleCards, getCurrentCardCols());
    }

    /**
     * Tab 5: 📒 备忘习惯（随手临时备忘 + 长期个人习惯与偏好）
     */
    private void renderMemoryTab() {
        // 1. 随手临时备忘
        LinearLayout pktCard = makeCard(theme.card, theme.accent, theme.cornerRadiusDp);
        pktCard.addView(makeSectionHeader("📦 随手临时备忘（到期自动清理）"));

        LinearLayout addRow = new LinearLayout(this);
        addRow.setOrientation(LinearLayout.HORIZONTAL);
        addRow.setBaselineAligned(false);
        addRow.setGravity(Gravity.CENTER_VERTICAL);
        addRow.setPadding(0, dp(8), 0, dp(6));
        EditText etPkt = makeStyledEdit("", "随手记个取件码或待办…", false);
        etPkt.setSingleLine(true);
        etPkt.setEllipsize(TextUtils.TruncateAt.END);
        etPkt.setMinHeight(dp(40));
        etPkt.setPadding(dp(11), dp(8), dp(11), dp(8));
        LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        elp.setMarginEnd(dp(6));
        etPkt.setLayoutParams(elp);
        Button btnAddPkt = makeActionBtn("+ 记下来", theme.accent, "#FFFFFF");
        applyBtnHeightSpec(btnAddPkt, 40, 12, 8);
        btnAddPkt.setMinWidth(dp(78));
        btnAddPkt.setMinimumWidth(dp(78));
        btnAddPkt.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnAddPkt.setOnClickListener(v -> {
            String txt = etPkt.getText().toString().trim();
            if (!txt.isEmpty()) {
                DualMemoryVault.addPocketItem(this, "pickup",
                        txt.length() > 18 ? txt.substring(0, 18) : txt, txt, 24);
                renderActiveTabPanel();
            }
        });
        addRow.addView(etPkt);
        addRow.addView(btnAddPkt);
        pktCard.addView(addRow);

        JSONArray activePkts = DualMemoryVault.loadPocketItems(this, true);
        if (activePkts.length() == 0) {
            TextView empty = new TextView(this);
            empty.setText("当前暂无待办或取件码（收到快递通知时也会自动帮你记下来）。");
            empty.setTextColor(Color.parseColor("#94A3B8"));
            empty.setTextSize(12f);
            pktCard.addView(empty);
        } else {
            for (int i = 0; i < activePkts.length(); i++) {
                JSONObject item = activePkts.optJSONObject(i);
                if (item == null) continue;
                final String rawIdStr = item.optString("id", "");
                final long itemIdLong = item.optLong("id", item.optLong("createdAt", 0L));
                final String lens = item.optString("lens", "");
                final String topic = item.optString("topic", "").trim();
                final String note = item.optString("note", "").trim();
                String lensLabel = mapPocketLensLabel(lens);

                String displayLine;
                if (note.isEmpty() || note.equals(topic)) {
                    displayLine = "• [" + lensLabel + "] " + (!topic.isEmpty() ? topic : note);
                } else if (!topic.isEmpty() && note.startsWith(topic)) {
                    displayLine = "• [" + lensLabel + "] " + note;
                } else if (topic.isEmpty()) {
                    displayLine = "• [" + lensLabel + "] " + note;
                } else {
                    displayLine = "• [" + lensLabel + "] " + topic + "\n  " + note;
                }

                LinearLayout itemRow = new LinearLayout(this);
                itemRow.setOrientation(LinearLayout.HORIZONTAL);
                itemRow.setBaselineAligned(false);
                itemRow.setGravity(Gravity.CENTER_VERTICAL);
                itemRow.setPadding(0, dp(5), 0, dp(5));

                TextView tvInfo = new TextView(this);
                tvInfo.setText(displayLine);
                tvInfo.setTextColor(Color.parseColor("#F1F5F9"));
                tvInfo.setTextSize(12.5f);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                ilp.setMarginEnd(dp(6));
                tvInfo.setLayoutParams(ilp);

                Button btnEdit = makeActionBtn("✏ 编辑", "#1E293B", "#38BDF8");
                btnEdit.setTextSize(11.5f);
                applyBtnHeightSpec(btnEdit, 32, 8, 5);
                btnEdit.setMinWidth(dp(56));
                btnEdit.setMinimumWidth(dp(56));
                LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                editLp.setMarginEnd(dp(4));
                btnEdit.setLayoutParams(editLp);
                btnEdit.setOnClickListener(v -> showEditPocketItemDialog(itemIdLong, topic, note));

                Button btnDone = makeActionBtn("✓ 划掉", "#1B2E25", "#4ADE80");
                btnDone.setTextSize(11.5f);
                applyBtnHeightSpec(btnDone, 32, 8, 5);
                btnDone.setMinWidth(dp(56));
                btnDone.setMinimumWidth(dp(56));
                btnDone.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                btnDone.setOnClickListener(v -> {
                    DualMemoryVault.markPocketDone(this, rawIdStr);
                    renderActiveTabPanel();
                });

                itemRow.addView(tvInfo);
                itemRow.addView(btnEdit);
                itemRow.addView(btnDone);
                pktCard.addView(itemRow);
            }
        }
        layoutTabPanel.addView(pktCard);

        // 2. 长期个人习惯与偏好 + 本地关键词搜索
        LinearLayout memCard = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        memCard.addView(makeSectionHeader("🧠 长期个人习惯与偏好"));

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setBaselineAligned(false);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        searchRow.setPadding(0, dp(8), 0, dp(6));
        EditText etFts = makeStyledEdit("", "输入关键词搜备忘…", false);
        etFts.setSingleLine(true);
        etFts.setEllipsize(TextUtils.TruncateAt.END);
        etFts.setMinHeight(dp(40));
        etFts.setPadding(dp(11), dp(8), dp(11), dp(8));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        slp.setMarginEnd(dp(6));
        etFts.setLayoutParams(slp);
        Button btnSearch = makeActionBtn("搜索", "#1E293B", "#38BDF8");
        applyBtnHeightSpec(btnSearch, 40, 12, 8);
        btnSearch.setMinWidth(dp(68));
        btnSearch.setMinimumWidth(dp(68));
        btnSearch.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView tvSearchRes = new TextView(this);
        tvSearchRes.setTextColor(Color.parseColor("#CBD5E1"));
        tvSearchRes.setTextSize(12f);
        tvSearchRes.setPadding(0, dp(2), 0, dp(6));
        tvSearchRes.setVisibility(View.GONE);
        btnSearch.setOnClickListener(v -> {
            String q = etFts.getText().toString().trim();
            tvSearchRes.setVisibility(View.VISIBLE);
            if (q.isEmpty()) {
                tvSearchRes.setText("请输入关键词后再点搜索。");
                return;
            }
            JSONArray hits = DualMemoryVault.searchMemoryFts(this, q, 5);
            if (hits.length() == 0) {
                tvSearchRes.setText("未找到与「" + q + "」相关的记录。");
                return;
            }
            StringBuilder sb = new StringBuilder("找到 " + hits.length() + " 条相关记录：\n");
            for (int i = 0; i < hits.length(); i++) {
                JSONObject h = hits.optJSONObject(i);
                if (h == null) continue;
                String hTitle = h.optString("title", "").replace("USER.md", "个人偏好").trim();
                String hBody = h.optString("body", "").trim();
                if (hBody.length() > 120) hBody = hBody.substring(0, 120) + "…";
                sb.append(i + 1).append(". ");
                if (!hTitle.isEmpty()) sb.append(hTitle).append("：");
                sb.append(hBody).append('\n');
            }
            tvSearchRes.setText(sb.toString().trim());
        });
        searchRow.addView(etFts);
        searchRow.addView(btnSearch);
        memCard.addView(searchRow);
        memCard.addView(tvSearchRes);

        memCard.addView(makeFieldLabel("长期个人习惯与偏好（可直接编辑，最多 2000 字）"));
        EditText etUserMd = makeStyledEdit(DualMemoryVault.readUserMarkdown(this), "写下你的常用偏好或习惯…", false);
        etUserMd.setSingleLine(false);
        etUserMd.setMinLines(5);
        etUserMd.setMaxLines(10);
        etUserMd.setTextSize(12f);
        memCard.addView(etUserMd);

        Button btnSaveMd = makeActionBtn("💾 保存习惯设置", theme.accent, "#FFFFFF");
        applyBtnHeightSpec(btnSaveMd, 38, 10, 7);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mlp.setMargins(0, dp(8), 0, 0);
        btnSaveMd.setLayoutParams(mlp);
        btnSaveMd.setOnClickListener(v -> {
            DualMemoryVault.writeUserMarkdown(this, etUserMd.getText().toString());
            DualMemoryVault.resetFrozenSessionCache();
            toast("个人习惯已保存并更新本地索引");
        });
        memCard.addView(btnSaveMd);
        layoutTabPanel.addView(memCard);
    }

    private static String mapPocketLensLabel(String lens) {
        if (lens == null) return "备忘";
        String l = lens.trim().toLowerCase(Locale.ROOT);
        if ("pickup".equals(l)) return "取件/临时";
        if ("errand".equals(l)) return "待办";
        if ("preference".equals(l)) return "偏好";
        return l.isEmpty() ? "备忘" : lens.trim();
    }

    private void showEditPocketItemDialog(long itemId, String curTopic, String curNote) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(8));
        box.setBackgroundColor(ThemeManager.parseColorSafe(theme.surface, Color.parseColor("#11131A")));

        box.addView(makeFieldLabel("标题 / 摘要"));
        EditText etTopic = makeStyledEdit(curTopic, "简短标题（如 菜鸟驿站取件码）", false);
        etTopic.setSingleLine(true);
        etTopic.setEllipsize(TextUtils.TruncateAt.END);
        etTopic.setMinHeight(dp(40));
        box.addView(etTopic);

        box.addView(makeFieldLabel("详细内容"));
        EditText etNote = makeStyledEdit(curNote, "完整备忘内容或备注…", false);
        etNote.setSingleLine(false);
        etNote.setMinLines(2);
        etNote.setMaxLines(4);
        box.addView(etNote);

        new AlertDialog.Builder(this)
                .setTitle("✏ 编辑随手备忘")
                .setView(box)
                .setPositiveButton("保存", (d, w) -> {
                    String newTopic = etTopic.getText().toString().trim();
                    String newNote = etNote.getText().toString().trim();
                    if (newTopic.isEmpty() && newNote.isEmpty()) {
                        toast("内容不能为空");
                        return;
                    }
                    if (newTopic.isEmpty()) {
                        newTopic = newNote.length() > 18 ? newNote.substring(0, 18) : newNote;
                    }
                    boolean ok = DualMemoryVault.updatePocketItem(MainActivity.this, itemId, newTopic, newNote);
                    toast(ok ? "已更新备忘" : "未找到该条备忘");
                    renderActiveTabPanel();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    /**
     * Tab 2: 🖥 电脑联动 (双向无线联动中心)
     */
    private TextView activeExoDynSummaryView;
    private LinearLayout activeExoPendingQuestionsBox;
    private Runnable activeExoProbeRunner;

    private void renderExoTab() {
        if (ConfigManager.isPartEnabled(this, "exo-remote")
                && !ConfigManager.isCleanShieldStealthActive(this)) {
            MobileCompanionServer.ensureStarted(getApplicationContext());
        }
        boolean hasAnyPairHistory = ConfigManager.isExoPaired(this) || !ConfigManager.getHubUrl(this).isEmpty();
        if (!hasAnyPairHistory) {
            renderExoUnpairedState();
        } else {
            renderExoPairedState();
        }
    }

    static String formatLastOnlineLabel(long lastOnlineAtMs, long nowMs) {
        if (lastOnlineAtMs <= 0L) return "";
        long diffMs = Math.max(0L, nowMs - lastOnlineAtMs);
        if (diffMs < 60_000L) {
            return "上次在线 刚刚";
        }
        if (diffMs < 3_600_000L) {
            return "上次在线 " + (diffMs / 60_000L) + " 分钟前";
        }
        if (diffMs < 24L * 3_600_000L) {
            return "上次在线 " + new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(lastOnlineAtMs));
        }
        return "上次在线 " + new SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(new Date(lastOnlineAtMs));
    }

    private String resolvePreferredDesktopTargetUrl(String explicitHint) {
        if (explicitHint != null && !explicitHint.trim().isEmpty()) {
            return explicitHint.trim();
        }
        if (exoDiscoveredTargetUrl != null && !exoDiscoveredTargetUrl.trim().isEmpty()) {
            return exoDiscoveredTargetUrl.trim();
        }
        String lastDisc = ExoRemoteClient.getLastDiscoveredHubUrl();
        if (!lastDisc.isEmpty()) {
            return lastDisc;
        }
        return ConfigManager.getHubUrl(this);
    }

    private LinearLayout buildZeroFrictionPairActionsCard(String targetUrlHint, boolean showDiscoveredBanner) {
        LinearLayout pairCard = makeCard("#0F1522", "#26334D", 10);

        if (showDiscoveredBanner) {
            TextView tvBanner = new TextView(this);
            tvBanner.setText("✨ 任选以下 1 步方式连上同网络电脑（不用记地址和复杂密钥）：");
            tvBanner.setTextColor(Color.parseColor("#BAE6FD"));
            tvBanner.setTextSize(12f);
            tvBanner.setTypeface(null, Typeface.BOLD);
            tvBanner.setPadding(0, 0, 0, dp(8));
            pairCard.addView(tvBanner);
        }

        // 主入口 1：请求电脑右下角弹窗 1 步点允许（推荐）
        Button btnReqDesktopApprove = makeActionBtn("🔗 请求电脑弹窗确认连接（推荐 · 1 步搞定）", theme.accent, "#FFFFFF");
        btnReqDesktopApprove.setTextSize(12.2f);
        applyBtnHeightSpec(btnReqDesktopApprove, 40, 10, 8);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, 0, 0, dp(8));
        btnReqDesktopApprove.setLayoutParams(rlp);
        btnReqDesktopApprove.setOnClickListener(v -> startDirectionBApprovalFlow(targetUrlHint));
        pairCard.addView(btnReqDesktopApprove);

        // 主入口 2：输入电脑的 6 位限时配对码（调用 pairWithDesktopCode，绝不写入 32 位密钥框）
        Button btnEnterDesktopCode = makeActionBtn("🔢 输入电脑的 6 位限时配对码", "#172536", "#38BDF8");
        btnEnterDesktopCode.setTextSize(12.2f);
        applyBtnHeightSpec(btnEnterDesktopCode, 38, 10, 7);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, 0, 0, dp(10));
        btnEnterDesktopCode.setLayoutParams(clp);
        btnEnterDesktopCode.setOnClickListener(v -> showEnterDesktopSixDigitCodeDialog(targetUrlHint));
        pairCard.addView(btnEnterDesktopCode);

        // 入口 3：同步展示本机 6 位限时码（供你在电脑端反连）
        TextView tvCodeTitle = new TextView(this);
        tvCodeTitle.setText("🔑 本机 6 位限时配对码（5 分钟有效 · 输错 5 次自动刷新）");
        tvCodeTitle.setTextColor(Color.parseColor("#E2E8F0"));
        tvCodeTitle.setTextSize(12f);
        tvCodeTitle.setTypeface(null, Typeface.BOLD);
        pairCard.addView(tvCodeTitle);

        TextView tvCodeHint = new TextView(this);
        tvCodeHint.setText("也可在电脑端点击「查找手机」，输入下方 6 位限时码或在手机弹窗点「允许」完成反连。");
        tvCodeHint.setTextColor(Color.parseColor("#94A3B8"));
        tvCodeHint.setTextSize(11.3f);
        tvCodeHint.setPadding(0, dp(3), 0, dp(6));
        pairCard.addView(tvCodeHint);

        LinearLayout codeRow = new LinearLayout(this);
        codeRow.setOrientation(LinearLayout.HORIZONTAL);
        codeRow.setBaselineAligned(false);
        codeRow.setGravity(Gravity.CENTER_VERTICAL);

        final TextView tvBigCode = new TextView(this);
        tvBigCode.setText(ConfigManager.getOrCreateCompanionPairCode(this));
        tvBigCode.setTextColor(Color.parseColor("#38BDF8"));
        tvBigCode.setTextSize(22f);
        tvBigCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvBigCode.setLetterSpacing(0.18f);
        tvBigCode.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btnRefreshCode = makeActionBtn("刷新码", "#1E293B", "#38BDF8");
        btnRefreshCode.setTextSize(11.8f);
        applyBtnHeightSpec(btnRefreshCode, 34, 10, 6);
        btnRefreshCode.setMinWidth(dp(68));
        btnRefreshCode.setMinimumWidth(dp(68));
        btnRefreshCode.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnRefreshCode.setOnClickListener(v -> {
            String nextCode = ConfigManager.regenerateHubPairCode(MainActivity.this);
            tvBigCode.setText(nextCode);
            toast("已刷新本机 6 位限时码: " + nextCode);
        });
        codeRow.addView(tvBigCode);
        codeRow.addView(btnRefreshCode);
        pairCard.addView(codeRow);

        return pairCard;
    }

    private void cancelActivePairApprovalPoll() {
        AtomicBoolean cancel = activePairApprovalCancel;
        activePairApprovalCancel = null;
        if (cancel != null) {
            cancel.set(true);
        }
        AlertDialog dlg = activePairApprovalWaitDialog;
        activePairApprovalWaitDialog = null;
        if (dlg != null) {
            try {
                if (dlg.isShowing()) dlg.dismiss();
            } catch (Throwable ignored) {}
        }
    }

    private void startDirectionBApprovalFlow(String targetUrlHint) {
        if (ConfigManager.isCleanShieldStealthActive(this)) {
            toastLong("🛡 当前处于防检测隐身模式，请先退出隐身后再连接电脑");
            return;
        }
        cancelActivePairApprovalPoll();
        final AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activePairApprovalCancel = cancelFlag;

        final String verifyCode = ExoRemoteClient.generateVerifyCode4();
        final TextView tvWaitMsg = new TextView(this);
        tvWaitMsg.setTextColor(Color.parseColor("#E2E8F0"));
        tvWaitMsg.setTextSize(13f);
        tvWaitMsg.setPadding(dp(20), dp(14), dp(20), dp(10));
        tvWaitMsg.setText("📡 正在搜寻同网络电脑并发起连接请求…");

        final AlertDialog waitDialog = new AlertDialog.Builder(this)
                .setTitle("🔗 请求电脑弹窗确认连接")
                .setView(tvWaitMsg)
                .setNegativeButton("取消", (d, w) -> cancelActivePairApprovalPoll())
                .setOnCancelListener(d -> cancelActivePairApprovalPoll())
                .create();
        activePairApprovalWaitDialog = waitDialog;
        waitDialog.show();

        final Context appCtx = getApplicationContext();
        new Thread(() -> {
            String target = resolvePreferredDesktopTargetUrl(targetUrlHint);
            if (target.isEmpty()) {
                ExoRemoteClient.discoverDesktopExoUrl(appCtx);
                target = resolvePreferredDesktopTargetUrl(targetUrlHint);
            }
            if (cancelFlag.get()) return;
            if (target.isEmpty()) {
                final String guidance = ExoRemoteClient.buildScanNotFoundGuidance(
                        ExoRemoteClient.isMobileHotspotActive(appCtx));
                runOnUiThread(() -> {
                    if (activePairApprovalWaitDialog == waitDialog) {
                        cancelActivePairApprovalPoll();
                    }
                    if (!isFinishing() && !isDestroyed()) {
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("还没找到电脑")
                                .setMessage(guidance)
                                .setPositiveButton("知道了", null)
                                .setNeutralButton("💬 怎么连？问 AI", (d, w) -> askAiHowToConnectPc())
                                .show();
                    }
                });
                return;
            }
            exoDiscoveredTargetUrl = target;
            ExoRemoteClient.DesktopPairResult res = ExoRemoteClient.requestDesktopPairApproval(
                    appCtx,
                    target,
                    verifyCode,
                    cancelFlag,
                    confirmedCode -> runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed() && waitDialog.isShowing()) {
                            tvWaitMsg.setText("⏳ 已向电脑发送连接请求，请在电脑右下角弹窗核对码并点「允许」：\n\n"
                                    + "🔑 核对码：" + confirmedCode + "\n\n"
                                    + "（最多等待 60 秒，离开本页自动取消）");
                        }
                    }));
            runOnUiThread(() -> {
                if (activePairApprovalWaitDialog == waitDialog) {
                    activePairApprovalWaitDialog = null;
                    activePairApprovalCancel = null;
                }
                try {
                    if (waitDialog.isShowing()) waitDialog.dismiss();
                } catch (Throwable ignored) {}
                if (isFinishing() || isDestroyed() || "cancelled".equals(res.status)) return;
                if (res.ok) {
                    String peer = !res.desktopName.isEmpty() ? res.desktopName : "电脑工作台";
                    exoSettingsOpen = false;
                    exoSettingsManualOverride = false;
                    refreshModelSpinner();
                    toast("✅ 已连上「" + peer + "」");
                    renderActiveTabPanel();
                } else if ("rejected".equals(res.status)) {
                    toastLong("❌ 电脑端已拒绝本次连接请求");
                } else if ("expired".equals(res.status)) {
                    toastLong("⏱ 等待电脑确认已超时，请重试或改用 6 位限时配对码");
                } else {
                    toastLong("⚠ 发起连接确认未成功：" + (res.error.isEmpty() ? "请确认电脑工作台已启动" : res.error));
                }
            });
        }, "sm_exo_dir_b_pair").start();
    }

    private void showEnterDesktopSixDigitCodeDialog(String targetUrlHint) {
        if (ConfigManager.isCleanShieldStealthActive(this)) {
            toastLong("🛡 当前处于防检测隐身模式，请先退出隐身后再配对");
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(6));

        TextView tvHint = new TextView(this);
        tvHint.setText("请输入电脑屏幕上显示的 6 位限时数字配对码（验证通过后自动交换安全连接密钥，无需手动复制长串密钥）：");
        tvHint.setTextColor(Color.parseColor("#CBD5E1"));
        tvHint.setTextSize(12f);
        tvHint.setPadding(0, 0, 0, dp(8));
        box.addView(tvHint);

        final EditText etCode = makeStyledEdit("", "例如 482916", false);
        etCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        etCode.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(6)});
        etCode.setTextSize(18f);
        etCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        box.addView(etCode);

        new AlertDialog.Builder(this)
                .setTitle("🔢 输入电脑的 6 位限时配对码")
                .setView(box)
                .setPositiveButton("立即验证连接", (d, w) -> {
                    String rawCode = etCode.getText().toString().replaceAll("\\s+", "");
                    if (!rawCode.matches("^\\d{6}$")) {
                        toastLong("请输入完整的 6 位数字配对码");
                        return;
                    }
                    submitDesktopSixDigitCodeAsync(targetUrlHint, rawCode);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void submitDesktopSixDigitCodeAsync(String targetUrlHint, String sixDigitCode) {
        toast("🔐 正在验证电脑 6 位限时配对码…");
        final Context appCtx = getApplicationContext();
        new Thread(() -> {
            String target = resolvePreferredDesktopTargetUrl(targetUrlHint);
            if (target.isEmpty()) {
                ExoRemoteClient.discoverDesktopExoUrl(appCtx);
                target = resolvePreferredDesktopTargetUrl(targetUrlHint);
            }
            if (target.isEmpty()) {
                final String guidance = ExoRemoteClient.buildScanNotFoundGuidance(
                        ExoRemoteClient.isMobileHotspotActive(appCtx));
                runOnUiThread(() -> {
                    if (!isFinishing() && !isDestroyed()) {
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("还没找到电脑")
                                .setMessage(guidance)
                                .setPositiveButton("知道了", null)
                                .setNeutralButton("💬 怎么连？问 AI", (d, w) -> askAiHowToConnectPc())
                                .show();
                    }
                });
                return;
            }
            exoDiscoveredTargetUrl = target;
            ExoRemoteClient.DesktopPairResult res =
                    ExoRemoteClient.pairWithDesktopCode(appCtx, target, sixDigitCode);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (res.ok) {
                    String peer = !res.desktopName.isEmpty() ? res.desktopName : "电脑工作台";
                    exoSettingsOpen = false;
                    exoSettingsManualOverride = false;
                    refreshModelSpinner();
                    toast("✅ 配对成功，已连上「" + peer + "」");
                    renderActiveTabPanel();
                } else {
                    String reason = res.error;
                    if ("invalid_pairing_code".equalsIgnoreCase(reason)) {
                        reason = "6 位配对码不正确，请核对电脑屏幕上的最新数字";
                    } else if ("pairing_code_expired".equalsIgnoreCase(reason)) {
                        reason = "电脑端 6 位配对码已过期，请在电脑上刷新后重试";
                    }
                    toastLong("❌ 配对未通过：" + (reason.isEmpty() ? "请重试" : reason));
                }
            });
        }, "sm_exo_dir_b_code").start();
    }

    private void showNextPendingIncomingPairRequestIfAny() {
        List<MobileCompanionServer.IncomingPairRequest> pending =
                MobileCompanionServer.listActivePendingPairRequests();
        if (pending != null && !pending.isEmpty()) {
            showIncomingPairApprovalDialog(pending.get(0));
        }
    }

    private void showIncomingPairApprovalDialog(final MobileCompanionServer.IncomingPairRequest req) {
        if (req == null) return;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (req.requestId.equals(activeIncomingPairDialogReqId)) return;
            activeIncomingPairDialogReqId = req.requestId;
            final String desktopLabel = (req.desktopName != null && !req.desktopName.trim().isEmpty())
                    ? req.desktopName.trim() : "电脑工作台";
            String msg = "🖥 电脑「" + desktopLabel + "」请求连接（核对码 " + req.verifyCode + "），是否允许？";
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("🖥 电脑连接确认")
                    .setMessage(msg)
                    .setPositiveButton("✅ 允许", (d, w) -> {
                        activeIncomingPairDialogReqId = "";
                        boolean ok = MobileCompanionServer.approveActivePairRequest(req.requestId);
                        if (ok) {
                            exoSettingsOpen = false;
                            exoSettingsManualOverride = false;
                            refreshModelSpinner();
                            toast("✅ 已允许「" + desktopLabel + "」连接");
                            if ("exo".equals(activeTab)) {
                                renderActiveTabPanel();
                            }
                        } else {
                            toastLong("⏱ 该连接请求已超时或失效，请在电脑端重新发起");
                        }
                    })
                    .setNegativeButton("❌ 拒绝", (d, w) -> {
                        activeIncomingPairDialogReqId = "";
                        MobileCompanionServer.rejectActivePairRequest(req.requestId);
                        toast("❌ 已拒绝「" + desktopLabel + "」的连接请求");
                    })
                    .setOnDismissListener(d -> {
                        if (req.requestId.equals(activeIncomingPairDialogReqId)) {
                            activeIncomingPairDialogReqId = "";
                        }
                    })
                    .show();
        });
    }

    private void askAiHowToConnectPc() {
        switchTab("chat");
        CommandCoordinator.dispatchLocalNoviceHelpAsync(
                this, SelfExplainGuide.CONNECT_PC_HELP_PROMPT);
    }

    private void renderExoUnpairedState() {
        LinearLayout card = makeCard(theme.card, theme.accent, theme.cornerRadiusDp);
        card.addView(makeSectionHeader("🔗 第 1 步：10 秒无线连上你的电脑（同 Wi-Fi 或手机开热点）"));

        TextView tvSub = new TextView(this);
        tvSub.setText("手机和电脑连同一个 Wi-Fi（或手机开热点给电脑）即可无线配对，支持 1 步弹窗点允许或 6 位限时码直连。");
        tvSub.setTextColor(Color.parseColor("#CBD5E1"));
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, dp(4), 0, dp(8));
        card.addView(tvSub);

        final TextView tvScanStatus = new TextView(this);
        tvScanStatus.setText("准备就绪：点左侧搜寻电脑，不会连点右侧直接问 AI");
        tvScanStatus.setTextColor(Color.parseColor("#94A3B8"));
        tvScanStatus.setTextSize(11.8f);
        tvScanStatus.setPadding(0, 0, 0, dp(8));

        LinearLayout scanActionRow = new LinearLayout(this);
        scanActionRow.setOrientation(LinearLayout.HORIZONTAL);
        scanActionRow.setBaselineAligned(false);
        scanActionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        srlp.setMargins(0, 0, 0, dp(8));
        scanActionRow.setLayoutParams(srlp);

        final Button btnAutoFind = makeActionBtn("📡 自动搜寻电脑", theme.accent, "#FFFFFF");
        applyBtnHeightSpec(btnAutoFind, 40, 8, 7);
        LinearLayout.LayoutParams aflp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.05f);
        aflp.setMarginEnd(dp(6));
        btnAutoFind.setLayoutParams(aflp);
        btnAutoFind.setOnClickListener(v -> {
            if (ConfigManager.isCleanShieldStealthActive(MainActivity.this)) {
                String stealthTip = "🛡 当前已开启防检测隐身模式，已停用所有网络探测（0 流量）。请先退出隐身后再搜寻电脑。";
                tvScanStatus.setText(stealthTip);
                tvScanStatus.setTextColor(Color.parseColor("#FBBF24"));
                toastLong(stealthTip);
                return;
            }
            tvScanStatus.setText("📡 正在搜寻同 Wi-Fi / 热点局域网中的电脑...");
            tvScanStatus.setTextColor(Color.parseColor("#38BDF8"));
            new Thread(() -> {
                ExoRemoteClient.discoverDesktopExoUrl(getApplicationContext());
                ExoRemoteClient.LiveConnectionProbe live =
                        ExoRemoteClient.probeLiveConnectionWithAutoHeal(getApplicationContext());
                final boolean isHotspot = ExoRemoteClient.isMobileHotspotActive(getApplicationContext());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    boolean hasToken = !ConfigManager.getHubToken(MainActivity.this).isEmpty();
                    if ("ONLINE".equals(live.status) && hasToken) {
                        String peer = !live.desktopName.isEmpty() ? live.desktopName : "电脑工作台";
                        toast("✅ 已连上「" + peer + "」");
                        refreshModelSpinner();
                        renderActiveTabPanel();
                        return;
                    }
                    if ("AUTH_REQUIRED".equals(live.status)) {
                        exoDiscoveredTargetUrl = !live.hubUrl.isEmpty()
                                ? live.hubUrl : ExoRemoteClient.getLastDiscoveredHubUrl();
                        String tip = "✅ 已找到同一网络里的电脑，点下方「🔗 请求电脑弹窗确认连接」或「🔢 输入电脑的 6 位限时配对码」即可连上";
                        tvScanStatus.setText(tip);
                        tvScanStatus.setTextColor(Color.parseColor("#4ADE80"));
                        toastLong(tip);
                        return;
                    }
                    btnAutoFind.setText("🔄 再搜一次");
                    String tip = ExoRemoteClient.buildScanNotFoundGuidance(isHotspot);
                    tvScanStatus.setText(tip);
                    tvScanStatus.setTextColor(Color.parseColor("#FBBF24"));
                    toastLong(tip);
                });
            }).start();
        });

        Button btnAskAiUnpaired = makeActionBtn("💬 怎么连？问 AI", "#13293D", "#7DD3FC");
        applyBtnHeightSpec(btnAskAiUnpaired, 40, 8, 7);
        btnAskAiUnpaired.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
        btnAskAiUnpaired.setOnClickListener(v -> askAiHowToConnectPc());

        scanActionRow.addView(btnAutoFind);
        scanActionRow.addView(btnAskAiUnpaired);
        card.addView(scanActionRow);
        card.addView(tvScanStatus);

        // 清爽聚焦 2 个零门槛主入口 + 本机 6 位限时码
        card.addView(buildZeroFrictionPairActionsCard(exoDiscoveredTargetUrl, true));

        Button btnCopyAiCard = makeActionBtn("📋 复制一句话，连电脑上的任意 AI（Claude / Cursor / 反重力等）", "#172536", "#38BDF8");
        btnCopyAiCard.setTextSize(12f);
        applyBtnHeightSpec(btnCopyAiCard, 40, 10, 8);
        LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        aclp.setMargins(0, dp(8), 0, dp(6));
        btnCopyAiCard.setLayoutParams(aclp);
        btnCopyAiCard.setOnClickListener(v -> {
            if (ConfigManager.isPartEnabled(this, "exo-remote")
                    && !ConfigManager.isCleanShieldStealthActive(this)) {
                MobileCompanionServer.ensureStarted(getApplicationContext());
            }
            copyPlainTextToClipboard("shellmind_ai_onboarding", buildAiOnboardingCardText(this),
                    "已复制，直接粘贴发给电脑上的任意 AI 就能连上手机");
        });
        card.addView(btnCopyAiCard);

        Button btnImportClip = makeActionBtn("📥 从剪贴板导入配对信息", "#1A2233", "#E2E8F0");
        btnImportClip.setTextSize(12f);
        applyBtnHeightSpec(btnImportClip, 38, 10, 7);
        LinearLayout.LayoutParams islp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        islp.setMargins(0, 0, 0, dp(8));
        btnImportClip.setLayoutParams(islp);
        btnImportClip.setOnClickListener(v -> openImportPairingDialog());
        card.addView(btnImportClip);

        // 32 位密钥框与手动 URL 收入折叠区（普通人全程不用看见 32 位乱码）
        Button btnToggleManual = makeActionBtn(
                (exoManualDrawerExpanded ? "▴ " : "▾ ") + "🔧 高级手动设置（开发者用）",
                "#141824", "#94A3B8");
        btnToggleManual.setTextSize(11.5f);
        applyBtnHeightSpec(btnToggleManual, 34, 10, 6);
        btnToggleManual.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnToggleManual.setOnClickListener(v -> {
            exoManualDrawerExpanded = !exoManualDrawerExpanded;
            renderActiveTabPanel();
        });
        card.addView(btnToggleManual);

        if (exoManualDrawerExpanded) {
            card.addView(buildDeveloperManualFieldsBox(false));
        }
        layoutTabPanel.addView(card);

        // Preview of 3 ways to collaborate once paired
        LinearLayout previewCard = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        previewCard.addView(makeSectionHeader("✨ 连上电脑后，你可以这样双向配合"));
        String[] ways = {
                "1. 手机遥控电脑与拍照传图\n躺在床头或出门在外，打字或说话让电脑做事；拍照片或选截图直接传到电脑预览窗口。",
                "2. 电脑借手机后台小屏幕查软件\n坐在电脑前对电脑 AI 开口，这台手机会在后台小屏幕（不打断当前屏幕）打开软件查好并把截图传回电脑。",
                "3. 手机聊天直接用电脑里的 AI\n不用单独给手机买模型密钥，网络受限时也能自动改由电脑端接力回答。"
        };
        for (String w : ways) {
            TextView tvWay = new TextView(this);
            tvWay.setText(w);
            tvWay.setTextColor(Color.parseColor("#CBD5E1"));
            tvWay.setTextSize(12f);
            tvWay.setPadding(0, dp(7), 0, dp(2));
            previewCard.addView(tvWay);
        }
        layoutTabPanel.addView(previewCard);
    }

    private void applyCardColors(LinearLayout card, String fillHex, String strokeHex) {
        if (card == null) return;
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(fillHex, Color.parseColor("#131A26")));
        gd.setStroke(dp(1), ThemeManager.parseColorSafe(strokeHex, Color.parseColor("#38BDF8")));
        gd.setCornerRadius(dp(theme.cornerRadiusDp));
        card.setBackground(gd);
    }

    private void renderExoPairedState() {
        // Live status banner starts neutral ("🔄 正在核实电脑连接…") until real single-source probe completes
        final LinearLayout headerStrip = makeCard("#131A26", "#38BDF8", theme.cornerRadiusDp);
        headerStrip.setOrientation(LinearLayout.HORIZONTAL);
        headerStrip.setBaselineAligned(false);
        headerStrip.setGravity(Gravity.CENTER_VERTICAL);
        headerStrip.setPadding(dp(12), dp(8), dp(10), dp(8));

        final TextView tvConnected = new TextView(this);
        tvConnected.setText("🔄 正在核实电脑连接…");
        tvConnected.setTextColor(Color.parseColor("#BAE6FD"));
        tvConnected.setTextSize(12.5f);
        tvConnected.setTypeface(null, Typeface.BOLD);
        tvConnected.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final Button btnConnSettings = makeActionBtn(exoSettingsOpen ? "✕ 收起" : "⚙ 连接设置", "#1E293B", "#E2E8F0");
        btnConnSettings.setTextSize(11.5f);
        applyBtnHeightSpec(btnConnSettings, 30, 10, 5);
        btnConnSettings.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        headerStrip.addView(tvConnected);
        headerStrip.addView(btnConnSettings);
        layoutTabPanel.addView(headerStrip);

        // 401 / AUTH_REQUIRED clean recovery card (2 zero-friction entries + own 6-digit timed code)
        final LinearLayout authRecoveryCard = makeCard("#241C0E", "#F59E0B", theme.cornerRadiusDp);
        authRecoveryCard.setVisibility(View.GONE);
        TextView tvAuthTip = new TextView(this);
        tvAuthTip.setText("🟠 已发现电脑端，需要重新确认配对授权（1 步点允许或输 6 位限时码即可）：");
        tvAuthTip.setTextColor(Color.parseColor("#FDE68A"));
        tvAuthTip.setTextSize(12f);
        tvAuthTip.setPadding(0, 0, 0, dp(8));
        authRecoveryCard.addView(tvAuthTip);
        authRecoveryCard.addView(buildZeroFrictionPairActionsCard(exoDiscoveredTargetUrl, false));
        layoutTabPanel.addView(authRecoveryCard);

        // Offline recovery banner (honest neutral gray when OFFLINE)
        final LinearLayout offlineRecoveryCard = makeCard("#181C24", "#475569", theme.cornerRadiusDp);
        offlineRecoveryCard.setVisibility(View.GONE);
        final TextView tvOfflineTip = new TextView(this);
        tvOfflineTip.setText("还没找到电脑。连同一 Wi-Fi、开热点或插数据线都能连，不会弄直接问 AI 就行。");
        tvOfflineTip.setTextColor(Color.parseColor("#CBD5E1"));
        tvOfflineTip.setTextSize(12f);
        tvOfflineTip.setPadding(0, 0, 0, dp(8));
        offlineRecoveryCard.addView(tvOfflineTip);

        LinearLayout offBtnRow = new LinearLayout(this);
        offBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        offBtnRow.setBaselineAligned(false);
        offBtnRow.setGravity(Gravity.CENTER_VERTICAL);
        offBtnRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        Button btnRediscoverProminent = makeActionBtn("🔄 再搜一次", theme.accent, "#FFFFFF");
        applyBtnHeightSpec(btnRediscoverProminent, 40, 8, 7);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rlp.setMarginEnd(dp(6));
        btnRediscoverProminent.setLayoutParams(rlp);
        Button btnAskAiOffline = makeActionBtn("💬 怎么连？问 AI", "#13293D", "#7DD3FC");
        applyBtnHeightSpec(btnAskAiOffline, 40, 8, 7);
        btnAskAiOffline.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.1f));
        btnAskAiOffline.setOnClickListener(v -> askAiHowToConnectPc());
        offBtnRow.addView(btnRediscoverProminent);
        offBtnRow.addView(btnAskAiOffline);
        offlineRecoveryCard.addView(offBtnRow);

        Button btnImportOff = makeActionBtn("📥 从剪贴板导入配对信息", "#1E293B", "#E2E8F0");
        btnImportOff.setTextSize(12f);
        applyBtnHeightSpec(btnImportOff, 36, 10, 7);
        LinearLayout.LayoutParams iolp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        iolp.setMargins(0, dp(6), 0, 0);
        btnImportOff.setLayoutParams(iolp);
        btnImportOff.setOnClickListener(v -> openImportPairingDialog());
        offlineRecoveryCard.addView(btnImportOff);
        layoutTabPanel.addView(offlineRecoveryCard);

        final LinearLayout cfgCard = makeCard(theme.card, "#38BDF8", theme.cornerRadiusDp);
        cfgCard.addView(makeSectionHeader("⚙ 连接与配对设置"));
        cfgCard.addView(buildManualConnectionForm(true));
        cfgCard.setVisibility(exoSettingsOpen ? View.VISIBLE : View.GONE);
        layoutTabPanel.addView(cfgCard);

        btnConnSettings.setOnClickListener(v -> {
            exoSettingsOpen = !exoSettingsOpen;
            exoSettingsManualOverride = true;
            cfgCard.setVisibility(exoSettingsOpen ? View.VISIBLE : View.GONE);
            btnConnSettings.setText(exoSettingsOpen ? "✕ 收起" : "⚙ 连接设置");
        });

        // Card 1: 手机遥控电脑干活 & 随手拍传电脑
        renderExoRemoteAndPhotoCard();

        // Card 2: 从电脑指挥这台手机后台查 App
        renderExoPhoneErrandCard();

        // Card 3: 手机日常聊天借用电脑大脑
        renderExoBrainShareCard();

        // Collapsed Bottom Drawer
        renderExoAdvancedDrawer();

        // 单源事件驱动探活：仅执行一次 probeLiveConnectionWithAutoHeal，拿到 statePayload 直接同时驱动顶部胶囊与下方动态卡片，根治“上绿下灰”！
        final java.util.function.Consumer<Boolean> runProbe = (rediscoverFirst) -> {
            final int gen = exoProbeGen.incrementAndGet();
            if (ConfigManager.isCleanShieldStealthActive(MainActivity.this)) {
                applyCardColors(headerStrip, "#181C24", "#64748B");
                tvConnected.setText("🛡 隐身模式已开启 · 已暂停网络探测（0 流量）");
                tvConnected.setTextColor(Color.parseColor("#CBD5E1"));
                authRecoveryCard.setVisibility(View.GONE);
                offlineRecoveryCard.setVisibility(View.GONE);
                String stealthMsg = "🛡 当前已开启防检测隐身模式，已停用所有网络探测与监听（0 流量）。如需恢复电脑联动，请先在「🎛 快捷操作」退出隐身模式。";
                exoLastDynSummary = stealthMsg;
                if (activeExoDynSummaryView != null) activeExoDynSummaryView.setText(stealthMsg);
                if (activeExoPendingQuestionsBox != null) activeExoPendingQuestionsBox.setVisibility(View.GONE);
                return;
            }
            applyCardColors(headerStrip, "#131A26", "#38BDF8");
            tvConnected.setText("🔄 正在核实电脑连接…");
            tvConnected.setTextColor(Color.parseColor("#BAE6FD"));
            if (activeExoDynSummaryView != null) {
                activeExoDynSummaryView.setText("🔄 正在核实电脑连接…");
            }
            new Thread(() -> {
                if (rediscoverFirst) {
                    ExoRemoteClient.discoverDesktopExoUrl(getApplicationContext());
                }
                ExoRemoteClient.LiveConnectionProbe live =
                        ExoRemoteClient.probeLiveConnectionWithAutoHeal(getApplicationContext());
                final boolean isHotspot = (!"ONLINE".equals(live.status) && rediscoverFirst)
                        && ExoRemoteClient.isMobileHotspotActive(getApplicationContext());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || !"exo".equals(activeTab)) return;
                    if (gen != exoProbeGen.get()) return;
                    String st = live != null && live.status != null ? live.status : "OFFLINE";
                    boolean hasToken = !ConfigManager.getHubToken(MainActivity.this).isEmpty();
                    if ("ONLINE".equals(st) && hasToken) {
                        String peerName = !live.desktopName.isEmpty()
                                ? live.desktopName
                                : ConfigManager.getHubDesktopName(MainActivity.this);
                        String displayPeer = !peerName.isEmpty() ? peerName : "电脑工作台";
                        applyCardColors(headerStrip, "#10251B", "#22C55E");
                        tvConnected.setText("🟢 已连上「" + displayPeer + "」"
                                + (live.viaReverseRelay ? "（反向通道在线）" : "（实时在线）"));
                        tvConnected.setTextColor(Color.parseColor("#4ADE80"));
                        authRecoveryCard.setVisibility(View.GONE);
                        offlineRecoveryCard.setVisibility(View.GONE);
                        if (!exoSettingsManualOverride) {
                            exoSettingsOpen = false;
                            cfgCard.setVisibility(View.GONE);
                            btnConnSettings.setText("⚙ 连接设置");
                        }
                        // 单源真值直接复用 live.probeStatus，绝不二次探活！
                        ExoRemoteClient.ProbeStatus ps = live.probeStatus;
                        lastExoProbeStatus = ps;
                        String summary = ps != null
                                ? formatHumanExoDynamics(ps)
                                : ("🟢 " + displayPeer + " 实时在线，随时待命接收指令。");
                        exoLastDynSummary = summary;
                        if (activeExoDynSummaryView != null) activeExoDynSummaryView.setText(summary);
                        if (activeExoPendingQuestionsBox != null) {
                            renderPendingQuestionsBox(activeExoPendingQuestionsBox, ps, activeExoDynSummaryView);
                        }
                        if (rediscoverFirst) {
                            toast("✅ 已连上「" + displayPeer + "」");
                        }
                    } else if ("AUTH_REQUIRED".equals(st) || ("ONLINE".equals(st) && !hasToken)) {
                        exoDiscoveredTargetUrl = !live.hubUrl.isEmpty()
                                ? live.hubUrl : ExoRemoteClient.getLastDiscoveredHubUrl();
                        applyCardColors(headerStrip, "#241C0E", "#F59E0B");
                        tvConnected.setText("🟠 已发现电脑，需重新确认配对");
                        tvConnected.setTextColor(Color.parseColor("#FBBF24"));
                        authRecoveryCard.setVisibility(View.VISIBLE);
                        offlineRecoveryCard.setVisibility(View.GONE);
                        cfgCard.setVisibility(View.GONE);
                        exoSettingsOpen = false;
                        btnConnSettings.setText("⚙ 连接设置");
                        String msg = "🟠 已发现电脑端，但本地连接授权需要更新。请点上方「🔗 请求电脑弹窗确认连接」或「🔢 输入电脑的 6 位限时配对码」1 步恢复。";
                        exoLastDynSummary = msg;
                        if (activeExoDynSummaryView != null) activeExoDynSummaryView.setText(msg);
                        if (activeExoPendingQuestionsBox != null) {
                            activeExoPendingQuestionsBox.setVisibility(View.GONE);
                        }
                        if (rediscoverFirst) {
                            toastLong("🟠 已发现电脑，请点击 1 步弹窗确认或输入 6 位限时码完成配对");
                        }
                    } else if ("UNPAIRED".equals(st) && !ConfigManager.isExoPaired(MainActivity.this)) {
                        renderActiveTabPanel();
                    } else {
                        String lastOnline = formatLastOnlineLabel(
                                ConfigManager.getHubLastOnlineAt(MainActivity.this),
                                System.currentTimeMillis());
                        applyCardColors(headerStrip, "#181C24", "#64748B");
                        tvConnected.setText("⚪ 电脑当前未连接" + (lastOnline.isEmpty() ? "" : (" · " + lastOnline)));
                        tvConnected.setTextColor(Color.parseColor("#CBD5E1"));
                        authRecoveryCard.setVisibility(View.GONE);
                        offlineRecoveryCard.setVisibility(View.VISIBLE);
                        String guidance = rediscoverFirst
                                ? ExoRemoteClient.buildScanNotFoundGuidance(isHotspot)
                                : ("⚪ 电脑当前未连接"
                                        + (lastOnline.isEmpty() ? "" : ("（" + lastOnline + "）"))
                                        + "。连同一 Wi-Fi、开热点或插数据线都能连，不会弄直接问 AI 就行。");
                        tvOfflineTip.setText(rediscoverFirst
                                ? guidance
                                : "还没找到电脑。连同一 Wi-Fi、开热点或插数据线都能连，不会弄直接问 AI 就行。");
                        exoLastDynSummary = guidance;
                        if (activeExoDynSummaryView != null) activeExoDynSummaryView.setText(guidance);
                        if (activeExoPendingQuestionsBox != null) {
                            activeExoPendingQuestionsBox.setVisibility(View.GONE);
                        }
                        if (rediscoverFirst) {
                            toastLong(guidance);
                        }
                    }
                });
            }).start();
        };

        activeExoProbeRunner = () -> runProbe.accept(false);
        btnRediscoverProminent.setOnClickListener(v -> runProbe.accept(true));
        runProbe.accept(false);
    }

    private LinearLayout buildDeveloperManualFieldsBox(boolean includeDisconnect) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(6), 0, 0);

        TextView tvDevNote = new TextView(this);
        tvDevNote.setText("仅开发者手动调试用；日常连接请优先使用上方的 1 步弹窗确认或 6 位限时配对码。");
        tvDevNote.setTextColor(Color.parseColor("#64748B"));
        tvDevNote.setTextSize(11f);
        tvDevNote.setPadding(0, 0, 0, dp(4));
        box.addView(tvDevNote);

        box.addView(makeFieldLabel("电脑端连接地址（选填，自动搜寻可留空）"));
        EditText etUrl = makeStyledEdit(ConfigManager.getHubUrl(this), "通常自动发现，无需手动填写", false);
        box.addView(etUrl);

        box.addView(makeFieldLabel("连接密钥（自动配对无需手动填）"));
        EditText etToken = makeStyledEdit(ConfigManager.getHubToken(this), "自动配对会自动写入，一般不用手填", true);
        box.addView(etToken);

        box.addView(makeFieldLabel("指定电脑文件夹（留空默认当前任务）"));
        EditText etWs = makeStyledEdit(ConfigManager.getHubWorkspace(this), "留空默认使用电脑当前打开的项目文件夹", false);
        box.addView(etWs);

        LinearLayout saveRow = new LinearLayout(this);
        saveRow.setOrientation(LinearLayout.HORIZONTAL);
        saveRow.setPadding(0, dp(8), 0, 0);
        addFlexBtn(saveRow, "💾 保存手动参数", theme.accent, "#FFFFFF", v -> {
            String rawToken = etToken.getText().toString().trim();
            if (rawToken.matches("^\\d{6}$")) {
                toastLong("检测到 6 位数字配对码，请点上方「🔢 输入电脑的 6 位限时配对码」完成交换，勿直接填入密钥框");
                return;
            }
            ConfigManager.saveExoPairing(this,
                    etUrl.getText().toString(), rawToken, etWs.getText().toString());
            exoSettingsManualOverride = false;
            if (!ConfigManager.isCleanShieldStealthActive(this)) {
                ExoRemoteClient.startOrEnsureMobileWorkerLoop(getApplicationContext());
            }
            refreshModelSpinner();
            toast("连接参数已保存");
            renderActiveTabPanel();
        });
        if (includeDisconnect) {
            addFlexBtn(saveRow, "🔓 断开配对", "#2D1820", "#F87171", v -> {
                ConfigManager.clearExoPairing(this);
                exoDiscoveredTargetUrl = "";
                exoSettingsOpen = false;
                exoSettingsManualOverride = false;
                exoAdvancedDrawerOpen = false;
                refreshModelSpinner();
                toast("已清除本地电脑配对参数");
                renderActiveTabPanel();
            });
        }
        box.addView(saveRow);
        return box;
    }

    private LinearLayout buildManualConnectionForm(boolean includePairedActions) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(0, dp(8), 0, 0);

        if (includePairedActions) {
            LinearLayout topTools = new LinearLayout(this);
            topTools.setOrientation(LinearLayout.HORIZONTAL);
            topTools.setPadding(0, 0, 0, dp(6));
            addFlexBtn(topTools, "📡 重新搜寻电脑", "#152936", "#38BDF8", v -> {
                if (activeExoProbeRunner != null) {
                    toast("📡 正在重新搜寻同网络电脑...");
                    new Thread(() -> {
                        ExoRemoteClient.discoverDesktopExoUrl(getApplicationContext());
                        runOnUiThread(() -> {
                            if (activeExoProbeRunner != null) activeExoProbeRunner.run();
                        });
                    }).start();
                }
            });
            addFlexBtn(topTools, "📥 剪贴板导入", "#1E293B", "#E2E8F0", v -> openImportPairingDialog());
            box.addView(topTools);

            LinearLayout pairQuickRow = new LinearLayout(this);
            pairQuickRow.setOrientation(LinearLayout.HORIZONTAL);
            pairQuickRow.setPadding(0, 0, 0, dp(6));
            addFlexBtn(pairQuickRow, "🔗 请求弹窗确认", "#162A22", "#4ADE80",
                    v -> startDirectionBApprovalFlow(exoDiscoveredTargetUrl));
            addFlexBtn(pairQuickRow, "🔢 输电脑 6 位码", "#172536", "#38BDF8",
                    v -> showEnterDesktopSixDigitCodeDialog(exoDiscoveredTargetUrl));
            box.addView(pairQuickRow);

            LinearLayout pairBar = new LinearLayout(this);
            pairBar.setOrientation(LinearLayout.HORIZONTAL);
            pairBar.setBaselineAligned(false);
            pairBar.setGravity(Gravity.CENTER_VERTICAL);
            pairBar.setPadding(0, dp(2), 0, dp(6));
            final TextView tvCodeInline = new TextView(this);
            tvCodeInline.setText("本机 6 位限时码：" + ConfigManager.getOrCreateCompanionPairCode(this));
            tvCodeInline.setTextColor(Color.parseColor("#38BDF8"));
            tvCodeInline.setTextSize(12.5f);
            tvCodeInline.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            tvCodeInline.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button btnReCode = makeActionBtn("刷新码", "#1E293B", "#38BDF8");
            btnReCode.setTextSize(11f);
            applyBtnHeightSpec(btnReCode, 30, 10, 5);
            btnReCode.setMinWidth(dp(60));
            btnReCode.setMinimumWidth(dp(60));
            btnReCode.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            btnReCode.setOnClickListener(v -> {
                String nc = ConfigManager.regenerateHubPairCode(MainActivity.this);
                tvCodeInline.setText("本机 6 位限时码：" + nc);
            });
            pairBar.addView(tvCodeInline);
            pairBar.addView(btnReCode);
            box.addView(pairBar);

            LinearLayout utilRow = new LinearLayout(this);
            utilRow.setOrientation(LinearLayout.HORIZONTAL);
            utilRow.setPadding(0, 0, 0, dp(6));
            addFlexBtn(utilRow, "📋 复制电脑 AI 连接话术", "#172536", "#38BDF8", v -> copyPlainTextToClipboard(
                    "shellmind_ai_onboarding",
                    buildAiOnboardingCardText(this),
                    "已复制，直接粘贴发给电脑上的任意 AI 就能连上手机"));
            addFlexBtn(utilRow, "🔓 断开配对", "#2D1820", "#F87171", v -> {
                ConfigManager.clearExoPairing(this);
                exoDiscoveredTargetUrl = "";
                exoSettingsOpen = false;
                exoSettingsManualOverride = false;
                exoAdvancedDrawerOpen = false;
                refreshModelSpinner();
                toast("已清除本地电脑配对参数");
                renderActiveTabPanel();
            });
            box.addView(utilRow);
        }

        // 把 32 位密钥框与手动 URL 收入折叠区（普通人全程不用看见 32 位乱码）
        final LinearLayout devFields = buildDeveloperManualFieldsBox(false);
        devFields.setVisibility(exoDevManualExpanded ? View.VISIBLE : View.GONE);
        final Button btnDevToggle = makeActionBtn(
                (exoDevManualExpanded ? "▴ " : "▾ ") + "🔧 高级手动设置（开发者用）",
                "#141824", "#94A3B8");
        btnDevToggle.setTextSize(11.5f);
        applyBtnHeightSpec(btnDevToggle, 34, 10, 6);
        btnDevToggle.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnDevToggle.setOnClickListener(v -> {
            exoDevManualExpanded = !exoDevManualExpanded;
            devFields.setVisibility(exoDevManualExpanded ? View.VISIBLE : View.GONE);
            btnDevToggle.setText((exoDevManualExpanded ? "▴ " : "▾ ") + "🔧 高级手动设置（开发者用）");
        });
        box.addView(btnDevToggle);
        box.addView(devFields);

        Button btnGetExo = makeActionBtn("🌐 获取电脑端协同工作台 ↗", "#182234", "#38BDF8");
        btnGetExo.setTextSize(11.5f);
        applyBtnHeightSpec(btnGetExo, 34, 10, 6);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        glp.setMargins(0, dp(8), 0, 0);
        btnGetExo.setLayoutParams(glp);
        btnGetExo.setOnClickListener(v -> {
            String url = "https://github.com/WeiQiLuo-HIAS/dsh-exoskeleton";
            try {
                startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(url)));
            } catch (Throwable t) {
                toastLong("请用浏览器打开: " + url);
            }
        });
        box.addView(btnGetExo);
        return box;
    }

    private void renderExoRemoteAndPhotoCard() {
        LinearLayout card = makeCard(theme.card, theme.accent, theme.cornerRadiusDp);
        card.addView(makeSectionHeader("📱 手机遥控电脑干活 & 随手拍传电脑"));

        TextView tvGuide = new TextView(this);
        tvGuide.setText("直接在这里打字或说话给电脑派活；也可以拍下手写草图、白板笔记或报错画面，照片会直接传到电脑预览窗口并通知电脑助手处理。");
        tvGuide.setTextColor(Color.parseColor("#CBD5E1"));
        tvGuide.setTextSize(12f);
        tvGuide.setPadding(0, dp(4), 0, dp(8));
        card.addView(tvGuide);

        LinearLayout inputRow = new LinearLayout(this);
        inputRow.setOrientation(LinearLayout.HORIZONTAL);
        inputRow.setBaselineAligned(false);
        inputRow.setGravity(Gravity.CENTER_VERTICAL);
        inputRow.setPadding(0, 0, 0, dp(8));

        final EditText etRemote = makeStyledEdit(exoRemoteInputDraft,
                "给电脑下指令，如：帮我跑下测试 / 按刚拍的草图改界面…", false);
        etRemote.setSingleLine(false);
        etRemote.setMaxLines(3);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        rlp.setMarginEnd(dp(6));
        etRemote.setLayoutParams(rlp);
        etRemote.addTextChangedListener(new android.text.TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                exoRemoteInputDraft = s != null ? s.toString() : "";
            }
            @Override public void afterTextChanged(android.text.Editable s) {}
        });

        final Button btnMicRemote = makeActionBtn("🎙", "#182420", "#4ADE80");
        btnMicRemote.setTextSize(15f);
        applyBtnHeightSpec(btnMicRemote, 40, 8, 6);
        btnMicRemote.setMinWidth(dp(40));
        btnMicRemote.setMinimumWidth(dp(40));
        btnMicRemote.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        inputRow.addView(etRemote);
        inputRow.addView(btnMicRemote);
        card.addView(inputRow);

        // Live dynamic & pending question container inside Card 1
        final LinearLayout dynBox = makeCard("#0E1420", "#22304A", 10);
        LinearLayout dynHeader = new LinearLayout(this);
        dynHeader.setOrientation(LinearLayout.HORIZONTAL);
        dynHeader.setBaselineAligned(false);
        dynHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvDynTitle = new TextView(this);
        tvDynTitle.setText("📺 电脑当前动态 & 待你拍板");
        tvDynTitle.setTextColor(Color.parseColor("#38BDF8"));
        tvDynTitle.setTextSize(12.5f);
        tvDynTitle.setTypeface(null, Typeface.BOLD);
        tvDynTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btnRefreshDyn = makeActionBtn("🔄 刷新动态", "#182234", "#38BDF8");
        btnRefreshDyn.setTextSize(11f);
        applyBtnHeightSpec(btnRefreshDyn, 30, 10, 5);
        btnRefreshDyn.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dynHeader.addView(tvDynTitle);
        dynHeader.addView(btnRefreshDyn);
        dynBox.addView(dynHeader);

        final TextView tvDynSummary = new TextView(this);
        tvDynSummary.setText(exoLastDynSummary.isEmpty() ? "🔄 正在核实电脑连接…" : exoLastDynSummary);
        tvDynSummary.setTextColor(Color.parseColor("#E2E8F0"));
        tvDynSummary.setTextSize(12f);
        tvDynSummary.setPadding(0, dp(6), 0, dp(2));
        dynBox.addView(tvDynSummary);
        activeExoDynSummaryView = tvDynSummary;

        final LinearLayout boxPendingQuestions = new LinearLayout(this);
        boxPendingQuestions.setOrientation(LinearLayout.VERTICAL);
        boxPendingQuestions.setVisibility(View.GONE);
        dynBox.addView(boxPendingQuestions);
        activeExoPendingQuestionsBox = boxPendingQuestions;

        btnMicRemote.setOnClickListener(v -> startExoVoiceRemoteCapture(etRemote, btnMicRemote, tvDynSummary));

        LinearLayout actionRow1 = new LinearLayout(this);
        actionRow1.setOrientation(LinearLayout.HORIZONTAL);
        actionRow1.setPadding(0, 0, 0, dp(6));
        addFlexBtn(actionRow1, "🚀 发给电脑立即执行", theme.accent, "#FFFFFF", v -> {
            String cmd = etRemote.getText().toString().trim();
            if (cmd.isEmpty()) {
                Toast.makeText(getApplicationContext(), "请先输入或说出要让电脑执行的指令", Toast.LENGTH_SHORT).show();
                return;
            }
            etRemote.setText("");
            exoRemoteInputDraft = "";
            tvDynSummary.setText("⏳ 正在发往电脑立即执行：" + cmd);
            new Thread(() -> {
                HarnessSessionStore.SessionMeta meta =
                        HarnessSessionStore.ensureActiveSession(getApplicationContext());
                ExoRemoteClient.DelegateResult dr = ExoRemoteClient.delegateEngineeringCommandToExo(
                        getApplicationContext(), cmd, meta.id, meta.title);
                handleCard1DelegateResult(meta.id, dr, tvDynSummary, true, true);
            }).start();
        });
        addFlexBtn(actionRow1, "📝 记入电脑待办草稿", "#13232C", "#38BDF8", v -> {
            String draft = etRemote.getText().toString().trim();
            if (!draft.isEmpty()) {
                etRemote.setText("");
                exoRemoteInputDraft = "";
                sendPrefixedExoCommandAsync("草稿：", draft, tvDynSummary);
            } else {
                dispatchExoQuickPrefixedCommand(
                        "草稿：",
                        "📝 记入电脑待办草稿",
                        "输入想记下的想法或待办事项，会直接保存到电脑端",
                        tvDynSummary);
            }
        });
        card.addView(actionRow1);

        LinearLayout actionRow2 = new LinearLayout(this);
        actionRow2.setOrientation(LinearLayout.HORIZONTAL);
        actionRow2.setPadding(0, 0, 0, dp(8));
        addFlexBtn(actionRow2, "📷 拍照传到电脑窗口", "#162A22", "#4ADE80",
                v -> launchCameraCapture(CAMERA_MODE_EXO));
        addFlexBtn(actionRow2, "🖼 选相册图传电脑", "#1E2538", "#CBD5E1", v -> {
            pendingSandboxUploadAfterPick = true;
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.setType("image/*");
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(pick, "选择要传给电脑的图片"), REQ_PICK_IMAGE);
        });
        card.addView(actionRow2);
        card.addView(dynBox);
        layoutTabPanel.addView(card);

        btnRefreshDyn.setOnClickListener(v -> {
            if (activeExoProbeRunner != null) {
                activeExoProbeRunner.run();
            } else {
                tvDynSummary.setText("🔄 正在核实电脑连接…");
                new Thread(() -> {
                    ExoRemoteClient.ProbeStatus ps = ExoRemoteClient.probeAndFetchState(getApplicationContext(), false);
                    String summary = formatHumanExoDynamics(ps);
                    runOnUiThread(() -> {
                        lastExoProbeStatus = ps;
                        exoLastDynSummary = summary;
                        tvDynSummary.setText(summary);
                        renderPendingQuestionsBox(boxPendingQuestions, ps, tvDynSummary);
                    });
                }).start();
            }
        });
    }

    private void renderExoPhoneErrandCard() {
        LinearLayout card = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        card.addView(makeSectionHeader("💻 从电脑指挥这台手机后台查 App"));

        TextView tvGuide = new TextView(this);
        tvGuide.setText("不用碰手机，坐在电脑前对电脑 AI 说下面这类话，这台手机会在后台小屏幕（不打断当前屏幕）打开软件查好并把截图传回电脑：");
        tvGuide.setTextColor(Color.parseColor("#CBD5E1"));
        tvGuide.setTextSize(12f);
        tvGuide.setPadding(0, dp(4), 0, dp(8));
        card.addView(tvGuide);

        final String ex1 = "用我连着的手机在后台打开【某应用】搜一下【关键词】，把结果和截图带回来";
        final String ex2 = "在手机后台打开指定页面，截张真机画面传回电脑预览窗口核对排版";

        Button btnEx1 = makeActionBtn("📋 示例 1：“" + ex1 + "”", "#151B28", "#93C5FD");
        btnEx1.setTextSize(11.5f);
        btnEx1.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btnEx1.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams e1lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        e1lp.setMargins(0, 0, 0, dp(6));
        btnEx1.setLayoutParams(e1lp);
        btnEx1.setOnClickListener(v -> copyPlainTextToClipboard("exo_errand_1", ex1, "已复制示例话术 1，可直接发给电脑 AI"));
        card.addView(btnEx1);

        Button btnEx2 = makeActionBtn("📋 示例 2：“" + ex2 + "”", "#151B28", "#93C5FD");
        btnEx2.setTextSize(11.5f);
        btnEx2.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btnEx2.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams e2lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        e2lp.setMargins(0, 0, 0, dp(8));
        btnEx2.setLayoutParams(e2lp);
        btnEx2.setOnClickListener(v -> copyPlainTextToClipboard("exo_errand_2", ex2, "已复制示例话术 2，可直接发给电脑 AI"));
        card.addView(btnEx2);

        boolean bgReady = PrivilegeExecutor.isShizukuGranted();
        if (bgReady) {
            TextView tvReady = new TextView(this);
            tvReady.setText("✅ 本机后台小屏幕已就绪（在后台查软件，不打断当前屏幕）");
            tvReady.setTextColor(Color.parseColor("#4ADE80"));
            tvReady.setTextSize(12f);
            tvReady.setTypeface(null, Typeface.BOLD);
            tvReady.setBackgroundColor(Color.parseColor("#11261C"));
            tvReady.setPadding(dp(10), dp(8), dp(10), dp(8));
            card.addView(tvReady);
        } else {
            Button btnEnableBg = makeActionBtn("👉 去开启后台小屏幕（后台查软件不打断当前屏幕）", "#291E12", "#FBBF24");
            btnEnableBg.setTextSize(12f);
            applyBtnHeightSpec(btnEnableBg, 38, 10, 7);
            btnEnableBg.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            btnEnableBg.setOnClickListener(v -> {
                switchTab("console");
                toastLong("请前往「🎛 快捷操作」点击「本机无线调试唤醒」或「纯手机 6 位码配对」开启后台小屏幕");
            });
            card.addView(btnEnableBg);
        }
        layoutTabPanel.addView(card);
    }

    private void renderExoBrainShareCard() {
        LinearLayout card = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        card.addView(makeSectionHeader("🖥 手机聊天直接用电脑里的 AI（手机不用买密钥）"));

        String desc = "在「💬 AI 对话」聊天时，可以选优先用电脑里的 AI，或者优先用手机模型并在网络受限时自动改由电脑端接力。";
        TextView tvDesc = new TextView(this);
        tvDesc.setText(desc);
        tvDesc.setTextColor(Color.parseColor("#94A3B8"));
        tvDesc.setTextSize(11.5f);
        tvDesc.setPadding(0, dp(4), 0, dp(6));
        card.addView(tvDesc);

        String curRoute = ConfigManager.getExoRouteMode(this);
        String effectiveChip = "prefer_exo".equals(curRoute) ? "prefer_exo" : "auto";
        String[][] routeOptions = {
                {"prefer_exo", "🖥 优先用电脑里的 AI（免密钥）"},
                {"auto", "📱 优先手机（失败转电脑）"}
        };
        addSelectableChipRow(card, routeOptions, effectiveChip, val -> {
            ConfigManager.setExoRouteMode(MainActivity.this, val);
            refreshModelSpinner();
            renderActiveTabPanel();
        });
        layoutTabPanel.addView(card);
    }

    private void renderExoAdvancedDrawer() {
        Button btnToggleAdv = makeActionBtn(
                (exoAdvancedDrawerOpen ? "▴ 收起进阶控制" : "▾ 展开进阶控制：找电脑特定角色单聊 / 算力档位 / 连接设置"),
                "#141824", "#94A3B8");
        btnToggleAdv.setTextSize(11.5f);
        applyBtnHeightSpec(btnToggleAdv, 36, 10, 7);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        tlp.setMargins(0, dp(4), 0, dp(6));
        btnToggleAdv.setLayoutParams(tlp);
        btnToggleAdv.setOnClickListener(v -> {
            exoAdvancedDrawerOpen = !exoAdvancedDrawerOpen;
            renderActiveTabPanel();
        });
        layoutTabPanel.addView(btnToggleAdv);

        if (!exoAdvancedDrawerOpen) {
            return;
        }

        // 1. 4-tier selector & context mode
        LinearLayout tierCard = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        tierCard.addView(makeSectionHeader("⚡ 电脑端算力档位与工作模式"));

        tierCard.addView(makeFieldLabel("算力档位"));
        String curTier = ConfigManager.getExoPreferredTier(this);
        String[][] tierOptions = {
                {"auto", "自动选择"},
                {"l1_web", "快速草稿"},
                {"errand_no_qa", "快速查信息"},
                {"l3_main", "仔细想一想"}
        };
        addSelectableChipRow(tierCard, tierOptions, curTier, val -> {
            ConfigManager.setExoPreferredTier(MainActivity.this, val);
            renderActiveTabPanel();
        });

        tierCard.addView(makeFieldLabel("工作上下文模式"));
        String curCtxMode = ConfigManager.getExoContextMode(this);
        String[][] ctxOptions = {
                {"life", "🏠 日常生活"},
                {"engineering", "🛠 代码工程"}
        };
        addSelectableChipRow(tierCard, ctxOptions, curCtxMode, val -> {
            ConfigManager.setExoContextMode(MainActivity.this, val);
            renderActiveTabPanel();
        });
        layoutTabPanel.addView(tierCard);

        // 2. Role dialogue (总指挥 / 外勤跑腿 / 独立质检, optional ticketId hidden behind toggle)
        LinearLayout dlgCard = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        dlgCard.addView(makeSectionHeader("🎭 找电脑特定角色单聊"));

        String[][] roleChips = {
                {"@coordinator", "电脑助手"},
                {"@worker.errand", "后台跑腿"},
                {"@qa.blackbox", "结果核对"}
        };
        addSelectableChipRow(dlgCard, roleChips, exoRoleTargetDraft, val -> {
            exoRoleTargetDraft = val;
            renderActiveTabPanel();
        });

        final EditText etDialogueMsg = makeStyledEdit("", "输入发给该角色的消息...", false);
        etDialogueMsg.setSingleLine(false);
        etDialogueMsg.setMinLines(2);
        etDialogueMsg.setMaxLines(4);
        dlgCard.addView(etDialogueMsg);

        final EditText etTicketId = makeStyledEdit(exoTicketDraft, "可选：指定工单编号（一般留空即可）", false);
        etTicketId.setVisibility(exoTicketDraft.isEmpty() ? View.GONE : View.VISIBLE);
        Button btnShowTicket = makeActionBtn(
                etTicketId.getVisibility() == View.VISIBLE ? "▴ 隐藏可选工单编号" : "▸ 指定工单编号（可选）",
                "#151822", "#64748B");
        btnShowTicket.setTextSize(11f);
        applyBtnHeightSpec(btnShowTicket, 30, 10, 5);
        LinearLayout.LayoutParams stlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        stlp.setMargins(0, dp(6), 0, dp(4));
        btnShowTicket.setLayoutParams(stlp);
        btnShowTicket.setOnClickListener(v -> {
            boolean vis = etTicketId.getVisibility() == View.VISIBLE;
            etTicketId.setVisibility(vis ? View.GONE : View.VISIBLE);
            btnShowTicket.setText(vis ? "▸ 指定工单编号（可选）" : "▴ 隐藏可选工单编号");
        });
        dlgCard.addView(btnShowTicket);
        dlgCard.addView(etTicketId);

        final TextView tvDialogueFeed = new TextView(this);
        tvDialogueFeed.setText(exoDialogueFeedCache);
        tvDialogueFeed.setTextColor(Color.parseColor("#CBD5E1"));
        tvDialogueFeed.setTextSize(11.5f);
        tvDialogueFeed.setTextIsSelectable(true);
        tvDialogueFeed.setBackgroundColor(Color.parseColor("#0D111A"));
        tvDialogueFeed.setPadding(dp(10), dp(8), dp(10), dp(8));

        LinearLayout dlgBtnRow = new LinearLayout(this);
        dlgBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        dlgBtnRow.setPadding(0, dp(8), 0, dp(8));
        addFlexBtn(dlgBtnRow, "📤 发送消息", theme.accent, "#FFFFFF", v -> {
            String ticket = etTicketId.getText().toString().trim();
            exoTicketDraft = ticket;
            String msg = etDialogueMsg.getText().toString().trim();
            if (msg.isEmpty()) {
                Toast.makeText(getApplicationContext(), "请先输入消息内容", Toast.LENGTH_SHORT).show();
                return;
            }
            String roleDisplay = "@worker.errand".equals(exoRoleTargetDraft)
                    ? "后台跑腿"
                    : ("@qa.blackbox".equals(exoRoleTargetDraft) ? "结果核对" : "电脑助手");
            tvDialogueFeed.setText("⏳ 正在发给电脑端「" + roleDisplay + "」…");
            new Thread(() -> {
                JSONObject sendRes = ExoRemoteClient.sendRoleDialogue(
                        getApplicationContext(), exoRoleTargetDraft, msg, ticket, false);
                JSONObject listRes = sendRes.optBoolean("ok", false)
                        ? ExoRemoteClient.fetchRoleDialogue(getApplicationContext(), exoRoleTargetDraft, ticket, 30)
                        : null;
                String formatted = (listRes != null && listRes.optBoolean("ok", false))
                        ? formatDialogueFeed(listRes)
                        : formatDialogueFeed(sendRes);
                runOnUiThread(() -> {
                    exoDialogueFeedCache = formatted;
                    tvDialogueFeed.setText(formatted);
                    if (sendRes.optBoolean("ok", false)) {
                        etDialogueMsg.setText("");
                        Toast.makeText(getApplicationContext(), "消息已投递", Toast.LENGTH_SHORT).show();
                    }
                });
            }).start();
        });
        addFlexBtn(dlgBtnRow, "🔄 刷新对话流", "#1E293B", "#38BDF8", v -> {
            String ticket = etTicketId.getText().toString().trim();
            exoTicketDraft = ticket;
            tvDialogueFeed.setText("⏳ 正在拉取角色对话流...");
            new Thread(() -> {
                JSONObject listRes = ExoRemoteClient.fetchRoleDialogue(
                        getApplicationContext(), exoRoleTargetDraft, ticket, 30);
                String formatted = formatDialogueFeed(listRes);
                runOnUiThread(() -> {
                    exoDialogueFeedCache = formatted;
                    tvDialogueFeed.setText(formatted);
                });
            }).start();
        });
        dlgCard.addView(dlgBtnRow);
        dlgCard.addView(tvDialogueFeed);
        layoutTabPanel.addView(dlgCard);

        // 3. Connection & Pairing settings inside drawer
        LinearLayout advConnCard = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        advConnCard.addView(makeSectionHeader("🔗 连接与配对设置"));
        advConnCard.addView(buildManualConnectionForm(true));
        layoutTabPanel.addView(advConnCard);
    }

    private void renderPendingQuestionsBox(
            LinearLayout container, ExoRemoteClient.ProbeStatus ps, TextView tvDynSummary) {
        container.removeAllViews();
        boolean hasRenderable = false;

        // 0. If a previous photo uploaded but coordinator wake failed, surface an honest retry button
        if (lastFailedPhotoWakePrompt != null && !lastFailedPhotoWakePrompt.isEmpty()) {
            hasRenderable = true;
            LinearLayout retryCard = makeCard("#24190E", "#F59E0B", 8);
            TextView tvWarn = new TextView(this);
            tvWarn.setText("⚠ 照片已传到电脑预览窗口，但暂未通知电脑助手"
                    + (lastFailedPhotoWakeError.isEmpty() ? "" : "（" + lastFailedPhotoWakeError + "）"));
            tvWarn.setTextColor(Color.parseColor("#FDE68A"));
            tvWarn.setTextSize(12f);
            tvWarn.setPadding(0, 0, 0, dp(6));
            retryCard.addView(tvWarn);

            Button btnRetryWake = makeActionBtn("🔄 重试通知电脑助手", "#B45309", "#FFFFFF");
            btnRetryWake.setTextSize(12f);
            applyBtnHeightSpec(btnRetryWake, 36, 10, 6);
            btnRetryWake.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            btnRetryWake.setOnClickListener(v -> {
                btnRetryWake.setEnabled(false);
                btnRetryWake.setText("⏳ 正在重试通知电脑助手…");
                retryPhotoCoordinatorWakeAsync(lastFailedPhotoWakePrompt, tvDynSummary, container, ps);
            });
            retryCard.addView(btnRetryWake);
            container.addView(retryCard);
        }

        ExoRemoteClient.RemoteStateSnapshot snap = (ps != null && ps.statePayload != null)
                ? ExoRemoteClient.parseRemoteState(ps.statePayload)
                : null;

        // 1. Render pending approvals from /remote/state AND live push queue (dedup by approvalId)
        java.util.LinkedHashMap<String, JSONObject> approvalsById = new java.util.LinkedHashMap<>();
        if (snap != null) {
            for (JSONObject a : snap.pendingApprovals) {
                if (a == null) continue;
                String aid = a.optString("approvalId", a.optString("id", "")).trim();
                if (!aid.isEmpty()) approvalsById.put(aid, a);
            }
        }
        for (CommandCoordinator.RealtimeApprovalRequest r : CommandCoordinator.getActiveApprovalRequests()) {
            if (r != null && !r.approvalId.isEmpty() && !approvalsById.containsKey(r.approvalId)) {
                approvalsById.put(r.approvalId, r.toJson());
            }
        }
        for (JSONObject apr : approvalsById.values()) {
            final String aid = apr.optString("approvalId", apr.optString("id", "")).trim();
            if (aid.isEmpty()) continue;
            hasRenderable = true;
            String risk = apr.optString("riskLevel", apr.optString("risk", "")).trim();
            String summary = apr.optString("approvalSummary",
                    apr.optString("summary",
                            apr.optString("command",
                                    apr.optString("title", "电脑端请求执行敏感操作")))).trim();
            String reason = apr.optString("humanReason", apr.optString("reason", "")).trim();
            final String origPrompt = apr.optString("originalPrompt", "").trim();

            LinearLayout aCard = makeCard("#241317", "#EF4444", 8);
            TextView tvTitle = new TextView(this);
            tvTitle.setText("🛡 待你审批" + (risk.isEmpty() ? "" : " [" + risk + "]") + "：" + summary);
            tvTitle.setTextColor(Color.parseColor("#FCA5A5"));
            tvTitle.setTextSize(12.5f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setPadding(0, 0, 0, dp(4));
            aCard.addView(tvTitle);

            if (!reason.isEmpty() && !reason.equals(summary)) {
                TextView tvReason = new TextView(this);
                tvReason.setText(reason);
                tvReason.setTextColor(Color.parseColor("#E2E8F0"));
                tvReason.setTextSize(11.5f);
                tvReason.setPadding(0, 0, 0, dp(6));
                aCard.addView(tvReason);
            }

            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setBaselineAligned(false);
            btnRow.setGravity(Gravity.CENTER_VERTICAL);
            btnRow.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            Button btnApprove = makeActionBtn("✅ 允许本次执行", "#166534", "#FFFFFF");
            btnApprove.setTextSize(11.5f);
            applyBtnHeightSpec(btnApprove, 36, 8, 6);
            LinearLayout.LayoutParams lpA = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            lpA.setMarginEnd(dp(6));
            btnApprove.setLayoutParams(lpA);

            Button btnReject = makeActionBtn("❌ 拒绝并拦截", "#7F1D1D", "#FFFFFF");
            btnReject.setTextSize(11.5f);
            applyBtnHeightSpec(btnReject, 36, 8, 6);
            btnReject.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            btnApprove.setOnClickListener(v -> {
                btnApprove.setEnabled(false);
                btnReject.setEnabled(false);
                btnApprove.setText("⏳ 批准中…");
                ExoRemoteClient.approveRemoteActionAsync(MainActivity.this, aid, true, (resp, expired) ->
                        new Thread(() -> {
                            ExoRemoteClient.ProbeStatus nextPs =
                                    ExoRemoteClient.probeAndFetchState(getApplicationContext(), false);
                            String nextSummary = formatHumanExoDynamics(nextPs);
                            runOnUiThread(() -> {
                                lastExoProbeStatus = nextPs;
                                exoLastDynSummary = nextSummary;
                                if (tvDynSummary != null) tvDynSummary.setText(nextSummary);
                                renderPendingQuestionsBox(container, nextPs, tvDynSummary);
                                if (expired) {
                                    if (!origPrompt.isEmpty()) {
                                        Toast.makeText(getApplicationContext(),
                                                "⏱ 审批已超时，正在自动带一次性授权重跑…", Toast.LENGTH_LONG).show();
                                        CommandCoordinator.dispatchRecoveryToExoAsync(
                                                MainActivity.this, origPrompt, "✅ 审批超时自动续跑",
                                                false, false, true, false);
                                    } else {
                                        Toast.makeText(getApplicationContext(),
                                                "⏱ 该审批已超时失效，已自动清理", Toast.LENGTH_LONG).show();
                                    }
                                } else if (resp != null && resp.optBoolean("ok", false)) {
                                    Toast.makeText(getApplicationContext(), "✅ 已允许本次执行", Toast.LENGTH_SHORT).show();
                                } else {
                                    String err = resp != null ? resp.optString("error", "审批请求失败") : "审批请求失败";
                                    Toast.makeText(getApplicationContext(), "⚠ " + err, Toast.LENGTH_LONG).show();
                                }
                            });
                        }).start());
            });

            btnReject.setOnClickListener(v -> {
                btnApprove.setEnabled(false);
                btnReject.setEnabled(false);
                btnReject.setText("⏳ 拦截中…");
                ExoRemoteClient.approveRemoteActionAsync(MainActivity.this, aid, false, (resp, expired) ->
                        new Thread(() -> {
                            ExoRemoteClient.ProbeStatus nextPs =
                                    ExoRemoteClient.probeAndFetchState(getApplicationContext(), false);
                            String nextSummary = formatHumanExoDynamics(nextPs);
                            runOnUiThread(() -> {
                                lastExoProbeStatus = nextPs;
                                exoLastDynSummary = nextSummary;
                                if (tvDynSummary != null) tvDynSummary.setText(nextSummary);
                                renderPendingQuestionsBox(container, nextPs, tvDynSummary);
                                Toast.makeText(getApplicationContext(),
                                        expired ? "⏱ 该审批已过期并清理" : "❌ 已拒绝并拦截本次执行",
                                        Toast.LENGTH_SHORT).show();
                            });
                        }).start());
            });

            btnRow.addView(btnApprove);
            btnRow.addView(btnReject);
            aCard.addView(btnRow);
            container.addView(aCard);
        }

        // 2. Render pending questions from board.questions[] / openQuestion / events[]
        if (snap != null) {
            for (JSONObject q : snap.pendingQuestions) {
                if (q == null) continue;
                final String qid = q.optString("questionId", q.optString("id", "")).trim();
                String prompt = q.optString("question", q.optString("title", "电脑端有决策需要你拍板")).trim();
                JSONArray opts = q.optJSONArray("options");
                if (qid.isEmpty() || opts == null || opts.length() == 0) continue;
                hasRenderable = true;

                LinearLayout qCard = makeCard("#1C160C", "#F59E0B", 8);
                TextView tvQ = new TextView(this);
                tvQ.setText("⏳ 待你拍板：" + prompt);
                tvQ.setTextColor(Color.parseColor("#FBBF24"));
                tvQ.setTextSize(12.5f);
                tvQ.setTypeface(null, Typeface.BOLD);
                tvQ.setPadding(0, 0, 0, dp(6));
                qCard.addView(tvQ);

                for (int i = 0; i < opts.length(); i++) {
                    final int oneBased = i + 1;
                    Object rawOpt = opts.opt(i);
                    String optLabel = (rawOpt instanceof JSONObject)
                            ? ((JSONObject) rawOpt).optString("label",
                                    ((JSONObject) rawOpt).optString("title", "选项 " + oneBased))
                            : String.valueOf(rawOpt);
                    Button b = makeActionBtn("✅ 点选拍板：" + oneBased + ". " + optLabel, "#166534", "#FFFFFF");
                    b.setTextSize(12f);
                    applyBtnHeightSpec(b, 36, 10, 7);
                    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    blp.setMargins(0, dp(4), 0, 0);
                    b.setLayoutParams(blp);
                    b.setOnClickListener(v -> {
                        b.setEnabled(false);
                        b.setText("⏳ 正在回传拍板...");
                        new Thread(() -> {
                            String res = ExoRemoteClient.decideQuestion(getApplicationContext(), qid, oneBased);
                            ExoRemoteClient.ProbeStatus nextPs = ExoRemoteClient.probeAndFetchState(getApplicationContext(), false);
                            String nextSummary = formatHumanExoDynamics(nextPs);
                            runOnUiThread(() -> {
                                lastExoProbeStatus = nextPs;
                                exoLastDynSummary = nextSummary;
                                tvDynSummary.setText(nextSummary);
                                renderPendingQuestionsBox(container, nextPs, tvDynSummary);
                                Toast.makeText(getApplicationContext(), "✅ 已拍板：" + res, Toast.LENGTH_SHORT).show();
                            });
                        }).start();
                    });
                    qCard.addView(b);
                }
                container.addView(qCard);
            }
        }
        container.setVisibility(hasRenderable ? View.VISIBLE : View.GONE);
    }

    static int countMergedPendingApprovals(
            List<JSONObject> stateApprovals,
            List<CommandCoordinator.RealtimeApprovalRequest> liveApprovals
    ) {
        java.util.LinkedHashSet<String> ids = new java.util.LinkedHashSet<>();
        if (stateApprovals != null) {
            for (JSONObject a : stateApprovals) {
                if (a == null) continue;
                String aid = a.optString("approvalId", a.optString("id", "")).trim();
                if (!aid.isEmpty()) ids.add(aid);
            }
        }
        if (liveApprovals != null) {
            for (CommandCoordinator.RealtimeApprovalRequest r : liveApprovals) {
                if (r != null && r.approvalId != null && !r.approvalId.trim().isEmpty()) {
                    ids.add(r.approvalId.trim());
                }
            }
        }
        return ids.size();
    }

    static String formatPendingActionLine(int totalApprovals, int totalQuestions) {
        if (totalApprovals > 0 || totalQuestions > 0) {
            StringBuilder sb = new StringBuilder("\n⏳ 待你处理：");
            if (totalApprovals > 0) sb.append(totalApprovals).append(" 项安全审批");
            if (totalApprovals > 0 && totalQuestions > 0) sb.append(" · ");
            if (totalQuestions > 0) sb.append(totalQuestions).append(" 项待拍板问题");
            sb.append("（请点下方按钮）");
            return sb.toString();
        }
        return "\n✅ 当前没有需要你审批或拍板的卡点，可以直接在上方派活或传图。";
    }

    private String formatHumanExoDynamics(ExoRemoteClient.ProbeStatus ps) {
        List<CommandCoordinator.RealtimeApprovalRequest> liveApprovals =
                CommandCoordinator.getActiveApprovalRequests();
        if (ps == null) {
            if (!liveApprovals.isEmpty()) {
                return "🟢 电脑端发来实时审批请求" + formatPendingActionLine(liveApprovals.size(), 0);
            }
            return "暂未拉取到电脑状态，点击右上角「🔄 刷新动态」同步。";
        }
        if (!ps.reachable) {
            if (!liveApprovals.isEmpty()) {
                return "🟠 收到电脑端待审批请求" + formatPendingActionLine(liveApprovals.size(), 0);
            }
            return "⚪ 暂未连上电脑端（请确认电脑和手机在同一 Wi-Fi 或热点下，或点右上角「⚙ 连接设置」重新搜寻）。";
        }
        if (!ps.authorized) {
            return "🟡 已探测到电脑端，但需要更新配对密钥，请点右上角「⚙ 连接设置」重新导入配对。";
        }
        String desktopName = ConfigManager.prefs(this).getString("hub_desktop_name", "").trim();
        String hostText = desktopName.isEmpty() ? "你的电脑" : desktopName;
        if (ps.statePayload == null) {
            if (!liveApprovals.isEmpty()) {
                return "🟢 " + hostText + " 在线联动中" + formatPendingActionLine(liveApprovals.size(), 0);
            }
            return "🟢 " + hostText + " 在线，随时待命接收指令。";
        }
        ExoRemoteClient.RemoteStateSnapshot snap = ExoRemoteClient.parseRemoteState(ps.statePayload);
        String wsLabel = !snap.workspaceName.isEmpty() ? snap.workspaceName : hostText;

        StringBuilder sb = new StringBuilder();
        sb.append("🟢 ").append(wsLabel).append(" 在线联动中");
        if (snap.busyWorkers > 0) {
            sb.append(" · 忙碌助手 ").append(snap.busyWorkers).append(" 位");
        }
        if (snap.hasBoardSummary) {
            sb.append("\n📋 看板：待办 ").append(snap.backlog)
                    .append(" · 进行中 ").append(snap.inProgress)
                    .append(" · 待验收 ").append(snap.inReview)
                    .append(" · 已完成 ").append(snap.done);
        }
        if (!snap.activeTickets.isEmpty()) {
            int showCap = Math.min(3, snap.activeTickets.size());
            sb.append("\n🔥 当前活跃任务（").append(snap.activeTickets.size()).append(" 项）：");
            for (int i = 0; i < showCap; i++) {
                JSONObject tk = snap.activeTickets.get(i);
                String tTitle = tk.optString("title", tk.optString("summary", tk.optString("id", "任务"))).trim();
                String tStatus = tk.optString("status", tk.optString("column", "")).trim();
                sb.append("\n  • ").append(tTitle.length() > 36 ? tTitle.substring(0, 35) + "…" : tTitle);
                if (!tStatus.isEmpty()) sb.append(" [").append(tStatus).append("]");
            }
        }
        if (!snap.recentEvents.isEmpty()) {
            JSONObject latestEv = snap.recentEvents.get(snap.recentEvents.size() - 1);
            String evKind = ExoRemoteClient.extractEventKind(latestEv);
            String evText = latestEv.optString("summary",
                    latestEv.optString("message", latestEv.optString("title", ""))).trim();
            if (!evText.isEmpty() || !evKind.isEmpty()) {
                sb.append("\n🕒 最新动态：")
                        .append(!evText.isEmpty() ? evText : evKind);
            }
        }
        int totalApprovals = countMergedPendingApprovals(snap.pendingApprovals, liveApprovals);
        int totalQuestions = snap.pendingQuestions.size();
        sb.append(formatPendingActionLine(totalApprovals, totalQuestions));
        return sb.toString();
    }

    private void startExoVoiceRemoteCapture(EditText etRemote, Button btnMic, TextView tvStatus) {
        if (UniversalVoiceEngine.isListening()) {
            manualVoiceStop = true;
            UniversalVoiceEngine.finishAndCommitNow(this);
            btnMic.setText("🎙");
            btnMic.setTextColor(Color.parseColor("#4ADE80"));
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            requestMicrophonePermission();
            return;
        }
        manualVoiceStop = false;
        UniversalVoiceEngine.startDirectListening(getApplicationContext(), new UniversalVoiceEngine.VoiceCallback() {
            @Override public void onListeningStarted(String engineBadge) {
                runOnUiThread(() -> {
                    btnMic.setText("⏹");
                    btnMic.setTextColor(Color.parseColor("#F87171"));
                    tvStatus.setText("🎙 正在听你说话（" + engineBadge + "）…");
                });
            }
            @Override public void onVolumeLevel(int level0To100) {}
            @Override public void onPartialTranscript(String partialText) {
                runOnUiThread(() -> {
                    if (partialText != null && !partialText.trim().isEmpty()) {
                        etRemote.setText(partialText.trim());
                        etRemote.setSelection(etRemote.getText().length());
                    }
                });
            }
            @Override public void onFinalTranscript(String finalText, String engineBadge) {
                runOnUiThread(() -> {
                    btnMic.setText("🎙");
                    btnMic.setTextColor(Color.parseColor("#4ADE80"));
                    String clean = finalText != null ? finalText.trim() : "";
                    if (!clean.isEmpty()) {
                        exoRemoteInputDraft = clean;
                        etRemote.setText(clean);
                        etRemote.setSelection(clean.length());
                        tvStatus.setText("✅ 已识别语音指令，点击「🚀 发给电脑立即执行」即可发送");
                    }
                });
            }
            @Override public void onRawAudioReadyForOnePass(byte[] wavBytes, String engineBadge) {
                runOnUiThread(() -> {
                    btnMic.setText("🎙");
                    btnMic.setTextColor(Color.parseColor("#4ADE80"));
                    tvStatus.setText("⏳ 正在上传语音并转交电脑执行…");
                });
                new Thread(() -> {
                    long ts = System.currentTimeMillis();
                    String wavB64 = android.util.Base64.encodeToString(wavBytes, android.util.Base64.NO_WRAP);
                    JSONObject art = ExoRemoteClient.uploadMobileArtifact(
                            getApplicationContext(), wavB64, "audio/wav", "remote_voice_" + ts + ".wav", "语音遥控指令");
                    String cmd = CommandCoordinator.appendArtifactReference(
                            "请听取手机刚录制的语音指令并直接执行与回复",
                            art,
                            "手机遥控录音附件");
                    HarnessSessionStore.SessionMeta meta =
                            HarnessSessionStore.ensureActiveSession(getApplicationContext());
                    ExoRemoteClient.DelegateResult dr = ExoRemoteClient.delegateEngineeringCommandToExo(
                            getApplicationContext(), cmd, meta.id, meta.title);
                    handleCard1DelegateResult(meta.id, dr, tvStatus, false, false);
                }).start();
            }
            @Override public void onSwitchToImeAutoVoice() {
                runOnUiThread(() -> {
                    btnMic.setText("🎙");
                    btnMic.setTextColor(Color.parseColor("#4ADE80"));
                    etRemote.requestFocus();
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(etRemote, 0);
                });
            }
            @Override public void onVoiceError(String errorMsg) {
                runOnUiThread(() -> {
                    btnMic.setText("🎙");
                    btnMic.setTextColor(Color.parseColor("#4ADE80"));
                    if (errorMsg != null && !errorMsg.trim().isEmpty()) {
                        Toast.makeText(getApplicationContext(), errorMsg, Toast.LENGTH_SHORT).show();
                    }
                });
            }
        });
    }

    private void handleCard1DelegateResult(
            String sid,
            ExoRemoteClient.DelegateResult dr,
            TextView tvStatus,
            boolean appendTimelineEvent,
            boolean showToast
    ) {
        String reqId = dr.requestId != null ? dr.requestId.trim() : "";
        if (dr.accepted && dr.pending) {
            if (!reqId.isEmpty() && CommandCoordinator.isDesktopRequestDelivered(reqId)) {
                runOnUiThread(this::syncSessionBarFromDiskQuietly);
                return;
            }
            if (!reqId.isEmpty()) {
                CommandCoordinator.registerDesktopReplyListener(reqId, (id, mSid, ok, replyMd, mTag) ->
                        runOnUiThread(() -> {
                            exoLastDynSummary = replyMd;
                            if (tvStatus != null) tvStatus.setText(replyMd);
                            syncSessionBarFromDiskQuietly();
                        }));
                ExoRemoteClient.watchPendingReplyAsync(getApplicationContext(), reqId);
            }
            String waitMsg = (dr.replyMarkdown != null && !dr.replyMarkdown.trim().isEmpty())
                    ? dr.replyMarkdown
                    : "⏳ 电脑端 AI 正在思考，完成后会自动更新…";
            if (appendTimelineEvent) {
                HarnessSessionStore.appendTimelineEvent(
                        getApplicationContext(),
                        sid,
                        HarnessSessionStore.TYPE_SYSTEM,
                        "📱 遥控电脑执行",
                        waitMsg,
                        true,
                        null);
            }
            runOnUiThread(() -> {
                exoLastDynSummary = waitMsg;
                if (tvStatus != null) tvStatus.setText(waitMsg);
                syncSessionBarFromDiskQuietly();
                if (showToast) {
                    Toast.makeText(getApplicationContext(), "⏳ 已发给电脑，思考中…", Toast.LENGTH_SHORT).show();
                }
            });
            return;
        }

        // 同步 HTTP 直出与 /companion/reply 推送、/remote/replies 轮询共用同一 requestId 幂等集合，
        // 确保同一 requestId 在「💬 AI 对话」时间线里严格仅渲染一条最终回复气泡。
        boolean claimedFinalBubble = reqId.isEmpty() || !dr.accepted
                || CommandCoordinator.tryClaimDesktopRequestDelivery(reqId);
        if (appendTimelineEvent && claimedFinalBubble) {
            String evType = dr.accepted ? HarnessSessionStore.TYPE_ASSISTANT : HarnessSessionStore.TYPE_SYSTEM;
            String evTitle = dr.accepted
                    ? ("ShellMind · " + CommandCoordinator.formatExoModelTag(
                            dr.tierUsed, false, dr.desktopModel, dr.desktopSessionScope))
                    : "📱 遥控电脑执行";
            HarnessSessionStore.appendTimelineEvent(
                    getApplicationContext(),
                    sid,
                    evType,
                    evTitle,
                    dr.replyMarkdown,
                    dr.accepted,
                    null);
        }
        runOnUiThread(() -> {
            exoLastDynSummary = dr.replyMarkdown;
            if (tvStatus != null) tvStatus.setText(dr.replyMarkdown);
            syncSessionBarFromDiskQuietly();
            if (showToast) {
                Toast.makeText(getApplicationContext(),
                        dr.accepted ? "✅ 已发给电脑执行" : "⚠ 发送未成功，请检查电脑连接",
                        Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void openImportPairingDialog() {
        String clipText = readClipboardPlainText();
        ExoRemoteClient.PairingParseResult clipParsed = ExoRemoteClient.parsePairingPayload(clipText);
        boolean hasUsableClip = clipParsed != null && clipParsed.ok && !"pairing_code".equals(clipParsed.kind);

        List<String> items = new ArrayList<>();
        if (hasUsableClip) {
            items.add("✅ 立即导入剪贴板里的配对信息");
        } else {
            items.add("📋 从剪贴板导入配对信息");
        }
        items.add("✏ 手动粘贴电脑发来的配对口令或连接话术");

        new AlertDialog.Builder(this)
                .setTitle("导入电脑配对信息")
                .setItems(items.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        if (clipText.isEmpty()) {
                            Toast.makeText(getApplicationContext(), "剪贴板为空，请先在电脑端复制配对信息或引导卡", Toast.LENGTH_LONG).show();
                        } else {
                            importPairingStringAndRefresh(clipText);
                        }
                    } else {
                        showManualPairingPasteDialog();
                    }
                })
                .show();
    }

    private void showManualPairingPasteDialog() {
        EditText et = makeStyledEdit("", "粘贴电脑端复制的配对口令、连接链接或连接话术…", false);
        et.setSingleLine(false);
        et.setMinLines(3);
        new AlertDialog.Builder(this)
                .setTitle("粘贴电脑配对信息")
                .setView(et)
                .setPositiveButton("立即连接", (d, w) -> importPairingStringAndRefresh(et.getText().toString()))
                .setNegativeButton("取消", null)
                .show();
    }

    private void importPairingStringAndRefresh(String rawText) {
        ExoRemoteClient.PairingParseResult parsed = ExoRemoteClient.parsePairingPayload(rawText);
        if (parsed == null || !parsed.ok) {
            Toast.makeText(getApplicationContext(), parsed != null && !parsed.error.isEmpty()
                    ? parsed.error : "未识别到有效配对信息", Toast.LENGTH_LONG).show();
            return;
        }
        if ("pairing_code".equals(parsed.kind)) {
            submitDesktopSixDigitCodeAsync(exoDiscoveredTargetUrl, parsed.pairingCode);
            return;
        }
        ExoRemoteClient.applyPairingPayload(this, parsed);
        if (!ConfigManager.isCleanShieldStealthActive(this)) {
            ExoRemoteClient.startOrEnsureMobileWorkerLoop(getApplicationContext());
        }
        refreshModelSpinner();
        Toast.makeText(getApplicationContext(), "✅ 已导入电脑端配对信息", Toast.LENGTH_SHORT).show();
        renderActiveTabPanel();
    }

    private String readClipboardPlainText() {
        try {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null
                    && cm.getPrimaryClip().getItemCount() > 0) {
                CharSequence cs = cm.getPrimaryClip().getItemAt(0).getText();
                if (cs != null) return cs.toString().trim();
            }
        } catch (Throwable ignored) {}
        return "";
    }

    private void copyPlainTextToClipboard(String label, String text, String toastMsg) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text != null ? text : ""));
            Toast.makeText(getApplicationContext(), toastMsg, Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(getApplicationContext(), "无法访问系统剪贴板", Toast.LENGTH_SHORT).show();
        }
    }

    private void launchCameraCapture(int cameraMode) {
        Uri uri = CameraCaptureProvider.createCaptureUri(this);
        if (uri == null) {
            Toast.makeText(getApplicationContext(), "无法创建临时拍照文件路径", Toast.LENGTH_SHORT).show();
            return;
        }
        pendingCameraUri = uri;
        pendingCameraMode = cameraMode;
        Intent cap = new Intent(MediaStore.ACTION_IMAGE_CAPTURE);
        cap.putExtra(MediaStore.EXTRA_OUTPUT, uri);
        cap.setClipData(ClipData.newRawUri("camera_capture", uri));
        cap.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_GRANT_WRITE_URI_PERMISSION);
        try {
            startActivityForResult(cap, REQ_CAPTURE_CAMERA);
        } catch (ActivityNotFoundException e) {
            pendingCameraUri = null;
            pendingCameraMode = 0;
            Toast.makeText(getApplicationContext(), "未找到可用的系统相机应用，请改用相册选图", Toast.LENGTH_LONG).show();
        } catch (Throwable t) {
            pendingCameraUri = null;
            pendingCameraMode = 0;
            Toast.makeText(getApplicationContext(), "启动相机失败: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void retryPhotoCoordinatorWakeAsync(
            final String wakePrompt,
            final TextView tvStatus,
            final LinearLayout pendingContainer,
            final ExoRemoteClient.ProbeStatus currentPs
    ) {
        if (wakePrompt == null || wakePrompt.trim().isEmpty()) return;
        new Thread(() -> {
            JSONObject retryRes = ExoRemoteClient.sendRoleDialogue(
                    getApplicationContext(), "@coordinator", wakePrompt, "", false);
            boolean wakeOk = retryRes != null && retryRes.optBoolean("ok", false);
            String wakeErr = retryRes != null
                    ? retryRes.optString("error", retryRes.optString("reply", "HTTP " + retryRes.optInt("httpCode", -1)))
                    : "未收到唤醒确认";
            runOnUiThread(() -> {
                if (wakeOk) {
                    lastFailedPhotoWakePrompt = "";
                    lastFailedPhotoWakeError = "";
                    String okMsg = "✅ 照片已传到电脑预览窗口并通知电脑助手";
                    exoLastDynSummary = okMsg;
                    if (tvStatus != null) tvStatus.setText(okMsg);
                    if (pendingContainer != null) {
                        renderPendingQuestionsBox(pendingContainer, currentPs, tvStatus);
                    }
                    Toast.makeText(getApplicationContext(), okMsg, Toast.LENGTH_LONG).show();
                } else {
                    lastFailedPhotoWakeError = wakeErr;
                    String failMsg = "⚠ 照片已传到电脑预览窗口，但暂未通知电脑助手（" + wakeErr + "）";
                    exoLastDynSummary = failMsg;
                    if (tvStatus != null) tvStatus.setText(failMsg);
                    if (pendingContainer != null) {
                        renderPendingQuestionsBox(pendingContainer, currentPs, tvStatus);
                    }
                    Toast.makeText(getApplicationContext(), failMsg, Toast.LENGTH_LONG).show();
                }
            });
        }).start();
    }

    private void promptNoteAndSendToExo(final String imageB64, final String defaultLabel) {
        final EditText etNote = makeStyledEdit("", "可选：写一句说明（如：按这张草图改界面），留空直接发送", false);
        etNote.setSingleLine(false);
        etNote.setMinLines(2);
        new AlertDialog.Builder(this)
                .setTitle("📷 传图到电脑预览窗口")
                .setView(etNote)
                .setPositiveButton("发送并通知电脑", (d, w) -> {
                    final String note = etNote.getText().toString().trim();
                    Toast.makeText(getApplicationContext(), "⏳ 正在传照片到电脑窗口...", Toast.LENGTH_SHORT).show();
                    new Thread(() -> {
                        ExoRemoteClient.PhotoUploadWakeResult res =
                                ExoRemoteClient.uploadPhotoAndWakeCoordinator(
                                        getApplicationContext(),
                                        imageB64,
                                        defaultLabel,
                                        note);
                        runOnUiThread(() -> {
                            exoLastDynSummary = res.displayMessage;
                            if (res.uploadOk && res.coordinatorWoken) {
                                lastFailedPhotoWakePrompt = "";
                                lastFailedPhotoWakeError = "";
                                Toast.makeText(getApplicationContext(), res.displayMessage, Toast.LENGTH_LONG).show();
                            } else if (res.uploadOk) {
                                lastFailedPhotoWakePrompt = res.wakePrompt;
                                lastFailedPhotoWakeError = res.wakeError;
                                new AlertDialog.Builder(MainActivity.this)
                                        .setTitle("📷 照片已传，暂未通知电脑助手")
                                        .setMessage(res.displayMessage)
                                        .setPositiveButton("🔄 重试通知电脑助手", (d2, w2) ->
                                                retryPhotoCoordinatorWakeAsync(
                                                        res.wakePrompt, activeExoDynSummaryView,
                                                        activeExoPendingQuestionsBox, null))
                                        .setNegativeButton("知道了", null)
                                        .show();
                            } else {
                                Toast.makeText(getApplicationContext(), res.displayMessage, Toast.LENGTH_LONG).show();
                            }
                            if ("exo".equals(activeTab)) renderActiveTabPanel();
                        });
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void dispatchExoQuickPrefixedCommand(
            String prefix,
            String dialogTitle,
            String hint,
            TextView tvStatus
    ) {
        String existing = etInput != null ? etInput.getText().toString().trim() : "";
        if (!existing.isEmpty()) {
            etInput.setText("");
            sendPrefixedExoCommandAsync(prefix, existing, tvStatus);
            return;
        }
        EditText et = makeStyledEdit("", hint, false);
        et.setSingleLine(false);
        et.setMinLines(2);
        new AlertDialog.Builder(this)
                .setTitle(dialogTitle)
                .setView(et)
                .setPositiveButton("发送", (d, w) -> {
                    String raw = et.getText().toString().trim();
                    if (raw.isEmpty()) {
                        Toast.makeText(getApplicationContext(), "内容为空，已取消", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    sendPrefixedExoCommandAsync(prefix, raw, tvStatus);
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void sendPrefixedExoCommandAsync(String prefix, String rawText, TextView tvStatus) {
        String clean = rawText != null ? rawText.trim() : "";
        if (clean.isEmpty()) return;
        String altPrefix = prefix.replace("：", ":");
        String fullCmd = (clean.startsWith(prefix) || clean.startsWith(altPrefix) || clean.startsWith("⚡"))
                ? clean
                : (prefix + clean);
        if (tvStatus != null) {
            tvStatus.setText("⏳ 正在发送 " + fullCmd + "...");
        }
        new Thread(() -> {
            String tier = ConfigManager.getExoPreferredTier(getApplicationContext());
            String res = ExoRemoteClient.sendRemoteCommand(
                    getApplicationContext(), fullCmd, "engineering", tier, null);
            String sid = HarnessSessionStore.ensureActiveSession(getApplicationContext()).id;
            boolean ok = !res.startsWith("❌") && !res.startsWith("⚠");
            HarnessSessionStore.appendTimelineEvent(
                    getApplicationContext(),
                    sid,
                    HarnessSessionStore.TYPE_SYSTEM,
                    "🖥 电脑联动 · " + prefix.replace("：", ""),
                    res,
                    ok,
                    null);
            runOnUiThread(() -> {
                if (tvStatus != null) tvStatus.setText(res);
                syncSessionBarFromDiskQuietly();
                Toast.makeText(getApplicationContext(),
                        ok ? "✅ 已发往电脑端" : "⚠ 发送异常，请检查电脑连接",
                        Toast.LENGTH_SHORT).show();
            });
        }).start();
    }

    private void uploadArtifactToExoSandbox(
            String imageJpegB64,
            String label,
            String note,
            TextView tvStatus
    ) {
        JSONObject res = ExoRemoteClient.uploadMobileArtifact(
                getApplicationContext(), imageJpegB64, label, "", note, null);
        boolean ok = res.optBoolean("ok", false);
        String msg = ok
                ? "✅ 照片已送进电脑预览窗口"
                : ("⚠ 传图到电脑失败：" + res.optString("error", "请确认电脑已在线"));
        runOnUiThread(() -> {
            if (tvStatus != null) tvStatus.setText(msg);
            Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show();
        });
    }

    private interface ChipSelectCallback {
        void onSelect(String value);
    }

    private void addSelectableChipRow(
            LinearLayout parent,
            String[][] options,
            String currentValue,
            ChipSelectCallback callback
    ) {
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setPadding(0, dp(4), 0, dp(4));
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        for (String[] opt : options) {
            final String val = opt[0];
            boolean sel = val.equalsIgnoreCase(currentValue);
            Button b = makeActionBtn(opt[1], sel ? theme.accent : "#181C28", sel ? "#FFFFFF" : "#CBD5E1");
            b.setTextSize(11.5f);
            applyBtnHeightSpec(b, 32, 10, 6);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMarginEnd(dp(6));
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> callback.onSelect(val));
            row.addView(b);
        }
        hs.addView(row);
        parent.addView(hs);
    }

    private static String buildAiOnboardingCardText(Context ctx) {
        int activePort = MobileCompanionServer.getActivePort();
        int port = activePort > 0 ? activePort : MobileCompanionServer.DEFAULT_HTTP_PORT;
        JSONArray urls = MobileCompanionServer.collectCompanionUrls(port);
        String baseUrl = (urls != null && urls.length() > 0)
                ? urls.optString(0, "http://127.0.0.1:" + port)
                : ("http://127.0.0.1:" + port);
        String token = ConfigManager.getHubToken(ctx);
        String pairCode = ConfigManager.getOrCreateCompanionPairCode(ctx);
        String skillUrl = token.isEmpty()
                ? (baseUrl + "/companion/skill.md")
                : (baseUrl + "/companion/skill.md?token=" + Uri.encode(token));
        String mcpUrl = baseUrl + "/mcp";
        String pairJson = "{\"code\":\"" + pairCode + "\",\"clientName\":\"My-AI\"}";
        String authHint = token.isEmpty()
                ? ("请先调用 POST " + baseUrl + "/companion/pair 并提交 JSON `" + pairJson + "` 换取访问密钥")
                : ("认证 Header: Authorization: Bearer " + token + " 或 X-Companion-Token: " + token
                        + "（也可在 URL 附带 ?token=" + token + "；如需重新配对可向 POST " + baseUrl + "/companion/pair 提交 JSON `" + pairJson + "`）");
        String hubUrl = ConfigManager.getHubUrl(ctx);
        String workbenchNote = (!token.isEmpty() && !hubUrl.isEmpty())
                ? (" 已配对电脑端工作台: " + hubUrl)
                : "";

        return "请连接我的手机 ShellMind：先读取动态说明 " + skillUrl + "（" + authHint + "）了解手机后台副屏与全部操作能力；\n"
                + "请先征得我确认，再将标准 MCP 端点 " + mcpUrl + " 与该说明挂载到你自己的原生 Skill 或 MCP 配置中；\n"
                + "挂载后直接用自然应用名和紧凑参数安全操作手机，并返回精简摘要或截图。" + workbenchNote;
    }

    private static String formatCompanionBanner(int activePort, String pairCode) {
        return ConfigManager.formatCompanionServiceBanner(activePort) + " · 🔑 6位配对码: " + pairCode;
    }

    private String formatExoLiveStateSummary(ExoRemoteClient.ProbeStatus ps) {
        String url = ConfigManager.getHubUrl(this);
        boolean hasDiscoveryHints = !ConfigManager.getHubToken(this).isEmpty()
                || !ConfigManager.getHubCandidates(this).isEmpty();
        String hostLabel = ConfigManager.describeHubUrlLabel(url, hasDiscoveryHints);
        String desktopName = ConfigManager.prefs(this).getString("hub_desktop_name", "").trim();
        int activePort = MobileCompanionServer.getActivePort();
        String bridgeState = (MobileCompanionServer.isRunning() && activePort > 0)
                ? ("当前端口 " + activePort + " · 自动分配")
                : "启动中";
        JSONArray companionUrls = activePort > 0
                ? MobileCompanionServer.collectCompanionUrls(activePort)
                : new JSONArray();
        String primaryCompanion = companionUrls.length() > 0 ? companionUrls.optString(0, "") : "";

        StringBuilder sb = new StringBuilder();
        sb.append("直连地址: ").append(hostLabel);
        if (!desktopName.isEmpty()) sb.append(" · 主机: ").append(desktopName);
        sb.append('\n');
        sb.append("伴侣桥接: ").append(bridgeState);
        sb.append(" · 路由: ").append(ConfigManager.getExoRouteMode(this))
                .append(" / ").append(ConfigManager.getExoPreferredTier(this))
                .append(" / ").append(ConfigManager.getExoContextMode(this));
        if (!primaryCompanion.isEmpty()) {
            sb.append('\n').append("MCP: ").append(primaryCompanion).append("/mcp");
            sb.append('\n').append("Skill: ").append(primaryCompanion).append("/companion/skill.md");
        }

        if (ps != null && ps.statePayload != null) {
            ExoRemoteClient.RemoteStateSnapshot snap = ExoRemoteClient.parseRemoteState(ps.statePayload);
            sb.append("\n同步序号: seq=").append(snap.latestSeq);
            if (!snap.workspaceName.isEmpty()) sb.append(" · 项目=").append(snap.workspaceName);
            sb.append(" · 活跃成员=").append(snap.busyWorkers);
            sb.append(" · 活跃任务=").append(snap.activeTickets.size());
            if (!snap.pendingApprovals.isEmpty()) {
                sb.append(" · 待审批=").append(snap.pendingApprovals.size());
            }
            if (!snap.pendingQuestions.isEmpty()) {
                JSONObject firstQ = snap.pendingQuestions.get(0);
                String qTitle = firstQ.optString("question", firstQ.optString("title", "")).trim();
                if (!qTitle.isEmpty()) {
                    sb.append("\n待拍板: ").append(qTitle.length() > 60 ? qTitle.substring(0, 60) + "…" : qTitle);
                }
            }
        }
        return sb.toString();
    }

    private String formatDialogueFeed(JSONObject resp) {
        if (resp == null) return "暂无返回数据";
        if (!resp.optBoolean("ok", false)) {
            String err = resp.optString("error", resp.optString("reply", "请求失败"));
            return "❌ 暂时没收到电脑端回复：" + err;
        }
        JSONArray items = resp.optJSONArray("items");
        if (items == null) items = resp.optJSONArray("messages");
        if (items == null) items = resp.optJSONArray("dialogue");
        if (items == null) items = resp.optJSONArray("events");
        if (items == null) items = resp.optJSONArray("entries");
        if (items != null) {
            if (items.length() == 0) {
                return "📭 当前暂无角色对话记录。";
            }
            StringBuilder sb = new StringBuilder();
            int start = Math.max(0, items.length() - 25);
            for (int i = start; i < items.length(); i++) {
                JSONObject it = items.optJSONObject(i);
                if (it == null) continue;
                String from = it.optString("actor", it.optString("fromRole", it.optString("from", "?")));
                String to = it.optString("to", it.optString("target", ""));
                String text = it.optString("message", it.optString("summary", it.optString("text", "")));
                String tid = it.optString("ticketId", "");
                if (sb.length() > 0) sb.append('\n');
                sb.append("[").append(from);
                if (!to.isEmpty()) sb.append(" -> ").append(to);
                if (!tid.isEmpty()) sb.append(" #").append(tid);
                sb.append("] ").append(text);
            }
            return sb.length() > 0 ? sb.toString() : resp.toString();
        }
        String reply = resp.optString("reply", resp.optString("body", "")).trim();
        if (!reply.isEmpty()) return "✅ " + reply;
        return resp.toString();
    }

    /**
     * Tab 6: 🩺 体检授权（纯中文设备准备度卡片 + 一键授权命令 + 模块开关）
     */
    private void renderDoctorTab() {
        // 1. 一键体检面板
        LinearLayout docCard = makeCard(theme.card, theme.accent, theme.cornerRadiusDp);
        docCard.addView(makeSectionHeader("🩺 设备准备度体检与权限引导"));

        LinearLayout permGuideBox = new LinearLayout(this);
        permGuideBox.setOrientation(LinearLayout.VERTICAL);
        permGuideBox.setPadding(0, dp(8), 0, dp(4));

        LinearLayout permRow1 = new LinearLayout(this);
        permRow1.setOrientation(LinearLayout.HORIZONTAL);
        addPermHelperBtn(permRow1, "👉 去开启悬浮窗权限（侧边悬浮球）", v -> openOverlayPermissionSettings());
        addPermHelperBtn(permRow1, "👉 去允许麦克风权限（语音对话）", v -> requestMicrophonePermission());
        permGuideBox.addView(permRow1);

        LinearLayout permRow2 = new LinearLayout(this);
        permRow2.setOrientation(LinearLayout.HORIZONTAL);
        permRow2.setPadding(0, dp(6), 0, 0);
        addPermHelperBtn(permRow2, "👉 去开启通知读取（可选，读验证码/通知）",
                v -> launchSettingsIntentWithFallback(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        addPermHelperBtn(permRow2, "👉 去开启勿扰访问权限（勿扰开关）",
                v -> launchSettingsIntentWithFallback(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));
        permGuideBox.addView(permRow2);

        LinearLayout permRow3 = new LinearLayout(this);
        permRow3.setOrientation(LinearLayout.HORIZONTAL);
        permRow3.setPadding(0, dp(6), 0, 0);
        addPermHelperBtn(permRow3, "👉 去打开开发者选项（进阶可选）",
                v -> launchSettingsIntentWithFallback(new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)));
        permGuideBox.addView(permRow3);

        Button btnPurePhonePairDoc = makeActionBtn("📱 纯手机 6 位码配对无线调试（免电脑首次激活）", "#162A22", "#4ADE80");
        applyBtnHeightSpec(btnPurePhonePairDoc, 38, 10, 7);
        LinearLayout.LayoutParams ppDocLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ppDocLp.setMargins(0, dp(6), 0, 0);
        btnPurePhonePairDoc.setLayoutParams(ppDocLp);
        btnPurePhonePairDoc.setOnClickListener(v -> startWirelessAdbPairingWithPermissionCheck());
        permGuideBox.addView(btnPurePhonePairDoc);

        Button btnCopyAdbGrant = makeActionBtn("📋 复制完整电脑授权命令（Android 14/15 通用）", "#172536", "#38BDF8");
        applyBtnHeightSpec(btnCopyAdbGrant, 38, 10, 7);
        LinearLayout.LayoutParams adbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        adbLp.setMargins(0, dp(6), 0, 0);
        btnCopyAdbGrant.setLayoutParams(adbLp);
        btnCopyAdbGrant.setOnClickListener(v -> {
            String cmds = "adb shell pm grant io.github.shellmind android.permission.WRITE_SECURE_SETTINGS\n"
                    + "adb shell pm grant io.github.shellmind android.permission.DUMP\n"
                    + "adb shell appops set io.github.shellmind WRITE_SETTINGS allow\n"
                    + "adb shell appops set io.github.shellmind GET_USAGE_STATS allow\n"
                    + "adb shell appops set io.github.shellmind SYSTEM_ALERT_WINDOW allow";
            copyPlainTextToClipboard("shellmind_adb_grants", cmds,
                    "已复制 5 条电脑授权命令（Android 14/15 通用）");
        });
        permGuideBox.addView(btnCopyAdbGrant);
        docCard.addView(permGuideBox);

        final LinearLayout reportBox = new LinearLayout(this);
        reportBox.setOrientation(LinearLayout.VERTICAL);
        reportBox.setPadding(0, dp(8), 0, dp(6));
        TextView tvLoading = new TextView(this);
        tvLoading.setText("⏳ 正在逐项检查设备准备度…");
        tvLoading.setTextColor(Color.parseColor("#94A3B8"));
        reportBox.addView(tvLoading);
        docCard.addView(reportBox);

        LinearLayout docBtnRow = new LinearLayout(this);
        docBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        addFlexBtn(docBtnRow, "🩺 重新体检", theme.accent, "#FFFFFF", v -> renderActiveTabPanel());
        addFlexBtn(docBtnRow, "⚡ 实测临时辅助（用完自动关闭）", "#1E293B", "#38BDF8", v -> {
            toast("正在测试临时屏幕辅助…");
            new Thread(() -> {
                try {
                    ShellMindAccessibilityService.SemanticDump dump =
                            PrivilegeSeedManager.withAccessibilityPulse(getApplicationContext(), 850,
                                    svc -> svc.dumpSemanticTree(30));
                    String after = android.provider.Settings.Secure.getString(
                            getContentResolver(), android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                    boolean cleanAfter = (after == null || !after.contains(PrivilegeSeedManager.A11Y_COMPONENT));
                    final String msg = "✅ 临时读屏成功：识别控件 " + dump.nodes.length()
                            + " 个，用完已自动关闭=" + (cleanAfter ? "是" : "否");
                    runOnUiThread(() -> toastLong(msg));
                } catch (Throwable e) {
                    runOnUiThread(() -> toastLong("⚠ 临时读屏测试未成功：" + e.getMessage()));
                }
            }).start();
        });
        docCard.addView(docBtnRow);
        layoutTabPanel.addView(docCard);

        new Thread(() -> {
            ShellMindDoctor.DoctorReport rep = ShellMindDoctor.runAll(getApplicationContext());
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || !"doctor".equals(activeTab)) return;
                renderDoctorReadinessCards(reportBox, rep);
            });
        }).start();

        // 1.5 语音唤醒与识别引擎
        LinearLayout nicheCard = makeCard(theme.card, "#38BDF8", theme.cornerRadiusDp);
        nicheCard.addView(makeSectionHeader("🎙 语音唤醒与识别引擎"));

        LinearLayout nicheRow = new LinearLayout(this);
        nicheRow.setOrientation(LinearLayout.HORIZONTAL);
        nicheRow.setBaselineAligned(false);
        nicheRow.setGravity(Gravity.CENTER_VERTICAL);
        nicheRow.setPadding(0, dp(6), 0, dp(6));

        TextView tvNiche = new TextView(this);
        boolean heldNow = PrivilegeSeedManager.isAssistantRoleHeld(this);
        tvNiche.setText("设为系统默认语音助手（可选）\n开启后可用系统手势直接唤起底部语音小窗说话；关闭后恢复手机原厂助手");
        tvNiche.setTextColor(Color.parseColor("#E2E8F0"));
        tvNiche.setTextSize(12f);
        tvNiche.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Switch swNiche = new Switch(this);
        swNiche.setChecked(heldNow);
        swNiche.setOnCheckedChangeListener((btn, checked) -> {
            String msg = PrivilegeSeedManager.setAssistantNicheTakeover(this, checked);
            toastLong(msg);
        });
        nicheRow.addView(tvNiche);
        nicheRow.addView(swNiche);
        nicheCard.addView(nicheRow);

        nicheCard.addView(makeFieldLabel("当前直听通道：" + UniversalVoiceEngine.detectBestEngineSummary(this)));
        LinearLayout veRow = new LinearLayout(this);
        veRow.setOrientation(LinearLayout.HORIZONTAL);
        String curVe = prefs().getString("voice_engine_mode", UniversalVoiceEngine.MODE_AUTO);
        String[][] veModes = {
                {UniversalVoiceEngine.MODE_AUTO, "智能最优"},
                {UniversalVoiceEngine.MODE_IFLYTEK, "讯飞直连"},
                {UniversalVoiceEngine.MODE_SYSTEM, "系统服务"},
                {UniversalVoiceEngine.MODE_IME_PANEL, "输入法面板"},
                {UniversalVoiceEngine.MODE_CLOUD_VAD, "原生检测"}
        };
        for (String[] vm : veModes) {
            final String mKey = vm[0];
            addFlexBtn(veRow, vm[1], mKey.equals(curVe) ? theme.accent : "#181C28", "#F1F5F9", v -> {
                prefs().edit().putString("voice_engine_mode", mKey).apply();
                renderActiveTabPanel();
            });
        }
        nicheCard.addView(veRow);
        layoutTabPanel.addView(nicheCard);

        // 2. 使用模式预设与语音播报设置
        LinearLayout profCard = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        String curProf = ConfigManager.getProfile(this);
        String curProfLabel = mapProfileDisplayName(curProf);
        profCard.addView(makeSectionHeader("🎛 使用模式预设（当前：" + curProfLabel + "）"));

        LinearLayout profRow = new LinearLayout(this);
        profRow.setOrientation(LinearLayout.HORIZONTAL);
        profRow.setPadding(0, dp(6), 0, dp(6));
        addFlexBtn(profRow, "🥷 静默无感", ConfigManager.PROFILE_SILENT.equals(curProf) ? theme.accent : "#1A202E", "#FFFFFF", v -> {
            ConfigManager.applyProfile(this, ConfigManager.PROFILE_SILENT);
            renderActiveTabPanel();
        });
        addFlexBtn(profRow, "🎧 耳机动嘴", ConfigManager.PROFILE_HEADSET.equals(curProf) ? theme.accent : "#1A202E", "#FFFFFF", v -> {
            ConfigManager.applyProfile(this, ConfigManager.PROFILE_HEADSET);
            renderActiveTabPanel();
        });
        addFlexBtn(profRow, "🛠 详细反馈", ConfigManager.PROFILE_GEEK.equals(curProf) ? theme.accent : "#1A202E", "#FFFFFF", v -> {
            ConfigManager.applyProfile(this, ConfigManager.PROFILE_GEEK);
            renderActiveTabPanel();
        });
        profCard.addView(profRow);

        profCard.addView(makeFieldLabel("语音播报设置（默认关闭，不打断音乐或游戏）"));
        LinearLayout ttsRow = new LinearLayout(this);
        ttsRow.setOrientation(LinearLayout.HORIZONTAL);
        String curTts = ConfigManager.getTtsMode(this);
        String[][] ttsLabels = {
                {ConfigManager.TTS_OFF, "关闭[默认]"},
                {ConfigManager.TTS_HEADSET_ONLY, "仅耳机"},
                {ConfigManager.TTS_VOICE_WAKE_ONLY, "仅唤醒"},
                {ConfigManager.TTS_ALWAYS, "始终"}
        };
        for (String[] tl : ttsLabels) {
            final String modeVal = tl[0];
            addFlexBtn(ttsRow, tl[1], modeVal.equals(curTts) ? "#2563EB" : "#181C28", "#F1F5F9", v -> {
                ConfigManager.setTtsMode(this, modeVal);
                renderActiveTabPanel();
            });
        }
        profCard.addView(ttsRow);
        layoutTabPanel.addView(profCard);

        // 3. 功能模块独立开关
        LinearLayout partsCard = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        partsCard.addView(makeSectionHeader("🧩 功能模块独立开关"));

        for (String[] part : ConfigManager.PARTS) {
            final String pid = part[0];
            LinearLayout pRow = new LinearLayout(this);
            pRow.setOrientation(LinearLayout.HORIZONTAL);
            pRow.setBaselineAligned(false);
            pRow.setGravity(Gravity.CENTER_VERTICAL);
            pRow.setPadding(0, dp(6), 0, dp(6));

            LinearLayout txtCol = new LinearLayout(this);
            txtCol.setOrientation(LinearLayout.VERTICAL);
            txtCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvName = new TextView(this);
            tvName.setText(part[1]);
            tvName.setTextColor(Color.parseColor("#F1F5F9"));
            tvName.setTextSize(12.5f);
            tvName.setTypeface(null, Typeface.BOLD);

            TextView tvDesc = new TextView(this);
            tvDesc.setText(part[2].replace("桌面外骨骼", "电脑联动"));
            tvDesc.setTextColor(Color.parseColor("#94A3B8"));
            tvDesc.setTextSize(11f);

            txtCol.addView(tvName);
            txtCol.addView(tvDesc);

            Switch sw = new Switch(this);
            sw.setChecked(ConfigManager.isPartEnabled(this, pid));
            sw.setOnCheckedChangeListener((buttonView, isChecked) -> ConfigManager.setPartEnabled(this, pid, isChecked));

            pRow.addView(txtCol);
            pRow.addView(sw);
            partsCard.addView(pRow);
        }

        LinearLayout ioRow = new LinearLayout(this);
        ioRow.setOrientation(LinearLayout.HORIZONTAL);
        ioRow.setPadding(0, dp(10), 0, 0);
        addFlexBtn(ioRow, "📤 导出配置备份", "#1E293B", "#38BDF8", v -> {
            String json = ConfigManager.exportSanitizedJson(this).toString();
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ShellMind Config", json));
                toastLong("已复制不含密钥的备份配置到剪贴板");
            }
        });
        addFlexBtn(ioRow, "📥 从剪贴板导入配置", "#1E293B", "#4ADE80", v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                try {
                    CharSequence cs = cm.getPrimaryClip().getItemAt(0).getText();
                    if (cs != null) {
                        ConfigManager.importSanitizedJson(this, new JSONObject(cs.toString().trim()));
                        applyTheme();
                        renderActiveTabPanel();
                        toast("配置与外观已成功导入并实时生效");
                        return;
                    }
                } catch (Exception ignored) {}
            }
            toast("剪贴板中未找到有效的 ShellMind 配置");
        });
        partsCard.addView(ioRow);
        layoutTabPanel.addView(partsCard);
    }

    private void renderDoctorReadinessCards(LinearLayout reportBox, ShellMindDoctor.DoctorReport rep) {
        reportBox.removeAllViews();
        if (rep == null || rep.seams == null) return;

        TextView tvSummary = new TextView(this);
        tvSummary.setText("🩺 设备准备度：" + rep.passCount + " / " + rep.seams.size() + " 项已就绪");
        tvSummary.setTextColor(Color.parseColor("#F8FAFC"));
        tvSummary.setTextSize(13f);
        tvSummary.setTypeface(null, Typeface.BOLD);
        tvSummary.setPadding(0, 0, 0, dp(6));
        reportBox.addView(tvSummary);

        for (ShellMindDoctor.SeamResult s : rep.seams) {
            if (s == null) continue;
            boolean ok = "PASS".equals(s.status);
            LinearLayout itemCard = makeCard(
                    ok ? "#102119" : "#221A0E",
                    ok ? "#22C55E" : "#F59E0B",
                    10);
            itemCard.setPadding(dp(10), dp(8), dp(10), dp(8));

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setBaselineAligned(false);
            top.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvTitle = new TextView(this);
            tvTitle.setText(humanDoctorTitle(s.id, s.title));
            tvTitle.setTextColor(Color.parseColor("#F1F5F9"));
            tvTitle.setTextSize(12.5f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvBadge = new TextView(this);
            tvBadge.setText(ok ? "✅ 已开启" : "⚠ 待开启");
            tvBadge.setTextColor(Color.parseColor(ok ? "#4ADE80" : "#FBBF24"));
            tvBadge.setTextSize(11.5f);
            tvBadge.setTypeface(null, Typeface.BOLD);

            top.addView(tvTitle);
            top.addView(tvBadge);
            itemCard.addView(top);

            TextView tvDetail = new TextView(this);
            tvDetail.setText(humanDoctorDetail(s.id, s.detail));
            tvDetail.setTextColor(Color.parseColor("#CBD5E1"));
            tvDetail.setTextSize(11.5f);
            tvDetail.setPadding(0, dp(4), 0, 0);
            itemCard.addView(tvDetail);

            reportBox.addView(itemCard);
        }
    }

    private static String mapProfileDisplayName(String profile) {
        if (ConfigManager.PROFILE_HEADSET.equals(profile)) return "耳机动嘴";
        if (ConfigManager.PROFILE_GEEK.equals(profile)) return "详细反馈";
        return "静默无感";
    }

    private String humanDoctorTitle(String id, String rawTitle) {
        if ("seam-1:overlay-window".equals(id)) return "1. 悬浮球与语音小窗";
        if ("seam-2:ime-speech".equals(id)) return "2. 语音输入与识别";
        if ("seam-3:privilege-seed".equals(id)) return "3. 永久授权与临时屏幕辅助";
        if ("seam-4:stock-assistant".equals(id)) return "4. 手机自带助手与功能清单";
        if ("seam-5:notif-memory".equals(id)) return "5. 通知读取与备忘检索";
        if ("seam-6:exo-bridge".equals(id)) return "6. 电脑无线联动通道";
        return sanitizeDoctorJargon(rawTitle);
    }

    private String humanDoctorDetail(String id, String rawDetail) {
        if ("seam-2:ime-speech".equals(id)) {
            String defaultIme = Settings.Secure.getString(
                    getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            boolean hasOwnRec = false;
            try {
                java.util.List<android.content.pm.ResolveInfo> recSvcs = getPackageManager()
                        .queryIntentServices(new Intent("android.speech.RecognitionService"), 0);
                if (recSvcs != null) {
                    for (android.content.pm.ResolveInfo ri : recSvcs) {
                        if (ri.serviceInfo != null && getPackageName().equals(ri.serviceInfo.packageName)) {
                            hasOwnRec = true;
                            break;
                        }
                    }
                }
            } catch (Throwable ignored) {}
            return ShellMindDoctor.formatHumanImeDetail(defaultIme, hasOwnRec, ConfigManager.getTtsMode(this));
        }
        if ("seam-3:privilege-seed".equals(id)) {
            boolean wsSec = PrivilegeSeedManager.hasWriteSecureSettings(this);
            boolean wsSys = PrivilegeSeedManager.hasWriteSettings(this);
            boolean usage = PrivilegeSeedManager.hasUsageStats(this);
            String a11yBefore = Settings.Secure.getString(
                    getContentResolver(), Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
            boolean zeroRest = (a11yBefore == null || !a11yBefore.contains(PrivilegeSeedManager.A11Y_COMPONENT));
            return "永久基础授权：" + (wsSec ? "已开启" : "待开启")
                    + " · 系统调节：" + (wsSys ? "已开启" : "待开启")
                    + " · 应用状态读取：" + (usage ? "已开启" : "待开启")
                    + " · 平时无障碍自动关闭：" + (zeroRest ? "正常" : "需关闭");
        }
        if ("seam-5:notif-memory".equals(id)) {
            boolean notifAllowed = PrivilegeSeedManager.isNotificationListenerEnabled(this);
            return "通知读取权限：" + (notifAllowed ? "已开启" : "待开启（可选）") + " · 本地备忘搜索：已开启";
        }
        if ("seam-6:exo-bridge".equals(id)) {
            return ShellMindDoctor.humanizeExoBridgeDetail(rawDetail);
        }
        return sanitizeDoctorJargon(rawDetail);
    }

    private static String sanitizeDoctorJargon(String raw) {
        if (raw == null) return "";
        return raw
                .replace("[FAIL]", "待开启")
                .replace("[WARN]", "待开启")
                .replace("[PASS]", "已开启")
                .replace("`FAIL`", "待开启")
                .replace("`WARN`", "待开启")
                .replace("`PASS`", "已开启")
                .replace("WRITE_SECURE_SETTINGS", "永久基础授权")
                .replace("WRITE_SECURE", "永久基础授权")
                .replace("WRITE_SETTINGS", "系统设置修改权限")
                .replace("PACKAGE_USAGE_STATS", "应用状态读取权限")
                .replace("USAGE_STATS", "应用状态读取权限")
                .replace("FTS5 (unicode61)", "本地搜索")
                .replace("FTS4 (unicode61)", "本地搜索")
                .replace("FTS5", "本地搜索")
                .replace("FTS4", "本地搜索")
                .replace("μs", "微秒")
                .replace("桌面外骨骼", "电脑联动")
                .trim();
    }

    private void runQuickLocal(String phrase) {
        switchTab("chat");
        CommandCoordinator.dispatchAsync(this, phrase, false);
    }

    private void addPermHelperBtn(LinearLayout row, String label, View.OnClickListener listener) {
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Button b = makeActionBtn(label, "#172536", "#38BDF8");
        b.setTextSize(11.5f);
        applyBtnHeightSpec(b, 38, 8, 6);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (row.getChildCount() > 0) lp.setMarginStart(dp(6));
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        row.addView(b);
    }

    private void openOverlayPermissionSettings() {
        Toast.makeText(getApplicationContext(), "首次使用悬浮球请先打开系统的『显示在其他应用上层』开关，已为你打开设置页", Toast.LENGTH_LONG).show();
        Intent intent = new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:" + getPackageName()));
        launchSettingsIntentWithFallback(intent);
    }

    private void requestMicrophonePermission() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(getApplicationContext(), "✅ 麦克风权限已开启，可以直接语音对话了", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean askedBefore = prefs().getBoolean("asked_record_audio_perm", false);
        if (askedBefore && !shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
            Toast.makeText(getApplicationContext(), "麦克风权限已被系统拦截，请在应用权限页开启『麦克风』", Toast.LENGTH_LONG).show();
            Intent appSettings = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + getPackageName()));
            launchSettingsIntentWithFallback(appSettings);
            return;
        }
        prefs().edit().putBoolean("asked_record_audio_perm", true).apply();
        requestPermissions(new String[]{Manifest.permission.RECORD_AUDIO}, REQ_RECORD_AUDIO);
    }

    private void launchSettingsIntentWithFallback(Intent intent) {
        try {
            startActivity(intent);
        } catch (Throwable t) {
            try {
                startActivity(new Intent(Settings.ACTION_SETTINGS));
            } catch (Throwable ignored) {}
        }
    }

    private void addFlexBtn(LinearLayout row, String label, String bgHex, String fgHex, View.OnClickListener listener) {
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        Button b = makeActionBtn(label, bgHex, fgHex);
        b.setTextSize(11.5f);
        applyBtnHeightSpec(b, 38, 8, 6);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (row.getChildCount() > 0) lp.setMarginStart(dp(6));
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        row.addView(b);
    }

    private TextView makeSectionHeader(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#F8FAFC"));
        tv.setTextSize(13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    // ==================== Chat 台面欢迎卡与消息流 ====================

    private void addWelcomeCard() {
        LinearLayout card = makeCard(theme.card, theme.border, theme.cornerRadiusDp);
        card.setTag("welcome_card");
        TextView title = new TextView(this);
        title.setText("ShellMind v" + BuildConfig.VERSION_NAME + " · 手机 AI 助手（免刷机直接用）");
        title.setTextColor(Color.parseColor("#F3F4F6"));
        title.setTextSize(14f * theme.fontScale);
        title.setTypeface(null, Typeface.BOLD);
        card.addView(title);

        TextView sub = new TextView(this);
        sub.setText(SelfExplainGuide.WELCOME_NOVICE_HINT);
        sub.setTextColor(Color.parseColor("#BAE6FD"));
        sub.setTextSize(12f);
        sub.setPadding(0, dp(4), 0, dp(4));
        card.addView(sub);

        Button btnNoviceAsk = makeActionBtn("💬 " + SelfExplainGuide.WELCOME_NOVICE_PROMPT, "#13293D", "#7DD3FC");
        applyBtnHeightSpec(btnNoviceAsk, 40, 10, 8);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nlp.setMargins(0, dp(6), 0, dp(2));
        btnNoviceAsk.setLayoutParams(nlp);
        btnNoviceAsk.setOnClickListener(v -> CommandCoordinator.dispatchAsync(
                this, SelfExplainGuide.WELCOME_NOVICE_PROMPT, false));
        card.addView(btnNoviceAsk);

        String[][] starters = {
                {"🩺 一键体检：检查 6 项手机权限准备度", "一键体检"},
                {"🔦 试试动嘴办事：打开手电筒（支持一键撤回）", "打开手电筒"},
                {"🛸 开启侧边悬浮球（点一下说话 · 长按关闭）", "__TOGGLE_HUD__"},
                {"🧭 打开 2 分钟快速上手引导（连电脑或配模型）", "__OPEN_WIZARD__"}
        };

        for (String[] item : starters) {
            Button b = makeActionBtn(item[0], "#1D2230", "#38BDF8");
            applyBtnHeightSpec(b, 38, 10, 7);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lp.setMargins(0, dp(7), 0, 0);
            b.setLayoutParams(lp);
            b.setOnClickListener(v -> {
                if ("__OPEN_WIZARD__".equals(item[1])) {
                    OnboardingWizard.show(this, theme, mode -> {
                        currentMode = mode;
                        updateModeButton();
                        refreshModelSpinner();
                    });
                } else if ("__TOGGLE_HUD__".equals(item[1])) {
                    if (!Settings.canDrawOverlays(this)) {
                        openOverlayPermissionSettings();
                        return;
                    }
                    OverlayHudManager.showCapsule(this);
                    toastLong("已开启侧边悬浮球（点一下即可说话或打字）");
                } else if ("__LOCAL_CAPABILITY_SCAN__".equals(item[1])) {
                    runLocalZeroApiCapabilityScan();
                } else {
                    CommandCoordinator.dispatchAsync(this, item[1], false);
                }
            });
            card.addView(b);
        }
        layoutMessages.addView(card);
    }

    private void runLocalZeroApiCapabilityScan() {
        removeWelcomeCardIfPresent();
        final String userPrompt = "看看我这台手机自带哪些可调用能力";
        addBubble("你", userPrompt, true);
        new Thread(() -> {
            Context app = getApplicationContext();
            JSONObject stockProfile = StockAssistantScaffold.detectProfileJson(app);
            JSONArray oemList = OemPrivilegeDiscovery.discoverAll(app);
            boolean hasIfly = UniversalVoiceEngine.hasIflytekSpeechService(app);
            String defaultIme = Settings.Secure.getString(app.getContentResolver(), Settings.Secure.DEFAULT_INPUT_METHOD);
            android.content.ComponentName extRec = UniversalVoiceEngine.findExternalRecognitionService(app, defaultIme);

            StringBuilder md = new StringBuilder();
            md.append("已为你在本机离线扫描完毕（不用联网也不用填密钥）：\n\n");

            boolean stockInstalled = stockProfile != null && stockProfile.optBoolean("installed", false);
            String stockLabel = stockProfile != null ? stockProfile.optString("brandLabel", "未检测到") : "未检测到";
            md.append("1. **手机原厂语音助手**：");
            md.append(stockInstalled ? ("✅ 已检测到「" + stockLabel + "」") : "未检测到预装原厂助手，可直接使用 ShellMind 本地控制");
            md.append("\n\n");

            md.append("2. **系统内置可调用能力**：\n");
            if (oemList != null && oemList.length() > 0) {
                for (int i = 0; i < oemList.length(); i++) {
                    JSONObject item = oemList.optJSONObject(i);
                    if (item == null) continue;
                    String name = item.optString("name", item.optString("pkg", "系统组件"));
                    String role = item.optString("role", "");
                    boolean callable = item.optBoolean("callable", false);
                    String roleDesc = mapOemRolePlain(role);
                    md.append("- **").append(name).append("**（").append(roleDesc).append(" · ")
                            .append(callable ? "可直接调用" : "后台辅助可调").append("）\n");
                }
            } else {
                md.append("- 未发现额外厂商系统 AI 组件，常用控制均由 ShellMind 本机通道直接完成\n");
            }
            md.append("\n");

            md.append("3. **本地语音识别通道**：\n");
            md.append("- 讯飞语音直连：").append(hasIfly ? "✅ 支持" : "未安装（可走系统或输入法语音）").append('\n');
            md.append("- 系统语音识别服务：").append(extRec != null ? "✅ 已就绪" : "未发现独立服务（将自动使用输入法语音或原生收音）").append('\n');
            md.append("\n👉 你可以点击顶部 **「🗂 能力清单」** 试一下直达入口，或点击 **「🩺 体检授权」** 开启更多权限。");

            final String reportMd = md.toString();
            String sid = HarnessSessionStore.ensureActiveSession(app).id;
            HarnessSessionStore.appendTimelineEvent(app, sid, HarnessSessionStore.TYPE_USER, "你", userPrompt, true, null);
            HarnessSessionStore.appendTimelineEvent(app, sid, HarnessSessionStore.TYPE_ASSISTANT, "ShellMind · 本机离线扫描", reportMd, true, null);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                addBubble("ShellMind · 本机离线扫描", reportMd, false);
                syncSessionBarFromDiskQuietly();
            });
        }).start();
    }

    private static String mapOemRolePlain(String role) {
        if (OemPrivilegeDiscovery.ROLE_AGENT_GUI.equals(role)) return "系统内置 AI 助理";
        if (OemPrivilegeDiscovery.ROLE_TRANSLATE.equals(role)) return "系统翻译 / 字幕";
        if (OemPrivilegeDiscovery.ROLE_SCREEN_OCR.equals(role)) return "系统智慧识屏";
        if (OemPrivilegeDiscovery.ROLE_SANDBOX_HUB.equals(role)) return "跨应用传送中转";
        if (OemPrivilegeDiscovery.ROLE_NPU_ENGINE.equals(role)) return "本机端侧 AI 引擎";
        return "系统扩展能力";
    }

    private void submitInputFromWorkbench() {
        String text = etInput.getText().toString().trim();
        String img = pendingImageJpegB64;
        if (text.isEmpty() && (img == null || img.isEmpty())) return;
        etInput.setText("");
        pendingImageJpegB64 = null;
        if (btnAttachImage != null) btnAttachImage.setText("🖼");
        if ("/doctor".equalsIgnoreCase(text) && (img == null || img.isEmpty())) {
            switchTab("doctor");
            toast("已打开「🩺 体检授权」页面");
            return;
        }
        CommandCoordinator.dispatchMultimodalAsync(this, text, img, null, false);
    }

    private void refreshModelSpinner() {
        List<String> rawItems = ModelProfileManager.getSpinnerItems(this);
        boolean exoEnabled = ConfigManager.isPartEnabled(this, "exo-remote");
        String routeMode = ConfigManager.getExoRouteMode(this);
        boolean emptyLocalKey = ModelProfileManager.getApiKeyForSlot(this, "primary").isEmpty();
        boolean preferExoFirst = exoEnabled && (emptyLocalKey || "prefer_exo".equals(routeMode));

        spinnerModelItems.clear();
        spinnerDisplayLabels.clear();
        if (preferExoFirst) {
            spinnerModelItems.add(EXO_SPINNER_ITEM);
            spinnerDisplayLabels.add("🖥 用电脑里的 AI");
        }
        for (String m : rawItems) {
            if ("gemini-4-hydrogen".equals(m) || "gemini-3.8-flash".equals(m)) {
                continue;
            }
            spinnerModelItems.add(m);
            spinnerDisplayLabels.add(formatModelDisplayLabel(m));
        }
        if (exoEnabled && !preferExoFirst) {
            int customIdx = spinnerModelItems.indexOf(ModelProfileManager.CUSTOM_SPINNER_ITEM);
            if (customIdx >= 0) {
                spinnerModelItems.add(customIdx, EXO_SPINNER_ITEM);
                spinnerDisplayLabels.add(customIdx, "🖥 用电脑里的 AI");
            } else {
                spinnerModelItems.add(EXO_SPINNER_ITEM);
                spinnerDisplayLabels.add("🖥 用电脑里的 AI");
            }
        }

        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, R.layout.spinner_item, spinnerDisplayLabels);
        adapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        suppressModelSpinnerEvent = true;
        spinnerModel.setAdapter(adapter);

        int selIdx = 0;
        if (preferExoFirst) {
            selIdx = 0;
        } else {
            String curModel = ModelProfileManager.getSlot(this, "primary").optString("model", "");
            for (int i = 0; i < spinnerModelItems.size(); i++) {
                if (spinnerModelItems.get(i).equals(curModel)) {
                    selIdx = i;
                    break;
                }
            }
        }
        if (!spinnerModelItems.isEmpty()) {
            spinnerModel.setSelection(selIdx, false);
        }
        spinnerModel.post(() -> suppressModelSpinnerEvent = false);
    }

    private static String formatModelDisplayLabel(String rawModel) {
        if (rawModel == null) return "";
        if (EXO_SPINNER_ITEM.equals(rawModel)) return "🖥 用电脑里的 AI";
        if (ModelProfileManager.CUSTOM_SPINNER_ITEM.equals(rawModel)) return rawModel;
        if ("gemini-2.5-flash".equalsIgnoreCase(rawModel)) return "Gemini 2.5 Flash";
        if ("gemini-2.5-pro".equalsIgnoreCase(rawModel)) return "Gemini 2.5 Pro";
        if ("gemini-2.5-flash-lite".equalsIgnoreCase(rawModel)) return "Gemini 2.5 Lite";
        if ("deepseek-chat".equalsIgnoreCase(rawModel)) return "DeepSeek";
        if ("deepseek-reasoner".equalsIgnoreCase(rawModel)) return "DeepSeek R1";
        if ("qwen-omni-turbo".equalsIgnoreCase(rawModel)) return "通义千问 Omni";
        if ("google/gemini-2.5-flash".equalsIgnoreCase(rawModel)) return "OR · Gemini 2.5";
        if (rawModel.startsWith("doubao-")) return "豆包大模型";
        return rawModel;
    }

    private void handleVoiceButtonClick() {
        if (UniversalVoiceEngine.isListening()) {
            manualVoiceStop = true;
            CommandCoordinator.cancelPendingContinuousVoiceTurn();
            UniversalVoiceEngine.finishAndCommitNow(this);
            resetVoiceInputButtonUi();
            return;
        }
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            startVoiceAfterRecordPerm = true;
            requestMicrophonePermission();
            return;
        }
        startChatVoiceCapture(false);
    }

    private void resetVoiceInputButtonUi() {
        runOnUiThread(() -> {
            if (btnVoiceInput != null) {
                btnVoiceInput.setText("🎙");
                btnVoiceInput.setTextColor(Color.parseColor("#4ADE80"));
            }
            if (etInput != null) {
                etInput.setHint(SelfExplainGuide.INPUT_HINT_PLAIN);
            }
        });
    }

    private void startChatVoiceCapture(boolean isContinuousContinuation) {
        if (isFinishing() || isDestroyed()) return;
        manualVoiceStop = false;
        if (!isContinuousContinuation) {
            consecutiveSilentVoiceTimeouts = 0;
        }
        UniversalVoiceEngine.startDirectListening(getApplicationContext(), new UniversalVoiceEngine.VoiceCallback() {
            @Override
            public void onListeningStarted(String engineBadge) {
                runOnUiThread(() -> {
                    if (btnVoiceInput != null) {
                        btnVoiceInput.setText("⏹");
                        btnVoiceInput.setTextColor(Color.parseColor("#F87171"));
                    }
                    if (etInput != null) {
                        etInput.setHint("🎙 正在聆听（" + engineBadge + "），说完自动执行…");
                    }
                });
            }

            @Override
            public void onVolumeLevel(int level0To100) {}

            @Override
            public void onPartialTranscript(String partialText) {
                runOnUiThread(() -> {
                    if (etInput != null && partialText != null && !partialText.trim().isEmpty()) {
                        etInput.setHint("“" + partialText.trim() + "…”");
                    }
                });
            }

            @Override
            public void onFinalTranscript(String finalText, String engineBadge) {
                consecutiveSilentVoiceTimeouts = 0;
                resetVoiceInputButtonUi();
                runOnUiThread(() -> CommandCoordinator.dispatchAsync(MainActivity.this, finalText, true));
            }

            @Override
            public void onRawAudioReadyForOnePass(byte[] wavBytes, String engineBadge) {
                consecutiveSilentVoiceTimeouts = 0;
                resetVoiceInputButtonUi();
                runOnUiThread(() -> CommandCoordinator.dispatchMultimodalAsync(
                        MainActivity.this,
                        "请结合本机资产卡听取这段语音指令，简短回显原话并直接执行与回复。",
                        null,
                        wavBytes,
                        true));
            }

            @Override
            public void onSwitchToImeAutoVoice() {
                resetVoiceInputButtonUi();
                runOnUiThread(() -> {
                    if (etInput != null) {
                        etInput.requestFocus();
                        android.view.inputmethod.InputMethodManager imm =
                                (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (imm != null) imm.showSoftInput(etInput, 0);
                    }
                    Toast.makeText(getApplicationContext(), "已呼出输入法语音面板，说完直接发送即可", Toast.LENGTH_SHORT).show();
                });
            }

            @Override
            public void onVoiceError(String errorMsg) {
                resetVoiceInputButtonUi();
                boolean isSilence = errorMsg != null && (errorMsg.contains("未检测到") || errorMsg.contains("未听清"));
                if (isSilence && activityVisible && !manualVoiceStop
                        && ConfigManager.isContinuousVoiceMode(MainActivity.this)) {
                    consecutiveSilentVoiceTimeouts++;
                    if (consecutiveSilentVoiceTimeouts < 2) {
                        runOnUiThread(() -> {
                            if (etInput != null) {
                                etInput.setHint("🎙 连续对话等待中，即将重新聆听…");
                            }
                            if (etInput != null) {
                                etInput.postDelayed(() -> {
                                    if (activityVisible && !manualVoiceStop
                                            && ConfigManager.isContinuousVoiceMode(MainActivity.this)
                                            && !UniversalVoiceEngine.isListening()
                                            && !CommandCoordinator.isAgentLoopRunning()) {
                                        startChatVoiceCapture(true);
                                    }
                                }, 350L);
                            }
                        });
                        return;
                    }
                    consecutiveSilentVoiceTimeouts = 0;
                    runOnUiThread(() -> Toast.makeText(
                            getApplicationContext(),
                            "🔇 连续语音已静默收起（连续 2 次未检测到说话）",
                            Toast.LENGTH_SHORT).show());
                    return;
                }
                consecutiveSilentVoiceTimeouts = 0;
                if (!manualVoiceStop && errorMsg != null && !errorMsg.trim().isEmpty()) {
                    runOnUiThread(() -> Toast.makeText(getApplicationContext(), errorMsg, Toast.LENGTH_SHORT).show());
                }
            }
        });
    }

    public void startWirelessAdbPairingWithPermissionCheck() {
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                != PackageManager.PERMISSION_GRANTED) {
            pendingAutoOpenWirelessPairAfterNotifPerm = true;
            toastLong("请先授予通知权限，以便在通知栏输入 6 位无线调试配对码");
            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
            return;
        }
        OnboardingWizard.dismissActiveDialogQuietly();
        WirelessAdbPairer.startNotificationPairingFlow(this);
    }

    private void openAttachmentMenu() {
        List<String> labels = new ArrayList<>();
        labels.add("📷 现场拍照（发给 AI）");
        labels.add("🖼 从相册选择图片 / 截图");
        labels.add("📸 立即抓取当前画面");
        labels.add("📐 检查全部 6 个页面显示有没有遮挡");
        labels.add("🧠 让电脑端全力深度思考回答");
        if (pendingImageJpegB64 != null) {
            labels.add("❌ 清除已附加的图片");
        }
        new AlertDialog.Builder(this)
                .setTitle("发送图片、截屏或交电脑深思")
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        launchCameraCapture(CAMERA_MODE_CHAT);
                    } else if (which == 1) {
                        pendingSandboxUploadAfterPick = false;
                        Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                        pick.setType("image/*");
                        pick.addCategory(Intent.CATEGORY_OPENABLE);
                        startActivityForResult(Intent.createChooser(pick, "选择要发送给 AI 助手的图片"), REQ_PICK_IMAGE);
                    } else if (which == 2) {
                        Toast.makeText(getApplicationContext(), "正在抓取并压缩画面...", Toast.LENGTH_SHORT).show();
                        new Thread(() -> {
                            Bitmap bmp = VisionGateway.captureAppOrDeviceScreen(getApplicationContext(), MainActivity.this);
                            VisionGateway.ImagePayload payload = VisionGateway.compressImageToJpegBase64(
                                    getApplicationContext(), null, bmp);
                            runOnUiThread(() -> {
                                if (payload != null) {
                                    pendingImageJpegB64 = payload.base64;
                                    btnAttachImage.setText("🖼✓");
                                    addSystemNote("📸 已附带截屏（" + payload.width + "x" + payload.height
                                            + ", " + Math.max(1, payload.byteLen / 1024) + "KB），输入问题点「执行」即可发送。");
                                } else {
                                    Toast.makeText(getApplicationContext(), "抓屏失败，请改从相册选图", Toast.LENGTH_SHORT).show();
                                }
                            });
                        }).start();
                    } else if (which == 3) {
                        final String initialTab = activeTab;
                        suppressNextPanelDropAnim = true;
                        Toast.makeText(getApplicationContext(), "正在逐页检查全部 6 个页面显示…", Toast.LENGTH_SHORT).show();
                        UiLayoutInspector.inspectAllTabsSummary(
                                MainActivity.this,
                                TABS,
                                initialTab,
                                tabId -> switchTab(tabId),
                                () -> {
                                    suppressNextPanelDropAnim = false;
                                    if (!"chat".equals(activeTab)) {
                                        switchTab("chat");
                                    }
                                },
                                (humanSummary, reports) -> {
                                    suppressNextPanelDropAnim = false;
                                    addBubble("📐 页面显示自检", humanSummary, false);
                                });
                    } else if (which == 4) {
                        String cur = etInput.getText().toString().trim();
                        etInput.setText("");
                        switchTab("chat");
                        CommandCoordinator.dispatchEscalatedToMainBrainAsync(this, cur);
                    } else if (which == 5) {
                        pendingImageJpegB64 = null;
                        btnAttachImage.setText("🖼");
                        Toast.makeText(getApplicationContext(), "已取消图片附件", Toast.LENGTH_SHORT).show();
                    }
                })
                .show();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQ_PICK_IMAGE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            final boolean uploadToSandbox = pendingSandboxUploadAfterPick;
            pendingSandboxUploadAfterPick = false;
            new Thread(() -> {
                VisionGateway.ImagePayload payload = VisionGateway.compressImageToJpegBase64(
                        getApplicationContext(), uri, null, uploadToSandbox ? 1440 : 1024);
                if (uploadToSandbox) {
                    runOnUiThread(() -> {
                        if (payload != null) {
                            promptNoteAndSendToExo(payload.base64, "手机相册附图");
                        } else {
                            Toast.makeText(getApplicationContext(), "图片读取失败", Toast.LENGTH_SHORT).show();
                        }
                    });
                    return;
                }
                runOnUiThread(() -> {
                    if (payload != null) {
                        pendingImageJpegB64 = payload.base64;
                        if (btnAttachImage != null) btnAttachImage.setText("🖼✓");
                        addSystemNote("🖼 已压缩并附加图片（" + payload.width + "x" + payload.height
                                + ", " + Math.max(1, payload.byteLen / 1024) + "KB），输入描述后点「执行」即可发送。");
                    } else {
                        Toast.makeText(getApplicationContext(), "图片读取失败", Toast.LENGTH_SHORT).show();
                    }
                });
            }).start();
        } else if (requestCode == REQ_PICK_IMAGE) {
            pendingSandboxUploadAfterPick = false;
        } else if (requestCode == REQ_CAPTURE_CAMERA) {
            final Uri capUri = pendingCameraUri;
            final int camMode = pendingCameraMode;
            pendingCameraUri = null;
            pendingCameraMode = 0;
            if (resultCode != RESULT_OK) {
                if (capUri != null) {
                    File f = CameraCaptureProvider.resolveCaptureFile(getApplicationContext(), capUri);
                    if (f != null && f.exists()) f.delete();
                }
                return;
            }
            new Thread(() -> {
                VisionGateway.ImagePayload payload = null;
                if (capUri != null) {
                    payload = VisionGateway.compressImageToJpegBase64(
                            getApplicationContext(), capUri, null, 1440);
                }
                if (payload == null && data != null && data.getExtras() != null) {
                    Object rawThumb = data.getExtras().get("data");
                    if (rawThumb instanceof Bitmap) {
                        payload = VisionGateway.compressImageToJpegBase64(
                                getApplicationContext(), null, (Bitmap) rawThumb, 1440);
                    }
                }
                if (capUri != null) {
                    File f = CameraCaptureProvider.resolveCaptureFile(getApplicationContext(), capUri);
                    if (f != null && f.exists()) f.delete();
                }
                final VisionGateway.ImagePayload finalPayload = payload;
                runOnUiThread(() -> {
                    if (finalPayload == null) {
                        Toast.makeText(getApplicationContext(), "拍照读取失败，请重试", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    if (camMode == CAMERA_MODE_EXO) {
                        promptNoteAndSendToExo(finalPayload.base64, "手机现场拍照");
                    } else {
                        pendingImageJpegB64 = finalPayload.base64;
                        if (btnAttachImage != null) btnAttachImage.setText("🖼✓");
                        addSystemNote("📷 已拍照并压缩附加（" + finalPayload.width + "x" + finalPayload.height
                                + ", " + Math.max(1, finalPayload.byteLen / 1024) + "KB），输入描述后点「执行」即可发送。");
                    }
                });
            }).start();
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RECORD_AUDIO) {
            boolean granted = grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            if (granted) {
                Toast.makeText(getApplicationContext(), "✅ 已允许麦克风权限，现在可以语音对话了", Toast.LENGTH_SHORT).show();
                if (startVoiceAfterRecordPerm) {
                    startVoiceAfterRecordPerm = false;
                    startChatVoiceCapture(false);
                } else if (isModuleVisible("doctor")) {
                    renderActiveTabPanel();
                }
            } else {
                startVoiceAfterRecordPerm = false;
                if (!shouldShowRequestPermissionRationale(Manifest.permission.RECORD_AUDIO)) {
                    Toast.makeText(getApplicationContext(), "麦克风权限未开启，可再次点击按钮前往系统权限页开启", Toast.LENGTH_LONG).show();
                } else {
                    Toast.makeText(getApplicationContext(), "未允许麦克风权限，语音对话暂不可用", Toast.LENGTH_SHORT).show();
                }
            }
        } else if (requestCode == REQ_POST_NOTIFICATIONS) {
            boolean granted = grantResults != null && grantResults.length > 0
                    && grantResults[0] == PackageManager.PERMISSION_GRANTED;
            boolean shouldContinue = pendingAutoOpenWirelessPairAfterNotifPerm;
            pendingAutoOpenWirelessPairAfterNotifPerm = false;
            if (granted) {
                OnboardingWizard.dismissActiveDialogQuietly();
                if (shouldContinue || true) {
                    WirelessAdbPairer.startNotificationPairingFlow(this);
                }
            } else {
                toastLong("需要通知权限才能在通知栏输入 6 位无线配对码");
            }
        }
    }

    @Override
    public void onContinuousVoiceNextTurnRequested() {
        runOnUiThread(() -> {
            if (!activityVisible || isFinishing() || isDestroyed()) return;
            if (!ConfigManager.isContinuousVoiceMode(this) || manualVoiceStop) return;
            if (!UniversalVoiceEngine.isListening() && !CommandCoordinator.isAgentLoopRunning()) {
                startChatVoiceCapture(true);
            }
        });
    }

    private void showCustomModelSwitcherDialog() {
        ScrollView sv = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(14), dp(18), dp(10));
        box.setBackgroundColor(ThemeManager.parseColorSafe(theme.surface, Color.parseColor("#11131A")));
        sv.addView(box);

        TextView title = makeSectionHeader("🔄 自定义或切换主模型（支持全厂商/豆包接入点）");
        box.addView(title);

        JSONObject primary = ModelProfileManager.getSlot(this, "primary");
        final String[] selLabel = {primary.optString("label", "主模型")};
        final String[] selProto = {primary.optString("wireProtocol", ModelProfileManager.PROTO_OPENAI)};
        String curBaseUrl = primary.optString("baseUrl", DEFAULT_BASE_URL);
        final String[] activeKeyLink = OnboardingWizard.resolveProviderKeyLink(selLabel[0], curBaseUrl);

        EditText etUrl = makeStyledEdit(curBaseUrl, "模型服务地址（选上方模板会自动填好）", false);
        EditText etMdl = makeStyledEdit(primary.optString("model", "gemini-2.5-flash"), "模型名称（选上方模板会自动填好）", false);
        EditText etK = makeStyledEdit("", "模型密钥（留空则继续用原来的密钥）", true);

        Button btnGetKey = makeActionBtn(activeKeyLink[0], "#1E293B", "#38BDF8");
        applyBtnHeightSpec(btnGetKey, 36, 10, 6);
        LinearLayout.LayoutParams gkLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        gkLp.setMargins(0, dp(6), 0, 0);
        btnGetKey.setLayoutParams(gkLp);
        btnGetKey.setOnClickListener(v -> {
            if (activeKeyLink[1] != null && !activeKeyLink[1].isEmpty()) {
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(activeKeyLink[1])));
                } catch (Throwable t) {
                    toastLong("请用浏览器打开: " + activeKeyLink[1]);
                }
            } else {
                toastLong("请从对应模型服务商后台复制密钥");
            }
        });

        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        hs.setPadding(0, dp(8), 0, dp(4));
        LinearLayout chips = new LinearLayout(this);
        chips.setOrientation(LinearLayout.HORIZONTAL);
        chips.setBaselineAligned(false);
        chips.setGravity(Gravity.CENTER_VERTICAL);
        for (String[] tpl : ModelProfileManager.PROVIDER_TEMPLATES) {
            Button cb = makeActionBtn(tpl[1], "#1E293B", "#CBD5E1");
            applyBtnHeightSpec(cb, 32, 10, 6);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.setMarginEnd(dp(6));
            cb.setLayoutParams(clp);
            cb.setOnClickListener(v -> {
                selLabel[0] = tpl[1];
                selProto[0] = tpl[3];
                if (!tpl[2].isEmpty()) etUrl.setText(tpl[2]);
                if (!tpl[4].isEmpty()) {
                    String m = ("gemini-3.8-flash".equals(tpl[4]) || "gemini-4-hydrogen".equals(tpl[4]))
                            ? "gemini-2.5-flash" : tpl[4];
                    etMdl.setText(m);
                }
                String[] link = OnboardingWizard.resolveProviderKeyLink(tpl[0], tpl[2]);
                activeKeyLink[0] = link[0];
                activeKeyLink[1] = link[1];
                btnGetKey.setText(link[0]);
            });
            chips.addView(cb);
        }
        hs.addView(chips);
        box.addView(hs);

        box.addView(makeFieldLabel("模型服务地址（选填，选上方模板会自动填好）"));
        box.addView(etUrl);
        box.addView(makeFieldLabel("模型名称（如 gemini-2.5-flash / deepseek-chat）"));
        box.addView(etMdl);

        Button btnFetch = makeActionBtn("🔍 查看可用的模型列表", "#182234", "#38BDF8");
        applyBtnHeightSpec(btnFetch, 36, 10, 6);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        flp.setMargins(0, dp(6), 0, 0);
        btnFetch.setLayoutParams(flp);
        btnFetch.setOnClickListener(v -> {
            String u = etUrl.getText().toString().trim();
            String k = etK.getText().toString().trim();
            if (k.isEmpty()) k = ModelProfileManager.getApiKeyForSlot(this, "primary");
            if (u.isEmpty() || k.isEmpty()) {
                toast("请先填好模型服务地址和密钥");
                return;
            }
            final String useK = k;
            new Thread(() -> {
                try {
                    List<String> list = ModelProfileManager.fetchRemoteModels(
                            getApplicationContext(), u, useK, ModelProfileManager.inferProtocol(u, ""));
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        if (list.isEmpty()) {
                            toast("未返回模型清单，可直接手动输入模型名");
                            return;
                        }
                        String[] arr = list.toArray(new String[0]);
                        new AlertDialog.Builder(MainActivity.this)
                                .setTitle("选择模型 (" + arr.length + ")")
                                .setItems(arr, (d2, i) -> etMdl.setText(arr[i]))
                                .show();
                    });
                } catch (Throwable err) {
                    runOnUiThread(() -> toastLong("拉取失败: " + err.getMessage()));
                }
            }).start();
        });
        box.addView(btnFetch);

        box.addView(makeFieldLabel("模型密钥（留空表示继续用原密钥，仅保存在你手机里）"));
        box.addView(btnGetKey);
        box.addView(etK);

        new AlertDialog.Builder(this)
                .setView(sv)
                .setPositiveButton("⚡ 测通能力并切换", (d, w) -> {
                    String u = etUrl.getText().toString().trim();
                    String m = etMdl.getText().toString().trim();
                    String k = etK.getText().toString().trim();
                    String proto = ModelProfileManager.inferProtocol(u, "");
                    ModelProfileManager.saveCredentialsAndEndpoint(
                            getApplicationContext(), "primary", selLabel[0], u, proto, m, k);
                    refreshModelSpinner();
                    addSystemNote("🔬 正在后台测试「" + m + "」是否可用，并检查看图与听声能力…");
                    new Thread(() -> {
                        JSONObject rep = ModelProfileManager.probeCapabilities(getApplicationContext(), "primary");
                        boolean ok = rep != null && rep.optBoolean("reachable", true) && !rep.has("error");
                        String summary = ok
                                ? "✅ 模型已测通并保存，现在可以直接开始对话了。"
                                : "⚠ 模型已保存，但连通测试暂未通过，请检查网络或密钥后重试。";
                        runOnUiThread(() -> addSystemNote(summary));
                    }).start();
                })
                .setNegativeButton("取消", null)
                .show();
    }

    // ==================== CommandCoordinator.UiSink 回调实现 ====================

    private void trackUserPrompt(String text) {
        if (text == null) return;
        String t = text.trim();
        if (t.isEmpty()) return;
        if (!t.startsWith("[请电脑仔细想一想]") && !t.startsWith("🧠 [升维交主脑]")) {
            lastTrackedUserPrompt = t;
        } else if (lastTrackedUserPrompt.isEmpty()) {
            lastTrackedUserPrompt = t;
        }
    }

    @Override
    public void onUserTurn(String text) {
        runOnUiThread(() -> {
            if (!"chat".equals(activeTab)) switchTab("chat");
            removeWelcomeCardIfPresent();
            activePendingStatusView = null;
            if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            trackUserPrompt(text);
            addBubble("你", text, true);
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onFastReflexHit(FastNluEngine.FastResult result) {
        recordAudit(true, "本地秒执行", result.badge, "已自动备份操作前状态", result.summary);
        runOnUiThread(() -> {
            activePendingStatusView = null;
            if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            String body = result.summary != null ? result.summary : "";
            if (result.badge != null && result.badge.startsWith("🩺")) {
                body = sanitizeDoctorJargon(body)
                        + "\n\n👉 也可点击顶部 **「🩺 体检授权」** 标签查看各项准备度并一键开启权限";
            }
            addBubble("⚡ 本地秒执行", "**" + result.badge + "**\n" + body, false);
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onSystemNote(String note) {
        runOnUiThread(() -> {
            TextView tv = addSystemNote(note);
            if (note != null && (note.contains("⏳") || note.contains("思考中") || note.contains("电脑端"))) {
                activePendingStatusView = tv;
            }
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onThought(String thought) {
        runOnUiThread(() -> {
            addThoughtCard(thought);
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onAssistantMessage(String markdown, String modelTag) {
        runOnUiThread(() -> {
            activePendingStatusView = null;
            if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            addBubble("ShellMind · " + modelTag, markdown, false);
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onDesktopProgressUpdate(
            String requestId, String stepText, boolean backgroundAppActive, String appName) {
        runOnUiThread(() -> {
            if (bgProgressBanner != null && tvBgProgressPill != null) {
                if (backgroundAppActive) {
                    String extra = (stepText != null && !stepText.trim().isEmpty())
                            ? (" · " + stepText.trim())
                            : ((appName != null && !appName.trim().isEmpty()) ? (" · " + appName.trim()) : "");
                    tvBgProgressPill.setText("🖥 电脑正在后台副屏帮你查信息（不影响当前屏幕）" + extra);
                    bgProgressBanner.setVisibility(isChatPaneVisible() ? View.VISIBLE : View.GONE);
                } else {
                    bgProgressBanner.setVisibility(View.GONE);
                }
            }
            if (stepText != null && !stepText.trim().isEmpty() && layoutMessages != null) {
                String line = (backgroundAppActive ? "🖥 " : "⏳ ") + stepText.trim();
                if (activePendingStatusView != null && activePendingStatusView.getParent() == layoutMessages) {
                    activePendingStatusView.setText(line);
                } else if (isChatPaneVisible()) {
                    activePendingStatusView = addSystemNote(line, true);
                }
            }
        });
    }

    @Override
    public void onRealtimeApprovalRequest(CommandCoordinator.RealtimeApprovalRequest req) {
        if (req == null || req.approvalId.isEmpty()) return;
        runOnUiThread(() -> {
            renderRealtimeApprovalBannerCard(req);
            if (isModuleVisible("exo")) {
                String updatedSummary = formatHumanExoDynamics(lastExoProbeStatus);
                exoLastDynSummary = updatedSummary;
                if (activeExoDynSummaryView != null) {
                    activeExoDynSummaryView.setText(updatedSummary);
                }
                if (activeExoPendingQuestionsBox != null) {
                    renderPendingQuestionsBox(activeExoPendingQuestionsBox, lastExoProbeStatus, activeExoDynSummaryView);
                }
            }
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onRealtimeApprovalResolved(String approvalId, boolean approved) {
        if (approvalId == null || approvalId.trim().isEmpty()) return;
        final String cleanId = approvalId.trim();
        runOnUiThread(() -> {
            View existing = activeApprovalInlineViews.remove(cleanId);
            if (existing != null && realtimeApprovalContainer != null) {
                realtimeApprovalContainer.removeView(existing);
            }
            if (realtimeApprovalContainer != null && activeApprovalInlineViews.isEmpty()) {
                realtimeApprovalContainer.setVisibility(View.GONE);
            }
            if (isModuleVisible("exo")) {
                String updatedSummary = formatHumanExoDynamics(lastExoProbeStatus);
                exoLastDynSummary = updatedSummary;
                if (activeExoDynSummaryView != null) {
                    activeExoDynSummaryView.setText(updatedSummary);
                }
                if (activeExoPendingQuestionsBox != null) {
                    renderPendingQuestionsBox(activeExoPendingQuestionsBox, lastExoProbeStatus, activeExoDynSummaryView);
                }
            }
            syncSessionBarFromDiskQuietly();
        });
    }

    private void syncActiveRealtimeApprovalsUi() {
        if (realtimeApprovalContainer == null) return;
        List<CommandCoordinator.RealtimeApprovalRequest> active = CommandCoordinator.getActiveApprovalRequests();
        java.util.Set<String> keep = new java.util.HashSet<>();
        for (CommandCoordinator.RealtimeApprovalRequest req : active) {
            if (req != null && !req.approvalId.isEmpty()) {
                keep.add(req.approvalId);
                renderRealtimeApprovalBannerCard(req);
            }
        }
        java.util.Iterator<java.util.Map.Entry<String, View>> it = activeApprovalInlineViews.entrySet().iterator();
        while (it.hasNext()) {
            java.util.Map.Entry<String, View> e = it.next();
            if (!keep.contains(e.getKey())) {
                realtimeApprovalContainer.removeView(e.getValue());
                it.remove();
            }
        }
        realtimeApprovalContainer.setVisibility(activeApprovalInlineViews.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void renderRealtimeApprovalBannerCard(final CommandCoordinator.RealtimeApprovalRequest req) {
        if (realtimeApprovalContainer == null || req == null || req.approvalId.isEmpty()) return;
        View old = activeApprovalInlineViews.remove(req.approvalId);
        if (old != null) {
            realtimeApprovalContainer.removeView(old);
        }

        LinearLayout card = makeCard("#261318", "#EF4444", theme.cornerRadiusDp);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(dp(12), dp(6), dp(12), dp(2));
        card.setLayoutParams(clp);

        TextView tvTitle = new TextView(this);
        String riskTag = !req.riskLevel.isEmpty() ? (" [" + req.riskLevel + "]") : "";
        tvTitle.setText("🛡 电脑端请求安全审批" + riskTag);
        tvTitle.setTextColor(Color.parseColor("#FCA5A5"));
        tvTitle.setTextSize(13f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        card.addView(tvTitle);

        if (!req.stepReached.isEmpty()) {
            TextView tvStep = new TextView(this);
            tvStep.setText("执行到：" + req.stepReached);
            tvStep.setTextColor(Color.parseColor("#CBD5E1"));
            tvStep.setTextSize(11.5f);
            tvStep.setPadding(0, dp(2), 0, 0);
            card.addView(tvStep);
        }

        TextView tvSummary = new TextView(this);
        String detail = !req.summary.isEmpty() ? req.summary : req.humanReason;
        if (!req.humanReason.isEmpty() && !req.humanReason.equals(detail)) {
            detail = detail + "\n" + req.humanReason;
        }
        tvSummary.setText(detail.isEmpty() ? "电脑端请求你确认是否允许本次敏感操作" : detail);
        tvSummary.setTextColor(Color.parseColor("#F8FAFC"));
        tvSummary.setTextSize(12f);
        tvSummary.setPadding(0, dp(3), 0, dp(8));
        card.addView(tvSummary);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setBaselineAligned(false);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        btnRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final Button btnApprove = makeActionBtn("✅ 允许本次执行", "#166534", "#FFFFFF");
        btnApprove.setTextSize(12f);
        applyBtnHeightSpec(btnApprove, 38, 8, 6);
        LinearLayout.LayoutParams lpA = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lpA.setMarginEnd(dp(6));
        btnApprove.setLayoutParams(lpA);

        final Button btnReject = makeActionBtn("❌ 拒绝并拦截", "#7F1D1D", "#FFFFFF");
        btnReject.setTextSize(12f);
        applyBtnHeightSpec(btnReject, 38, 8, 6);
        btnReject.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        final String effectivePrompt = !req.originalPrompt.isEmpty() ? req.originalPrompt : lastTrackedUserPrompt;
        btnApprove.setOnClickListener(v -> {
            btnApprove.setEnabled(false);
            btnReject.setEnabled(false);
            btnApprove.setText("⏳ 批准中…");
            ExoRemoteClient.approveRemoteActionAsync(MainActivity.this, req.approvalId, true, (resp, expired) ->
                    runOnUiThread(() -> {
                        if (expired) {
                            if (!effectivePrompt.isEmpty()) {
                                addSystemNote("⏱ 原审批单已超时，正在自动携带一次性授权重新提交任务…");
                                CommandCoordinator.dispatchRecoveryToExoAsync(
                                        MainActivity.this, effectivePrompt, "✅ 审批超时自动续跑",
                                        false, false, true, false);
                            } else {
                                addSystemNote("⏱ 该审批单已超时失效，已自动清理。");
                            }
                        } else if (resp != null && resp.optBoolean("ok", false)) {
                            addSystemNote("✅ 已允许电脑本次执行，电脑端继续处理中…");
                        } else {
                            String err = resp != null ? resp.optString("error", "审批请求未送达") : "审批请求未送达";
                            btnApprove.setEnabled(true);
                            btnReject.setEnabled(true);
                            btnApprove.setText("✅ 允许本次执行");
                            Toast.makeText(getApplicationContext(), "⚠ 审批失败：" + err, Toast.LENGTH_LONG).show();
                        }
                    }));
        });

        btnReject.setOnClickListener(v -> {
            btnApprove.setEnabled(false);
            btnReject.setEnabled(false);
            btnReject.setText("⏳ 拦截中…");
            ExoRemoteClient.approveRemoteActionAsync(MainActivity.this, req.approvalId, false, (resp, expired) ->
                    runOnUiThread(() -> {
                        if (expired) {
                            addSystemNote("⏱ 该审批单已超时，已自动清理。");
                        } else if (resp != null && resp.optBoolean("ok", false)) {
                            addSystemNote("❌ 已拒绝并拦截电脑本次敏感操作。");
                        } else {
                            String err = resp != null ? resp.optString("error", "拒绝请求未送达") : "拒绝请求未送达";
                            btnApprove.setEnabled(true);
                            btnReject.setEnabled(true);
                            btnReject.setText("❌ 拒绝并拦截");
                            Toast.makeText(getApplicationContext(), "⚠ 操作失败：" + err, Toast.LENGTH_LONG).show();
                        }
                    }));
        });

        btnRow.addView(btnApprove);
        btnRow.addView(btnReject);
        card.addView(btnRow);

        activeApprovalInlineViews.put(req.approvalId, card);
        realtimeApprovalContainer.addView(card);
        realtimeApprovalContainer.setVisibility(View.VISIBLE);
    }

    @Override
    public void onStructuredFailureCard(HarnessSessionStore.FailureMeta meta) {
        runOnUiThread(() -> {
            if (!"chat".equals(activeTab)) switchTab("chat");
            activePendingStatusView = null;
            if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            renderFailureRecoveryCard(meta, true);
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onToolAudit(boolean approved, String title, String detail) {
        recordAudit(approved, title, title, "", detail);
        runOnUiThread(() -> {
            addCmdResultCard(approved, title, detail);
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onCheckpoint(String pkg, String reason, String resumePrompt) {
        runOnUiThread(() -> {
            if (!"chat".equals(activeTab)) switchTab("chat");
            try {
                JSONObject cp = new JSONObject()
                        .put("pkg", pkg != null ? pkg : "")
                        .put("reason", reason != null ? reason : "")
                        .put("resumePrompt", resumePrompt != null ? resumePrompt : "");
                addCheckpointCard(cp, true);
            } catch (Throwable ignored) {}
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onSessionTimelineReplaced() {
        runOnUiThread(() -> {
            if (!"chat".equals(activeTab)) switchTab("chat");
            renderActiveHarnessTimeline();
        });
    }

    @Override
    public void onThemeUpdated() {
        runOnUiThread(this::applyTheme);
    }

    @Override
    public void onConfigUpdated() {
        runOnUiThread(() -> {
            refreshModelSpinner();
            updateModeButton();
            if (isModulePaneVisible()) renderActiveTabPanel();
        });
    }

    @Override
    public void onIncomingDesktopPairRequest(MobileCompanionServer.IncomingPairRequest req) {
        showIncomingPairApprovalDialog(req);
    }

    @Override
    public boolean requestHighRiskApproval(String purpose, String cmd, String expectedChange) {
        return askUserApproval(purpose, cmd, expectedChange);
    }

    @Override
    public void onBusyStateChanged(boolean isBusy) {
        this.busy = isBusy;
        runOnUiThread(() -> {
            btnSend.setText(isBusy ? "插话" : "执行");
            if (!isBusy) {
                activePendingStatusView = null;
                if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            }
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public Activity getHostActivity() {
        return this;
    }

    @Override
    public String requestCredentialCard(String slot, String title, String presetProvider, String reason) {
        if (isFinishing() || isDestroyed()) {
            return "{\"cancelled\":true,\"message\":\"当前界面已关闭，请打开 ShellMind 主界面重试\"}";
        }
        CountDownLatch latch = new CountDownLatch(1);
        pendingLatches.add(latch);
        final String[] resultHolder = {"{\"cancelled\":true,\"message\":\"机主暂不配置\"}"};
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) {
                latch.countDown();
                return;
            }
            switchTab("chat");
            String targetSlot = "helper".equals(slot) ? "helper" : "primary";
            LinearLayout card = makeCard("#101724", "#38BDF8", theme.cornerRadiusDp);
            card.addView(makeSectionHeader("🔐 " + title + "（仅存本机 · 密钥绝不上云）"));

            if (reason != null && !reason.trim().isEmpty()) {
                TextView tvReason = new TextView(this);
                tvReason.setText(reason.trim());
                tvReason.setTextColor(Color.parseColor("#CBD5E1"));
                tvReason.setTextSize(12f);
                tvReason.setPadding(0, dp(4), 0, dp(6));
                card.addView(tvReason);
            }

            final String[] selProto = {ModelProfileManager.PROTO_OPENAI};
            final String[] selLabel = {title};

            String defUrl = "";
            String defModel = "";
            for (String[] tpl : ModelProfileManager.PROVIDER_TEMPLATES) {
                if (tpl[0].equalsIgnoreCase(presetProvider)) {
                    selLabel[0] = tpl[1];
                    defUrl = tpl[2];
                    selProto[0] = tpl[3];
                    defModel = tpl[4];
                    break;
                }
            }

            EditText etUrl = makeStyledEdit(defUrl, "模型服务地址（选上方模板会自动填好）", false);
            EditText etModel = makeStyledEdit(defModel, "模型名称（选上方模板会自动填好）", false);
            EditText etKey = makeStyledEdit("", "粘贴模型密钥（仅存在你手机里，绝不上传）", true);

            HorizontalScrollView hs = new HorizontalScrollView(this);
            hs.setHorizontalScrollBarEnabled(false);
            LinearLayout chips = new LinearLayout(this);
            chips.setOrientation(LinearLayout.HORIZONTAL);
            chips.setBaselineAligned(false);
            chips.setGravity(Gravity.CENTER_VERTICAL);
            chips.setPadding(0, dp(4), 0, dp(6));
            for (String[] tpl : ModelProfileManager.PROVIDER_TEMPLATES) {
                Button cb = makeActionBtn(tpl[1], "#1E293B", "#CBD5E1");
                applyBtnHeightSpec(cb, 32, 10, 6);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                clp.setMarginEnd(dp(6));
                cb.setLayoutParams(clp);
                cb.setOnClickListener(v -> {
                    selLabel[0] = tpl[1];
                    selProto[0] = tpl[3];
                    if (!tpl[2].isEmpty()) etUrl.setText(tpl[2]);
                    if (!tpl[4].isEmpty()) etModel.setText(tpl[4]);
                });
                chips.addView(cb);
            }
            hs.addView(chips);
            card.addView(hs);

            card.addView(etUrl);
            LinearLayout mLpRow = new LinearLayout(this);
            mLpRow.setOrientation(LinearLayout.HORIZONTAL);
            mLpRow.setBaselineAligned(false);
            mLpRow.setGravity(Gravity.CENTER_VERTICAL);
            mLpRow.setPadding(0, dp(6), 0, dp(6));
            etModel.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button btnFetch = makeActionBtn("🔍 拉取", "#1E293B", "#38BDF8");
            applyBtnHeightSpec(btnFetch, 36, 10, 6);
            btnFetch.setMinWidth(dp(68));
            btnFetch.setMinimumWidth(dp(68));
            LinearLayout.LayoutParams fLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            fLp.setMarginStart(dp(6));
            btnFetch.setLayoutParams(fLp);
            mLpRow.addView(etModel);
            mLpRow.addView(btnFetch);
            card.addView(mLpRow);

            LinearLayout kRow = new LinearLayout(this);
            kRow.setOrientation(LinearLayout.HORIZONTAL);
            kRow.setBaselineAligned(false);
            kRow.setGravity(Gravity.CENTER_VERTICAL);
            etKey.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            Button btnPaste = makeActionBtn("📋 粘贴", "#1E293B", "#CBD5E1");
            applyBtnHeightSpec(btnPaste, 36, 10, 6);
            btnPaste.setMinWidth(dp(68));
            btnPaste.setMinimumWidth(dp(68));
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            pLp.setMarginStart(dp(6));
            btnPaste.setLayoutParams(pLp);
            kRow.addView(etKey);
            kRow.addView(btnPaste);
            card.addView(kRow);

            btnPaste.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null && cm.hasPrimaryClip() && cm.getPrimaryClip() != null && cm.getPrimaryClip().getItemCount() > 0) {
                    CharSequence cs = cm.getPrimaryClip().getItemAt(0).getText();
                    if (cs != null) etKey.setText(cs.toString().trim());
                }
            });

            btnFetch.setOnClickListener(v -> {
                String u = etUrl.getText().toString().trim();
                String k = etKey.getText().toString().trim();
                if (u.isEmpty() || k.isEmpty()) {
                    Toast.makeText(getApplicationContext(), "请先填好模型服务地址和密钥", Toast.LENGTH_SHORT).show();
                    return;
                }
                new Thread(() -> {
                    try {
                        List<String> list = ModelProfileManager.fetchRemoteModels(
                                getApplicationContext(), u, k, ModelProfileManager.inferProtocol(u, ""));
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            if (list.isEmpty()) {
                                Toast.makeText(getApplicationContext(), "无模型列表返回，可手填模型名", Toast.LENGTH_SHORT).show();
                                return;
                            }
                            String[] arr = list.toArray(new String[0]);
                            new AlertDialog.Builder(MainActivity.this)
                                    .setTitle("选择模型")
                                    .setItems(arr, (d2, i) -> etModel.setText(arr[i]))
                                    .show();
                        });
                    } catch (Throwable err) {
                        runOnUiThread(() -> Toast.makeText(getApplicationContext(), "拉取失败: " + err.getMessage(), Toast.LENGTH_SHORT).show());
                    }
                }).start();
            });

            LinearLayout btnRow = new LinearLayout(this);
            btnRow.setOrientation(LinearLayout.HORIZONTAL);
            btnRow.setBaselineAligned(false);
            btnRow.setGravity(Gravity.CENTER_VERTICAL);
            btnRow.setPadding(0, dp(10), 0, 0);
            btnRow.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            Button btnSave = makeActionBtn("✅ 本地测通并保存", "#166534", "#FFFFFF");
            Button btnCancel = makeActionBtn("暂不配置", "#252936", "#CBD5E1");
            applyBtnHeightSpec(btnSave, 38, 8, 6);
            applyBtnHeightSpec(btnCancel, 38, 8, 6);
            LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1.4f);
            sLp.setMarginEnd(dp(8));
            btnSave.setLayoutParams(sLp);
            btnCancel.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            btnSave.setOnClickListener(v -> {
                String u = etUrl.getText().toString().trim();
                String m = etModel.getText().toString().trim();
                String k = etKey.getText().toString().trim();
                if (u.isEmpty() || m.isEmpty() || k.isEmpty()) {
                    Toast.makeText(getApplicationContext(), "请先把服务地址、模型名称和密钥填完整", Toast.LENGTH_SHORT).show();
                    return;
                }
                btnSave.setEnabled(false);
                btnSave.setText("测通中...");
                new Thread(() -> {
                    try {
                        String proto = ModelProfileManager.inferProtocol(u, "");
                        ModelProfileManager.saveCredentialsAndEndpoint(
                                getApplicationContext(), targetSlot, selLabel[0], u, proto, m, k);
                        JSONObject rep = ModelProfileManager.probeCapabilities(getApplicationContext(), targetSlot);
                        resultHolder[0] = rep.toString();
                    } catch (Throwable t) {
                        resultHolder[0] = "{\"error\":\"测通异常\"}";
                    } finally {
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                refreshModelSpinner();
                                layoutMessages.removeView(card);
                                addSystemNote("🔐 已在本地完成「" + selLabel[0] + " / " + m + "」配置与测通（密钥未上传云端）。");
                            }
                            latch.countDown();
                        });
                    }
                }).start();
            });

            btnCancel.setOnClickListener(v -> {
                layoutMessages.removeView(card);
                latch.countDown();
            });

            btnRow.addView(btnSave);
            btnRow.addView(btnCancel);
            card.addView(btnRow);
            layoutMessages.addView(card);
            scrollToBottom();
        });
        try {
            latch.await(5, TimeUnit.MINUTES);
        } catch (InterruptedException ignored) {
        } finally {
            pendingLatches.remove(latch);
        }
        return resultHolder[0];
    }

    // ==================== 主题、设置与 UI 组件方法 ====================

    private void applyTheme() {
        theme = ThemeManager.load(this);
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.parseColor("#08090C"));
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.parseColor("#11131A"));
        int accentColor = ThemeManager.parseColorSafe(theme.accent, Color.parseColor("#FF1E3C"));

        rootContainer.setBackgroundColor(bgColor);
        topBar.setBackgroundColor(surfaceColor);
        tabBar.setBackgroundColor(surfaceColor);
        if (harnessSessionBar != null) harnessSessionBar.setBackgroundColor(surfaceColor);
        bottomBar.setBackgroundColor(surfaceColor);
        accentBar.setBackgroundColor(accentColor);
        accentDivider.setBackgroundColor(accentColor);
        if (splitDivider != null) {
            splitDivider.setBackgroundColor(ThemeManager.parseColorSafe(theme.border, Color.parseColor("#262C3D")));
        }
        btnLogs.setTextColor(accentColor);

        Window win = getWindow();
        if (win != null) {
            win.setStatusBarColor(surfaceColor);
            win.setNavigationBarColor(surfaceColor);
        }

        GradientDrawable sendBg = new GradientDrawable();
        sendBg.setColor(accentColor);
        sendBg.setCornerRadius(dp(Math.min(18, theme.cornerRadiusDp + 2)));
        btnSend.setBackground(sendBg);
        rebuildTabStrip();
    }

    private void updateModeButton() {
        boolean hasSeed = PrivilegeSeedManager.hasWriteSecureSettings(this);
        boolean shiReady = PrivilegeExecutor.isShizukuGranted();
        if (hasSeed && shiReady) {
            btnMode.setText("完整就绪✓");
            btnMode.setTextColor(Color.parseColor("#4ADE80"));
        } else if (hasSeed) {
            btnMode.setText("副屏待激活");
            btnMode.setTextColor(Color.parseColor("#FBBF24"));
        } else if (shiReady) {
            btnMode.setText("副屏已开✓");
            btnMode.setTextColor(Color.parseColor("#4ADE80"));
        } else {
            btnMode.setText("基础模式");
            btnMode.setTextColor(Color.parseColor("#94A3B8"));
        }
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("shellmind_cfg", MODE_PRIVATE);
    }

    private String getApiKey() {
        return prefs().getString("api_key", "").trim();
    }

    private void showSettingsDialog() {
        ScrollView scroll = new ScrollView(this);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(10));
        box.setBackgroundColor(ThemeManager.parseColorSafe(theme.surface, Color.parseColor("#11131A")));
        scroll.addView(box);

        TextView title = new TextView(this);
        title.setText("⚙ ShellMind v" + BuildConfig.VERSION_NAME + " 模型与外观设置");
        title.setTextColor(Color.parseColor("#F3F4F6"));
        title.setTextSize(15.5f);
        title.setTypeface(null, Typeface.BOLD);
        box.addView(title);

        box.addView(makeFieldLabel("手机模型密钥（选填；连电脑可不填，仅保存在本机）"));
        EditText etKey = makeStyledEdit(getApiKey(), "粘贴你的模型密钥（选填）", true);
        box.addView(etKey);

        box.addView(makeFieldLabel("模型服务地址（选填，默认无需修改）"));
        EditText etBase = makeStyledEdit(prefs().getString("base_url", DEFAULT_BASE_URL), "模型服务地址（选填，默认无需修改）", false);
        box.addView(etBase);

        box.addView(makeFieldLabel("思考深度"));
        String[] thinkPolicies = {"AUTO", "LOW", "HIGH", "XHIGH"};
        String[] thinkLabels = {"自动判断（推荐）", "快速回答", "深入思考", "全力深度推理"};
        Spinner spThink = new Spinner(this);
        ArrayAdapter<String> thinkAdapter = new ArrayAdapter<>(this, R.layout.spinner_item, thinkLabels);
        thinkAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        spThink.setAdapter(thinkAdapter);
        spThink.setBackgroundResource(R.drawable.bg_spinner_input);
        spThink.setPopupBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.parseColor("#191C26")));
        spThink.setMinimumHeight(dp(42));
        spThink.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        String curPolicy = ConfigManager.getThinkingPolicy(this);
        for (int i = 0; i < thinkPolicies.length; i++) {
            if (thinkPolicies[i].equalsIgnoreCase(curPolicy)) spThink.setSelection(i);
        }
        box.addView(spThink);

        box.addView(makeFieldLabel("界面主题"));
        String[] themeItems = new String[ThemeManager.PRESET_NAMES.length + 1];
        System.arraycopy(ThemeManager.PRESET_NAMES, 0, themeItems, 0, ThemeManager.PRESET_NAMES.length);
        themeItems[ThemeManager.PRESET_NAMES.length] = "自定义外观 (" + theme.name + ")";

        Spinner spTheme = new Spinner(this);
        ArrayAdapter<String> themeAdapter = new ArrayAdapter<>(this, R.layout.spinner_item, themeItems);
        themeAdapter.setDropDownViewResource(R.layout.spinner_dropdown_item);
        spTheme.setAdapter(themeAdapter);
        spTheme.setBackgroundResource(R.drawable.bg_spinner_input);
        spTheme.setPopupBackgroundDrawable(new android.graphics.drawable.ColorDrawable(Color.parseColor("#191C26")));
        spTheme.setMinimumHeight(dp(42));
        spTheme.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        int savedPreset = prefs().getInt("theme_preset", 0);
        spTheme.setSelection(savedPreset >= 0 && savedPreset < ThemeManager.PRESET_NAMES.length
                ? savedPreset : ThemeManager.PRESET_NAMES.length);
        box.addView(spTheme);

        final EditText etThemeJson = makeStyledEdit(theme.toJsonString(), "{ ... }", false);
        etThemeJson.setSingleLine(false);
        etThemeJson.setMinLines(4);
        etThemeJson.setMaxLines(7);
        etThemeJson.setTypeface(Typeface.MONOSPACE);
        etThemeJson.setTextSize(11.5f);
        etThemeJson.setVisibility(View.GONE);

        Button btnAdvThemeToggle = makeActionBtn("🎨 高级自定义外观参数（开发者）", "#181C28", "#94A3B8");
        btnAdvThemeToggle.setTextSize(11.5f);
        applyBtnHeightSpec(btnAdvThemeToggle, 36, 10, 6);
        LinearLayout.LayoutParams advLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        advLp.setMargins(0, dp(10), 0, dp(4));
        btnAdvThemeToggle.setLayoutParams(advLp);
        btnAdvThemeToggle.setOnClickListener(v -> {
            boolean vis = etThemeJson.getVisibility() == View.VISIBLE;
            etThemeJson.setVisibility(vis ? View.GONE : View.VISIBLE);
            btnAdvThemeToggle.setText(vis ? "🎨 高级自定义外观参数（开发者）" : "▴ 收起高级外观参数");
        });
        box.addView(btnAdvThemeToggle);
        box.addView(etThemeJson);

        box.addView(makeFieldLabel("界面布局与快捷工具"));
        LinearLayout quickToolsRow = new LinearLayout(this);
        quickToolsRow.setOrientation(LinearLayout.HORIZONTAL);
        quickToolsRow.setPadding(0, dp(2), 0, dp(4));
        addFlexBtn(quickToolsRow, "🪟 开关悬浮球", "#1E2538", "#FBBF24", v -> {
            if (!Settings.canDrawOverlays(this)) {
                openOverlayPermissionSettings();
                return;
            }
            OverlayHudManager.toggleHud(this);
            toast(OverlayHudManager.isShowingAny() ? "正在收起悬浮球" : "已开启悬浮球");
        });
        addFlexBtn(quickToolsRow, "📋 查看日志", "#1E2538", "#F87171", v -> showAuditLogs());
        addFlexBtn(quickToolsRow, "🧩 恢复默认布局", "#17253B", "#38BDF8", v -> {
            WorkspaceLayoutConfig resetCfg = WorkspaceLayoutConfig.defaults();
            applyWorkspaceLayoutFromAi(resetCfg, resetCfg.getSideModule(), "已恢复默认界面布局");
        });
        box.addView(quickToolsRow);

        final String initialJson = theme.toJsonString().trim();

        new AlertDialog.Builder(this)
                .setView(scroll)
                .setPositiveButton("保存生效", (d, w) -> {
                    prefs().edit()
                            .putString("api_key", etKey.getText().toString().trim())
                            .putString("base_url", etBase.getText().toString().trim())
                            .putString("thinking_policy", thinkPolicies[spThink.getSelectedItemPosition()])
                            .apply();
                    ModelProfileManager.syncPrimaryFromPrefs(this);
                    refreshModelSpinner();

                    String editedJson = etThemeJson.getText().toString().trim();
                    int selectedThemePos = spTheme.getSelectedItemPosition();
                    if (!editedJson.equals(initialJson)) {
                        try {
                            ThemeManager.applyPatchAndSave(this, new JSONObject(editedJson));
                        } catch (Exception e) {
                            toastLong("外观参数格式有误，已保留原主题");
                        }
                    } else if (selectedThemePos < ThemeManager.PRESET_NAMES.length) {
                        ThemeManager.savePreset(this, selectedThemePos);
                    }
                    applyTheme();
                    addSystemNote("✨ 设置与主题（" + theme.name + "）已实时生效。");
                })
                .setNeutralButton("清空当前对话记忆", (d, w) -> {
                    CommandCoordinator.clearSessionHistory(this);
                    renderActiveHarnessTimeline();
                    toast("已重置当前对话记录");
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private TextView makeFieldLabel(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(Color.parseColor("#94A3B8"));
        tv.setTextSize(12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(10), 0, dp(4));
        return tv;
    }

    private EditText makeStyledEdit(String value, String hint, boolean password) {
        EditText et = new EditText(this);
        et.setText(value);
        et.setHint(hint);
        et.setTextColor(Color.parseColor("#F3F4F6"));
        et.setHintTextColor(Color.parseColor("#64748B"));
        et.setTextSize(13f);
        if (password) {
            et.setSingleLine(true);
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        et.setBackgroundResource(R.drawable.bg_input);
        et.setPadding(dp(11), dp(7), dp(11), dp(7));
        return et;
    }

    private boolean askUserApproval(String purpose, String cmd, String change) {
        if (isFinishing() || isDestroyed()) return false;
        CountDownLatch latch = new CountDownLatch(1);
        pendingLatches.add(latch);
        AtomicBoolean result = new AtomicBoolean(false);
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) {
                latch.countDown();
                return;
            }
            switchTab("chat");
            LinearLayout card = makeCard("#191217", theme.accent, theme.cornerRadiusDp);
            TextView title = new TextView(this);
            title.setText("⚠ 高危命令拦截 [" + currentMode.tag + "]");
            title.setTextColor(ThemeManager.parseColorSafe(theme.accent, Color.parseColor("#FF1E3C")));
            title.setTypeface(null, Typeface.BOLD);
            card.addView(title);

            TextView meta = new TextView(this);
            meta.setText("调用目的：" + purpose + "\n预计改动：" + change);
            meta.setTextColor(Color.parseColor("#E2E8F0"));
            meta.setPadding(0, dp(6), 0, dp(6));
            card.addView(meta);

            TextView code = new TextView(this);
            code.setText(cmd);
            code.setTextColor(Color.parseColor("#38BDF8"));
            code.setTypeface(Typeface.MONOSPACE);
            code.setBackgroundColor(Color.parseColor("#08090C"));
            code.setPadding(dp(10), dp(8), dp(10), dp(8));
            card.addView(code);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(10), 0, 0);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            Button ok = makeActionBtn("允许执行", theme.accent, "#FFFFFF");
            Button no = makeActionBtn("拒绝执行", "#252936", "#CBD5E1");
            applyBtnHeightSpec(ok, 40, 8, 7);
            applyBtnHeightSpec(no, 40, 8, 7);
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            lp.setMarginEnd(dp(8));
            ok.setLayoutParams(lp);
            no.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            ok.setOnClickListener(v -> { layoutMessages.removeView(card); result.set(true); latch.countDown(); });
            no.setOnClickListener(v -> { layoutMessages.removeView(card); result.set(false); latch.countDown(); });

            row.addView(ok);
            row.addView(no);
            card.addView(row);
            layoutMessages.addView(card);
            scrollToBottom();
        });
        try {
            latch.await(5, TimeUnit.MINUTES);
        } catch (InterruptedException ignored) {
        } finally {
            pendingLatches.remove(latch);
        }
        return result.get();
    }

    // ==================== Harness 会话栏与时间轴持久化恢复 ====================

    private void removeWelcomeCardIfPresent() {
        if (layoutMessages == null) return;
        for (int i = layoutMessages.getChildCount() - 1; i >= 0; i--) {
            View child = layoutMessages.getChildAt(i);
            if ("welcome_card".equals(child.getTag())) {
                layoutMessages.removeViewAt(i);
            }
        }
    }

    private void runCommandWithCurrentContext(String prompt) {
        if (prompt == null || prompt.trim().isEmpty()) return;
        if (!"chat".equals(activeTab)) switchTab("chat");
        CommandCoordinator.dispatchAsync(this, prompt.trim(), false);
    }

    private void updateHarnessSessionBar(HarnessSessionStore.SessionMeta meta) {
        if (meta == null) return;
        if (tvSessionTitle != null) {
            String badge;
            if (HarnessSessionStore.STATUS_RUNNING.equals(meta.status)) {
                badge = "🟢 运行中";
            } else if (HarnessSessionStore.STATUS_WAITING_HUMAN.equals(meta.status)) {
                badge = "⏸ 待接手";
            } else {
                badge = meta.messageCount + "条";
            }
            tvSessionTitle.setText(meta.title + " · " + badge);
            if (HarnessSessionStore.STATUS_WAITING_HUMAN.equals(meta.status)) {
                tvSessionTitle.setTextColor(Color.parseColor("#FBBF24"));
            } else if (HarnessSessionStore.STATUS_RUNNING.equals(meta.status)) {
                tvSessionTitle.setTextColor(Color.parseColor("#4ADE80"));
            } else {
                tvSessionTitle.setTextColor(Color.parseColor("#CBD5E1"));
            }
        }
        lastRenderedSessionId = meta.id;
        lastRenderedUpdatedAt = meta.updatedAt;
        lastRenderedMsgCount = meta.messageCount;
        lastRenderedStatus = meta.status;
    }

    private void setupChatOverlayBanners() {
        LinearLayout bannerHost = chatPane != null ? chatPane : rootContainer;
        if (bannerHost == null || scrollView == null) return;
        int insertIdx = bannerHost.indexOfChild(scrollView);
        if (insertIdx < 0) insertIdx = bannerHost.getChildCount();

        bgProgressBanner = new LinearLayout(this);
        bgProgressBanner.setOrientation(LinearLayout.HORIZONTAL);
        bgProgressBanner.setBaselineAligned(false);
        bgProgressBanner.setGravity(Gravity.CENTER_VERTICAL);
        bgProgressBanner.setPadding(dp(12), dp(6), dp(12), dp(6));
        GradientDrawable bgPill = new GradientDrawable();
        bgPill.setColor(Color.parseColor("#0F2338"));
        bgPill.setStroke(dp(1), Color.parseColor("#38BDF8"));
        bgPill.setCornerRadius(dp(10));
        bgProgressBanner.setBackground(bgPill);
        LinearLayout.LayoutParams bgLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bgLp.setMargins(dp(12), dp(6), dp(12), dp(2));
        bgProgressBanner.setLayoutParams(bgLp);
        bgProgressBanner.setVisibility(View.GONE);

        tvBgProgressPill = new TextView(this);
        tvBgProgressPill.setText("🖥 电脑正在后台副屏帮你查信息（不影响当前屏幕）");
        tvBgProgressPill.setTextColor(Color.parseColor("#BAE6FD"));
        tvBgProgressPill.setTextSize(12f);
        tvBgProgressPill.setTypeface(null, Typeface.BOLD);
        bgProgressBanner.addView(tvBgProgressPill);
        bannerHost.addView(bgProgressBanner, insertIdx);

        handoffResumeBanner = new LinearLayout(this);
        handoffResumeBanner.setOrientation(LinearLayout.HORIZONTAL);
        handoffResumeBanner.setBaselineAligned(false);
        handoffResumeBanner.setGravity(Gravity.CENTER_VERTICAL);
        handoffResumeBanner.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable hPill = new GradientDrawable();
        hPill.setColor(Color.parseColor("#1D190C"));
        hPill.setStroke(dp(1), Color.parseColor("#F59E0B"));
        hPill.setCornerRadius(dp(10));
        handoffResumeBanner.setBackground(hPill);
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hLp.setMargins(dp(12), dp(6), dp(12), dp(2));
        handoffResumeBanner.setLayoutParams(hLp);
        handoffResumeBanner.setVisibility(View.GONE);

        TextView tvHandoffHint = new TextView(this);
        tvHandoffHint.setText("👋 正在等待你登录或验证");
        tvHandoffHint.setTextColor(Color.parseColor("#FDE68A"));
        tvHandoffHint.setTextSize(12f);
        tvHandoffHint.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        handoffResumeBanner.addView(tvHandoffHint);

        btnHandoffContinue = makeActionBtn("✅ 我已弄好，让电脑继续", "#F59E0B", "#0B0F19");
        btnHandoffContinue.setTextSize(11.5f);
        applyBtnHeightSpec(btnHandoffContinue, 32, 10, 5);
        btnHandoffContinue.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnHandoffContinue.setOnClickListener(v -> {
            handoffResumeBanner.setVisibility(View.GONE);
            String promptToResume = !pendingHandoffResumePrompt.isEmpty()
                    ? pendingHandoffResumePrompt
                    : lastTrackedUserPrompt;
            CommandCoordinator.dispatchRecoveryToExoAsync(
                    MainActivity.this,
                    promptToResume,
                    "✅ 我已弄好，让电脑继续",
                    false,
                    false,
                    false,
                    true);
        });
        handoffResumeBanner.addView(btnHandoffContinue);
        bannerHost.addView(handoffResumeBanner, insertIdx + 1);

        realtimeApprovalContainer = new LinearLayout(this);
        realtimeApprovalContainer.setOrientation(LinearLayout.VERTICAL);
        realtimeApprovalContainer.setVisibility(View.GONE);
        bannerHost.addView(realtimeApprovalContainer, insertIdx + 2);
        syncActiveRealtimeApprovalsUi();
    }

    private void refreshTimelineFromDiskIfStale() {
        HarnessSessionStore.SessionMeta latest = HarnessSessionStore.ensureActiveSession(this);
        int diskCount = HarnessSessionStore.getTimelineCount(this, latest.id);
        long diskLastTs = HarnessSessionStore.getLastEventTs(this, latest.id);
        if (!latest.id.equals(lastRenderedSessionId)
                || latest.updatedAt != lastRenderedUpdatedAt
                || latest.messageCount != lastRenderedMsgCount
                || diskCount != lastRenderedTimelineCount
                || diskLastTs != lastRenderedLastEventTs
                || !Objects.equals(latest.status, lastRenderedStatus)) {
            CommandCoordinator.reloadActiveSessionIntoMemory(this);
            renderActiveHarnessTimeline();
        }
    }

    private void syncSessionBarFromDiskQuietly() {
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(this);
        updateHarnessSessionBar(meta);
    }

    private void renderActiveHarnessTimeline() {
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(this);
        updateHarnessSessionBar(meta);
        if (layoutMessages == null) return;
        layoutMessages.removeAllViews();
        activePendingStatusView = null;
        if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
        lastTrackedUserPrompt = "";

        List<HarnessSessionStore.TimelineEvent> events = HarnessSessionStore.loadTimelineEvents(this, meta.id);
        lastRenderedTimelineCount = events.size();
        lastRenderedLastEventTs = events.isEmpty() ? 0L : events.get(events.size() - 1).ts;
        if (events.isEmpty()) {
            addWelcomeCard();
            return;
        }
        for (HarnessSessionStore.TimelineEvent ev : events) {
            String t = ev.type != null ? ev.type : HarnessSessionStore.TYPE_SYSTEM;
            if (HarnessSessionStore.TYPE_USER.equals(t)) {
                String speaker = (ev.title != null && !ev.title.isEmpty()) ? ev.title : "你";
                trackUserPrompt(ev.body);
                addBubble(speaker, ev.body, true, false);
            } else if (HarnessSessionStore.TYPE_THOUGHT.equals(t)) {
                addThoughtCard(ev.body, false);
            } else if (HarnessSessionStore.TYPE_TOOL.equals(t)) {
                addCmdResultCard(ev.ok, ev.title, ev.body, false);
            } else if (HarnessSessionStore.TYPE_FAST_REFLEX.equals(t)) {
                String speaker = (ev.title != null && !ev.title.isEmpty()) ? ev.title : "⚡ 本地秒执行";
                addBubble(speaker, ev.body, false, false);
            } else if (HarnessSessionStore.TYPE_ASSISTANT.equals(t)) {
                String speaker = (ev.title != null && !ev.title.isEmpty()) ? ev.title : "ShellMind";
                addBubble(speaker, ev.body, false, false);
            } else if (HarnessSessionStore.TYPE_CHECKPOINT.equals(t)) {
                JSONObject cp = ev.checkpoint;
                if (cp == null) {
                    cp = new JSONObject();
                    try {
                        cp.put("reason", ev.body);
                        cp.put("resumePrompt", "我已在小窗处理完登录/验证，请继续刚才的后台任务");
                    } catch (Throwable ignored) {}
                }
                addCheckpointCard(cp, false);
            } else if (HarnessSessionStore.TYPE_FAILURE_CARD.equals(t)) {
                renderFailureRecoveryCard(ev.getFailureMeta(), false);
            } else {
                addSystemNote(ev.body, false);
            }
        }
        scrollToBottom();
    }

    private void createAndSwitchNewSession() {
        if (CommandCoordinator.isAgentLoopRunning()) {
            Toast.makeText(getApplicationContext(), "⏳ 当前有任务正在执行，请先等待完成或点 [⏹ 急停]", Toast.LENGTH_SHORT).show();
            return;
        }
        HarnessSessionStore.createNewSession(this, null);
        CommandCoordinator.reloadActiveSessionIntoMemory(this);
        if (!"chat".equals(activeTab)) switchTab("chat");
        renderActiveHarnessTimeline();
        Toast.makeText(getApplicationContext(), "已新建独立会话", Toast.LENGTH_SHORT).show();
    }

    private void showSessionManagerDialog() {
        HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(this);
        List<HarnessSessionStore.SessionMeta> sessions = HarnessSessionStore.listSessions(this);

        ScrollView sv = new ScrollView(this);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));
        root.setBackgroundColor(ThemeManager.parseColorSafe(theme.surface, Color.parseColor("#11131A")));
        sv.addView(root);

        TextView sub = new TextView(this);
        sub.setText("当前对话：" + active.title + "（" + active.messageCount + " 条记录）");
        sub.setTextColor(Color.parseColor("#94A3B8"));
        sub.setTextSize(12f);
        sub.setPadding(0, 0, 0, dp(8));
        root.addView(sub);

        LinearLayout quickRow = new LinearLayout(this);
        quickRow.setOrientation(LinearLayout.HORIZONTAL);
        quickRow.setBaselineAligned(false);
        quickRow.setGravity(Gravity.CENTER_VERTICAL);
        quickRow.setPadding(0, 0, 0, dp(10));
        quickRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        Button btnRename = makeActionBtn("✏ 重命名", "#1E293B", "#E2E8F0");
        Button btnCompact = makeActionBtn("🗜 精简上下文", "#162A3A", "#38BDF8");
        Button btnDelete = makeActionBtn("🗑 删除当前", "#2D1820", "#F87171");

        applyBtnHeightSpec(btnRename, 36, 6, 6);
        applyBtnHeightSpec(btnCompact, 36, 6, 6);
        applyBtnHeightSpec(btnDelete, 36, 6, 6);

        LinearLayout.LayoutParams q1 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        q1.setMarginEnd(dp(6));
        LinearLayout.LayoutParams q2 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f);
        q2.setMarginEnd(dp(6));
        LinearLayout.LayoutParams q3 = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        btnRename.setLayoutParams(q1);
        btnCompact.setLayoutParams(q2);
        btnDelete.setLayoutParams(q3);
        btnRename.setTextSize(11.5f);
        btnCompact.setTextSize(11.5f);
        btnDelete.setTextSize(11.5f);

        quickRow.addView(btnRename);
        quickRow.addView(btnCompact);
        quickRow.addView(btnDelete);
        root.addView(quickRow);

        Button btnExportMd = makeActionBtn("📤 导出并分享对话", "#182234", "#38BDF8");
        btnExportMd.setTextSize(12f);
        applyBtnHeightSpec(btnExportMd, 38, 10, 7);
        LinearLayout.LayoutParams exLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        exLp.setMargins(0, 0, 0, dp(10));
        btnExportMd.setLayoutParams(exLp);
        btnExportMd.setOnClickListener(v -> {
            String res = CommandCoordinator.exportAndShareActiveSession(MainActivity.this, active.id, true);
            toastLong(res);
        });
        root.addView(btnExportMd);

        final AlertDialog[] dlgHolder = new AlertDialog[1];

        btnRename.setOnClickListener(v -> {
            if (dlgHolder[0] != null) dlgHolder[0].dismiss();
            EditText etName = makeStyledEdit(active.title, "输入新会话标题", false);
            new AlertDialog.Builder(this)
                    .setTitle("重命名当前会话")
                    .setView(etName)
                    .setPositiveButton("保存", (d, w) -> {
                        String nt = etName.getText().toString().trim();
                        if (!nt.isEmpty()) {
                            HarnessSessionStore.renameSession(this, active.id, nt);
                            syncSessionBarFromDiskQuietly();
                        }
                    })
                    .setNegativeButton("取消", null)
                    .show();
        });

        btnCompact.setOnClickListener(v -> {
            if (CommandCoordinator.isAgentLoopRunning()) {
                Toast.makeText(getApplicationContext(), "⏳ 任务执行中，请稍后再压缩上下文", Toast.LENGTH_SHORT).show();
                return;
            }
            int removed = HarnessSessionStore.compactLlmHistory(this, active.id, 8);
            CommandCoordinator.reloadActiveSessionIntoMemory(this);
            renderActiveHarnessTimeline();
            if (dlgHolder[0] != null) dlgHolder[0].dismiss();
            Toast.makeText(getApplicationContext(),
                    removed > 0 ? "已压缩上下文（清理 " + removed + " 条旧消息）" : "当前上下文已足够精简",
                    Toast.LENGTH_SHORT).show();
        });

        btnDelete.setOnClickListener(v -> {
            if (CommandCoordinator.isAgentLoopRunning()) {
                Toast.makeText(getApplicationContext(), "⏳ 任务执行中，请先停止再删除会话", Toast.LENGTH_SHORT).show();
                return;
            }
            HarnessSessionStore.deleteSession(this, active.id);
            CommandCoordinator.reloadActiveSessionIntoMemory(this);
            renderActiveHarnessTimeline();
            if (dlgHolder[0] != null) dlgHolder[0].dismiss();
            Toast.makeText(getApplicationContext(), "已删除会话并切换到最近会话", Toast.LENGTH_SHORT).show();
        });

        TextView listHeader = new TextView(this);
        listHeader.setText("全部对话（点击切换）：");
        listHeader.setTextColor(Color.parseColor("#CBD5E1"));
        listHeader.setTextSize(12f);
        listHeader.setTypeface(null, Typeface.BOLD);
        listHeader.setPadding(0, dp(2), 0, dp(6));
        root.addView(listHeader);

        for (HarnessSessionStore.SessionMeta s : sessions) {
            boolean isCur = s.id.equals(active.id);
            String stLabel;
            if (HarnessSessionStore.STATUS_RUNNING.equals(s.status)) {
                stLabel = "🟢 运行中";
            } else if (HarnessSessionStore.STATUS_WAITING_HUMAN.equals(s.status)) {
                stLabel = "⏸ 待接手";
            } else {
                stLabel = "空闲";
            }

            LinearLayout row = makeCard(
                    isCur ? "#1B2436" : "#151822",
                    isCur ? theme.accent : "#282C3A",
                    10);
            TextView tvTitle = new TextView(this);
            tvTitle.setText((isCur ? "▶ " : "") + s.title);
            tvTitle.setTextColor(Color.parseColor(isCur ? "#FFFFFF" : "#E2E8F0"));
            tvTitle.setTextSize(13f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            row.addView(tvTitle);

            TextView tvMeta = new TextView(this);
            tvMeta.setText(s.messageCount + " 条记录 · " + stLabel);
            tvMeta.setTextColor(Color.parseColor("#94A3B8"));
            tvMeta.setTextSize(11.5f);
            tvMeta.setPadding(0, dp(2), 0, 0);
            row.addView(tvMeta);

            row.setOnClickListener(v -> {
                if (!isCur && CommandCoordinator.isAgentLoopRunning()) {
                    toast("⏳ 当前有任务正在执行，请先等待完成或点 [⏹ 急停]");
                    return;
                }
                HarnessSessionStore.switchSession(this, s.id);
                CommandCoordinator.reloadActiveSessionIntoMemory(this);
                if (!"chat".equals(activeTab)) switchTab("chat");
                renderActiveHarnessTimeline();
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
            });
            root.addView(row);
        }

        dlgHolder[0] = new AlertDialog.Builder(this)
                .setTitle("☰ 历史对话管理")
                .setView(sv)
                .setPositiveButton("＋ 新对话", (d, w) -> createAndSwitchNewSession())
                .setNegativeButton("关闭", null)
                .show();
    }

    private void addCheckpointCard(JSONObject cp, boolean scroll) {
        String pkg = cp != null ? cp.optString("pkg", "").trim() : "";
        String reason = cp != null ? cp.optString("reason", "").trim() : "";
        if (reason.isEmpty()) reason = "遇到登录、验证或最终确认界面，请顺手处理后点下方按钮继续";
        String resumePrompt = cp != null ? cp.optString("resumePrompt", "").trim() : "";
        if (resumePrompt.isEmpty()) resumePrompt = "我已在小窗处理完登录/验证，请继续刚才的后台任务";

        LinearLayout card = makeCard("#1A1710", "#F59E0B", theme.cornerRadiusDp);
        TextView header = new TextView(this);
        header.setText("⏸ 待人工接手（Checkpoint）" + (!pkg.isEmpty() ? " · " + pkg : ""));
        header.setTextColor(Color.parseColor("#FBBF24"));
        header.setTextSize(12.5f);
        header.setTypeface(null, Typeface.BOLD);
        card.addView(header);

        TextView body = new TextView(this);
        body.setText(reason);
        body.setTextColor(Color.parseColor("#E2E8F0"));
        body.setTextSize(12.5f);
        body.setPadding(0, dp(5), 0, dp(8));
        card.addView(body);

        final String finalPrompt = resumePrompt;
        Button btnResume = makeActionBtn("▶ 我处理完了，继续执行", "#F59E0B", "#0B0F19");
        applyBtnHeightSpec(btnResume, 38, 10, 7);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnResume.setLayoutParams(lp);
        btnResume.setOnClickListener(v -> runCommandWithCurrentContext(finalPrompt));
        card.addView(btnResume);

        layoutMessages.addView(card);
        if (scroll) scrollToBottom();
    }

    private void renderFailureRecoveryCard(HarnessSessionStore.FailureMeta meta) {
        renderFailureRecoveryCard(meta, true);
    }

    private void renderFailureRecoveryCard(HarnessSessionStore.FailureMeta meta, boolean scroll) {
        if (layoutMessages == null) return;
        final HarnessSessionStore.FailureMeta safe = meta != null ? meta : new HarnessSessionStore.FailureMeta();
        final String rawHandoffPkg = safe.handoffPackage != null ? safe.handoffPackage.trim() : "";
        final String approvalId = safe.approvalId != null ? safe.approvalId.trim() : "";
        final String resolvedHandoffPkg = ExoRemoteClient.resolveHandoffPackageString(this, rawHandoffPkg);
        final String kind = CommandCoordinator.normalizeFailureKind(safe.failureKind, approvalId, resolvedHandoffPkg);
        final String stepReached = safe.stepReached != null ? safe.stepReached.trim() : "";
        final String reason = (safe.humanReason != null && !safe.humanReason.trim().isEmpty())
                ? safe.humanReason.trim()
                : "电脑端本次未能完整走完";
        final String effectivePrompt = (safe.originalPrompt != null && !safe.originalPrompt.trim().isEmpty())
                ? safe.originalPrompt.trim()
                : lastTrackedUserPrompt;

        boolean isApprovalKind = CommandCoordinator.FAILURE_APPROVAL_REQUIRED.equals(kind) || !approvalId.isEmpty();
        boolean isHandoffKind = CommandCoordinator.FAILURE_HANDOFF_REQUIRED.equals(kind) || !resolvedHandoffPkg.isEmpty();
        boolean isModelOrTimeoutKind = CommandCoordinator.FAILURE_MODEL_RATE_LIMIT.equals(kind)
                || CommandCoordinator.FAILURE_TOOL_TIMEOUT.equals(kind)
                || CommandCoordinator.FAILURE_EMPTY_REPLY.equals(kind)
                || CommandCoordinator.FAILURE_INTERRUPTED.equals(kind);
        boolean isActionPause = isApprovalKind || isHandoffKind;

        LinearLayout card = makeCard(
                isActionPause ? "#21190F" : "#241317",
                isActionPause ? "#F59E0B" : "#EF4444",
                theme.cornerRadiusDp);

        TextView header = new TextView(this);
        String headerText;
        if (isApprovalKind) {
            headerText = "🛡 电脑端请求安全审批";
        } else if (isHandoffKind) {
            headerText = "👋 需要你顺手登录或验证";
        } else if (CommandCoordinator.FAILURE_PHONE_OFFLINE.equals(kind)) {
            headerText = "📴 手机通道暂未联通";
        } else if (CommandCoordinator.FAILURE_MODEL_RATE_LIMIT.equals(kind)) {
            headerText = "🚦 电脑主模型限流繁忙";
        } else if (CommandCoordinator.FAILURE_TOOL_TIMEOUT.equals(kind)) {
            headerText = "⏱ 电脑执行超时未返回";
        } else if (CommandCoordinator.FAILURE_INTERRUPTED.equals(kind)) {
            headerText = "⏹ 任务已被中断";
        } else if (CommandCoordinator.FAILURE_EMPTY_REPLY.equals(kind)) {
            headerText = "📭 电脑模型未返回正文";
        } else {
            headerText = "⚠ 电脑端本次未走完";
        }
        header.setText(headerText);
        header.setTextColor(Color.parseColor(isActionPause ? "#FBBF24" : "#F87171"));
        header.setTextSize(13f);
        header.setTypeface(null, Typeface.BOLD);
        card.addView(header);

        if (!stepReached.isEmpty()) {
            TextView tvStep = new TextView(this);
            tvStep.setText("已执行到：" + stepReached);
            tvStep.setTextColor(Color.parseColor("#CBD5E1"));
            tvStep.setTextSize(12f);
            tvStep.setPadding(0, dp(4), 0, 0);
            card.addView(tvStep);
        }

        TextView tvReason = new TextView(this);
        tvReason.setText("卡住原因：" + reason);
        tvReason.setTextColor(Color.parseColor("#F1F5F9"));
        tvReason.setTextSize(12.5f);
        tvReason.setPadding(0, dp(4), 0, dp(8));
        card.addView(tvReason);

        Button b1Local = makeActionBtn(
                "📱 改由手机本机后台查",
                CommandCoordinator.FAILURE_PHONE_OFFLINE.equals(kind)
                        || CommandCoordinator.FAILURE_TOOL_FAILED.equals(kind) ? "#0369A1" : "#162A3A",
                CommandCoordinator.FAILURE_PHONE_OFFLINE.equals(kind)
                        || CommandCoordinator.FAILURE_TOOL_FAILED.equals(kind) ? "#FFFFFF" : "#38BDF8");
        b1Local.setOnClickListener(v -> {
            if (!"chat".equals(activeTab)) switchTab("chat");
            CommandCoordinator.dispatchLocalOnlyOverrideAsync(MainActivity.this, effectivePrompt);
        });

        final Button b2Approve = makeActionBtn(
                "✅ 允许电脑本次执行",
                isApprovalKind ? "#166534" : "#1B2A22",
                isApprovalKind ? "#FFFFFF" : "#4ADE80");
        final Button b2Reject = makeActionBtn("❌ 拒绝并拦截", "#7F1D1D", "#FFFFFF");
        b2Approve.setOnClickListener(v -> {
            if (!approvalId.isEmpty()) {
                b2Approve.setEnabled(false);
                b2Reject.setEnabled(false);
                b2Approve.setText("⏳ 批准中…");
                ExoRemoteClient.approveRemoteActionAsync(MainActivity.this, approvalId, true, (resp, expired) ->
                        runOnUiThread(() -> {
                            if (expired) {
                                addSystemNote("⏱ 原审批已超时，正在自动携带一次性授权重新提交任务…");
                                CommandCoordinator.dispatchRecoveryToExoAsync(
                                        MainActivity.this, effectivePrompt, "✅ 审批超时自动续跑",
                                        false, false, true, false);
                            } else if (resp != null && resp.optBoolean("ok", false)) {
                                b2Approve.setText("✅ 已批准执行");
                                addSystemNote("✅ 已发送授权批准，电脑端继续执行中…");
                            } else {
                                b2Approve.setEnabled(true);
                                b2Reject.setEnabled(true);
                                b2Approve.setText("✅ 允许电脑本次执行");
                                String err = resp != null ? resp.optString("error", "请求未送达") : "请求未送达";
                                Toast.makeText(getApplicationContext(), "⚠ 审批发送失败：" + err, Toast.LENGTH_LONG).show();
                            }
                        }));
            } else {
                CommandCoordinator.dispatchRecoveryToExoAsync(
                        MainActivity.this, effectivePrompt, "✅ 允许电脑本次执行",
                        false, false, true, false);
            }
        });
        b2Reject.setOnClickListener(v -> {
            if (approvalId.isEmpty()) return;
            b2Approve.setEnabled(false);
            b2Reject.setEnabled(false);
            b2Reject.setText("⏳ 拦截中…");
            ExoRemoteClient.approveRemoteActionAsync(MainActivity.this, approvalId, false, (resp, expired) ->
                    runOnUiThread(() -> {
                        b2Reject.setText("❌ 已拒绝拦截");
                        addSystemNote(expired ? "⏱ 该审批已超时，已自动清理。" : "❌ 已拒绝并拦截电脑本次操作。");
                    }));
        });

        Button b3Handoff = makeActionBtn(
                "👋 切前台我来登录/验证",
                isHandoffKind ? "#B45309" : "#292014",
                isHandoffKind ? "#FFFFFF" : "#FBBF24");
        b3Handoff.setOnClickListener(v -> {
            pendingHandoffResumePrompt = effectivePrompt;
            if (handoffResumeBanner != null) {
                handoffResumeBanner.setVisibility(View.VISIBLE);
            }
            boolean launched = false;
            String targetPkg = ExoRemoteClient.resolveHandoffPackageString(MainActivity.this, rawHandoffPkg);
            if (!targetPkg.isEmpty()) {
                try {
                    Intent launch = getPackageManager().getLaunchIntentForPackage(targetPkg);
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startActivity(launch);
                        launched = true;
                    }
                } catch (Throwable ignored) {}
            }
            Toast.makeText(
                    getApplicationContext(),
                    launched
                            ? "已为你打开应用，完成后点顶部「我已弄好，让电脑继续」"
                            : "请切到目标应用完成登录/验证，回来后点顶部「我已弄好，让电脑继续」",
                    Toast.LENGTH_LONG).show();
        });

        Button b4Flash = makeActionBtn(
                "🔄 换备用轻量模型重跑",
                isModelOrTimeoutKind ? "#312E81" : "#1E2235",
                isModelOrTimeoutKind ? "#FFFFFF" : "#A5B4FC");
        b4Flash.setOnClickListener(v ->
                CommandCoordinator.dispatchRecoveryToExoAsync(
                        MainActivity.this, effectivePrompt, "🔄 换备用轻量模型重跑",
                        true, false, false, false));

        Button b5SkipApp = makeActionBtn(
                "💬 跳过翻 App 直接推荐", "#1F2433", "#E2E8F0");
        b5SkipApp.setOnClickListener(v ->
                CommandCoordinator.dispatchRecoveryToExoAsync(
                        MainActivity.this, effectivePrompt, "💬 跳过翻 App 直接推荐",
                        false, true, false, false));

        List<String> rankedKeys = CommandCoordinator.rankRecoveryActionsForFailure(kind, approvalId, resolvedHandoffPkg);
        List<Button> ordered = new ArrayList<>();
        for (String key : rankedKeys) {
            if ("approve".equals(key)) ordered.add(b2Approve);
            else if ("reject".equals(key)) ordered.add(b2Reject);
            else if ("handoff".equals(key)) ordered.add(b3Handoff);
            else if ("flash".equals(key)) ordered.add(b4Flash);
            else if ("local".equals(key)) ordered.add(b1Local);
            else if ("skip_app".equals(key)) ordered.add(b5SkipApp);
        }

        for (int i = 0; i < ordered.size(); i += 2) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, dp(3), 0, dp(3));
            row.setLayoutParams(rlp);

            Button left = ordered.get(i);
            left.setTextSize(11.5f);
            applyBtnHeightSpec(left, 38, 8, 6);
            if (i + 1 < ordered.size()) {
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                lLp.setMarginEnd(dp(6));
                left.setLayoutParams(lLp);
                row.addView(left);

                Button right = ordered.get(i + 1);
                right.setTextSize(11.5f);
                applyBtnHeightSpec(right, 38, 8, 6);
                right.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                row.addView(right);
            } else {
                left.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                row.addView(left);
            }
            card.addView(row);
        }

        layoutMessages.addView(card);
        if (scroll) scrollToBottom();
    }

    private void addThoughtCard(String thought) {
        addThoughtCard(thought, true);
    }

    private void addThoughtCard(String thought, boolean scroll) {
        LinearLayout card = makeCard("#12151E", theme.border, Math.max(8, theme.cornerRadiusDp - 2));
        TextView header = new TextView(this);
        header.setText("💡 思考过程（点击展开 / 折叠）");
        header.setTextColor(Color.parseColor("#94A3B8"));
        header.setTextSize(12f);
        header.setTypeface(null, Typeface.BOLD);

        LinearLayout bodyBox = new LinearLayout(this);
        bodyBox.setOrientation(LinearLayout.VERTICAL);
        bodyBox.setPadding(0, dp(6), 0, 0);
        bodyBox.setVisibility(View.GONE);
        MarkdownRenderer.renderInto(this, bodyBox, thought, theme, 12f, "#8B92A5");

        header.setOnClickListener(v -> bodyBox.setVisibility(bodyBox.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        card.setOnClickListener(v -> bodyBox.setVisibility(bodyBox.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        card.addView(header);
        card.addView(bodyBox);
        layoutMessages.addView(card);
        if (scroll) scrollToBottom();
    }

    private void addCmdResultCard(boolean approved, String cmd, String output) {
        addCmdResultCard(approved, cmd, output, true);
    }

    private void addCmdResultCard(boolean approved, String cmd, String output, boolean scroll) {
        LinearLayout card = makeCard("#11141C", approved ? "#1F3B2C" : "#3F1D24", Math.max(8, theme.cornerRadiusDp - 2));
        TextView header = new TextView(this);
        header.setText((approved ? "✅ 已执行：" : "❌ 已拦截：") + cmd);
        header.setTextColor(Color.parseColor(approved ? "#4ADE80" : "#F87171"));
        header.setTextSize(11.8f);
        header.setTypeface(Typeface.MONOSPACE);

        TextView body = new TextView(this);
        body.setText(output.length() > 2000 ? output.substring(0, 2000) + "\n...(已截断)" : output);
        body.setTextColor(Color.parseColor("#CBD5E1"));
        body.setTextSize(11f);
        body.setTypeface(Typeface.MONOSPACE);
        body.setPadding(0, dp(6), 0, 0);
        body.setTextIsSelectable(true);
        body.setVisibility(View.GONE);

        header.setOnClickListener(v -> body.setVisibility(body.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        card.setOnClickListener(v -> body.setVisibility(body.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        card.addView(header);
        card.addView(body);
        layoutMessages.addView(card);
        if (scroll) scrollToBottom();
    }

    private void addBubble(String sender, String text, boolean isUser) {
        addBubble(sender, text, isUser, true);
    }

    private void addBubble(String sender, String text, boolean isUser, boolean scroll) {
        final String associatedUserPrompt = lastTrackedUserPrompt;
        LinearLayout card = makeCard(isUser ? theme.userCard : theme.card,
                isUser ? theme.accent : theme.border, theme.cornerRadiusDp);
        LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) card.getLayoutParams();
        lp.gravity = isUser ? Gravity.END : Gravity.START;
        card.setLayoutParams(lp);

        TextView label = new TextView(this);
        label.setText(sender);
        label.setTextColor(isUser
                ? ThemeManager.parseColorSafe(theme.accent, Color.parseColor("#FF1E3C"))
                : Color.parseColor("#38BDF8"));
        label.setTextSize(11.5f);
        label.setTypeface(null, Typeface.BOLD);
        card.addView(label);

        LinearLayout mdBox = new LinearLayout(this);
        mdBox.setOrientation(LinearLayout.VERTICAL);
        mdBox.setPadding(0, dp(4), 0, 0);
        MarkdownRenderer.renderInto(this, mdBox, text, theme, 13.8f, "#F3F4F6");
        card.addView(mdBox);

        if (!isUser) {
            LinearLayout actionRow = new LinearLayout(this);
            actionRow.setOrientation(LinearLayout.HORIZONTAL);
            actionRow.setBaselineAligned(false);
            actionRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            actionRow.setPadding(0, dp(6), 0, 0);

            Button btnCopy = makeActionBtn("📋 复制", "#181C28", "#94A3B8");
            btnCopy.setTextSize(11f);
            applyBtnHeightSpec(btnCopy, 28, 10, 4);
            btnCopy.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            btnCopy.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("ShellMind", text != null ? text : ""));
                }
                Toast.makeText(getApplicationContext(), "已复制回复", Toast.LENGTH_SHORT).show();
            });
            actionRow.addView(btnCopy);

            if (ConfigManager.isPartEnabled(this, "exo-remote")) {
                Button btnEscalate = makeActionBtn("让电脑仔细想一想", "#231936", "#E879F9");
                btnEscalate.setTextSize(11f);
                applyBtnHeightSpec(btnEscalate, 28, 10, 4);
                LinearLayout.LayoutParams elp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                elp.setMarginStart(dp(6));
                btnEscalate.setLayoutParams(elp);
                btnEscalate.setOnClickListener(v -> {
                    switchTab("chat");
                    CommandCoordinator.dispatchEscalatedToMainBrainAsync(
                            MainActivity.this, associatedUserPrompt, text);
                });
                actionRow.addView(btnEscalate);
            }
            card.addView(actionRow);
        }

        layoutMessages.addView(card);
        if (scroll) scrollToBottom();
    }

    private TextView addSystemNote(String text) {
        return addSystemNote(text, true);
    }

    private TextView addSystemNote(String text, boolean scroll) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#8B92A5"));
        tv.setTextSize(12f);
        tv.setPadding(dp(4), dp(5), dp(4), dp(5));
        layoutMessages.addView(tv);
        if (scroll) scrollToBottom();
        return tv;
    }

    private LinearLayout makeCard(String fillHex, String strokeHex, int radiusDp) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(fillHex, Color.parseColor("#151822")));
        gd.setStroke(dp(1), ThemeManager.parseColorSafe(strokeHex, Color.parseColor("#282C3A")));
        gd.setCornerRadius(dp(radiusDp));
        box.setBackground(gd);
        box.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(5), 0, dp(5));
        box.setLayoutParams(lp);
        return box;
    }

    private void applyBtnHeightSpec(Button b, int minHeightDp, int padHDp, int padVDp) {
        int mh = dp(minHeightDp);
        b.setMinHeight(mh);
        b.setMinimumHeight(mh);
        b.setPadding(dp(padHDp), dp(padVDp), dp(padHDp), dp(padVDp));
    }

    private Button makeActionBtn(String text, String bgHex, String fgHex) {
        Button b = new Button(this);
        b.setText(text);
        b.setTextColor(ThemeManager.parseColorSafe(fgHex, Color.WHITE));
        b.setTextSize(12.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setAllCaps(false);
        int defaultMinH = dp(36);
        b.setMinHeight(defaultMinH);
        b.setMinimumHeight(defaultMinH);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setIncludeFontPadding(false);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(bgHex, Color.parseColor("#1F2433")));
        gd.setCornerRadius(dp(8));
        b.setBackground(gd);
        return b;
    }

    private void recordAudit(boolean ok, String purpose, String cmd, String change, String output) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        auditLogs.add("[" + ts + "] " + (ok ? "✅" : "❌") + "\n"
                + "动作: " + purpose + "\n详情: "
                + (output != null && output.length() > 220 ? output.substring(0, 220) + "..." : output));
    }

    private void showAuditLogs() {
        ScrollView sv = new ScrollView(this);
        TextView tv = new TextView(this);
        StringBuilder sb = new StringBuilder();
        synchronized (auditLogs) {
            if (auditLogs.isEmpty()) sb.append("本次会话暂无操作与改动记录。");
            else for (String s : auditLogs) sb.append(s).append("\n\n");
        }
        tv.setText(sb.toString());
        tv.setTextColor(Color.parseColor("#E2E8F0"));
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(dp(18), dp(14), dp(18), dp(14));
        tv.setBackgroundColor(ThemeManager.parseColorSafe(theme.surface, Color.parseColor("#11131A")));
        tv.setTextIsSelectable(true);
        sv.addView(tv);

        new AlertDialog.Builder(this)
                .setTitle("📋 操作记录日志")
                .setView(sv)
                .setPositiveButton("关闭", null)
                .show();
    }

    private void scrollToBottom() {
        scrollView.post(() -> scrollView.fullScroll(View.FOCUS_DOWN));
    }

    private void toast(String msg) {
        Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    }

    private void toastLong(String msg) {
        Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show();
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
