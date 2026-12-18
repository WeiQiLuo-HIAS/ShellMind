package io.github.shellmind;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.provider.Settings;
import android.text.Editable;
import android.text.InputType;
import android.text.TextPaint;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.animation.DecelerateInterpolator;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.CheckedTextView;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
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
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import rikka.shizuku.Shizuku;

/**
 * ShellMind 4.0 极简单主幕界面（随身外骨骼面罩）：
 * - 零底栏单一主幕 + 48dp 单行极简顶栏 + 左滑抽屉（随手暂存 / 我记住的事 / 以前聊过 / 设置与明暗切）；
 * - 华为平板/宽屏按 ScreenLayoutSpec 自动展开为常驻左栏 + 主对话流 + 按需右侧成品预览画板；
 * - 全部原高级模块（模型端点、电脑高级联动、快捷操作、能力清单、体检授权、12 项零件与吊装演示）完整收纳在
 *   「设置 -> 进阶选项（极客模式）」中按需展开，实现小白 0 干扰、老功能 0 丢失。
 */
public class MainActivity extends Activity implements CommandCoordinator.UiSink {

    private static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta";
    private static final String EXO_SPINNER_ITEM = "用电脑里的 AI";
    private static final int REQ_PICK_IMAGE = 2001;
    private static final int REQ_RECORD_AUDIO = 2002;
    private static final int REQ_POST_NOTIFICATIONS = 2003;
    private static final int REQ_CAPTURE_CAMERA = 2004;
    private static final int REQ_PICK_FILE = 2005;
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
            {"chat", "对话"},
            {"exo", "连接电脑"},
            {"console", "快捷操作"},
            {"assets", "应用直达"},
            {"memory", "暂存与记忆"},
            {"doctor", "设备体检"}
    };

    private static final String[][] ASSET_FILTERS = {
            {"all", "全部"},
            {"self", "应用状态"},
            {"oem", "手机自带 AI"},
            {"portals", "应用直达"},
            {"learned", "已学动作"},
            {"recipes", "应用配方"}
    };

    private FrameLayout rootContainer;
    private LinearLayout mainSplitContainer, tabletDrawerHost, chatPane, topBar, btnConnPill;
    private LinearLayout shareIntakeContainer, layoutMessages, composerWrap, plusSheet, bottomBar, btnVoiceSend;
    private LinearLayout layoutAssembledDeck;
    private LinearLayout tabletPreviewPane, previewHeader, layoutTabPanel, mobileDrawerHost;
    private LinearLayout bgProgressBanner, bgPeekPanel, handoffResumeBanner, realtimeApprovalContainer;
    private LinearLayout engineHostStrip, engineHostChipBtn, compactProgressBar, compactProgressDetailBox, engineQuestionsContainer;
    private LinearLayout drawerContentRoot, drawerTempList, drawerMemList, drawerHistoryList;
    private LinearLayout drawerRemoteShortcutRow, drawerOrganDeckRow;
    private View tabletDrawerDivider, topBarDivider, composerDivider, splitDivider, previewHeaderDivider;
    private View viewConnDot, drawerScrim, bgProgressDot, engineHostDot, compactProgressDot;
    private ImageView btnDrawerToggle, btnPreviewToggle, btnNewSession, btnPlus, ivVoiceSendIcon;
    private ImageView ivPreviewHeadIcon, btnClosePreview, drawerThemeBtn;
    private TextView tvConnStatus, tvVoiceSendLabel, tvPreviewTitle, tvBgProgressPill, tvBgPeekDetail, tvBgStopLink;
    private TextView tvEngineChannelBadge, tvEngineHostChipLabel, tvCompactProgressSummary, tvCompactProgressToggle, tvCompactProgressDetail;
    private TextView activePendingStatusView, drawerTempCount, drawerMemSyncLabel, tvDrawerRemoteLabel, tvDrawerDeckMeta;
    private java.lang.ref.WeakReference<AlertDialog> wirelessPairWizardDialogRef;
    private Runnable wirelessPairWizardRefreshAction;
    private java.lang.ref.WeakReference<AlertDialog> organDeckDialogRef;
    private Runnable organDeckDialogRefreshAction;
    private java.lang.ref.WeakReference<AlertDialog> activePairConnectDialogRef;
    private boolean pairConnectDialogShouldReopenOnResume = false;
    private boolean pairConnectDialogReplacing = false;
    private boolean lastPairConnectLanReady = false;
    private boolean lastPairConnectPreferRemotePrimary = false;
    private String activeShareCardTitle = null;
    private String activeShareCardPreview = null;
    private String activeShareCardFullText = null;
    private String activeShareCardImageB64 = null;
    private EditText etInput, etDrawerSearch;
    private Button btnHandoffContinue;
    private final java.util.Map<String, View> activeApprovalInlineViews = new java.util.LinkedHashMap<>();
    private ScrollView scrollView, scrollTabPanel;

    private boolean mobileDrawerOpen = false;
    private boolean rightPreviewOpen = false;
    private boolean plusSheetOpen = false;
    private boolean bgTaskPaused = false;
    private static final String PREF_AI_CONSULTANT_WELCOMED_V1 = "sm_ai_consultant_welcomed_v1";
    private static final String FIRST_CONSULTANT_GREETING_FALLBACK =
            "我已经连上了。你平时用手机和电脑最常干什么、最烦哪类琐事？直接说就行，我按你的习惯把最顺手的功能摆到眼前。";
    private final AtomicBoolean firstConsultantGreetingClaimed = new AtomicBoolean(false);
    private boolean usbConnectedCached = false;
    private boolean desktopConnectedCached = false;
    private boolean remoteEngineOnlineCached = false;
    private final OfflineDemoController offlineDemoController = new OfflineDemoController();
    private List<ExoRemoteClient.AgentHostInfo> cachedEngineHosts = Collections.emptyList();
    private List<ExoRemoteClient.DiscoveredEngineHost> cachedUdpDiscoveredHosts = Collections.emptyList();
    private final List<ExoRemoteClient.EngineQuestion> activeEngineQuestions = new ArrayList<>();
    static final long RESUME_ENGINE_SYNC_DELAY_MS = 300L;
    static final long RESUME_ENGINE_SYNC_DEBOUNCE_MS = 3_000L;
    private volatile long lastEngineStatusSuccessMs = 0L;
    private final AtomicBoolean resumeEngineStatusSyncInFlight = new AtomicBoolean(false);
    private final Runnable resumeEngineStatusSyncRunnable = this::triggerSilentEngineStatusSyncOnResume;
    private final android.os.Handler compactProgressHandler = new android.os.Handler(android.os.Looper.getMainLooper());
    private boolean compactProgressActive = false;
    private long compactProgressStartedMs = 0L;
    private String compactProgressBaseText = "";
    private final Runnable compactProgressTickRunnable = new Runnable() {
        @Override
        public void run() {
            if (!compactProgressActive || isFinishing() || isDestroyed()) return;
            updateCompactProgressElapsedText();
            compactProgressHandler.postDelayed(this, 1000L);
        }
    };
    private String drawerSearchQuery = "";
    private final List<DualMemoryVault.MemoryCard> cachedMemoryCards = new ArrayList<>();
    private boolean remoteMemoryCacheLoaded = false;
    private boolean memorySyncedWithDesktop = false;
    private String currentPreviewKind = "result"; // "result" | "module"
    private String currentPreviewTitle = "成品预览";
    private String currentPreviewBody = "";
    private String currentPreviewSummary = "";
    private float edgeTouchStartX = -1f;
    private float edgeTouchStartY = -1f;
    private boolean edgeSwipeTracking = false;
    private boolean drawerCloseSwipeTracking = false;
    private boolean voiceHoldToTalkActive = false;
    private boolean voiceHoldCancelPending = false;
    private float voiceHoldStartY = 0f;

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
    private String exoDialogueFeedCache = "点击「刷新对话流」拉取电脑端角色协作消息…";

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

        mainSplitContainer = findViewById(R.id.mainSplitContainer);
        tabletDrawerHost = findViewById(R.id.tabletDrawerHost);
        tabletDrawerDivider = findViewById(R.id.tabletDrawerDivider);
        chatPane = findViewById(R.id.chatPane);
        topBar = findViewById(R.id.topBar);
        topBarDivider = findViewById(R.id.topBarDivider);
        btnDrawerToggle = findViewById(R.id.btnDrawerToggle);
        btnConnPill = findViewById(R.id.btnConnPill);
        viewConnDot = findViewById(R.id.viewConnDot);
        tvConnStatus = findViewById(R.id.tvConnStatus);
        btnPreviewToggle = findViewById(R.id.btnPreviewToggle);
        btnNewSession = findViewById(R.id.btnNewSession);
        layoutAssembledDeck = findViewById(R.id.layoutAssembledDeck);
        shareIntakeContainer = findViewById(R.id.shareIntakeContainer);
        scrollView = findViewById(R.id.scrollView);
        layoutMessages = findViewById(R.id.layoutMessages);
        composerWrap = findViewById(R.id.composerWrap);
        composerDivider = findViewById(R.id.composerDivider);
        plusSheet = findViewById(R.id.plusSheet);
        bottomBar = findViewById(R.id.bottomBar);
        btnPlus = findViewById(R.id.btnPlus);
        etInput = findViewById(R.id.etInput);
        btnVoiceSend = findViewById(R.id.btnVoiceSend);
        ivVoiceSendIcon = findViewById(R.id.ivVoiceSendIcon);
        tvVoiceSendLabel = findViewById(R.id.tvVoiceSendLabel);
        splitDivider = findViewById(R.id.splitDivider);
        tabletPreviewPane = findViewById(R.id.tabletPreviewPane);
        previewHeader = findViewById(R.id.previewHeader);
        ivPreviewHeadIcon = findViewById(R.id.ivPreviewHeadIcon);
        tvPreviewTitle = findViewById(R.id.tvPreviewTitle);
        btnClosePreview = findViewById(R.id.btnClosePreview);
        previewHeaderDivider = findViewById(R.id.previewHeaderDivider);
        scrollTabPanel = findViewById(R.id.scrollTabPanel);
        layoutTabPanel = findViewById(R.id.layoutTabPanel);
        drawerScrim = findViewById(R.id.drawerScrim);
        mobileDrawerHost = findViewById(R.id.mobileDrawerHost);

        workspaceConfig = WorkspaceLayoutConfig.load(this);
        activeSideTab = resolveValidSideTabId();
        currentLayoutSpec = computeCurrentScreenLayoutSpec();
        theme = ThemeManager.load(this);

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
        buildDrawerContent();
        buildPlusSheet();

        if (btnDrawerToggle != null) {
            btnDrawerToggle.setOnClickListener(v -> toggleMobileDrawer());
        }
        if (drawerScrim != null) {
            drawerScrim.setOnClickListener(v -> closeMobileDrawer());
        }
        if (btnConnPill != null) {
            btnConnPill.setOnClickListener(v -> showPairConnectDialog());
        }
        if (btnNewSession != null) {
            btnNewSession.setOnClickListener(v -> createAndSwitchNewSession());
        }
        if (btnPreviewToggle != null) {
            btnPreviewToggle.setOnClickListener(v -> toggleRightPreviewPane());
        }
        if (btnClosePreview != null) {
            btnClosePreview.setOnClickListener(v -> closeRightPreviewPane());
        }
        if (btnPlus != null) {
            btnPlus.setOnClickListener(v -> togglePlusSheet());
        }
        if (btnVoiceSend != null) {
            btnVoiceSend.setOnClickListener(v -> handleVoiceOrSendClick());
            btnVoiceSend.setOnTouchListener((v, ev) -> handleVoiceSendTouch(v, ev));
        }
        if (etInput != null) {
            etInput.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override public void afterTextChanged(Editable s) {
                    updateVoiceSendButtonUi();
                }
            });
        }

        desktopConnectedCached = ConfigManager.isExoPaired(this);
        applyTheme();
        updateTopConnectionPill();
        applyResponsiveLayoutChrome();
        applySplitPaneLayout(false);

        CommandCoordinator.reloadActiveSessionIntoMemory(this);
        renderActiveHarnessTimeline();
        renderAssembledDeck(Collections.emptySet());
        refreshDrawerData();
        handleIncomingTabIntent(getIntent());

        // 冷启动主线程减负：将非首帧必须的重磁盘/包扫描与远程探测错峰延后到首帧绘制之后执行
        View decorForDeferred = getWindow() != null ? getWindow().getDecorView() : rootContainer;
        Runnable deferredWarmup = () -> {
            if (isFinishing() || isDestroyed()) return;
            new Thread(() -> {
                Context appCtx = getApplicationContext();
                ModelProfileManager.syncPrimaryFromPrefs(appCtx);
                PrivilegeExecutor.Mode bestMode = PrivilegeExecutor.detectBestMode();
                currentMode = bestMode;
                DeviceAssetCard.ensureLoaded(appCtx);
            }, "sm-cold-warmup").start();
            syncRemoteMemoryCardsAsync();
        };
        if (decorForDeferred != null) {
            decorForDeferred.postDelayed(deferredWarmup, 420L);
        } else {
            deferredWarmup.run();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIncomingTabIntent(intent);
    }

    private void handleIncomingTabIntent(Intent intent) {
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            Uri dataUri = intent.getData();
            if ("exo".equalsIgnoreCase(dataUri.getScheme()) && "pair".equalsIgnoreCase(dataUri.getHost())) {
                importExoPairUriAndConnect(dataUri.toString(), true);
            }
        }
        if (intent != null && Intent.ACTION_SEND.equals(intent.getAction())) {
            handleShareSendIntent(intent);
        }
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
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (!isDualPaneActive() && ev != null) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                edgeTouchStartX = ev.getX();
                edgeTouchStartY = ev.getY();
                edgeSwipeTracking = !mobileDrawerOpen && edgeTouchStartX <= dp(28);
                drawerCloseSwipeTracking = mobileDrawerOpen;
            } else if (action == MotionEvent.ACTION_MOVE) {
                float dx = ev.getX() - edgeTouchStartX;
                float dy = Math.abs(ev.getY() - edgeTouchStartY);
                if (edgeSwipeTracking && dx > dp(48) && dx > dy * 1.4f) {
                    edgeSwipeTracking = false;
                    openMobileDrawer();
                    return true;
                }
                if (drawerCloseSwipeTracking && dx < -dp(56) && Math.abs(dx) > dy * 1.4f) {
                    drawerCloseSwipeTracking = false;
                    closeMobileDrawer();
                    return true;
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                edgeSwipeTracking = false;
                drawerCloseSwipeTracking = false;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    @Override
    public void onBackPressed() {
        if (mobileDrawerOpen) {
            closeMobileDrawer();
            return;
        }
        if (plusSheetOpen) {
            setPlusSheetOpen(false);
            return;
        }
        if (rightPreviewOpen) {
            closeRightPreviewPane();
            return;
        }
        super.onBackPressed();
    }

    @Override
    public void onConfigurationChanged(Configuration newConfig) {
        super.onConfigurationChanged(newConfig);
        ThemeManager nextTheme = ThemeManager.load(this);
        if (theme == null || nextTheme.isDark != theme.isDark) {
            applyTheme();
        }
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
        return true;
    }

    private boolean isModulePaneVisible() {
        return rightPreviewOpen && "module".equals(currentPreviewKind);
    }

    private String getEffectiveModuleTabId() {
        if (rightPreviewOpen && "module".equals(currentPreviewKind)) {
            return resolveValidSideTabId();
        }
        return "chat".equals(activeTab) ? "" : activeTab;
    }

    private boolean isModuleVisible(String tabId) {
        if (tabId == null || tabId.isEmpty()) return false;
        return rightPreviewOpen && "module".equals(currentPreviewKind) && tabId.equals(activeSideTab);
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
        if (topBar != null) {
            topBar.setPadding(dp(compact ? 6 : 10), dp(compact ? 4 : 6), dp(compact ? 6 : 10), dp(compact ? 4 : 6));
        }
        updateChatPaneMaxWidthPadding();
    }

    private void updateChatPaneMaxWidthPadding() {
        if (scrollView == null) return;
        if (!isDualPaneActive() && currentLayoutSpec != null && currentLayoutSpec.chatMaxWidthDp > 0) {
            int totalW = (rootContainer != null && rootContainer.getWidth() > 0)
                    ? rootContainer.getWidth()
                    : dp(currentLayoutSpec.widthDp);
            int maxPx = dp(currentLayoutSpec.chatMaxWidthDp);
            int side = Math.max(0, (totalW - maxPx) / 2);
            scrollView.setPadding(side, 0, side, 0);
        } else if (scrollView.getPaddingLeft() != 0 || scrollView.getPaddingRight() != 0) {
            scrollView.setPadding(0, 0, 0, 0);
        }
    }

    private void mountDrawerIntoHost(LinearLayout targetHost) {
        if (drawerContentRoot == null || targetHost == null) return;
        if (drawerContentRoot.getParent() == targetHost) return;
        if (drawerContentRoot.getParent() instanceof ViewGroup) {
            ((ViewGroup) drawerContentRoot.getParent()).removeView(drawerContentRoot);
        }
        targetHost.removeAllViews();
        targetHost.addView(drawerContentRoot, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
    }

    private void applySplitPaneLayout(boolean animateModulePane) {
        if (chatPane == null) return;
        boolean dual = isDualPaneActive();
        if (dual) {
            mobileDrawerOpen = false;
            if (drawerScrim != null) drawerScrim.setVisibility(View.GONE);
            if (mobileDrawerHost != null) mobileDrawerHost.setVisibility(View.GONE);
            if (btnDrawerToggle != null) btnDrawerToggle.setVisibility(View.GONE);
            if (btnPreviewToggle != null) btnPreviewToggle.setVisibility(View.VISIBLE);

            mountDrawerIntoHost(tabletDrawerHost);
            if (tabletDrawerHost != null) {
                tabletDrawerHost.setVisibility(View.VISIBLE);
                tabletDrawerHost.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 0.29f));
            }
            if (tabletDrawerDivider != null) tabletDrawerDivider.setVisibility(View.VISIBLE);

            float mainWeight = rightPreviewOpen ? 0.41f : 0.71f;
            chatPane.setVisibility(View.VISIBLE);
            chatPane.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, mainWeight));

            if (splitDivider != null) splitDivider.setVisibility(rightPreviewOpen ? View.VISIBLE : View.GONE);
            if (tabletPreviewPane != null) {
                tabletPreviewPane.setVisibility(rightPreviewOpen ? View.VISIBLE : View.GONE);
                if (rightPreviewOpen) {
                    tabletPreviewPane.setLayoutParams(new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.MATCH_PARENT, 0.30f));
                }
            }
            refreshTimelineFromDiskIfStale();
            if (rightPreviewOpen) {
                renderRightPreviewContent();
                if (animateModulePane && !suppressNextPanelDropAnim
                        && workspaceConfig != null && workspaceConfig.isCraneAnimEnabled()) {
                    ModuleCraneAnimator.playSwapDrop(layoutTabPanel, false);
                }
            }
        } else {
            if (tabletDrawerHost != null) tabletDrawerHost.setVisibility(View.GONE);
            if (tabletDrawerDivider != null) tabletDrawerDivider.setVisibility(View.GONE);
            if (btnDrawerToggle != null) btnDrawerToggle.setVisibility(View.VISIBLE);
            if (btnPreviewToggle != null) btnPreviewToggle.setVisibility(View.GONE);
            mountDrawerIntoHost(mobileDrawerHost);

            if (rightPreviewOpen) {
                chatPane.setVisibility(View.GONE);
                if (splitDivider != null) splitDivider.setVisibility(View.GONE);
                if (tabletPreviewPane != null) {
                    tabletPreviewPane.setVisibility(View.VISIBLE);
                    tabletPreviewPane.setLayoutParams(new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                }
                renderRightPreviewContent();
                if (animateModulePane && !suppressNextPanelDropAnim
                        && workspaceConfig != null && workspaceConfig.isCraneAnimEnabled()) {
                    ModuleCraneAnimator.playSwapDrop(layoutTabPanel, false);
                }
            } else {
                if (splitDivider != null) splitDivider.setVisibility(View.GONE);
                if (tabletPreviewPane != null) tabletPreviewPane.setVisibility(View.GONE);
                chatPane.setVisibility(View.VISIBLE);
                chatPane.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                refreshTimelineFromDiskIfStale();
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

            currentLayoutSpec = computeCurrentScreenLayoutSpec();
            applyResponsiveLayoutChrome();

            String normHighlight = WorkspaceLayoutConfig.normalizeModuleId(highlightModuleId);
            if (normHighlight != null && workspaceConfig.isModuleVisible(normHighlight)) {
                String targetTab = WorkspaceLayoutConfig.toMainTabId(normHighlight);
                activeSideTab = targetTab;
                activeTab = targetTab;
                currentPreviewKind = "module";
                rightPreviewOpen = true;
            } else {
                activeSideTab = resolveValidSideTabId();
            }

            applySplitPaneLayout(false);

            if (workspaceConfig.isCraneAnimEnabled() && layoutTabPanel != null && rightPreviewOpen) {
                boolean withHaptic = ConfigManager.isHapticEnabled(this);
                ModuleCraneAnimator.playDropAndSnap(layoutTabPanel, withHaptic);
            }
            if (actionNote != null && !actionNote.trim().isEmpty()) {
                toast(actionNote.trim());
            }
        });
    }

    @Override
    public void onSurfaceAssembled(List<String> addedIds, List<String> dismissedIds, String reason) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            Set<String> animateSet = new LinkedHashSet<>();
            if (addedIds != null) {
                animateSet.addAll(addedIds);
            }
            renderAssembledDeck(animateSet);
            refreshDrawerData();
            refreshOrganDeckDialogIfShowing();
        });
    }

    @Override
    public void onOpenOrganDeckRequested() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            showOrganDeckDialog();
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
        View decorForResume = getWindow() != null ? getWindow().getDecorView() : rootContainer;
        Runnable resumeNetworkInit = () -> {
            if (isFinishing() || isDestroyed() || !activityVisible) return;
            if (!AutoStealthGuard.isLevel1ManualStealthActive(MainActivity.this)) {
                ExoRemoteClient.startOrEnsureMobileWorkerLoop(getApplicationContext());
                ExoRemoteClient.registerNetworkChangeListener(getApplicationContext(), () -> runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || !activityVisible) return;
                    if (AutoStealthGuard.isLevel1ManualStealthActive(MainActivity.this)) return;
                    probeDesktopConnectionStatusAsync();
                    refreshPairConnectDialogIfNeeded(false);
                    if (isModuleVisible("exo") && activeExoProbeRunner != null) {
                        activeExoProbeRunner.run();
                    }
                }));
                if (!offlineDemoController.isActive()) {
                    ExoHostProfileStore.HostProfile savedHost = ExoHostProfileStore.getActiveHost(getApplicationContext());
                    boolean alreadyConnected = usbConnectedCached || desktopConnectedCached || remoteEngineOnlineCached;
                    if (savedHost == null || !savedHost.hasAnyEndpoint() || !alreadyConnected) {
                        probeDesktopConnectionStatusAsync();
                    }
                }
            }
        };
        if (decorForResume != null) {
            decorForResume.post(resumeNetworkInit);
        } else {
            resumeNetworkInit.run();
        }
        compactProgressHandler.removeCallbacks(resumeEngineStatusSyncRunnable);
        compactProgressHandler.postDelayed(resumeEngineStatusSyncRunnable, RESUME_ENGINE_SYNC_DELAY_MS);
        ExoHostProfileStore.HostProfile resumeActiveHost = ExoHostProfileStore.getActiveHost(this);
        if (resumeActiveHost != null && !cachedEngineHosts.isEmpty()) {
            syncSelectedAgentHostDisplayNameFromLiveHosts(resumeActiveHost, cachedEngineHosts);
        }
        AutoStealthGuard.syncWatcherLifecycle(getApplicationContext());
        applySystemBarAppearance();
        updateTopConnectionPill();
        updateVoiceSendButtonUi();
        refreshTimelineFromDiskIfStale();
        renderAssembledDeck(Collections.emptySet());
        refreshDrawerData();
        syncActiveRealtimeApprovalsUi();
        showNextPendingIncomingPairRequestIfAny();
        refreshWirelessPairWizardIfShowing();
        refreshOrganDeckDialogIfShowing();
        refreshPairConnectDialogIfNeeded(true);
        if (isModulePaneVisible()) {
            renderActiveTabPanel();
        }
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) {
            applySystemBarAppearance();
        }
    }

    @Override
    protected void onPause() {
        activityVisible = false;
        sActivityVisible = false;
        updateChatForegroundVisible();
        cancelActivePairApprovalPoll();
        compactProgressHandler.removeCallbacks(resumeEngineStatusSyncRunnable);
        stopCompactProgressTicker();
        if (rootContainer != null) rootContainer.removeCallbacks(viewportRelayoutRunnable);
        ModuleCraneAnimator.cancelAndReset(layoutTabPanel);
        ExoRemoteClient.unregisterNetworkChangeListener(getApplicationContext());
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        activityVisible = false;
        sActivityVisible = false;
        updateChatForegroundVisible();
        cancelActivePairApprovalPoll();
        compactProgressHandler.removeCallbacks(resumeEngineStatusSyncRunnable);
        stopCompactProgressTicker();
        if (rootContainer != null) rootContainer.removeCallbacks(viewportRelayoutRunnable);
        ModuleCraneAnimator.cancelAndReset(layoutTabPanel);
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

    private void rebuildTabStrip() {
        updateTopConnectionPill();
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
        toast(isDualPaneActive() ? "已切换为双栏视图" : "已切换为单栏视图");
    }

    private void switchTab(String rawTabId) {
        if (rawTabId == null || rawTabId.trim().isEmpty()) return;
        String tabId = rawTabId.trim();
        if ("apps".equalsIgnoreCase(tabId)) {
            tabId = "assets";
        } else if ("tab_exo".equalsIgnoreCase(tabId)) {
            tabId = "exo";
        }
        if ("chat".equals(tabId)) {
            if ("exo".equals(activeSideTab)) {
                cancelActivePairApprovalPoll();
            }
            activeTab = "chat";
            rightPreviewOpen = false;
            applySplitPaneLayout(false);
            return;
        }
        if ("exo".equals(activeSideTab) && !"exo".equals(tabId)) {
            cancelActivePairApprovalPoll();
        }
        activeSideTab = tabId;
        activeTab = tabId;
        currentPreviewKind = "module";
        rightPreviewOpen = true;
        closeMobileDrawer();
        String mod = WorkspaceLayoutConfig.fromMainTabId(tabId);
        if (mod != null && workspaceConfig != null && workspaceConfig.isModuleVisible(mod)) {
            workspaceConfig.setSideModule(mod);
            WorkspaceLayoutConfig.save(this, workspaceConfig);
        }
        applySplitPaneLayout(true);
    }

    private void renderRightPreviewContent() {
        if ("result".equals(currentPreviewKind)) {
            renderResultPreviewIntoSidePane();
        } else {
            renderActiveTabPanel();
        }
    }

    private void renderActiveTabPanel() {
        if (layoutTabPanel == null) return;
        String tabToRender = getEffectiveModuleTabId();
        if (tabToRender == null || tabToRender.isEmpty() || "chat".equals(tabToRender)) {
            return;
        }
        if (tvPreviewTitle != null) {
            tvPreviewTitle.setText(getPlainModuleTitle(tabToRender));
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

    private String getPlainModuleTitle(String tabId) {
        if ("exo".equals(tabId)) return "电脑高级联动";
        if ("console".equals(tabId)) return "快捷操作与后台权限";
        if ("assets".equals(tabId)) return "应用直达与配方";
        if ("memory".equals(tabId)) return "备忘与长期偏好原稿";
        if ("doctor".equals(tabId)) return "设备体检与零件开关";
        return "进阶工具";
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
        TextView tvT = makeSectionHeader("本机应用直达与能力（自动扫描）");
        tvT.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button btnRescan = makeActionBtn("重扫", theme.bg, theme.textPrimary);
        applyBtnHeightSpec(btnRescan, 32, 10, 5);
        btnRescan.setMinWidth(dp(72));
        btnRescan.setMinimumWidth(dp(72));
        btnRescan.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnRescan.setOnClickListener(v -> {
            DeviceAssetCard.rescanAndPersist(this);
            renderActiveTabPanel();
            toast("已重新扫描本机应用与能力");
        });
        topRow.addView(tvT);
        topRow.addView(btnRescan);
        mdCard.addView(topRow);

        // 2 行 x 3 列等宽按钮网格，彻底避免窄屏下「应用配方」被挤成窄条
        LinearLayout filterGrid = new LinearLayout(this);
        filterGrid.setOrientation(LinearLayout.VERTICAL);
        filterGrid.setPadding(0, dp(8), 0, dp(4));
        for (int rowIdx = 0; rowIdx < ASSET_FILTERS.length; rowIdx += 3) {
            LinearLayout filterRow = new LinearLayout(this);
            filterRow.setOrientation(LinearLayout.HORIZONTAL);
            filterRow.setBaselineAligned(false);
            filterRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (rowIdx > 0) rowLp.topMargin = dp(6);
            filterRow.setLayoutParams(rowLp);
            for (int col = 0; col < 3; col++) {
                int i = rowIdx + col;
                if (i < ASSET_FILTERS.length) {
                    final String fid = ASSET_FILTERS[i][0];
                    boolean sel = fid.equals(activeAssetFilter);
                    Button fb = makeActionBtn(ASSET_FILTERS[i][1],
                            sel ? theme.primaryBtnBg : theme.bg,
                            sel ? theme.primaryBtnFg : theme.textPrimary);
                    fb.setTextSize(11.5f);
                    fb.setSingleLine(true);
                    fb.setEllipsize(TextUtils.TruncateAt.END);
                    applyBtnHeightSpec(fb, 34, 6, 5);
                    LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                    if (col > 0) flp.setMarginStart(dp(6));
                    fb.setLayoutParams(flp);
                    fb.setOnClickListener(v -> {
                        activeAssetFilter = fid;
                        renderActiveTabPanel();
                    });
                    filterRow.addView(fb);
                } else {
                    View spacer = new View(this);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                            0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                    if (col > 0) slp.setMarginStart(dp(6));
                    spacer.setLayoutParams(slp);
                    filterRow.addView(spacer);
                }
            }
            filterGrid.addView(filterRow);
        }
        mdCard.addView(filterGrid);

        LinearLayout mdBox = new LinearLayout(this);
        mdBox.setOrientation(LinearLayout.VERTICAL);
        mdBox.setPadding(0, dp(6), 0, 0);
        if (!"recipes".equals(activeAssetFilter)) {
            MarkdownRenderer.renderInto(this, mdBox,
                    DeviceAssetCard.renderHumanFriendlyCapabilities(this, activeAssetFilter), theme, 13f, theme.textPrimary);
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
        LinearLayout tryCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        tryCard.addView(makeSectionHeader("直接试一下"));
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
                        quickCards.add(makeQuickTryTile("" + key, action));
                    } else {
                        addTryActionRow(tryCard, "" + key, action);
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
                        quickCards.add(makeQuickTryTile("" + pName, action));
                    } else {
                        addTryActionRow(tryCard, "" + pName, action);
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
                        quickCards.add(makeQuickTryTile("" + label, action));
                    } else {
                        addTryActionRow(tryCard, "" + label, action);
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
                    quickCards.add(makeQuickTryTile("" + label, action));
                } else {
                    addTryActionRow(tryCard, "" + label, action);
                }
                added++;
            }
        }

        if (added == 0) {
            Runnable torchAction = () -> runQuickLocal("打开手电筒");
            Runnable docAction = () -> switchTab("doctor");
            if (cardCols >= 2) {
                quickCards.add(makeQuickTryTile("打开手电筒（支持一键撤回）", torchAction));
                quickCards.add(makeQuickTryTile("检查设备权限准备度", docAction));
            } else {
                addTryActionRow(tryCard, "打开手电筒（支持一键撤回）", torchAction);
                addTryActionRow(tryCard, "检查设备权限准备度", docAction);
            }
        }
        if (cardCols >= 2 && !quickCards.isEmpty()) {
            addResponsiveCardGrid(tryCard, quickCards, cardCols);
        }
        layoutTabPanel.addView(tryCard);
    }

    private LinearLayout makeQuickTryTile(String title, Runnable onTry) {
        LinearLayout tile = makeCard(theme.bg, theme.border, 12);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);

        TextView tv = new TextView(this);
        tv.setText(title);
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tv.setTextSize(12.2f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginEnd(dp(6));
        tv.setLayoutParams(tlp);

        Button btnTry = makeActionBtn("试一下", theme.inputBg, theme.textPrimary);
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
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tv.setTextSize(12.5f);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        tlp.setMarginEnd(dp(8));
        tv.setLayoutParams(tlp);

        Button btnTry = makeActionBtn("试一下", theme.bg, theme.textPrimary);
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
        LinearLayout recipeCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setBaselineAligned(false);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView tvTitle = makeSectionHeader("已记住的应用直达配方");
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        Button btnAdd = makeActionBtn("新增/编辑配方", theme.primaryBtnBg, theme.primaryBtnFg);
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
        tvSub.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvSub.setTextSize(11.5f);
        tvSub.setPadding(0, dp(4), 0, dp(6));
        recipeCard.addView(tvSub);

        JSONArray recipes = AppRecipeVault.listRecipesFull(this);
        if (recipes.length() == 0) {
            TextView tvEmpty = new TextView(this);
            tvEmpty.setText("暂无已保存的应用配方，点「新增/编辑配方」可手动添加。");
            tvEmpty.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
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

                LinearLayout itemCard = makeCard(theme.bg, theme.border, 12);
                TextView tvName = new TextView(this);
                tvName.setText("" + (appName.isEmpty() ? pkg : appName));
                tvName.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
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
                    tvMeta.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
                    tvMeta.setTextSize(11.8f);
                    tvMeta.setPadding(0, dp(4), 0, dp(4));
                    itemCard.addView(tvMeta);
                }

                LinearLayout btnRow = new LinearLayout(this);
                btnRow.setOrientation(LinearLayout.HORIZONTAL);
                btnRow.setBaselineAligned(false);
                btnRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                btnRow.setPadding(0, dp(4), 0, 0);

                Button btnEdit = makeActionBtn("编辑", theme.surface, theme.textPrimary);
                btnEdit.setTextSize(11.5f);
                applyBtnHeightSpec(btnEdit, 30, 10, 5);
                btnEdit.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                btnEdit.setOnClickListener(v -> showRecipeEditorDialog(r));

                Button btnDel = makeActionBtn("删除", theme.redSoftHex(), theme.redTextHex());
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
        box.setBackgroundColor(Color.TRANSPARENT);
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

        showThemedDialog(createThemedDialogBuilder()
                .setTitle(existing == null ? "新增应用配方" : "编辑应用配方")
                .setView(sv)
                .setPositiveButton("保存配方", (d, w) -> {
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
                .setNegativeButton("取消", null));
    }

    /**
     * Tab 3: 快捷操作与后台权限
     */
    private void renderConsoleTab() {
        LinearLayout ctrlCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        ctrlCard.addView(makeSectionHeader("常用系统快捷开关（均支持一键撤回）"));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setPadding(0, dp(6), 0, 0);
        addFlexBtn(row1, "开启手电筒", theme.primaryBtnBg, theme.primaryBtnFg,
                v -> runQuickLocal("打开手电筒"));
        addFlexBtn(row1, "关闭手电筒", theme.bg, theme.textPrimary,
                v -> runQuickLocal("关闭手电筒"));
        ctrlCard.addView(row1);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(6), 0, 0);
        addFlexBtn(row2, "开启勿扰", theme.bg, theme.textPrimary,
                v -> runQuickLocal("开启勿扰"));
        addFlexBtn(row2, "关闭勿扰", theme.bg, theme.textPrimary,
                v -> runQuickLocal("关闭勿扰"));
        addFlexBtn(row2, "撤回上步", theme.amberSoftHex(), theme.amberTextHex(), v -> {
            Toast.makeText(getApplicationContext(), StateSnapshotManager.undoLast(this), Toast.LENGTH_SHORT).show();
            DeviceAssetCard.rescanAndPersist(this);
            renderActiveTabPanel();
        });
        ctrlCard.addView(row2);

        LinearLayout row3 = new LinearLayout(this);
        row3.setOrientation(LinearLayout.HORIZONTAL);
        row3.setPadding(0, dp(6), 0, 0);
        addFlexBtn(row3, "防检测隐身模式", theme.greenSoftHex(), theme.greenTextHex(),
                v -> runQuickLocal("开启防检测隐身模式"));
        addFlexBtn(row3, "退出隐身恢复调试", theme.bg, theme.textPrimary,
                v -> runQuickLocal("关闭防检测隐身模式"));
        ctrlCard.addView(row3);

        LinearLayout row4 = new LinearLayout(this);
        row4.setOrientation(LinearLayout.HORIZONTAL);
        row4.setPadding(0, dp(6), 0, 0);
        addFlexBtn(row4, "3秒学习原厂助手", theme.bg, theme.textPrimary, v -> {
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
        tvContTitle.setText("连续语音对话");
        tvContTitle.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvContTitle.setTextSize(12.5f);
        tvContTitle.setTypeface(null, Typeface.BOLD);

        TextView tvContDesc = new TextView(this);
        tvContDesc.setText("说完自动播报简短回复，停顿片刻继续听下一句（连续 2 次没说话自动停止）");
        tvContDesc.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvContDesc.setTextSize(11f);
        contTextCol.addView(tvContTitle);
        contTextCol.addView(tvContDesc);

        Switch swContVoice = new Switch(this);
        swContVoice.setChecked(ConfigManager.isContinuousVoiceMode(this));
        styleSwitch(swContVoice);
        swContVoice.setOnCheckedChangeListener((btn, checked) -> {
            ConfigManager.setContinuousVoiceMode(this, checked);
            if (!checked) {
                manualVoiceStop = true;
                CommandCoordinator.cancelPendingContinuousVoiceTurn();
            }
            Toast.makeText(getApplicationContext(),
                    checked ? "已开启连续语音对话" : "已关闭连续语音对话",
                    Toast.LENGTH_SHORT).show();
        });
        contRow.addView(contTextCol);
        contRow.addView(swContVoice);
        ctrlCard.addView(contRow);

        TextView tvHwTip = new TextView(this);
        tvHwTip.setText("提示：机型专属开关无需手动设置，直接在对话里下指令跑通后会自动记入「已学动作」，下次本地秒执行。");
        tvHwTip.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
        tvHwTip.setTextSize(11f);
        tvHwTip.setPadding(0, dp(6), 0, 0);
        ctrlCard.addView(tvHwTip);

        List<View> consoleCards = new ArrayList<>();
        consoleCards.add(ctrlCard);

        // 动态跨品牌 OEM 特权协同调试区（日常由 AI 对话自动调度）
        LinearLayout oemCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        oemCard.addView(makeSectionHeader("手机自带系统 AI 入口（自动扫描）"));
        TextView oemHint = new TextView(this);
        oemHint.setText("日常只需在对话里正常聊天即可自动调用，无需手动点按钮；下方仅展示本机探测到的系统 AI 入口。");
        oemHint.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        oemHint.setTextSize(11.5f);
        oemHint.setPadding(0, dp(4), 0, dp(6));
        oemCard.addView(oemHint);

        JSONArray oemMatrix = OemPrivilegeDiscovery.discoverAll(this);
        if (oemMatrix.length() == 0) {
            TextView tvEmptyOem = new TextView(this);
            tvEmptyOem.setText("当前机型未探测到厂商预装高权限 AI 包，将全量走 ShellMind 自有底层通道。");
            tvEmptyOem.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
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
                tvO.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
                tvO.setTextSize(11.5f);
                tvO.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                oRow.addView(tvO);

                if (callable) {
                    Button btnInvoke = makeActionBtn("试一下", theme.bg, theme.textPrimary);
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
        LinearLayout shzCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        boolean hubAlive = ShizukuCompatHub.isHubAlive();
        shzCard.addView(makeSectionHeader("后台小屏幕与权限共享 · " + (hubAlive ? "后台小屏幕已就绪" : "待命（进游戏不驻留）")));

        TextView tvShzHint = new TextView(this);
        tvShzHint.setText("不用装额外工具就能开启后台小屏幕（在后台查软件，不打断当前屏幕）；勾选下方应用可共享权限。玩游戏或开银行软件前点「防检测隐身模式」可立即关掉，需要时点「退出隐身恢复调试」恢复。");
        tvShzHint.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvShzHint.setTextSize(11.5f);
        tvShzHint.setPadding(0, dp(4), 0, dp(6));
        shzCard.addView(tvShzHint);

        LinearLayout reviveRow = new LinearLayout(this);
        reviveRow.setOrientation(LinearLayout.HORIZONTAL);
        reviveRow.setPadding(0, dp(2), 0, dp(8));
        addFlexBtn(reviveRow, "本机无线调试唤醒", theme.bg, theme.textPrimary, v -> {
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
        addFlexBtn(reviveRow, "复制电脑启动命令", theme.bg, theme.textPrimary, v -> {
            String cmd = "adb shell \"" + ShizukuCompatHub.buildAppProcessBootCommand(this) + "\"";
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("shizuku_hub_boot", cmd));
            }
            Toast.makeText(getApplicationContext(), "已复制内置权限共享启动命令到剪贴板", Toast.LENGTH_SHORT).show();
        });
        shzCard.addView(reviveRow);

        Button btnPurePhonePairConsole = makeActionBtn("纯手机 6 位码配对无线调试（免电脑首次激活）",
                theme.primaryBtnBg, theme.primaryBtnFg);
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
            tvC.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            tvC.setTextSize(12f);
            tvC.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Switch swC = new Switch(this);
            swC.setChecked(client.allowed);
            styleSwitch(swC);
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
     * Tab 5: 备忘与长期偏好原稿
     */
    private void renderMemoryTab() {
        // 1. 随手临时备忘
        LinearLayout pktCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        pktCard.addView(makeSectionHeader("随手临时备忘（到期自动清理）"));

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
        Button btnAddPkt = makeActionBtn("+ 记下来", theme.primaryBtnBg, theme.primaryBtnFg);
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
                refreshDrawerData();
            }
        });
        addRow.addView(etPkt);
        addRow.addView(btnAddPkt);
        pktCard.addView(addRow);

        JSONArray activePkts = DualMemoryVault.loadPocketItems(this, true);
        if (activePkts.length() == 0) {
            TextView empty = new TextView(this);
            empty.setText("当前暂无待办或取件码（收到快递通知时也会自动帮你记下来）。");
            empty.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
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
                tvInfo.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
                tvInfo.setTextSize(12.5f);
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
                ilp.setMarginEnd(dp(6));
                tvInfo.setLayoutParams(ilp);

                Button btnEdit = makeActionBtn("编辑", theme.bg, theme.textPrimary);
                btnEdit.setTextSize(11.5f);
                applyBtnHeightSpec(btnEdit, 32, 8, 5);
                btnEdit.setMinWidth(dp(56));
                btnEdit.setMinimumWidth(dp(56));
                LinearLayout.LayoutParams editLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                editLp.setMarginEnd(dp(4));
                btnEdit.setLayoutParams(editLp);
                btnEdit.setOnClickListener(v -> showEditPocketItemDialog(itemIdLong, topic, note));

                Button btnDone = makeActionBtn("标完成", theme.greenSoftHex(), theme.greenTextHex());
                btnDone.setTextSize(11.5f);
                applyBtnHeightSpec(btnDone, 32, 8, 5);
                btnDone.setMinWidth(dp(56));
                btnDone.setMinimumWidth(dp(56));
                btnDone.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                btnDone.setOnClickListener(v -> {
                    DualMemoryVault.markPocketDone(this, rawIdStr);
                    renderActiveTabPanel();
                    refreshDrawerData();
                });

                itemRow.addView(tvInfo);
                itemRow.addView(btnEdit);
                itemRow.addView(btnDone);
                pktCard.addView(itemRow);
            }
        }
        layoutTabPanel.addView(pktCard);

        // 2. 长期个人习惯与偏好 + 本地关键词搜索
        LinearLayout memCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        memCard.addView(makeSectionHeader("长期个人习惯与偏好"));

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
        Button btnSearch = makeActionBtn("搜索", theme.bg, theme.textPrimary);
        applyBtnHeightSpec(btnSearch, 40, 12, 8);
        btnSearch.setMinWidth(dp(68));
        btnSearch.setMinimumWidth(dp(68));
        btnSearch.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        TextView tvSearchRes = new TextView(this);
        tvSearchRes.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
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

        Button btnSaveMd = makeActionBtn("保存习惯设置", theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(btnSaveMd, 38, 10, 7);
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mlp.setMargins(0, dp(8), 0, 0);
        btnSaveMd.setLayoutParams(mlp);
        btnSaveMd.setOnClickListener(v -> {
            DualMemoryVault.writeUserMarkdown(this, etUserMd.getText().toString());
            DualMemoryVault.resetFrozenSessionCache();
            refreshDrawerData();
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
        box.setBackgroundColor(Color.TRANSPARENT);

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

        showThemedDialog(createThemedDialogBuilder()
                .setTitle("编辑随手备忘")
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
                    refreshDrawerData();
                })
                .setNegativeButton("取消", null));
    }

    /**
     * Tab 2: 🖥 电脑联动 (双向无线联动中心)
     */
    private TextView activeExoDynSummaryView;
    private LinearLayout activeExoPendingQuestionsBox;
    private Runnable activeExoProbeRunner;

    private void renderExoTab() {
        if (ConfigManager.isPartEnabled(this, "exo-remote")
                && !AutoStealthGuard.isLevel1ManualStealthActive(this)) {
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
        LinearLayout pairCard = makeCard(theme.bg, theme.border, 12);

        if (showDiscoveredBanner) {
            TextView tvBanner = new TextView(this);
            tvBanner.setText("任选以下 1 步方式连上同网络电脑（不用记地址和复杂密钥）：");
            tvBanner.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            tvBanner.setTextSize(12f);
            tvBanner.setTypeface(null, Typeface.BOLD);
            tvBanner.setPadding(0, 0, 0, dp(8));
            pairCard.addView(tvBanner);
        }

        // 主入口 1：请求电脑右下角弹窗 1 步点允许（推荐）
        Button btnReqDesktopApprove = makeActionBtn("请求电脑弹窗确认连接（推荐 · 1 步搞定）",
                theme.primaryBtnBg, theme.primaryBtnFg);
        btnReqDesktopApprove.setTextSize(12.2f);
        applyBtnHeightSpec(btnReqDesktopApprove, 40, 10, 8);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, 0, 0, dp(8));
        btnReqDesktopApprove.setLayoutParams(rlp);
        btnReqDesktopApprove.setOnClickListener(v -> startDirectionBApprovalFlow(targetUrlHint));
        pairCard.addView(btnReqDesktopApprove);

        // 主入口 2：输入电脑的 6 位限时配对码（调用 pairWithDesktopCode，绝不写入 32 位密钥框）
        Button btnEnterDesktopCode = makeActionBtn("输入电脑的 6 位限时配对码", theme.surface, theme.textPrimary);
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
        tvCodeTitle.setText("本机 6 位限时配对码（5 分钟有效 · 输错 5 次自动刷新）");
        tvCodeTitle.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvCodeTitle.setTextSize(12f);
        tvCodeTitle.setTypeface(null, Typeface.BOLD);
        pairCard.addView(tvCodeTitle);

        TextView tvCodeHint = new TextView(this);
        tvCodeHint.setText("也可在电脑端点击「查找手机」，输入下方 6 位限时码或在手机弹窗点「允许」完成反连。");
        tvCodeHint.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvCodeHint.setTextSize(11.3f);
        tvCodeHint.setPadding(0, dp(3), 0, dp(6));
        pairCard.addView(tvCodeHint);

        LinearLayout codeRow = new LinearLayout(this);
        codeRow.setOrientation(LinearLayout.HORIZONTAL);
        codeRow.setBaselineAligned(false);
        codeRow.setGravity(Gravity.CENTER_VERTICAL);

        final TextView tvBigCode = new TextView(this);
        tvBigCode.setText(ConfigManager.getOrCreateCompanionPairCode(this));
        tvBigCode.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvBigCode.setTextSize(22f);
        tvBigCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvBigCode.setLetterSpacing(0.18f);
        tvBigCode.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btnRefreshCode = makeActionBtn("刷新码", theme.surface, theme.textPrimary);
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

    private boolean hasLocalLanOrUsbLinkForPairing() {
        if (WirelessAdbPairer.isWifiConnected(this)) return true;
        if (ExoRemoteClient.isMobileHotspotActive(this)) return true;
        String usbUrl = ConfigManager.getEphemeralUsbHubUrl();
        return usbUrl != null && !usbUrl.trim().isEmpty();
    }

    private void showNeedWifiForLanPairingDialog() {
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("当前未连接 Wi-Fi")
                .setMessage("局域网直连需要手机和电脑连在同一个 Wi-Fi。如果你现在在外面用 4G，可以直接用下方的「出门远程连接」。")
                .setPositiveButton("去连 Wi-Fi", (d, w) -> WirelessAdbPairer.openWifiSettings(this))
                .setNegativeButton("知道了", null));
    }

    private void startDirectionBApprovalFlow(String targetUrlHint) {
        if (AutoStealthGuard.isLevel1ManualStealthActive(this)) {
            toastLong("当前处于防检测隐身模式，请先退出隐身后再连接电脑");
            return;
        }
        if (!hasLocalLanOrUsbLinkForPairing()) {
            showNeedWifiForLanPairingDialog();
            return;
        }
        cancelActivePairApprovalPoll();
        final AtomicBoolean cancelFlag = new AtomicBoolean(false);
        activePairApprovalCancel = cancelFlag;

        final String verifyCode = ExoRemoteClient.generateVerifyCode4();
        final TextView tvWaitMsg = new TextView(this);
        tvWaitMsg.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvWaitMsg.setTextSize(13f);
        tvWaitMsg.setPadding(dp(20), dp(14), dp(20), dp(10));
        tvWaitMsg.setText("正在搜寻同网络电脑并发起连接请求…");

        final AlertDialog waitDialog = showThemedDialog(createThemedDialogBuilder()
                .setTitle("请求电脑弹窗确认连接")
                .setView(tvWaitMsg)
                .setNegativeButton("取消", (d, w) -> cancelActivePairApprovalPoll())
                .setOnCancelListener(d -> cancelActivePairApprovalPoll()));
        activePairApprovalWaitDialog = waitDialog;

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
                        showThemedDialog(createThemedDialogBuilder()
                                .setTitle("还没找到电脑")
                                .setMessage(guidance)
                                .setPositiveButton("知道了", null)
                                .setNeutralButton("怎么连？问 AI", (d, w) -> askAiHowToConnectPc()));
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
                            tvWaitMsg.setText("已向电脑发送连接请求，请在电脑右下角弹窗核对码并点「允许」：\n\n"
                                    + "核对码：" + confirmedCode + "\n\n"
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
                    if (!res.desktopName.isEmpty()) {
                        ConfigManager.saveDesktopName(getApplicationContext(), res.desktopName);
                    }
                    desktopConnectedCached = true;
                    exoSettingsOpen = false;
                    exoSettingsManualOverride = false;
                    refreshModelSpinner();
                    updateTopConnectionPill();
                    refreshDrawerData();
                    toast("已连上「" + peer + "」");
                    renderActiveTabPanel();
                    maybeTriggerFirstAiConsultantGreeting();
                } else if ("rejected".equals(res.status)) {
                    toastLong("电脑端已拒绝本次连接请求");
                } else if ("expired".equals(res.status)) {
                    toastLong("等待电脑确认已超时，请重试或改用 6 位限时配对码");
                } else {
                    toastLong("发起连接确认未成功：" + (res.error.isEmpty() ? "请确认电脑工作台已启动" : res.error));
                }
            });
        }, "sm_exo_dir_b_pair").start();
    }

    private void showEnterDesktopSixDigitCodeDialog(String targetUrlHint) {
        if (AutoStealthGuard.isLevel1ManualStealthActive(this)) {
            toastLong("当前处于防检测隐身模式，请先退出隐身后再配对");
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(6));

        TextView tvHint = new TextView(this);
        tvHint.setText("请输入电脑屏幕上显示的 6 位限时数字配对码（输满第 6 位自动校验并连接）：");
        tvHint.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvHint.setTextSize(12f);
        tvHint.setPadding(0, 0, 0, dp(8));
        box.addView(tvHint);

        final EditText etCode = makeStyledEdit("", "输入 6 位数字", false);
        etCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        etCode.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(6)});
        etCode.setGravity(Gravity.CENTER);
        etCode.setTextSize(20f);
        etCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        box.addView(etCode);

        final TextView tvCodeProgress = new TextView(this);
        tvCodeProgress.setText("还差 6 位数字（输满 6 位后自动连接）");
        tvCodeProgress.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
        tvCodeProgress.setTextSize(11.5f);
        tvCodeProgress.setGravity(Gravity.CENTER);
        tvCodeProgress.setPadding(0, dp(8), 0, 0);
        box.addView(tvCodeProgress);

        final AtomicBoolean submitted = new AtomicBoolean(false);
        final AlertDialog dlg = showThemedDialog(createThemedDialogBuilder()
                .setTitle("输入电脑的 6 位限时配对码")
                .setView(box)
                .setPositiveButton("立即验证连接", (d, w) -> {
                    String rawCode = etCode.getText().toString().replaceAll("[^0-9]", "");
                    if (!rawCode.matches("^\\d{6}$")) return;
                    if (!submitted.compareAndSet(false, true)) return;
                    if (!hasLocalLanOrUsbLinkForPairing()) {
                        submitted.set(false);
                        showNeedWifiForLanPairingDialog();
                        return;
                    }
                    submitDesktopSixDigitCodeAsync(targetUrlHint, rawCode);
                })
                .setNegativeButton("取消", null));

        final Button btnConfirm = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (btnConfirm != null) {
            btnConfirm.setEnabled(false);
            btnConfirm.setAlpha(0.42f);
        }

        etCode.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String digits = s != null ? s.toString().replaceAll("[^0-9]", "") : "";
                boolean ready = digits.length() == 6;
                if (btnConfirm != null) {
                    btnConfirm.setEnabled(ready);
                    btnConfirm.setAlpha(ready ? 1.0f : 0.42f);
                }
                if (ready) {
                    tvCodeProgress.setText("已输满 6 位，正在发起校验连接…");
                    tvCodeProgress.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
                    if (submitted.compareAndSet(false, true)) {
                        if (!hasLocalLanOrUsbLinkForPairing()) {
                            submitted.set(false);
                            if (dlg.isShowing()) dlg.dismiss();
                            showNeedWifiForLanPairingDialog();
                            return;
                        }
                        if (dlg.isShowing()) dlg.dismiss();
                        submitDesktopSixDigitCodeAsync(targetUrlHint, digits);
                    }
                } else {
                    int rem = Math.max(1, 6 - digits.length());
                    tvCodeProgress.setText("还差 " + rem + " 位数字（输满 6 位后自动连接）");
                    tvCodeProgress.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
                }
            }
        });
    }

    private void submitDesktopSixDigitCodeAsync(String targetUrlHint, String sixDigitCode) {
        toast("正在验证电脑 6 位限时配对码…");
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
                        showThemedDialog(createThemedDialogBuilder()
                                .setTitle("还没找到电脑")
                                .setMessage(guidance)
                                .setPositiveButton("知道了", null)
                                .setNeutralButton("怎么连？问 AI", (d, w) -> askAiHowToConnectPc()));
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
                    if (!res.desktopName.isEmpty()) {
                        ConfigManager.saveDesktopName(getApplicationContext(), res.desktopName);
                    }
                    desktopConnectedCached = true;
                    exoSettingsOpen = false;
                    exoSettingsManualOverride = false;
                    refreshModelSpinner();
                    updateTopConnectionPill();
                    refreshDrawerData();
                    toast("配对成功，已连上「" + peer + "」");
                    renderActiveTabPanel();
                    maybeTriggerFirstAiConsultantGreeting();
                } else {
                    String reason = res.error;
                    if ("invalid_pairing_code".equalsIgnoreCase(reason)) {
                        reason = "6 位配对码不正确，请核对电脑屏幕上的最新数字";
                    } else if ("pairing_code_expired".equalsIgnoreCase(reason)) {
                        reason = "电脑端 6 位配对码已过期，请在电脑上刷新后重试";
                    }
                    toastLong("配对未通过：" + (reason.isEmpty() ? "请重试" : reason));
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
            String msg = "电脑「" + desktopLabel + "」请求连接（核对码 " + req.verifyCode + "），是否允许？";
            AlertDialog dlg = createThemedDialogBuilder()
                    .setTitle("电脑连接确认")
                    .setMessage(msg)
                    .setPositiveButton("允许", (d, w) -> {
                        activeIncomingPairDialogReqId = "";
                        boolean ok = MobileCompanionServer.approveActivePairRequest(req.requestId);
                        if (ok) {
                            desktopConnectedCached = true;
                            exoSettingsOpen = false;
                            exoSettingsManualOverride = false;
                            refreshModelSpinner();
                            updateTopConnectionPill();
                            refreshDrawerData();
                            toast("已允许「" + desktopLabel + "」连接");
                            if ("exo".equals(activeTab)) {
                                renderActiveTabPanel();
                            }
                            maybeTriggerFirstAiConsultantGreeting();
                        } else {
                            toastLong("该连接请求已超时或失效，请在电脑端重新发起");
                        }
                    })
                    .setNegativeButton("拒绝", (d, w) -> {
                        activeIncomingPairDialogReqId = "";
                        MobileCompanionServer.rejectActivePairRequest(req.requestId);
                        toast("已拒绝「" + desktopLabel + "」的连接请求");
                    })
                    .setOnDismissListener(d -> {
                        if (req.requestId.equals(activeIncomingPairDialogReqId)) {
                            activeIncomingPairDialogReqId = "";
                        }
                    })
                    .create();
            dlg.show();
            styleRoundedDialog(dlg);
        });
    }

    private void askAiHowToConnectPc() {
        switchTab("chat");
        CommandCoordinator.dispatchLocalNoviceHelpAsync(
                this, SelfExplainGuide.CONNECT_PC_HELP_PROMPT);
    }

    private void renderExoUnpairedState() {
        LinearLayout card = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        card.addView(makeSectionHeader("第 1 步：10 秒无线连上你的电脑（同 Wi-Fi 或手机开热点）"));

        TextView tvSub = new TextView(this);
        tvSub.setText("手机和电脑连同一个 Wi-Fi（或手机开热点给电脑）即可无线配对，支持 1 步弹窗点允许或 6 位限时码直连。");
        tvSub.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, dp(4), 0, dp(8));
        card.addView(tvSub);

        final TextView tvScanStatus = new TextView(this);
        tvScanStatus.setText("准备就绪：点左侧搜寻电脑，不会连点右侧直接问 AI");
        tvScanStatus.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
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

        final Button btnAutoFind = makeActionBtn("自动搜寻电脑", theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(btnAutoFind, 40, 8, 7);
        LinearLayout.LayoutParams aflp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.05f);
        aflp.setMarginEnd(dp(6));
        btnAutoFind.setLayoutParams(aflp);
        btnAutoFind.setOnClickListener(v -> {
            if (AutoStealthGuard.isLevel1ManualStealthActive(MainActivity.this)) {
                String stealthTip = "当前已开启防检测隐身模式，已停用所有网络探测（0 流量）。请先退出隐身后再搜寻电脑。";
                tvScanStatus.setText(stealthTip);
                tvScanStatus.setTextColor(ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY));
                toastLong(stealthTip);
                return;
            }
            tvScanStatus.setText("正在搜寻同 Wi-Fi / 热点局域网中的电脑...");
            tvScanStatus.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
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
                        toast("已连上「" + peer + "」");
                        refreshModelSpinner();
                        renderActiveTabPanel();
                        return;
                    }
                    if ("AUTH_REQUIRED".equals(live.status)) {
                        exoDiscoveredTargetUrl = !live.hubUrl.isEmpty()
                                ? live.hubUrl : ExoRemoteClient.getLastDiscoveredHubUrl();
                        String tip = "已找到同一网络里的电脑，点下方「请求电脑弹窗确认连接」或「输入电脑的 6 位限时配对码」即可连上";
                        tvScanStatus.setText(tip);
                        tvScanStatus.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
                        toastLong(tip);
                        return;
                    }
                    btnAutoFind.setText("再搜一次");
                    String tip = ExoRemoteClient.buildScanNotFoundGuidance(isHotspot);
                    tvScanStatus.setText(tip);
                    tvScanStatus.setTextColor(ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY));
                    toastLong(tip);
                });
            }).start();
        });

        Button btnAskAiUnpaired = makeActionBtn("怎么连？问 AI", theme.bg, theme.textPrimary);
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

        Button btnCopyAiCard = makeActionBtn("复制一句话，连电脑上的任意 AI（Claude / Cursor / 反重力等）",
                theme.bg, theme.textPrimary);
        btnCopyAiCard.setTextSize(12f);
        applyBtnHeightSpec(btnCopyAiCard, 40, 10, 8);
        LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        aclp.setMargins(0, dp(8), 0, dp(6));
        btnCopyAiCard.setLayoutParams(aclp);
        btnCopyAiCard.setOnClickListener(v -> {
            if (ConfigManager.isPartEnabled(this, "exo-remote")
                    && !AutoStealthGuard.isLevel1ManualStealthActive(this)) {
                MobileCompanionServer.ensureStarted(getApplicationContext());
            }
            copyPlainTextToClipboard("shellmind_ai_onboarding", buildAiOnboardingCardText(this),
                    "已复制，直接粘贴发给电脑上的任意 AI 就能连上手机");
        });
        card.addView(btnCopyAiCard);

        Button btnImportClip = makeActionBtn("从剪贴板导入配对信息", theme.bg, theme.textPrimary);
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
                (exoManualDrawerExpanded ? "▴ " : "▾ ") + "高级手动设置（开发者用）",
                theme.inputBg, theme.textSecondary);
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
        LinearLayout previewCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        previewCard.addView(makeSectionHeader("连上电脑后，你可以这样双向配合"));
        String[] ways = {
                "1. 手机遥控电脑与拍照传图\n躺在床头或出门在外，打字或说话让电脑做事；拍照片或选截图直接传到电脑预览窗口。",
                "2. 电脑借手机后台小屏幕查软件\n坐在电脑前对电脑 AI 开口，这台手机会在后台小屏幕（不打断当前屏幕）打开软件查好并把截图传回电脑。",
                "3. 手机聊天直接用电脑里的 AI\n不用单独给手机买模型密钥，网络受限时也能自动改由电脑端接力回答。"
        };
        for (String w : ways) {
            TextView tvWay = new TextView(this);
            tvWay.setText(w);
            tvWay.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
            tvWay.setTextSize(12f);
            tvWay.setPadding(0, dp(7), 0, dp(2));
            previewCard.addView(tvWay);
        }
        layoutTabPanel.addView(previewCard);
    }

    private void applyCardColors(LinearLayout card, String fillHex, String strokeHex) {
        if (card == null) return;
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(fillHex, ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY)));
        gd.setStroke(Math.max(1, dp(1)), ThemeManager.parseColorSafe(strokeHex, ThemeManager.parseColorSafe(theme.border, Color.GRAY)));
        gd.setCornerRadius(dp(theme.cornerRadiusDp));
        card.setBackground(gd);
    }

    private void renderExoPairedState() {
        final LinearLayout headerStrip = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        headerStrip.setOrientation(LinearLayout.HORIZONTAL);
        headerStrip.setBaselineAligned(false);
        headerStrip.setGravity(Gravity.CENTER_VERTICAL);
        headerStrip.setPadding(dp(12), dp(8), dp(10), dp(8));

        final TextView tvConnected = new TextView(this);
        tvConnected.setText("正在核实电脑连接…");
        tvConnected.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvConnected.setTextSize(12.5f);
        tvConnected.setTypeface(null, Typeface.BOLD);
        tvConnected.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        final Button btnConnSettings = makeActionBtn(exoSettingsOpen ? "收起" : "连接设置", theme.bg, theme.textPrimary);
        btnConnSettings.setTextSize(11.5f);
        applyBtnHeightSpec(btnConnSettings, 30, 10, 5);
        btnConnSettings.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        headerStrip.addView(tvConnected);
        headerStrip.addView(btnConnSettings);
        layoutTabPanel.addView(headerStrip);

        // 401 / AUTH_REQUIRED clean recovery card
        final LinearLayout authRecoveryCard = makeCard(theme.surface, ThemeManager.SEMANTIC_AMBER, theme.cornerRadiusDp);
        authRecoveryCard.setVisibility(View.GONE);
        TextView tvAuthTip = new TextView(this);
        tvAuthTip.setText("已发现电脑端，需要重新确认配对授权（1 步点允许或输 6 位限时码即可）：");
        tvAuthTip.setTextColor(ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY));
        tvAuthTip.setTextSize(12f);
        tvAuthTip.setPadding(0, 0, 0, dp(8));
        authRecoveryCard.addView(tvAuthTip);
        authRecoveryCard.addView(buildZeroFrictionPairActionsCard(exoDiscoveredTargetUrl, false));
        layoutTabPanel.addView(authRecoveryCard);

        // Offline recovery banner
        final LinearLayout offlineRecoveryCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        offlineRecoveryCard.setVisibility(View.GONE);
        final TextView tvOfflineTip = new TextView(this);
        tvOfflineTip.setText("还没找到电脑。连同一 Wi-Fi、开热点或插数据线都能连，不会弄直接问 AI 就行。");
        tvOfflineTip.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvOfflineTip.setTextSize(12f);
        tvOfflineTip.setPadding(0, 0, 0, dp(8));
        offlineRecoveryCard.addView(tvOfflineTip);

        LinearLayout offBtnRow = new LinearLayout(this);
        offBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        offBtnRow.setBaselineAligned(false);
        offBtnRow.setGravity(Gravity.CENTER_VERTICAL);
        offBtnRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        Button btnRediscoverProminent = makeActionBtn("再搜一次", theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(btnRediscoverProminent, 40, 8, 7);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rlp.setMarginEnd(dp(6));
        btnRediscoverProminent.setLayoutParams(rlp);
        Button btnAskAiOffline = makeActionBtn("怎么连？问 AI", theme.bg, theme.textPrimary);
        applyBtnHeightSpec(btnAskAiOffline, 40, 8, 7);
        btnAskAiOffline.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.1f));
        btnAskAiOffline.setOnClickListener(v -> askAiHowToConnectPc());
        offBtnRow.addView(btnRediscoverProminent);
        offBtnRow.addView(btnAskAiOffline);
        offlineRecoveryCard.addView(offBtnRow);

        Button btnImportOff = makeActionBtn("从剪贴板导入配对信息", theme.bg, theme.textPrimary);
        btnImportOff.setTextSize(12f);
        applyBtnHeightSpec(btnImportOff, 36, 10, 7);
        LinearLayout.LayoutParams iolp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        iolp.setMargins(0, dp(6), 0, 0);
        btnImportOff.setLayoutParams(iolp);
        btnImportOff.setOnClickListener(v -> openImportPairingDialog());
        offlineRecoveryCard.addView(btnImportOff);
        layoutTabPanel.addView(offlineRecoveryCard);

        final LinearLayout cfgCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        cfgCard.addView(makeSectionHeader("连接与配对设置"));
        cfgCard.addView(buildManualConnectionForm(true));
        cfgCard.setVisibility(exoSettingsOpen ? View.VISIBLE : View.GONE);
        layoutTabPanel.addView(cfgCard);

        btnConnSettings.setOnClickListener(v -> {
            exoSettingsOpen = !exoSettingsOpen;
            exoSettingsManualOverride = true;
            cfgCard.setVisibility(exoSettingsOpen ? View.VISIBLE : View.GONE);
            btnConnSettings.setText(exoSettingsOpen ? "收起" : "连接设置");
        });

        // Card 1: 手机遥控电脑干活 & 随手拍传电脑
        renderExoRemoteAndPhotoCard();

        // Card 2: 从电脑指挥这台手机后台查 App
        renderExoPhoneErrandCard();

        // Card 3: 手机日常聊天借用电脑大脑
        renderExoBrainShareCard();

        // Collapsed Bottom Drawer
        renderExoAdvancedDrawer();

        // 单源事件驱动探活
        final java.util.function.Consumer<Boolean> runProbe = (rediscoverFirst) -> {
            final int gen = exoProbeGen.incrementAndGet();
            if (AutoStealthGuard.isLevel1ManualStealthActive(MainActivity.this)) {
                applyCardColors(headerStrip, theme.surface, theme.border);
                tvConnected.setText("隐身模式已开启 · 已暂停网络探测（0 流量）");
                tvConnected.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
                authRecoveryCard.setVisibility(View.GONE);
                offlineRecoveryCard.setVisibility(View.GONE);
                String stealthMsg = "当前已开启防检测隐身模式，已停用所有网络探测与监听（0 流量）。如需恢复连接电脑，请先退出隐身模式。";
                exoLastDynSummary = stealthMsg;
                if (activeExoDynSummaryView != null) activeExoDynSummaryView.setText(stealthMsg);
                if (activeExoPendingQuestionsBox != null) activeExoPendingQuestionsBox.setVisibility(View.GONE);
                return;
            }
            applyCardColors(headerStrip, theme.surface, theme.border);
            tvConnected.setText("正在核实电脑连接…");
            tvConnected.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            if (activeExoDynSummaryView != null) {
                activeExoDynSummaryView.setText("正在核实电脑连接…");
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
                        applyCardColors(headerStrip, theme.surface, ThemeManager.SEMANTIC_GREEN);
                        tvConnected.setText("已连上「" + displayPeer + "」"
                                + (live.viaReverseRelay ? "（反向通道在线）" : "（实时在线）"));
                        tvConnected.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
                        authRecoveryCard.setVisibility(View.GONE);
                        offlineRecoveryCard.setVisibility(View.GONE);
                        if (!exoSettingsManualOverride) {
                            exoSettingsOpen = false;
                            cfgCard.setVisibility(View.GONE);
                            btnConnSettings.setText("连接设置");
                        }
                        ExoRemoteClient.ProbeStatus ps = live.probeStatus;
                        lastExoProbeStatus = ps;
                        String summary = ps != null
                                ? formatHumanExoDynamics(ps)
                                : ("" + displayPeer + " 实时在线，随时待命接收指令。");
                        exoLastDynSummary = summary;
                        if (activeExoDynSummaryView != null) activeExoDynSummaryView.setText(summary);
                        if (activeExoPendingQuestionsBox != null) {
                            renderPendingQuestionsBox(activeExoPendingQuestionsBox, ps, activeExoDynSummaryView);
                        }
                        if (rediscoverFirst) {
                            toast("已连上「" + displayPeer + "」");
                        }
                    } else if ("AUTH_REQUIRED".equals(st) || ("ONLINE".equals(st) && !hasToken)) {
                        exoDiscoveredTargetUrl = !live.hubUrl.isEmpty()
                                ? live.hubUrl : ExoRemoteClient.getLastDiscoveredHubUrl();
                        applyCardColors(headerStrip, theme.surface, ThemeManager.SEMANTIC_AMBER);
                        tvConnected.setText("已发现电脑，需重新确认配对");
                        tvConnected.setTextColor(ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY));
                        authRecoveryCard.setVisibility(View.VISIBLE);
                        offlineRecoveryCard.setVisibility(View.GONE);
                        cfgCard.setVisibility(View.GONE);
                        exoSettingsOpen = false;
                        btnConnSettings.setText("连接设置");
                        String msg = "已发现电脑端，但本地连接授权需要更新。请点上方「请求电脑弹窗确认连接」或「输入电脑的 6 位限时配对码」1 步恢复。";
                        exoLastDynSummary = msg;
                        if (activeExoDynSummaryView != null) activeExoDynSummaryView.setText(msg);
                        if (activeExoPendingQuestionsBox != null) {
                            activeExoPendingQuestionsBox.setVisibility(View.GONE);
                        }
                        if (rediscoverFirst) {
                            toastLong("已发现电脑，请点击 1 步弹窗确认或输入 6 位限时码完成配对");
                        }
                    } else if ("UNPAIRED".equals(st) && !ConfigManager.isExoPaired(MainActivity.this)) {
                        renderActiveTabPanel();
                    } else {
                        String lastOnline = formatLastOnlineLabel(
                                ConfigManager.getHubLastOnlineAt(MainActivity.this),
                                System.currentTimeMillis());
                        applyCardColors(headerStrip, theme.surface, theme.border);
                        tvConnected.setText("电脑当前未连接" + (lastOnline.isEmpty() ? "" : (" · " + lastOnline)));
                        tvConnected.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
                        authRecoveryCard.setVisibility(View.GONE);
                        offlineRecoveryCard.setVisibility(View.VISIBLE);
                        String guidance = rediscoverFirst
                                ? ExoRemoteClient.buildScanNotFoundGuidance(isHotspot)
                                : ("电脑当前未连接"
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
        tvDevNote.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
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
        addFlexBtn(saveRow, "保存手动参数", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            String rawToken = etToken.getText().toString().trim();
            if (rawToken.matches("^\\d{6}$")) {
                toastLong("检测到 6 位数字配对码，请点上方「输入电脑的 6 位限时配对码」完成交换，勿直接填入密钥框");
                return;
            }
            ConfigManager.saveExoPairing(this,
                    etUrl.getText().toString(), rawToken, etWs.getText().toString());
            exoSettingsManualOverride = false;
            if (!AutoStealthGuard.isLevel1ManualStealthActive(this)) {
                ExoRemoteClient.startOrEnsureMobileWorkerLoop(getApplicationContext());
            }
            refreshModelSpinner();
            toast("连接参数已保存");
            renderActiveTabPanel();
        });
        if (includeDisconnect) {
            addFlexBtn(saveRow, "断开配对", theme.redSoftHex(), theme.redTextHex(), v -> {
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
            addFlexBtn(topTools, "重新搜寻电脑", theme.bg, theme.textPrimary, v -> {
                if (activeExoProbeRunner != null) {
                    toast("正在重新搜寻同网络电脑...");
                    new Thread(() -> {
                        ExoRemoteClient.discoverDesktopExoUrl(getApplicationContext());
                        runOnUiThread(() -> {
                            if (activeExoProbeRunner != null) activeExoProbeRunner.run();
                        });
                    }).start();
                }
            });
            addFlexBtn(topTools, "剪贴板导入", theme.bg, theme.textPrimary, v -> openImportPairingDialog());
            box.addView(topTools);

            LinearLayout pairQuickRow = new LinearLayout(this);
            pairQuickRow.setOrientation(LinearLayout.HORIZONTAL);
            pairQuickRow.setPadding(0, 0, 0, dp(6));
            addFlexBtn(pairQuickRow, "请求弹窗确认", theme.primaryBtnBg, theme.primaryBtnFg,
                    v -> startDirectionBApprovalFlow(exoDiscoveredTargetUrl));
            addFlexBtn(pairQuickRow, "输电脑 6 位码", theme.bg, theme.textPrimary,
                    v -> showEnterDesktopSixDigitCodeDialog(exoDiscoveredTargetUrl));
            box.addView(pairQuickRow);

            LinearLayout pairBar = new LinearLayout(this);
            pairBar.setOrientation(LinearLayout.HORIZONTAL);
            pairBar.setBaselineAligned(false);
            pairBar.setGravity(Gravity.CENTER_VERTICAL);
            pairBar.setPadding(0, dp(2), 0, dp(6));
            final TextView tvCodeInline = new TextView(this);
            tvCodeInline.setText("本机 6 位限时码：" + ConfigManager.getOrCreateCompanionPairCode(this));
            tvCodeInline.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            tvCodeInline.setTextSize(12.5f);
            tvCodeInline.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            tvCodeInline.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            Button btnReCode = makeActionBtn("刷新码", theme.bg, theme.textPrimary);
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
            addFlexBtn(utilRow, "复制电脑 AI 连接话术", theme.bg, theme.textPrimary, v -> copyPlainTextToClipboard(
                    "shellmind_ai_onboarding",
                    buildAiOnboardingCardText(this),
                    "已复制，直接粘贴发给电脑上的任意 AI 就能连上手机"));
            addFlexBtn(utilRow, "断开配对", theme.redSoftHex(), theme.redTextHex(), v -> {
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

        // 把 32 位密钥框与手动 URL 收入折叠区
        final LinearLayout devFields = buildDeveloperManualFieldsBox(false);
        devFields.setVisibility(exoDevManualExpanded ? View.VISIBLE : View.GONE);
        final Button btnDevToggle = makeActionBtn(
                (exoDevManualExpanded ? "▴ " : "▾ ") + "高级手动设置（开发者用）",
                theme.inputBg, theme.textSecondary);
        btnDevToggle.setTextSize(11.5f);
        applyBtnHeightSpec(btnDevToggle, 34, 10, 6);
        btnDevToggle.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnDevToggle.setOnClickListener(v -> {
            exoDevManualExpanded = !exoDevManualExpanded;
            devFields.setVisibility(exoDevManualExpanded ? View.VISIBLE : View.GONE);
            btnDevToggle.setText((exoDevManualExpanded ? "▴ " : "▾ ") + "高级手动设置（开发者用）");
        });
        box.addView(btnDevToggle);
        box.addView(devFields);

        Button btnGetExo = makeActionBtn("获取电脑端协同工作台 ↗", theme.bg, theme.textPrimary);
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
        LinearLayout card = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        card.addView(makeSectionHeader("手机遥控电脑干活 & 随手拍传电脑"));

        TextView tvGuide = new TextView(this);
        tvGuide.setText("直接在这里打字或说话给电脑派活；也可以拍下手写草图、白板笔记或报错画面，照片会直接传到电脑预览窗口并通知电脑助手处理。");
        tvGuide.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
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

        final Button btnMicRemote = makeActionBtn("语音", theme.bg, theme.textPrimary);
        btnMicRemote.setTextSize(13f);
        applyBtnHeightSpec(btnMicRemote, 40, 10, 6);
        btnMicRemote.setMinWidth(dp(48));
        btnMicRemote.setMinimumWidth(dp(48));
        btnMicRemote.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        inputRow.addView(etRemote);
        inputRow.addView(btnMicRemote);
        card.addView(inputRow);

        // Live dynamic & pending question container inside Card 1
        final LinearLayout dynBox = makeCard(theme.bg, theme.border, 12);
        LinearLayout dynHeader = new LinearLayout(this);
        dynHeader.setOrientation(LinearLayout.HORIZONTAL);
        dynHeader.setBaselineAligned(false);
        dynHeader.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvDynTitle = new TextView(this);
        tvDynTitle.setText("电脑当前动态 & 待你拍板");
        tvDynTitle.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvDynTitle.setTextSize(12.5f);
        tvDynTitle.setTypeface(null, Typeface.BOLD);
        tvDynTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button btnRefreshDyn = makeActionBtn("刷新动态", theme.surface, theme.textPrimary);
        btnRefreshDyn.setTextSize(11f);
        applyBtnHeightSpec(btnRefreshDyn, 30, 10, 5);
        btnRefreshDyn.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        dynHeader.addView(tvDynTitle);
        dynHeader.addView(btnRefreshDyn);
        dynBox.addView(dynHeader);

        final TextView tvDynSummary = new TextView(this);
        tvDynSummary.setText(exoLastDynSummary.isEmpty() ? "正在核实电脑连接…" : exoLastDynSummary);
        tvDynSummary.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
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
        addFlexBtn(actionRow1, "发给电脑立即执行", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            String cmd = etRemote.getText().toString().trim();
            if (cmd.isEmpty()) {
                Toast.makeText(getApplicationContext(), "请先输入或说出要让电脑执行的指令", Toast.LENGTH_SHORT).show();
                return;
            }
            etRemote.setText("");
            exoRemoteInputDraft = "";
            tvDynSummary.setText("正在发往电脑立即执行：" + cmd);
            new Thread(() -> {
                HarnessSessionStore.SessionMeta meta =
                        HarnessSessionStore.ensureActiveSession(getApplicationContext());
                ExoRemoteClient.DelegateResult dr = ExoRemoteClient.delegateEngineeringCommandToExo(
                        getApplicationContext(), cmd, meta.id, meta.title);
                handleCard1DelegateResult(meta.id, dr, tvDynSummary, true, true);
            }).start();
        });
        addFlexBtn(actionRow1, "记入电脑待办草稿", theme.bg, theme.textPrimary, v -> {
            String draft = etRemote.getText().toString().trim();
            if (!draft.isEmpty()) {
                etRemote.setText("");
                exoRemoteInputDraft = "";
                sendPrefixedExoCommandAsync("草稿：", draft, tvDynSummary);
            } else {
                dispatchExoQuickPrefixedCommand(
                        "草稿：",
                        "记入电脑待办草稿",
                        "输入想记下的想法或待办事项，会直接保存到电脑端",
                        tvDynSummary);
            }
        });
        card.addView(actionRow1);

        LinearLayout actionRow2 = new LinearLayout(this);
        actionRow2.setOrientation(LinearLayout.HORIZONTAL);
        actionRow2.setPadding(0, 0, 0, dp(8));
        addFlexBtn(actionRow2, "拍照传到电脑窗口", theme.bg, theme.textPrimary,
                v -> launchCameraCapture(CAMERA_MODE_EXO));
        addFlexBtn(actionRow2, "选相册图传电脑", theme.bg, theme.textPrimary, v -> {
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
                tvDynSummary.setText("正在核实电脑连接…");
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
        LinearLayout card = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        card.addView(makeSectionHeader("从电脑指挥这台手机后台查 App"));

        TextView tvGuide = new TextView(this);
        tvGuide.setText("不用碰手机，坐在电脑前对电脑 AI 说下面这类话，这台手机会在后台小屏幕（不打断当前屏幕）打开软件查好并把截图传回电脑：");
        tvGuide.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvGuide.setTextSize(12f);
        tvGuide.setPadding(0, dp(4), 0, dp(8));
        card.addView(tvGuide);

        final String ex1 = "用我连着的手机在后台打开【某应用】搜一下【关键词】，把结果和截图带回来";
        final String ex2 = "在手机后台打开指定页面，截张真机画面传回电脑预览窗口核对排版";

        Button btnEx1 = makeActionBtn("示例 1：“" + ex1 + "”", theme.bg, theme.textPrimary);
        btnEx1.setTextSize(11.5f);
        btnEx1.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btnEx1.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams e1lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        e1lp.setMargins(0, 0, 0, dp(6));
        btnEx1.setLayoutParams(e1lp);
        btnEx1.setOnClickListener(v -> copyPlainTextToClipboard("exo_errand_1", ex1, "已复制示例话术 1，可直接发给电脑 AI"));
        card.addView(btnEx1);

        Button btnEx2 = makeActionBtn("示例 2：“" + ex2 + "”", theme.bg, theme.textPrimary);
        btnEx2.setTextSize(11.5f);
        btnEx2.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        btnEx2.setPadding(dp(10), dp(8), dp(10), dp(8));
        LinearLayout.LayoutParams e2lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        e2lp.setMargins(0, 0, 0, dp(8));
        btnEx2.setLayoutParams(e2lp);
        btnEx2.setOnClickListener(v -> copyPlainTextToClipboard("exo_errand_2", ex2, "已复制示例话术 2，可直接发给电脑 AI"));
        card.addView(btnEx2);

        boolean bgReady = BgBrowserRelayController.isBgDisplayReady(this);
        if (bgReady) {
            TextView tvReady = new TextView(this);
            tvReady.setText("本机后台小屏幕已就绪（在后台查软件，不打断当前屏幕）");
            tvReady.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
            tvReady.setTextSize(12f);
            tvReady.setTypeface(null, Typeface.BOLD);
            GradientDrawable rbg = new GradientDrawable();
            rbg.setColor(ThemeManager.parseColorSafe(theme.greenSoftHex(), Color.LTGRAY));
            rbg.setCornerRadius(dp(10));
            tvReady.setBackground(rbg);
            tvReady.setPadding(dp(10), dp(8), dp(10), dp(8));
            card.addView(tvReady);
        } else {
            Button btnEnableBg = makeActionBtn("去开启后台小屏幕（后台查软件不打断当前屏幕）",
                    theme.primaryBtnBg, theme.primaryBtnFg);
            btnEnableBg.setTextSize(12f);
            applyBtnHeightSpec(btnEnableBg, 38, 10, 7);
            btnEnableBg.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            btnEnableBg.setOnClickListener(v -> showWirelessPairingStepWizard());
            card.addView(btnEnableBg);
        }
        layoutTabPanel.addView(card);
    }

    private void renderExoBrainShareCard() {
        LinearLayout card = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        card.addView(makeSectionHeader("手机聊天直接用电脑里的 AI（手机不用买密钥）"));

        String desc = "在对话里聊天时，可以选优先用电脑里的 AI，或者优先用手机模型并在网络受限时自动改由电脑端接力。";
        TextView tvDesc = new TextView(this);
        tvDesc.setText(desc);
        tvDesc.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvDesc.setTextSize(11.5f);
        tvDesc.setPadding(0, dp(4), 0, dp(6));
        card.addView(tvDesc);

        String curRoute = ConfigManager.getExoRouteMode(this);
        String effectiveChip = "prefer_exo".equals(curRoute) ? "prefer_exo" : "auto";
        String[][] routeOptions = {
                {"prefer_exo", "优先用电脑里的 AI（免密钥）"},
                {"auto", "优先手机（失败转电脑）"}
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
                theme.surface, theme.textSecondary);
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
        LinearLayout tierCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        tierCard.addView(makeSectionHeader("电脑端算力档位与工作模式"));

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
                {"life", "日常生活"},
                {"engineering", "代码工程"}
        };
        addSelectableChipRow(tierCard, ctxOptions, curCtxMode, val -> {
            ConfigManager.setExoContextMode(MainActivity.this, val);
            renderActiveTabPanel();
        });
        layoutTabPanel.addView(tierCard);

        // 2. Role dialogue
        LinearLayout dlgCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        dlgCard.addView(makeSectionHeader("找电脑特定角色单聊"));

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
                theme.inputBg, theme.textSecondary);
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
        tvDialogueFeed.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvDialogueFeed.setTextSize(11.5f);
        tvDialogueFeed.setTextIsSelectable(true);
        GradientDrawable feedBg = new GradientDrawable();
        feedBg.setColor(ThemeManager.parseColorSafe(theme.bg, Color.WHITE));
        feedBg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
        feedBg.setCornerRadius(dp(10));
        tvDialogueFeed.setBackground(feedBg);
        tvDialogueFeed.setPadding(dp(10), dp(8), dp(10), dp(8));

        LinearLayout dlgBtnRow = new LinearLayout(this);
        dlgBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        dlgBtnRow.setPadding(0, dp(8), 0, dp(8));
        addFlexBtn(dlgBtnRow, "发送消息", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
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
            tvDialogueFeed.setText("正在发给电脑端「" + roleDisplay + "」…");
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
        addFlexBtn(dlgBtnRow, "刷新对话流", theme.bg, theme.textPrimary, v -> {
            String ticket = etTicketId.getText().toString().trim();
            exoTicketDraft = ticket;
            tvDialogueFeed.setText("正在拉取角色对话流...");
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
        LinearLayout advConnCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        advConnCard.addView(makeSectionHeader("连接与配对设置"));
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
            LinearLayout retryCard = makeCard(theme.surface, ThemeManager.SEMANTIC_AMBER, 10);
            TextView tvWarn = new TextView(this);
            tvWarn.setText("照片已传到电脑预览窗口，但暂未通知电脑助手"
                    + (lastFailedPhotoWakeError.isEmpty() ? "" : "（" + lastFailedPhotoWakeError + "）"));
            tvWarn.setTextColor(ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY));
            tvWarn.setTextSize(12f);
            tvWarn.setPadding(0, 0, 0, dp(6));
            retryCard.addView(tvWarn);

            Button btnRetryWake = makeActionBtn("重试通知电脑助手", theme.primaryBtnBg, theme.primaryBtnFg);
            btnRetryWake.setTextSize(12f);
            applyBtnHeightSpec(btnRetryWake, 36, 10, 6);
            btnRetryWake.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            btnRetryWake.setOnClickListener(v -> {
                btnRetryWake.setEnabled(false);
                btnRetryWake.setText("正在重试通知电脑助手…");
                retryPhotoCoordinatorWakeAsync(lastFailedPhotoWakePrompt, tvDynSummary, container, ps);
            });
            retryCard.addView(btnRetryWake);
            container.addView(retryCard);
        }

        ExoRemoteClient.RemoteStateSnapshot snap = (ps != null && ps.statePayload != null)
                ? ExoRemoteClient.parseRemoteState(ps.statePayload)
                : null;

        // 1. Render pending approvals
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

            LinearLayout aCard = makeCard(theme.surface, ThemeManager.SEMANTIC_RED, 10);
            TextView tvTitle = new TextView(this);
            tvTitle.setText("待你审批" + (risk.isEmpty() ? "" : " [" + risk + "]") + "：" + summary);
            tvTitle.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
            tvTitle.setTextSize(12.5f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setPadding(0, 0, 0, dp(4));
            aCard.addView(tvTitle);

            if (!reason.isEmpty() && !reason.equals(summary)) {
                TextView tvReason = new TextView(this);
                tvReason.setText(reason);
                tvReason.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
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
            Button btnApprove = makeActionBtn("允许本次执行", theme.primaryBtnBg, theme.primaryBtnFg);
            btnApprove.setTextSize(11.5f);
            applyBtnHeightSpec(btnApprove, 36, 8, 6);
            LinearLayout.LayoutParams lpA = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            lpA.setMarginEnd(dp(6));
            btnApprove.setLayoutParams(lpA);

            Button btnReject = makeActionBtn("拒绝并拦截", theme.redSoftHex(), theme.redTextHex());
            btnReject.setTextSize(11.5f);
            applyBtnHeightSpec(btnReject, 36, 8, 6);
            btnReject.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

            btnApprove.setOnClickListener(v -> {
                btnApprove.setEnabled(false);
                btnReject.setEnabled(false);
                btnApprove.setText("批准中…");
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
                                                "审批已超时，正在自动带一次性授权重跑…", Toast.LENGTH_LONG).show();
                                        CommandCoordinator.dispatchRecoveryToExoAsync(
                                                MainActivity.this, origPrompt, "审批超时自动续跑",
                                                false, false, true, false);
                                    } else {
                                        Toast.makeText(getApplicationContext(),
                                                "该审批已超时失效，已自动清理", Toast.LENGTH_LONG).show();
                                    }
                                } else if (resp != null && resp.optBoolean("ok", false)) {
                                    Toast.makeText(getApplicationContext(), "已允许本次执行", Toast.LENGTH_SHORT).show();
                                } else {
                                    String err = resp != null ? resp.optString("error", "审批请求失败") : "审批请求失败";
                                    Toast.makeText(getApplicationContext(), "" + err, Toast.LENGTH_LONG).show();
                                }
                            });
                        }).start());
            });

            btnReject.setOnClickListener(v -> {
                btnApprove.setEnabled(false);
                btnReject.setEnabled(false);
                btnReject.setText("拦截中…");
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
                                        expired ? "该审批已过期并清理" : "已拒绝并拦截本次执行",
                                        Toast.LENGTH_SHORT).show();
                            });
                        }).start());
            });

            btnRow.addView(btnApprove);
            btnRow.addView(btnReject);
            aCard.addView(btnRow);
            container.addView(aCard);
        }

        // 2. Render pending questions
        if (snap != null) {
            for (JSONObject q : snap.pendingQuestions) {
                if (q == null) continue;
                final String qid = q.optString("questionId", q.optString("id", "")).trim();
                String prompt = q.optString("question", q.optString("title", "电脑端有决策需要你拍板")).trim();
                JSONArray opts = q.optJSONArray("options");
                if (qid.isEmpty() || opts == null || opts.length() == 0) continue;
                hasRenderable = true;

                LinearLayout qCard = makeCard(theme.surface, ThemeManager.SEMANTIC_AMBER, 10);
                TextView tvQ = new TextView(this);
                tvQ.setText("待你拍板：" + prompt);
                tvQ.setTextColor(ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY));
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
                    Button b = makeActionBtn("点选拍板：" + oneBased + ". " + optLabel,
                            theme.primaryBtnBg, theme.primaryBtnFg);
                    b.setTextSize(12f);
                    applyBtnHeightSpec(b, 36, 10, 7);
                    LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    blp.setMargins(0, dp(4), 0, 0);
                    b.setLayoutParams(blp);
                    b.setOnClickListener(v -> {
                        b.setEnabled(false);
                        b.setText("正在回传拍板...");
                        new Thread(() -> {
                            String res = ExoRemoteClient.decideQuestion(getApplicationContext(), qid, oneBased);
                            ExoRemoteClient.ProbeStatus nextPs = ExoRemoteClient.probeAndFetchState(getApplicationContext(), false);
                            String nextSummary = formatHumanExoDynamics(nextPs);
                            runOnUiThread(() -> {
                                lastExoProbeStatus = nextPs;
                                exoLastDynSummary = nextSummary;
                                tvDynSummary.setText(nextSummary);
                                renderPendingQuestionsBox(container, nextPs, tvDynSummary);
                                Toast.makeText(getApplicationContext(), "已拍板：" + res, Toast.LENGTH_SHORT).show();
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
            StringBuilder sb = new StringBuilder("\n待你处理：");
            if (totalApprovals > 0) sb.append(totalApprovals).append(" 项安全审批");
            if (totalApprovals > 0 && totalQuestions > 0) sb.append(" · ");
            if (totalQuestions > 0) sb.append(totalQuestions).append(" 项待拍板问题");
            sb.append("（请点下方按钮）");
            return sb.toString();
        }
        return "\n当前没有需要你审批或拍板的卡点，可以直接在上方派活或传图。";
    }

    private String formatHumanExoDynamics(ExoRemoteClient.ProbeStatus ps) {
        List<CommandCoordinator.RealtimeApprovalRequest> liveApprovals =
                CommandCoordinator.getActiveApprovalRequests();
        if (ps == null) {
            if (!liveApprovals.isEmpty()) {
                return "电脑端发来实时审批请求" + formatPendingActionLine(liveApprovals.size(), 0);
            }
            return "暂未拉取到电脑状态，点击「刷新动态」同步。";
        }
        if (!ps.reachable) {
            if (!liveApprovals.isEmpty()) {
                return "收到电脑端待审批请求" + formatPendingActionLine(liveApprovals.size(), 0);
            }
            return "暂未连上电脑端（请确认电脑和手机在同一 Wi-Fi 或热点下，或点「连接设置」重新搜寻）。";
        }
        if (!ps.authorized) {
            return "已探测到电脑端，但需要更新配对密钥，请点「连接设置」重新导入配对。";
        }
        String desktopName = ConfigManager.prefs(this).getString("hub_desktop_name", "").trim();
        String hostText = desktopName.isEmpty() ? "你的电脑" : desktopName;
        if (ps.statePayload == null) {
            if (!liveApprovals.isEmpty()) {
                return "" + hostText + " 在线联动中" + formatPendingActionLine(liveApprovals.size(), 0);
            }
            return "" + hostText + " 在线，随时待命接收指令。";
        }
        ExoRemoteClient.RemoteStateSnapshot snap = ExoRemoteClient.parseRemoteState(ps.statePayload);
        String wsLabel = !snap.workspaceName.isEmpty() ? snap.workspaceName : hostText;

        StringBuilder sb = new StringBuilder();
        sb.append("").append(wsLabel).append(" 在线联动中");
        if (snap.busyWorkers > 0) {
            sb.append(" · 忙碌助手 ").append(snap.busyWorkers).append(" 位");
        }
        if (snap.hasBoardSummary) {
            sb.append("\n看板：待办 ").append(snap.backlog)
                    .append(" · 进行中 ").append(snap.inProgress)
                    .append(" · 待验收 ").append(snap.inReview)
                    .append(" · 已完成 ").append(snap.done);
        }
        if (!snap.activeTickets.isEmpty()) {
            int showCap = Math.min(3, snap.activeTickets.size());
            sb.append("\n当前活跃任务（").append(snap.activeTickets.size()).append(" 项）：");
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
                sb.append("\n最新动态：")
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
            btnMic.setText("语音");
            btnMic.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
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
                    btnMic.setText("停止");
                    btnMic.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
                    tvStatus.setText("正在听你说话（" + engineBadge + "）…");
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
                    btnMic.setText("语音");
                    btnMic.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
                    String clean = finalText != null ? finalText.trim() : "";
                    if (!clean.isEmpty()) {
                        exoRemoteInputDraft = clean;
                        etRemote.setText(clean);
                        etRemote.setSelection(clean.length());
                        tvStatus.setText("已识别语音指令，点击「发给电脑立即执行」即可发送");
                    }
                });
            }
            @Override public void onRawAudioReadyForOnePass(byte[] wavBytes, String engineBadge) {
                runOnUiThread(() -> {
                    btnMic.setText("语音");
                    btnMic.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
                    tvStatus.setText("正在上传语音并转交电脑执行…");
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
                    btnMic.setText("语音");
                    btnMic.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
                    etRemote.requestFocus();
                    android.view.inputmethod.InputMethodManager imm =
                            (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                    if (imm != null) imm.showSoftInput(etRemote, 0);
                });
            }
            @Override public void onVoiceError(String errorMsg) {
                runOnUiThread(() -> {
                    btnMic.setText("语音");
                    btnMic.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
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
                    : "电脑端 AI 正在思考，完成后会自动更新…";
            if (appendTimelineEvent) {
                HarnessSessionStore.appendTimelineEvent(
                        getApplicationContext(),
                        sid,
                        HarnessSessionStore.TYPE_SYSTEM,
                        "遥控电脑执行",
                        waitMsg,
                        true,
                        null);
            }
            runOnUiThread(() -> {
                exoLastDynSummary = waitMsg;
                if (tvStatus != null) tvStatus.setText(waitMsg);
                syncSessionBarFromDiskQuietly();
                if (showToast) {
                    Toast.makeText(getApplicationContext(), "已发给电脑，思考中…", Toast.LENGTH_SHORT).show();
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
                    : "遥控电脑执行";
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
                        dr.accepted ? "已发给电脑执行" : "发送未成功，请检查电脑连接",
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
            items.add("立即导入剪贴板里的配对信息");
        } else {
            items.add("从剪贴板导入配对信息");
        }
        items.add("手动粘贴电脑发来的配对口令或连接话术");

        String[] itemArr = items.toArray(new String[0]);
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("导入电脑配对信息")
                .setAdapter(createThemedListAdapter(itemArr), (d, which) -> {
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
                .setNegativeButton("取消", null));
    }

    private void showManualPairingPasteDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(6));
        EditText et = makeStyledEdit("", "粘贴电脑端复制的配对口令、连接链接或连接话术…", false);
        et.setSingleLine(false);
        et.setMinLines(3);
        box.addView(et);
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("粘贴电脑配对信息")
                .setView(box)
                .setPositiveButton("立即连接", (d, w) -> importPairingStringAndRefresh(et.getText().toString()))
                .setNegativeButton("取消", null));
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
        if (!AutoStealthGuard.isLevel1ManualStealthActive(this)) {
            ExoRemoteClient.startOrEnsureMobileWorkerLoop(getApplicationContext());
        }
        refreshModelSpinner();
        Toast.makeText(getApplicationContext(), "已导入电脑端配对信息", Toast.LENGTH_SHORT).show();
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
                    String okMsg = "照片已传到电脑预览窗口并通知电脑助手";
                    exoLastDynSummary = okMsg;
                    if (tvStatus != null) tvStatus.setText(okMsg);
                    if (pendingContainer != null) {
                        renderPendingQuestionsBox(pendingContainer, currentPs, tvStatus);
                    }
                    Toast.makeText(getApplicationContext(), okMsg, Toast.LENGTH_LONG).show();
                } else {
                    lastFailedPhotoWakeError = wakeErr;
                    String failMsg = "照片已传到电脑预览窗口，但暂未通知电脑助手（" + wakeErr + "）";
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
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(6));
        final EditText etNote = makeStyledEdit("", "可选：写一句说明（如：按这张草图改界面），留空直接发送", false);
        etNote.setSingleLine(false);
        etNote.setMinLines(2);
        box.addView(etNote);
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("传图到电脑预览窗口")
                .setView(box)
                .setPositiveButton("发送并通知电脑", (d, w) -> {
                    final String note = etNote.getText().toString().trim();
                    Toast.makeText(getApplicationContext(), "正在传照片到电脑窗口...", Toast.LENGTH_SHORT).show();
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
                                Toast.makeText(getApplicationContext(),
                                        MonoIcons.stripColorEmoji(res.displayMessage), Toast.LENGTH_LONG).show();
                            } else if (res.uploadOk) {
                                lastFailedPhotoWakePrompt = res.wakePrompt;
                                lastFailedPhotoWakeError = res.wakeError;
                                showThemedDialog(createThemedDialogBuilder()
                                        .setTitle("照片已传，暂未通知电脑助手")
                                        .setMessage(MonoIcons.stripColorEmoji(res.displayMessage))
                                        .setPositiveButton("重试通知电脑助手", (d2, w2) ->
                                                retryPhotoCoordinatorWakeAsync(
                                                        res.wakePrompt, activeExoDynSummaryView,
                                                        activeExoPendingQuestionsBox, null))
                                        .setNegativeButton("知道了", null));
                            } else {
                                Toast.makeText(getApplicationContext(),
                                        MonoIcons.stripColorEmoji(res.displayMessage), Toast.LENGTH_LONG).show();
                            }
                            if ("exo".equals(activeTab)) renderActiveTabPanel();
                        });
                    }).start();
                })
                .setNegativeButton("取消", null));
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
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(12), dp(18), dp(6));
        EditText et = makeStyledEdit("", hint, false);
        et.setSingleLine(false);
        et.setMinLines(2);
        box.addView(et);
        showThemedDialog(createThemedDialogBuilder()
                .setTitle(dialogTitle)
                .setView(box)
                .setPositiveButton("发送", (d, w) -> {
                    String raw = et.getText().toString().trim();
                    if (raw.isEmpty()) {
                        Toast.makeText(getApplicationContext(), "内容为空，已取消", Toast.LENGTH_SHORT).show();
                        return;
                    }
                    sendPrefixedExoCommandAsync(prefix, raw, tvStatus);
                })
                .setNegativeButton("取消", null));
    }

    private void sendPrefixedExoCommandAsync(String prefix, String rawText, TextView tvStatus) {
        String clean = rawText != null ? rawText.trim() : "";
        if (clean.isEmpty()) return;
        String altPrefix = prefix.replace("：", ":");
        String fullCmd = (clean.startsWith(prefix) || clean.startsWith(altPrefix) || clean.startsWith("⚡"))
                ? clean
                : (prefix + clean);
        if (tvStatus != null) {
            tvStatus.setText("正在发送 " + fullCmd + "...");
        }
        new Thread(() -> {
            String tier = ConfigManager.getExoPreferredTier(getApplicationContext());
            String res = ExoRemoteClient.sendRemoteCommand(
                    getApplicationContext(), fullCmd, "engineering", tier, null);
            String sid = HarnessSessionStore.ensureActiveSession(getApplicationContext()).id;
            boolean ok = res != null && !res.startsWith("❌") && !res.startsWith("⚠")
                    && !res.contains("连接失败") && !res.contains("尚未配对") && !res.contains("返回错误");
            HarnessSessionStore.appendTimelineEvent(
                    getApplicationContext(),
                    sid,
                    HarnessSessionStore.TYPE_SYSTEM,
                    "连接电脑 · " + prefix.replace("：", ""),
                    res,
                    ok,
                    null);
            runOnUiThread(() -> {
                if (tvStatus != null) tvStatus.setText(res);
                syncSessionBarFromDiskQuietly();
                Toast.makeText(getApplicationContext(),
                        ok ? "已发往电脑端" : "发送异常，请检查电脑连接",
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
                ? "照片已送进电脑预览窗口"
                : ("传图到电脑失败：" + res.optString("error", "请确认电脑已在线"));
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
            Button b = makeActionBtn(opt[1],
                    sel ? theme.primaryBtnBg : theme.bg,
                    sel ? theme.primaryBtnFg : theme.textPrimary);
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
        return ConfigManager.formatCompanionServiceBanner(activePort) + " · 6位配对码: " + pairCode;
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
            return "暂时没收到电脑端回复：" + err;
        }
        JSONArray items = resp.optJSONArray("items");
        if (items == null) items = resp.optJSONArray("messages");
        if (items == null) items = resp.optJSONArray("dialogue");
        if (items == null) items = resp.optJSONArray("events");
        if (items == null) items = resp.optJSONArray("entries");
        if (items != null) {
            if (items.length() == 0) {
                return "当前暂无角色对话记录。";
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
        if (!reply.isEmpty()) return "" + reply;
        return resp.toString();
    }

    private void openDeveloperOptionsWithGuide() {
        if (!WirelessAdbPairer.isDeveloperOptionsEnabled(this)) {
            showThemedDialog(createThemedDialogBuilder()
                    .setTitle("需先开启开发者选项")
                    .setMessage("系统当前尚未开启「开发者选项」。请先进入「关于手机」，连续点击「版本号」7 次，提示已进入开发者模式后再返回。")
                    .setPositiveButton("打开关于手机", (d, w) -> WirelessAdbPairer.openAboutPhoneSettings(this))
                    .setNegativeButton("取消", null));
            return;
        }
        WirelessAdbPairer.openDeveloperOptionsSettings(this);
    }

    /**
     * Tab 6: 设备体检与零件开关
     */
    private void renderDoctorTab() {
        // 1. 一键体检面板
        LinearLayout docCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        docCard.addView(makeSectionHeader("设备准备度体检与权限引导"));

        LinearLayout permGuideBox = new LinearLayout(this);
        permGuideBox.setOrientation(LinearLayout.VERTICAL);
        permGuideBox.setPadding(0, dp(8), 0, dp(4));

        LinearLayout permRow1 = new LinearLayout(this);
        permRow1.setOrientation(LinearLayout.HORIZONTAL);
        addPermHelperBtn(permRow1, "开启悬浮窗", v -> openOverlayPermissionSettings());
        addPermHelperBtn(permRow1, "允许麦克风", v -> requestMicrophonePermission());
        permGuideBox.addView(permRow1);

        LinearLayout permRow2 = new LinearLayout(this);
        permRow2.setOrientation(LinearLayout.HORIZONTAL);
        permRow2.setPadding(0, dp(6), 0, 0);
        addPermHelperBtn(permRow2, "通知读取",
                v -> launchSettingsIntentWithFallback(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        addPermHelperBtn(permRow2, "勿扰权限",
                v -> launchSettingsIntentWithFallback(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));
        permGuideBox.addView(permRow2);

        LinearLayout permRow3 = new LinearLayout(this);
        permRow3.setOrientation(LinearLayout.HORIZONTAL);
        permRow3.setPadding(0, dp(6), 0, 0);
        addPermHelperBtn(permRow3, "去打开开发者选项（进阶可选）",
                v -> openDeveloperOptionsWithGuide());
        permGuideBox.addView(permRow3);

        Button btnPurePhonePairDoc = makeActionBtn("纯手机 6 位码配对无线调试（免电脑首次激活）",
                theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(btnPurePhonePairDoc, 38, 10, 7);
        LinearLayout.LayoutParams ppDocLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ppDocLp.setMargins(0, dp(6), 0, 0);
        btnPurePhonePairDoc.setLayoutParams(ppDocLp);
        btnPurePhonePairDoc.setOnClickListener(v -> startWirelessAdbPairingWithPermissionCheck());
        permGuideBox.addView(btnPurePhonePairDoc);

        Button btnCopyAdbGrant = makeActionBtn("复制完整电脑授权命令（Android 14/15 通用）",
                theme.bg, theme.textPrimary);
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
        tvLoading.setText("正在逐项检查设备准备度…");
        tvLoading.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        reportBox.addView(tvLoading);
        docCard.addView(reportBox);

        LinearLayout docBtnRow = new LinearLayout(this);
        docBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        addFlexBtn(docBtnRow, "重新体检", theme.primaryBtnBg, theme.primaryBtnFg, v -> renderActiveTabPanel());
        addFlexBtn(docBtnRow, "实测临时辅助（用完自动关闭）", theme.bg, theme.textPrimary, v -> {
            toast("正在测试临时屏幕辅助…");
            new Thread(() -> {
                try {
                    ShellMindAccessibilityService.SemanticDump dump =
                            PrivilegeSeedManager.withAccessibilityPulse(getApplicationContext(), 850,
                                    svc -> svc.dumpSemanticTree(30));
                    String after = android.provider.Settings.Secure.getString(
                            getContentResolver(), android.provider.Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES);
                    boolean cleanAfter = (after == null || !after.contains(PrivilegeSeedManager.A11Y_COMPONENT));
                    final String msg = "临时读屏成功：识别控件 " + dump.nodes.length()
                            + " 个，用完已自动关闭=" + (cleanAfter ? "是" : "否");
                    runOnUiThread(() -> toastLong(msg));
                } catch (Throwable e) {
                    runOnUiThread(() -> toastLong("临时读屏测试未成功：" + e.getMessage()));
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
        LinearLayout nicheCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        nicheCard.addView(makeSectionHeader("语音唤醒与识别引擎"));

        LinearLayout nicheRow = new LinearLayout(this);
        nicheRow.setOrientation(LinearLayout.HORIZONTAL);
        nicheRow.setBaselineAligned(false);
        nicheRow.setGravity(Gravity.CENTER_VERTICAL);
        nicheRow.setPadding(0, dp(6), 0, dp(6));

        TextView tvNiche = new TextView(this);
        boolean heldNow = PrivilegeSeedManager.isAssistantRoleHeld(this);
        tvNiche.setText("设为系统默认语音助手（可选）\n开启后可用系统手势直接唤起底部语音小窗说话；关闭后恢复手机原厂助手");
        tvNiche.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvNiche.setTextSize(12f);
        tvNiche.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Switch swNiche = new Switch(this);
        swNiche.setChecked(heldNow);
        styleSwitch(swNiche);
        swNiche.setOnCheckedChangeListener((btn, checked) -> {
            String msg = PrivilegeSeedManager.setAssistantNicheTakeover(this, checked);
            toastLong(msg);
        });
        nicheRow.addView(tvNiche);
        nicheRow.addView(swNiche);
        nicheCard.addView(nicheRow);

        nicheCard.addView(makeFieldLabel("当前直听通道：" + UniversalVoiceEngine.detectBestEngineSummary(this)));
        String curVe = prefs().getString("voice_engine_mode", UniversalVoiceEngine.MODE_AUTO);
        String[][] veModes = {
                {UniversalVoiceEngine.MODE_AUTO, "智能最优"},
                {UniversalVoiceEngine.MODE_IFLYTEK, "讯飞直连"},
                {UniversalVoiceEngine.MODE_SYSTEM, "系统服务"},
                {UniversalVoiceEngine.MODE_IME_PANEL, "输入法面板"},
                {UniversalVoiceEngine.MODE_CLOUD_VAD, "原生检测"}
        };
        LinearLayout veRow1 = new LinearLayout(this);
        veRow1.setOrientation(LinearLayout.HORIZONTAL);
        for (int i = 0; i < 3; i++) {
            final String mKey = veModes[i][0];
            boolean sel = mKey.equals(curVe);
            addFlexBtn(veRow1, veModes[i][1],
                    sel ? theme.primaryBtnBg : theme.bg,
                    sel ? theme.primaryBtnFg : theme.textPrimary, v -> {
                        prefs().edit().putString("voice_engine_mode", mKey).apply();
                        renderActiveTabPanel();
                    });
        }
        nicheCard.addView(veRow1);
        LinearLayout veRow2 = new LinearLayout(this);
        veRow2.setOrientation(LinearLayout.HORIZONTAL);
        veRow2.setPadding(0, dp(6), 0, 0);
        for (int i = 3; i < veModes.length; i++) {
            final String mKey = veModes[i][0];
            boolean sel = mKey.equals(curVe);
            addFlexBtn(veRow2, veModes[i][1],
                    sel ? theme.primaryBtnBg : theme.bg,
                    sel ? theme.primaryBtnFg : theme.textPrimary, v -> {
                        prefs().edit().putString("voice_engine_mode", mKey).apply();
                        renderActiveTabPanel();
                    });
        }
        nicheCard.addView(veRow2);
        layoutTabPanel.addView(nicheCard);

        // 2. 使用模式预设与语音播报设置
        LinearLayout profCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        String curProf = ConfigManager.getProfile(this);
        String curProfLabel = mapProfileDisplayName(curProf);
        profCard.addView(makeSectionHeader("使用模式预设（当前：" + curProfLabel + "）"));

        LinearLayout profRow = new LinearLayout(this);
        profRow.setOrientation(LinearLayout.HORIZONTAL);
        profRow.setPadding(0, dp(6), 0, dp(6));
        boolean isSilent = ConfigManager.PROFILE_SILENT.equals(curProf);
        boolean isHeadset = ConfigManager.PROFILE_HEADSET.equals(curProf);
        boolean isGeek = ConfigManager.PROFILE_GEEK.equals(curProf);
        addFlexBtn(profRow, "静默无感",
                isSilent ? theme.primaryBtnBg : theme.bg,
                isSilent ? theme.primaryBtnFg : theme.textPrimary, v -> {
                    ConfigManager.applyProfile(this, ConfigManager.PROFILE_SILENT);
                    renderActiveTabPanel();
                });
        addFlexBtn(profRow, "耳机动嘴",
                isHeadset ? theme.primaryBtnBg : theme.bg,
                isHeadset ? theme.primaryBtnFg : theme.textPrimary, v -> {
                    ConfigManager.applyProfile(this, ConfigManager.PROFILE_HEADSET);
                    renderActiveTabPanel();
                });
        addFlexBtn(profRow, "详细反馈",
                isGeek ? theme.primaryBtnBg : theme.bg,
                isGeek ? theme.primaryBtnFg : theme.textPrimary, v -> {
                    ConfigManager.applyProfile(this, ConfigManager.PROFILE_GEEK);
                    renderActiveTabPanel();
                });
        profCard.addView(profRow);

        profCard.addView(makeFieldLabel("语音播报设置（默认关闭，不打断音乐或游戏）"));
        LinearLayout ttsRow = new LinearLayout(this);
        ttsRow.setOrientation(LinearLayout.HORIZONTAL);
        String curTts = ConfigManager.getTtsMode(this);
        String[][] ttsLabels = {
                {ConfigManager.TTS_OFF, "关闭"},
                {ConfigManager.TTS_HEADSET_ONLY, "仅耳机"},
                {ConfigManager.TTS_VOICE_WAKE_ONLY, "仅唤醒"},
                {ConfigManager.TTS_ALWAYS, "始终"}
        };
        for (String[] tl : ttsLabels) {
            final String modeVal = tl[0];
            boolean sel = modeVal.equals(curTts);
            addFlexBtn(ttsRow, tl[1],
                    sel ? theme.primaryBtnBg : theme.bg,
                    sel ? theme.primaryBtnFg : theme.textPrimary, v -> {
                        ConfigManager.setTtsMode(this, modeVal);
                        renderActiveTabPanel();
                    });
        }
        profCard.addView(ttsRow);
        layoutTabPanel.addView(profCard);

        // 3. 功能模块独立开关
        LinearLayout partsCard = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
        partsCard.addView(makeSectionHeader("功能模块独立开关"));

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
            tvName.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            tvName.setTextSize(12.5f);
            tvName.setTypeface(null, Typeface.BOLD);

            TextView tvDesc = new TextView(this);
            tvDesc.setText(part[2].replace("桌面外骨骼", "电脑联动"));
            tvDesc.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
            tvDesc.setTextSize(11f);

            txtCol.addView(tvName);
            txtCol.addView(tvDesc);

            Switch sw = new Switch(this);
            sw.setChecked(ConfigManager.isPartEnabled(this, pid));
            styleSwitch(sw);
            sw.setOnCheckedChangeListener((buttonView, isChecked) -> ConfigManager.setPartEnabled(this, pid, isChecked));

            pRow.addView(txtCol);
            pRow.addView(sw);
            partsCard.addView(pRow);
        }

        LinearLayout ioRow = new LinearLayout(this);
        ioRow.setOrientation(LinearLayout.HORIZONTAL);
        ioRow.setPadding(0, dp(10), 0, 0);
        addFlexBtn(ioRow, "导出配置备份", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            String json = ConfigManager.exportSanitizedJson(this).toString();
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ShellMind Config", json));
                toastLong("已复制不含密钥的备份配置到剪贴板");
            }
        });
        addFlexBtn(ioRow, "从剪贴板导入配置", theme.bg, theme.textPrimary, v -> {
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
        tvSummary.setText("设备准备度：" + rep.passCount + " / " + rep.seams.size() + " 项已就绪");
        tvSummary.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvSummary.setTextSize(13f);
        tvSummary.setTypeface(null, Typeface.BOLD);
        tvSummary.setPadding(0, 0, 0, dp(6));
        reportBox.addView(tvSummary);

        for (ShellMindDoctor.SeamResult s : rep.seams) {
            if (s == null) continue;
            boolean ok = "PASS".equals(s.status);
            LinearLayout itemCard = makeCard(
                    theme.bg,
                    ok ? ThemeManager.SEMANTIC_GREEN : ThemeManager.SEMANTIC_AMBER,
                    12);
            itemCard.setPadding(dp(10), dp(8), dp(10), dp(8));

            LinearLayout top = new LinearLayout(this);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setBaselineAligned(false);
            top.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvTitle = new TextView(this);
            tvTitle.setText(humanDoctorTitle(s.id, s.title));
            tvTitle.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            tvTitle.setTextSize(12.5f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

            TextView tvBadge = new TextView(this);
            tvBadge.setText(ShellMindDoctor.resolveSeamStatusLabel(s, false));
            tvBadge.setTextColor(ThemeManager.parseColorSafe(
                    ok ? theme.greenTextHex() : theme.amberTextHex(), Color.DKGRAY));
            tvBadge.setTextSize(11.5f);
            tvBadge.setTypeface(null, Typeface.BOLD);

            top.addView(tvTitle);
            top.addView(tvBadge);
            itemCard.addView(top);

            TextView tvDetail = new TextView(this);
            tvDetail.setText(humanDoctorDetail(s.id, s.detail));
            tvDetail.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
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
            if (rawDetail != null && !rawDetail.trim().isEmpty()) {
                return sanitizeDoctorJargon(rawDetail);
            }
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
        Button b = makeActionBtn(label, theme.bg, theme.textPrimary);
        b.setTextSize(12f);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        applyBtnHeightSpec(b, 38, 8, 6);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        if (row.getChildCount() > 0) lp.setMarginStart(dp(6));
        b.setLayoutParams(lp);
        b.setOnClickListener(listener);
        row.addView(b);
    }

    private void openOverlayPermissionSettings() {
        WirelessAdbPairer.openOverlayPermissionSettings(this);
    }

    private void requestMicrophonePermission() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(getApplicationContext(), "麦克风权限已开启，可以直接语音对话了", Toast.LENGTH_SHORT).show();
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

    private Button addFlexBtnRet(LinearLayout row, String label, String bgHex, String fgHex, View.OnClickListener listener) {
        addFlexBtn(row, label, bgHex, fgHex, listener);
        return (Button) row.getChildAt(row.getChildCount() - 1);
    }

    private TextView makeSectionHeader(String text) {
        ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK));
        tv.setTextSize(13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    // ==================== Chat 台面欢迎卡与消息流 ====================

    private void addWelcomeCard() {
        // ShellMind 4.0 首次空态：极简居中徽章 + 一句话欢迎 + 3 枚轻触生活引导气泡（零彩色 Emoji）
        LinearLayout emptyWrap = new LinearLayout(this);
        emptyWrap.setTag("welcome_card");
        emptyWrap.setOrientation(LinearLayout.VERTICAL);
        emptyWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        emptyWrap.setPadding(dp(12), dp(54), dp(12), dp(24));
        emptyWrap.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        FrameLayout emblemBox = new FrameLayout(this);
        GradientDrawable emblemBg = new GradientDrawable();
        emblemBg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY));
        emblemBg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
        emblemBg.setCornerRadius(dp(14));
        emblemBox.setBackground(emblemBg);
        emblemBox.setMinimumWidth(dp(44));
        emblemBox.setMinimumHeight(dp(44));
        emblemBox.setPadding(dp(11), dp(11), dp(11), dp(11));
        ImageView ivEmblem = new ImageView(this);
        ivEmblem.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.EMBLEM, 22, textPrimary));
        FrameLayout.LayoutParams eIconLp = new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER);
        emblemBox.addView(ivEmblem, eIconLp);
        LinearLayout.LayoutParams emblemLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        emblemLp.bottomMargin = dp(18);
        emptyWrap.addView(emblemBox, emblemLp);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("有什么事，直接说就行");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(20f * theme.fontScale);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setGravity(Gravity.CENTER);
        emptyWrap.addView(tvTitle);

        TextView tvSub = new TextView(this);
        tvSub.setText("记取件码、整理零碎笔记、快开系统设置，不配密钥也能立刻试。");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(13f * theme.fontScale);
        tvSub.setGravity(Gravity.CENTER);
        tvSub.setLineSpacing(dp(2), 1.0f);
        tvSub.setPadding(dp(16), dp(6), dp(16), dp(26));
        emptyWrap.addView(tvSub);

        Object[][] starters = {
                {MonoIcons.Icon.FILE, "帮我记个取件码", "帮我记个取件码：菜鸟驿站 4-2-1088（体验可划掉）"},
                {MonoIcons.Icon.LIST, "整理一段零碎笔记", "帮我整理这段文字：明天上午九点找导师签字，顺便去打印店拿报告，下午两点开组会，记得带电脑充电器"},
                {MonoIcons.Icon.SETTINGS, "帮我打开系统设置", "帮我打开系统设置"}
        };

        LinearLayout chipList = new LinearLayout(this);
        chipList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        chipList.setLayoutParams(listLp);

        for (Object[] item : starters) {
            MonoIcons.Icon icon = (MonoIcons.Icon) item[0];
            String label = (String) item[1];
            String prompt = (String) item[2];

            LinearLayout chip = new LinearLayout(this);
            chip.setOrientation(LinearLayout.HORIZONTAL);
            chip.setBaselineAligned(false);
            chip.setGravity(Gravity.CENTER_VERTICAL);
            chip.setMinimumHeight(dp(48));
            chip.setPadding(dp(15), dp(13), dp(15), dp(13));
            GradientDrawable cbg = new GradientDrawable();
            cbg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY));
            cbg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
            cbg.setCornerRadius(dp(15));
            chip.setBackground(cbg);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = dp(10);
            chip.setLayoutParams(clp);

            ImageView ivLeft = new ImageView(this);
            ivLeft.setImageDrawable(MonoIcons.create(this, icon, 16, textSub));
            LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            ilp.setMarginEnd(dp(10));
            chip.addView(ivLeft, ilp);

            TextView tvLbl = new TextView(this);
            tvLbl.setText(label);
            tvLbl.setTextColor(textPrimary);
            tvLbl.setTextSize(13.8f * theme.fontScale);
            tvLbl.setTypeface(null, Typeface.BOLD);
            tvLbl.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            chip.addView(tvLbl);

            ImageView ivArrow = new ImageView(this);
            ivArrow.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CHEVRON_RIGHT, 14, textMuted));
            chip.addView(ivArrow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            chip.setOnClickListener(v -> CommandCoordinator.dispatchAsync(this, prompt, false));
            chipList.addView(chip);
        }
        emptyWrap.addView(chipList);

        TextView tvNoviceLink = new TextView(this);
        tvNoviceLink.setText(SelfExplainGuide.WELCOME_NOVICE_PROMPT);
        tvNoviceLink.setContentDescription(SelfExplainGuide.WELCOME_NOVICE_HINT);
        tvNoviceLink.setTextColor(textMuted);
        tvNoviceLink.setTextSize(12f * theme.fontScale);
        tvNoviceLink.setGravity(Gravity.CENTER);
        tvNoviceLink.setPadding(dp(12), dp(14), dp(12), dp(4));
        tvNoviceLink.setOnClickListener(v -> CommandCoordinator.dispatchAsync(
                this, SelfExplainGuide.WELCOME_NOVICE_PROMPT, false));
        emptyWrap.addView(tvNoviceLink);

        TextView tvOfflineDemoLink = new TextView(this);
        tvOfflineDemoLink.setText("先体验离线演示");
        tvOfflineDemoLink.setTextColor(textSub);
        tvOfflineDemoLink.setTextSize(12.2f * theme.fontScale);
        tvOfflineDemoLink.setGravity(Gravity.CENTER);
        tvOfflineDemoLink.setPadding(dp(14), dp(6), dp(14), dp(10));
        tvOfflineDemoLink.setOnClickListener(v -> enterOfflineDemoMode());
        emptyWrap.addView(tvOfflineDemoLink);

        layoutMessages.addView(emptyWrap);
    }

    private void enterOfflineDemoMode() {
        offlineDemoController.enterDemo();
        if (layoutMessages != null) {
            layoutMessages.removeAllViews();
        }
        renderOfflineDemoBanner();
        OfflineDemoController.DemoProgressStep prog = offlineDemoController.getCurrentProgress();
        if (prog != null && prog.active) {
            showCompactProgressBar(prog.summary, prog.detail);
        }
        for (OfflineDemoController.DemoMessage dm : offlineDemoController.getMessages()) {
            addBubble(dm.sender, dm.body, dm.isUser, false, dm.memoryRefs);
        }
        activeEngineQuestions.clear();
        activeEngineQuestions.addAll(offlineDemoController.getPendingQuestions());
        renderEngineQuestionsUi();
        scrollToBottom();
    }

    private void renderOfflineDemoBanner() {
        if (layoutMessages == null || theme == null) return;
        LinearLayout banner = makeCard(theme.surface, theme.border, 12);
        banner.setTag("offline_demo_banner");
        banner.setOrientation(LinearLayout.HORIZONTAL);
        banner.setBaselineAligned(false);
        banner.setGravity(Gravity.CENTER_VERTICAL);
        banner.setPadding(dp(12), dp(9), dp(12), dp(9));

        TextView tvInfo = new TextView(this);
        tvInfo.setText("当前为离线演示 · 不保存任何真实记录");
        tvInfo.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvInfo.setTextSize(12f);
        tvInfo.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        banner.addView(tvInfo);

        TextView tvExit = new TextView(this);
        tvExit.setText("退出演示");
        tvExit.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvExit.setTextSize(12.2f);
        tvExit.setTypeface(null, Typeface.BOLD);
        tvExit.setPadding(dp(10), dp(4), dp(4), dp(4));
        tvExit.setOnClickListener(v -> exitOfflineDemoMode());
        banner.addView(tvExit);

        layoutMessages.addView(banner);
    }

    private void handleOfflineDemoApprovalClick(String choice) {
        if (!offlineDemoController.isActive()) return;
        OfflineDemoController.DemoMessage reply = offlineDemoController.resolveDemoApproval(choice);
        for (int i = activeEngineQuestions.size() - 1; i >= 0; i--) {
            if (OfflineDemoController.DEMO_QUESTION_ID.equals(activeEngineQuestions.get(i).questionId)) {
                activeEngineQuestions.remove(i);
            }
        }
        renderEngineQuestionsUi();
        hideCompactProgressBar();
        if (reply != null) {
            addBubble(reply.sender, reply.body, false, true, reply.memoryRefs);
        }
        toast("演示选择已生效：" + choice);
    }

    private void exitOfflineDemoMode() {
        if (!offlineDemoController.isActive()) return;
        offlineDemoController.exitDemo();
        for (int i = activeEngineQuestions.size() - 1; i >= 0; i--) {
            if (OfflineDemoController.DEMO_QUESTION_ID.equals(activeEngineQuestions.get(i).questionId)) {
                activeEngineQuestions.remove(i);
            }
        }
        renderEngineQuestionsUi();
        hideCompactProgressBar();
        renderActiveHarnessTimeline();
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
            md.append(stockInstalled ? ("已检测到「" + stockLabel + "」") : "未检测到预装原厂助手，可直接使用 ShellMind 本地控制");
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
            md.append("- 讯飞语音直连：").append(hasIfly ? "支持" : "未安装（可走系统或输入法语音）").append('\n');
            md.append("- 系统语音识别服务：").append(extRec != null ? "已就绪" : "未发现独立服务（将自动使用输入法语音或原生收音）").append('\n');
            md.append("\n也可以从左侧滑开抽屉，点底部「设置」→ 展开「进阶选项」查看应用直达或开启更多权限。");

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
        String text = etInput != null ? etInput.getText().toString().trim() : "";
        String img = pendingImageJpegB64;
        if (text.isEmpty() && (img == null || img.isEmpty())) return;
        if (etInput != null) etInput.setText("");
        pendingImageJpegB64 = null;
        setPlusSheetOpen(false);
        updateVoiceSendButtonUi();
        if ("/doctor".equalsIgnoreCase(text) && (img == null || img.isEmpty())) {
            switchTab("doctor");
            toast("已打开设备体检");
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
            spinnerDisplayLabels.add("用电脑里的 AI");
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
                spinnerDisplayLabels.add(customIdx, "用电脑里的 AI");
            } else {
                spinnerModelItems.add(EXO_SPINNER_ITEM);
                spinnerDisplayLabels.add("用电脑里的 AI");
            }
        }
        updateTopConnectionPill();
    }

    private static String formatModelDisplayLabel(String rawModel) {
        if (rawModel == null) return "";
        if (EXO_SPINNER_ITEM.equals(rawModel)) return "用电脑里的 AI";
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
            startVoiceAfterRecordPerm = false;
            requestMicrophonePermission();
            return;
        }
        startChatVoiceCapture(false);
    }

    private void resetVoiceInputButtonUi() {
        runOnUiThread(() -> {
            updateVoiceSendButtonUi();
            if (etInput != null) {
                etInput.setHint(captureCurrentConnectionSnapshot().inputHintText);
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
                    updateVoiceSendButtonUi();
                    if (etInput != null) {
                        etInput.setHint(voiceHoldToTalkActive
                                ? (voiceHoldCancelPending ? "松手取消语音..." : "正在听你说，松开发送（上滑取消）...")
                                : "正在听你说，再点一下发送...");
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
                voiceHoldToTalkActive = false;
                voiceHoldCancelPending = false;
                consecutiveSilentVoiceTimeouts = 0;
                resetVoiceInputButtonUi();
                runOnUiThread(() -> CommandCoordinator.dispatchAsync(MainActivity.this, finalText, true));
            }

            @Override
            public void onRawAudioReadyForOnePass(byte[] wavBytes, String engineBadge) {
                voiceHoldToTalkActive = false;
                voiceHoldCancelPending = false;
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
                voiceHoldToTalkActive = false;
                voiceHoldCancelPending = false;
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
                voiceHoldToTalkActive = false;
                voiceHoldCancelPending = false;
                resetVoiceInputButtonUi();
                boolean isSilence = errorMsg != null && (errorMsg.contains("未检测到") || errorMsg.contains("未听清"));
                if (isSilence && activityVisible && !manualVoiceStop
                        && ConfigManager.isContinuousVoiceMode(MainActivity.this)) {
                    consecutiveSilentVoiceTimeouts++;
                    if (consecutiveSilentVoiceTimeouts < 2) {
                        runOnUiThread(() -> {
                            if (etInput != null) {
                                etInput.setHint("连续对话等待中，即将重新聆听...");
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
                            "连续语音已静默收起（连续 2 次未检测到说话）",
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
        showWirelessPairingStepWizard();
    }

    private void refreshWirelessPairWizardIfShowing() {
        if (wirelessPairWizardDialogRef == null || wirelessPairWizardRefreshAction == null) return;
        AlertDialog dlg = wirelessPairWizardDialogRef.get();
        if (dlg != null && dlg.isShowing()) {
            wirelessPairWizardRefreshAction.run();
        }
    }

    /**
     * 塞尔达式「3 关前置锁灰 + 分屏原地输码面板」后台副屏向导：
     * 1. 由 ConnectionStateEngine.Snapshot 实时驱动 3 关前置状态（Wi-Fi / 开发者选项 / 通知权限），仅对当前缺失的 1 关高亮唯一解锁按钮；
     * 2. 终点主按钮「前往无线调试并点出 6 位码」始终可见，3 关未齐前物理置灰不可点并标明「完成上面 3 关后自动点亮」；
     * 3. 3 关全绿点亮后点击触发 WirelessAdbPairer.launchSplitScreenPairing(this, false)，并原地把弹窗切入「同屏 6 位配对码直输态」，
     *    实时监听 NSD 端口发现，输满 6 位纯数字瞬间自动触发 pairWithCodeAsync 完成授信与副屏唤醒。
     */
    public void showWirelessPairingStepWizard() {
        if (isFinishing() || isDestroyed()) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            showThemedDialog(createThemedDialogBuilder()
                    .setTitle("当前系统版本不支持无线调试配对")
                    .setMessage("纯手机无线调试配对需要 Android 11 及以上系统。当前系统可在设置里的「设备状态体检」查看基础权限引导。")
                    .setPositiveButton("知道了", null));
            return;
        }
        if (wirelessPairWizardDialogRef != null) {
            AlertDialog prev = wirelessPairWizardDialogRef.get();
            if (prev != null && prev.isShowing()) {
                try { prev.dismiss(); } catch (Throwable ignored) {}
            }
        }

        final AlertDialog[] dlgRef = new AlertDialog[1];
        final boolean[] inDirectInputMode = {false};
        final WirelessAdbPairer.EndpointListener[] activeEndpointListener = {null};
        final TextView[] livePortBannerRef = {null};
        final int[] latestDetectedPort = {0};

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        final LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(20), dp(16), dp(20), dp(10));
        scroll.addView(container);

        final Runnable[] renderDirectInputRef = new Runnable[1];
        final Runnable renderStep = new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) return;
                if (inDirectInputMode[0]) {
                    // 已进入同屏输码态时，切回仅刷新端口状态条，不冲掉用户输入
                    WirelessAdbPairer.DiscoveredEndpoint ep = WirelessAdbPairer.getDiscoveredEndpoint();
                    if (ep != null && ep.port > 0) {
                        latestDetectedPort[0] = ep.port;
                    }
                    if (livePortBannerRef[0] != null) {
                        updateWirelessPairPortBanner(livePortBannerRef[0], ep);
                    }
                    return;
                }
                container.removeAllViews();

                ThemeManager t = theme != null ? theme : ThemeManager.load(MainActivity.this);
                int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
                int textSub = ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY);
                int textMuted = ThemeManager.parseColorSafe(t.textMuted, Color.GRAY);
                int greenText = ThemeManager.parseColorSafe(t.greenTextHex(), Color.DKGRAY);

                ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
                boolean wifiOk = snap.wifiConnected;
                boolean devOk = snap.devOptionsEnabled;
                boolean notifOk = snap.notifPermGranted;
                boolean allReady = snap.wirelessPairLaunchGate.isReady();
                int readyCount = snap.wirelessPairReadyStepsCount();

                TextView tvHeader = new TextView(MainActivity.this);
                tvHeader.setText("开启后台副屏向导");
                tvHeader.setTextColor(textPrimary);
                tvHeader.setTextSize(16f);
                tvHeader.setTypeface(null, Typeface.BOLD);
                container.addView(tvHeader);

                TextView tvSub = new TextView(MainActivity.this);
                tvSub.setText("完成 3 关前置后自动点亮下方启动按钮，切回来会自动刷新进度（" + readyCount + " / 3）。");
                tvSub.setTextColor(textSub);
                tvSub.setTextSize(12.2f);
                tvSub.setPadding(0, dp(4), 0, dp(10));
                container.addView(tvSub);

                // 清爽 3 关前置状态清单
                LinearLayout progressCard = makeCard(t.surface, t.border, 12);
                progressCard.setPadding(dp(12), dp(10), dp(12), dp(10));
                String[] stageTitles = {
                        "1. 连着任意 Wi-Fi",
                        "2. 已开开发者选项",
                        "3. 已允许通知权限"
                };
                boolean[] stageDone = {wifiOk, devOk, notifOk};
                ConnectionStateEngine.WirelessPairBlocker[] stageBlockers = {
                        ConnectionStateEngine.WirelessPairBlocker.WIFI,
                        ConnectionStateEngine.WirelessPairBlocker.DEV_OPTIONS,
                        ConnectionStateEngine.WirelessPairBlocker.NOTIFICATION
                };
                for (int i = 0; i < stageTitles.length; i++) {
                    boolean done = stageDone[i];
                    boolean active = (snap.wirelessPairBlocker == stageBlockers[i]);
                    TextView tvRow = new TextView(MainActivity.this);
                    String prefix = done ? "[已完成] " : (active ? "[进行中] " : "[未完成] ");
                    tvRow.setText(prefix + stageTitles[i]);
                    tvRow.setTextSize(12.8f);
                    if (done) {
                        tvRow.setTextColor(greenText);
                        tvRow.setTypeface(null, Typeface.BOLD);
                    } else if (active) {
                        tvRow.setTextColor(textPrimary);
                        tvRow.setTypeface(null, Typeface.BOLD);
                    } else {
                        tvRow.setTextColor(textMuted);
                    }
                    tvRow.setPadding(0, dp(4), 0, dp(4));
                    progressCard.addView(tvRow);
                }
                container.addView(progressCard);

                // 若还有缺失关，仅高亮展示当前唯一待解锁的那 1 关
                if (!allReady) {
                    LinearLayout stepCard = makeCard(t.bg, t.borderStrong, 14);
                    stepCard.setPadding(dp(14), dp(12), dp(14), dp(12));
                    LinearLayout.LayoutParams sclp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    sclp.topMargin = dp(10);
                    stepCard.setLayoutParams(sclp);

                    TextView tvStageTitle = new TextView(MainActivity.this);
                    tvStageTitle.setTextColor(textPrimary);
                    tvStageTitle.setTextSize(13.8f);
                    tvStageTitle.setTypeface(null, Typeface.BOLD);
                    stepCard.addView(tvStageTitle);

                    TextView tvStageDesc = new TextView(MainActivity.this);
                    tvStageDesc.setTextColor(textSub);
                    tvStageDesc.setTextSize(12.3f);
                    tvStageDesc.setLineSpacing(dp(2), 1.0f);
                    tvStageDesc.setPadding(0, dp(5), 0, dp(10));
                    stepCard.addView(tvStageDesc);

                    if (snap.wirelessPairBlocker == ConnectionStateEngine.WirelessPairBlocker.WIFI) {
                        tvStageTitle.setText("当前第 1 关：连着任意 Wi-Fi");
                        tvStageDesc.setText("系统无线调试必须连着任意 Wi-Fi（纯 4G/5G 流量下系统会灰显无线调试开关）。");
                        Button btnUnlock = makeActionBtn("去连 Wi-Fi", t.primaryBtnBg, t.primaryBtnFg);
                        applyBtnHeightSpec(btnUnlock, 40, 12, 7);
                        btnUnlock.setLayoutParams(new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                        btnUnlock.setOnClickListener(v -> WirelessAdbPairer.openWifiSettings(MainActivity.this));
                        stepCard.addView(btnUnlock);
                    } else if (snap.wirelessPairBlocker == ConnectionStateEngine.WirelessPairBlocker.DEV_OPTIONS) {
                        tvStageTitle.setText("当前第 2 关：开启开发者选项");
                        tvStageDesc.setText("进入「关于手机」连续点击「版本号」7 次，提示已进入开发者模式后再切回这里。");
                        Button btnUnlock = makeActionBtn("打开关于手机", t.primaryBtnBg, t.primaryBtnFg);
                        applyBtnHeightSpec(btnUnlock, 40, 12, 7);
                        btnUnlock.setLayoutParams(new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                        btnUnlock.setOnClickListener(v -> WirelessAdbPairer.openAboutPhoneSettings(MainActivity.this));
                        stepCard.addView(btnUnlock);
                    } else {
                        tvStageTitle.setText("当前第 3 关：允许通知权限");
                        tvStageDesc.setText("允许通知权限后，未分屏时看到 6 位码可直接点顶部弹出的通知横幅填码，不怕切屏丢码。");
                        Button btnUnlock = makeActionBtn("允许通知权限", t.primaryBtnBg, t.primaryBtnFg);
                        applyBtnHeightSpec(btnUnlock, 40, 12, 7);
                        btnUnlock.setLayoutParams(new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                        btnUnlock.setOnClickListener(v -> {
                            pendingAutoOpenWirelessPairAfterNotifPerm = true;
                            requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
                        });
                        stepCard.addView(btnUnlock);
                    }

                    Button btnRefresh = makeActionBtn("我已完成，刷新检查", t.surface, t.textPrimary);
                    applyBtnHeightSpec(btnRefresh, 36, 10, 6);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    rlp.topMargin = dp(7);
                    btnRefresh.setLayoutParams(rlp);
                    btnRefresh.setOnClickListener(v -> run());
                    stepCard.addView(btnRefresh);
                    container.addView(stepCard);
                }

                // 终点主操作区：始终可见，未完成 3 关前物理置灰锁禁，3 关全绿自动点亮
                LinearLayout launchCard = makeCard(
                        allReady ? t.bg : t.surface,
                        allReady ? t.borderStrong : t.border,
                        14);
                launchCard.setPadding(dp(14), dp(12), dp(14), dp(12));
                LinearLayout.LayoutParams lclp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                lclp.topMargin = dp(10);
                launchCard.setLayoutParams(lclp);

                Button btnLaunch = makeActionBtn("前往无线调试并点出 6 位码", t.primaryBtnBg, t.primaryBtnFg);
                applyBtnHeightSpec(btnLaunch, 44, 12, 8);
                btnLaunch.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                btnLaunch.setEnabled(allReady);
                btnLaunch.setAlpha(allReady ? 1.0f : 0.42f);
                if (allReady) {
                    btnLaunch.setOnClickListener(v -> {
                        OnboardingWizard.dismissActiveDialogQuietly();
                        WirelessAdbPairer.launchSplitScreenPairing(MainActivity.this, false);
                        inDirectInputMode[0] = true;
                        if (renderDirectInputRef[0] != null) {
                            renderDirectInputRef[0].run();
                        }
                    });
                }
                launchCard.addView(btnLaunch);

                TextView tvLaunchSub = new TextView(MainActivity.this);
                boolean largeOrSplit = WirelessAdbPairer.isInMultiWindowOrLargeScreen(MainActivity.this);
                tvLaunchSub.setText(allReady
                        ? WirelessAdbPairer.buildSplitPairingGuidanceText(largeOrSplit)
                        : "完成上面 3 关后自动点亮");
                tvLaunchSub.setTextColor(allReady ? greenText : textMuted);
                tvLaunchSub.setTextSize(11.8f);
                tvLaunchSub.setGravity(Gravity.CENTER);
                tvLaunchSub.setPadding(0, dp(7), 0, 0);
                launchCard.addView(tvLaunchSub);

                if (allReady) {
                    TextView btnOptionalHud = new TextView(MainActivity.this);
                    btnOptionalHud.setText("我已开设置页叠层，同时挂悬浮小卡");
                    btnOptionalHud.setTextColor(textMuted);
                    btnOptionalHud.setTextSize(11.5f);
                    btnOptionalHud.setGravity(Gravity.CENTER);
                    btnOptionalHud.setClickable(true);
                    btnOptionalHud.setPadding(dp(8), dp(9), dp(8), dp(2));
                    btnOptionalHud.setOnClickListener(v -> {
                        OnboardingWizard.dismissActiveDialogQuietly();
                        WirelessAdbPairer.launchSplitScreenPairing(MainActivity.this, true);
                        inDirectInputMode[0] = true;
                        if (renderDirectInputRef[0] != null) {
                            renderDirectInputRef[0].run();
                        }
                    });
                    launchCard.addView(btnOptionalHud);
                }
                container.addView(launchCard);
            }
        };

        renderDirectInputRef[0] = () -> {
            if (isFinishing() || isDestroyed()) return;
            container.removeAllViews();

            ThemeManager t = theme != null ? theme : ThemeManager.load(MainActivity.this);
            int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
            int textSub = ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY);
            int textMuted = ThemeManager.parseColorSafe(t.textMuted, Color.GRAY);
            int greenText = ThemeManager.parseColorSafe(t.greenTextHex(), Color.DKGRAY);
            int redText = ThemeManager.parseColorSafe(t.redTextHex(), Color.RED);

            TextView tvTitle = new TextView(MainActivity.this);
            tvTitle.setText("同屏输入 6 位无线调试配对码");
            tvTitle.setTextColor(textPrimary);
            tvTitle.setTextSize(15.5f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            container.addView(tvTitle);

            // 顶部实时 NSD 端口状态条
            final TextView tvPortStatus = new TextView(MainActivity.this);
            tvPortStatus.setTextSize(12.2f);
            tvPortStatus.setLineSpacing(dp(2), 1.0f);
            tvPortStatus.setPadding(dp(12), dp(10), dp(12), dp(10));
            LinearLayout.LayoutParams pslp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            pslp.topMargin = dp(10);
            tvPortStatus.setLayoutParams(pslp);
            livePortBannerRef[0] = tvPortStatus;
            updateWirelessPairPortBanner(tvPortStatus, WirelessAdbPairer.getDiscoveredEndpoint());
            container.addView(tvPortStatus);

            if (activeEndpointListener[0] == null) {
                activeEndpointListener[0] = ep -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (ep != null && ep.port > 0) {
                        latestDetectedPort[0] = ep.port;
                    }
                    if (livePortBannerRef[0] != null) {
                        updateWirelessPairPortBanner(livePortBannerRef[0], ep);
                    }
                };
                WirelessAdbPairer.addEndpointListener(activeEndpointListener[0]);
            }

            // 中间 6 位数字直输卡片
            LinearLayout inputCard = makeCard(t.surface, t.border, 14);
            inputCard.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout.LayoutParams iclp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            iclp.topMargin = dp(10);
            inputCard.setLayoutParams(iclp);

            TextView tvCodeLbl = new TextView(MainActivity.this);
            tvCodeLbl.setText("系统弹出 6 位配对码后直接填在这里（输满 6 位自动配对）");
            tvCodeLbl.setTextColor(textSub);
            tvCodeLbl.setTextSize(12f);
            tvCodeLbl.setPadding(0, 0, 0, dp(8));
            inputCard.addView(tvCodeLbl);

            final EditText etPairCode = makeStyledEdit("", "输入 6 位数字配对码", false);
            etPairCode.setInputType(InputType.TYPE_CLASS_NUMBER);
            etPairCode.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(6)});
            etPairCode.setGravity(Gravity.CENTER);
            etPairCode.setTextSize(22f);
            etPairCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
            inputCard.addView(etPairCode);

            // 可选手动端口输入（仅在 NSD 未扫到端口时自动展开）
            final EditText etManualPort = makeStyledEdit("", "5 位配对端口号（如 39123，自动发现时无需填写）", false);
            etManualPort.setInputType(InputType.TYPE_CLASS_NUMBER);
            etManualPort.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(5)});
            LinearLayout.LayoutParams mplp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            mplp.topMargin = dp(8);
            etManualPort.setLayoutParams(mplp);
            etManualPort.setVisibility(View.GONE);
            inputCard.addView(etManualPort);

            final TextView tvPairFeedback = new TextView(MainActivity.this);
            tvPairFeedback.setTextSize(12f);
            tvPairFeedback.setLineSpacing(dp(2), 1.0f);
            tvPairFeedback.setPadding(0, dp(8), 0, 0);
            tvPairFeedback.setVisibility(View.GONE);
            inputCard.addView(tvPairFeedback);

            final Button btnConfirmPair = makeActionBtn("确认配对", t.primaryBtnBg, t.primaryBtnFg);
            applyBtnHeightSpec(btnConfirmPair, 42, 12, 8);
            LinearLayout.LayoutParams cplp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            cplp.topMargin = dp(10);
            btnConfirmPair.setLayoutParams(cplp);
            btnConfirmPair.setEnabled(false);
            btnConfirmPair.setAlpha(0.42f);
            inputCard.addView(btnConfirmPair);

            final AtomicBoolean pairingInFlight = new AtomicBoolean(false);
            final String[] lastAutoTriedCode = {""};
            final Runnable triggerPair = () -> {
                String digits = etPairCode.getText().toString().replaceAll("[^0-9]", "");
                if (digits.length() != 6) return;
                if (!pairingInFlight.compareAndSet(false, true)) return;

                int explicitPort = 0;
                if (etManualPort.getVisibility() == View.VISIBLE) {
                    String rawP = etManualPort.getText().toString().replaceAll("[^0-9]", "");
                    if (!rawP.isEmpty()) {
                        try { explicitPort = Integer.parseInt(rawP); } catch (NumberFormatException ignored) {}
                    }
                }
                if (explicitPort <= 0 && latestDetectedPort[0] > 0) {
                    explicitPort = latestDetectedPort[0];
                }

                btnConfirmPair.setEnabled(false);
                btnConfirmPair.setAlpha(0.55f);
                btnConfirmPair.setText("配对与唤醒中…");
                tvPairFeedback.setText("正在核验 6 位配对码并唤醒后台副屏…");
                tvPairFeedback.setTextColor(textSub);
                tvPairFeedback.setVisibility(View.VISIBLE);

                WirelessAdbPairer.pairWithCodeAsync(getApplicationContext(), digits, explicitPort,
                        new WirelessAdbPairer.PairCallback() {
                            @Override
                            public void onProgress(String stageText) {
                                if (isFinishing() || isDestroyed()) return;
                                tvPairFeedback.setText(stageText);
                                tvPairFeedback.setTextColor(textSub);
                                tvPairFeedback.setVisibility(View.VISIBLE);
                            }

                            @Override
                            public void onSuccess(
                                    WirelessAdbPairer.PairResult pairResult,
                                    boolean hubAlive,
                                    int connectPort,
                                    String summary
                            ) {
                                pairingInFlight.set(false);
                                if (isFinishing() || isDestroyed()) return;
                                tvPairFeedback.setText(summary);
                                tvPairFeedback.setTextColor(greenText);
                                tvPairFeedback.setVisibility(View.VISIBLE);
                                btnConfirmPair.setText("配对完成 · 返回");
                                btnConfirmPair.setEnabled(true);
                                btnConfirmPair.setAlpha(1.0f);
                                btnConfirmPair.setOnClickListener(v -> {
                                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                                });
                                updateTopConnectionPill();
                                refreshDrawerData();
                                toast("后台副屏配对完成");
                            }

                            @Override
                            public void onFailure(String humanReason, boolean needManualPort) {
                                pairingInFlight.set(false);
                                lastAutoTriedCode[0] = "";
                                if (isFinishing() || isDestroyed()) return;
                                tvPairFeedback.setText(humanReason);
                                tvPairFeedback.setTextColor(redText);
                                tvPairFeedback.setVisibility(View.VISIBLE);
                                if (needManualPort) {
                                    etManualPort.setVisibility(View.VISIBLE);
                                }
                                btnConfirmPair.setText("确认配对");
                                String cur = etPairCode.getText().toString().replaceAll("[^0-9]", "");
                                boolean still6 = cur.length() == 6;
                                btnConfirmPair.setEnabled(still6);
                                btnConfirmPair.setAlpha(still6 ? 1.0f : 0.42f);
                            }
                        });
            };

            btnConfirmPair.setOnClickListener(v -> triggerPair.run());
            etPairCode.addTextChangedListener(new TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
                @Override
                public void afterTextChanged(Editable s) {
                    if (pairingInFlight.get()) return;
                    String digits = s != null ? s.toString().replaceAll("[^0-9]", "") : "";
                    boolean full6 = digits.length() == 6;
                    btnConfirmPair.setEnabled(full6);
                    btnConfirmPair.setAlpha(full6 ? 1.0f : 0.42f);
                    if (full6 && !digits.equals(lastAutoTriedCode[0])) {
                        lastAutoTriedCode[0] = digits;
                        triggerPair.run();
                    }
                }
            });
            container.addView(inputCard);

            // 底部轻量操作：重新打开无线调试页 + 可选叠加悬浮小卡
            LinearLayout footerUtilRow = new LinearLayout(MainActivity.this);
            footerUtilRow.setOrientation(LinearLayout.HORIZONTAL);
            footerUtilRow.setBaselineAligned(false);
            footerUtilRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams fulp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            fulp.topMargin = dp(10);
            footerUtilRow.setLayoutParams(fulp);
            addFlexBtn(footerUtilRow, "重新打开无线调试", t.surface, t.textPrimary,
                    v -> WirelessAdbPairer.launchSplitScreenPairing(MainActivity.this, false));
            addFlexBtn(footerUtilRow, "手动填端口", t.surface, t.textSecondary,
                    v -> etManualPort.setVisibility(View.VISIBLE));
            container.addView(footerUtilRow);

            TextView btnOptionalHud = new TextView(MainActivity.this);
            btnOptionalHud.setText("我已开设置页叠层，同时挂悬浮小卡");
            btnOptionalHud.setTextColor(textMuted);
            btnOptionalHud.setTextSize(11.5f);
            btnOptionalHud.setGravity(Gravity.CENTER);
            btnOptionalHud.setClickable(true);
            btnOptionalHud.setPadding(dp(8), dp(10), dp(8), dp(2));
            btnOptionalHud.setOnClickListener(v ->
                    WirelessAdbPairer.launchSplitScreenPairing(MainActivity.this, true));
            container.addView(btnOptionalHud);
        };

        renderStep.run();
        wirelessPairWizardRefreshAction = renderStep;
        AlertDialog dlg = createThemedDialogBuilder()
                .setView(scroll)
                .setNegativeButton("稍后再说", null)
                .create();
        dlgRef[0] = dlg;
        wirelessPairWizardDialogRef = new java.lang.ref.WeakReference<>(dlg);
        dlg.setOnDismissListener(d -> {
            if (activeEndpointListener[0] != null) {
                WirelessAdbPairer.removeEndpointListener(activeEndpointListener[0]);
                activeEndpointListener[0] = null;
            }
            livePortBannerRef[0] = null;
            if (wirelessPairWizardDialogRef != null && wirelessPairWizardDialogRef.get() == dlg) {
                wirelessPairWizardDialogRef = null;
                wirelessPairWizardRefreshAction = null;
            }
        });
        dlg.show();
        styleRoundedDialog(dlg);
    }

    private void updateWirelessPairPortBanner(TextView tvPortStatus, WirelessAdbPairer.DiscoveredEndpoint ep) {
        if (tvPortStatus == null) return;
        ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setCornerRadius(dp(10));
        if (ep != null && ep.port > 0) {
            bg.setColor(ThemeManager.parseColorSafe(t.greenSoftHex(), Color.LTGRAY));
            bg.setStroke(Math.max(1, dp(1)), ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN));
            tvPortStatus.setBackground(bg);
            tvPortStatus.setTextColor(ThemeManager.parseColorSafe(t.greenTextHex(), Color.DKGRAY));
            tvPortStatus.setTypeface(null, Typeface.BOLD);
            tvPortStatus.setText("已发现配对端口 " + ep.port + "，直接输入下方 6 位数字");
        } else {
            bg.setColor(ThemeManager.parseColorSafe(t.surface, Color.LTGRAY));
            bg.setStroke(Math.max(1, dp(1)), ThemeManager.parseColorSafe(t.border, Color.GRAY));
            tvPortStatus.setBackground(bg);
            tvPortStatus.setTextColor(ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY));
            tvPortStatus.setTypeface(null, Typeface.NORMAL);
            tvPortStatus.setText("系统点出 6 位码后会自动识别端口；未分屏时直接点顶部弹出的通知横幅填码");
        }
    }

    private void openAttachmentMenu() {
        List<String> labels = new ArrayList<>();
        labels.add("现场拍照发给助理");
        labels.add("从相册选择图片");
        labels.add("抓取当前画面");
        labels.add("检查页面显示有没有遮挡");
        labels.add("让电脑深度思考回答");
        if (pendingImageJpegB64 != null) {
            labels.add("清除已附加的图片");
        }
        String[] menuArr = labels.toArray(new String[0]);
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("更多操作")
                .setAdapter(createThemedListAdapter(menuArr), (d, which) -> {
                    if (which == 0) {
                        launchCameraCapture(CAMERA_MODE_CHAT);
                    } else if (which == 1) {
                        pendingSandboxUploadAfterPick = false;
                        Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                        pick.setType("image/*");
                        pick.addCategory(Intent.CATEGORY_OPENABLE);
                        startActivityForResult(Intent.createChooser(pick, "选择图片"), REQ_PICK_IMAGE);
                    } else if (which == 2) {
                        Toast.makeText(getApplicationContext(), "正在抓取并压缩画面...", Toast.LENGTH_SHORT).show();
                        new Thread(() -> {
                            Bitmap bmp = VisionGateway.captureAppOrDeviceScreen(getApplicationContext(), MainActivity.this);
                            VisionGateway.ImagePayload payload = VisionGateway.compressImageToJpegBase64(
                                    getApplicationContext(), null, bmp);
                            runOnUiThread(() -> {
                                if (payload != null) {
                                    pendingImageJpegB64 = payload.base64;
                                    updateVoiceSendButtonUi();
                                    addSystemNote("已附带截屏（" + payload.width + "x" + payload.height
                                            + ", " + Math.max(1, payload.byteLen / 1024) + "KB），输入说明后发送即可。");
                                } else {
                                    Toast.makeText(getApplicationContext(), "抓屏失败，请改从相册选图", Toast.LENGTH_SHORT).show();
                                }
                            });
                        }).start();
                    } else if (which == 3) {
                        runUiLayoutSelfCheck();
                    } else if (which == 4) {
                        String cur = etInput != null ? etInput.getText().toString().trim() : "";
                        if (etInput != null) etInput.setText("");
                        switchTab("chat");
                        CommandCoordinator.dispatchEscalatedToMainBrainAsync(this, cur);
                    } else if (which == 5) {
                        pendingImageJpegB64 = null;
                        updateVoiceSendButtonUi();
                        Toast.makeText(getApplicationContext(), "已取消图片附件", Toast.LENGTH_SHORT).show();
                    }
                })
                .setNegativeButton("取消", null));
    }

    private void runUiLayoutSelfCheck() {
        final String initialTab = activeTab;
        suppressNextPanelDropAnim = true;
        Toast.makeText(getApplicationContext(), "正在检查页面显示...", Toast.LENGTH_SHORT).show();
        UiLayoutInspector.inspectAllTabsSummary(
                MainActivity.this,
                TABS,
                initialTab,
                tabId -> switchTab(tabId),
                () -> {
                    suppressNextPanelDropAnim = false;
                    switchTab("chat");
                },
                (humanSummary, reports) -> {
                    suppressNextPanelDropAnim = false;
                    addBubble("页面显示自检", humanSummary, false);
                });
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
                            promptNoteAndSendToExo(payload.base64, "手机相册照片");
                        } else {
                            Toast.makeText(getApplicationContext(), "图片读取失败", Toast.LENGTH_SHORT).show();
                        }
                    });
                    return;
                }
                runOnUiThread(() -> {
                    if (payload != null) {
                        pendingImageJpegB64 = payload.base64;
                        updateVoiceSendButtonUi();
                        addSystemNote("已附加图片（" + payload.width + "x" + payload.height
                                + ", " + Math.max(1, payload.byteLen / 1024) + "KB），输入说明后点发送即可。");
                    } else {
                        Toast.makeText(getApplicationContext(), "图片读取失败", Toast.LENGTH_SHORT).show();
                    }
                });
            }).start();
        } else if (requestCode == REQ_PICK_IMAGE) {
            pendingSandboxUploadAfterPick = false;
        } else if (requestCode == REQ_PICK_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            handlePickedFileForShareOrSend(data.getData());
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
                        updateVoiceSendButtonUi();
                        addSystemNote("已拍照并附加图片（" + finalPayload.width + "x" + finalPayload.height
                                + ", " + Math.max(1, finalPayload.byteLen / 1024) + "KB），输入说明后点发送即可。");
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
            updateVoiceSendButtonUi();
            if (granted) {
                Toast.makeText(getApplicationContext(), "语音已开启，现在可以按住说话了", Toast.LENGTH_SHORT).show();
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
                if (wirelessPairWizardDialogRef != null && wirelessPairWizardDialogRef.get() != null
                        && wirelessPairWizardDialogRef.get().isShowing()) {
                    refreshWirelessPairWizardIfShowing();
                } else if (shouldContinue) {
                    showWirelessPairingStepWizard();
                }
            } else {
                toastLong("需要通知权限才能在顶部自动弹出配对横幅并直接输入 6 位配对码");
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

    static String resolveCompactProviderChipLabel(String tplId, String fallbackLabel) {
        if ("gemini".equals(tplId)) return "Gemini";
        if ("doubao".equals(tplId)) return "豆包";
        if ("deepseek".equals(tplId)) return "DeepSeek";
        if ("siliconflow".equals(tplId)) return "硅基流动";
        if ("qwen".equals(tplId)) return "通义千问";
        if ("openrouter".equals(tplId)) return "OpenRouter";
        if ("custom".equals(tplId)) return "自定义";
        return fallbackLabel != null ? fallbackLabel : "";
    }

    /**
     * 按模型密钥前缀自动识别厂商 ID：
     * - AIza... -> gemini
     * - sk-or-... -> openrouter
     * - sk-... -> deepseek
     */
    public static String detectProviderIdFromApiKey(String key) {
        return detectProviderIdFromApiKey(key, "");
    }

    /**
     * 按模型密钥前缀自动识别厂商 ID（带当前已选厂商保护，避免误改同类 OpenAI 兼容厂商）：
     * - AIza... 强特征 -> gemini
     * - sk-or-... 强特征 -> openrouter
     * - sk-... -> 若当前在 gemini 或未选，自动切到 deepseek；若当前已是同类 OpenAI 兼容厂商，保持不变返回 ""。
     */
    public static String detectProviderIdFromApiKey(String key, String currentProviderId) {
        if (key == null) return "";
        String k = key.trim();
        if (k.length() < 6) return "";
        if (k.startsWith("AIza")) {
            return "gemini";
        }
        String low = k.toLowerCase(Locale.ROOT);
        if (low.startsWith("sk-or-")) {
            return "openrouter";
        }
        if (low.startsWith("sk-")) {
            String cur = currentProviderId != null ? currentProviderId.trim().toLowerCase(Locale.ROOT) : "";
            if ("deepseek".equals(cur)
                    || "siliconflow".equals(cur)
                    || "qwen".equals(cur)
                    || "doubao".equals(cur)
                    || "openrouter".equals(cur)
                    || "custom".equals(cur)) {
                return "";
            }
            return "deepseek";
        }
        return "";
    }

    /**
     * 校验剪贴板文本是否为合法 ShellMind 脱敏配置备份 JSON（拒绝普通聊天文字、网址、空串与无关 JSON）。
     */
    public static boolean isValidBackupClipboardText(String clip) {
        if (clip == null) return false;
        String trimmed = clip.trim();
        if (trimmed.length() < 12 || !trimmed.startsWith("{") || !trimmed.endsWith("}")) {
            return false;
        }
        try {
            JSONObject obj = new JSONObject(trimmed);
            String schema = obj.optString("schema", "").trim().toLowerCase(Locale.ROOT);
            if (schema.startsWith("shellmind-config-")) {
                return true;
            }
            boolean hasProfile = !obj.optString("active_profile", "").trim().isEmpty();
            boolean hasPartsOrTheme = obj.optJSONObject("parts") != null || obj.optJSONObject("theme") != null;
            return hasProfile && hasPartsOrTheme;
        } catch (Throwable ignored) {
            return false;
        }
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
            if (offlineDemoController.isActive()) {
                exitOfflineDemoMode();
            }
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
            String badge = MonoIcons.stripColorEmoji(result.badge != null ? result.badge : "");
            String body = MonoIcons.stripColorEmoji(result.summary != null ? result.summary : "");
            if (badge.contains("体检")) {
                body = sanitizeDoctorJargon(body)
                        + "\n\n也可从左侧滑开抽屉，点底部「设置」→ 展开「进阶选项」→「设备状态体检」查看并开启权限。";
            }
            if (!badge.isEmpty() && body.startsWith(badge)) {
                addBubble("随身助理", body, false);
            } else {
                addBubble("本地秒执行", "**" + badge + "**\n" + body, false);
            }
            if (badge.contains("备忘") || badge.contains("暂存") || badge.contains("速记")
                    || body.contains("临时备忘") || body.contains("随手暂存")) {
                addInlineGentlePillAction("去抽屉看看刚记下的", v -> {
                    if (isDualPaneActive()) {
                        refreshDrawerData();
                        toast("已在左侧「临时备忘」列出刚记下的条目");
                    } else {
                        openMobileDrawer();
                    }
                });
            } else if (badge.contains("离线整理") || badge.contains("整理")) {
                addInlineGentlePillAction("连电脑或配模型解锁更多能力", v -> showPairConnectDialog());
            }
            refreshDrawerData();
            renderAssembledDeck(Collections.emptySet());
            syncSessionBarFromDiskQuietly();
        });
    }

    private void addInlineGentlePillAction(String label, View.OnClickListener listener) {
        if (layoutMessages == null || theme == null) return;
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wlp.setMargins(dp(2), 0, dp(2), dp(10));
        wrap.setLayoutParams(wlp);

        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setBaselineAligned(false);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(dp(12), dp(7), dp(12), dp(7));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY));
        bg.setStroke(Math.max(1, dp(1)), ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY));
        bg.setCornerRadius(dp(99));
        pill.setBackground(bg);

        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tv.setTextSize(12.2f);
        tv.setTypeface(null, Typeface.BOLD);
        pill.addView(tv);

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CHEVRON_RIGHT, 13,
                ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY)));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.setMarginStart(dp(4));
        pill.addView(iv, ilp);

        pill.setOnClickListener(listener);
        wrap.addView(pill, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        layoutMessages.addView(wrap);
        scrollToBottom();
    }

    @Override
    public void onNeedAiSetupPrompt(final String userText, final String shortMsg) {
        runOnUiThread(() -> {
            activePendingStatusView = null;
            if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            addNeedAiSetupCard(shortMsg);
            syncSessionBarFromDiskQuietly();
        });
    }

    private void addNeedAiSetupCard(String shortMsg) {
        if (layoutMessages == null || theme == null) return;
        LinearLayout card = makeCard(theme.surface, theme.border, 16);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        String cleanMsg = MonoIcons.stripColorEmoji(shortMsg != null && !shortMsg.trim().isEmpty()
                ? shortMsg.trim()
                : CommandCoordinator.buildUnconfiguredFallbackWarn(ConfigManager.getExoRouteMode(this)));
        TextView tvBody = new TextView(this);
        tvBody.setText(cleanMsg);
        tvBody.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvBody.setTextSize(13.2f * theme.fontScale);
        tvBody.setLineSpacing(dp(2), 1.0f);
        tvBody.setPadding(0, 0, 0, dp(10));
        card.addView(tvBody);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setBaselineAligned(false);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        addFlexBtn(btnRow, "连接电脑 / 远程页", theme.primaryBtnBg, theme.primaryBtnFg,
                v -> showPairConnectDialog());
        addFlexBtn(btnRow, "填手机模型密钥", theme.bg, theme.textPrimary,
                v -> showModelAndApiDialog());
        card.addView(btnRow);

        layoutMessages.addView(card);
        scrollToBottom();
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
        onAssistantMessageWithMemoryRefs(markdown, modelTag, Collections.emptyList());
    }

    @Override
    public void onAssistantMessageWithMemoryRefs(
            final String markdown, final String modelTag, final List<ExoRemoteClient.MemoryRef> memoryRefs) {
        runOnUiThread(() -> {
            activePendingStatusView = null;
            if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            addBubble("ShellMind · " + modelTag, markdown, false, true, memoryRefs);
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onEngineChannelUsed(final String channelUsed, final boolean encrypted) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            applyEngineChannelSuccess(channelUsed);
        });
    }

    @Override
    public void onRemoteChannelHandoff(
            final String message, final String url, final String channelLabel, final String userPrompt) {
        runOnUiThread(() -> {
            activePendingStatusView = null;
            if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            addRemoteChannelHandoffBubble(message, url, channelLabel, userPrompt);
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onDesktopProgressUpdate(
            String requestId, String stepText, boolean backgroundAppActive, String appName) {
        runOnUiThread(() -> {
            String cleanStep = MonoIcons.stripColorEmoji(stepText != null ? stepText.trim() : "");
            String cleanApp = MonoIcons.stripColorEmoji(appName != null ? appName.trim() : "");
            if (bgProgressBanner != null && tvBgProgressPill != null) {
                if (backgroundAppActive || !cleanStep.isEmpty()) {
                    bgTaskPaused = false;
                    String label;
                    if (!cleanApp.isEmpty()) {
                        label = "正在帮你查看 " + cleanApp;
                    } else if (!cleanStep.isEmpty()) {
                        label = cleanStep.length() > 26 ? cleanStep.substring(0, 26) + "..." : cleanStep;
                    } else {
                        label = "正在后台为你处理";
                    }
                    tvBgProgressPill.setText(label);
                    if (tvBgPeekDetail != null) {
                        tvBgPeekDetail.setText(!cleanStep.isEmpty()
                                ? cleanStep
                                : "后台正在静默查看页面，不需要切换当前屏幕，完成后会立刻汇总给你。");
                    }
                    if (tvBgStopLink != null) {
                        tvBgStopLink.setText("停下");
                        tvBgStopLink.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
                    }
                    if (bgProgressDot != null) {
                        GradientDrawable d = new GradientDrawable();
                        d.setShape(GradientDrawable.OVAL);
                        d.setColor(ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN));
                        bgProgressDot.setBackground(d);
                    }
                    bgProgressBanner.setVisibility(View.VISIBLE);
                } else {
                    bgProgressBanner.setVisibility(View.GONE);
                    if (bgPeekPanel != null) bgPeekPanel.setVisibility(View.GONE);
                }
            }
        });
    }

    @Override
    public void onEngineProgressState(
            final boolean active, final String actorLabel, final String summary, final String detail) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (active) {
                String cleanSummary = MonoIcons.stripColorEmoji(summary != null ? summary.trim() : "");
                if (cleanSummary.isEmpty()) {
                    String cleanActor = MonoIcons.stripColorEmoji(actorLabel != null ? actorLabel.trim() : "");
                    cleanSummary = !cleanActor.isEmpty() ? ("正在由 " + cleanActor + " 处理") : "正在处理中";
                }
                showCompactProgressBar(cleanSummary, detail);
            } else {
                hideCompactProgressBar();
            }
        });
    }

    @Override
    public void onEngineQuestionsReceived(final List<ExoRemoteClient.EngineQuestion> questions) {
        if (questions == null || questions.isEmpty()) return;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            mergeAndRenderEngineQuestions(questions);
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

        LinearLayout card = makeCard(theme.surface, ThemeManager.SEMANTIC_RED, 16);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(dp(14), dp(6), dp(14), dp(2));
        card.setLayoutParams(clp);

        TextView tvTitle = new TextView(this);
        String riskTag = !req.riskLevel.isEmpty() ? (" [" + req.riskLevel + "]") : "";
        tvTitle.setText("电脑端请求安全确认" + riskTag);
        tvTitle.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
        tvTitle.setTextSize(13f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        card.addView(tvTitle);

        if (!req.stepReached.isEmpty()) {
            TextView tvStep = new TextView(this);
            tvStep.setText("执行到：" + req.stepReached);
            tvStep.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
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
        tvSummary.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvSummary.setTextSize(12.2f);
        tvSummary.setPadding(0, dp(4), 0, dp(9));
        card.addView(tvSummary);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setBaselineAligned(false);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        btnRow.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        final Button btnApprove = makeActionBtn("允许本次执行", theme.primaryBtnBg, theme.primaryBtnFg);
        btnApprove.setTextSize(12f);
        applyBtnHeightSpec(btnApprove, 36, 10, 6);
        LinearLayout.LayoutParams lpA = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        lpA.setMarginEnd(dp(8));
        btnApprove.setLayoutParams(lpA);

        final Button btnReject = makeActionBtn("拒绝并拦截", theme.redSoftHex(), theme.redTextHex());
        btnReject.setTextSize(12f);
        applyBtnHeightSpec(btnReject, 36, 10, 6);
        btnReject.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));

        final String effectivePrompt = !req.originalPrompt.isEmpty() ? req.originalPrompt : lastTrackedUserPrompt;
        btnApprove.setOnClickListener(v -> {
            btnApprove.setEnabled(false);
            btnReject.setEnabled(false);
            btnApprove.setText("批准中...");
            ExoRemoteClient.approveRemoteActionAsync(MainActivity.this, req.approvalId, true, (resp, expired) ->
                    runOnUiThread(() -> {
                        if (expired) {
                            if (!effectivePrompt.isEmpty()) {
                                addSystemNote("原审批单已超时，正在自动携带一次性授权重新提交任务...");
                                CommandCoordinator.dispatchRecoveryToExoAsync(
                                        MainActivity.this, effectivePrompt, "审批超时自动续跑",
                                        false, false, true, false);
                            } else {
                                addSystemNote("该审批单已超时失效，已自动清理。");
                            }
                        } else if (resp != null && resp.optBoolean("ok", false)) {
                            addSystemNote("已允许电脑本次执行，电脑端继续处理中...");
                        } else {
                            String err = resp != null ? resp.optString("error", "审批请求未送达") : "审批请求未送达";
                            btnApprove.setEnabled(true);
                            btnReject.setEnabled(true);
                            btnApprove.setText("允许本次执行");
                            Toast.makeText(getApplicationContext(), "审批失败：" + err, Toast.LENGTH_LONG).show();
                        }
                    }));
        });

        btnReject.setOnClickListener(v -> {
            btnApprove.setEnabled(false);
            btnReject.setEnabled(false);
            btnReject.setText("拦截中...");
            ExoRemoteClient.approveRemoteActionAsync(MainActivity.this, req.approvalId, false, (resp, expired) ->
                    runOnUiThread(() -> {
                        if (expired) {
                            addSystemNote("该审批单已超时，已自动清理。");
                        } else if (resp != null && resp.optBoolean("ok", false)) {
                            addSystemNote("已拒绝并拦截电脑本次敏感操作。");
                        } else {
                            String err = resp != null ? resp.optString("error", "拒绝请求未送达") : "拒绝请求未送达";
                            btnApprove.setEnabled(true);
                            btnReject.setEnabled(true);
                            btnReject.setText("拒绝并拦截");
                            Toast.makeText(getApplicationContext(), "操作失败：" + err, Toast.LENGTH_LONG).show();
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
            if (!approved && detail != null
                    && (detail.contains("后台副屏尚未激活") || detail.contains("no_active_bg_display")
                    || detail.contains("后台自动查看暂未就绪"))) {
                addBgPermissionGuideCard(lastTrackedUserPrompt);
            }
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
            renderAssembledDeck(Collections.emptySet());
            refreshDrawerData();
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
            updateVoiceSendButtonUi();
            if (isBusy) {
                if (!compactProgressActive) {
                    showCompactProgressBar("正在思考处理", "正在为你规划与整理回答");
                }
            } else {
                activePendingStatusView = null;
                hideCompactProgressBar();
                if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
                if (bgPeekPanel != null) bgPeekPanel.setVisibility(View.GONE);
            }
            syncSessionBarFromDiskQuietly();
            refreshDrawerData();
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
            LinearLayout card = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
            card.addView(makeSectionHeader("" + title + "（仅存本机 · 密钥绝不上云）"));

            if (reason != null && !reason.trim().isEmpty()) {
                TextView tvReason = new TextView(this);
                tvReason.setText(reason.trim());
                tvReason.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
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
                Button cb = makeActionBtn(tpl[1], theme.bg, theme.textPrimary);
                cb.setSingleLine(true);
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
            Button btnFetch = makeActionBtn("拉取", theme.bg, theme.textPrimary);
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
            Button btnPaste = makeActionBtn("粘贴", theme.bg, theme.textPrimary);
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
                            showThemedDialog(createThemedDialogBuilder()
                                    .setTitle("选择模型")
                                    .setAdapter(createThemedListAdapter(arr), (d2, i) -> etModel.setText(arr[i]))
                                    .setNegativeButton("取消", null));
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
            Button btnSave = makeActionBtn("本地测通并保存", theme.primaryBtnBg, theme.primaryBtnFg);
            Button btnCancel = makeActionBtn("暂不配置", theme.bg, theme.textSecondary);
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
                    boolean probeOk = false;
                    try {
                        String proto = ModelProfileManager.inferProtocol(u, "");
                        ModelProfileManager.saveCredentialsAndEndpoint(
                                getApplicationContext(), targetSlot, selLabel[0], u, proto, m, k);
                        JSONObject rep = ModelProfileManager.probeCapabilities(getApplicationContext(), targetSlot);
                        probeOk = rep != null && rep.optBoolean("reachable", true) && !rep.has("error");
                        resultHolder[0] = rep.toString();
                    } catch (Throwable t) {
                        resultHolder[0] = "{\"error\":\"测通异常\"}";
                    } finally {
                        final boolean triggerWelcome = probeOk && "primary".equals(targetSlot);
                        runOnUiThread(() -> {
                            if (!isFinishing() && !isDestroyed()) {
                                refreshModelSpinner();
                                updateTopConnectionPill();
                                layoutMessages.removeView(card);
                                addSystemNote("已在本地完成「" + selLabel[0] + " / " + m + "」配置与测通（密钥未上传云端）。");
                                if (triggerWelcome) {
                                    maybeTriggerFirstAiConsultantGreeting();
                                }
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
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int inputBgColor = ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        if (rootContainer != null) rootContainer.setBackgroundColor(bgColor);
        if (chatPane != null) chatPane.setBackgroundColor(bgColor);
        if (topBar != null) topBar.setBackgroundColor(bgColor);
        if (composerWrap != null) composerWrap.setBackgroundColor(bgColor);
        if (tabletDrawerHost != null) tabletDrawerHost.setBackgroundColor(surfaceColor);
        if (mobileDrawerHost != null) mobileDrawerHost.setBackgroundColor(surfaceColor);
        if (tabletPreviewPane != null) tabletPreviewPane.setBackgroundColor(surfaceColor);
        if (previewHeader != null) previewHeader.setBackgroundColor(bgColor);
        if (drawerScrim != null) drawerScrim.setBackgroundColor(ThemeManager.parseColorSafe(theme.scrimHex(), 0x52000000));

        if (tabletDrawerDivider != null) tabletDrawerDivider.setBackgroundColor(borderColor);
        if (topBarDivider != null) topBarDivider.setBackgroundColor(borderColor);
        if (composerDivider != null) composerDivider.setBackgroundColor(borderColor);
        if (splitDivider != null) splitDivider.setBackgroundColor(borderColor);
        if (previewHeaderDivider != null) previewHeaderDivider.setBackgroundColor(borderColor);

        if (btnDrawerToggle != null) {
            btnDrawerToggle.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.MENU, 20, textPrimary));
        }
        if (btnNewSession != null) {
            btnNewSession.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.NEW_CHAT, 19, textPrimary));
        }
        if (btnPreviewToggle != null) {
            btnPreviewToggle.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.SPLIT_PANE, 19, textSub));
        }
        if (ivPreviewHeadIcon != null) {
            ivPreviewHeadIcon.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.DOC, 16, textPrimary));
        }
        if (tvPreviewTitle != null) tvPreviewTitle.setTextColor(textPrimary);
        if (btnClosePreview != null) {
            btnClosePreview.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CLOSE, 16, textSub));
        }

        if (btnPlus != null) {
            GradientDrawable plusBg = new GradientDrawable();
            plusBg.setShape(GradientDrawable.OVAL);
            plusBg.setColor(surfaceColor);
            plusBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
            btnPlus.setBackground(plusBg);
            btnPlus.setImageDrawable(MonoIcons.create(this,
                    plusSheetOpen ? MonoIcons.Icon.CLOSE : MonoIcons.Icon.PLUS, 18, textPrimary));
        }

        if (etInput != null) {
            GradientDrawable inBg = new GradientDrawable();
            inBg.setColor(inputBgColor);
            inBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
            inBg.setCornerRadius(dp(20));
            etInput.setBackground(inBg);
            etInput.setTextColor(textPrimary);
            etInput.setHintTextColor(textMuted);
        }

        applySystemBarAppearance();
        Window win = getWindow();
        if (win != null && win.getDecorView() != null) {
            win.getDecorView().post(this::applySystemBarAppearance);
        }

        updateTopConnectionPill();
        updateVoiceSendButtonUi();
        styleOverlayBanners();
        buildPlusSheet();
        buildDrawerContent();
        if (isDualPaneActive()) {
            mountDrawerIntoHost(tabletDrawerHost);
        } else {
            mountDrawerIntoHost(mobileDrawerHost);
        }
        refreshDrawerData();
        renderAssembledDeck(Collections.emptySet());
        if (activeShareCardTitle != null && shareIntakeContainer != null
                && shareIntakeContainer.getVisibility() == View.VISIBLE) {
            renderShareIntakeCard(
                    activeShareCardTitle,
                    activeShareCardPreview != null ? activeShareCardPreview : "",
                    activeShareCardFullText,
                    activeShareCardImageB64);
        }
        renderActiveHarnessTimeline();
        if (rightPreviewOpen) {
            renderRightPreviewContent();
        }
    }

    private void applySystemBarAppearance() {
        Window win = getWindow();
        if (win == null || theme == null) return;
        int bgColor = ThemeManager.parseColorSafe(
                theme.bg, theme.isDark ? Color.parseColor(ThemeManager.DARK_BG) : Color.WHITE);
        win.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
        win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        win.setStatusBarColor(bgColor);
        win.setNavigationBarColor(bgColor);
        View decor = win.getDecorView();
        if (decor == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.view.WindowInsetsController controller = win.getInsetsController();
            if (controller != null) {
                int lightMask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(theme.isDark ? 0 : lightMask, lightMask);
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            int flags = decor.getSystemUiVisibility();
            if (!theme.isDark) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            } else {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    private AlertDialog.Builder createThemedDialogBuilder() {
        ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        int resId = t.isDark
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
        return new AlertDialog.Builder(this, resId);
    }

    private AlertDialog showThemedDialog(AlertDialog.Builder builder) {
        AlertDialog dlg = builder.create();
        dlg.show();
        styleRoundedDialog(dlg);
        return dlg;
    }

    private ArrayAdapter<String> createThemedListAdapter(String[] items) {
        final ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        final int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
        return new ArrayAdapter<String>(this, android.R.layout.simple_list_item_1, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (convertView instanceof TextView)
                        ? (TextView) convertView
                        : new TextView(MainActivity.this);
                tv.setText(getItem(position));
                tv.setTextColor(textPrimary);
                tv.setTextSize(14f);
                tv.setBackgroundColor(Color.TRANSPARENT);
                tv.setPadding(dp(20), dp(12), dp(20), dp(12));
                return tv;
            }
        };
    }

    private ArrayAdapter<String> createThemedSingleChoiceAdapter(String[] items) {
        final ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        final int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
        return new ArrayAdapter<String>(this, android.R.layout.simple_list_item_single_choice, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                View v = super.getView(position, convertView, parent);
                v.setBackgroundColor(Color.TRANSPARENT);
                if (v instanceof CheckedTextView) {
                    CheckedTextView ctv = (CheckedTextView) v;
                    ctv.setTextColor(textPrimary);
                    ctv.setTextSize(14f);
                    ctv.setPadding(dp(18), dp(10), dp(18), dp(10));
                    ctv.setCheckMarkTintList(ColorStateList.valueOf(textPrimary));
                } else if (v instanceof TextView) {
                    ((TextView) v).setTextColor(textPrimary);
                }
                return v;
            }
        };
    }

    private void styleSwitch(Switch sw) {
        if (sw == null) return;
        ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            int[][] states = new int[][]{
                    new int[]{android.R.attr.state_checked},
                    new int[]{}
            };
            int[] thumbColors = t.isDark
                    ? new int[]{Color.parseColor("#FFFFFF"), Color.parseColor("#6B7280")}
                    : new int[]{Color.parseColor("#111214"), Color.parseColor("#FFFFFF")};
            int[] trackColors = t.isDark
                    ? new int[]{Color.parseColor("#6B7280"), Color.parseColor("#262A32")}
                    : new int[]{Color.parseColor("#9CA3AF"), Color.parseColor("#D1D5DB")};
            sw.setThumbTintList(new ColorStateList(states, thumbColors));
            sw.setTrackTintList(new ColorStateList(states, trackColors));
        }
    }

    private void styleThemedSpinner(Spinner spinner, String[] items) {
        if (spinner == null || items == null) return;
        final ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        final int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
        final int surfaceColor = ThemeManager.parseColorSafe(t.surface, Color.WHITE);
        final int inputBgColor = ThemeManager.parseColorSafe(t.inputBg, Color.LTGRAY);
        final int borderColor = ThemeManager.parseColorSafe(t.border, Color.GRAY);
        final int borderStrong = ThemeManager.parseColorSafe(t.borderStrong, Color.GRAY);

        ArrayAdapter<String> adapter = new ArrayAdapter<String>(this, android.R.layout.simple_spinner_item, items) {
            @Override
            public View getView(int position, View convertView, ViewGroup parent) {
                TextView tv = (convertView instanceof TextView)
                        ? (TextView) convertView
                        : new TextView(MainActivity.this);
                tv.setText(getItem(position));
                tv.setTextColor(textPrimary);
                tv.setTextSize(13f);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setMinHeight(dp(40));
                tv.setPadding(dp(12), dp(8), dp(32), dp(8));
                tv.setBackgroundColor(Color.TRANSPARENT);
                return tv;
            }

            @Override
            public View getDropDownView(int position, View convertView, ViewGroup parent) {
                TextView tv = (convertView instanceof TextView)
                        ? (TextView) convertView
                        : new TextView(MainActivity.this);
                tv.setText(getItem(position));
                tv.setTextColor(textPrimary);
                tv.setTextSize(13.5f);
                tv.setSingleLine(true);
                tv.setEllipsize(TextUtils.TruncateAt.END);
                tv.setGravity(Gravity.CENTER_VERTICAL);
                tv.setMinHeight(dp(42));
                tv.setPadding(dp(14), dp(10), dp(14), dp(10));
                tv.setBackgroundColor(surfaceColor);
                return tv;
            }
        };
        spinner.setAdapter(adapter);

        // 动态按当前 theme.isDark 合成圆角输入框 + 右侧单色箭头（无论跟随系统还是手动切换明暗均绝无大白块）
        GradientDrawable boxBg = new GradientDrawable();
        boxBg.setColor(inputBgColor);
        boxBg.setStroke(Math.max(1, dp(1)), borderColor);
        boxBg.setCornerRadius(dp(12));
        Drawable arrow = MonoIcons.create(this, MonoIcons.Icon.CHEVRON_DOWN, 16, textPrimary);
        LayerDrawable layer = new LayerDrawable(new Drawable[]{boxBg, arrow});
        layer.setLayerGravity(1, Gravity.CENTER_VERTICAL | Gravity.END);
        layer.setLayerInsetEnd(1, dp(10));
        spinner.setBackground(layer);

        GradientDrawable popupBg = new GradientDrawable();
        popupBg.setColor(surfaceColor);
        popupBg.setStroke(Math.max(1, dp(1)), borderStrong);
        popupBg.setCornerRadius(dp(12));
        spinner.setPopupBackgroundDrawable(popupBg);
    }

    private void styleRoundedDialog(AlertDialog dialog) {
        if (dialog == null) return;
        ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        int bgColor = ThemeManager.parseColorSafe(t.bg, t.isDark ? Color.parseColor(ThemeManager.DARK_BG) : Color.WHITE);
        int borderColor = ThemeManager.parseColorSafe(t.borderStrong, Color.GRAY);
        int dividerColor = ThemeManager.parseColorSafe(t.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY);

        Window win = dialog.getWindow();
        if (win != null) {
            GradientDrawable dlgBg = new GradientDrawable();
            dlgBg.setColor(bgColor);
            dlgBg.setCornerRadius(dp(16));
            dlgBg.setStroke(Math.max(1, dp(1)), borderColor);
            win.setBackgroundDrawable(dlgBg);
        }
        int alertTitleId = getResources().getIdentifier("alertTitle", "id", "android");
        if (alertTitleId != 0) {
            View tvTitle = dialog.findViewById(alertTitleId);
            if (tvTitle instanceof TextView) {
                ((TextView) tvTitle).setTextColor(textPrimary);
                ((TextView) tvTitle).setTypeface(null, Typeface.BOLD);
            }
        }
        View sysTitle = dialog.findViewById(android.R.id.title);
        if (sysTitle instanceof TextView) {
            ((TextView) sysTitle).setTextColor(textPrimary);
        }
        View msgView = dialog.findViewById(android.R.id.message);
        if (msgView instanceof TextView) {
            ((TextView) msgView).setTextColor(textSub);
        }
        ListView listView = dialog.getListView();
        if (listView != null) {
            listView.setBackgroundColor(Color.TRANSPARENT);
            listView.setCacheColorHint(Color.TRANSPARENT);
            listView.setDivider(new ColorDrawable(dividerColor));
            listView.setDividerHeight(1);
        }
        Button pos = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button neg = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        Button neu = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (pos != null) {
            pos.setTextColor(textPrimary);
            pos.setAllCaps(false);
        }
        if (neg != null) {
            neg.setTextColor(pos != null ? textSub : textPrimary);
            neg.setAllCaps(false);
        }
        if (neu != null) {
            neu.setTextColor(textSub);
            neu.setAllCaps(false);
        }
        // 收紧系统 AlertDialog 按钮栏顶部多余留白，并透明化系统 buttonPanel 防止色块错位
        Button anyBtn = neg != null ? neg : (pos != null ? pos : neu);
        if (anyBtn != null && anyBtn.getParent() instanceof View) {
            View bar = (View) anyBtn.getParent();
            bar.setBackgroundColor(Color.TRANSPARENT);
            bar.setPadding(bar.getPaddingLeft(), dp(2), bar.getPaddingRight(), dp(8));
            if (bar.getParent() instanceof View) {
                View outerBar = (View) bar.getParent();
                outerBar.setBackgroundColor(Color.TRANSPARENT);
                outerBar.setPadding(outerBar.getPaddingLeft(), 0, outerBar.getPaddingRight(), dp(4));
            }
        }
    }

    private void updateModeButton() {
        // ShellMind 4.0 取消主屏常驻「副屏待激活」按钮，仅安静更新连接状态
        updateTopConnectionPill();
    }

    private SharedPreferences prefs() {
        return getSharedPreferences("shellmind_cfg", MODE_PRIVATE);
    }

    private String getApiKey() {
        return prefs().getString("api_key", "").trim();
    }

    /**
     * ShellMind 4.1 统一主题分层设置浮层：
     * 1. 基础设置遵循「可见但防误触」原则：悬浮球未授权时 Switch 物理置灰锁禁并附带直达「去开启」按钮，绝不拨开再弹回；
     * 2. 折叠「进阶选项（极客模式）」彻底清场 3.x 旧双轨入口，统一为 4 张干净的 4.1 主题圆角弹窗入口。
     */
    private void showSettingsDialog() {
        closeMobileDrawer();
        final ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(6));
        scroll.addView(box);

        TextView tvHead = new TextView(this);
        tvHead.setText("设置");
        tvHead.setTextColor(textPrimary);
        tvHead.setTextSize(16f);
        tvHead.setTypeface(null, Typeface.BOLD);
        tvHead.setPadding(0, 0, 0, dp(12));
        box.addView(tvHead);

        final AlertDialog[] dlgRef = new AlertDialog[1];

        // 基础设置分组卡
        LinearLayout basicGroup = makeSettingsGroupContainer(surfaceColor, borderColor);
        box.addView(basicGroup);

        // 1. 连接电脑（由 ConnectionStateEngine 单一真值驱动）
        addSettingsActionRow(basicGroup, "连接电脑", snap.topPillText, false, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showPairConnectDialog();
        });

        // 2. 外观主题（跟随系统 / 亮色 / 暗色）
        final TextView[] themeValRef = new TextView[1];
        themeValRef[0] = addSettingsActionRow(basicGroup, "外观主题", ThemeManager.describeThemeMode(this), true, v -> {
            String curMode = ThemeManager.getThemeMode(this);
            String nextMode = ThemeManager.MODE_SYSTEM.equals(curMode)
                    ? ThemeManager.MODE_LIGHT
                    : (ThemeManager.MODE_LIGHT.equals(curMode) ? ThemeManager.MODE_DARK : ThemeManager.MODE_SYSTEM);
            ThemeManager.setThemeMode(this, nextMode);
            applyTheme();
            if (themeValRef[0] != null) {
                themeValRef[0].setText(ThemeManager.describeThemeMode(this));
            }
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showSettingsDialog();
        });

        // 3. 屏幕边缘轻滑唤起（可见但防误触：未授权悬浮窗时物理置灰锁禁 Switch，右侧提供「去开启」）
        addSettingsGatedSwitchRow(
                basicGroup,
                "屏幕边缘轻滑唤起",
                snap.overlayBallGate.isReady(),
                snap.overlayBallGate.isReady() ? "" : "允许「显示在其他应用上层」后启用",
                "去开启",
                v -> WirelessAdbPairer.openOverlayPermissionSettings(this),
                snap.overlayBallGate.isReady() && OverlayHudManager.isShowingAny(),
                true,
                checked -> {
                    if (checked) {
                        OverlayHudManager.showCapsule(this);
                        toast("已开启侧边轻滑唤起");
                    } else {
                        if (OverlayHudManager.isShowingAny()) {
                            OverlayHudManager.toggleHud(this);
                        }
                        toast("已关闭侧边轻滑唤起");
                    }
                });

        // 4. 银行与游戏自动隐身（2 级全自动：未授 PACKAGE_USAGE_STATS 时物理置灰防误触，附带「去开启」直达系统授权页）
        addSettingsGatedSwitchRow(
                basicGroup,
                "银行与游戏自动隐身",
                snap.autoStealthGate.isReady(),
                snap.autoStealthGate.isReady()
                        ? ""
                        : "授权「使用情况访问」后自动隐身（未授权时可点下方手动一键隐身）",
                "去开启",
                v -> AutoStealthGuard.openUsageStatsSettings(this),
                snap.autoStealthGate.isReady() && AutoStealthGuard.isAutoStealthEnabled(this),
                true,
                checked -> {
                    ConfigManager.setAutoStealthEnabled(this, checked);
                    AutoStealthGuard.syncWatcherLifecycle(getApplicationContext());
                    toast(checked ? "已开启后台自动隐身守卫" : "已关闭自动隐身守卫");
                });

        // 4.5 手动一键真隐身（1 级零额外权限随时真管用）
        final boolean manualStealthNow = AutoStealthGuard.isLevel1ManualStealthActive(this);
        addSettingsActionRow(
                basicGroup,
                manualStealthNow ? "退出隐身恢复状态" : "立即一键隐身",
                manualStealthNow ? "已隐身 · 点此恢复" : "手动真隐身",
                true,
                v -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    new Thread(() -> {
                        String msg = manualStealthNow
                                ? AutoStealthGuard.exitTrueStealth(getApplicationContext())
                                : AutoStealthGuard.enterTrueStealth(getApplicationContext());
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            updateTopConnectionPill();
                            renderAssembledDeck(Collections.emptySet());
                            refreshOrganDeckDialogIfShowing();
                            toast(msg);
                        });
                    }, "sm-manual-stealth").start();
                });

        // 5. 换机与记忆备份（带剪贴板预嗅探）
        addSettingsActionRow(basicGroup, "换机与记忆备份", "导出 / 恢复", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showBackupManageDialog();
        });

        // 6. 关于与更新（应用内 SHA-256 验签一键覆盖更新）
        addSettingsActionRow(basicGroup, "关于与更新", "v" + BuildConfig.VERSION_NAME, true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showAboutAndUpdateDialog();
        });

        // 进阶选项（极客模式）折叠触发栏
        LinearLayout advTrigger = new LinearLayout(this);
        advTrigger.setOrientation(LinearLayout.HORIZONTAL);
        advTrigger.setBaselineAligned(false);
        advTrigger.setGravity(Gravity.CENTER_VERTICAL);
        advTrigger.setMinimumHeight(dp(44));
        advTrigger.setPadding(dp(14), dp(11), dp(14), dp(11));
        GradientDrawable atBg = new GradientDrawable();
        atBg.setColor(surfaceColor);
        atBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
        atBg.setCornerRadius(dp(14));
        advTrigger.setBackground(atBg);
        LinearLayout.LayoutParams atLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        atLp.topMargin = dp(12);
        advTrigger.setLayoutParams(atLp);

        TextView tvAdvLabel = new TextView(this);
        tvAdvLabel.setText("进阶选项（极客模式）");
        tvAdvLabel.setTextColor(textSub);
        tvAdvLabel.setTextSize(13f);
        tvAdvLabel.setTypeface(null, Typeface.BOLD);
        tvAdvLabel.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        advTrigger.addView(tvAdvLabel);

        ImageView ivAdvChevron = new ImageView(this);
        ivAdvChevron.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CHEVRON_DOWN, 15, textSub));
        advTrigger.addView(ivAdvChevron, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(advTrigger);

        // 统一 4 张 4.1 主题弹窗入口（彻底告别 3.x 旧双轨）
        LinearLayout advBody = makeSettingsGroupContainer(surfaceColor, borderColor);
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        abLp.topMargin = dp(8);
        advBody.setLayoutParams(abLp);
        advBody.setVisibility(View.GONE);
        box.addView(advBody);

        String curModel = formatModelDisplayLabel(ModelProfileManager.getSlot(this, "primary").optString("model", ""));
        String modelVal = snap.localModelConfigured
                ? (curModel.isEmpty() ? "已配置" : curModel)
                : "未配置";
        addSettingsActionRow(advBody, "手机独立模型与密钥", modelVal, false, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showModelAndApiDialog();
        });
        addSettingsActionRow(advBody, "后台副屏与无线调试", snap.bgDisplayReady ? "已就绪" : "待开启", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showWirelessPairingStepWizard();
        });
        addSettingsActionRow(advBody, "设备状态体检", "查看 6 项准备度", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showDeviceHealthDialog();
        });
        addSettingsActionRow(advBody, "运行诊断日志", auditLogs.size() + " 条", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showAuditLogs();
        });
        RemoteWebChannelManager.Config legacyBookmark = RemoteWebChannelManager.loadConfig(this);
        addSettingsActionRow(advBody, "外部网页书签",
                legacyBookmark.hasValidUrl() ? legacyBookmark.effectiveLabel() : "未设置", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showExternalWebBookmarkDialog();
        });

        advTrigger.setOnClickListener(v -> {
            boolean open = advBody.getVisibility() != View.VISIBLE;
            advBody.setVisibility(open ? View.VISIBLE : View.GONE);
            ivAdvChevron.setRotation(open ? 180f : 0f);
        });

        dlgRef[0] = showThemedDialog(createThemedDialogBuilder()
                .setView(scroll)
                .setNegativeButton("关闭", null));
        activePairConnectDialogRef = new java.lang.ref.WeakReference<>(dlgRef[0]);
        dlgRef[0].setOnDismissListener(d -> {
            if (!pairConnectDialogReplacing) {
                if (activePairConnectDialogRef != null && activePairConnectDialogRef.get() == d) {
                    activePairConnectDialogRef = null;
                }
                pairConnectDialogShouldReopenOnResume = false;
            }
        });
    }

    /**
     * 轻量 4.1 主题圆角「设备状态体检」弹窗：
     * 纯 4.1 语义色卡片展示 6 项真实体检绿/橙状态 + 4 枚单行授权快捷按钮 + 重新体检。
     */
    private void showDeviceHealthDialog() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(14), dp(18), dp(10));
        scroll.addView(box);

        TextView tvSub = new TextView(this);
        tvSub.setText("一键检查悬浮窗、语音、系统授权、通知读取与电脑联动准备度。");
        tvSub.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvSub.setTextSize(12.2f);
        tvSub.setPadding(0, 0, 0, dp(10));
        box.addView(tvSub);

        // 4 枚单行授权快捷按钮（2x2 均分防窄屏挤压）
        LinearLayout permRow1 = new LinearLayout(this);
        permRow1.setOrientation(LinearLayout.HORIZONTAL);
        addPermHelperBtn(permRow1, "开启悬浮窗", v -> openOverlayPermissionSettings());
        addPermHelperBtn(permRow1, "允许麦克风", v -> requestMicrophonePermission());
        box.addView(permRow1);

        LinearLayout permRow2 = new LinearLayout(this);
        permRow2.setOrientation(LinearLayout.HORIZONTAL);
        permRow2.setPadding(0, dp(6), 0, dp(10));
        addPermHelperBtn(permRow2, "通知读取",
                v -> launchSettingsIntentWithFallback(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        addPermHelperBtn(permRow2, "勿扰权限",
                v -> launchSettingsIntentWithFallback(new Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS)));
        box.addView(permRow2);

        final LinearLayout reportBox = new LinearLayout(this);
        reportBox.setOrientation(LinearLayout.VERTICAL);
        box.addView(reportBox);

        final Runnable runHealthCheck = () -> {
            reportBox.removeAllViews();
            TextView tvLoading = new TextView(this);
            tvLoading.setText("正在逐项检查设备准备度…");
            tvLoading.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
            tvLoading.setTextSize(12.2f);
            tvLoading.setPadding(0, dp(6), 0, dp(6));
            reportBox.addView(tvLoading);
            new Thread(() -> {
                ShellMindDoctor.DoctorReport rep = ShellMindDoctor.runAll(getApplicationContext());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    renderDoctorReadinessCards(reportBox, rep);
                });
            }, "sm-health-dialog").start();
        };
        runHealthCheck.run();

        AlertDialog dlg = showThemedDialog(createThemedDialogBuilder()
                .setTitle("设备状态体检")
                .setView(scroll)
                .setPositiveButton("重新体检", null)
                .setNegativeButton("关闭", null));
        Button btnRecheck = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        if (btnRecheck != null) {
            btnRecheck.setOnClickListener(v -> runHealthCheck.run());
        }
    }

    private void showOverlayPermissionPromptDialog() {
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("需要开启悬浮窗权限")
                .setMessage("开启侧边悬浮球需要允许「显示在其他应用上层」。点下方按钮进入后，打开开关即可。")
                .setPositiveButton("去开启", (d, w) -> WirelessAdbPairer.openOverlayPermissionSettings(this))
                .setNegativeButton("取消", null));
    }

    private void showBackupManageDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(10));

        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        int greenText = ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY);
        int redText = ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED);

        TextView tvDesc = new TextView(this);
        tvDesc.setText("可将外观偏好、功能模块开关与基础配置安全导出到剪贴板，换机后一键恢复（已自动剥离模型密钥与电脑令牌，绝不泄露隐私）。");
        tvDesc.setTextColor(textSub);
        tvDesc.setTextSize(12.5f);
        tvDesc.setLineSpacing(dp(2), 1.0f);
        tvDesc.setPadding(0, 0, 0, dp(12));
        box.addView(tvDesc);

        final TextView tvImportHint = new TextView(this);
        tvImportHint.setTextSize(11.5f);
        tvImportHint.setLineSpacing(dp(2), 1.0f);
        tvImportHint.setPadding(dp(2), dp(6), dp(2), 0);

        final TextView tvFeedback = new TextView(this);
        tvFeedback.setTextSize(12f);
        tvFeedback.setPadding(0, dp(8), 0, 0);
        tvFeedback.setVisibility(View.GONE);

        final Button btnImport = makeActionBtn("从剪贴板恢复配置", theme.surface, theme.textPrimary);
        applyBtnHeightSpec(btnImport, 42, 12, 8);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(8);
        btnImport.setLayoutParams(ilp);

        final Runnable refreshImportAvailability = () -> {
            String clip = readClipboardPlainText();
            boolean valid = isValidBackupClipboardText(clip);
            btnImport.setEnabled(valid);
            btnImport.setAlpha(valid ? 1.0f : 0.42f);
            if (valid) {
                btnImport.setText("已检测到加密备份，点击立即恢复");
                tvImportHint.setText("已识别到剪贴板中的 ShellMind 脱敏备份，点击即可恢复。");
                tvImportHint.setTextColor(greenText);
            } else {
                btnImport.setText("从剪贴板恢复配置");
                tvImportHint.setText("先在旧手机点「导出加密备份」复制到剪贴板，这里会自动亮起");
                tvImportHint.setTextColor(textMuted);
            }
        };

        Button btnExport = makeActionBtn("导出加密备份到剪贴板", theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(btnExport, 42, 12, 8);
        btnExport.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnExport.setOnClickListener(v -> {
            String sanitized = ConfigManager.exportSanitizedJson(this).toString();
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ShellMind Backup", sanitized));
                tvFeedback.setText("已导出配置备份到剪贴板（已自动剥离密钥）。");
                tvFeedback.setTextColor(greenText);
                tvFeedback.setVisibility(View.VISIBLE);
                refreshImportAvailability.run();
                toast("已复制配置备份到剪贴板");
            } else {
                tvFeedback.setText("无法访问系统剪贴板，请重试。");
                tvFeedback.setTextColor(redText);
                tvFeedback.setVisibility(View.VISIBLE);
            }
        });
        box.addView(btnExport);

        btnImport.setOnClickListener(v -> {
            String raw = readClipboardPlainText();
            if (!isValidBackupClipboardText(raw)) {
                refreshImportAvailability.run();
                return;
            }
            try {
                JSONObject obj = new JSONObject(raw.trim());
                ConfigManager.importSanitizedJson(this, obj);
                applyTheme();
                refreshDrawerData();
                tvFeedback.setText("配置与外观已成功恢复并生效。");
                tvFeedback.setTextColor(greenText);
                tvFeedback.setVisibility(View.VISIBLE);
                toast("配置已恢复并生效");
            } catch (Exception e) {
                tvFeedback.setText("恢复失败，请重新从旧手机导出备份后重试。");
                tvFeedback.setTextColor(redText);
                tvFeedback.setVisibility(View.VISIBLE);
            }
        });
        refreshImportAvailability.run();
        box.addView(btnImport);
        box.addView(tvImportHint);
        box.addView(tvFeedback);

        showThemedDialog(createThemedDialogBuilder()
                .setTitle("换机与记忆备份")
                .setView(box)
                .setNegativeButton("关闭", null));
    }

    /**
     * 设置 -> 关于与更新：支持应用内检查开源最新版本、下载并严格校验 SHA-256 后拉起系统安装器原地覆盖升级。
     */
    private void showAboutAndUpdateDialog() {
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int greenText = ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY);
        int redText = ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(10));

        TextView tvVer = new TextView(this);
        tvVer.setText("ShellMind v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")");
        tvVer.setTextColor(textPrimary);
        tvVer.setTextSize(15f);
        tvVer.setTypeface(null, Typeface.BOLD);
        box.addView(tvVer);

        TextView tvDesc = new TextView(this);
        tvDesc.setText("开源随身外骨骼伴侣。点击下方按钮可检查最新发布包，下载后自动核对 SHA-256 完整性，校验通过后原地覆盖升级，不清空配置与记忆。");
        tvDesc.setTextColor(textSub);
        tvDesc.setTextSize(12.4f);
        tvDesc.setLineSpacing(dp(2), 1.0f);
        tvDesc.setPadding(0, dp(6), 0, dp(12));
        box.addView(tvDesc);

        final TextView tvStatus = new TextView(this);
        tvStatus.setText("当前尚未检查更新");
        tvStatus.setTextColor(textSub);
        tvStatus.setTextSize(12.2f);
        tvStatus.setLineSpacing(dp(2), 1.0f);
        tvStatus.setPadding(0, 0, 0, dp(10));
        box.addView(tvStatus);

        final Button btnAction = makeActionBtn("检查更新", theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(btnAction, 42, 14, 8);
        btnAction.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        box.addView(btnAction);

        final AppSelfUpdater.ReleaseInfo[] foundRelease = new AppSelfUpdater.ReleaseInfo[1];
        final java.io.File[] verifiedApkRef = new java.io.File[1];

        btnAction.setOnClickListener(v -> {
            if (verifiedApkRef[0] != null && verifiedApkRef[0].exists()) {
                AppSelfUpdater.InstallLaunchResult ir =
                        AppSelfUpdater.launchSystemInstaller(this, verifiedApkRef[0]);
                tvStatus.setText(ir.message);
                tvStatus.setTextColor(ir.launched ? greenText : redText);
                toast(ir.message);
                return;
            }
            if (foundRelease[0] != null) {
                final AppSelfUpdater.ReleaseInfo rel = foundRelease[0];
                btnAction.setEnabled(false);
                btnAction.setAlpha(0.55f);
                tvStatus.setText("正在获取 SHA-256 校验清单并下载更新包…");
                tvStatus.setTextColor(textSub);
                new Thread(() -> {
                    AppSelfUpdater.DownloadVerifyResult dr = AppSelfUpdater.downloadAndVerifyApk(
                            getApplicationContext(),
                            rel,
                            (downloaded, total, label) -> runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) {
                                    tvStatus.setText(label);
                                }
                            }));
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        btnAction.setEnabled(true);
                        btnAction.setAlpha(1.0f);
                        if (dr.ok && dr.apkFile != null) {
                            verifiedApkRef[0] = dr.apkFile;
                            tvStatus.setText("SHA-256 校验通过，正在拉起系统安装器覆盖升级…");
                            tvStatus.setTextColor(greenText);
                            btnAction.setText("立即覆盖安装");
                            AppSelfUpdater.InstallLaunchResult ir =
                                    AppSelfUpdater.launchSystemInstaller(MainActivity.this, dr.apkFile);
                            tvStatus.setText(ir.message);
                            tvStatus.setTextColor(ir.launched ? greenText : textSub);
                        } else {
                            tvStatus.setText(dr.message);
                            tvStatus.setTextColor(redText);
                            btnAction.setText("重新下载并校验");
                        }
                    });
                }, "sm-app-update-dl").start();
                return;
            }

            btnAction.setEnabled(false);
            btnAction.setAlpha(0.55f);
            tvStatus.setText("正在检查公开版本发布信息…");
            tvStatus.setTextColor(textSub);
            new Thread(() -> {
                AppSelfUpdater.UpdateCheckResult res = AppSelfUpdater.checkLatestRelease(getApplicationContext());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    btnAction.setEnabled(true);
                    btnAction.setAlpha(1.0f);
                    if (!res.ok) {
                        tvStatus.setText(res.message);
                        tvStatus.setTextColor(redText);
                        return;
                    }
                    if (!res.hasUpdate || res.latestRelease == null) {
                        tvStatus.setText(res.message);
                        tvStatus.setTextColor(greenText);
                        btnAction.setText("再次检查更新");
                        return;
                    }
                    foundRelease[0] = res.latestRelease;
                    String notes = res.latestRelease.releaseNotes;
                    if (notes.length() > 160) notes = notes.substring(0, 159).trim() + "…";
                    String summary = "发现新版本 v" + res.latestRelease.versionName
                            + (!notes.isEmpty() ? ("\n" + notes) : "");
                    tvStatus.setText(summary);
                    tvStatus.setTextColor(greenText);
                    btnAction.setText("下载并校验更新");
                });
            }, "sm-app-update-check").start();
        });

        showThemedDialog(createThemedDialogBuilder()
                .setTitle("关于与更新")
                .setView(box)
                .setNegativeButton("关闭", null));
    }

    private LinearLayout makeSettingsGroupContainer(int surfaceColor, int borderColor) {
        LinearLayout group = new LinearLayout(this);
        group.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(surfaceColor);
        bg.setStroke(Math.max(1, dp(1) / 2), borderColor);
        bg.setCornerRadius(dp(14));
        group.setBackground(bg);
        group.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return group;
    }

    private TextView addSettingsActionRow(
            LinearLayout group, String label, String valueText, boolean withTopDivider, View.OnClickListener onClick
    ) {
        if (withTopDivider) {
            View div = new View(this);
            div.setBackgroundColor(ThemeManager.parseColorSafe(theme.border, Color.GRAY));
            group.addView(div, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(44));
        row.setPadding(dp(14), dp(11), dp(14), dp(11));

        TextView tvLbl = new TextView(this);
        tvLbl.setText(label);
        tvLbl.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvLbl.setTextSize(13.5f);
        tvLbl.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tvLbl);

        TextView tvVal = new TextView(this);
        tvVal.setText(valueText != null ? valueText : "");
        tvVal.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvVal.setTextSize(12f);
        row.addView(tvVal);

        if (onClick != null) {
            row.setOnClickListener(onClick);
        }
        group.addView(row);
        return tvVal;
    }

    private Switch addSettingsSwitchRow(
            LinearLayout group, String label, boolean initialChecked, boolean withTopDivider,
            java.util.function.Consumer<Boolean> onToggle
    ) {
        if (withTopDivider) {
            View div = new View(this);
            div.setBackgroundColor(ThemeManager.parseColorSafe(theme.border, Color.GRAY));
            group.addView(div, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(44));
        row.setPadding(dp(14), dp(9), dp(12), dp(9));

        TextView tvLbl = new TextView(this);
        tvLbl.setText(label);
        tvLbl.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvLbl.setTextSize(13.5f);
        tvLbl.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tvLbl);

        Switch sw = new Switch(this);
        sw.setChecked(initialChecked);
        styleSwitch(sw);
        sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
            if (onToggle != null) onToggle.accept(isChecked);
        });
        row.addView(sw);
        group.addView(row);
        return sw;
    }

    /**
     * 受前置权限门控的设置开关行（可见但防误触）：
     * 条件未满足时 Switch 物理置灰不可拨动，副标题直写解锁条件，右侧附带直达解锁按钮。
     */
    private Switch addSettingsGatedSwitchRow(
            LinearLayout group,
            String label,
            boolean gateReady,
            String lockSubtitle,
            String unlockActionText,
            View.OnClickListener onUnlockClick,
            boolean initialChecked,
            boolean withTopDivider,
            java.util.function.Consumer<Boolean> onToggle
    ) {
        if (withTopDivider) {
            View div = new View(this);
            div.setBackgroundColor(ThemeManager.parseColorSafe(theme.border, Color.GRAY));
            group.addView(div, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setMinimumHeight(dp(48));
        row.setPadding(dp(14), dp(9), dp(12), dp(9));

        LinearLayout textCol = new LinearLayout(this);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvLbl = new TextView(this);
        tvLbl.setText(label);
        tvLbl.setTextColor(ThemeManager.parseColorSafe(
                gateReady ? theme.textPrimary : theme.textSecondary, Color.BLACK));
        tvLbl.setTextSize(13.5f);
        textCol.addView(tvLbl);

        if (!gateReady && lockSubtitle != null && !lockSubtitle.isEmpty()) {
            TextView tvSub = new TextView(this);
            tvSub.setText(lockSubtitle);
            tvSub.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
            tvSub.setTextSize(11.2f);
            tvSub.setPadding(0, dp(2), 0, 0);
            textCol.addView(tvSub);
        }
        row.addView(textCol);

        if (!gateReady && unlockActionText != null && !unlockActionText.isEmpty() && onUnlockClick != null) {
            Button btnUnlock = makeActionBtn(unlockActionText, theme.bg, theme.textPrimary);
            btnUnlock.setTextSize(11.2f);
            applyBtnHeightSpec(btnUnlock, 30, 10, 4);
            LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            ulp.setMarginStart(dp(6));
            ulp.setMarginEnd(dp(6));
            btnUnlock.setLayoutParams(ulp);
            btnUnlock.setOnClickListener(onUnlockClick);
            row.addView(btnUnlock);
        }

        Switch sw = new Switch(this);
        sw.setChecked(gateReady && initialChecked);
        styleSwitch(sw);
        if (!gateReady) {
            sw.setEnabled(false);
            sw.setAlpha(0.45f);
        } else {
            sw.setEnabled(true);
            sw.setAlpha(1.0f);
            sw.setOnCheckedChangeListener((buttonView, isChecked) -> {
                if (onToggle != null) onToggle.accept(isChecked);
            });
        }
        row.addView(sw);
        group.addView(row);
        return sw;
    }

    /**
     * 合并为唯一一层的「手机独立模型与密钥」配置弹窗：
     * - 顶部 2 行齐平 7 厂商标签；
     * - 中部唯一密钥输入框 + 粘贴密钥前缀自动识厂商 + 绿字提示；
     * - 下方思考深度亮/暗主题 Spinner + 可折叠高级参数（地址/模型名/在线拉取模型清单）；
     * - 底栏「测通并保存」在有效密钥/地址/模型名填齐前物理置灰不可点，填齐即时点亮。
     */
    private void showModelAndApiDialog() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(10));
        box.setBackgroundColor(Color.TRANSPARENT);
        scroll.addView(box);

        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        int greenText = ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY);

        TextView title = new TextView(this);
        title.setText("手机独立模型与密钥");
        title.setTextColor(textPrimary);
        title.setTextSize(15.5f);
        title.setTypeface(null, Typeface.BOLD);
        box.addView(title);

        TextView subTitle = new TextView(this);
        subTitle.setText("选厂商贴入密钥即可独立使用；如果已连电脑一起用，这里可留空。");
        subTitle.setTextColor(textSub);
        subTitle.setTextSize(12f);
        subTitle.setPadding(0, dp(4), 0, dp(6));
        box.addView(subTitle);

        JSONObject primary = ModelProfileManager.getSlot(this, "primary");
        final String existingStoredKey = ModelProfileManager.getApiKeyForSlot(this, "primary");
        final String curBaseUrl = primary.optString("baseUrl", prefs().getString("base_url", DEFAULT_BASE_URL));
        final String curModel = primary.optString("model", ConfigManager.getPreferredModel(this));

        String initialProviderId = "custom";
        String initialLabel = primary.optString("label", "主模型");
        String initialProto = primary.optString("wireProtocol", ModelProfileManager.inferProtocol(curBaseUrl, ""));
        for (String[] tpl : ModelProfileManager.PROVIDER_TEMPLATES) {
            if ((!tpl[2].isEmpty() && curBaseUrl != null && curBaseUrl.contains(tpl[2]))
                    || tpl[1].equals(initialLabel)) {
                initialProviderId = tpl[0];
                initialLabel = tpl[1];
                initialProto = tpl[3];
                break;
            }
        }
        final String[] activeProviderId = {initialProviderId};
        final String[] selLabel = {initialLabel};
        final String[] selProto = {initialProto};
        final String[] activeKeyLink = OnboardingWizard.resolveProviderKeyLink(initialProviderId, curBaseUrl);

        final EditText etKey = makeStyledEdit(
                "",
                existingStoredKey.isEmpty()
                        ? "粘贴你的模型密钥（仅保存在本机）"
                        : "已保存密钥（留空继续使用，粘贴新密钥可更换）",
                true);
        final EditText etBase = makeStyledEdit(curBaseUrl, "模型服务地址（选上方厂商自动填好）", false);
        final EditText etModel = makeStyledEdit(curModel, "模型名称（如 gemini-2.5-flash / deepseek-chat）", false);

        final Button btnGetKey = makeActionBtn(activeKeyLink[0], theme.surface, theme.textPrimary);
        applyBtnHeightSpec(btnGetKey, 36, 8, 6);
        btnGetKey.setTextSize(11.8f);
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

        // 顶部 2 行齐平 7 厂商标签网格
        LinearLayout gridWrap = new LinearLayout(this);
        gridWrap.setOrientation(LinearLayout.VERTICAL);
        gridWrap.setPadding(0, dp(4), 0, dp(6));

        LinearLayout row1 = new LinearLayout(this);
        row1.setOrientation(LinearLayout.HORIZONTAL);
        row1.setBaselineAligned(false);
        row1.setGravity(Gravity.CENTER_VERTICAL);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setBaselineAligned(false);
        row2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams row2Lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        row2Lp.topMargin = dp(6);
        row2.setLayoutParams(row2Lp);

        final List<Button> chipBtns = new ArrayList<>();
        final String[][] templates = ModelProfileManager.PROVIDER_TEMPLATES;
        final TextView tvAutoMatchHint = new TextView(this);
        tvAutoMatchHint.setTextSize(11.5f);
        tvAutoMatchHint.setTextColor(greenText);
        tvAutoMatchHint.setPadding(dp(2), dp(5), dp(2), 0);
        tvAutoMatchHint.setVisibility(View.GONE);

        final Runnable[] syncSaveReadyRef = new Runnable[1];
        final java.util.function.BiConsumer<String, Boolean> selectProviderById = (targetId, fromKeyAutoDetect) -> {
            for (int i = 0; i < templates.length; i++) {
                String[] tpl = templates[i];
                if (!tpl[0].equals(targetId)) continue;
                activeProviderId[0] = tpl[0];
                selLabel[0] = tpl[1];
                selProto[0] = tpl[3];
                if (!tpl[2].isEmpty()) etBase.setText(tpl[2]);
                if (!tpl[4].isEmpty()) {
                    etModel.setText(ModelProfileManager.normalizeRealModelOrDefault(tpl[4]));
                }
                String[] link = OnboardingWizard.resolveProviderKeyLink(tpl[0], tpl[2]);
                activeKeyLink[0] = link[0];
                activeKeyLink[1] = link[1];
                btnGetKey.setText(link[0]);
                for (int j = 0; j < chipBtns.size(); j++) {
                    Button other = chipBtns.get(j);
                    boolean active = (j == i);
                    other.setTextColor(ThemeManager.parseColorSafe(
                            active ? theme.primaryBtnFg : theme.textPrimary, Color.BLACK));
                    GradientDrawable bg = new GradientDrawable();
                    bg.setColor(ThemeManager.parseColorSafe(
                            active ? theme.primaryBtnBg : theme.surface, Color.LTGRAY));
                    if (!active) {
                        bg.setStroke(Math.max(1, dp(1)), ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY));
                    }
                    bg.setCornerRadius(dp(10));
                    other.setBackground(bg);
                }
                if (fromKeyAutoDetect) {
                    String shortName = resolveCompactProviderChipLabel(tpl[0], tpl[1]);
                    tvAutoMatchHint.setText("已按密钥格式自动匹配 " + shortName + " 地址，如需更改可点上方切换");
                    tvAutoMatchHint.setVisibility(View.VISIBLE);
                } else {
                    tvAutoMatchHint.setVisibility(View.GONE);
                }
                if (syncSaveReadyRef[0] != null) syncSaveReadyRef[0].run();
                break;
            }
        };

        int firstRowCount = Math.min(4, templates.length);
        for (int i = 0; i < templates.length; i++) {
            final String[] tpl = templates[i];
            boolean isRow1 = (i < firstRowCount);
            LinearLayout targetRow = isRow1 ? row1 : row2;
            int idxInRow = isRow1 ? i : (i - firstRowCount);
            int rowTotal = isRow1 ? firstRowCount : (templates.length - firstRowCount);

            boolean isCur = tpl[0].equals(activeProviderId[0]);
            String chipText = resolveCompactProviderChipLabel(tpl[0], tpl[1]);
            Button cb = makeActionBtn(chipText,
                    isCur ? theme.primaryBtnBg : theme.surface,
                    isCur ? theme.primaryBtnFg : theme.textPrimary);
            cb.setTextSize(11.5f);
            cb.setSingleLine(true);
            cb.setEllipsize(null);
            cb.setGravity(Gravity.CENTER);
            cb.setMinWidth(0);
            cb.setMinimumWidth(0);
            applyBtnHeightSpec(cb, 34, 4, 5);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (idxInRow < rowTotal - 1) {
                clp.setMarginEnd(dp(6));
            }
            cb.setLayoutParams(clp);
            chipBtns.add(cb);
            cb.setOnClickListener(v -> selectProviderById.accept(tpl[0], false));
            targetRow.addView(cb);
        }
        gridWrap.addView(row1);
        if (row2.getChildCount() > 0) {
            gridWrap.addView(row2);
        }
        box.addView(gridWrap);

        // 中部：唯一模型密钥输入框 + 获取/粘贴密钥行 + 自动识厂商绿字提示
        box.addView(makeFieldLabel("模型密钥（仅加密保存在你手机里）"));
        box.addView(etKey);
        box.addView(tvAutoMatchHint);

        LinearLayout keyActionRow = new LinearLayout(this);
        keyActionRow.setOrientation(LinearLayout.HORIZONTAL);
        keyActionRow.setBaselineAligned(false);
        keyActionRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams karLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        karLp.topMargin = dp(7);
        keyActionRow.setLayoutParams(karLp);

        LinearLayout.LayoutParams gkLp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 1.25f);
        gkLp.setMarginEnd(dp(6));
        btnGetKey.setLayoutParams(gkLp);
        keyActionRow.addView(btnGetKey);

        Button btnPasteKey = makeActionBtn("粘贴密钥", theme.surface, theme.textPrimary);
        btnPasteKey.setTextSize(11.8f);
        applyBtnHeightSpec(btnPasteKey, 36, 8, 6);
        btnPasteKey.setLayoutParams(new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.MATCH_PARENT, 0.9f));
        btnPasteKey.setOnClickListener(v -> {
            String clip = readClipboardPlainText();
            if (clip.isEmpty()) {
                toast("剪贴板为空，请先复制模型密钥");
                return;
            }
            etKey.setText(clip);
            etKey.setSelection(clip.length());
            toast("已粘贴密钥");
        });
        keyActionRow.addView(btnPasteKey);
        box.addView(keyActionRow);

        // 思考深度亮/暗主题 Spinner
        box.addView(makeFieldLabel("思考深度"));
        String[] thinkPolicies = {"AUTO", "LOW", "HIGH", "XHIGH"};
        String[] thinkLabels = {"自动判断（推荐）", "快速回答", "深入思考", "全力深度推理"};
        Spinner spThink = new Spinner(this);
        styleThemedSpinner(spThink, thinkLabels);
        spThink.setMinimumHeight(dp(42));
        spThink.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        String curPolicy = ConfigManager.getThinkingPolicy(this);
        for (int i = 0; i < thinkPolicies.length; i++) {
            if (thinkPolicies[i].equalsIgnoreCase(curPolicy)) spThink.setSelection(i);
        }
        box.addView(spThink);

        // 可折叠高级参数区（服务地址 + 模型名 + 在线拉取模型列表）
        final LinearLayout advParamBox = new LinearLayout(this);
        advParamBox.setOrientation(LinearLayout.VERTICAL);
        advParamBox.setVisibility(View.GONE);

        advParamBox.addView(makeFieldLabel("模型服务地址"));
        advParamBox.addView(etBase);
        advParamBox.addView(makeFieldLabel("模型名称"));
        advParamBox.addView(etModel);

        Button btnFetch = makeActionBtn("查看可用的模型列表", theme.surface, theme.textPrimary);
        applyBtnHeightSpec(btnFetch, 36, 10, 6);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        flp.topMargin = dp(7);
        btnFetch.setLayoutParams(flp);
        btnFetch.setOnClickListener(v -> {
            String u = etBase.getText().toString().trim();
            String k = etKey.getText().toString().trim();
            if (k.isEmpty()) k = existingStoredKey;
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
                        showThemedDialog(createThemedDialogBuilder()
                                .setTitle("选择模型 (" + arr.length + ")")
                                .setAdapter(createThemedListAdapter(arr), (d2, i) -> etModel.setText(arr[i]))
                                .setNegativeButton("取消", null));
                    });
                } catch (Throwable err) {
                    runOnUiThread(() -> toastLong("拉取失败: " + err.getMessage()));
                }
            }).start();
        });
        advParamBox.addView(btnFetch);

        Button btnAdvToggle = makeActionBtn("展开高级参数（服务地址与模型名）", theme.surface, theme.textSecondary);
        btnAdvToggle.setTextSize(11.8f);
        applyBtnHeightSpec(btnAdvToggle, 36, 10, 6);
        LinearLayout.LayoutParams advLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        advLp.setMargins(0, dp(10), 0, dp(2));
        btnAdvToggle.setLayoutParams(advLp);
        btnAdvToggle.setOnClickListener(v -> {
            boolean open = advParamBox.getVisibility() != View.VISIBLE;
            advParamBox.setVisibility(open ? View.VISIBLE : View.GONE);
            btnAdvToggle.setText(open ? "收起高级参数（服务地址与模型名）" : "展开高级参数（服务地址与模型名）");
        });
        box.addView(btnAdvToggle);
        box.addView(advParamBox);

        final TextView tvLockHint = new TextView(this);
        tvLockHint.setText("填入有效密钥并确认地址与模型名后，底部「测通并保存」会自动点亮。");
        tvLockHint.setTextColor(textMuted);
        tvLockHint.setTextSize(11.3f);
        tvLockHint.setPadding(dp(2), dp(8), dp(2), 0);
        box.addView(tvLockHint);

        AlertDialog dlg = showThemedDialog(createThemedDialogBuilder()
                .setView(scroll)
                .setPositiveButton("测通并保存", (d, w) -> {
                    String u = etBase.getText().toString().trim();
                    String m = etModel.getText().toString().trim();
                    String k = etKey.getText().toString().trim();
                    if (u.isEmpty() || m.isEmpty() || (k.isEmpty() && existingStoredKey.isEmpty())) {
                        return;
                    }
                    prefs().edit()
                            .putString("thinking_policy", thinkPolicies[spThink.getSelectedItemPosition()])
                            .apply();
                    String proto = ModelProfileManager.inferProtocol(u, "");
                    ModelProfileManager.saveCredentialsAndEndpoint(
                            getApplicationContext(), "primary", selLabel[0], u, proto, m, k);
                    refreshModelSpinner();
                    updateTopConnectionPill();
                    refreshDrawerData();
                    addSystemNote("正在后台测试「" + m + "」是否可用，并检查看图与听声能力…");
                    new Thread(() -> {
                        JSONObject rep = ModelProfileManager.probeCapabilities(getApplicationContext(), "primary");
                        boolean ok = rep != null && rep.optBoolean("reachable", true) && !rep.has("error");
                        String summary = ok
                                ? "模型已测通并保存，现在可以直接开始对话了。"
                                : "模型已保存，但连通测试暂未通过，请检查网络或密钥后重试。";
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            updateTopConnectionPill();
                            addSystemNote(summary);
                            if (ok) {
                                maybeTriggerFirstAiConsultantGreeting();
                            }
                        });
                    }).start();
                })
                .setNegativeButton("取消", null));

        final Button btnSave = dlg.getButton(AlertDialog.BUTTON_POSITIVE);
        syncSaveReadyRef[0] = () -> {
            String k = etKey.getText().toString().trim();
            String u = etBase.getText().toString().trim();
            String m = etModel.getText().toString().trim();
            boolean ready = (!k.isEmpty() || !existingStoredKey.isEmpty()) && !u.isEmpty() && !m.isEmpty();
            if (btnSave != null) {
                btnSave.setEnabled(ready);
                btnSave.setAlpha(ready ? 1.0f : 0.42f);
            }
            tvLockHint.setVisibility(ready ? View.GONE : View.VISIBLE);
        };
        syncSaveReadyRef[0].run();

        etKey.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                String rawKey = s != null ? s.toString().trim() : "";
                String detected = detectProviderIdFromApiKey(rawKey, activeProviderId[0]);
                if (!detected.isEmpty() && !detected.equals(activeProviderId[0])) {
                    selectProviderById.accept(detected, true);
                }
                syncSaveReadyRef[0].run();
            }
        });
        TextWatcher fieldWatcher = new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { syncSaveReadyRef[0].run(); }
        };
        etBase.addTextChangedListener(fieldWatcher);
        etModel.addTextChangedListener(fieldWatcher);
    }

    private TextView makeFieldLabel(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tv.setTextSize(12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(10), 0, dp(4));
        return tv;
    }

    private EditText makeStyledEdit(String value, String hint, boolean password) {
        EditText et = new EditText(this);
        et.setText(value);
        et.setHint(hint);
        et.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        et.setHintTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
        et.setTextSize(13f);
        if (password) {
            et.setSingleLine(true);
            et.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        }
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY));
        bg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
        bg.setCornerRadius(dp(12));
        et.setBackground(bg);
        et.setPadding(dp(11), dp(8), dp(11), dp(8));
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
            LinearLayout card = makeCard(theme.surface, ThemeManager.SEMANTIC_RED, 16);
            TextView title = new TextView(this);
            title.setText("高危命令安全确认 [" + currentMode.tag + "]");
            title.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
            title.setTypeface(null, Typeface.BOLD);
            card.addView(title);

            TextView meta = new TextView(this);
            meta.setText("调用目的：" + purpose + "\n预计改动：" + change);
            meta.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            meta.setPadding(0, dp(6), 0, dp(6));
            card.addView(meta);

            TextView code = new TextView(this);
            code.setText(cmd);
            code.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            code.setTypeface(Typeface.MONOSPACE);
            code.setBackgroundColor(ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY));
            code.setPadding(dp(10), dp(8), dp(10), dp(8));
            card.addView(code);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(0, dp(10), 0, 0);
            row.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            Button ok = makeActionBtn("允许执行", theme.primaryBtnBg, theme.primaryBtnFg);
            Button no = makeActionBtn("拒绝执行", theme.inputBg, theme.textPrimary);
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
        lastRenderedSessionId = meta.id;
        lastRenderedUpdatedAt = meta.updatedAt;
        lastRenderedMsgCount = meta.messageCount;
        lastRenderedStatus = meta.status;
    }

    private void setupChatOverlayBanners() {
        LinearLayout bannerHost = chatPane;
        if (bannerHost == null || scrollView == null) return;
        int insertIdx = bannerHost.indexOfChild(scrollView);
        if (insertIdx < 0) insertIdx = bannerHost.getChildCount();

        // 1. 极简一行后台进度条（正在帮你... · 看一眼 / 停下）
        bgProgressBanner = new LinearLayout(this);
        bgProgressBanner.setOrientation(LinearLayout.HORIZONTAL);
        bgProgressBanner.setBaselineAligned(false);
        bgProgressBanner.setGravity(Gravity.CENTER_VERTICAL);
        bgProgressBanner.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams bgLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        bgLp.setMargins(dp(14), dp(8), dp(14), dp(2));
        bgProgressBanner.setLayoutParams(bgLp);
        bgProgressBanner.setVisibility(View.GONE);

        bgProgressDot = new View(this);
        int dotPx = dp(7);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotPx, dotPx);
        dotLp.setMarginEnd(dp(8));
        bgProgressDot.setLayoutParams(dotLp);
        bgProgressBanner.addView(bgProgressDot);

        tvBgProgressPill = new TextView(this);
        tvBgProgressPill.setText("正在后台为你处理");
        tvBgProgressPill.setTextSize(12.5f);
        tvBgProgressPill.setTypeface(null, Typeface.BOLD);
        tvBgProgressPill.setSingleLine(true);
        tvBgProgressPill.setEllipsize(TextUtils.TruncateAt.END);
        tvBgProgressPill.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        bgProgressBanner.addView(tvBgProgressPill);

        TextView tvPeek = new TextView(this);
        tvPeek.setText("看一眼");
        tvPeek.setTextSize(12f);
        tvPeek.setTypeface(null, Typeface.BOLD);
        tvPeek.setPadding(dp(6), dp(2), dp(6), dp(2));
        tvPeek.setOnClickListener(v -> {
            if (bgPeekPanel != null) {
                bgPeekPanel.setVisibility(bgPeekPanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
            }
        });
        bgProgressBanner.addView(tvPeek);

        TextView tvSep = new TextView(this);
        tvSep.setText("/");
        tvSep.setTextSize(11.5f);
        tvSep.setPadding(dp(2), 0, dp(2), 0);
        bgProgressBanner.addView(tvSep);

        tvBgStopLink = new TextView(this);
        tvBgStopLink.setText("停下");
        tvBgStopLink.setTextSize(12f);
        tvBgStopLink.setTypeface(null, Typeface.BOLD);
        tvBgStopLink.setPadding(dp(6), dp(2), dp(4), dp(2));
        tvBgStopLink.setOnClickListener(v -> {
            if (!bgTaskPaused) {
                bgTaskPaused = true;
                CommandCoordinator.requestEmergencyStop(this, "已由用户手动暂停后台任务");
                tvBgProgressPill.setText("后台任务已暂停");
                tvBgStopLink.setText("收起");
                GradientDrawable amberDot = new GradientDrawable();
                amberDot.setShape(GradientDrawable.OVAL);
                amberDot.setColor(ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, Color.YELLOW));
                bgProgressDot.setBackground(amberDot);
                toast("已停止当前后台操作");
            } else {
                bgProgressBanner.setVisibility(View.GONE);
                if (bgPeekPanel != null) bgPeekPanel.setVisibility(View.GONE);
            }
        });
        bgProgressBanner.addView(tvBgStopLink);
        bannerHost.addView(bgProgressBanner, insertIdx);

        // 看一眼展开行
        bgPeekPanel = new LinearLayout(this);
        bgPeekPanel.setOrientation(LinearLayout.VERTICAL);
        bgPeekPanel.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams peekLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        peekLp.setMargins(dp(14), dp(2), dp(14), dp(2));
        bgPeekPanel.setLayoutParams(peekLp);
        bgPeekPanel.setVisibility(View.GONE);
        tvBgPeekDetail = new TextView(this);
        tvBgPeekDetail.setText("后台正在静默处理中，无需切出当前界面。");
        tvBgPeekDetail.setTextSize(12f);
        bgPeekPanel.addView(tvBgPeekDetail);
        bannerHost.addView(bgPeekPanel, insertIdx + 1);

        // 2. 等待人工确认条
        handoffResumeBanner = new LinearLayout(this);
        handoffResumeBanner.setOrientation(LinearLayout.HORIZONTAL);
        handoffResumeBanner.setBaselineAligned(false);
        handoffResumeBanner.setGravity(Gravity.CENTER_VERTICAL);
        handoffResumeBanner.setPadding(dp(12), dp(8), dp(12), dp(8));
        LinearLayout.LayoutParams hLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hLp.setMargins(dp(14), dp(6), dp(14), dp(2));
        handoffResumeBanner.setLayoutParams(hLp);
        handoffResumeBanner.setVisibility(View.GONE);

        TextView tvHandoffHint = new TextView(this);
        tvHandoffHint.setText("正在等你完成登录或验证");
        tvHandoffHint.setTextSize(12.5f);
        tvHandoffHint.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        handoffResumeBanner.addView(tvHandoffHint);

        btnHandoffContinue = makeActionBtn("已弄好，继续", theme != null ? theme.primaryBtnBg : "#111214",
                theme != null ? theme.primaryBtnFg : "#FFFFFF");
        btnHandoffContinue.setTextSize(12f);
        applyBtnHeightSpec(btnHandoffContinue, 32, 12, 5);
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
                    "我已弄好，让电脑继续",
                    false,
                    false,
                    false,
                    true);
        });
        handoffResumeBanner.addView(btnHandoffContinue);
        bannerHost.addView(handoffResumeBanner, insertIdx + 2);

        realtimeApprovalContainer = new LinearLayout(this);
        realtimeApprovalContainer.setOrientation(LinearLayout.VERTICAL);
        realtimeApprovalContainer.setVisibility(View.GONE);
        bannerHost.addView(realtimeApprovalContainer, insertIdx + 3);

        // 3. 顶栏下方极轻单行「多宿主切换条」（仅在连上电脑或已有主机时显示，裸机完全 GONE 0px 占位）
        engineHostStrip = new LinearLayout(this);
        engineHostStrip.setOrientation(LinearLayout.HORIZONTAL);
        engineHostStrip.setBaselineAligned(false);
        engineHostStrip.setGravity(Gravity.CENTER_VERTICAL);
        engineHostStrip.setPadding(dp(12), dp(6), dp(10), dp(6));
        LinearLayout.LayoutParams hsLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hsLp.setMargins(dp(14), dp(6), dp(14), dp(2));
        engineHostStrip.setLayoutParams(hsLp);
        engineHostStrip.setVisibility(View.GONE);

        engineHostDot = new View(this);
        int hDotPx = dp(6);
        LinearLayout.LayoutParams hdLp = new LinearLayout.LayoutParams(hDotPx, hDotPx);
        hdLp.setMarginEnd(dp(7));
        engineHostDot.setLayoutParams(hdLp);
        engineHostStrip.addView(engineHostDot);

        tvEngineChannelBadge = new TextView(this);
        tvEngineChannelBadge.setText("已连电脑");
        tvEngineChannelBadge.setTextSize(12f);
        tvEngineChannelBadge.setSingleLine(true);
        tvEngineChannelBadge.setEllipsize(TextUtils.TruncateAt.END);
        tvEngineChannelBadge.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        engineHostStrip.addView(tvEngineChannelBadge);

        engineHostChipBtn = new LinearLayout(this);
        engineHostChipBtn.setOrientation(LinearLayout.HORIZONTAL);
        engineHostChipBtn.setBaselineAligned(false);
        engineHostChipBtn.setGravity(Gravity.CENTER_VERTICAL);
        engineHostChipBtn.setPadding(dp(10), dp(4), dp(8), dp(4));
        engineHostChipBtn.setMinimumHeight(dp(28));
        engineHostChipBtn.setClickable(true);
        engineHostChipBtn.setFocusable(true);

        tvEngineHostChipLabel = new TextView(this);
        tvEngineHostChipLabel.setText("自动分派 ▾");
        tvEngineHostChipLabel.setTextSize(11.8f);
        tvEngineHostChipLabel.setTypeface(null, Typeface.BOLD);
        tvEngineHostChipLabel.setSingleLine(true);
        tvEngineHostChipLabel.setEllipsize(TextUtils.TruncateAt.END);
        engineHostChipBtn.addView(tvEngineHostChipLabel);
        engineHostChipBtn.setOnClickListener(v -> showAgentHostSwitcherDialog());

        LinearLayout.LayoutParams chipLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        chipLp.setMarginStart(dp(8));
        engineHostStrip.addView(engineHostChipBtn, chipLp);
        bannerHost.addView(engineHostStrip, insertIdx);

        // 4. 对话流底部原生「一键拍板卡片容器」与「克制单行可折叠进度条」（紧贴输入框上方，不遮挡消息）
        int composerIdx = composerWrap != null ? bannerHost.indexOfChild(composerWrap) : bannerHost.getChildCount();
        if (composerIdx < 0) composerIdx = bannerHost.getChildCount();

        engineQuestionsContainer = new LinearLayout(this);
        engineQuestionsContainer.setOrientation(LinearLayout.VERTICAL);
        engineQuestionsContainer.setVisibility(View.GONE);
        LinearLayout.LayoutParams eqLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        eqLp.setMargins(dp(14), dp(4), dp(14), dp(4));
        bannerHost.addView(engineQuestionsContainer, composerIdx, eqLp);

        compactProgressBar = new LinearLayout(this);
        compactProgressBar.setOrientation(LinearLayout.HORIZONTAL);
        compactProgressBar.setBaselineAligned(false);
        compactProgressBar.setGravity(Gravity.CENTER_VERTICAL);
        compactProgressBar.setPadding(dp(12), dp(7), dp(12), dp(7));
        compactProgressBar.setVisibility(View.GONE);

        compactProgressDot = new View(this);
        int cpDotPx = dp(6);
        LinearLayout.LayoutParams cpDotLp = new LinearLayout.LayoutParams(cpDotPx, cpDotPx);
        cpDotLp.setMarginEnd(dp(8));
        compactProgressBar.addView(compactProgressDot, cpDotLp);

        tvCompactProgressSummary = new TextView(this);
        tvCompactProgressSummary.setText("正在处理中 · 已用 0 秒");
        tvCompactProgressSummary.setTextSize(12f);
        tvCompactProgressSummary.setSingleLine(true);
        tvCompactProgressSummary.setEllipsize(TextUtils.TruncateAt.END);
        tvCompactProgressSummary.setLayoutParams(new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        compactProgressBar.addView(tvCompactProgressSummary);

        tvCompactProgressToggle = new TextView(this);
        tvCompactProgressToggle.setText("展开");
        tvCompactProgressToggle.setTextSize(11.8f);
        tvCompactProgressToggle.setTypeface(null, Typeface.BOLD);
        tvCompactProgressToggle.setPadding(dp(8), dp(2), dp(2), dp(2));
        compactProgressBar.addView(tvCompactProgressToggle);

        View.OnClickListener toggleCompactDetail = v -> {
            if (compactProgressDetailBox == null) return;
            boolean open = compactProgressDetailBox.getVisibility() != View.VISIBLE;
            compactProgressDetailBox.setVisibility(open ? View.VISIBLE : View.GONE);
            if (tvCompactProgressToggle != null) {
                tvCompactProgressToggle.setText(open ? "收起" : "展开");
            }
        };
        compactProgressBar.setOnClickListener(toggleCompactDetail);
        tvCompactProgressToggle.setOnClickListener(toggleCompactDetail);

        LinearLayout.LayoutParams cpbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cpbLp.setMargins(dp(14), dp(2), dp(14), dp(4));
        bannerHost.addView(compactProgressBar, composerIdx + 1, cpbLp);

        compactProgressDetailBox = new LinearLayout(this);
        compactProgressDetailBox.setOrientation(LinearLayout.VERTICAL);
        compactProgressDetailBox.setPadding(dp(12), dp(8), dp(12), dp(8));
        compactProgressDetailBox.setVisibility(View.GONE);

        tvCompactProgressDetail = new TextView(this);
        tvCompactProgressDetail.setText("正在与外骨骼引擎通信");
        tvCompactProgressDetail.setTextSize(11.8f);
        tvCompactProgressDetail.setLineSpacing(dp(2), 1.0f);
        compactProgressDetailBox.addView(tvCompactProgressDetail);

        LinearLayout.LayoutParams cpdbLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        cpdbLp.setMargins(dp(14), 0, dp(14), dp(6));
        bannerHost.addView(compactProgressDetailBox, composerIdx + 2, cpdbLp);

        syncActiveRealtimeApprovalsUi();
        styleOverlayBanners();
    }

    private void showCompactProgressBar(String baseSummary, String detail) {
        compactProgressBaseText = (baseSummary != null && !baseSummary.trim().isEmpty())
                ? MonoIcons.stripColorEmoji(baseSummary).trim()
                : "正在处理中";
        if (!compactProgressActive) {
            compactProgressStartedMs = System.currentTimeMillis();
            compactProgressActive = true;
            compactProgressHandler.removeCallbacks(compactProgressTickRunnable);
            compactProgressHandler.postDelayed(compactProgressTickRunnable, 1000L);
        }
        if (tvCompactProgressDetail != null) {
            String cleanDetail = MonoIcons.stripColorEmoji(detail != null ? detail.trim() : "");
            tvCompactProgressDetail.setText(!cleanDetail.isEmpty() ? cleanDetail : "任务正在进行，完成后会自动显示在对话中。");
        }
        updateCompactProgressElapsedText();
        if (compactProgressBar != null) {
            compactProgressBar.setVisibility(View.VISIBLE);
        }
    }

    private void updateCompactProgressElapsedText() {
        if (tvCompactProgressSummary == null || !compactProgressActive) return;
        long sec = Math.max(0L, (System.currentTimeMillis() - compactProgressStartedMs) / 1000L);
        tvCompactProgressSummary.setText(compactProgressBaseText + " · 已用 " + sec + " 秒");
    }

    private void hideCompactProgressBar() {
        stopCompactProgressTicker();
        if (compactProgressBar != null) compactProgressBar.setVisibility(View.GONE);
        if (compactProgressDetailBox != null) compactProgressDetailBox.setVisibility(View.GONE);
        if (tvCompactProgressToggle != null) tvCompactProgressToggle.setText("展开");
    }

    private void stopCompactProgressTicker() {
        compactProgressActive = false;
        compactProgressHandler.removeCallbacks(compactProgressTickRunnable);
    }

    private void updateEngineHostStripUi(ConnectionStateEngine.Snapshot snap) {
        if (engineHostStrip == null || tvEngineChannelBadge == null || tvEngineHostChipLabel == null || theme == null) {
            return;
        }
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(this);
        if (AutoStealthGuard.isLevel1ManualStealthActive(this) || activeHost == null) {
            engineHostStrip.setVisibility(View.GONE);
            return;
        }
        boolean connected = snap != null && snap.isEngineConnected();
        if (!connected && cachedEngineHosts.isEmpty() && !activeHost.hasAnyEndpoint()) {
            engineHostStrip.setVisibility(View.GONE);
            return;
        }
        engineHostStrip.setVisibility(View.VISIBLE);

        String channelLbl = connected
                ? (snap.engineChannelLabel.isEmpty() ? activeHost.channelDisplayLabel() : snap.engineChannelLabel)
                : activeHost.channelDisplayLabel();
        tvEngineChannelBadge.setText(ConnectionStateEngine.formatDedupedPill(channelLbl, activeHost.hostName));

        String chipName = ExoHostProfileStore.resolvePreferredAgentHostDisplayName(
                activeHost.selectedAgentHostId,
                activeHost.selectedAgentHostName,
                cachedEngineHosts);
        tvEngineHostChipLabel.setText(chipName + " ▾");

        if (engineHostDot != null) {
            GradientDrawable d = new GradientDrawable();
            d.setShape(GradientDrawable.OVAL);
            String dotHex = connected
                    ? ThemeManager.SEMANTIC_GREEN
                    : (activeHost.hasRemoteEngine() || (snap != null && snap.usbTunnelReady)
                            ? ThemeManager.SEMANTIC_AMBER
                            : theme.textMuted);
            d.setColor(ThemeManager.parseColorSafe(dotHex, Color.GRAY));
            engineHostDot.setBackground(d);
        }
        styleOverlayBanners();
    }

    static final class ChannelSyncState {
        final boolean usbConnected;
        final boolean desktopConnected;
        final boolean remoteEngineOnline;

        ChannelSyncState(boolean usbConnected, boolean desktopConnected, boolean remoteEngineOnline) {
            this.usbConnected = usbConnected;
            this.desktopConnected = desktopConnected;
            this.remoteEngineOnline = remoteEngineOnline;
        }
    }

    /**
     * F2 通道切换缓存同步纯函数（纯 JVM 可单测）：
     * 当从 USB 故障转移到 REMOTE 或 LAN 通信成功时，立即清除旧的 usbConnected 标志，
     * 避免顶栏胶囊与主机条继续滞留「USB 直连」。
     */
    static ChannelSyncState reconcileChannelCacheAfterEngineSuccess(
            boolean prevUsbCached,
            boolean prevDesktopCached,
            boolean prevRemoteCached,
            String channelUsed
    ) {
        String ch = channelUsed != null ? channelUsed.trim().toUpperCase(Locale.ROOT) : "";
        if (ExoHostProfileStore.CHANNEL_USB.equals(ch)) {
            return new ChannelSyncState(true, true, false);
        }
        if (ExoHostProfileStore.CHANNEL_REMOTE.equals(ch)) {
            return new ChannelSyncState(false, false, true);
        }
        if (ExoHostProfileStore.CHANNEL_LAN.equals(ch)) {
            return new ChannelSyncState(false, true, false);
        }
        return new ChannelSyncState(prevUsbCached, prevDesktopCached, prevRemoteCached);
    }

    static boolean shouldTriggerResumeEngineSync(
            boolean hasSavedEngineConfig,
            boolean networkReachable,
            boolean offlineDemoActive,
            boolean stealthActive,
            long nowMs,
            long lastSuccessMs,
            long debounceMs
    ) {
        if (!hasSavedEngineConfig || !networkReachable || offlineDemoActive || stealthActive) {
            return false;
        }
        long safeDebounce = Math.max(0L, debounceMs);
        return lastSuccessMs <= 0L
                || nowMs < lastSuccessMs
                || (nowMs - lastSuccessMs) >= safeDebounce;
    }

    private static boolean isGeneralNetworkConnected(Context ctx) {
        if (ctx == null) return false;
        try {
            android.net.ConnectivityManager cm = (android.net.ConnectivityManager)
                    ctx.getApplicationContext().getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return true;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                android.net.Network active = cm.getActiveNetwork();
                if (active == null) return false;
                android.net.NetworkCapabilities caps = cm.getNetworkCapabilities(active);
                if (caps == null) return false;
                return caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET);
            }
            @SuppressWarnings("deprecation")
            android.net.NetworkInfo info = cm.getActiveNetworkInfo();
            return info != null && info.isConnected();
        } catch (Throwable ignored) {
            return true;
        }
    }

    private boolean isAnyEngineChannelReachable(Context ctx, ExoHostProfileStore.HostProfile host) {
        if (ctx == null || host == null) return false;
        if (ExoRemoteClient.isUsbDirectDetected() || host.hasUsb()) {
            return true;
        }
        if (host.hasLan() && (WirelessAdbPairer.isWifiConnected(ctx)
                || ExoRemoteClient.isMobileHotspotActive(ctx))) {
            return true;
        }
        return host.hasRemoteEngine() && isGeneralNetworkConnected(ctx);
    }

    private void syncSelectedAgentHostDisplayNameFromLiveHosts(
            ExoHostProfileStore.HostProfile activeHost,
            List<ExoRemoteClient.AgentHostInfo> liveHosts
    ) {
        if (activeHost == null) return;
        String resolvedName = ExoHostProfileStore.resolvePreferredAgentHostDisplayName(
                activeHost.selectedAgentHostId,
                activeHost.selectedAgentHostName,
                liveHosts);
        if (!resolvedName.isEmpty() && !resolvedName.equals(activeHost.selectedAgentHostName)) {
            ExoHostProfileStore.updateSelectedAgentHost(
                    getApplicationContext(),
                    activeHost.hostId,
                    activeHost.selectedAgentHostId,
                    resolvedName);
        }
    }

    private void applySuccessfulEngineStatusOnUiThread(ExoRemoteClient.EngineStatusResult status) {
        if (status == null || !status.ok) return;
        applyEngineChannelSuccess(status.channelUsed);
        if (status.taskGlass != null && status.taskGlass.active) {
            String actor = !status.taskGlass.hostName.isEmpty()
                    ? status.taskGlass.hostName : "电脑引擎";
            String sum = !status.taskGlass.summary.isEmpty()
                    ? status.taskGlass.summary : ("正在由 " + actor + " 处理");
            showCompactProgressBar(sum, status.taskGlass.detail);
            ExoNotificationSync.showTaskProgress(
                    getApplicationContext(),
                    "engine_status",
                    sum,
                    status.taskGlass.detail,
                    status.taskGlass.progressMax,
                    status.taskGlass.progressCurrent,
                    status.taskGlass.progressMax <= 0);
        } else if (!offlineDemoController.isActive()) {
            ExoNotificationSync.cancelTaskProgress(getApplicationContext(), "engine_status");
        }
        reconcileEngineQuestionsWithServer(
                status.questions, status.recentlyResolvedApprovals);
    }

    private void triggerSilentEngineStatusSyncOnResume() {
        if (isFinishing() || isDestroyed() || !activityVisible) return;
        final Context app = getApplicationContext();
        final ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(app);
        boolean hasSavedEngineConfig = activeHost != null
                && (activeHost.hasAnyEndpoint() || ExoRemoteClient.isUsbDirectDetected());
        boolean networkReachable = isAnyEngineChannelReachable(app, activeHost);
        boolean stealth = AutoStealthGuard.isLevel1ManualStealthActive(this);
        long nowMs = System.currentTimeMillis();
        if (!shouldTriggerResumeEngineSync(
                hasSavedEngineConfig,
                networkReachable,
                offlineDemoController.isActive(),
                stealth,
                nowMs,
                lastEngineStatusSuccessMs,
                RESUME_ENGINE_SYNC_DEBOUNCE_MS)) {
            return;
        }
        if (!resumeEngineStatusSyncInFlight.compareAndSet(false, true)) {
            return;
        }
        new Thread(() -> {
            try {
                ExoRemoteClient.EngineStatusResult st = ExoRemoteClient.fetchEngineStatus(app, activeHost);
                if (st.ok) {
                    lastEngineStatusSuccessMs = System.currentTimeMillis();
                    if (!st.hosts.isEmpty()) {
                        cachedEngineHosts = st.hosts;
                        syncSelectedAgentHostDisplayNameFromLiveHosts(activeHost, st.hosts);
                    }
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || offlineDemoController.isActive()) return;
                        applySuccessfulEngineStatusOnUiThread(st);
                    });
                } else {
                    boolean lanCapableNow = WirelessAdbPairer.isWifiConnected(app)
                            || ExoRemoteClient.isMobileHotspotActive(app);
                    if (lanCapableNow && !offlineDemoController.isActive()
                            && !AutoStealthGuard.isLevel1ManualStealthActive(app)) {
                        runOnUiThread(() -> {
                            if (isFinishing() || isDestroyed() || !activityVisible) return;
                            probeDesktopConnectionStatusAsync();
                        });
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                resumeEngineStatusSyncInFlight.set(false);
            }
        }, "sm-resume-engine-sync").start();
    }

    private void applyEngineChannelSuccess(String channelUsed) {
        ChannelSyncState next = reconcileChannelCacheAfterEngineSuccess(
                usbConnectedCached, desktopConnectedCached, remoteEngineOnlineCached, channelUsed);
        usbConnectedCached = next.usbConnected;
        desktopConnectedCached = next.desktopConnected;
        remoteEngineOnlineCached = next.remoteEngineOnline;
        if (!usbConnectedCached) {
            ExoRemoteClient.clearUsbDirectCache();
        }
        updateTopConnectionPill();
        renderAssembledDeck(Collections.emptySet());
        refreshDrawerData();
    }

    private void reconcileEngineQuestionsWithServer(
            List<ExoRemoteClient.EngineQuestion> serverQuestions,
            List<String> recentlyResolvedApprovals
    ) {
        if (offlineDemoController.isActive()) return;
        List<String> localIds = new ArrayList<>();
        for (ExoRemoteClient.EngineQuestion q : activeEngineQuestions) {
            if (q != null && !q.questionId.isEmpty()) localIds.add(q.questionId);
        }
        java.util.Set<String> resolvedIds = ExoNotificationSync.reconcileDesktopApprovals(
                getApplicationContext(), localIds, serverQuestions, recentlyResolvedApprovals);
        if (!resolvedIds.isEmpty()) {
            for (int i = activeEngineQuestions.size() - 1; i >= 0; i--) {
                ExoRemoteClient.EngineQuestion cur = activeEngineQuestions.get(i);
                if (cur != null && resolvedIds.contains(cur.questionId)) {
                    activeEngineQuestions.remove(i);
                }
            }
        }
        if (serverQuestions != null && !serverQuestions.isEmpty()) {
            mergeAndRenderEngineQuestions(serverQuestions);
        } else {
            renderEngineQuestionsUi();
        }
    }

    private void mergeAndRenderEngineQuestions(List<ExoRemoteClient.EngineQuestion> incoming) {
        if (incoming == null) return;
        for (ExoRemoteClient.EngineQuestion q : incoming) {
            if (q == null || q.questionId.isEmpty()) continue;
            boolean exists = false;
            for (int i = 0; i < activeEngineQuestions.size(); i++) {
                if (q.questionId.equals(activeEngineQuestions.get(i).questionId)) {
                    activeEngineQuestions.set(i, q);
                    exists = true;
                    break;
                }
            }
            if (!exists) activeEngineQuestions.add(q);
        }
        renderEngineQuestionsUi();
    }

    private void renderEngineQuestionsUi() {
        if (engineQuestionsContainer == null || theme == null) return;
        engineQuestionsContainer.removeAllViews();
        if (activeEngineQuestions.isEmpty()) {
            engineQuestionsContainer.setVisibility(View.GONE);
            return;
        }
        engineQuestionsContainer.setVisibility(View.VISIBLE);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int amberText = ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY);

        for (final ExoRemoteClient.EngineQuestion q : new ArrayList<>(activeEngineQuestions)) {
            LinearLayout card = makeCard(theme.surface, ThemeManager.SEMANTIC_AMBER, 14);
            card.setPadding(dp(13), dp(11), dp(13), dp(11));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = dp(6);
            card.setLayoutParams(clp);

            TextView tvTag = new TextView(this);
            String hostPrefix = !q.hostName.isEmpty() ? ("待你拍板 · " + q.hostName) : "待你拍板";
            tvTag.setText(hostPrefix);
            tvTag.setTextColor(amberText);
            tvTag.setTextSize(11.2f);
            tvTag.setTypeface(null, Typeface.BOLD);
            card.addView(tvTag);

            TextView tvQ = new TextView(this);
            tvQ.setText(!q.title.isEmpty() ? q.title : "电脑引擎正在等你确认下一步");
            tvQ.setTextColor(textPrimary);
            tvQ.setTextSize(13.2f);
            tvQ.setTypeface(null, Typeface.BOLD);
            tvQ.setPadding(0, dp(4), 0, dp(2));
            card.addView(tvQ);

            if (!q.detail.isEmpty()) {
                TextView tvD = new TextView(this);
                tvD.setText(q.detail);
                tvD.setTextColor(textSub);
                tvD.setTextSize(12f);
                tvD.setPadding(0, 0, 0, dp(8));
                card.addView(tvD);
            }

            LinearLayout optRow = new LinearLayout(this);
            optRow.setOrientation(LinearLayout.HORIZONTAL);
            optRow.setBaselineAligned(false);
            optRow.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams orLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            orLp.topMargin = dp(6);
            optRow.setLayoutParams(orLp);

            int maxOpts = Math.min(3, q.options.size());
            for (int i = 0; i < maxOpts; i++) {
                final String choice = q.options.get(i);
                boolean isPrimary = (i == 0);
                addFlexBtn(optRow, choice,
                        isPrimary ? theme.primaryBtnBg : theme.bg,
                        isPrimary ? theme.primaryBtnFg : theme.textPrimary,
                        v -> submitEngineQuestionChoiceAsync(q, choice));
            }
            card.addView(optRow);
            engineQuestionsContainer.addView(card);
        }
    }

    private void submitEngineQuestionChoiceAsync(final ExoRemoteClient.EngineQuestion q, final String choice) {
        if (q == null || q.questionId.isEmpty()) return;
        if (offlineDemoController.isActive() && OfflineDemoController.DEMO_QUESTION_ID.equals(q.questionId)) {
            handleOfflineDemoApprovalClick(choice);
            return;
        }
        toast("正在提交：" + choice);
        new Thread(() -> {
            ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(getApplicationContext());
            ExoRemoteClient.EngineApprovalResult res = ExoRemoteClient.submitEngineApproval(
                    getApplicationContext(), host, q.questionId, choice, "");
            if (res.ok) {
                ExoNotificationSync.cancelApprovalNotification(getApplicationContext(), q.questionId);
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (res.ok) {
                    for (int i = activeEngineQuestions.size() - 1; i >= 0; i--) {
                        if (q.questionId.equals(activeEngineQuestions.get(i).questionId)) {
                            activeEngineQuestions.remove(i);
                        }
                    }
                    renderEngineQuestionsUi();
                    toast(!res.message.isEmpty() ? res.message : ("已提交选择：" + choice));
                } else {
                    toastLong("提交未成功，请检查电脑连接后重试");
                }
            });
        }, "sm-engine-approve").start();
    }

    /**
     * 纯函数构建多宿主切换器条目（严格动态开放、零硬编码宿主名、零离线假绿灯）：
     * - 第 1 项固定为「自动分派」，在线状态严格跟随 engineConnected 真值；
     * - 其余条目全部来自外骨骼引擎实时接口 /api/exoskeleton/mobile/hosts 返回值，未连上绝不伪造静态宿主。
     */
    static List<ExoRemoteClient.AgentHostInfo> buildDynamicHostSwitcherItems(
            boolean engineConnected,
            List<ExoRemoteClient.AgentHostInfo> liveHosts
    ) {
        List<ExoRemoteClient.AgentHostInfo> items = new ArrayList<>();
        items.add(new ExoRemoteClient.AgentHostInfo(
                ExoHostProfileStore.DEFAULT_AGENT_HOST_ID,
                ExoHostProfileStore.DEFAULT_AGENT_HOST_NAME,
                engineConnected,
                Collections.singletonList("由电脑外骨骼引擎按当前在线宿主自动路由"),
                "智能调度",
                engineConnected ? "在线" : "未连电脑"));
        if (liveHosts != null) {
            for (ExoRemoteClient.AgentHostInfo h : liveHosts) {
                if (h != null && !h.hostId.isEmpty()
                        && !ExoHostProfileStore.DEFAULT_AGENT_HOST_ID.equalsIgnoreCase(h.hostId)) {
                    items.add(h);
                }
            }
        }
        return items;
    }

    /**
     * 主界面原生竖屏「多宿主切换器」弹窗：
     * 完全动态开放，仅展示「自动分派」及外骨骼引擎实时接口返回的所有在线宿主，绝不写死任何单一宿主，绝不画离线假绿灯。
     */
    private void showAgentHostSwitcherDialog() {
        final ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(this);
        if (activeHost == null) {
            showPairConnectDialog();
            return;
        }
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int borderStrong = ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        int greenColor = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN);
        int amberColor = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, Color.GRAY);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(10));
        scroll.addView(box);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("选择执行宿主");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(16f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        box.addView(tvTitle);

        TextView tvSub = new TextView(this);
        tvSub.setText("当前电脑：" + activeHost.hostName + " · 切换后对话继续在本页原生展示");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, dp(4), 0, dp(12));
        box.addView(tvSub);

        final LinearLayout listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        box.addView(listContainer);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        final Runnable[] renderRef = new Runnable[1];

        final java.util.function.Consumer<Boolean> refreshHostsFromEngine = showFeedbackToast -> {
            new Thread(() -> {
                ExoRemoteClient.EngineHostsResult hr =
                        ExoRemoteClient.fetchEngineHosts(getApplicationContext(), activeHost);
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (hr.ok) {
                        cachedEngineHosts = hr.hosts;
                        syncSelectedAgentHostDisplayNameFromLiveHosts(activeHost, hr.hosts);
                        applyEngineChannelSuccess(hr.channelUsed);
                        if (showFeedbackToast) {
                            toast(hr.hosts.isEmpty()
                                    ? "已连上电脑引擎，当前暂无额外在线宿主"
                                    : ("已刷新 " + hr.hosts.size() + " 个在线宿主"));
                        }
                    } else if (showFeedbackToast) {
                        toast("暂未连上电脑外骨骼引擎，请先确认电脑已连接");
                    }
                    if (dlgRef[0] != null && dlgRef[0].isShowing() && renderRef[0] != null) {
                        renderRef[0].run();
                    }
                });
            }, "sm-fetch-hosts").start();
        };

        renderRef[0] = () -> {
            listContainer.removeAllViews();
            ExoHostProfileStore.HostProfile curHost = ExoHostProfileStore.getActiveHost(this);
            String curAgentId = curHost != null ? curHost.selectedAgentHostId : ExoHostProfileStore.DEFAULT_AGENT_HOST_ID;
            ConnectionStateEngine.Snapshot liveSnap = captureCurrentConnectionSnapshot();
            boolean connectedNow = liveSnap.isEngineConnected();

            List<ExoRemoteClient.AgentHostInfo> items =
                    buildDynamicHostSwitcherItems(connectedNow, connectedNow ? cachedEngineHosts : Collections.emptyList());

            for (final ExoRemoteClient.AgentHostInfo item : items) {
                boolean selected = item.hostId.equalsIgnoreCase(curAgentId);
                boolean isAutoRow = ExoHostProfileStore.DEFAULT_AGENT_HOST_ID.equalsIgnoreCase(item.hostId);
                LinearLayout row = new LinearLayout(this);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(dp(13), dp(11), dp(13), dp(11));
                GradientDrawable rbg = new GradientDrawable();
                rbg.setColor(selected ? bgColor : surfaceColor);
                rbg.setStroke(selected ? Math.max(2, dp(1)) : Math.max(1, dp(1) / 2),
                        selected ? borderStrong : borderColor);
                rbg.setCornerRadius(dp(12));
                row.setBackground(rbg);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = dp(8);
                row.setLayoutParams(rlp);

                LinearLayout top = new LinearLayout(this);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setBaselineAligned(false);
                top.setGravity(Gravity.CENTER_VERTICAL);

                // 严格按实时真值着色：在线且可调用才亮绿点；离线态一律琥珀/灰点，绝不画假绿灯
                View dot = new View(this);
                int dotPx = dp(7);
                GradientDrawable dotBg = new GradientDrawable();
                dotBg.setShape(GradientDrawable.OVAL);
                int dotColor = item.callable
                        ? greenColor
                        : (isAutoRow ? amberColor : textMuted);
                dotBg.setColor(dotColor);
                dot.setBackground(dotBg);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dotPx, dotPx);
                dlp.setMarginEnd(dp(8));
                top.addView(dot, dlp);

                TextView tvName = new TextView(this);
                tvName.setText(item.hostName);
                tvName.setTextColor(textPrimary);
                tvName.setTextSize(14f);
                tvName.setTypeface(null, Typeface.BOLD);
                tvName.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                top.addView(tvName);

                TextView tvState = new TextView(this);
                String stText;
                if (selected) {
                    stText = connectedNow ? "当前使用" : "当前默认";
                } else {
                    stText = !item.status.isEmpty() ? item.status : (item.callable ? "在线" : "离线");
                }
                tvState.setText(stText);
                tvState.setTextColor(selected ? textPrimary : textMuted);
                tvState.setTextSize(11.5f);
                tvState.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
                top.addView(tvState);
                row.addView(top);

                String subMeta = ExoRemoteClient.formatHostSubtitle(item);
                if (!subMeta.isEmpty()) {
                    TextView tvMeta = new TextView(this);
                    tvMeta.setText(subMeta);
                    tvMeta.setTextColor(textSub);
                    tvMeta.setTextSize(11.8f);
                    tvMeta.setPadding(dp(15), dp(4), 0, 0);
                    row.addView(tvMeta);
                }

                row.setOnClickListener(v -> {
                    String chosenName = ExoHostProfileStore.resolvePreferredAgentHostDisplayName(
                            item.hostId, item.hostName, cachedEngineHosts);
                    ExoHostProfileStore.updateSelectedAgentHost(
                            MainActivity.this, activeHost.hostId, item.hostId, chosenName);
                    updateTopConnectionPill();
                    toast("已切换为：" + chosenName);
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                });
                listContainer.addView(row);
            }

            // 尚未连上或暂未拉取到额外宿主列表时：诚实展示动态提示卡 + 「刷新在线宿主」按钮，绝不写死静态宿主名
            if (items.size() == 1) {
                LinearLayout emptyBox = new LinearLayout(this);
                emptyBox.setOrientation(LinearLayout.VERTICAL);
                emptyBox.setPadding(dp(13), dp(11), dp(13), dp(11));
                emptyBox.setBackground(makeDashedCardBg(surfaceColor, borderColor, 12));
                LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                eLp.topMargin = dp(2);
                emptyBox.setLayoutParams(eLp);

                TextView tvEmptyTip = new TextView(this);
                tvEmptyTip.setText("连上电脑外骨骼引擎后，将自动列出该电脑上已接入的所有 AI 宿主与工具。");
                tvEmptyTip.setTextColor(textSub);
                tvEmptyTip.setTextSize(12f);
                tvEmptyTip.setLineSpacing(dp(2), 1.0f);
                emptyBox.addView(tvEmptyTip);

                Button btnRefreshHosts = makeActionBtn("刷新在线宿主", theme.bg, theme.textPrimary);
                btnRefreshHosts.setTextSize(12f);
                applyBtnHeightSpec(btnRefreshHosts, 34, 12, 5);
                LinearLayout.LayoutParams rfLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rfLp.topMargin = dp(9);
                btnRefreshHosts.setLayoutParams(rfLp);
                btnRefreshHosts.setOnClickListener(v -> {
                    toast("正在刷新在线宿主…");
                    refreshHostsFromEngine.accept(true);
                });
                emptyBox.addView(btnRefreshHosts);
                listContainer.addView(emptyBox);
            }
        };

        renderRef[0].run();
        refreshHostsFromEngine.accept(false);

        dlgRef[0] = showThemedDialog(createThemedDialogBuilder()
                .setView(scroll)
                .setNeutralButton("连接管理", (d, w) -> showPairConnectDialog())
                .setNegativeButton("关闭", null));
    }

    /**
     * 极简外部网页书签（仅收容于 设置 → 进阶选项，不在主界面与连接弹窗露出）。
     */
    private void showExternalWebBookmarkDialog() {
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int inputBgColor = ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(8));

        TextView tvHead = new TextView(this);
        tvHead.setText("外部网页书签");
        tvHead.setTextColor(textPrimary);
        tvHead.setTextSize(15.5f);
        tvHead.setTypeface(null, Typeface.BOLD);
        box.addView(tvHead);

        TextView tvSub = new TextView(this);
        tvSub.setText("仅用于保存备用网页入口；日常连接电脑请在「连接我的电脑」使用原生加密引擎。");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, dp(4), 0, dp(10));
        box.addView(tvSub);

        RemoteWebChannelManager.Config cur = RemoteWebChannelManager.loadConfig(this);
        final EditText etUrl = makeStyledEdit(cur.url, "https://...", false);
        box.addView(etUrl);

        final EditText etLabel = makeStyledEdit(
                RemoteWebChannelManager.DEFAULT_LABEL.equals(cur.label) ? "" : cur.label,
                "书签名称（选填）", false);
        LinearLayout.LayoutParams lpLbl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpLbl.topMargin = dp(8);
        box.addView(etLabel, lpLbl);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setBaselineAligned(false);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = dp(10);
        btnRow.setLayoutParams(brLp);

        addFlexBtn(btnRow, "保存书签", theme.surface, theme.textPrimary, v -> {
            String valid = RemoteWebChannelManager.sanitizeAndValidateUrl(etUrl.getText().toString().trim());
            if (valid.isEmpty()) {
                toast("请输入以 https:// 开头的有效网址");
                return;
            }
            RemoteWebChannelManager.saveConfig(this, valid, resolveRemoteChannelLabel(etLabel.getText().toString()), false, cur.preferredBrowserPackage);
            toast("已保存网页书签");
            if (dlgRef[0] != null) dlgRef[0].dismiss();
        });
        addFlexBtn(btnRow, "浏览器打开", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            String valid = RemoteWebChannelManager.sanitizeAndValidateUrl(etUrl.getText().toString().trim());
            if (valid.isEmpty()) {
                toast("请先填写有效网址");
                return;
            }
            RemoteWebChannelManager.saveConfig(this, valid, resolveRemoteChannelLabel(etLabel.getText().toString()), false, cur.preferredBrowserPackage);
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            if (!RemoteWebChannelManager.openInCustomTab(this, valid, theme.isDark, cur.preferredBrowserPackage)) {
                toastLong("未能拉起本机浏览器");
            }
        });
        box.addView(btnRow);

        dlgRef[0] = showThemedDialog(createThemedDialogBuilder()
                .setView(box)
                .setNeutralButton("清空", (d, w) -> {
                    RemoteWebChannelManager.clearConfig(this);
                    toast("已清空外部网页书签");
                })
                .setNegativeButton("关闭", null));
    }

    /**
     * 解析并导入 exo://pair?... / JSON / 远程引擎地址，立刻切换为活跃主机并触发原生引擎连通性检测。
     */
    private boolean importExoPairUriAndConnect(String rawText, boolean showFeedbackToast) {
        ExoE2eeCrypto.PairPayload parsed = ExoE2eeCrypto.parsePairUri(rawText);
        if (parsed == null || !parsed.ok) {
            if (showFeedbackToast) {
                toastLong(parsed != null && !parsed.error.isEmpty()
                        ? parsed.error
                        : "未识别到有效的配对链接或远程地址");
            }
            return false;
        }
        if ("pair_code".equals(parsed.sourceKind)) {
            submitDesktopSixDigitCodeAsync(exoDiscoveredTargetUrl, parsed.pairCode);
            return true;
        }
        ExoHostProfileStore.HostProfile imported = ExoHostProfileStore.importPairPayload(this, parsed, true);
        if (imported == null) {
            if (showFeedbackToast) toastLong("导入电脑配置失败，请重试");
            return false;
        }
        if (!AutoStealthGuard.isLevel1ManualStealthActive(this)) {
            ExoRemoteClient.startOrEnsureMobileWorkerLoop(getApplicationContext());
        }
        updateTopConnectionPill();
        refreshDrawerData();
        if (showFeedbackToast) {
            String suffix = imported.hasE2ee() ? "（端到端加密已就绪）" : "";
            toast("已导入主机「" + imported.hostName + "」" + suffix + "，正在测试连接…");
        }
        testHostConnectionAsync(imported, false);
        return true;
    }

    private void showPasteExoPairDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(14), dp(18), dp(8));

        TextView tvTip = new TextView(this);
        tvTip.setText("粘贴电脑端外骨骼引擎复制的 exo://pair?... 配对链接、配置 JSON 或远程引擎地址。");
        tvTip.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvTip.setTextSize(12f);
        tvTip.setPadding(0, 0, 0, dp(8));
        box.addView(tvTip);

        final EditText et = makeStyledEdit("", "exo://pair?v=1&d=... 或 https://...", false);
        et.setSingleLine(false);
        et.setMinLines(3);
        box.addView(et);

        showThemedDialog(createThemedDialogBuilder()
                .setTitle("粘贴配对链接")
                .setView(box)
                .setPositiveButton("导入并连接", (d, w) -> {
                    if (importExoPairUriAndConnect(et.getText().toString(), true)) {
                        refreshPairConnectDialogIfNeeded(false);
                    }
                })
                .setNegativeButton("取消", null));
    }

    /**
     * 原生「远程地址接入」弹窗：手工填写 Tailscale / IPv6 / Cloudflare 隧道地址与访问令牌，直接走原生加密通信，绝不跳浏览器。
     */
    private void showRemoteEngineManualDialog() {
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(8));
        scroll.addView(box);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("远程地址接入");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(16f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        box.addView(tvTitle);

        TextView tvDesc = new TextView(this);
        tvDesc.setText("填入电脑外骨骼引擎的 Tailscale、IPv6 或加密隧道地址，4G/5G 下直接原生加密通信，不打开网页。");
        tvDesc.setTextColor(textSub);
        tvDesc.setTextSize(12f);
        tvDesc.setPadding(0, dp(4), 0, dp(10));
        box.addView(tvDesc);

        final EditText etName = makeStyledEdit("", "电脑名称（如：书房主机）", false);
        final EditText etRemoteUrl = makeStyledEdit("", "远程引擎地址（https://... 或 Tailscale）", false);
        final EditText etToken = makeStyledEdit("", "访问令牌 Token", false);
        final EditText etE2eeKey = makeStyledEdit("", "端到端密钥 Base64（选填，推荐由配对链接导入）", false);
        final EditText etKeyId = makeStyledEdit("", "密钥 ID（8 位十六进制，选填）", false);

        LinearLayout.LayoutParams fieldLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        fieldLp.topMargin = dp(8);
        box.addView(etName);
        box.addView(etRemoteUrl, fieldLp);
        box.addView(etToken, fieldLp);
        box.addView(etE2eeKey, fieldLp);
        box.addView(etKeyId, fieldLp);

        showThemedDialog(createThemedDialogBuilder()
                .setView(scroll)
                .setPositiveButton("保存并连接", (d, w) -> {
                    String rawUrl = etRemoteUrl.getText().toString().trim();
                    String safeUrl = ExoE2eeCrypto.normalizeEngineOriginOrBase(rawUrl);
                    if (safeUrl.isEmpty()) {
                        toastLong("请输入有效的 https://、Tailscale 或局域网引擎地址");
                        return;
                    }
                    String keyB64 = etE2eeKey.getText().toString().trim();
                    String keyId = etKeyId.getText().toString().trim().toLowerCase(Locale.ROOT);
                    if (!keyB64.isEmpty() && !ExoE2eeCrypto.isValidKeyBase64(keyB64)) {
                        toastLong("端到端密钥格式无效（需 32 字节 Base64）");
                        return;
                    }
                    if (!keyId.isEmpty() && !ExoE2eeCrypto.isValidKeyId(keyId)) {
                        toastLong("密钥 ID 格式无效（需 8 位十六进制）");
                        return;
                    }
                    String name = etName.getText().toString().trim();
                    if (name.isEmpty()) {
                        String hostStr = ExoRemoteClient.extractHostFromUrlOrHost(safeUrl);
                        name = !hostStr.isEmpty() ? hostStr : "远程主机";
                    }
                    List<String> lanUrls = new ArrayList<>();
                    List<String> remoteUrls = new ArrayList<>();
                    String usbUrl = "";
                    if (ConfigManager.isUsbLoopbackUrl(safeUrl)) {
                        usbUrl = safeUrl;
                    } else if (ExoRemoteClient.isRfc1918PrivateLanHost(safeUrl)) {
                        lanUrls.add(safeUrl);
                    } else {
                        remoteUrls.add(safeUrl);
                    }
                    ExoHostProfileStore.HostProfile profile = new ExoHostProfileStore.HostProfile(
                            "",
                            name,
                            usbUrl,
                            lanUrls,
                            remoteUrls,
                            etToken.getText().toString().trim(),
                            keyB64,
                            keyId,
                            ExoHostProfileStore.DEFAULT_AGENT_HOST_ID
                    );
                    ExoHostProfileStore.HostProfile saved = ExoHostProfileStore.upsertHost(this, profile, true);
                    updateTopConnectionPill();
                    refreshDrawerData();
                    if (saved != null) {
                        toast("已保存「" + saved.hostName + "」，正在测通…");
                        testHostConnectionAsync(saved, true);
                    }
                })
                .setNegativeButton("取消", null));
    }

    private void testHostConnectionAsync(final ExoHostProfileStore.HostProfile host, final boolean reopenConnectDialogOnDone) {
        if (host == null) return;
        new Thread(() -> {
            ExoRemoteClient.probeUsbDirectEndpoint(getApplicationContext(), host);
            ExoRemoteClient.EngineStatusResult st = ExoRemoteClient.fetchEngineStatus(getApplicationContext(), host);
            boolean online = st.ok;
            boolean viaRemote = online && ExoHostProfileStore.CHANNEL_REMOTE.equals(st.channelUsed);
            if (!online && !host.token.isEmpty()) {
                ExoRemoteClient.LiveConnectionProbe legacy = ExoRemoteClient.probeLiveConnectionWithAutoHeal(getApplicationContext());
                online = legacy != null && "ONLINE".equals(legacy.status);
            }
            final boolean finalOnline = online;
            final boolean finalViaRemote = viaRemote;
            final String chLabel = st.ok
                    ? (ExoHostProfileStore.CHANNEL_USB.equals(st.channelUsed) ? "USB 有线"
                            : (ExoHostProfileStore.CHANNEL_REMOTE.equals(st.channelUsed)
                                    ? (st.encrypted ? "远程加密直连" : "远程直连")
                                    : "局域网直连"))
                    : "";
            if (st.ok) {
                lastEngineStatusSuccessMs = System.currentTimeMillis();
                if (!st.hosts.isEmpty()) {
                    cachedEngineHosts = st.hosts;
                    syncSelectedAgentHostDisplayNameFromLiveHosts(host, st.hosts);
                }
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (st.ok) {
                    applySuccessfulEngineStatusOnUiThread(st);
                } else {
                    usbConnectedCached = false;
                    desktopConnectedCached = finalOnline && !finalViaRemote;
                    remoteEngineOnlineCached = finalViaRemote;
                    updateTopConnectionPill();
                    renderAssembledDeck(Collections.emptySet());
                    refreshDrawerData();
                }
                if (finalOnline) {
                    toast("已连上「" + host.hostName + "」" + (!chLabel.isEmpty() ? (" · " + chLabel) : ""));
                    syncRemoteMemoryCardsAsync();
                    maybeTriggerFirstAiConsultantGreeting();
                } else {
                    String errTip = (st.status == 401 || st.status == 403)
                            ? "令牌校验未通过，请重新粘贴配对链接"
                            : "暂未连上「" + host.hostName + "」，请确认电脑引擎已运行";
                    toastLong(errTip);
                }
                AlertDialog dlg = activePairConnectDialogRef != null ? activePairConnectDialogRef.get() : null;
                if ((dlg != null && dlg.isShowing()) || reopenConnectDialogOnDone) {
                    showPairConnectDialog();
                }
            });
        }, "sm-test-host").start();
    }

    private void styleOverlayBanners() {
        if (theme == null) return;
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        if (bgProgressBanner != null) {
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(surfaceColor);
            pill.setStroke(Math.max(1, dp(1) / 2), borderColor);
            pill.setCornerRadius(dp(12));
            bgProgressBanner.setBackground(pill);
            if (tvBgProgressPill != null) tvBgProgressPill.setTextColor(textPrimary);
            if (tvBgStopLink != null) {
                tvBgStopLink.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
            }
            for (int i = 0; i < bgProgressBanner.getChildCount(); i++) {
                View c = bgProgressBanner.getChildAt(i);
                if (c instanceof TextView && c != tvBgProgressPill && c != tvBgStopLink) {
                    ((TextView) c).setTextColor(textSub);
                }
            }
        }
        if (bgPeekPanel != null) {
            GradientDrawable pk = new GradientDrawable();
            pk.setColor(surfaceColor);
            pk.setStroke(Math.max(1, dp(1) / 2), borderColor);
            pk.setCornerRadius(dp(11));
            bgPeekPanel.setBackground(pk);
            if (tvBgPeekDetail != null) tvBgPeekDetail.setTextColor(textSub);
        }
        if (handoffResumeBanner != null) {
            GradientDrawable hb = new GradientDrawable();
            hb.setColor(surfaceColor);
            hb.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, Color.YELLOW));
            hb.setCornerRadius(dp(12));
            handoffResumeBanner.setBackground(hb);
            if (handoffResumeBanner.getChildCount() > 0 && handoffResumeBanner.getChildAt(0) instanceof TextView) {
                ((TextView) handoffResumeBanner.getChildAt(0)).setTextColor(textPrimary);
            }
        }
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int borderStrong = ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY);
        if (engineHostStrip != null) {
            GradientDrawable hsBg = new GradientDrawable();
            hsBg.setColor(surfaceColor);
            hsBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
            hsBg.setCornerRadius(dp(11));
            engineHostStrip.setBackground(hsBg);
            if (tvEngineChannelBadge != null) tvEngineChannelBadge.setTextColor(textSub);
            if (engineHostChipBtn != null) {
                GradientDrawable cBg = new GradientDrawable();
                cBg.setColor(bgColor);
                cBg.setStroke(Math.max(1, dp(1) / 2), borderStrong);
                cBg.setCornerRadius(dp(99));
                engineHostChipBtn.setBackground(cBg);
            }
            if (tvEngineHostChipLabel != null) tvEngineHostChipLabel.setTextColor(textPrimary);
        }
        if (compactProgressBar != null) {
            GradientDrawable cpBg = new GradientDrawable();
            cpBg.setColor(surfaceColor);
            cpBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
            cpBg.setCornerRadius(dp(11));
            compactProgressBar.setBackground(cpBg);
            if (compactProgressDot != null) {
                GradientDrawable d = new GradientDrawable();
                d.setShape(GradientDrawable.OVAL);
                d.setColor(ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN));
                compactProgressDot.setBackground(d);
            }
            if (tvCompactProgressSummary != null) tvCompactProgressSummary.setTextColor(textPrimary);
            if (tvCompactProgressToggle != null) tvCompactProgressToggle.setTextColor(textSub);
        }
        if (compactProgressDetailBox != null) {
            GradientDrawable cpdBg = new GradientDrawable();
            cpdBg.setColor(surfaceColor);
            cpdBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
            cpdBg.setCornerRadius(dp(11));
            compactProgressDetailBox.setBackground(cpdBg);
            if (tvCompactProgressDetail != null) tvCompactProgressDetail.setTextColor(textSub);
        }
        renderEngineQuestionsUi();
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
                String speaker = (ev.title != null && !ev.title.isEmpty()) ? MonoIcons.stripColorEmoji(ev.title) : "本地快响应";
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
            Toast.makeText(getApplicationContext(), "当前有任务正在执行，请先等待完成或点击停下", Toast.LENGTH_SHORT).show();
            return;
        }
        HarnessSessionStore.SessionMeta prev = HarnessSessionStore.ensureActiveSession(this);
        HarnessSessionStore.SessionMeta next = HarnessSessionStore.createOrReuseEmptySession(this, null);
        boolean reusedEmpty = prev != null && next != null && prev.id.equals(next.id);
        DynamicSurfaceAssembler.clearEphemeralOnNewSession(this);
        CommandCoordinator.reloadActiveSessionIntoMemory(this);
        if (!"chat".equals(activeTab)) switchTab("chat");
        renderActiveHarnessTimeline();
        renderAssembledDeck(Collections.emptySet());
        refreshDrawerData();
        Toast.makeText(getApplicationContext(),
                reusedEmpty ? "当前已是新对话，直接说就行" : "已新建对话",
                Toast.LENGTH_SHORT).show();
    }

    private void showSessionManagerDialog() {
        HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(this);
        List<HarnessSessionStore.SessionMeta> sessions = HarnessSessionStore.listSessions(this);

        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(16), dp(12), dp(16), dp(12));
        root.setBackgroundColor(Color.TRANSPARENT);
        sv.addView(root);

        TextView sub = new TextView(this);
        sub.setText("当前对话：" + active.title + "（" + active.messageCount + " 条记录）");
        sub.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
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

        Button btnRename = makeActionBtn("重命名", theme.surface, theme.textPrimary);
        Button btnCompact = makeActionBtn("精简上下文", theme.surface, theme.textPrimary);
        Button btnDelete = makeActionBtn("删除当前", theme.redSoftHex(), theme.redTextHex());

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

        Button btnExportMd = makeActionBtn("导出并分享对话", theme.surface, theme.textPrimary);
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
            LinearLayout rBox = new LinearLayout(this);
            rBox.setOrientation(LinearLayout.VERTICAL);
            rBox.setPadding(dp(18), dp(12), dp(18), dp(6));
            EditText etName = makeStyledEdit(active.title, "输入新会话标题", false);
            rBox.addView(etName);
            showThemedDialog(createThemedDialogBuilder()
                    .setTitle("重命名当前会话")
                    .setView(rBox)
                    .setPositiveButton("保存", (d, w) -> {
                        String nt = etName.getText().toString().trim();
                        if (!nt.isEmpty()) {
                            HarnessSessionStore.renameSession(this, active.id, nt);
                            syncSessionBarFromDiskQuietly();
                            refreshDrawerData();
                        }
                    })
                    .setNegativeButton("取消", null));
        });

        btnCompact.setOnClickListener(v -> {
            if (CommandCoordinator.isAgentLoopRunning()) {
                Toast.makeText(getApplicationContext(), "任务执行中，请稍后再压缩上下文", Toast.LENGTH_SHORT).show();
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
                Toast.makeText(getApplicationContext(), "任务执行中，请先停止再删除会话", Toast.LENGTH_SHORT).show();
                return;
            }
            HarnessSessionStore.deleteSession(this, active.id);
            CommandCoordinator.reloadActiveSessionIntoMemory(this);
            renderActiveHarnessTimeline();
            refreshDrawerData();
            if (dlgHolder[0] != null) dlgHolder[0].dismiss();
            Toast.makeText(getApplicationContext(), "已删除会话并切换到最近会话", Toast.LENGTH_SHORT).show();
        });

        TextView listHeader = new TextView(this);
        listHeader.setText("全部对话（点击切换）：");
        listHeader.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        listHeader.setTextSize(12f);
        listHeader.setTypeface(null, Typeface.BOLD);
        listHeader.setPadding(0, dp(2), 0, dp(6));
        root.addView(listHeader);

        for (HarnessSessionStore.SessionMeta s : sessions) {
            boolean isCur = s.id.equals(active.id);
            String stLabel;
            if (HarnessSessionStore.STATUS_RUNNING.equals(s.status)) {
                stLabel = "运行中";
            } else if (HarnessSessionStore.STATUS_WAITING_HUMAN.equals(s.status)) {
                stLabel = "待接手";
            } else {
                stLabel = "空闲";
            }

            LinearLayout row = makeCard(
                    isCur ? theme.inputBg : theme.surface,
                    isCur ? theme.borderStrong : theme.border,
                    12);
            TextView tvTitle = new TextView(this);
            tvTitle.setText((isCur ? "[当前] " : "") + s.title);
            tvTitle.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            tvTitle.setTextSize(13f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            row.addView(tvTitle);

            TextView tvMeta = new TextView(this);
            tvMeta.setText(s.messageCount + " 条记录 · " + stLabel);
            tvMeta.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
            tvMeta.setTextSize(11.5f);
            tvMeta.setPadding(0, dp(2), 0, 0);
            row.addView(tvMeta);

            row.setOnClickListener(v -> {
                if (!isCur && CommandCoordinator.isAgentLoopRunning()) {
                    toast("当前有任务正在执行，请先等待完成或点 [急停]");
                    return;
                }
                HarnessSessionStore.switchSession(this, s.id);
                CommandCoordinator.reloadActiveSessionIntoMemory(this);
                if (!"chat".equals(activeTab)) switchTab("chat");
                renderActiveHarnessTimeline();
                refreshDrawerData();
                if (dlgHolder[0] != null) dlgHolder[0].dismiss();
            });
            root.addView(row);
        }

        dlgHolder[0] = showThemedDialog(createThemedDialogBuilder()
                .setTitle("历史对话管理")
                .setView(sv)
                .setPositiveButton("＋ 新对话", (d, w) -> createAndSwitchNewSession())
                .setNegativeButton("关闭", null));
    }

    private void addCheckpointCard(JSONObject cp, boolean scroll) {
        String pkg = cp != null ? cp.optString("pkg", "").trim() : "";
        String reason = cp != null ? cp.optString("reason", "").trim() : "";
        if (reason.isEmpty()) reason = "遇到登录、验证或最终确认界面，请顺手处理后点下方按钮继续";
        String resumePrompt = cp != null ? cp.optString("resumePrompt", "").trim() : "";
        if (resumePrompt.isEmpty()) resumePrompt = "我已在小窗处理完登录/验证，请继续刚才的后台任务";

        LinearLayout card = makeCard(theme.surface, ThemeManager.SEMANTIC_AMBER, theme.cornerRadiusDp);
        TextView header = new TextView(this);
        header.setText("待人工接手（Checkpoint）" + (!pkg.isEmpty() ? " · " + pkg : ""));
        header.setTextColor(ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY));
        header.setTextSize(12.5f);
        header.setTypeface(null, Typeface.BOLD);
        card.addView(header);

        TextView body = new TextView(this);
        body.setText(reason);
        body.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        body.setTextSize(12.5f);
        body.setPadding(0, dp(5), 0, dp(8));
        card.addView(body);

        final String finalPrompt = resumePrompt;
        Button btnResume = makeActionBtn("我处理完了，继续执行", theme.primaryBtnBg, theme.primaryBtnFg);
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

        String warnColor = theme.isDark ? ThemeManager.SEMANTIC_AMBER_TEXT_DARK : ThemeManager.SEMANTIC_AMBER_TEXT_LIGHT;
        String dangerColor = theme.isDark ? ThemeManager.SEMANTIC_RED_TEXT_DARK : ThemeManager.SEMANTIC_RED_TEXT_LIGHT;
        String greenColor = theme.isDark ? ThemeManager.SEMANTIC_GREEN_TEXT_DARK : ThemeManager.SEMANTIC_GREEN_TEXT_LIGHT;

        LinearLayout card = makeCard(
                theme.surface,
                isActionPause ? ThemeManager.SEMANTIC_AMBER : ThemeManager.SEMANTIC_RED,
                theme.cornerRadiusDp);

        TextView header = new TextView(this);
        String headerText;
        if (isApprovalKind) {
            headerText = "电脑端请求确认";
        } else if (isHandoffKind) {
            headerText = "需要你顺手登录或验证";
        } else if (CommandCoordinator.FAILURE_PHONE_OFFLINE.equals(kind)) {
            headerText = "手机通道暂未联通";
        } else if (CommandCoordinator.FAILURE_MODEL_RATE_LIMIT.equals(kind)) {
            headerText = "电脑主模型限流繁忙";
        } else if (CommandCoordinator.FAILURE_TOOL_TIMEOUT.equals(kind)) {
            headerText = "电脑执行超时未返回";
        } else if (CommandCoordinator.FAILURE_INTERRUPTED.equals(kind)) {
            headerText = "任务已被中断";
        } else if (CommandCoordinator.FAILURE_EMPTY_REPLY.equals(kind)) {
            headerText = "电脑模型未返回正文";
        } else {
            headerText = "电脑端本次未走完";
        }
        header.setText(headerText);
        header.setTextColor(Color.parseColor(isActionPause ? warnColor : dangerColor));
        header.setTextSize(13f);
        header.setTypeface(null, Typeface.BOLD);
        card.addView(header);

        if (!stepReached.isEmpty()) {
            TextView tvStep = new TextView(this);
            tvStep.setText("已执行到：" + stepReached);
            tvStep.setTextColor(Color.parseColor(theme.textSecondary));
            tvStep.setTextSize(12f);
            tvStep.setPadding(0, dp(4), 0, 0);
            card.addView(tvStep);
        }

        TextView tvReason = new TextView(this);
        tvReason.setText("原因：" + reason);
        tvReason.setTextColor(Color.parseColor(theme.textPrimary));
        tvReason.setTextSize(12.5f);
        tvReason.setPadding(0, dp(4), 0, dp(8));
        card.addView(tvReason);

        Button b1Local = makeActionBtn(
                "改由手机本机后台查",
                CommandCoordinator.FAILURE_PHONE_OFFLINE.equals(kind)
                        || CommandCoordinator.FAILURE_TOOL_FAILED.equals(kind) ? theme.primaryBtnBg : theme.inputBg,
                CommandCoordinator.FAILURE_PHONE_OFFLINE.equals(kind)
                        || CommandCoordinator.FAILURE_TOOL_FAILED.equals(kind) ? theme.primaryBtnFg : theme.textPrimary);
        b1Local.setOnClickListener(v -> {
            if (!"chat".equals(activeTab)) switchTab("chat");
            CommandCoordinator.dispatchLocalOnlyOverrideAsync(MainActivity.this, effectivePrompt);
        });

        final Button b2Approve = makeActionBtn(
                "允许电脑本次执行",
                isApprovalKind ? theme.primaryBtnBg : theme.inputBg,
                isApprovalKind ? theme.primaryBtnFg : greenColor);
        final Button b2Reject = makeActionBtn("拒绝并拦截", theme.inputBg, dangerColor);
        b2Approve.setOnClickListener(v -> {
            if (!approvalId.isEmpty()) {
                b2Approve.setEnabled(false);
                b2Reject.setEnabled(false);
                b2Approve.setText("批准中…");
                ExoRemoteClient.approveRemoteActionAsync(MainActivity.this, approvalId, true, (resp, expired) ->
                        runOnUiThread(() -> {
                            if (expired) {
                                addSystemNote("原审批已超时，正在自动携带一次性授权重新提交任务…");
                                CommandCoordinator.dispatchRecoveryToExoAsync(
                                        MainActivity.this, effectivePrompt, "审批超时自动续跑",
                                        false, false, true, false);
                            } else if (resp != null && resp.optBoolean("ok", false)) {
                                b2Approve.setText("已批准执行");
                                addSystemNote("已发送授权批准，电脑端继续执行中…");
                            } else {
                                b2Approve.setEnabled(true);
                                b2Reject.setEnabled(true);
                                b2Approve.setText("允许电脑本次执行");
                                String err = resp != null ? resp.optString("error", "请求未送达") : "请求未送达";
                                Toast.makeText(getApplicationContext(), "审批发送失败：" + err, Toast.LENGTH_LONG).show();
                            }
                        }));
            } else {
                CommandCoordinator.dispatchRecoveryToExoAsync(
                        MainActivity.this, effectivePrompt, "允许电脑本次执行",
                        false, false, true, false);
            }
        });
        b2Reject.setOnClickListener(v -> {
            if (approvalId.isEmpty()) return;
            b2Approve.setEnabled(false);
            b2Reject.setEnabled(false);
            b2Reject.setText("拦截中…");
            ExoRemoteClient.approveRemoteActionAsync(MainActivity.this, approvalId, false, (resp, expired) ->
                    runOnUiThread(() -> {
                        b2Reject.setText("已拒绝拦截");
                        addSystemNote(expired ? "该审批已超时，已自动清理。" : "已拒绝并拦截电脑本次操作。");
                    }));
        });

        Button b3Handoff = makeActionBtn(
                "切前台我来登录/验证",
                isHandoffKind ? theme.primaryBtnBg : theme.inputBg,
                isHandoffKind ? theme.primaryBtnFg : warnColor);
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
                "换备用轻量模型重跑",
                isModelOrTimeoutKind ? theme.primaryBtnBg : theme.inputBg,
                isModelOrTimeoutKind ? theme.primaryBtnFg : theme.textPrimary);
        b4Flash.setOnClickListener(v ->
                CommandCoordinator.dispatchRecoveryToExoAsync(
                        MainActivity.this, effectivePrompt, "换备用轻量模型重跑",
                        true, false, false, false));

        Button b5SkipApp = makeActionBtn(
                "跳过翻 App 直接推荐", theme.inputBg, theme.textPrimary);
        b5SkipApp.setOnClickListener(v ->
                CommandCoordinator.dispatchRecoveryToExoAsync(
                        MainActivity.this, effectivePrompt, "跳过翻 App 直接推荐",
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
        LinearLayout card = makeCard(theme.surface, theme.border, 13);
        TextView header = new TextView(this);
        header.setText("思考过程（点击展开）");
        header.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        header.setTextSize(12f);
        header.setTypeface(null, Typeface.BOLD);

        LinearLayout bodyBox = new LinearLayout(this);
        bodyBox.setOrientation(LinearLayout.VERTICAL);
        bodyBox.setPadding(0, dp(6), 0, 0);
        bodyBox.setVisibility(View.GONE);
        MarkdownRenderer.renderInto(this, bodyBox, thought, theme, 12f, theme.textSecondary);

        View.OnClickListener toggle = v -> {
            boolean open = bodyBox.getVisibility() != View.VISIBLE;
            bodyBox.setVisibility(open ? View.VISIBLE : View.GONE);
            header.setText(open ? "思考过程（点击收起）" : "思考过程（点击展开）");
        };
        header.setOnClickListener(toggle);
        card.setOnClickListener(toggle);
        card.addView(header);
        card.addView(bodyBox);
        layoutMessages.addView(card);
        if (scroll) scrollToBottom();
    }

    private void addCmdResultCard(boolean approved, String cmd, String output) {
        addCmdResultCard(approved, cmd, output, true);
    }

    private void addCmdResultCard(boolean approved, String cmd, String output, boolean scroll) {
        String cleanCmd = MonoIcons.stripColorEmoji(cmd != null ? cmd : "");
        LinearLayout card = makeCard(theme.surface, theme.border, 13);
        TextView header = new TextView(this);
        header.setText((approved ? "已完成 · " : "已拦截 · ") + cleanCmd);
        header.setTextColor(ThemeManager.parseColorSafe(
                approved ? theme.greenTextHex() : theme.redTextHex(), Color.GRAY));
        header.setTextSize(12f);
        header.setTypeface(null, Typeface.BOLD);

        TextView body = new TextView(this);
        String safeOut = output != null ? output : "";
        body.setText(safeOut.length() > 1600 ? safeOut.substring(0, 1600) + "\n...(已截断)" : safeOut);
        body.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        body.setTextSize(11.5f);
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
        addBubble(sender, text, isUser, true, Collections.emptyList());
    }

    private void addBubble(String sender, String text, boolean isUser, boolean scroll) {
        addBubble(sender, text, isUser, scroll, Collections.emptyList());
    }

    private void addBubble(
            String sender,
            String text,
            boolean isUser,
            boolean scroll,
            final List<ExoRemoteClient.MemoryRef> memoryRefs
    ) {
        final String associatedUserPrompt = lastTrackedUserPrompt;
        final String cleanSender = MonoIcons.stripColorEmoji(sender != null ? sender : "");
        final String rawText = text != null ? text : "";
        final String safeText = isUser ? rawText : MonoIcons.stripColorEmoji(rawText);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        if (isUser) {
            LinearLayout wrap = new LinearLayout(this);
            wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.setGravity(Gravity.END);
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            wlp.setMargins(dp(36), dp(6), 0, dp(6));
            wrap.setLayoutParams(wlp);

            LinearLayout bubble = new LinearLayout(this);
            bubble.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(ThemeManager.parseColorSafe(theme.userCard, Color.LTGRAY));
            float r = dp(16);
            float rSm = dp(4);
            gd.setCornerRadii(new float[]{r, r, r, r, rSm, rSm, r, r});
            bubble.setBackground(gd);
            bubble.setPadding(dp(13), dp(10), dp(13), dp(10));
            bubble.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView tvMsg = new TextView(this);
            tvMsg.setText(safeText);
            tvMsg.setTextColor(textPrimary);
            tvMsg.setTextSize(13.8f * theme.fontScale);
            tvMsg.setLineSpacing(dp(2), 1.0f);
            tvMsg.setTextIsSelectable(true);
            bubble.addView(tvMsg);
            wrap.addView(bubble);
            layoutMessages.addView(wrap);
            if (scroll) scrollToBottom();
            return;
        }

        // 助手消息或电脑成果卡片
        boolean isDesktopResult = cleanSender.contains("电脑")
                || cleanSender.contains("桌面")
                || safeText.contains("已更新")
                || safeText.contains("原稿已留好备份")
                || safeText.contains("已同步");

        if (isDesktopResult) {
            LinearLayout resultCard = makeCard(theme.surface, theme.border, 16);
            resultCard.setPadding(dp(14), dp(13), dp(14), dp(13));

            LinearLayout headRow = new LinearLayout(this);
            headRow.setOrientation(LinearLayout.HORIZONTAL);
            headRow.setBaselineAligned(false);
            headRow.setGravity(Gravity.CENTER_VERTICAL);
            ImageView ivDoc = new ImageView(this);
            ivDoc.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.DOC, 15, textPrimary));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            dlp.setMarginEnd(dp(7));
            headRow.addView(ivDoc, dlp);

            TextView tvTitle = new TextView(this);
            String cardTitle = !cleanSender.isEmpty() ? cleanSender : "电脑处理完成";
            tvTitle.setText(cardTitle);
            tvTitle.setTextColor(textPrimary);
            tvTitle.setTextSize(13.5f * theme.fontScale);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            headRow.addView(tvTitle);

            TextView tvMeta = new TextView(this);
            tvMeta.setText("电脑完成");
            tvMeta.setTextColor(textMuted);
            tvMeta.setTextSize(11.5f);
            headRow.addView(tvMeta);
            resultCard.addView(headRow);

            LinearLayout mdBox = new LinearLayout(this);
            mdBox.setOrientation(LinearLayout.VERTICAL);
            mdBox.setPadding(0, dp(7), 0, dp(10));
            MarkdownRenderer.renderInto(this, mdBox, safeText, theme, 13.2f, theme.textSecondary);
            resultCard.addView(mdBox);

            final LinearLayout actionsRow = new LinearLayout(this);
            actionsRow.setOrientation(LinearLayout.HORIZONTAL);
            actionsRow.setBaselineAligned(false);
            actionsRow.setGravity(Gravity.CENTER_VERTICAL);
            actionsRow.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            populateResultCardActions(actionsRow, cardTitle, safeText);
            if (memoryRefs != null && !memoryRefs.isEmpty()) {
                TextView tvMemRef = makeSubtleTextLink(formatMemoryRefsFootprintLabel(memoryRefs.size()));
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                mlp.setMarginStart(dp(10));
                tvMemRef.setLayoutParams(mlp);
                tvMemRef.setOnClickListener(v -> showMemoryRefsSheetDialog(memoryRefs, offlineDemoController.isActive()));
                actionsRow.addView(tvMemRef);
            }
            resultCard.addView(actionsRow);

            layoutMessages.addView(resultCard);
        } else {
            LinearLayout aiBlock = new LinearLayout(this);
            aiBlock.setOrientation(LinearLayout.VERTICAL);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.setMargins(dp(2), dp(6), dp(2), dp(8));
            aiBlock.setLayoutParams(blp);

            LinearLayout mdBox = new LinearLayout(this);
            mdBox.setOrientation(LinearLayout.VERTICAL);
            MarkdownRenderer.renderInto(this, mdBox, safeText, theme, 13.8f, theme.textPrimary);
            aiBlock.addView(mdBox);

            // 右下角极轻操作行（只保留真实可用操作，不展示未经模型实证的伪记忆引用脚印）
            LinearLayout footRow = new LinearLayout(this);
            footRow.setOrientation(LinearLayout.HORIZONTAL);
            footRow.setBaselineAligned(false);
            footRow.setGravity(Gravity.CENTER_VERTICAL);
            footRow.setPadding(0, dp(6), 0, 0);

            TextView tvCopy = makeSubtleTextLink("复制");
            tvCopy.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("ShellMind", safeText));
                }
                toast("已复制回复");
            });
            footRow.addView(tvCopy);

            if (safeText.length() > 80) {
                TextView tvPrev = makeSubtleTextLink("看详情");
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                plp.setMarginStart(dp(10));
                tvPrev.setLayoutParams(plp);
                tvPrev.setOnClickListener(v -> openResultPreviewPane(
                        cleanSender.isEmpty() ? "内容详情" : cleanSender, safeText));
                footRow.addView(tvPrev);
            }

            if (memoryRefs != null && !memoryRefs.isEmpty()) {
                TextView tvMemRef = makeSubtleTextLink(formatMemoryRefsFootprintLabel(memoryRefs.size()));
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                mlp.setMarginStart(dp(10));
                tvMemRef.setLayoutParams(mlp);
                tvMemRef.setOnClickListener(v -> showMemoryRefsSheetDialog(memoryRefs, offlineDemoController.isActive()));
                footRow.addView(tvMemRef);
            }

            if (ConfigManager.isPartEnabled(this, "exo-remote") && desktopConnectedCached) {
                TextView tvDeep = makeSubtleTextLink("电脑深思");
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                dlp.setMarginStart(dp(10));
                tvDeep.setLayoutParams(dlp);
                tvDeep.setOnClickListener(v -> CommandCoordinator.dispatchEscalatedToMainBrainAsync(
                        MainActivity.this, associatedUserPrompt, safeText));
                footRow.addView(tvDeep);
            }

            aiBlock.addView(footRow);
            layoutMessages.addView(aiBlock);
            if (scroll) {
                boolean pinToTop = SelfExplainGuide.WELCOME_NOVICE_PROMPT.equals(associatedUserPrompt)
                        || SelfExplainGuide.CONNECT_PC_HELP_PROMPT.equals(associatedUserPrompt)
                        || SelfExplainGuide.isSoftwareGuideQuestion(associatedUserPrompt);
                if (pinToTop) {
                    scrollToViewTop(aiBlock);
                } else {
                    scrollToBottom();
                }
            }
            return;
        }

        if (scroll) scrollToBottom();
    }

    private void populateResultCardActions(LinearLayout actionsRow, String title, String content) {
        actionsRow.removeAllViews();
        final String safeContent = content != null ? content : "";

        Button btnCopy = makeActionBtn("复制全文", theme.primaryBtnBg, theme.primaryBtnFg);
        btnCopy.setTextSize(12f);
        applyBtnHeightSpec(btnCopy, 32, 13, 5);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp1.setMarginEnd(dp(8));
        btnCopy.setLayoutParams(lp1);
        btnCopy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ShellMind", safeContent));
            }
            toast("已复制全文");
        });

        Button btnDetail = makeActionBtn("看详情", theme.bg, theme.textPrimary);
        btnDetail.setTextSize(12f);
        applyBtnHeightSpec(btnDetail, 32, 11, 5);
        GradientDrawable detBg = new GradientDrawable();
        detBg.setColor(ThemeManager.parseColorSafe(theme.bg, Color.WHITE));
        detBg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY));
        detBg.setCornerRadius(dp(9));
        btnDetail.setBackground(detBg);
        btnDetail.setOnClickListener(v -> openResultPreviewPane(title, safeContent));

        actionsRow.addView(btnCopy);
        actionsRow.addView(btnDetail);
    }

    static String formatMemoryRefsFootprintLabel(int count) {
        return String.format(Locale.ROOT, "参考了 %d 条记忆", Math.max(0, count));
    }

    /**
     * 真实记忆出处脚印弹窗：展示本条回复引用的外置皮层记忆摘要，支持一键「标为过时」同步桌面。
     */
    private void showMemoryRefsSheetDialog(
            final List<ExoRemoteClient.MemoryRef> refs,
            final boolean isDemoOnly
    ) {
        if (refs == null || refs.isEmpty() || theme == null) return;
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(14), dp(18), dp(8));
        scroll.addView(box);

        TextView tvSub = new TextView(this);
        tvSub.setText(isDemoOnly
                ? "以下为演示用的示例记忆出处，点「标为过时」仅在演示中体验，不会改写真实记忆。"
                : "以下为电脑外置皮层在本次回答中实际引用的记忆条目，若某条已不再适用可一键标为过时。");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12f);
        tvSub.setLineSpacing(dp(2), 1.0f);
        tvSub.setPadding(0, 0, 0, dp(10));
        box.addView(tvSub);

        final List<ExoRemoteClient.MemoryRef> workingRefs = isDemoOnly
                ? new ArrayList<>(offlineDemoController.getDemoMemoryRefs())
                : new ArrayList<>(refs);

        for (final ExoRemoteClient.MemoryRef ref : workingRefs) {
            if (ref == null) continue;
            LinearLayout card = makeCard(theme.surface, theme.border, 12);
            card.setPadding(dp(12), dp(10), dp(12), dp(10));

            LinearLayout head = new LinearLayout(this);
            head.setOrientation(LinearLayout.HORIZONTAL);
            head.setBaselineAligned(false);
            head.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvTitle = new TextView(this);
            tvTitle.setText(ref.displayTitle());
            tvTitle.setTextColor(textPrimary);
            tvTitle.setTextSize(13.2f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            head.addView(tvTitle);

            final boolean[] staleFlag = new boolean[]{ref.stale};
            final TextView tvStaleBtn = makeSubtleTextLink(staleFlag[0] ? "已标过时" : "标为过时");
            tvStaleBtn.setOnClickListener(v -> {
                boolean nextStale = !staleFlag[0];
                staleFlag[0] = nextStale;
                tvStaleBtn.setText(nextStale ? "已标过时" : "标为过时");
                if (isDemoOnly) {
                    offlineDemoController.markDemoMemoryStale(ref.id, nextStale);
                    toast(nextStale ? "演示体验：已标为过时（未写入真实记忆）" : "演示体验：已恢复有效");
                } else {
                    confirmAndMarkMemoryCardStale(ref.toMemoryCard(), nextStale);
                }
            });
            head.addView(tvStaleBtn);
            card.addView(head);

            TextView tvBody = new TextView(this);
            tvBody.setText(ref.displayExcerpt());
            tvBody.setTextColor(textSub);
            tvBody.setTextSize(12.2f);
            tvBody.setLineSpacing(dp(2), 1.0f);
            tvBody.setPadding(0, dp(5), 0, 0);
            card.addView(tvBody);

            if (!ref.path.isEmpty()) {
                TextView tvPath = new TextView(this);
                tvPath.setText(ref.path);
                tvPath.setTextColor(textMuted);
                tvPath.setTextSize(11f);
                tvPath.setPadding(0, dp(4), 0, 0);
                card.addView(tvPath);
            }
            box.addView(card);
        }

        showThemedDialog(createThemedDialogBuilder()
                .setTitle("本次参考的记忆（" + workingRefs.size() + " 条）")
                .setView(scroll)
                .setNegativeButton("关闭", null));
    }

    private TextView makeSemanticStatusPill(String text, String softBgHex, String fgHex) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(ThemeManager.parseColorSafe(fgHex, Color.DKGRAY));
        tv.setTextSize(12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(dp(10), dp(5), dp(10), dp(5));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(softBgHex, Color.LTGRAY));
        gd.setCornerRadius(dp(8));
        tv.setBackground(gd);
        return tv;
    }

    private TextView makeSubtleTextLink(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tv.setTextSize(12f);
        tv.setPadding(dp(4), dp(3), dp(4), dp(3));
        return tv;
    }

    private TextView addSystemNote(String text) {
        return addSystemNote(text, true);
    }

    private TextView addSystemNote(String text, boolean scroll) {
        TextView tv = new TextView(this);
        tv.setText(MonoIcons.stripColorEmoji(text != null ? text : ""));
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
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
        String effFill = mapLegacyCardFillHex(fillHex);
        String effStroke = mapLegacyBorderHex(strokeHex);
        gd.setColor(ThemeManager.parseColorSafe(effFill,
                ThemeManager.parseColorSafe(theme != null ? theme.surface : ThemeManager.LIGHT_SURFACE, Color.LTGRAY)));
        gd.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(effStroke,
                ThemeManager.parseColorSafe(theme != null ? theme.border : ThemeManager.LIGHT_BORDER, Color.GRAY)));
        gd.setCornerRadius(dp(Math.max(12, Math.min(18, radiusDp))));
        box.setBackground(gd);
        box.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(0, dp(5), 0, dp(5));
        box.setLayoutParams(lp);
        return box;
    }

    private String mapLegacyCardFillHex(String rawHex) {
        if (theme == null) return rawHex;
        if (rawHex == null || rawHex.isEmpty()) return theme.surface;
        String up = rawHex.trim().toUpperCase(Locale.ROOT);
        if (!theme.isDark && (up.startsWith("#0") || up.startsWith("#1") || up.startsWith("#2"))) {
            return theme.surface;
        }
        return rawHex;
    }

    private String mapLegacyBorderHex(String rawHex) {
        if (theme == null) return rawHex;
        if (rawHex == null || rawHex.isEmpty()) return theme.border;
        String up = rawHex.trim().toUpperCase(Locale.ROOT);
        if (!theme.isDark && (up.equals("#282C3A") || up.equals("#2D3242") || up.equals("#262C3D") || up.equals("#1F3B2C"))) {
            return theme.border;
        }
        return rawHex;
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
        ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        String effBg = bgHex != null ? bgHex : t.inputBg;
        String effFg = fgHex != null ? fgHex : t.textPrimary;
        if (t != null && effBg != null) {
            String upBg = effBg.trim().toUpperCase(Locale.ROOT);
            String upFg = effFg != null ? effFg.trim().toUpperCase(Locale.ROOT) : "";
            // 严防暗色模式下白底白字（P0-3）：若背景为亮色主按钮或亮色，前景色自动对齐反色
            if (t.isDark && (upBg.equals(t.primaryBtnBg.toUpperCase(Locale.ROOT)) || upBg.equals("#FFFFFF") || upBg.equals("#F2F3F5"))
                    && (upFg.equals("#FFFFFF") || upFg.equals("#F2F3F5") || upFg.equals("#F8FAFC") || upFg.equals("#F1F5F9"))) {
                effFg = t.primaryBtnFg;
            }
            if (!t.isDark && (upBg.equals("#181C28") || upBg.equals("#1D2230") || upBg.equals("#1E2538")
                    || upBg.equals("#1E293B") || upBg.equals("#252936") || upBg.equals("#17253B")
                    || upBg.equals("#13293D") || upBg.equals("#162A3A") || upBg.equals("#152936")
                    || upBg.equals("#162A22") || upBg.equals("#172536") || upBg.equals("#141824")
                    || upBg.equals("#1A2233") || upBg.equals("#1A202E") || upBg.equals("#1B2E25")
                    || upBg.equals("#232736") || upBg.equals("#2C2415") || upBg.equals("#251E34")
                    || upBg.equals("#1F2238") || upBg.equals("#182234") || upBg.equals("#151822")
                    || upBg.equals("#151B28") || upBg.equals("#291E12") || upBg.equals("#13232C")
                    || upBg.equals("#182420"))) {
                effBg = t.inputBg;
                effFg = t.textPrimary;
            }
        }
        b.setTextColor(ThemeManager.parseColorSafe(effFg, Color.BLACK));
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
        b.setPadding(dp(11), dp(6), dp(11), dp(6));
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(effBg, Color.LTGRAY));
        if (t != null && (effBg.equalsIgnoreCase(t.bg) || effBg.equalsIgnoreCase(t.surface))) {
            gd.setStroke(Math.max(1, dp(1)), ThemeManager.parseColorSafe(t.borderStrong, Color.GRAY));
        }
        gd.setCornerRadius(dp(10));
        b.setBackground(gd);
        return b;
    }

    static String resolveRemoteChannelLabel(String rawInput) {
        if (rawInput == null) return RemoteWebChannelManager.DEFAULT_LABEL;
        String trimmed = rawInput.trim();
        return trimmed.isEmpty() ? RemoteWebChannelManager.DEFAULT_LABEL : trimmed;
    }

    // ==================== ShellMind 4.0 核心组件：抽屉 / 顶栏胶囊 / +轻底栏 / 带路卡 / 分享直投 / 平板预览 ====================

    private void addRemoteChannelHandoffBubble(
            String message, final String url, String channelLabel, final String userPrompt) {
        if (layoutMessages == null || theme == null) return;
        LinearLayout block = new LinearLayout(this);
        block.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.setMargins(dp(2), dp(6), dp(2), dp(8));
        block.setLayoutParams(blp);

        LinearLayout card = makeCard(theme.surface, theme.border, 16);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        TextView tvTitle = new TextView(this);
        String cleanLabel = (channelLabel != null && !channelLabel.trim().isEmpty())
                ? channelLabel.trim()
                : RemoteWebChannelManager.DEFAULT_LABEL;
        tvTitle.setText("远程通道 · " + cleanLabel);
        tvTitle.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvTitle.setTextSize(13.2f * theme.fontScale);
        tvTitle.setTypeface(null, Typeface.BOLD);
        card.addView(tvTitle);

        TextView tvBody = new TextView(this);
        tvBody.setText(MonoIcons.stripColorEmoji(message != null ? message : ""));
        tvBody.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvBody.setTextSize(13f * theme.fontScale);
        tvBody.setLineSpacing(dp(2), 1.0f);
        tvBody.setPadding(0, dp(6), 0, dp(10));
        card.addView(tvBody);

        LinearLayout actionRow = new LinearLayout(this);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setBaselineAligned(false);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);

        Button btnOpen = makeActionBtn("打开远程页（本机免密）", theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(btnOpen, 38, 14, 7);
        btnOpen.setOnClickListener(v -> {
            if (userPrompt != null && !userPrompt.trim().isEmpty()) {
                copyPlainTextToClipboard("ShellMind 远程指令", userPrompt.trim(), null);
            }
            RemoteWebChannelManager.Config latest = RemoteWebChannelManager.loadConfig(this);
            String targetUrl = RemoteWebChannelManager.isValidUrl(url) ? url : latest.url;
            boolean ok = RemoteWebChannelManager.openInCustomTab(
                    this, targetUrl, theme.isDark, latest.preferredBrowserPackage);
            if (!ok) {
                toastLong("未能打开远程网页，请检查网址是否以 https:// 开头");
            }
        });
        actionRow.addView(btnOpen, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (userPrompt != null && !userPrompt.trim().isEmpty()) {
            TextView tvReCopy = makeSubtleTextLink("再复制一遍");
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.setMarginStart(dp(12));
            tvReCopy.setLayoutParams(rlp);
            tvReCopy.setOnClickListener(v -> copyPlainTextToClipboard(
                    "ShellMind 远程指令", userPrompt.trim(), "已重新复制刚才的话"));
            actionRow.addView(tvReCopy);
        }

        card.addView(actionRow);
        block.addView(card);
        layoutMessages.addView(block);
        scrollToBottom();
    }

    private ConnectionStateEngine.Snapshot captureCurrentConnectionSnapshot() {
        boolean stealth = AutoStealthGuard.isLevel1ManualStealthActive(this);
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(this);
        boolean hasPairedOrHost = ConfigManager.isExoPaired(this)
                || (activeHost != null && activeHost.hasAnyEndpoint());
        boolean desktopOnline = !stealth && desktopConnectedCached && hasPairedOrHost;
        boolean remoteOnline = !stealth && remoteEngineOnlineCached && activeHost != null;
        String discoveredUrl = "";
        if (!stealth && !desktopOnline && !remoteOnline) {
            if (!cachedUdpDiscoveredHosts.isEmpty() && !cachedUdpDiscoveredHosts.get(0).primaryLanUrl().isEmpty()) {
                discoveredUrl = cachedUdpDiscoveredHosts.get(0).primaryLanUrl();
            } else if (exoDiscoveredTargetUrl != null && !exoDiscoveredTargetUrl.trim().isEmpty()) {
                discoveredUrl = exoDiscoveredTargetUrl.trim();
            } else {
                discoveredUrl = ExoRemoteClient.getLastDiscoveredHubUrl();
            }
        }
        String desktopName = activeHost != null && !activeHost.hostName.isEmpty()
                ? activeHost.hostName
                : ConfigManager.getDesktopName(this);
        if (stealth) {
            return ConnectionStateEngine.evaluate(
                    ConnectionStateEngine.RawInputs.builder()
                            .wifiConnected(WirelessAdbPairer.isWifiConnected(this))
                            .hotspotActive(ExoRemoteClient.isMobileHotspotActive(this))
                            .localModelConfigured(!ModelProfileManager.getApiKeyForSlot(this, "primary").isEmpty()
                                    || !getApiKey().isEmpty())
                            .overlayPermGranted(WirelessAdbPairer.canDrawOverlays(this))
                            .notifPermGranted(WirelessAdbPairer.hasNotificationPermission(this))
                            .devOptionsEnabled(WirelessAdbPairer.isDeveloperOptionsEnabled(this))
                            .usageStatsPermGranted(AutoStealthGuard.hasUsageStatsPermission(this))
                            .precomputedPairCode(ConfigManager.ensurePrecomputedPairCode(this))
                            .build());
        }
        return ConnectionStateEngine.capture(this, desktopOnline, remoteOnline, discoveredUrl, desktopName);
    }

    private void updateTopConnectionPill() {
        if (btnConnPill == null || tvConnStatus == null || viewConnDot == null || theme == null) return;
        ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        if (snap.showTopPillBorder) {
            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY));
            pillBg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
            pillBg.setCornerRadius(dp(99));
            btnConnPill.setBackground(pillBg);

            if (!snap.topPillDotColorHex.isEmpty()) {
                GradientDrawable dotBg = new GradientDrawable();
                dotBg.setShape(GradientDrawable.OVAL);
                dotBg.setColor(ThemeManager.parseColorSafe(snap.topPillDotColorHex, Color.GREEN));
                viewConnDot.setBackground(dotBg);
                viewConnDot.setVisibility(View.VISIBLE);
            } else {
                viewConnDot.setVisibility(View.GONE);
            }

            tvConnStatus.setText(snap.topPillText);
            tvConnStatus.setTextSize(13f);
            tvConnStatus.setTextColor(textPrimary);
        } else {
            btnConnPill.setBackground(null);
            viewConnDot.setVisibility(View.GONE);
            tvConnStatus.setText(snap.topPillText);
            tvConnStatus.setTextSize(14.5f);
            tvConnStatus.setTextColor(textPrimary);
        }

        if (etInput != null && !UniversalVoiceEngine.isListening()) {
            etInput.setHint(snap.inputHintText);
        }
        updateEngineHostStripUi(snap);
        buildPlusSheet(snap);
    }

    private void probeDesktopConnectionStatusAsync() {
        if (offlineDemoController.isActive()) {
            return;
        }
        if (AutoStealthGuard.isLevel1ManualStealthActive(this)) {
            usbConnectedCached = false;
            desktopConnectedCached = false;
            remoteEngineOnlineCached = false;
            updateTopConnectionPill();
            return;
        }
        final Context app = getApplicationContext();
        new Thread(() -> {
            ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(app);

            // 1. 独立短超时探测 USB 有线回环（完全不受无 Wi-Fi 影响！）
            ExoRemoteClient.probeUsbDirectEndpoint(app, activeHost);

            boolean localOrLanOnline = false;
            boolean remoteOnline = false;
            ExoRemoteClient.EngineStatusResult engineSt = null;

            // 2. 若有已保存主机，优先调用原生多通道引擎状态接口（USB > LAN > REMOTE E2EE）
            if (activeHost != null && (activeHost.hasAnyEndpoint() || ExoRemoteClient.isUsbDirectDetected())) {
                engineSt = ExoRemoteClient.fetchEngineStatus(app, activeHost);
                if (engineSt.ok) {
                    lastEngineStatusSuccessMs = System.currentTimeMillis();
                    if (ExoHostProfileStore.CHANNEL_REMOTE.equals(engineSt.channelUsed)) {
                        remoteOnline = true;
                    } else {
                        localOrLanOnline = true;
                    }
                    if (!engineSt.hosts.isEmpty()) {
                        cachedEngineHosts = engineSt.hosts;
                        syncSelectedAgentHostDisplayNameFromLiveHosts(activeHost, engineSt.hosts);
                    }
                }
            }

            // 3. 若未连通且手机连着 Wi-Fi 或开着个人热点，静默发 UDP 8956 广播自动发现并自连已配对主机！
            boolean lanCapableNow = WirelessAdbPairer.isWifiConnected(app)
                    || ExoRemoteClient.isMobileHotspotActive(app);
            if (!localOrLanOnline && !remoteOnline && lanCapableNow) {
                ExoRemoteClient.AutoReconnectResult autoRes = ExoRemoteClient.discoverAndAutoReconnectEngines(app);
                cachedUdpDiscoveredHosts = autoRes.discoveredHosts;
                if (autoRes.autoReconnected && autoRes.statusResult != null && autoRes.statusResult.ok) {
                    engineSt = autoRes.statusResult;
                    lastEngineStatusSuccessMs = System.currentTimeMillis();
                    localOrLanOnline = true;
                    if (!engineSt.hosts.isEmpty()) {
                        cachedEngineHosts = engineSt.hosts;
                        ExoHostProfileStore.HostProfile reconnectedHost = ExoHostProfileStore.getActiveHost(app);
                        syncSelectedAgentHostDisplayNameFromLiveHosts(reconnectedHost, engineSt.hosts);
                    }
                } else if (!autoRes.discoveredHosts.isEmpty()) {
                    String firstLan = autoRes.discoveredHosts.get(0).primaryLanUrl();
                    if (!firstLan.isEmpty()) {
                        exoDiscoveredTargetUrl = ExoRemoteClient.normalizeExoBaseUrl(firstLan);
                    }
                }
            }

            // 4. 兼容旧版 /api/workbench-v2 工作台探活
            if (!localOrLanOnline && !remoteOnline && ConfigManager.isExoPaired(app)) {
                ExoRemoteClient.LiveConnectionProbe probe = ExoRemoteClient.probeLiveConnectionWithAutoHeal(app);
                boolean online = probe != null && "ONLINE".equals(probe.status);
                if (probe != null && probe.desktopName != null && !probe.desktopName.trim().isEmpty()) {
                    ConfigManager.saveDesktopName(app, probe.desktopName.trim());
                }
                if (probe != null && probe.hubUrl != null && !probe.hubUrl.trim().isEmpty() && !online) {
                    exoDiscoveredTargetUrl = probe.hubUrl.trim();
                }
                localOrLanOnline = online || MobileCompanionServer.hasRecentDesktopContact(60_000L);
            }

            final boolean finalLocalOnline = localOrLanOnline;
            final boolean finalRemoteOnline = remoteOnline;
            final ExoRemoteClient.EngineStatusResult finalStatus = engineSt;

            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (finalStatus != null && finalStatus.ok) {
                    applySuccessfulEngineStatusOnUiThread(finalStatus);
                } else {
                    usbConnectedCached = ExoRemoteClient.isUsbDirectDetected();
                    desktopConnectedCached = finalLocalOnline;
                    remoteEngineOnlineCached = finalRemoteOnline;
                    updateTopConnectionPill();
                    renderAssembledDeck(Collections.emptySet());
                }
                refreshPairConnectDialogIfNeeded(false);
                if (finalLocalOnline || finalRemoteOnline) {
                    syncRemoteMemoryCardsAsync();
                    maybeTriggerFirstAiConsultantGreeting();
                }
            });
        }, "sm-probe-engine").start();
    }

    /**
     * 私人顾问首连主动开场白：
     * 全生命周期仅在首次成功连上电脑或首次测通保存手机模型密钥那一瞬间触发 1 次（sm_ai_consultant_welcomed_v1），
     * 若当前对话已有多轮记录则静默跳过，不重复打扰。
     */
    private void maybeTriggerFirstAiConsultantGreeting() {
        if (isFinishing() || isDestroyed()) return;
        final Context appCtx = getApplicationContext();
        final SharedPreferences sp = ConfigManager.prefs(appCtx);
        if (sp == null || sp.getBoolean(PREF_AI_CONSULTANT_WELCOMED_V1, false)) {
            return;
        }
        HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(appCtx);
        List<HarnessSessionStore.TimelineEvent> events = active != null
                ? HarnessSessionStore.loadTimelineEvents(appCtx, active.id)
                : Collections.emptyList();
        int userTurnCount = 0;
        for (HarnessSessionStore.TimelineEvent ev : events) {
            if (ev != null && HarnessSessionStore.TYPE_USER.equals(ev.type)) {
                userTurnCount++;
            }
        }
        if (userTurnCount >= 2 || (active != null && active.messageCount >= 4)) {
            return;
        }
        if (!firstConsultantGreetingClaimed.compareAndSet(false, true)) {
            return;
        }
        sp.edit().putBoolean(PREF_AI_CONSULTANT_WELCOMED_V1, true).apply();

        final boolean desktopReady = desktopConnectedCached
                && ConfigManager.isExoPaired(appCtx)
                && !AutoStealthGuard.isLevel1ManualStealthActive(appCtx);
        final String sessionId = active != null ? active.id : "";
        final String modeDescNow = currentMode != null ? currentMode.name() : "NONE";

        new Thread(() -> {
            String greeting = FIRST_CONSULTANT_GREETING_FALLBACK;
            String modelTag = desktopReady ? "电脑协作" : "随身助理";
            try {
                ModelProfileManager.syncPrimaryFromPrefs(appCtx);
                String localKey = ModelProfileManager.getApiKeyForSlot(appCtx, "primary");
                if (localKey.isEmpty()) {
                    localKey = sp.getString("api_key", "").trim();
                }
                JSONObject primarySlot = ModelProfileManager.getSlot(appCtx, "primary");
                String localBase = primarySlot != null
                        ? primarySlot.optString("baseUrl", sp.getString("base_url", "")).trim()
                        : sp.getString("base_url", "").trim();
                String localModel = primarySlot != null
                        ? primarySlot.optString("model", sp.getString("model", "")).trim()
                        : sp.getString("model", "").trim();

                String consultantPrompt = "用户刚刚首次连通 ShellMind，请严格根据本机实时能力简报，"
                        + "用 2 句自然平实的大白话主动打个招呼：先告诉用户你已经连上了，"
                        + "再简短问清对方平时用手机和电脑最常干什么、最烦哪类琐事，好帮对方把顺手的功能摆到眼前。"
                        + "要求：不超过 75 字，不背功能清单，不要调用工具，不要用感叹号或彩色表情。";

                if (!localKey.isEmpty() && !localBase.isEmpty() && !localModel.isEmpty()) {
                    JSONArray oneShotHistory = new JSONArray().put(new JSONObject()
                            .put("role", "user")
                            .put("parts", new JSONArray().put(new JSONObject().put("text", consultantPrompt))));
                    AiRouterClient.RouteResponse resp = AiRouterClient.generateWithFailover(
                            appCtx,
                            localBase,
                            localKey,
                            localModel,
                            "LOW",
                            modeDescNow,
                            "",
                            oneShotHistory,
                            false,
                            consultantPrompt,
                            1
                    );
                    String generated = resp != null
                            ? AiRouterClient.extractPlainTextReply(resp.normalizedGeminiResponse)
                            : "";
                    if (generated.length() >= 12 && generated.length() <= 160) {
                        greeting = generated;
                        if (resp.actualModelUsed != null && !resp.actualModelUsed.trim().isEmpty()) {
                            modelTag = resp.actualModelUsed.trim();
                        }
                    }
                } else if (desktopReady) {
                    ExoRemoteClient.DelegateOptions opts = new ExoRemoteClient.DelegateOptions(
                            false, sessionId, "初次问候");
                    opts.preferFallbackFlash = true;
                    opts.skipMobileTools = true;
                    String briefPrompt = AiRouterClient.buildDeviceCapabilitiesBrief(appCtx)
                            + "\n\n" + consultantPrompt;
                    ExoRemoteClient.DelegateResult dr =
                            ExoRemoteClient.delegatePromptWithOptions(appCtx, briefPrompt, opts);
                    if (dr != null && dr.accepted && !dr.pending && dr.replyMarkdown != null) {
                        String generated = MonoIcons.stripColorEmoji(dr.replyMarkdown).trim();
                        if (generated.length() >= 12 && generated.length() <= 160) {
                            greeting = generated;
                            if (dr.desktopModel != null && !dr.desktopModel.trim().isEmpty()) {
                                modelTag = dr.desktopModel.trim();
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {
                // 网络抖动或暂离线时立即回落平实 2 句兜底开场白
            }
            CommandCoordinator.appendConsultantGreetingToActiveSession(appCtx, greeting, modelTag);
        }, "sm-first-consultant-greet").start();
    }

    private void refreshPairConnectDialogIfNeeded(boolean fromOnResume) {
        if (isFinishing() || isDestroyed()) return;
        AlertDialog dlg = activePairConnectDialogRef != null ? activePairConnectDialogRef.get() : null;
        boolean showing = dlg != null && dlg.isShowing();
        boolean shouldReopen = fromOnResume && pairConnectDialogShouldReopenOnResume;
        if (fromOnResume) {
            pairConnectDialogShouldReopenOnResume = false;
        }
        if (!showing && !shouldReopen) {
            return;
        }
        ConnectionStateEngine.Snapshot latest = captureCurrentConnectionSnapshot();
        boolean layoutChanged = latest.lanDirectGate.isReady() != lastPairConnectLanReady
                || latest.preferRemotePrimary != lastPairConnectPreferRemotePrimary;
        if (!shouldReopen && !layoutChanged) {
            return;
        }
        if (showing) {
            pairConnectDialogReplacing = true;
            try {
                dlg.dismiss();
            } catch (Throwable ignored) {}
            pairConnectDialogReplacing = false;
        }
        activePairConnectDialogRef = null;
        showPairConnectDialog();
    }

    private void showPairConnectDialog() {
        AlertDialog existing = activePairConnectDialogRef != null ? activePairConnectDialogRef.get() : null;
        if (existing != null && existing.isShowing()) {
            pairConnectDialogReplacing = true;
            try {
                existing.dismiss();
            } catch (Throwable ignored) {}
            pairConnectDialogReplacing = false;
        }
        final ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
        lastPairConnectLanReady = snap.lanDirectGate.isReady();
        lastPairConnectPreferRemotePrimary = snap.preferRemotePrimary;
        pairConnectDialogShouldReopenOnResume = false;

        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int borderStrong = ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        int inputBgColor = ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY);
        int greenColor = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN);
        int greenText = ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY);
        int amberText = ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(14));
        scroll.addView(box);

        final AlertDialog[] dlgRef = new AlertDialog[1];

        // 弹窗主标题
        TextView tvDialogTitle = new TextView(this);
        tvDialogTitle.setText("连接我的电脑");
        tvDialogTitle.setTextColor(textPrimary);
        tvDialogTitle.setTextSize(17f);
        tvDialogTitle.setTypeface(null, Typeface.BOLD);
        box.addView(tvDialogTitle);

        TextView tvDialogSub = new TextView(this);
        tvDialogSub.setText("通过电脑外骨骼引擎原生直连，支持 USB、热点、局域网与 4G 加密通道");
        tvDialogSub.setTextColor(textSub);
        tvDialogSub.setTextSize(12f);
        tvDialogSub.setLineSpacing(dp(2), 1.0f);
        tvDialogSub.setPadding(0, dp(3), 0, dp(12));
        box.addView(tvDialogSub);

        // 顶部 USB 有线直连高亮条（插线即显，绝不因未连 Wi-Fi 锁死）
        if (snap.usbTunnelReady) {
            LinearLayout usbBanner = new LinearLayout(this);
            usbBanner.setOrientation(LinearLayout.HORIZONTAL);
            usbBanner.setBaselineAligned(false);
            usbBanner.setGravity(Gravity.CENTER_VERTICAL);
            usbBanner.setPadding(dp(12), dp(9), dp(10), dp(9));
            GradientDrawable uBg = new GradientDrawable();
            uBg.setColor(ThemeManager.parseColorSafe(theme.greenSoftHex(), surfaceColor));
            uBg.setStroke(Math.max(1, dp(1) / 2), greenColor);
            uBg.setCornerRadius(dp(12));
            usbBanner.setBackground(uBg);

            View uDot = new View(this);
            int uDotPx = dp(7);
            GradientDrawable udBg = new GradientDrawable();
            udBg.setShape(GradientDrawable.OVAL);
            udBg.setColor(greenColor);
            uDot.setBackground(udBg);
            LinearLayout.LayoutParams udlp = new LinearLayout.LayoutParams(uDotPx, uDotPx);
            udlp.setMarginEnd(dp(8));
            usbBanner.addView(uDot, udlp);

            TextView tvUsb = new TextView(this);
            tvUsb.setText("已检测到 USB 有线直连");
            tvUsb.setTextColor(greenText);
            tvUsb.setTextSize(12.5f);
            tvUsb.setTypeface(null, Typeface.BOLD);
            tvUsb.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            usbBanner.addView(tvUsb);

            Button btnUsbNow = makeActionBtn("一键连接", theme.primaryBtnBg, theme.primaryBtnFg);
            btnUsbNow.setTextSize(11.5f);
            applyBtnHeightSpec(btnUsbNow, 30, 11, 5);
            btnUsbNow.setOnClickListener(v -> {
                ExoHostProfileStore.HostProfile cur = ExoHostProfileStore.getActiveHost(this);
                if (cur != null) {
                    testHostConnectionAsync(cur, true);
                } else {
                    String usbOrigin = ExoRemoteClient.getLastDetectedUsbOrigin();
                    if (usbOrigin.isEmpty()) usbOrigin = "http://127.0.0.1:" + ExoRemoteClient.DEFAULT_ENGINE_PORT;
                    ExoHostProfileStore.HostProfile usbHost = ExoHostProfileStore.upsertHost(this,
                            new ExoHostProfileStore.HostProfile(
                                    "usb-direct", "有线连接电脑", usbOrigin,
                                    Collections.emptyList(), Collections.emptyList(),
                                    ConfigManager.getHubToken(this), "", "",
                                    ExoHostProfileStore.DEFAULT_AGENT_HOST_ID), true);
                    if (usbHost != null) testHostConnectionAsync(usbHost, true);
                }
            });
            usbBanner.addView(btnUsbNow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            LinearLayout.LayoutParams ubLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            ubLp.bottomMargin = dp(10);
            box.addView(usbBanner, ubLp);
        }

        // ==================== 区块 1：我的电脑主机（支持多主机切换） ====================
        LinearLayout hostsCard = makeCard(theme.bg, theme.borderStrong, 14);
        hostsCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams hclp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        hostsCard.setLayoutParams(hclp);

        TextView tvHostsHead = new TextView(this);
        tvHostsHead.setText("我的电脑主机");
        tvHostsHead.setTextColor(textPrimary);
        tvHostsHead.setTextSize(14.5f);
        tvHostsHead.setTypeface(null, Typeface.BOLD);
        hostsCard.addView(tvHostsHead);

        List<ExoHostProfileStore.HostProfile> savedHosts = ExoHostProfileStore.listHosts(this);
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(this);
        String activeHostId = activeHost != null ? activeHost.hostId : "";

        if (savedHosts.isEmpty()) {
            TextView tvEmpty = new TextView(this);
            tvEmpty.setText("还没有保存电脑主机，从下方粘贴配对链接或用 6 位码一键接入。");
            tvEmpty.setTextColor(textSub);
            tvEmpty.setTextSize(12f);
            tvEmpty.setPadding(0, dp(6), 0, dp(2));
            hostsCard.addView(tvEmpty);
        } else {
            for (final ExoHostProfileStore.HostProfile host : savedHosts) {
                boolean isCurrent = host.hostId.equals(activeHostId);
                boolean isOnlineNow = isCurrent && snap.isEngineConnected();

                LinearLayout itemCard = new LinearLayout(this);
                itemCard.setOrientation(LinearLayout.VERTICAL);
                itemCard.setPadding(dp(12), dp(10), dp(12), dp(10));
                GradientDrawable icBg = new GradientDrawable();
                icBg.setColor(surfaceColor);
                icBg.setStroke(isCurrent ? Math.max(2, dp(1)) : Math.max(1, dp(1) / 2),
                        isCurrent ? borderStrong : borderColor);
                icBg.setCornerRadius(dp(11));
                itemCard.setBackground(icBg);
                LinearLayout.LayoutParams icLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                icLp.topMargin = dp(8);
                itemCard.setLayoutParams(icLp);

                LinearLayout topRow = new LinearLayout(this);
                topRow.setOrientation(LinearLayout.HORIZONTAL);
                topRow.setBaselineAligned(false);
                topRow.setGravity(Gravity.CENTER_VERTICAL);

                View stDot = new View(this);
                int stDotPx = dp(7);
                GradientDrawable stDotBg = new GradientDrawable();
                stDotBg.setShape(GradientDrawable.OVAL);
                stDotBg.setColor(isOnlineNow ? greenColor
                        : (host.hasRemoteEngine() || (isCurrent && snap.usbTunnelReady)
                                ? ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, Color.YELLOW)
                                : textMuted));
                stDot.setBackground(stDotBg);
                LinearLayout.LayoutParams sdl = new LinearLayout.LayoutParams(stDotPx, stDotPx);
                sdl.setMarginEnd(dp(8));
                topRow.addView(stDot, sdl);

                TextView tvName = new TextView(this);
                tvName.setText(host.hostName + (isCurrent ? " · 当前" : ""));
                tvName.setTextColor(textPrimary);
                tvName.setTextSize(13.5f);
                tvName.setTypeface(null, Typeface.BOLD);
                tvName.setSingleLine(true);
                tvName.setEllipsize(TextUtils.TruncateAt.END);
                tvName.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                topRow.addView(tvName);

                String chText = isOnlineNow
                        ? (snap.engineChannelLabel.isEmpty() ? host.channelDisplayLabel() : snap.engineChannelLabel)
                        : host.channelDisplayLabel();
                TextView tvCh = new TextView(this);
                tvCh.setText(chText);
                tvCh.setTextColor(isOnlineNow ? greenText : textSub);
                tvCh.setTextSize(11.5f);
                tvCh.setTypeface(null, isOnlineNow ? Typeface.BOLD : Typeface.NORMAL);
                topRow.addView(tvCh);
                itemCard.addView(topRow);

                StringBuilder subInfo = new StringBuilder();
                if (host.hasE2ee()) subInfo.append("端到端加密已就绪");
                if (host.hasRemoteEngine()) {
                    if (subInfo.length() > 0) subInfo.append(" · ");
                    subInfo.append("支持 4G 远程直连");
                }
                if (host.hasLan()) {
                    if (subInfo.length() > 0) subInfo.append(" · ");
                    subInfo.append("局域网已记");
                }
                if (subInfo.length() > 0) {
                    TextView tvMeta = new TextView(this);
                    tvMeta.setText(subInfo.toString());
                    tvMeta.setTextColor(textMuted);
                    tvMeta.setTextSize(11.2f);
                    tvMeta.setPadding(dp(15), dp(3), 0, 0);
                    itemCard.addView(tvMeta);
                }

                LinearLayout actRow = new LinearLayout(this);
                actRow.setOrientation(LinearLayout.HORIZONTAL);
                actRow.setBaselineAligned(false);
                actRow.setGravity(Gravity.CENTER_VERTICAL);
                LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                arLp.topMargin = dp(8);
                actRow.setLayoutParams(arLp);

                if (!isCurrent) {
                    addFlexBtn(actRow, "切换使用", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
                        ExoHostProfileStore.setActiveHost(this, host.hostId);
                        desktopConnectedCached = false;
                        remoteEngineOnlineCached = false;
                        updateTopConnectionPill();
                        testHostConnectionAsync(host, true);
                    });
                } else {
                    addFlexBtn(actRow, "切换宿主", theme.bg, theme.textPrimary, v -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        showAgentHostSwitcherDialog();
                    });
                }
                addFlexBtn(actRow, "测试连接", theme.bg, theme.textPrimary, v -> {
                    toast("正在检测「" + host.hostName + "」…");
                    testHostConnectionAsync(host, true);
                });
                addFlexBtn(actRow, "删除", theme.surface, theme.redTextHex(), v -> {
                    showThemedDialog(createThemedDialogBuilder()
                            .setTitle("删除主机")
                            .setMessage("确定移除「" + host.hostName + "」的连接配置吗？")
                            .setPositiveButton("删除", (d2, w2) -> {
                                ExoHostProfileStore.removeHost(this, host.hostId);
                                desktopConnectedCached = false;
                                remoteEngineOnlineCached = false;
                                updateTopConnectionPill();
                                refreshDrawerData();
                                showPairConnectDialog();
                            })
                            .setNegativeButton("取消", null));
                });
                itemCard.addView(actRow);
                hostsCard.addView(itemCard);
            }
        }
        box.addView(hostsCard);

        // ==================== 区块 2：一键接入新主机（4G / Wi-Fi / 热点 / USB 全场景永远亮起可用） ====================
        LinearLayout addCard = makeCard(theme.bg, theme.borderStrong, 14);
        addCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        aclp.topMargin = dp(12);
        addCard.setLayoutParams(aclp);

        TextView tvAddHead = new TextView(this);
        tvAddHead.setText("一键接入新主机");
        tvAddHead.setTextColor(textPrimary);
        tvAddHead.setTextSize(14.5f);
        tvAddHead.setTypeface(null, Typeface.BOLD);
        addCard.addView(tvAddHead);

        final String clipText = readClipboardPlainText();
        final boolean hasPairClip = ExoE2eeCrypto.looksLikePairClipboardText(clipText);
        TextView tvAddSub = new TextView(this);
        if (hasPairClip) {
            tvAddSub.setText("已检测到剪贴板里的配对链接，点下方按钮即可一键导入全部通道与加密密钥。");
            tvAddSub.setTextColor(greenText);
        } else {
            tvAddSub.setText("4G、Wi-Fi、热点与 USB 全场景可用。电脑复制配对链接后，点此一键导入。");
            tvAddSub.setTextColor(textSub);
        }
        tvAddSub.setTextSize(12f);
        tvAddSub.setLineSpacing(dp(2), 1.0f);
        tvAddSub.setPadding(0, dp(4), 0, dp(10));
        addCard.addView(tvAddSub);

        Button btnPasteLink = makeActionBtn("粘贴配对链接", theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(btnPasteLink, 42, 12, 8);
        btnPasteLink.setOnClickListener(v -> {
            String curClip = readClipboardPlainText();
            if (ExoE2eeCrypto.looksLikePairClipboardText(curClip)) {
                if (importExoPairUriAndConnect(curClip, true)) {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                }
            } else {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                showPasteExoPairDialog();
            }
        });
        addCard.addView(btnPasteLink, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout subAddRow = new LinearLayout(this);
        subAddRow.setOrientation(LinearLayout.HORIZONTAL);
        subAddRow.setBaselineAligned(false);
        subAddRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams sarLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        sarLp.topMargin = dp(8);
        subAddRow.setLayoutParams(sarLp);

        final String targetLanUrl = !snap.discoveredLanUrl.isEmpty()
                ? snap.discoveredLanUrl
                : exoDiscoveredTargetUrl;
        addFlexBtn(subAddRow, "输入电脑 6 位码", theme.surface, theme.textPrimary, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showEnterDesktopSixDigitCodeDialog(targetLanUrl);
        });
        addFlexBtn(subAddRow, "远程地址接入", theme.surface, theme.textPrimary, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showRemoteEngineManualDialog();
        });
        addCard.addView(subAddRow);
        box.addView(addCard);

        // ==================== 区块 3：同局域网 / 个人热点快速配对（含预计算 6 位本机码） ====================
        final boolean lanPairReady = snap.lanCapable;
        final boolean hotspotOnlyLan = snap.hotspotActive && !snap.wifiConnected;

        LinearLayout lanCard = makeCard(
                lanPairReady ? theme.bg : theme.surface,
                lanPairReady ? theme.borderStrong : theme.border,
                14);
        lanCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams lanCardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lanCardLp.topMargin = dp(12);
        lanCard.setLayoutParams(lanCardLp);

        if (hotspotOnlyLan) {
            LinearLayout hsBanner = new LinearLayout(this);
            hsBanner.setOrientation(LinearLayout.HORIZONTAL);
            hsBanner.setBaselineAligned(false);
            hsBanner.setGravity(Gravity.CENTER_VERTICAL);
            hsBanner.setPadding(dp(10), dp(7), dp(10), dp(7));
            GradientDrawable hbBg = new GradientDrawable();
            hbBg.setColor(ThemeManager.parseColorSafe(theme.greenSoftHex(), surfaceColor));
            hbBg.setStroke(Math.max(1, dp(1) / 2), greenColor);
            hbBg.setCornerRadius(dp(10));
            hsBanner.setBackground(hbBg);

            TextView tvHs = new TextView(this);
            tvHs.setText("个人热点局域网已就绪 · 自动发现连上热点的电脑");
            tvHs.setTextColor(greenText);
            tvHs.setTextSize(11.8f);
            tvHs.setTypeface(null, Typeface.BOLD);
            hsBanner.addView(tvHs);

            LinearLayout.LayoutParams hbp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            hbp.bottomMargin = dp(9);
            lanCard.addView(hsBanner, hbp);
        } else if (!lanPairReady) {
            LinearLayout lockBanner = new LinearLayout(this);
            lockBanner.setOrientation(LinearLayout.HORIZONTAL);
            lockBanner.setBaselineAligned(false);
            lockBanner.setGravity(Gravity.CENTER_VERTICAL);
            lockBanner.setPadding(dp(10), dp(8), dp(10), dp(8));
            GradientDrawable lbBg = new GradientDrawable();
            lbBg.setColor(ThemeManager.parseColorSafe(theme.amberSoftHex(), surfaceColor));
            lbBg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, borderColor));
            lbBg.setCornerRadius(dp(10));
            lockBanner.setBackground(lbBg);

            TextView tvLockReason = new TextView(this);
            tvLockReason.setText("当前未连 Wi-Fi 或个人热点 · 连上后自动亮起\n不影响 USB 与远程直连");
            tvLockReason.setTextColor(amberText);
            tvLockReason.setTextSize(11.5f);
            tvLockReason.setTypeface(null, Typeface.BOLD);
            tvLockReason.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            lockBanner.addView(tvLockReason);

            Button btnGoWifi = makeActionBtn("去连 Wi-Fi", theme.bg, theme.textPrimary);
            btnGoWifi.setTextSize(11.2f);
            applyBtnHeightSpec(btnGoWifi, 30, 10, 4);
            LinearLayout.LayoutParams gwLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            gwLp.setMarginStart(dp(8));
            btnGoWifi.setLayoutParams(gwLp);
            btnGoWifi.setOnClickListener(v -> {
                pairConnectDialogShouldReopenOnResume = true;
                WirelessAdbPairer.openWifiSettings(this);
            });
            lockBanner.addView(btnGoWifi);

            LinearLayout.LayoutParams lbp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            lbp.bottomMargin = dp(10);
            lanCard.addView(lockBanner, lbp);
        }

        LinearLayout lanInner = new LinearLayout(this);
        lanInner.setOrientation(LinearLayout.VERTICAL);
        if (!lanPairReady) {
            lanInner.setAlpha(0.56f);
        }

        TextView tvLanTitle = new TextView(this);
        tvLanTitle.setText(hotspotOnlyLan ? "热点局域网快速配对" : "同局域网快速配对");
        tvLanTitle.setTextColor(textPrimary);
        tvLanTitle.setTextSize(14.5f);
        tvLanTitle.setTypeface(null, Typeface.BOLD);
        lanInner.addView(tvLanTitle);

        TextView tvLanDesc = new TextView(this);
        tvLanDesc.setText("手机与电脑连着同一 Wi-Fi 或个人热点时，把下方 6 位码填入电脑，或直接点发现到的电脑配对。");
        tvLanDesc.setTextColor(textSub);
        tvLanDesc.setTextSize(12f);
        tvLanDesc.setLineSpacing(dp(2), 1.0f);
        tvLanDesc.setPadding(0, dp(4), 0, dp(10));
        lanInner.addView(tvLanDesc);

        // 若 UDP 8956 发现了同网/热点电脑，直接列出供一键点击连接
        List<ExoRemoteClient.DiscoveredEngineHost> foundHosts = !cachedUdpDiscoveredHosts.isEmpty()
                ? cachedUdpDiscoveredHosts : ExoRemoteClient.getLastDiscoveredEngineHosts();
        if (lanPairReady && !foundHosts.isEmpty()) {
            for (final ExoRemoteClient.DiscoveredEngineHost found : foundHosts) {
                LinearLayout foundRow = new LinearLayout(this);
                foundRow.setOrientation(LinearLayout.HORIZONTAL);
                foundRow.setBaselineAligned(false);
                foundRow.setGravity(Gravity.CENTER_VERTICAL);
                foundRow.setPadding(dp(10), dp(8), dp(10), dp(8));
                GradientDrawable frBg = new GradientDrawable();
                frBg.setColor(surfaceColor);
                frBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
                frBg.setCornerRadius(dp(10));
                foundRow.setBackground(frBg);
                LinearLayout.LayoutParams frlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                frlp.bottomMargin = dp(8);
                foundRow.setLayoutParams(frlp);

                TextView tvFoundName = new TextView(this);
                tvFoundName.setText("发现电脑：" + found.hostName);
                tvFoundName.setTextColor(textPrimary);
                tvFoundName.setTextSize(12.5f);
                tvFoundName.setTypeface(null, Typeface.BOLD);
                tvFoundName.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                foundRow.addView(tvFoundName);

                Button btnPickFound = makeActionBtn("点击配对", theme.primaryBtnBg, theme.primaryBtnFg);
                btnPickFound.setTextSize(11.2f);
                applyBtnHeightSpec(btnPickFound, 30, 10, 4);
                btnPickFound.setOnClickListener(v -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    startDirectionBApprovalFlow(ExoRemoteClient.normalizeExoBaseUrl(found.primaryLanUrl()));
                });
                foundRow.addView(btnPickFound, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                lanInner.addView(foundRow);
            }
        }

        String pairCode = snap.precomputedPairCode;
        String formattedCode = pairCode.length() == 6
                ? (pairCode.substring(0, 3) + " " + pairCode.substring(3))
                : pairCode;
        TextView tvCode = new TextView(this);
        tvCode.setText(formattedCode);
        tvCode.setTextColor(textPrimary);
        tvCode.setTextSize(24f);
        tvCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvCode.setGravity(Gravity.CENTER);
        tvCode.setPadding(dp(12), dp(11), dp(12), dp(11));
        GradientDrawable codeBg = new GradientDrawable();
        codeBg.setColor(lanPairReady ? surfaceColor : inputBgColor);
        codeBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
        codeBg.setCornerRadius(dp(12));
        tvCode.setBackground(codeBg);
        lanInner.addView(tvCode);

        LinearLayout lanBtnRow = new LinearLayout(this);
        lanBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        lanBtnRow.setBaselineAligned(false);
        lanBtnRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams lbrLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lbrLp.topMargin = dp(10);
        lanBtnRow.setLayoutParams(lbrLp);

        Button btnOneTap = addFlexBtnRet(lanBtnRow, "请求电脑确认", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            startDirectionBApprovalFlow(targetLanUrl);
        });
        btnOneTap.setEnabled(lanPairReady);
        btnOneTap.setAlpha(lanPairReady ? 1.0f : 0.42f);

        Button btnScanLan = addFlexBtnRet(lanBtnRow, "刷新发现", theme.surface, theme.textPrimary, v -> {
            toast("正在搜寻同网与热点电脑…");
            probeDesktopConnectionStatusAsync();
        });
        btnScanLan.setEnabled(lanPairReady);
        btnScanLan.setAlpha(lanPairReady ? 1.0f : 0.42f);
        lanInner.addView(lanBtnRow);

        lanCard.addView(lanInner);
        box.addView(lanCard);

        dlgRef[0] = showThemedDialog(createThemedDialogBuilder()
                .setView(scroll)
                .setNegativeButton("关闭", null));
        activePairConnectDialogRef = new java.lang.ref.WeakReference<>(dlgRef[0]);
        dlgRef[0].setOnDismissListener(d -> {
            if (!pairConnectDialogReplacing) {
                if (activePairConnectDialogRef != null && activePairConnectDialogRef.get() == d) {
                    activePairConnectDialogRef = null;
                }
                pairConnectDialogShouldReopenOnResume = false;
            }
        });
    }

    private void buildPlusSheet() {
        buildPlusSheet(captureCurrentConnectionSnapshot());
    }

    private void buildPlusSheet(ConnectionStateEngine.Snapshot snapInput) {
        if (plusSheet == null || theme == null) return;
        ConnectionStateEngine.Snapshot snap = snapInput != null ? snapInput : captureCurrentConnectionSnapshot();
        plusSheet.removeAllViews();
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        boolean canPhoto = snap.desktopOnline || snap.localModelConfigured;
        String photoTileTitle = (!snap.desktopOnline && snap.localModelConfigured)
                ? "拍照发给 AI" : "拍图传电脑";
        boolean canPickGallery = snap.desktopOnline || snap.localModelConfigured;
        boolean canSendFile = snap.desktopOnline;

        Object[][] tiles = {
                {MonoIcons.Icon.CAMERA, photoTileTitle, canPhoto, "连电脑或填模型密钥解锁"},
                {MonoIcons.Icon.IMAGE, "选相册", canPickGallery, "连电脑或填模型密钥解锁"},
                {MonoIcons.Icon.FILE, "传文件", canSendFile, "连电脑后解锁"},
                {MonoIcons.Icon.BOOKMARK, "临时备忘", true, ""}
        };
        for (int i = 0; i < tiles.length; i++) {
            final int idx = i;
            MonoIcons.Icon ic = (MonoIcons.Icon) tiles[i][0];
            String title = (String) tiles[i][1];
            boolean unlocked = Boolean.TRUE.equals(tiles[i][2]);
            String lockReason = (String) tiles[i][3];

            LinearLayout tile = new LinearLayout(this);
            tile.setOrientation(LinearLayout.VERTICAL);
            tile.setGravity(Gravity.CENTER);
            tile.setPadding(dp(4), dp(10), dp(4), dp(10));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(surfaceColor);
            bg.setStroke(Math.max(1, dp(1) / 2), borderColor);
            bg.setCornerRadius(dp(12));
            tile.setBackground(bg);

            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
            if (i < tiles.length - 1) tlp.setMarginEnd(dp(8));
            tile.setLayoutParams(tlp);

            ImageView iv = new ImageView(this);
            iv.setImageDrawable(MonoIcons.create(this, ic, 18, unlocked ? textPrimary : textMuted));
            LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            ivLp.gravity = Gravity.CENTER_HORIZONTAL;
            tile.addView(iv, ivLp);

            TextView tv = new TextView(this);
            tv.setText(title);
            tv.setTextColor(unlocked ? textPrimary : textSub);
            tv.setTextSize(11.5f);
            tv.setTypeface(null, unlocked ? Typeface.BOLD : Typeface.NORMAL);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(6), 0, 0);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tile.addView(tv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            if (!unlocked && lockReason != null && !lockReason.isEmpty()) {
                TextView tvLock = new TextView(this);
                tvLock.setText(lockReason);
                tvLock.setTextColor(textMuted);
                tvLock.setTextSize(9.5f);
                tvLock.setGravity(Gravity.CENTER);
                tvLock.setMaxLines(2);
                tvLock.setLineSpacing(dp(1), 1.0f);
                tvLock.setPadding(dp(2), dp(3), dp(2), 0);
                tile.addView(tvLock, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            }

            if (unlocked) {
                tile.setEnabled(true);
                tile.setClickable(true);
                tile.setAlpha(1.0f);
                tile.setOnClickListener(v -> {
                    setPlusSheetOpen(false);
                    if (idx == 0) {
                        launchCameraCapture(snap.desktopOnline ? CAMERA_MODE_EXO : CAMERA_MODE_CHAT);
                    } else if (idx == 1) {
                        pendingSandboxUploadAfterPick = false;
                        Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                        pick.setType("image/*");
                        pick.addCategory(Intent.CATEGORY_OPENABLE);
                        startActivityForResult(Intent.createChooser(pick, "选择图片"), REQ_PICK_IMAGE);
                    } else if (idx == 2) {
                        Intent pickFile = new Intent(Intent.ACTION_GET_CONTENT);
                        pickFile.setType("*/*");
                        pickFile.addCategory(Intent.CATEGORY_OPENABLE);
                        startActivityForResult(Intent.createChooser(pickFile, "选择要发送的文件"), REQ_PICK_FILE);
                    } else if (idx == 3) {
                        showQuickTempMemoDialog();
                    }
                });
            } else {
                tile.setEnabled(false);
                tile.setClickable(false);
                tile.setFocusable(false);
                tile.setAlpha(0.45f);
            }
            plusSheet.addView(tile);
        }
    }

    private void showPhotoNeedPcPromptCard() {
        if (layoutMessages == null || theme == null) return;
        LinearLayout card = makeCard(theme.surface, theme.border, 16);
        card.setPadding(dp(14), dp(12), dp(14), dp(12));

        TextView tvMsg = new TextView(this);
        tvMsg.setText("当前还没连上电脑，暂时无法把照片直接传到电脑窗口。你可以先连电脑，或直接拍照发给手机模型识别。");
        tvMsg.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvMsg.setTextSize(13f * theme.fontScale);
        tvMsg.setLineSpacing(dp(2), 1.0f);
        tvMsg.setPadding(0, 0, 0, dp(10));
        card.addView(tvMsg);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        addFlexBtn(row, "去连电脑", theme.primaryBtnBg, theme.primaryBtnFg, v -> showPairConnectDialog());
        addFlexBtn(row, "拍照发给手机模型", theme.bg, theme.textPrimary, v -> launchCameraCapture(CAMERA_MODE_CHAT));
        card.addView(row);

        layoutMessages.addView(card);
        scrollToBottom();
    }

    private void togglePlusSheet() {
        setPlusSheetOpen(!plusSheetOpen);
    }

    private void setPlusSheetOpen(boolean open) {
        plusSheetOpen = open;
        if (open) {
            buildPlusSheet();
        }
        if (plusSheet != null) {
            plusSheet.setVisibility(open ? View.VISIBLE : View.GONE);
        }
        if (btnPlus != null && theme != null) {
            int fg = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
            btnPlus.setImageDrawable(MonoIcons.create(this,
                    open ? MonoIcons.Icon.CLOSE : MonoIcons.Icon.PLUS, 18, fg));
        }
    }

    private void updateVoiceSendButtonUi() {
        if (btnVoiceSend == null || ivVoiceSendIcon == null || tvVoiceSendLabel == null || theme == null) return;
        String text = etInput != null ? etInput.getText().toString().trim() : "";
        boolean hasContent = !text.isEmpty() || (pendingImageJpegB64 != null && !pendingImageJpegB64.isEmpty());
        boolean listening = UniversalVoiceEngine.isListening() || voiceHoldToTalkActive;
        boolean micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;

        int bgColor;
        int fgColor;
        if (listening && voiceHoldCancelPending) {
            bgColor = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_RED, Color.RED);
            fgColor = Color.WHITE;
        } else if (listening) {
            bgColor = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN);
            fgColor = Color.WHITE;
        } else if (!hasContent && !micGranted) {
            bgColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
            fgColor = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        } else {
            bgColor = ThemeManager.parseColorSafe(theme.primaryBtnBg, Color.BLACK);
            fgColor = ThemeManager.parseColorSafe(theme.primaryBtnFg, Color.WHITE);
        }

        GradientDrawable pill = new GradientDrawable();
        pill.setColor(bgColor);
        if (!listening && !hasContent && !micGranted) {
            pill.setStroke(Math.max(1, dp(1)), ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY));
        }
        pill.setCornerRadius(dp(20));
        btnVoiceSend.setBackground(pill);

        if (hasContent && !listening) {
            ivVoiceSendIcon.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.SEND_UP, 17, fgColor));
            tvVoiceSendLabel.setVisibility(View.GONE);
            btnVoiceSend.setPadding(dp(11), dp(8), dp(11), dp(8));
        } else if (listening) {
            ivVoiceSendIcon.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.MIC, 16, fgColor));
            tvVoiceSendLabel.setVisibility(View.VISIBLE);
            tvVoiceSendLabel.setText(voiceHoldCancelPending ? "松手取消" : "松开发送");
            tvVoiceSendLabel.setTextColor(fgColor);
            btnVoiceSend.setPadding(dp(14), dp(8), dp(14), dp(8));
        } else if (!micGranted) {
            ivVoiceSendIcon.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.MIC, 16, fgColor));
            tvVoiceSendLabel.setVisibility(View.VISIBLE);
            tvVoiceSendLabel.setText("开启语音");
            tvVoiceSendLabel.setTextColor(fgColor);
            btnVoiceSend.setPadding(dp(14), dp(8), dp(14), dp(8));
        } else {
            ivVoiceSendIcon.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.MIC, 16, fgColor));
            tvVoiceSendLabel.setVisibility(View.VISIBLE);
            tvVoiceSendLabel.setText(busy ? "插话" : "按住说话");
            tvVoiceSendLabel.setTextColor(fgColor);
            btnVoiceSend.setPadding(dp(14), dp(8), dp(14), dp(8));
        }
    }

    private boolean isHoldToTalkModeReady() {
        String text = etInput != null ? etInput.getText().toString().trim() : "";
        boolean hasContent = !text.isEmpty() || (pendingImageJpegB64 != null && !pendingImageJpegB64.isEmpty());
        boolean micGranted = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED;
        return !hasContent && micGranted;
    }

    private boolean handleVoiceSendTouch(View v, MotionEvent ev) {
        if (ev == null) return false;
        int action = ev.getActionMasked();
        if (!voiceHoldToTalkActive && !isHoldToTalkModeReady()) {
            // 输入框有内容（显示发送按钮）或尚未授麦克风权限（显示开启语音）时，交由正常 OnClickListener 处理
            return false;
        }
        if (action == MotionEvent.ACTION_DOWN) {
            if (UniversalVoiceEngine.isListening()) {
                return false;
            }
            voiceHoldToTalkActive = true;
            voiceHoldCancelPending = false;
            voiceHoldStartY = ev.getRawY();
            if (v != null && v.getParent() != null) {
                v.getParent().requestDisallowInterceptTouchEvent(true);
            }
            try {
                FeedbackController.pulseListen(this);
            } catch (Throwable ignored) {}
            startChatVoiceCapture(false);
            updateVoiceSendButtonUi();
            if (etInput != null) {
                etInput.setHint("正在听你说，松开发送（上滑取消）...");
            }
            return true;
        }
        if (!voiceHoldToTalkActive) {
            return false;
        }
        if (action == MotionEvent.ACTION_MOVE) {
            boolean wantCancel = (voiceHoldStartY - ev.getRawY()) > dp(72);
            if (wantCancel != voiceHoldCancelPending) {
                voiceHoldCancelPending = wantCancel;
                updateVoiceSendButtonUi();
                if (etInput != null) {
                    etInput.setHint(wantCancel ? "松手取消语音..." : "正在听你说，松开发送（上滑取消）...");
                }
            }
            return true;
        }
        if (action == MotionEvent.ACTION_UP) {
            boolean cancelled = voiceHoldCancelPending;
            voiceHoldToTalkActive = false;
            voiceHoldCancelPending = false;
            if (v != null && v.getParent() != null) {
                v.getParent().requestDisallowInterceptTouchEvent(false);
            }
            if (cancelled) {
                manualVoiceStop = true;
                CommandCoordinator.cancelPendingContinuousVoiceTurn();
                UniversalVoiceEngine.stopListening(this);
                resetVoiceInputButtonUi();
                toast("已取消本次语音");
            } else {
                manualVoiceStop = false;
                CommandCoordinator.cancelPendingContinuousVoiceTurn();
                UniversalVoiceEngine.finishAndCommitNow(this);
                updateVoiceSendButtonUi();
                if (etInput != null) {
                    etInput.setHint("正在识别语音...");
                }
            }
            return true;
        }
        if (action == MotionEvent.ACTION_CANCEL) {
            voiceHoldToTalkActive = false;
            voiceHoldCancelPending = false;
            if (v != null && v.getParent() != null) {
                v.getParent().requestDisallowInterceptTouchEvent(false);
            }
            manualVoiceStop = true;
            CommandCoordinator.cancelPendingContinuousVoiceTurn();
            UniversalVoiceEngine.stopListening(this);
            resetVoiceInputButtonUi();
            return true;
        }
        return true;
    }

    private void handleVoiceOrSendClick() {
        String text = etInput != null ? etInput.getText().toString().trim() : "";
        boolean hasContent = !text.isEmpty() || (pendingImageJpegB64 != null && !pendingImageJpegB64.isEmpty());
        if (hasContent && !UniversalVoiceEngine.isListening()) {
            submitInputFromWorkbench();
        } else {
            handleVoiceButtonClick();
        }
    }

    private void showQuickTempMemoDialog() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(14), dp(18), dp(6));
        box.setBackgroundColor(Color.TRANSPARENT);

        EditText etTopic = makeStyledEdit("", "例如：菜鸟驿站 4-2-1088", false);
        EditText etNote = makeStyledEdit("", "补充说明（选填，例如：东门 2 号柜）", false);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = dp(8);
        etNote.setLayoutParams(nlp);
        box.addView(etTopic);
        box.addView(etNote);

        showThemedDialog(createThemedDialogBuilder()
                .setTitle("记一条临时备忘")
                .setView(box)
                .setPositiveButton("存下", (d, w) -> {
                    String topic = etTopic.getText().toString().trim();
                    String note = etNote.getText().toString().trim();
                    if (!topic.isEmpty()) {
                        DualMemoryVault.addPocketItem(this, "errand", topic, note, 24);
                        refreshDrawerData();
                        renderAssembledDeck(Collections.emptySet());
                        toast("已存入临时备忘");
                    }
                })
                .setNegativeButton("取消", null));
    }

    private void handlePickedFileForShareOrSend(Uri uri) {
        if (uri == null) return;
        new Thread(() -> {
            String name = "文件";
            String previewText = "";
            try {
                android.database.Cursor c = getContentResolver().query(uri, null, null, null, null);
                if (c != null) {
                    try {
                        int nameIdx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                        if (nameIdx >= 0 && c.moveToFirst()) {
                            String n = c.getString(nameIdx);
                            if (n != null && !n.trim().isEmpty()) name = n.trim();
                        }
                    } finally {
                        c.close();
                    }
                }
                try (java.io.InputStream is = getContentResolver().openInputStream(uri)) {
                    if (is != null) {
                        byte[] buf = new byte[4096];
                        int n = is.read(buf);
                        if (n > 0) {
                            String raw = new String(buf, 0, n, java.nio.charset.StandardCharsets.UTF_8);
                            if (!raw.contains("\u0000")) {
                                previewText = raw.trim();
                            }
                        }
                    }
                }
            } catch (Throwable ignored) {}
            final String finalName = name;
            final String finalPreview = previewText;
            runOnUiThread(() -> renderShareIntakeCard(
                    "已选择文件：" + finalName,
                    !finalPreview.isEmpty()
                            ? (finalPreview.length() > 140 ? finalPreview.substring(0, 140) + "..." : finalPreview)
                            : ("文件名：" + finalName),
                    !finalPreview.isEmpty() ? finalPreview : ("文件：" + finalName),
                    null));
        }).start();
    }

    // ==================== 左滑抽屉与华为平板常驻左栏 ====================

    private void buildDrawerContent() {
        if (theme == null) theme = ThemeManager.load(this);
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int inputBgColor = ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        drawerContentRoot = new LinearLayout(this);
        drawerContentRoot.setOrientation(LinearLayout.VERTICAL);
        drawerContentRoot.setBackgroundColor(surfaceColor);

        // 顶部标题与搜索框
        LinearLayout topWrap = new LinearLayout(this);
        topWrap.setOrientation(LinearLayout.VERTICAL);
        topWrap.setPadding(dp(14), dp(12), dp(14), dp(10));

        LinearLayout headRow = new LinearLayout(this);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setBaselineAligned(false);
        headRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView ivBrand = new ImageView(this);
        ivBrand.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.EMBLEM, 17, textPrimary));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.setMarginEnd(dp(7));
        headRow.addView(ivBrand, blp);

        TextView tvHead = new TextView(this);
        tvHead.setText("随身助理");
        tvHead.setTextColor(textPrimary);
        tvHead.setTextSize(14.5f);
        tvHead.setTypeface(null, Typeface.BOLD);
        tvHead.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        headRow.addView(tvHead);

        ImageView btnDrawerNew = new ImageView(this);
        btnDrawerNew.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.NEW_CHAT, 17, textSub));
        btnDrawerNew.setPadding(dp(8), dp(8), dp(8), dp(8));
        btnDrawerNew.setOnClickListener(v -> {
            closeMobileDrawer();
            createAndSwitchNewSession();
        });
        headRow.addView(btnDrawerNew, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        topWrap.addView(headRow);

        LinearLayout searchWrap = new LinearLayout(this);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setBaselineAligned(false);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        searchWrap.setPadding(dp(10), dp(4), dp(10), dp(4));
        searchWrap.setMinimumHeight(dp(36));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(inputBgColor);
        sbg.setCornerRadius(dp(10));
        searchWrap.setBackground(sbg);
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        swlp.topMargin = dp(10);
        searchWrap.setLayoutParams(swlp);

        ImageView ivSearch = new ImageView(this);
        ivSearch.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.SEARCH, 15, textSub));
        LinearLayout.LayoutParams islp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        islp.setMarginEnd(dp(8));
        searchWrap.addView(ivSearch, islp);

        etDrawerSearch = new EditText(this);
        etDrawerSearch.setText(drawerSearchQuery);
        etDrawerSearch.setHint("搜聊过的事或记下的内容");
        etDrawerSearch.setTextColor(textPrimary);
        etDrawerSearch.setHintTextColor(textMuted);
        etDrawerSearch.setTextSize(13f);
        etDrawerSearch.setSingleLine(true);
        etDrawerSearch.setBackground(null);
        etDrawerSearch.setPadding(0, dp(4), 0, dp(4));
        etDrawerSearch.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        etDrawerSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                drawerSearchQuery = s != null ? s.toString().trim() : "";
                refreshDrawerData();
            }
        });
        searchWrap.addView(etDrawerSearch);
        topWrap.addView(searchWrap);

        // 左侧抽屉快捷直达：已配置有效远程通道时展示一行极简入口
        drawerRemoteShortcutRow = new LinearLayout(this);
        drawerRemoteShortcutRow.setOrientation(LinearLayout.HORIZONTAL);
        drawerRemoteShortcutRow.setBaselineAligned(false);
        drawerRemoteShortcutRow.setGravity(Gravity.CENTER_VERTICAL);
        drawerRemoteShortcutRow.setPadding(dp(11), dp(8), dp(11), dp(8));
        GradientDrawable drBg = new GradientDrawable();
        drBg.setColor(bgColor);
        drBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
        drBg.setCornerRadius(dp(10));
        drawerRemoteShortcutRow.setBackground(drBg);
        LinearLayout.LayoutParams drlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        drlp.topMargin = dp(8);
        drawerRemoteShortcutRow.setLayoutParams(drlp);

        tvDrawerRemoteLabel = new TextView(this);
        tvDrawerRemoteLabel.setText("打开远程页");
        tvDrawerRemoteLabel.setTextColor(textPrimary);
        tvDrawerRemoteLabel.setTextSize(12.8f);
        tvDrawerRemoteLabel.setTypeface(null, Typeface.BOLD);
        tvDrawerRemoteLabel.setSingleLine(true);
        tvDrawerRemoteLabel.setEllipsize(TextUtils.TruncateAt.END);
        tvDrawerRemoteLabel.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        drawerRemoteShortcutRow.addView(tvDrawerRemoteLabel);

        ImageView ivRemoteArrow = new ImageView(this);
        ivRemoteArrow.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CHEVRON_RIGHT, 14, textSub));
        drawerRemoteShortcutRow.addView(ivRemoteArrow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        drawerRemoteShortcutRow.setOnClickListener(v -> {
            closeMobileDrawer();
            RemoteWebChannelManager.Config rc = RemoteWebChannelManager.loadConfig(this);
            if (rc.hasValidUrl()) {
                boolean ok = RemoteWebChannelManager.openInCustomTab(
                        this, rc.url, theme.isDark, rc.preferredBrowserPackage);
                if (!ok) {
                    toastLong("未能拉起本机浏览器，请检查系统浏览器设置");
                }
            } else {
                showPairConnectDialog();
            }
        });
        drawerRemoteShortcutRow.setVisibility(View.GONE);
        topWrap.addView(drawerRemoteShortcutRow);

        drawerContentRoot.addView(topWrap);

        // 中部可滚三段（随手暂存 / 我记住的事 / 以前聊过）
        ScrollView drawerScroll = new ScrollView(this);
        drawerScroll.setVerticalScrollBarEnabled(false);
        drawerScroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(dp(14), dp(4), dp(14), dp(14));
        drawerScroll.addView(body);

        // 段 1：临时备忘
        drawerTempCount = addDrawerSectionHeader(body, "临时备忘", "0 项", false);
        drawerTempList = new LinearLayout(this);
        drawerTempList.setOrientation(LinearLayout.VERTICAL);
        body.addView(drawerTempList);

        // 段 2：我记住的事
        drawerMemSyncLabel = addDrawerSectionHeader(body, "我记住的事",
                memorySyncedWithDesktop ? "与电脑同步" : "本机保存", true);
        drawerMemList = new LinearLayout(this);
        drawerMemList.setOrientation(LinearLayout.VERTICAL);
        body.addView(drawerMemList);

        // 段 3：以前聊过
        addDrawerSectionHeader(body, "以前聊过", "按时间", true);
        drawerHistoryList = new LinearLayout(this);
        drawerHistoryList.setOrientation(LinearLayout.VERTICAL);
        body.addView(drawerHistoryList);

        drawerContentRoot.addView(drawerScroll);

        // 底部固定栏上方极轻单行入口：装配台（实线已装 + 虚线待装/锁灰全景）
        View deckDiv = new View(this);
        deckDiv.setBackgroundColor(borderColor);
        drawerContentRoot.addView(deckDiv, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        drawerOrganDeckRow = new LinearLayout(this);
        drawerOrganDeckRow.setOrientation(LinearLayout.HORIZONTAL);
        drawerOrganDeckRow.setBaselineAligned(false);
        drawerOrganDeckRow.setGravity(Gravity.CENTER_VERTICAL);
        drawerOrganDeckRow.setMinimumHeight(dp(42));
        drawerOrganDeckRow.setPadding(dp(18), dp(9), dp(16), dp(9));

        ImageView ivDeck = new ImageView(this);
        ivDeck.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.DECK, 15, textPrimary));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dlp.setMarginEnd(dp(9));
        drawerOrganDeckRow.addView(ivDeck, dlp);

        TextView tvDeckTitle = new TextView(this);
        tvDeckTitle.setText("功能面板");
        tvDeckTitle.setTextColor(textPrimary);
        tvDeckTitle.setTextSize(13.2f);
        tvDeckTitle.setTypeface(null, Typeface.BOLD);
        tvDeckTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        drawerOrganDeckRow.addView(tvDeckTitle);

        tvDrawerDeckMeta = new TextView(this);
        int activeDeckCount = DynamicSurfaceAssembler.getActiveModules(this).size();
        tvDrawerDeckMeta.setText(activeDeckCount > 0 ? ("当前显示 " + activeDeckCount + " 项") : "选择显示");
        tvDrawerDeckMeta.setTextColor(textMuted);
        tvDrawerDeckMeta.setTextSize(11.5f);
        LinearLayout.LayoutParams dmlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        dmlp.setMarginEnd(dp(4));
        drawerOrganDeckRow.addView(tvDrawerDeckMeta, dmlp);

        ImageView ivDeckChevron = new ImageView(this);
        ivDeckChevron.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CHEVRON_RIGHT, 13, textSub));
        drawerOrganDeckRow.addView(ivDeckChevron, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        drawerOrganDeckRow.setOnClickListener(v -> {
            closeMobileDrawer();
            showOrganDeckDialog();
        });
        drawerContentRoot.addView(drawerOrganDeckRow);

        // 底部固定栏：设置 + 亮暗一键切
        View footDiv = new View(this);
        footDiv.setBackgroundColor(borderColor);
        drawerContentRoot.addView(footDiv, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        LinearLayout footer = new LinearLayout(this);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setBaselineAligned(false);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(dp(12), dp(8), dp(12), dp(10));

        LinearLayout btnSettingsRow = new LinearLayout(this);
        btnSettingsRow.setOrientation(LinearLayout.HORIZONTAL);
        btnSettingsRow.setBaselineAligned(false);
        btnSettingsRow.setGravity(Gravity.CENTER_VERTICAL);
        btnSettingsRow.setMinimumHeight(dp(38));
        btnSettingsRow.setPadding(dp(8), dp(6), dp(8), dp(6));
        btnSettingsRow.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ImageView ivGear = new ImageView(this);
        ivGear.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.SETTINGS, 16, textPrimary));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        glp.setMarginEnd(dp(8));
        btnSettingsRow.addView(ivGear, glp);
        TextView tvSet = new TextView(this);
        tvSet.setText("设置");
        tvSet.setTextColor(textPrimary);
        tvSet.setTextSize(13.5f);
        tvSet.setTypeface(null, Typeface.BOLD);
        btnSettingsRow.addView(tvSet);
        btnSettingsRow.setOnClickListener(v -> showSettingsDialog());
        footer.addView(btnSettingsRow);

        drawerThemeBtn = new ImageView(this);
        drawerThemeBtn.setImageDrawable(MonoIcons.create(this,
                theme.isDark ? MonoIcons.Icon.SUN : MonoIcons.Icon.MOON, 17, textSub));
        drawerThemeBtn.setPadding(dp(9), dp(9), dp(9), dp(9));
        drawerThemeBtn.setContentDescription("切换明暗主题");
        drawerThemeBtn.setOnClickListener(v -> {
            ThemeManager.toggleLightDark(this);
            applyTheme();
            toast(theme.isDark ? "已切换为暗色" : "已切换为亮色");
        });
        footer.addView(drawerThemeBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        drawerContentRoot.addView(footer);
    }

    private TextView addDrawerSectionHeader(LinearLayout parent, String title, String meta, boolean withTopGap) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(2), withTopGap ? dp(14) : dp(2), dp(2), dp(7));

        TextView tvT = new TextView(this);
        tvT.setText(title);
        tvT.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvT.setTextSize(11.5f);
        tvT.setTypeface(null, Typeface.BOLD);
        tvT.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tvT);

        TextView tvM = new TextView(this);
        tvM.setText(meta);
        tvM.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
        tvM.setTextSize(11f);
        row.addView(tvM);
        parent.addView(row);
        return tvM;
    }

    private List<DualMemoryVault.MemoryCard> getEffectiveMemoryCardsSnapshot() {
        if (!remoteMemoryCacheLoaded) {
            remoteMemoryCacheLoaded = true;
            if (cachedMemoryCards.isEmpty()) {
                cachedMemoryCards.addAll(DualMemoryVault.loadCachedRemoteMemoryCards(this));
            }
        }
        List<DualMemoryVault.MemoryCard> local = DualMemoryVault.loadHumanMemoryCards(this);
        if (cachedMemoryCards.isEmpty()) {
            return local;
        }
        return DualMemoryVault.mergeLocalAndRemoteCards(local, cachedMemoryCards);
    }

    private void syncRemoteMemoryCardsAsync() {
        if (!ConfigManager.isExoPaired(this) || AutoStealthGuard.isLevel1ManualStealthActive(this)) {
            memorySyncedWithDesktop = false;
            return;
        }
        new Thread(() -> {
            ExoRemoteClient.MemoryCardsSyncResult res = ExoRemoteClient.fetchExoskeletonMemoryCards(getApplicationContext());
            if (res != null && res.ok) {
                DualMemoryVault.saveCachedRemoteMemoryCards(getApplicationContext(), res.cards);
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (res != null && res.ok) {
                    remoteMemoryCacheLoaded = true;
                    cachedMemoryCards.clear();
                    cachedMemoryCards.addAll(res.cards);
                    memorySyncedWithDesktop = true;
                    refreshDrawerData();
                } else {
                    memorySyncedWithDesktop = false;
                }
            });
        }).start();
    }

    private boolean isCanonMemoryCard(DualMemoryVault.MemoryCard card) {
        if (card == null) return false;
        String rp = card.remotePath != null ? card.remotePath.toLowerCase(Locale.ROOT) : "";
        String id = card.id != null ? card.id.toLowerCase(Locale.ROOT) : "";
        return rp.startsWith("cortex/canon/") || rp.contains("/canon/") || id.startsWith("cortex/canon/");
    }

    private void confirmAndMarkMemoryCardStale(DualMemoryVault.MemoryCard card, boolean stale) {
        if (card == null) return;
        if (stale && isCanonMemoryCard(card)) {
            showThemedDialog(createThemedDialogBuilder()
                    .setTitle("确认标为过时")
                    .setMessage("这条属于电脑核心原则记忆，标为过时后电脑端的我的记忆也会同步归档。确认继续吗？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("确认标过时", (d, w) -> markMemoryCardStaleAndSync(card, true, true)));
            return;
        }
        markMemoryCardStaleAndSync(card, stale, false);
    }

    private void markMemoryCardStaleAndSync(DualMemoryVault.MemoryCard card, boolean stale, boolean confirmed) {
        if (card == null) return;
        DualMemoryVault.markMemoryCardStale(this, card.id, card.text, stale);
        long now = System.currentTimeMillis();
        boolean cacheChanged = false;
        for (int i = 0; i < cachedMemoryCards.size(); i++) {
            DualMemoryVault.MemoryCard cur = cachedMemoryCards.get(i);
            if (cur == null) continue;
            boolean samePath = !card.remotePath.isEmpty() && card.remotePath.equals(cur.remotePath);
            boolean sameId = !card.id.isEmpty() && card.id.equals(cur.id);
            boolean sameText = !card.text.isEmpty() && card.text.equals(cur.text);
            if (samePath || sameId || sameText) {
                cachedMemoryCards.set(i, cur.withStale(stale, now));
                cacheChanged = true;
            }
        }
        if (cacheChanged) {
            DualMemoryVault.saveCachedRemoteMemoryCards(getApplicationContext(), cachedMemoryCards);
        }
        refreshDrawerData();
        renderAssembledDeck(Collections.emptySet());
        toast(stale ? "已标为过时，之后不再沿用" : "已恢复该条记忆");
        if (card.isDesktopCortexCard()
                && ConfigManager.isExoPaired(this)
                && !AutoStealthGuard.isLevel1ManualStealthActive(this)) {
            final String remotePath = card.remotePath;
            final String cardId = card.id;
            final String cardText = card.text;
            final boolean sendConfirmed = confirmed;
            new Thread(() -> ExoRemoteClient.syncMemoryCardMarkStale(
                    getApplicationContext(), remotePath, cardId, cardText, stale, sendConfirmed)).start();
        }
    }

    private void refreshDrawerData() {
        if (drawerTempList == null || drawerMemList == null || drawerHistoryList == null || theme == null) return;
        String q = drawerSearchQuery != null ? drawerSearchQuery.toLowerCase(Locale.ROOT) : "";
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int borderStrong = ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        // 0. 远程通道快捷直达行
        if (tvDrawerDeckMeta != null) {
            int deckCount = DynamicSurfaceAssembler.getActiveModules(this).size();
            tvDrawerDeckMeta.setText(deckCount > 0 ? ("当前显示 " + deckCount + " 项") : "选择显示");
        }
        if (drawerRemoteShortcutRow != null) {
            // v4.2.0 彻底清场普通界面电脑网页入口，外部网页书签仅收容在设置进阶选项
            drawerRemoteShortcutRow.setVisibility(View.GONE);
        }

        // 1. 随手暂存
        drawerTempList.removeAllViews();
        JSONArray pocket = DualMemoryVault.loadPocketItems(this, false);
        int activePocketCount = 0;
        int shownPocket = 0;
        for (int i = 0; i < pocket.length() && shownPocket < 6; i++) {
            JSONObject item = pocket.optJSONObject(i);
            if (item == null) continue;
            String st = item.optString("status", "active");
            if ("expired".equals(st)) continue;
            String topic = item.optString("topic", "").trim();
            String note = item.optString("note", "").trim();
            String idStr = item.optString("id", "");
            if ("active".equals(st)) activePocketCount++;
            if (!q.isEmpty() && !(topic + " " + note).toLowerCase(Locale.ROOT).contains(q)) continue;
            shownPocket++;
            boolean done = "done".equals(st);

            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(dp(11), dp(9), dp(11), dp(9));
            GradientDrawable rbg = new GradientDrawable();
            rbg.setColor(bgColor);
            rbg.setStroke(Math.max(1, dp(1) / 2), borderColor);
            rbg.setCornerRadius(dp(12));
            row.setBackground(rbg);
            row.setAlpha(done ? 0.52f : 1f);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(6);
            row.setLayoutParams(rlp);

            FrameLayout checkCircle = new FrameLayout(this);
            int circlePx = dp(18);
            GradientDrawable cbg = new GradientDrawable();
            cbg.setShape(GradientDrawable.OVAL);
            if (done) {
                cbg.setColor(ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN));
            } else {
                cbg.setColor(Color.TRANSPARENT);
                cbg.setStroke(Math.max(2, dp(1)), borderStrong);
            }
            checkCircle.setBackground(cbg);
            if (done) {
                ImageView ivChk = new ImageView(this);
                ivChk.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CHECK, 11, Color.WHITE));
                checkCircle.addView(ivChk, new FrameLayout.LayoutParams(dp(11), dp(11), Gravity.CENTER));
            }
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(circlePx, circlePx);
            clp.setMarginEnd(dp(10));
            row.addView(checkCircle, clp);

            LinearLayout info = new LinearLayout(this);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView tvMain = new TextView(this);
            tvMain.setText(topic);
            tvMain.setTextColor(textPrimary);
            tvMain.setTextSize(13f);
            tvMain.setTypeface(null, Typeface.BOLD);
            tvMain.setSingleLine(true);
            tvMain.setEllipsize(TextUtils.TruncateAt.END);
            if (done) {
                tvMain.setPaintFlags(tvMain.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
            }
            info.addView(tvMain);

            TextView tvSub = new TextView(this);
            tvSub.setText(!note.isEmpty() ? note : (done ? "已完成" : "点一下标完成"));
            tvSub.setTextColor(textSub);
            tvSub.setTextSize(11f);
            tvSub.setSingleLine(true);
            tvSub.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(tvSub);
            row.addView(info);

            row.setOnClickListener(v -> {
                if (!done) {
                    DualMemoryVault.markPocketDone(this, !idStr.isEmpty() ? idStr : topic);
                    refreshDrawerData();
                    renderAssembledDeck(Collections.emptySet());
                    toast("已标为完成");
                }
            });
            drawerTempList.addView(row);
        }
        if (drawerTempCount != null) {
            drawerTempCount.setText(activePocketCount + " 项");
        }
        if (shownPocket == 0) {
            TextView tvEmpty = new TextView(this);
            tvEmpty.setText(q.isEmpty() ? "记下的取件码或临时待办会出现在这里" : "没有找到匹配的暂存");
            tvEmpty.setTextColor(textMuted);
            tvEmpty.setTextSize(12f);
            tvEmpty.setPadding(dp(4), dp(4), dp(4), dp(4));
            drawerTempList.addView(tvEmpty);
        }

        // 2. 我记住的事
        drawerMemList.removeAllViews();
        if (drawerMemSyncLabel != null) {
            drawerMemSyncLabel.setText(memorySyncedWithDesktop ? "与电脑同步" : "本机保存");
        }
        List<DualMemoryVault.MemoryCard> cards = getEffectiveMemoryCardsSnapshot();
        int shownMem = 0;
        for (DualMemoryVault.MemoryCard card : cards) {
            if (shownMem >= 6) break;
            if (!q.isEmpty() && !(card.text + " " + card.category).toLowerCase(Locale.ROOT).contains(q)) continue;
            shownMem++;

            LinearLayout mc = new LinearLayout(this);
            mc.setOrientation(LinearLayout.VERTICAL);
            mc.setPadding(dp(11), dp(9), dp(11), dp(9));
            GradientDrawable mbg = new GradientDrawable();
            mbg.setColor(bgColor);
            mbg.setStroke(Math.max(1, dp(1) / 2), borderColor);
            mbg.setCornerRadius(dp(12));
            mc.setBackground(mbg);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            mlp.bottomMargin = dp(6);
            mc.setLayoutParams(mlp);

            TextView tvText = new TextView(this);
            tvText.setText(card.text);
            tvText.setTextColor(card.stale ? textSub : textPrimary);
            tvText.setTextSize(12.5f);
            tvText.setLineSpacing(dp(2), 1.0f);
            tvText.setMaxLines(3);
            tvText.setEllipsize(TextUtils.TruncateAt.END);
            if (card.stale) {
                tvText.setPaintFlags(tvText.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
            }
            mc.addView(tvText);

            LinearLayout foot = new LinearLayout(this);
            foot.setOrientation(LinearLayout.HORIZONTAL);
            foot.setBaselineAligned(false);
            foot.setGravity(Gravity.CENTER_VERTICAL);
            foot.setPadding(0, dp(4), 0, 0);

            TextView tvCat = new TextView(this);
            tvCat.setText(card.stale ? (card.category + " · 已过时") : card.category);
            tvCat.setTextColor(card.stale ? textSub : textMuted);
            tvCat.setTextSize(11f);
            tvCat.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            foot.addView(tvCat);

            TextView tvStale = new TextView(this);
            tvStale.setText(card.stale ? "恢复" : "标过时");
            tvStale.setTextColor(card.stale ? textPrimary : textSub);
            tvStale.setTextSize(11f);
            tvStale.setPadding(dp(6), dp(2), dp(2), dp(2));
            tvStale.setOnClickListener(v -> confirmAndMarkMemoryCardStale(card, !card.stale));
            foot.addView(tvStale);
            mc.addView(foot);
            drawerMemList.addView(mc);
        }
        if (shownMem == 0) {
            TextView tvEmpty = new TextView(this);
            tvEmpty.setText(q.isEmpty() ? "聊得多了，我会把你常说的习惯记在这里" : "没有找到匹配的记忆");
            tvEmpty.setTextColor(textMuted);
            tvEmpty.setTextSize(12f);
            tvEmpty.setPadding(dp(4), dp(4), dp(4), dp(4));
            drawerMemList.addView(tvEmpty);
        }

        // 3. 以前聊过（按今天 / 昨天 / 更早归组，支持标题与正文搜索）
        drawerHistoryList.removeAllViews();
        HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(this);
        List<HarnessSessionStore.SessionMeta> sessions = HarnessSessionStore.listSessions(this);
        long nowMs = System.currentTimeMillis();
        String lastGroup = "";
        int shownSessions = 0;
        for (HarnessSessionStore.SessionMeta s : sessions) {
            if (s == null) continue;
            String title = (s.title != null && !s.title.trim().isEmpty())
                    ? s.title.trim()
                    : HarnessSessionStore.DEFAULT_SESSION_TITLE;
            if (!q.isEmpty() && !HarnessSessionStore.matchesQuery(this, s, q)) continue;
            shownSessions++;
            String grp = formatSessionDateGroup(s.updatedAt > 0 ? s.updatedAt : s.createdAt, nowMs);
            if (!grp.equals(lastGroup)) {
                lastGroup = grp;
                TextView tvGrp = new TextView(this);
                tvGrp.setText(grp);
                tvGrp.setTextColor(textMuted);
                tvGrp.setTextSize(11f);
                tvGrp.setPadding(dp(6), dp(6), dp(4), dp(2));
                drawerHistoryList.addView(tvGrp);
            }
            boolean isActive = active != null && s.id.equals(active.id);
            TextView tvItem = new TextView(this);
            tvItem.setText(title);
            tvItem.setTextColor(isActive ? textPrimary : textSub);
            tvItem.setTextSize(13f);
            tvItem.setTypeface(null, isActive ? Typeface.BOLD : Typeface.NORMAL);
            tvItem.setSingleLine(true);
            tvItem.setEllipsize(TextUtils.TruncateAt.END);
            tvItem.setPadding(dp(10), dp(8), dp(10), dp(8));
            if (isActive) {
                GradientDrawable abg = new GradientDrawable();
                abg.setColor(bgColor);
                abg.setStroke(Math.max(1, dp(1) / 2), borderColor);
                abg.setCornerRadius(dp(10));
                tvItem.setBackground(abg);
            }
            tvItem.setOnClickListener(v -> {
                if (CommandCoordinator.isAgentLoopRunning()) {
                    toast("当前有任务执行中，请稍候");
                    return;
                }
                HarnessSessionStore.switchSession(this, s.id);
                CommandCoordinator.reloadActiveSessionIntoMemory(this);
                rightPreviewOpen = false;
                activeTab = "chat";
                closeMobileDrawer();
                applySplitPaneLayout(false);
                renderActiveHarnessTimeline();
                refreshDrawerData();
            });
            tvItem.setOnLongClickListener(v -> {
                showSessionManagerDialog();
                return true;
            });
            drawerHistoryList.addView(tvItem);
        }
        if (shownSessions == 0 && !q.isEmpty()) {
            TextView tvAskAi = new TextView(this);
            tvAskAi.setText("没翻到？点这里让助理帮你找「" + drawerSearchQuery + "」");
            tvAskAi.setTextColor(textPrimary);
            tvAskAi.setTextSize(12.5f);
            tvAskAi.setPadding(dp(8), dp(8), dp(8), dp(8));
            tvAskAi.setOnClickListener(v -> {
                String term = drawerSearchQuery;
                closeMobileDrawer();
                CommandCoordinator.dispatchAsync(this, "帮我从记忆和历史记录里找一下关于：" + term, false);
            });
            drawerHistoryList.addView(tvAskAi);
        }
    }

    private static String formatSessionDateGroup(long tsMs, long nowMs) {
        if (tsMs <= 0L) return "今天";
        long dayMs = 24L * 3600_000L;
        long todayStart = nowMs - (nowMs % dayMs);
        if (tsMs >= todayStart) return "今天";
        if (tsMs >= todayStart - dayMs) return "昨天";
        return "更早";
    }

    private void toggleMobileDrawer() {
        if (isDualPaneActive()) return;
        if (mobileDrawerOpen) closeMobileDrawer();
        else openMobileDrawer();
    }

    private void openMobileDrawer() {
        if (isDualPaneActive() || mobileDrawerHost == null || drawerScrim == null) return;
        mountDrawerIntoHost(mobileDrawerHost);
        refreshDrawerData();
        syncRemoteMemoryCardsAsync();
        mobileDrawerOpen = true;
        drawerScrim.setVisibility(View.VISIBLE);
        drawerScrim.setAlpha(0f);
        drawerScrim.animate().alpha(1f).setDuration(200).start();

        mobileDrawerHost.setVisibility(View.VISIBLE);
        int width = dp(308);
        mobileDrawerHost.setTranslationX(-width);
        mobileDrawerHost.animate().translationX(0f).setDuration(220).start();
    }

    private void closeMobileDrawer() {
        if (!mobileDrawerOpen) return;
        mobileDrawerOpen = false;
        if (drawerScrim != null) {
            drawerScrim.animate().alpha(0f).setDuration(180)
                    .withEndAction(() -> {
                        if (!mobileDrawerOpen && drawerScrim != null) {
                            drawerScrim.setVisibility(View.GONE);
                        }
                    }).start();
        }
        if (mobileDrawerHost != null) {
            int width = mobileDrawerHost.getWidth() > 0 ? mobileDrawerHost.getWidth() : dp(308);
            mobileDrawerHost.animate().translationX(-width).setDuration(190)
                    .withEndAction(() -> {
                        if (!mobileDrawerOpen && mobileDrawerHost != null) {
                            mobileDrawerHost.setVisibility(View.GONE);
                        }
                    }).start();
        }
    }

    // ==================== 华为平板右侧成品预览画板 ====================

    private void toggleRightPreviewPane() {
        if (rightPreviewOpen) {
            closeRightPreviewPane();
        } else {
            currentPreviewKind = "result";
            rightPreviewOpen = true;
            applySplitPaneLayout(true);
        }
    }

    private void closeRightPreviewPane() {
        if (!rightPreviewOpen) return;
        rightPreviewOpen = false;
        activeTab = "chat";
        applySplitPaneLayout(false);
    }

    private void openResultPreviewPane(String title, String content) {
        currentPreviewKind = "result";
        currentPreviewTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "内容详情";
        currentPreviewBody = content != null ? content : "";
        currentPreviewSummary = "";
        rightPreviewOpen = true;
        applySplitPaneLayout(true);
    }

    private void renderResultPreviewIntoSidePane() {
        if (layoutTabPanel == null || theme == null) return;
        if (tvPreviewTitle != null) {
            tvPreviewTitle.setText(currentPreviewTitle.isEmpty() ? "内容详情" : currentPreviewTitle);
        }
        layoutTabPanel.removeAllViews();

        final String safeBody = currentPreviewBody != null ? currentPreviewBody : "";
        LinearLayout docCard = makeCard(theme.bg, theme.border, 14);
        LinearLayout mdBox = new LinearLayout(this);
        mdBox.setOrientation(LinearLayout.VERTICAL);
        mdBox.setPadding(0, dp(2), 0, dp(4));
        MarkdownRenderer.renderInto(this, mdBox,
                safeBody.isEmpty() ? "暂无待预览内容，在对话中点「看详情」即可在此展开查看。" : safeBody,
                theme, 13f, theme.textPrimary);
        docCard.addView(mdBox);
        layoutTabPanel.addView(docCard);

        LinearLayout actionCard = makeCard(theme.bg, theme.border, 14);
        LinearLayout footRow = new LinearLayout(this);
        footRow.setOrientation(LinearLayout.HORIZONTAL);
        footRow.setBaselineAligned(false);
        footRow.setGravity(Gravity.CENTER_VERTICAL);
        addFlexBtn(footRow, "复制全文", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            if (safeBody.isEmpty()) {
                toast("当前没有可复制的内容");
                return;
            }
            ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ShellMind", safeBody));
            }
            toast("已复制全文");
        });
        addFlexBtn(footRow, "关闭预览", theme.surface, theme.textPrimary, v -> closeRightPreviewPane());
        actionCard.addView(footRow);
        layoutTabPanel.addView(actionCard);
    }

    // ==================== 用时才出现的清爽两步温和带路卡（零工程黑话） ====================

    private void addBgPermissionGuideCard(String retryPrompt) {
        if (layoutMessages == null || theme == null) return;
        LinearLayout card = makeCard(theme.surface, theme.border, 16);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setBaselineAligned(false);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView ivPhone = new ImageView(this);
        ivPhone.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.PHONE, 15, textPrimary));
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.setMarginEnd(dp(7));
        head.addView(ivPhone, plp);

        TextView tvT = new TextView(this);
        tvT.setText("开启手机后台副屏");
        tvT.setTextColor(textPrimary);
        tvT.setTextSize(13.5f);
        tvT.setTypeface(null, Typeface.BOLD);
        tvT.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(tvT);

        TextView tvMeta = new TextView(this);
        tvMeta.setText("约 1 分钟");
        tvMeta.setTextColor(textMuted);
        tvMeta.setTextSize(11.5f);
        head.addView(tvMeta);
        card.addView(head);

        TextView tvHonestDesc = new TextView(this);
        tvHonestDesc.setText("开启手机后台副屏只需 1 分钟，跟着下面一步步点就行，全程不用连电脑。完成后刚才的任务会自动续跑。");
        tvHonestDesc.setTextColor(textSub);
        tvHonestDesc.setTextSize(12.2f);
        tvHonestDesc.setLineSpacing(dp(2), 1.0f);
        tvHonestDesc.setPadding(0, dp(6), 0, 0);
        card.addView(tvHonestDesc);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setBaselineAligned(false);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        alp.topMargin = dp(10);
        actions.setLayoutParams(alp);

        Button btnGo = makeActionBtn("开始开启向导", theme.primaryBtnBg, theme.primaryBtnFg);
        btnGo.setTextSize(12f);
        applyBtnHeightSpec(btnGo, 34, 14, 5);
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        glp.setMarginEnd(dp(8));
        btnGo.setLayoutParams(glp);
        btnGo.setOnClickListener(v -> showWirelessPairingStepWizard());

        Button btnSkip = makeActionBtn("先不用", theme.bg, theme.textPrimary);
        btnSkip.setTextSize(12f);
        applyBtnHeightSpec(btnSkip, 34, 12, 5);
        btnSkip.setOnClickListener(v -> {
            layoutMessages.removeView(card);
            toast("已收起，下次需要时再提醒");
        });

        actions.addView(btnGo);
        actions.addView(btnSkip);
        card.addView(actions);
        layoutMessages.addView(card);
        scrollToBottom();
    }

    private void addGuideStepRow(LinearLayout parent, String num, String desc, int numColor, int descColor) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(0, dp(6), 0, 0);

        TextView tvNum = new TextView(this);
        tvNum.setText(num);
        tvNum.setTextColor(numColor);
        tvNum.setTextSize(11f);
        tvNum.setTypeface(null, Typeface.BOLD);
        tvNum.setGravity(Gravity.CENTER);
        tvNum.setMinimumWidth(dp(18));
        tvNum.setMinimumHeight(dp(18));
        tvNum.setPadding(dp(5), dp(1), dp(5), dp(1));
        GradientDrawable nbg = new GradientDrawable();
        nbg.setShape(GradientDrawable.OVAL);
        nbg.setColor(ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY));
        tvNum.setBackground(nbg);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nlp.setMarginEnd(dp(8));
        row.addView(tvNum, nlp);

        TextView tvDesc = new TextView(this);
        tvDesc.setText(desc);
        tvDesc.setTextColor(descColor);
        tvDesc.setTextSize(12.2f);
        tvDesc.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tvDesc);
        parent.addView(row);
    }

    // ==================== 系统分享直投承接 (ACTION_SEND) ====================

    private void handleShareSendIntent(Intent intent) {
        if (intent == null) return;
        String type = intent.getType() != null ? intent.getType() : "";
        if (type.startsWith("text/")) {
            String sharedText = intent.getStringExtra(Intent.EXTRA_TEXT);
            String subject = intent.getStringExtra(Intent.EXTRA_SUBJECT);
            String combined = ((subject != null && !subject.trim().isEmpty()) ? (subject.trim() + "\n") : "")
                    + (sharedText != null ? sharedText.trim() : "");
            combined = combined.trim();
            if (!combined.isEmpty()) {
                String preview = combined.length() > 140 ? combined.substring(0, 140) + "..." : combined;
                renderShareIntakeCard("收到分享内容", preview, combined, null);
            }
        } else if (type.startsWith("image/")) {
            Uri imageUri = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            if (imageUri != null) {
                new Thread(() -> {
                    VisionGateway.ImagePayload payload = VisionGateway.compressImageToJpegBase64(
                            getApplicationContext(), imageUri, null, 1280);
                    runOnUiThread(() -> {
                        if (payload != null) {
                            renderShareIntakeCard("收到分享图片",
                                    "图片已就绪（" + payload.width + "x" + payload.height + "），选一个动作即可直达。",
                                    "", payload.base64);
                        } else {
                            toast("分享图片读取失败");
                        }
                    });
                }).start();
            }
        }
    }

    private void clearShareIntakeCard() {
        activeShareCardTitle = null;
        activeShareCardPreview = null;
        activeShareCardFullText = null;
        activeShareCardImageB64 = null;
        if (shareIntakeContainer != null) {
            shareIntakeContainer.removeAllViews();
            shareIntakeContainer.setVisibility(View.GONE);
        }
    }

    private void renderShareIntakeCard(String title, String preview, String fullText, String imageB64) {
        if (shareIntakeContainer == null || theme == null) return;
        activeShareCardTitle = title;
        activeShareCardPreview = preview;
        activeShareCardFullText = fullText;
        activeShareCardImageB64 = imageB64;
        final ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
        shareIntakeContainer.removeAllViews();
        shareIntakeContainer.setVisibility(View.VISIBLE);

        LinearLayout card = makeCard(theme.surface, theme.border, 16);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setBaselineAligned(false);
        head.setGravity(Gravity.CENTER_VERTICAL);
        ImageView ivSh = new ImageView(this);
        ivSh.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.SHARE, 15, textPrimary));
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        slp.setMarginEnd(dp(7));
        head.addView(ivSh, slp);

        TextView tvT = new TextView(this);
        tvT.setText(title);
        tvT.setTextColor(textPrimary);
        tvT.setTextSize(13.5f);
        tvT.setTypeface(null, Typeface.BOLD);
        tvT.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(tvT);

        ImageView ivClose = new ImageView(this);
        ivClose.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CLOSE, 15, textSub));
        ivClose.setPadding(dp(6), dp(6), dp(6), dp(6));
        ivClose.setOnClickListener(v -> clearShareIntakeCard());
        head.addView(ivClose, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        card.addView(head);

        TextView tvPrev = new TextView(this);
        tvPrev.setText(preview);
        tvPrev.setTextColor(textSub);
        tvPrev.setTextSize(12.2f);
        tvPrev.setPadding(0, dp(6), 0, dp(10));
        card.addView(tvPrev);

        final boolean isImageShare = imageB64 != null && !imageB64.isEmpty();
        final boolean hasDirectAi = snap.desktopOnline || snap.localModelConfigured;
        final boolean hasRemoteFallback = !hasDirectAi && snap.remoteChannelConfigured;

        // 离线永远亮起的基础动作行
        LinearLayout offlineRow = new LinearLayout(this);
        offlineRow.setOrientation(LinearLayout.HORIZONTAL);
        offlineRow.setBaselineAligned(false);
        offlineRow.setGravity(Gravity.CENTER_VERTICAL);

        if (!isImageShare) {
            addFlexBtn(offlineRow, "存进临时备忘", theme.bg, theme.textPrimary, v -> {
                String body = (fullText != null && !fullText.trim().isEmpty()) ? fullText.trim() : preview;
                String topic = body.length() > 36 ? body.substring(0, 36) + "…" : body;
                String note = body.length() > 36 ? body : "来自系统分享";
                DualMemoryVault.addPocketItem(this, "share", topic, note, 72);
                refreshDrawerData();
                clearShareIntakeCard();
                toast("已存入临时备忘");
            });
            addFlexBtn(offlineRow, "离线整理要点", theme.bg, theme.textPrimary, v -> {
                String body = (fullText != null && !fullText.trim().isEmpty()) ? fullText.trim() : preview;
                clearShareIntakeCard();
                removeWelcomeCardIfPresent();
                String organized = FastNluEngine.organizeTextOffline(body);
                addBubble("本地离线整理", organized, false);
            });
        } else {
            addFlexBtn(offlineRow, "存进临时备忘", theme.bg, theme.textPrimary, v -> {
                DualMemoryVault.addPocketItem(this, "share", "分享图片备忘", preview, 72);
                refreshDrawerData();
                clearShareIntakeCard();
                toast("已存入临时备忘");
            });
            if (snap.desktopOnline) {
                addFlexBtn(offlineRow, "发到电脑", theme.bg, theme.textPrimary, v -> {
                    clearShareIntakeCard();
                    promptNoteAndSendToExo(imageB64, "系统分享图片");
                });
            }
        }
        card.addView(offlineRow);

        // AI / 远程处理动作行：严格遵循「可见但防误触」与独立手机模型可用性
        LinearLayout aiRow = new LinearLayout(this);
        aiRow.setOrientation(LinearLayout.HORIZONTAL);
        aiRow.setBaselineAligned(false);
        aiRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams arLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        arLp.topMargin = dp(8);
        aiRow.setLayoutParams(arLp);

        if (hasDirectAi) {
            addFlexBtn(aiRow, "让 AI 处理", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
                clearShareIntakeCard();
                if (isImageShare) {
                    CommandCoordinator.dispatchMultimodalAsync(this, "帮我看看这张分享过来的图并整理要点", imageB64, null, false);
                } else {
                    CommandCoordinator.dispatchAsync(this, "帮我整理并处理这条分享内容：\n" + fullText, false);
                }
            });
            card.addView(aiRow);
        } else if (hasRemoteFallback) {
            String remoteBtnLabel = isImageShare ? "打开远程页（本机免密）" : "复制并打开远程页（本机免密）";
            addFlexBtn(aiRow, remoteBtnLabel, theme.primaryBtnBg, theme.primaryBtnFg, v -> {
                clearShareIntakeCard();
                if (!isImageShare && fullText != null && !fullText.trim().isEmpty()) {
                    copyPlainTextToClipboard("ShellMind 分享内容", fullText.trim(), "已复制分享内容，正在打开远程页");
                }
                RemoteWebChannelManager.Config rc = RemoteWebChannelManager.loadConfig(this);
                if (!RemoteWebChannelManager.openInCustomTab(this, rc.url, theme.isDark, rc.preferredBrowserPackage)) {
                    toastLong("未能拉起本机浏览器，请检查系统浏览器设置");
                }
            });
            card.addView(aiRow);
        } else {
            // 三者皆无（电脑离线、未配手机模型且未配远程页）：保持可见但物理置灰，附解锁说明与「去接入」
            Button btnLockedAi = makeActionBtn("让 AI 处理", theme.inputBg, theme.textSecondary);
            btnLockedAi.setTextSize(11.8f);
            applyBtnHeightSpec(btnLockedAi, 38, 10, 6);
            btnLockedAi.setEnabled(false);
            btnLockedAi.setAlpha(0.42f);
            LinearLayout.LayoutParams laLp = new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
            laLp.setMarginEnd(dp(6));
            btnLockedAi.setLayoutParams(laLp);
            aiRow.addView(btnLockedAi);

            Button btnConnect = makeActionBtn("去接入", theme.bg, theme.textPrimary);
            btnConnect.setTextSize(11.5f);
            applyBtnHeightSpec(btnConnect, 38, 12, 6);
            btnConnect.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.MATCH_PARENT));
            btnConnect.setOnClickListener(v -> showPairConnectDialog());
            aiRow.addView(btnConnect);
            card.addView(aiRow);

            TextView tvUnlockTip = new TextView(this);
            tvUnlockTip.setText("连电脑、配远程页或填手机模型后解锁");
            tvUnlockTip.setTextColor(textMuted);
            tvUnlockTip.setTextSize(11f);
            tvUnlockTip.setPadding(dp(2), dp(5), dp(2), 0);
            card.addView(tvUnlockTip);
        }

        shareIntakeContainer.addView(card);
    }

    // ==================== 4.1 精密磁吸按需装配承托区与「装配台」全景弹窗 ====================

    private MonoIcons.Icon iconForSurfaceModule(String moduleId) {
        if (DynamicSurfaceAssembler.MODULE_REMOTE.equals(moduleId)) return MonoIcons.Icon.GLOBE;
        if (DynamicSurfaceAssembler.MODULE_STEALTH.equals(moduleId)) return MonoIcons.Icon.SHIELD;
        if (DynamicSurfaceAssembler.MODULE_POCKET.equals(moduleId)) return MonoIcons.Icon.BOOKMARK;
        if (DynamicSurfaceAssembler.MODULE_CONNECT.equals(moduleId)) return MonoIcons.Icon.LINK;
        if (DynamicSurfaceAssembler.MODULE_BG_DISPLAY.equals(moduleId)) return MonoIcons.Icon.PHONE;
        return MonoIcons.Icon.DOC;
    }

    private GradientDrawable makeSolidCardBg(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setStroke(Math.max(1, dp(1) / 2), strokeColor);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable makeDashedCardBg(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setStroke(Math.max(1, dp(1) / 2), strokeColor, dp(5), dp(3));
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private void renderAssembledDeck(Set<String> animateSnapInIds) {
        if (layoutAssembledDeck == null) return;
        if (theme == null) theme = ThemeManager.load(this);

        List<DynamicSurfaceAssembler.ActiveModule> activeList =
                DynamicSurfaceAssembler.getActiveModules(this);
        layoutAssembledDeck.removeAllViews();
        if (activeList.isEmpty()) {
            layoutAssembledDeck.setVisibility(View.GONE);
            return;
        }

        layoutAssembledDeck.setVisibility(View.VISIBLE);
        final ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        // 极轻单行轨头（当前显示的功能卡片列表 + 右侧直达「功能面板」）
        LinearLayout headerRow = new LinearLayout(this);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setBaselineAligned(false);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(dp(2), 0, dp(2), dp(5));

        List<String> activeIds = new ArrayList<>(activeList.size());
        for (DynamicSurfaceAssembler.ActiveModule am : activeList) {
            if (am != null && am.id != null && !am.id.isEmpty()) {
                activeIds.add(am.id);
            }
        }
        String activeNames = DynamicSurfaceAssembler.joinModuleTitles(activeIds);
        TextView tvDeckHint = new TextView(this);
        tvDeckHint.setText("当前显示：" + activeNames);
        tvDeckHint.setTextColor(textMuted);
        tvDeckHint.setTextSize(11f);
        tvDeckHint.setSingleLine(true);
        tvDeckHint.setEllipsize(TextUtils.TruncateAt.END);
        tvDeckHint.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        headerRow.addView(tvDeckHint);

        TextView tvOpenDeck = new TextView(this);
        tvOpenDeck.setText("功能面板");
        tvOpenDeck.setTextColor(textSub);
        tvOpenDeck.setTextSize(11.5f);
        tvOpenDeck.setTypeface(null, Typeface.BOLD);
        tvOpenDeck.setPadding(dp(8), dp(2), dp(2), dp(2));
        tvOpenDeck.setOnClickListener(v -> showOrganDeckDialog());
        headerRow.addView(tvOpenDeck);
        layoutAssembledDeck.addView(headerRow);

        // 1 枚时全宽铺展，2+ 枚时极紧凑横向磁吸轨道（不挤压下方消息流）
        if (activeList.size() == 1) {
            DynamicSurfaceAssembler.ActiveModule only = activeList.get(0);
            boolean shouldAnimate = animateSnapInIds != null && animateSnapInIds.contains(only.id);
            FrameLayout card = buildMagneticModuleCard(only, snap, true, shouldAnimate);
            layoutAssembledDeck.addView(card, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        } else {
            HorizontalScrollView hsv = new HorizontalScrollView(this);
            hsv.setHorizontalScrollBarEnabled(false);
            hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);
            LinearLayout strip = new LinearLayout(this);
            strip.setOrientation(LinearLayout.HORIZONTAL);
            strip.setBaselineAligned(false);
            hsv.addView(strip, new ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            int screenW = getResources().getDisplayMetrics().widthPixels;
            int cardWidthPx = Math.min(dp(304), Math.max(dp(258), screenW - dp(44)));
            for (int i = 0; i < activeList.size(); i++) {
                DynamicSurfaceAssembler.ActiveModule am = activeList.get(i);
                boolean shouldAnimate = animateSnapInIds != null && animateSnapInIds.contains(am.id);
                FrameLayout card = buildMagneticModuleCard(am, snap, false, shouldAnimate);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        cardWidthPx, LinearLayout.LayoutParams.WRAP_CONTENT);
                if (i + 1 < activeList.size()) {
                    clp.setMarginEnd(dp(8));
                }
                strip.addView(card, clp);
            }
            layoutAssembledDeck.addView(hsv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
    }

    private FrameLayout buildMagneticModuleCard(
            final DynamicSurfaceAssembler.ActiveModule activeMod,
            final ConnectionStateEngine.Snapshot snap,
            boolean fullWidth,
            boolean animateSnapIn
    ) {
        final int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        final int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        final int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        final int borderStrong = ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY);
        final int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        final int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        final int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        final int primaryBg = ThemeManager.parseColorSafe(theme.primaryBtnBg, Color.BLACK);
        final int primaryFg = ThemeManager.parseColorSafe(theme.primaryBtnFg, Color.WHITE);

        final FrameLayout cardFrame = new FrameLayout(this);
        cardFrame.setBackground(animateSnapIn
                ? makeDashedCardBg(surfaceColor, borderStrong, 14)
                : makeSolidCardBg(surfaceColor, borderColor, 14));
        cardFrame.setClipToOutline(true);

        LinearLayout inner = new LinearLayout(this);
        inner.setOrientation(LinearLayout.VERTICAL);
        inner.setPadding(dp(12), dp(10), dp(12), dp(10));
        cardFrame.addView(inner, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        // 顶部单行栏：单色线性图标 + 模块名 + 细状态点 + 「固定」+「收起」
        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.HORIZONTAL);
        head.setBaselineAligned(false);
        head.setGravity(Gravity.CENTER_VERTICAL);

        ImageView ivIcon = new ImageView(this);
        ivIcon.setImageDrawable(MonoIcons.create(this, iconForSurfaceModule(activeMod.id), 15, textPrimary));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.setMarginEnd(dp(7));
        head.addView(ivIcon, ilp);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(DynamicSurfaceAssembler.getTitle(activeMod.id));
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(13f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        head.addView(tvTitle);

        String dotHex = resolveModuleStatusDotHex(activeMod.id, snap);
        if (!dotHex.isEmpty()) {
            View dot = new View(this);
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(ThemeManager.parseColorSafe(dotHex, textMuted));
            dot.setBackground(dotBg);
            int dotPx = dp(6);
            LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotPx, dotPx);
            dotLp.setMarginStart(dp(6));
            head.addView(dot, dotLp);
        }

        View spacer = new View(this);
        head.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        // 极轻单色「固定」小钮
        TextView btnPin = new TextView(this);
        btnPin.setText(activeMod.pinned ? "已固定" : "固定");
        btnPin.setTextColor(activeMod.pinned ? textPrimary : textSub);
        btnPin.setTextSize(11f);
        btnPin.setTypeface(null, activeMod.pinned ? Typeface.BOLD : Typeface.NORMAL);
        btnPin.setPadding(dp(7), dp(3), dp(7), dp(3));
        if (activeMod.pinned) {
            btnPin.setBackground(makeSolidCardBg(bgColor, borderStrong, 8));
        }
        btnPin.setOnClickListener(v -> {
            boolean nowPinned = DynamicSurfaceAssembler.togglePin(this, activeMod.id);
            try {
                v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
            } catch (Throwable ignored) {}
            renderAssembledDeck(Collections.emptySet());
            refreshDrawerData();
            refreshOrganDeckDialogIfShowing();
            toast(nowPinned ? "已固定到主幕，新建对话也会保留" : "已取消固定，新建对话时自动收起");
        });
        head.addView(btnPin);

        // 极轻单色「收起」小钮（200ms 平滑淡出缩回）
        TextView btnDismiss = new TextView(this);
        btnDismiss.setText("收起");
        btnDismiss.setTextColor(textMuted);
        btnDismiss.setTextSize(11f);
        btnDismiss.setPadding(dp(7), dp(3), dp(2), dp(3));
        btnDismiss.setOnClickListener(v -> {
            btnDismiss.setEnabled(false);
            cardFrame.animate()
                    .alpha(0f)
                    .scaleX(0.96f)
                    .scaleY(0.96f)
                    .translationY(-dp(6))
                    .setDuration(200L)
                    .withEndAction(() -> {
                        DynamicSurfaceAssembler.dismiss(this, Collections.singletonList(activeMod.id));
                        renderAssembledDeck(Collections.emptySet());
                        refreshDrawerData();
                        refreshOrganDeckDialogIfShowing();
                    })
                    .start();
        });
        head.addView(btnDismiss);
        inner.addView(head);

        // 卡片主体（100% 真活本机能力绑定）
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(0, dp(7), 0, 0);
        populateMagneticModuleBody(body, activeMod.id, snap, bgColor, borderColor, borderStrong,
                textPrimary, textSub, textMuted, primaryBg, primaryFg);
        inner.addView(body);

        // 精密磁吸卡入动效：1px 虚线轮廓 -> 300ms 轻柔落位 -> 1px 实线 + 220ms 单色扫光 + 12ms 轻微触感
        if (animateSnapIn) {
            cardFrame.setTranslationY(-dp(8));
            cardFrame.setScaleX(0.97f);
            cardFrame.setScaleY(0.97f);
            cardFrame.setAlpha(0f);
            cardFrame.post(() -> {
                if (isFinishing() || isDestroyed()) return;
                cardFrame.animate()
                        .translationY(0f)
                        .scaleX(1f)
                        .scaleY(1f)
                        .alpha(1f)
                        .setDuration(300L)
                        .setInterpolator(new DecelerateInterpolator(2.2f))
                        .withEndAction(() -> {
                            if (isFinishing() || isDestroyed()) return;
                            cardFrame.setBackground(makeSolidCardBg(surfaceColor, borderColor, 14));
                            playMagneticSheenSweep(cardFrame, theme.isDark, dp(14));
                            try {
                                cardFrame.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                            } catch (Throwable ignored) {}
                        })
                        .start();
            });
        }
        return cardFrame;
    }

    private String resolveModuleStatusDotHex(String modId, ConnectionStateEngine.Snapshot snap) {
        if (DynamicSurfaceAssembler.MODULE_REMOTE.equals(modId)) {
            return snap.remoteEngineOnline ? ThemeManager.SEMANTIC_GREEN : ThemeManager.SEMANTIC_AMBER;
        }
        if (DynamicSurfaceAssembler.MODULE_STEALTH.equals(modId)) {
            if (AutoStealthGuard.isLevel1ManualStealthActive(this)) return ThemeManager.SEMANTIC_GREEN;
            return (snap.autoStealthGate.isReady() && AutoStealthGuard.isAutoStealthEnabled(this))
                    ? ThemeManager.SEMANTIC_GREEN : ThemeManager.SEMANTIC_AMBER;
        }
        if (DynamicSurfaceAssembler.MODULE_CONNECT.equals(modId)) {
            if (snap.lanDirectGate.isLocked()) return "";
            return snap.desktopOnline ? ThemeManager.SEMANTIC_GREEN : ThemeManager.SEMANTIC_AMBER;
        }
        if (DynamicSurfaceAssembler.MODULE_BG_DISPLAY.equals(modId)) {
            return snap.bgDisplayReady ? ThemeManager.SEMANTIC_GREEN : ThemeManager.SEMANTIC_AMBER;
        }
        if (DynamicSurfaceAssembler.MODULE_MEMORY.equals(modId)) {
            return memorySyncedWithDesktop ? ThemeManager.SEMANTIC_GREEN : "";
        }
        return "";
    }

    private TextView makeCompactDeckPill(
            String label,
            boolean primary,
            boolean enabled,
            int primaryBg,
            int primaryFg,
            int bgColor,
            int borderColor,
            int textPrimary,
            int textMuted,
            View.OnClickListener listener
    ) {
        TextView btn = new TextView(this);
        btn.setText(label);
        btn.setTextSize(12f);
        btn.setTypeface(null, Typeface.BOLD);
        btn.setSingleLine(true);
        btn.setEllipsize(TextUtils.TruncateAt.END);
        btn.setGravity(Gravity.CENTER);
        btn.setMinHeight(dp(30));
        btn.setPadding(dp(11), dp(5), dp(11), dp(5));

        if (!enabled) {
            btn.setTextColor(textMuted);
            btn.setBackground(makeDashedCardBg(bgColor, borderColor, 9));
            btn.setAlpha(0.65f);
            btn.setEnabled(false);
        } else if (primary) {
            btn.setTextColor(primaryFg);
            GradientDrawable pbg = new GradientDrawable();
            pbg.setColor(primaryBg);
            pbg.setCornerRadius(dp(9));
            btn.setBackground(pbg);
            btn.setOnClickListener(listener);
        } else {
            btn.setTextColor(textPrimary);
            btn.setBackground(makeSolidCardBg(bgColor, borderColor, 9));
            btn.setOnClickListener(listener);
        }
        return btn;
    }

    private void populateMagneticModuleBody(
            LinearLayout body,
            String modId,
            final ConnectionStateEngine.Snapshot snap,
            int bgColor,
            int borderColor,
            int borderStrong,
            int textPrimary,
            int textSub,
            int textMuted,
            int primaryBg,
            int primaryFg
    ) {
        if (DynamicSurfaceAssembler.MODULE_REMOTE.equals(modId)) {
            final ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(this);
            boolean hasRemote = activeHost != null && activeHost.hasRemoteEngine();
            TextView tvInfo = new TextView(this);
            tvInfo.setText(snap.remoteEngineOnline
                    ? ("远程加密直连在线 · " + (activeHost != null ? activeHost.hostName : "我的电脑"))
                    : (hasRemote
                            ? ("已配置远程加密直连 · " + activeHost.hostName + "，4G 下可直接连接")
                            : "支持 4G/5G 远程加密直连电脑外骨骼引擎，不依赖 Wi-Fi"));
            tvInfo.setTextColor(textSub);
            tvInfo.setTextSize(12f);
            tvInfo.setLineSpacing(dp(2), 1.0f);
            tvInfo.setMaxLines(3);
            tvInfo.setEllipsize(TextUtils.TruncateAt.END);
            body.addView(tvInfo);

            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setBaselineAligned(false);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            actions.setPadding(0, dp(8), 0, 0);
            if (hasRemote) {
                TextView btnConn = makeCompactDeckPill(
                        "测试连接", true, true,
                        primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                        v -> {
                            toast("正在连接「" + activeHost.hostName + "」…");
                            testHostConnectionAsync(activeHost, false);
                        });
                LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                olp.setMarginEnd(dp(8));
                actions.addView(btnConn, olp);

                TextView btnCfg = makeCompactDeckPill(
                        "连接管理", false, true,
                        primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                        v -> showPairConnectDialog());
                actions.addView(btnCfg);
            } else {
                TextView btnCfg = makeCompactDeckPill(
                        "去接入", true, true,
                        primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                        v -> showPairConnectDialog());
                actions.addView(btnCfg);
            }
            body.addView(actions);
            return;
        }

        if (DynamicSurfaceAssembler.MODULE_STEALTH.equals(modId)) {
            final boolean level1Active = AutoStealthGuard.isLevel1ManualStealthActive(this);
            final boolean level2Ready = snap.autoStealthGate.isReady();
            final boolean level2Enabled = level2Ready && AutoStealthGuard.isAutoStealthEnabled(this);

            // 1 级随时可用主操作行
            LinearLayout l1Row = new LinearLayout(this);
            l1Row.setOrientation(LinearLayout.HORIZONTAL);
            l1Row.setBaselineAligned(false);
            l1Row.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvL1 = new TextView(this);
            tvL1.setText(level1Active ? "1 级手动隐身：已开启" : "1 级手动隐身：未开启");
            tvL1.setTextColor(level1Active
                    ? ThemeManager.parseColorSafe(theme.greenTextHex(), textPrimary)
                    : textPrimary);
            tvL1.setTextSize(12f);
            tvL1.setTypeface(null, level1Active ? Typeface.BOLD : Typeface.NORMAL);
            tvL1.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            l1Row.addView(tvL1);

            TextView btnL1 = makeCompactDeckPill(
                    level1Active ? "退出隐身" : "立即真隐身",
                    !level1Active, true,
                    primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                    v -> {
                        v.setEnabled(false);
                        new Thread(() -> {
                            String msg = level1Active
                                    ? AutoStealthGuard.exitTrueStealth(getApplicationContext())
                                    : AutoStealthGuard.enterTrueStealth(getApplicationContext());
                            runOnUiThread(() -> {
                                if (isFinishing() || isDestroyed()) return;
                                updateTopConnectionPill();
                                renderAssembledDeck(Collections.emptySet());
                                refreshOrganDeckDialogIfShowing();
                                toast(msg);
                            });
                        }, "sm-deck-stealth").start();
                    });
            l1Row.addView(btnL1);
            body.addView(l1Row);

            // 2 级使用情况权限门控行
            LinearLayout l2Row = new LinearLayout(this);
            l2Row.setOrientation(LinearLayout.HORIZONTAL);
            l2Row.setBaselineAligned(false);
            l2Row.setGravity(Gravity.CENTER_VERTICAL);
            l2Row.setPadding(0, dp(7), 0, 0);

            TextView tvL2 = new TextView(this);
            tvL2.setText(level2Ready
                    ? ("2 级银行与游戏自动隐身：" + (level2Enabled ? "已开启" : "未开启"))
                    : "2 级自动隐身未授「使用情况访问」");
            tvL2.setTextColor(level2Ready ? textSub : textMuted);
            tvL2.setTextSize(11.5f);
            tvL2.setSingleLine(true);
            tvL2.setEllipsize(TextUtils.TruncateAt.END);
            tvL2.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            l2Row.addView(tvL2);

            if (level2Ready) {
                TextView btnL2 = makeCompactDeckPill(
                        level2Enabled ? "关闭自动" : "开启自动", false, true,
                        primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                        v -> {
                            boolean next = !level2Enabled;
                            ConfigManager.setAutoStealthEnabled(this, next);
                            AutoStealthGuard.syncWatcherLifecycle(getApplicationContext());
                            renderAssembledDeck(Collections.emptySet());
                            refreshOrganDeckDialogIfShowing();
                            toast(next ? "已开启银行与游戏自动隐身" : "已关闭自动隐身");
                        });
                l2Row.addView(btnL2);
            } else {
                TextView btnUnlock = makeCompactDeckPill(
                        "去开启", false, true,
                        primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                        v -> AutoStealthGuard.openUsageStatsSettings(this));
                l2Row.addView(btnUnlock);
            }
            body.addView(l2Row);
            return;
        }

        if (DynamicSurfaceAssembler.MODULE_POCKET.equals(modId)) {
            JSONArray activeItems = DualMemoryVault.loadPocketItems(this, true);
            int shown = 0;
            for (int i = 0; i < activeItems.length() && shown < 2; i++) {
                JSONObject it = activeItems.optJSONObject(i);
                if (it == null) continue;
                final String topic = it.optString("topic", "").trim();
                final String note = it.optString("note", "").trim();
                final String idStr = it.optString("id", "").trim();
                if (topic.isEmpty() && note.isEmpty()) continue;
                shown++;

                LinearLayout pRow = new LinearLayout(this);
                pRow.setOrientation(LinearLayout.HORIZONTAL);
                pRow.setBaselineAligned(false);
                pRow.setGravity(Gravity.CENTER_VERTICAL);
                pRow.setPadding(dp(8), dp(6), dp(8), dp(6));
                pRow.setBackground(makeSolidCardBg(bgColor, borderColor, 10));
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                plp.bottomMargin = dp(5);
                pRow.setLayoutParams(plp);

                View circle = new View(this);
                GradientDrawable cbg = new GradientDrawable();
                cbg.setShape(GradientDrawable.OVAL);
                cbg.setColor(Color.TRANSPARENT);
                cbg.setStroke(Math.max(2, dp(1)), borderStrong);
                circle.setBackground(cbg);
                int circlePx = dp(16);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(circlePx, circlePx);
                clp.setMarginEnd(dp(8));
                pRow.addView(circle, clp);

                TextView tvItem = new TextView(this);
                String line = (!topic.isEmpty() && !note.isEmpty() && !note.equals(topic))
                        ? (topic + " · " + note)
                        : (!topic.isEmpty() ? topic : note);
                tvItem.setText(line);
                tvItem.setTextColor(textPrimary);
                tvItem.setTextSize(12.2f);
                tvItem.setSingleLine(true);
                tvItem.setEllipsize(TextUtils.TruncateAt.END);
                tvItem.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                pRow.addView(tvItem);

                pRow.setOnClickListener(v -> {
                    DualMemoryVault.markPocketDone(this, !idStr.isEmpty() ? idStr : topic);
                    try {
                        v.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK);
                    } catch (Throwable ignored) {}
                    refreshDrawerData();
                    renderAssembledDeck(Collections.emptySet());
                    toast("已标为完成");
                });
                body.addView(pRow);
            }
            if (shown == 0) {
                TextView tvEmpty = new TextView(this);
                tvEmpty.setText("暂无未完成取件码或临时备忘，随时点下方新记一条");
                tvEmpty.setTextColor(textMuted);
                tvEmpty.setTextSize(12f);
                body.addView(tvEmpty);
            }

            final boolean notifAccessOn = ShellMindNotificationService.isNotificationAccessEnabled(this);
            LinearLayout pickupRow = new LinearLayout(this);
            pickupRow.setOrientation(LinearLayout.HORIZONTAL);
            pickupRow.setBaselineAligned(false);
            pickupRow.setGravity(Gravity.CENTER_VERTICAL);
            pickupRow.setPadding(0, dp(6), 0, dp(2));

            TextView tvPickupAuto = new TextView(this);
            tvPickupAuto.setText(notifAccessOn
                    ? "快递取件码自动收集已开启"
                    : "授权通知读取后，快递取件码会自动收入这里");
            tvPickupAuto.setTextColor(notifAccessOn
                    ? ThemeManager.parseColorSafe(theme.greenTextHex(), textSub)
                    : textMuted);
            tvPickupAuto.setTextSize(11.3f);
            tvPickupAuto.setSingleLine(true);
            tvPickupAuto.setEllipsize(TextUtils.TruncateAt.END);
            tvPickupAuto.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            pickupRow.addView(tvPickupAuto);

            if (!notifAccessOn) {
                TextView btnAutoPickup = makeCompactDeckPill(
                        "开启自动收取件码", false, true,
                        primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                        v -> ShellMindNotificationService.openNotificationAccessSettings(this));
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                nlp.setMarginStart(dp(8));
                pickupRow.addView(btnAutoPickup, nlp);
            }
            body.addView(pickupRow);

            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setBaselineAligned(false);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            actions.setPadding(0, dp(6), 0, 0);

            TextView btnAdd = makeCompactDeckPill(
                    "新记一条", true, true,
                    primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                    v -> showQuickTempMemoDialog());
            LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            alp.setMarginEnd(dp(8));
            actions.addView(btnAdd, alp);

            if (activeItems.length() > 2) {
                TextView btnMore = makeCompactDeckPill(
                        "全部 " + activeItems.length() + " 条", false, true,
                        primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                        v -> {
                            if (isDualPaneActive()) {
                                refreshDrawerData();
                                toast("已在左侧抽屉展示全部临时备忘");
                            } else {
                                openMobileDrawer();
                            }
                        });
                actions.addView(btnMore);
            }
            body.addView(actions);
            return;
        }

        if (DynamicSurfaceAssembler.MODULE_CONNECT.equals(modId)) {
            if (snap.lanDirectGate.isLocked()) {
                TextView tvLocked = new TextView(this);
                tvLocked.setText("同网发现需连 Wi-Fi 或开热点，不影响 USB 与 4G 远程直连");
                tvLocked.setTextColor(textMuted);
                tvLocked.setTextSize(12f);
                tvLocked.setLineSpacing(dp(2), 1.0f);
                tvLocked.setMaxLines(2);
                tvLocked.setEllipsize(TextUtils.TruncateAt.END);
                body.addView(tvLocked);

                LinearLayout actions = new LinearLayout(this);
                actions.setOrientation(LinearLayout.HORIZONTAL);
                actions.setBaselineAligned(false);
                actions.setGravity(Gravity.CENTER_VERTICAL);
                actions.setPadding(0, dp(8), 0, 0);

                TextView btnConnMgr = makeCompactDeckPill(
                        "连接管理", true, true,
                        primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                        v -> showPairConnectDialog());
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                dlp.setMarginEnd(dp(8));
                actions.addView(btnConnMgr, dlp);

                TextView btnWifi = makeCompactDeckPill(
                        "去连 Wi-Fi", false, true,
                        primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                        v -> WirelessAdbPairer.openWifiSettings(this));
                actions.addView(btnWifi);
                body.addView(actions);
            } else {
                TextView tvStatus = new TextView(this);
                String primaryBtnText;
                if (snap.desktopOnline) {
                    String host = !snap.desktopName.isEmpty() ? snap.desktopName : "同网电脑";
                    String tag = snap.usbTunnelReady
                            ? "（USB 有线）"
                            : ((snap.hotspotActive && !snap.wifiConnected) ? "（热点直连）" : "（局域网）");
                    tvStatus.setText("已连上 " + host + tag);
                    tvStatus.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), textPrimary));
                    tvStatus.setTypeface(null, Typeface.BOLD);
                    primaryBtnText = "连接管理";
                } else if (snap.usbTunnelReady) {
                    tvStatus.setText("已检测到 USB 有线直连，点下方一键连接");
                    tvStatus.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), textPrimary));
                    tvStatus.setTypeface(null, Typeface.BOLD);
                    primaryBtnText = "一键连接";
                } else if (!snap.discoveredLanUrl.isEmpty()) {
                    String host = !snap.desktopName.isEmpty() ? snap.desktopName : "同网电脑";
                    tvStatus.setText("已发现电脑 · " + host);
                    tvStatus.setTextColor(textPrimary);
                    tvStatus.setTypeface(null, Typeface.BOLD);
                    primaryBtnText = "点击连接";
                } else if (snap.hotspotActive && !snap.wifiConnected) {
                    tvStatus.setText("个人热点局域网已就绪 · 6 位码：" + snap.precomputedPairCode);
                    tvStatus.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), textPrimary));
                    tvStatus.setTypeface(null, Typeface.BOLD);
                    primaryBtnText = "连接电脑";
                } else {
                    tvStatus.setText("本机 6 位连接码：" + snap.precomputedPairCode);
                    tvStatus.setTextColor(textPrimary);
                    tvStatus.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
                    primaryBtnText = "连接电脑";
                }
                tvStatus.setTextSize(12.2f);
                tvStatus.setLineSpacing(dp(2), 1.0f);
                tvStatus.setMaxLines(2);
                tvStatus.setEllipsize(TextUtils.TruncateAt.END);
                body.addView(tvStatus);

                LinearLayout actions = new LinearLayout(this);
                actions.setOrientation(LinearLayout.HORIZONTAL);
                actions.setBaselineAligned(false);
                actions.setGravity(Gravity.CENTER_VERTICAL);
                actions.setPadding(0, dp(8), 0, 0);

                TextView btnConn = makeCompactDeckPill(
                        primaryBtnText, !snap.desktopOnline, true,
                        primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                        v -> showPairConnectDialog());
                actions.addView(btnConn);
                body.addView(actions);
            }
            return;
        }

        if (DynamicSurfaceAssembler.MODULE_BG_DISPLAY.equals(modId)) {
            TextView tvInfo = new TextView(this);
            if (snap.bgDisplayReady) {
                tvInfo.setText("后台副屏已就绪，查软件时在不可见小屏静默完成，不打断主屏");
                tvInfo.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), textPrimary));
            } else {
                tvInfo.setText("后台副屏未就绪（已完成 " + snap.wirelessPairReadyStepsCount()
                        + "/3 关前置），激活后可后台静默查软件");
                tvInfo.setTextColor(textSub);
            }
            tvInfo.setTextSize(12f);
            tvInfo.setMaxLines(2);
            tvInfo.setEllipsize(TextUtils.TruncateAt.END);
            body.addView(tvInfo);

            LinearLayout actions = new LinearLayout(this);
            actions.setOrientation(LinearLayout.HORIZONTAL);
            actions.setBaselineAligned(false);
            actions.setGravity(Gravity.CENTER_VERTICAL);
            actions.setPadding(0, dp(8), 0, 0);

            TextView btnWizard = makeCompactDeckPill(
                    snap.bgDisplayReady ? "查看副屏状态" : "去激活",
                    !snap.bgDisplayReady, true,
                    primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                    v -> showWirelessPairingStepWizard());
            actions.addView(btnWizard);
            body.addView(actions);
            return;
        }

        // MODULE_MEMORY
        List<DualMemoryVault.MemoryCard> allCards = getEffectiveMemoryCardsSnapshot();
        List<DualMemoryVault.MemoryCard> activeMem = new ArrayList<>();
        for (DualMemoryVault.MemoryCard c : allCards) {
            if (c != null && !c.stale && !c.text.isEmpty()) {
                activeMem.add(c);
            }
        }
        TextView tvMemCount = new TextView(this);
        tvMemCount.setText((memorySyncedWithDesktop ? "与电脑同步 · " : "本机保存 · ")
                + "共 " + activeMem.size() + " 条有效记忆");
        tvMemCount.setTextColor(textPrimary);
        tvMemCount.setTextSize(12f);
        tvMemCount.setTypeface(null, Typeface.BOLD);
        body.addView(tvMemCount);

        TextView tvLatest = new TextView(this);
        if (!activeMem.isEmpty()) {
            String firstText = activeMem.get(0).text.replace('\n', ' ').trim();
            tvLatest.setText("最近一条：" + firstText);
            tvLatest.setTextColor(textSub);
        } else {
            tvLatest.setText("聊得多了，我会把你常说的习惯记在这里");
            tvLatest.setTextColor(textMuted);
        }
        tvLatest.setTextSize(11.8f);
        tvLatest.setMaxLines(2);
        tvLatest.setEllipsize(TextUtils.TruncateAt.END);
        tvLatest.setPadding(0, dp(4), 0, 0);
        body.addView(tvLatest);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setBaselineAligned(false);
        actions.setGravity(Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(8), 0, 0);

        TextView btnOpenMem = makeCompactDeckPill(
                isDualPaneActive() ? "查看左侧记忆" : "打开抽屉查看", false, true,
                primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                v -> {
                    if (isDualPaneActive()) {
                        refreshDrawerData();
                        toast("已在左侧抽屉展示我记住的事");
                    } else {
                        openMobileDrawer();
                    }
                });
        LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        mlp.setMarginEnd(dp(8));
        actions.addView(btnOpenMem, mlp);

        if (ConfigManager.isExoPaired(this) && !AutoStealthGuard.isLevel1ManualStealthActive(this)) {
            TextView btnSync = makeCompactDeckPill(
                    "同步电脑记忆", false, true,
                    primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                    v -> {
                        syncRemoteMemoryCardsAsync();
                        toast("正在同步电脑端的我的记忆…");
                    });
            actions.addView(btnSync);
        }
        body.addView(actions);
    }

    /**
     * 落位瞬间的 220ms 极淡单色高光扫过动画（亮态浅银白 / 暗态极淡冷白，自动清理不残留）。
     */
    private void playMagneticSheenSweep(final FrameLayout cardFrame, final boolean isDark, final float cornerRadiusPx) {
        if (cardFrame == null) return;
        final MagneticSheenView sheen = new MagneticSheenView(this, isDark, cornerRadiusPx);
        cardFrame.addView(sheen, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));

        ValueAnimator anim = ValueAnimator.ofFloat(-0.35f, 1.35f);
        anim.setDuration(220L);
        anim.setInterpolator(new DecelerateInterpolator(1.6f));
        anim.addUpdateListener(va -> sheen.setSweepProgress((Float) va.getAnimatedValue()));
        anim.addListener(new AnimatorListenerAdapter() {
            @Override
            public void onAnimationEnd(Animator animation) {
                try {
                    cardFrame.removeView(sheen);
                } catch (Throwable ignored) {}
            }

            @Override
            public void onAnimationCancel(Animator animation) {
                try {
                    cardFrame.removeView(sheen);
                } catch (Throwable ignored) {}
            }
        });
        anim.start();
    }

    private static final class MagneticSheenView extends View {
        private final boolean isDark;
        private final float cornerRadiusPx;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final RectF rect = new RectF();
        private float progress = -0.35f;

        MagneticSheenView(Context ctx, boolean isDark, float cornerRadiusPx) {
            super(ctx);
            this.isDark = isDark;
            this.cornerRadiusPx = cornerRadiusPx;
            setClickable(false);
            setFocusable(false);
        }

        void setSweepProgress(float p) {
            this.progress = p;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            int w = getWidth();
            int h = getHeight();
            if (w <= 0 || h <= 0) return;
            float bandW = Math.max(w * 0.34f, 48f);
            float centerX = progress * w;
            int peak = isDark
                    ? Color.argb(38, 242, 243, 245)
                    : Color.argb(148, 255, 255, 255);
            int edge = Color.argb(0, 255, 255, 255);
            paint.setShader(new LinearGradient(
                    centerX - bandW * 0.5f, 0f,
                    centerX + bandW * 0.5f, h * 0.25f,
                    new int[]{edge, peak, edge},
                    new float[]{0f, 0.5f, 1f},
                    Shader.TileMode.CLAMP));
            rect.set(0f, 0f, w, h);
            canvas.drawRoundRect(rect, cornerRadiusPx, cornerRadiusPx, paint);
        }
    }

    private void refreshOrganDeckDialogIfShowing() {
        AlertDialog dlg = organDeckDialogRef != null ? organDeckDialogRef.get() : null;
        if (dlg != null && dlg.isShowing() && organDeckDialogRefreshAction != null) {
            organDeckDialogRefreshAction.run();
        }
    }

    /**
     * 4.1 统一主题圆角「装配台」全景弹窗：
     * 上区「当前已装」（实线圆角卡片，带「固定 / 卸下」）；
     * 下区「按需待装」（1px 精致虚线槽位：条件已齐可轻点「装入」实时在主幕磁吸卡入；条件未齐呈灰显虚线槽直写解锁条件与轻解锁入口）。
     */
    private void showOrganDeckDialog() {
        if (theme == null) theme = ThemeManager.load(this);
        AlertDialog prev = organDeckDialogRef != null ? organDeckDialogRef.get() : null;
        if (prev != null && prev.isShowing()) {
            refreshOrganDeckDialogIfShowing();
            return;
        }

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        final LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(8));
        scroll.addView(box);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        final Runnable renderBody = () -> {
            box.removeAllViews();
            ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
            List<DynamicSurfaceAssembler.CatalogEntry> catalog =
                    DynamicSurfaceAssembler.listAllCatalog(this, snap);

            int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
            int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
            int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
            int borderStrong = ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY);
            int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
            int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
            int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
            int primaryBg = ThemeManager.parseColorSafe(theme.primaryBtnBg, Color.BLACK);
            int primaryFg = ThemeManager.parseColorSafe(theme.primaryBtnFg, Color.WHITE);

            TextView tvTitle = new TextView(this);
            tvTitle.setText("功能面板");
            tvTitle.setTextColor(textPrimary);
            tvTitle.setTextSize(16f);
            tvTitle.setTypeface(null, Typeface.BOLD);
            box.addView(tvTitle);

            TextView tvIntro = new TextView(this);
            tvIntro.setText("平时聊天时会自动打开需要的功能卡片，你也可以随时在这里手动显示、固定或收起。");
            tvIntro.setTextColor(textSub);
            tvIntro.setTextSize(12.2f);
            tvIntro.setLineSpacing(dp(2), 1f);
            tvIntro.setPadding(0, dp(5), 0, dp(12));
            box.addView(tvIntro);

            List<DynamicSurfaceAssembler.CatalogEntry> installed = new ArrayList<>();
            List<DynamicSurfaceAssembler.CatalogEntry> standby = new ArrayList<>();
            for (DynamicSurfaceAssembler.CatalogEntry e : catalog) {
                if (e.active) installed.add(e);
                else standby.add(e);
            }

            // 上区：当前显示（实线圆角卡）
            TextView tvSecInstalled = new TextView(this);
            tvSecInstalled.setText("当前显示（" + installed.size() + "）");
            tvSecInstalled.setTextColor(textSub);
            tvSecInstalled.setTextSize(11.5f);
            tvSecInstalled.setTypeface(null, Typeface.BOLD);
            tvSecInstalled.setPadding(dp(2), 0, 0, dp(7));
            box.addView(tvSecInstalled);

            if (installed.isEmpty()) {
                TextView tvNone = new TextView(this);
                tvNone.setText("当前主界面没有显示功能卡片，需要时会自动打开，也可以从下面点「显示」。");
                tvNone.setTextColor(textMuted);
                tvNone.setTextSize(12f);
                tvNone.setPadding(dp(12), dp(10), dp(12), dp(10));
                tvNone.setBackground(makeDashedCardBg(surfaceColor, borderColor, 12));
                LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                nlp.bottomMargin = dp(12);
                box.addView(tvNone, nlp);
            } else {
                for (final DynamicSurfaceAssembler.CatalogEntry entry : installed) {
                    LinearLayout row = buildOrganDeckCatalogCard(
                            entry, true, bgColor, surfaceColor, borderColor, borderStrong,
                            textPrimary, textSub, textMuted, primaryBg, primaryFg, dlgRef);
                    box.addView(row);
                }
            }

            // 下区：更多功能（1px 精致虚线槽）
            TextView tvSecStandby = new TextView(this);
            tvSecStandby.setText("更多功能（" + standby.size() + "）");
            tvSecStandby.setTextColor(textSub);
            tvSecStandby.setTextSize(11.5f);
            tvSecStandby.setTypeface(null, Typeface.BOLD);
            tvSecStandby.setPadding(dp(2), dp(6), 0, dp(7));
            box.addView(tvSecStandby);

            if (standby.isEmpty()) {
                TextView tvAll = new TextView(this);
                tvAll.setText("全部 6 个功能卡片都已显示在主界面。");
                tvAll.setTextColor(textMuted);
                tvAll.setTextSize(12f);
                tvAll.setPadding(dp(2), dp(2), dp(2), dp(6));
                box.addView(tvAll);
            } else {
                for (final DynamicSurfaceAssembler.CatalogEntry entry : standby) {
                    LinearLayout row = buildOrganDeckCatalogCard(
                            entry, false, bgColor, surfaceColor, borderColor, borderStrong,
                            textPrimary, textSub, textMuted, primaryBg, primaryFg, dlgRef);
                    box.addView(row);
                }
            }
        };

        organDeckDialogRefreshAction = renderBody;
        renderBody.run();

        AlertDialog dlg = showThemedDialog(createThemedDialogBuilder()
                .setView(scroll)
                .setNegativeButton("关闭", null));
        dlgRef[0] = dlg;
        organDeckDialogRef = new java.lang.ref.WeakReference<>(dlg);
        dlg.setOnDismissListener(d -> {
            organDeckDialogRefreshAction = null;
            organDeckDialogRef = null;
        });
    }

    private LinearLayout buildOrganDeckCatalogCard(
            final DynamicSurfaceAssembler.CatalogEntry entry,
            boolean isInstalled,
            int bgColor,
            int surfaceColor,
            int borderColor,
            int borderStrong,
            int textPrimary,
            int textSub,
            int textMuted,
            int primaryBg,
            int primaryFg,
            final AlertDialog[] dlgRef
    ) {
        boolean locked = entry.isLocked();
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        if (isInstalled) {
            card.setBackground(makeSolidCardBg(surfaceColor, borderColor, 14));
        } else {
            card.setBackground(makeDashedCardBg(bgColor, locked ? borderColor : borderStrong, 14));
            if (locked) {
                card.setAlpha(0.76f);
            }
        }
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.bottomMargin = dp(8);
        card.setLayoutParams(clp);

        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setBaselineAligned(false);
        top.setGravity(Gravity.CENTER_VERTICAL);

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(MonoIcons.create(this, iconForSurfaceModule(entry.id), 15,
                locked && !isInstalled ? textMuted : textPrimary));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.setMarginEnd(dp(8));
        top.addView(iv, ilp);

        LinearLayout titleWrap = new LinearLayout(this);
        titleWrap.setOrientation(LinearLayout.VERTICAL);
        titleWrap.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvName = new TextView(this);
        tvName.setText(entry.title + (entry.pinned ? " · 已固定" : ""));
        tvName.setTextColor(locked && !isInstalled ? textSub : textPrimary);
        tvName.setTextSize(13.2f);
        tvName.setTypeface(null, Typeface.BOLD);
        titleWrap.addView(tvName);

        TextView tvSub = new TextView(this);
        tvSub.setText(locked && !isInstalled ? entry.gate.reason : entry.statusSummary);
        tvSub.setTextColor(locked && !isInstalled ? textMuted : textSub);
        tvSub.setTextSize(11.5f);
        tvSub.setPadding(0, dp(2), 0, 0);
        titleWrap.addView(tvSub);

        if (entry.secondarySummary != null && !entry.secondarySummary.isEmpty()) {
            TextView tvSec = new TextView(this);
            tvSec.setText(entry.secondarySummary);
            tvSec.setTextColor(textMuted);
            tvSec.setTextSize(11f);
            tvSec.setPadding(0, dp(2), 0, 0);
            titleWrap.addView(tvSec);
        }
        top.addView(titleWrap);
        card.addView(top);

        LinearLayout actions = new LinearLayout(this);
        actions.setOrientation(LinearLayout.HORIZONTAL);
        actions.setBaselineAligned(false);
        actions.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actions.setPadding(0, dp(8), 0, 0);

        if (isInstalled) {
            TextView btnPin = makeCompactDeckPill(
                    entry.pinned ? "取消固定" : "固定", false, true,
                    primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                    v -> {
                        boolean pinnedNow = DynamicSurfaceAssembler.togglePin(this, entry.id);
                        renderAssembledDeck(Collections.emptySet());
                        refreshDrawerData();
                        refreshOrganDeckDialogIfShowing();
                        toast(pinnedNow ? "已固定显示" : "已取消固定");
                    });
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            plp.setMarginEnd(dp(8));
            actions.addView(btnPin, plp);

            TextView btnRemove = makeCompactDeckPill(
                    "收起", false, true,
                    primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                    v -> {
                        DynamicSurfaceAssembler.dismiss(this, Collections.singletonList(entry.id));
                        renderAssembledDeck(Collections.emptySet());
                        refreshDrawerData();
                        refreshOrganDeckDialogIfShowing();
                        toast("已收起「" + entry.title + "」");
                    });
            actions.addView(btnRemove);
        } else if (!locked) {
            if (entry.secondaryGate != null && entry.secondaryGate.isLocked()
                    && !entry.secondaryGate.unlockActionLabel.isEmpty()) {
                TextView btnSecUnlock = makeCompactDeckPill(
                        entry.secondaryGate.unlockActionLabel, false, true,
                        primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                        v -> AutoStealthGuard.openUsageStatsSettings(this));
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                slp.setMarginEnd(dp(8));
                actions.addView(btnSecUnlock, slp);
            }
            TextView btnMount = makeCompactDeckPill(
                    "显示", true, true,
                    primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                    v -> {
                        DynamicSurfaceAssembler.assemble(
                                this, Collections.singletonList(entry.id), "手动显示");
                        Set<String> animSet = new LinkedHashSet<>();
                        animSet.add(entry.id);
                        renderAssembledDeck(animSet);
                        refreshDrawerData();
                        refreshOrganDeckDialogIfShowing();
                        toast("已显示「" + entry.title + "」");
                    });
            actions.addView(btnMount);
        } else {
            // 可见但防误触：条件未齐时「装入」灰显不可点，旁侧提供直达轻解锁入口
            TextView btnDisabled = makeCompactDeckPill(
                    "待解锁", false, false,
                    primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted, null);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            dlp.setMarginEnd(dp(8));
            actions.addView(btnDisabled, dlp);

            String unlockLabel = !entry.gate.unlockActionLabel.isEmpty() ? entry.gate.unlockActionLabel : "去解锁";
            TextView btnUnlock = makeCompactDeckPill(
                    unlockLabel, false, true,
                    primaryBg, primaryFg, bgColor, borderColor, textPrimary, textMuted,
                    v -> {
                        if (DynamicSurfaceAssembler.MODULE_CONNECT.equals(entry.id)) {
                            WirelessAdbPairer.openWifiSettings(this);
                        } else if (DynamicSurfaceAssembler.MODULE_BG_DISPLAY.equals(entry.id)) {
                            if (dlgRef[0] != null) dlgRef[0].dismiss();
                            showWirelessPairingStepWizard();
                        } else if (DynamicSurfaceAssembler.MODULE_STEALTH.equals(entry.id)) {
                            AutoStealthGuard.openUsageStatsSettings(this);
                        } else {
                            if (dlgRef[0] != null) dlgRef[0].dismiss();
                            showPairConnectDialog();
                        }
                    });
            actions.addView(btnUnlock);
        }

        card.addView(actions);
        return card;
    }

    private void recordAudit(boolean ok, String purpose, String cmd, String change, String output) {
        String ts = new SimpleDateFormat("HH:mm:ss", Locale.getDefault()).format(new Date());
        auditLogs.add("[" + ts + "] " + (ok ? "[通过]" : "[失败]") + "\n"
                + "动作: " + purpose + "\n详情: "
                + (output != null && output.length() > 220 ? output.substring(0, 220) + "..." : output));
    }

    private void showAuditLogs() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.TRANSPARENT);
        TextView tv = new TextView(this);
        StringBuilder sb = new StringBuilder();
        synchronized (auditLogs) {
            if (auditLogs.isEmpty()) sb.append("本次会话暂无操作与改动记录。");
            else for (String s : auditLogs) sb.append(s).append("\n\n");
        }
        tv.setText(sb.toString());
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tv.setTextSize(12f);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(dp(18), dp(14), dp(18), dp(14));
        tv.setBackgroundColor(Color.TRANSPARENT);
        tv.setTextIsSelectable(true);
        sv.addView(tv);

        showThemedDialog(createThemedDialogBuilder()
                .setTitle("操作记录日志")
                .setView(sv)
                .setPositiveButton("关闭", null));
    }

    private void scrollToBottom() {
        if (scrollView == null) return;
        scrollView.post(() -> scrollView.fullScroll(View.FOCUS_DOWN));
    }

    private void scrollToViewTop(final View targetView) {
        if (scrollView == null || targetView == null) return;
        scrollView.post(() -> {
            if (scrollView == null || targetView == null) return;
            int y = Math.max(0, targetView.getTop() - dp(8));
            scrollView.smoothScrollTo(0, y);
        });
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
