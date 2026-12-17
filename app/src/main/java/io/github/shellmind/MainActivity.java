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
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Color;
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
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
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
import java.util.List;
import java.util.Locale;
import java.util.Objects;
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
    private LinearLayout tabletPreviewPane, previewHeader, layoutTabPanel, mobileDrawerHost;
    private LinearLayout bgProgressBanner, bgPeekPanel, handoffResumeBanner, realtimeApprovalContainer;
    private LinearLayout drawerContentRoot, drawerTempList, drawerMemList, drawerHistoryList;
    private LinearLayout drawerRemoteShortcutRow;
    private View tabletDrawerDivider, topBarDivider, composerDivider, splitDivider, previewHeaderDivider;
    private View viewConnDot, drawerScrim, bgProgressDot;
    private ImageView btnDrawerToggle, btnPreviewToggle, btnNewSession, btnPlus, ivVoiceSendIcon;
    private ImageView ivPreviewHeadIcon, btnClosePreview, drawerThemeBtn;
    private TextView tvConnStatus, tvVoiceSendLabel, tvPreviewTitle, tvBgProgressPill, tvBgPeekDetail, tvBgStopLink;
    private TextView activePendingStatusView, drawerTempCount, drawerMemSyncLabel, tvDrawerRemoteLabel;
    private java.lang.ref.WeakReference<AlertDialog> wirelessPairWizardDialogRef;
    private Runnable wirelessPairWizardRefreshAction;
    private EditText etInput, etDrawerSearch;
    private Button btnHandoffContinue;
    private final java.util.Map<String, View> activeApprovalInlineViews = new java.util.LinkedHashMap<>();
    private ScrollView scrollView, scrollTabPanel;

    private boolean mobileDrawerOpen = false;
    private boolean rightPreviewOpen = false;
    private boolean plusSheetOpen = false;
    private boolean bgTaskPaused = false;
    private boolean desktopConnectedCached = false;
    private String drawerSearchQuery = "";
    private final List<DualMemoryVault.MemoryCard> cachedMemoryCards = new ArrayList<>();
    private boolean memorySyncedWithDesktop = false;
    private String currentPreviewKind = "result"; // "result" | "module"
    private String currentPreviewTitle = "成品预览";
    private String currentPreviewBody = "";
    private String currentPreviewSummary = "";
    private float edgeTouchStartX = -1f;
    private float edgeTouchStartY = -1f;
    private boolean edgeSwipeTracking = false;
    private boolean drawerCloseSwipeTracking = false;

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
            if (!ConfigManager.isCleanShieldStealthActive(MainActivity.this)) {
                ExoRemoteClient.startOrEnsureMobileWorkerLoop(getApplicationContext());
                ExoRemoteClient.registerNetworkChangeListener(getApplicationContext(), () -> runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || !activityVisible) return;
                    if (ConfigManager.isCleanShieldStealthActive(MainActivity.this)) return;
                    probeDesktopConnectionStatusAsync();
                    if (isModuleVisible("exo") && activeExoProbeRunner != null) {
                        activeExoProbeRunner.run();
                    }
                }));
                probeDesktopConnectionStatusAsync();
            }
        };
        if (decorForResume != null) {
            decorForResume.post(resumeNetworkInit);
        } else {
            resumeNetworkInit.run();
        }
        applySystemBarAppearance();
        updateTopConnectionPill();
        refreshTimelineFromDiskIfStale();
        refreshDrawerData();
        syncActiveRealtimeApprovalsUi();
        showNextPendingIncomingPairRequestIfAny();
        refreshWirelessPairWizardIfShowing();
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
        if (ConfigManager.isCleanShieldStealthActive(this)) {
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
                    exoSettingsOpen = false;
                    exoSettingsManualOverride = false;
                    refreshModelSpinner();
                    toast("已连上「" + peer + "」");
                    renderActiveTabPanel();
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
        if (ConfigManager.isCleanShieldStealthActive(this)) {
            toastLong("当前处于防检测隐身模式，请先退出隐身后再配对");
            return;
        }
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(6));

        TextView tvHint = new TextView(this);
        tvHint.setText("请输入电脑屏幕上显示的 6 位限时数字配对码（验证通过后自动交换安全连接密钥，无需手动复制长串密钥）：");
        tvHint.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvHint.setTextSize(12f);
        tvHint.setPadding(0, 0, 0, dp(8));
        box.addView(tvHint);

        final EditText etCode = makeStyledEdit("", "例如 482916", false);
        etCode.setInputType(InputType.TYPE_CLASS_NUMBER);
        etCode.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(6)});
        etCode.setTextSize(18f);
        etCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        box.addView(etCode);

        showThemedDialog(createThemedDialogBuilder()
                .setTitle("输入电脑的 6 位限时配对码")
                .setView(box)
                .setPositiveButton("立即验证连接", (d, w) -> {
                    String rawCode = etCode.getText().toString().replaceAll("\\s+", "");
                    if (!rawCode.matches("^\\d{6}$")) {
                        toastLong("请输入完整的 6 位数字配对码");
                        return;
                    }
                    if (!hasLocalLanOrUsbLinkForPairing()) {
                        showNeedWifiForLanPairingDialog();
                        return;
                    }
                    submitDesktopSixDigitCodeAsync(targetUrlHint, rawCode);
                })
                .setNegativeButton("取消", null));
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
                    exoSettingsOpen = false;
                    exoSettingsManualOverride = false;
                    refreshModelSpinner();
                    toast("配对成功，已连上「" + peer + "」");
                    renderActiveTabPanel();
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
                            exoSettingsOpen = false;
                            exoSettingsManualOverride = false;
                            refreshModelSpinner();
                            toast("已允许「" + desktopLabel + "」连接");
                            if ("exo".equals(activeTab)) {
                                renderActiveTabPanel();
                            }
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
            if (ConfigManager.isCleanShieldStealthActive(MainActivity.this)) {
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
                    && !ConfigManager.isCleanShieldStealthActive(this)) {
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
            if (ConfigManager.isCleanShieldStealthActive(MainActivity.this)) {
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
            if (!ConfigManager.isCleanShieldStealthActive(this)) {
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
        if (!ConfigManager.isCleanShieldStealthActive(this)) {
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
        tvNoviceLink.setPadding(dp(12), dp(14), dp(12), dp(8));
        tvNoviceLink.setOnClickListener(v -> CommandCoordinator.dispatchAsync(
                this, SelfExplainGuide.WELCOME_NOVICE_PROMPT, false));
        emptyWrap.addView(tvNoviceLink);

        layoutMessages.addView(emptyWrap);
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
            startVoiceAfterRecordPerm = true;
            requestMicrophonePermission();
            return;
        }
        startChatVoiceCapture(false);
    }

    private void resetVoiceInputButtonUi() {
        runOnUiThread(() -> {
            updateVoiceSendButtonUi();
            if (etInput != null) {
                etInput.setHint("说点什么，或发张图...");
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
                        etInput.setHint("正在听你说，再点一下发送...");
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
     * 塞尔达式「3 关前置 + 通知横幅穿透」后台副屏向导：
     * 实时检测 Wi-Fi / 开发者选项 / 通知权限，3 关全绿后以 SystemUI 高优顶部横幅（100% 穿透 Android 12-15 设置页）作为主通道。
     */
    public void showWirelessPairingStepWizard() {
        if (isFinishing() || isDestroyed()) return;
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) {
            showThemedDialog(createThemedDialogBuilder()
                    .setTitle("当前系统版本不支持无线调试配对")
                    .setMessage("纯手机无线调试配对需要 Android 11 及以上系统。当前系统可在「设置 → 进阶选项 → 设备体检」复制电脑授权命令完成一次授权。")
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

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        final LinearLayout container = new LinearLayout(this);
        container.setOrientation(LinearLayout.VERTICAL);
        container.setPadding(dp(20), dp(16), dp(20), dp(10));
        scroll.addView(container);

        final Runnable renderStep = new Runnable() {
            @Override
            public void run() {
                if (isFinishing() || isDestroyed()) return;
                container.removeAllViews();

                ThemeManager t = theme != null ? theme : ThemeManager.load(MainActivity.this);
                int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
                int textSub = ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY);
                int textMuted = ThemeManager.parseColorSafe(t.textMuted, Color.GRAY);
                int greenText = ThemeManager.parseColorSafe(t.greenTextHex(), Color.DKGRAY);

                boolean wifiOk = WirelessAdbPairer.isWifiConnected(MainActivity.this);
                boolean devOk = WirelessAdbPairer.isDeveloperOptionsEnabled(MainActivity.this);
                boolean notifOk = Build.VERSION.SDK_INT < 33
                        || checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED;

                int currentStage;
                if (!wifiOk) currentStage = 1;
                else if (!devOk) currentStage = 2;
                else if (!notifOk) currentStage = 3;
                else currentStage = 4;

                TextView tvHeader = new TextView(MainActivity.this);
                tvHeader.setText("开启后台副屏向导");
                tvHeader.setTextColor(textPrimary);
                tvHeader.setTextSize(16f);
                tvHeader.setTypeface(null, Typeface.BOLD);
                container.addView(tvHeader);

                TextView tvSub = new TextView(MainActivity.this);
                tvSub.setText("3 关前置全绿即可开始，切回来会自动刷新状态。");
                tvSub.setTextColor(textSub);
                tvSub.setTextSize(12.2f);
                tvSub.setPadding(0, dp(4), 0, dp(10));
                container.addView(tvSub);

                // 清爽 3 关前置清单
                LinearLayout progressCard = makeCard(t.surface, t.border, 12);
                progressCard.setPadding(dp(12), dp(10), dp(12), dp(10));
                String[] stageTitles = {
                        "1. 连着任意 Wi-Fi",
                        "2. 已开开发者选项",
                        "3. 已允许通知权限"
                };
                boolean[] stageDone = {wifiOk, devOk, notifOk};
                for (int i = 0; i < stageTitles.length; i++) {
                    int idx1 = i + 1;
                    boolean done = stageDone[i];
                    boolean active = (idx1 == currentStage);
                    TextView tvRow = new TextView(MainActivity.this);
                    String prefix = done ? "✓  " : (active ? "●  " : "○  ");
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

                // 当前唯一行动卡片
                LinearLayout activeCard = makeCard(t.bg, t.borderStrong, 14);
                activeCard.setPadding(dp(14), dp(12), dp(14), dp(12));
                LinearLayout.LayoutParams aclp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                aclp.topMargin = dp(10);
                activeCard.setLayoutParams(aclp);

                TextView tvStageTitle = new TextView(MainActivity.this);
                tvStageTitle.setTextColor(textPrimary);
                tvStageTitle.setTextSize(14f);
                tvStageTitle.setTypeface(null, Typeface.BOLD);
                activeCard.addView(tvStageTitle);

                TextView tvStageDesc = new TextView(MainActivity.this);
                tvStageDesc.setTextColor(textSub);
                tvStageDesc.setTextSize(12.5f);
                tvStageDesc.setLineSpacing(dp(2), 1.0f);
                tvStageDesc.setPadding(0, dp(6), 0, dp(12));
                activeCard.addView(tvStageDesc);

                if (currentStage == 1) {
                    tvStageTitle.setText("第 1 关：连着任意 Wi-Fi");
                    tvStageDesc.setText("无线调试必须连着任意 Wi-Fi（纯 4G/5G 流量下系统会把无线调试开关变灰）。");

                    Button btnMain = makeActionBtn("去连 Wi-Fi", t.primaryBtnBg, t.primaryBtnFg);
                    applyBtnHeightSpec(btnMain, 42, 12, 8);
                    btnMain.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    btnMain.setOnClickListener(v -> WirelessAdbPairer.openWifiSettings(MainActivity.this));
                    activeCard.addView(btnMain);

                    Button btnRefresh = makeActionBtn("我已连好，刷新检查", t.surface, t.textPrimary);
                    applyBtnHeightSpec(btnRefresh, 38, 12, 7);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    rlp.topMargin = dp(8);
                    btnRefresh.setLayoutParams(rlp);
                    btnRefresh.setOnClickListener(v -> run());
                    activeCard.addView(btnRefresh);
                } else if (currentStage == 2) {
                    tvStageTitle.setText("第 2 关：开启开发者选项");
                    tvStageDesc.setText("打开「关于手机」后，连续点击「版本号」7 次，提示已处于开发者模式后再切回这里。");

                    Button btnMain = makeActionBtn("打开关于手机", t.primaryBtnBg, t.primaryBtnFg);
                    applyBtnHeightSpec(btnMain, 42, 12, 8);
                    btnMain.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    btnMain.setOnClickListener(v -> WirelessAdbPairer.openAboutPhoneSettings(MainActivity.this));
                    activeCard.addView(btnMain);

                    Button btnRefresh = makeActionBtn("我已开启，刷新检查", t.surface, t.textPrimary);
                    applyBtnHeightSpec(btnRefresh, 38, 12, 7);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    rlp.topMargin = dp(8);
                    btnRefresh.setLayoutParams(rlp);
                    btnRefresh.setOnClickListener(v -> run());
                    activeCard.addView(btnRefresh);
                } else if (currentStage == 3) {
                    tvStageTitle.setText("第 3 关：允许通知权限");
                    tvStageDesc.setText("允许通知权限后，看到 6 位配对码时屏幕顶部会自动弹下通知横幅，不用切回应用就能直接输入。");

                    Button btnMain = makeActionBtn("允许通知权限", t.primaryBtnBg, t.primaryBtnFg);
                    applyBtnHeightSpec(btnMain, 42, 12, 8);
                    btnMain.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    btnMain.setOnClickListener(v -> {
                        pendingAutoOpenWirelessPairAfterNotifPerm = true;
                        requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, REQ_POST_NOTIFICATIONS);
                    });
                    activeCard.addView(btnMain);
                } else {
                    tvStageTitle.setText("前置全部就绪 · 前往无线调试");
                    tvStageDesc.setText("点开「无线调试」→「使用配对码配对设备」看到 6 位数字后，千万别切回这里：屏幕顶部会立刻弹下一条通知横幅（或下拉通知栏第一条），直接点「输入配对码」填进 6 位数字即可自动完成。");

                    Button btnLaunch = makeActionBtn("前往无线调试并点出 6 位码", t.primaryBtnBg, t.primaryBtnFg);
                    applyBtnHeightSpec(btnLaunch, 44, 12, 8);
                    btnLaunch.setLayoutParams(new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    btnLaunch.setOnClickListener(v -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        OnboardingWizard.dismissActiveDialogQuietly();
                        WirelessAdbPairer.startPairingFlowChecked(MainActivity.this, false);
                    });
                    activeCard.addView(btnLaunch);

                    TextView btnOptionalHud = new TextView(MainActivity.this);
                    btnOptionalHud.setText("我已开设置页叠层，同时挂悬浮小卡");
                    btnOptionalHud.setTextColor(textMuted);
                    btnOptionalHud.setTextSize(11.5f);
                    btnOptionalHud.setGravity(Gravity.CENTER);
                    btnOptionalHud.setClickable(true);
                    btnOptionalHud.setPadding(dp(8), dp(10), dp(8), dp(2));
                    LinearLayout.LayoutParams olp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    olp.topMargin = dp(4);
                    btnOptionalHud.setLayoutParams(olp);
                    btnOptionalHud.setOnClickListener(v -> {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        OnboardingWizard.dismissActiveDialogQuietly();
                        WirelessAdbPairer.startPairingFlowChecked(MainActivity.this, true);
                    });
                    activeCard.addView(btnOptionalHud);
                }
                container.addView(activeCard);
            }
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
            if (wirelessPairWizardDialogRef != null && wirelessPairWizardDialogRef.get() == dlg) {
                wirelessPairWizardDialogRef = null;
                wirelessPairWizardRefreshAction = null;
            }
        });
        dlg.show();
        styleRoundedDialog(dlg);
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
            if (granted) {
                Toast.makeText(getApplicationContext(), "已允许麦克风权限，现在可以语音对话了", Toast.LENGTH_SHORT).show();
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

    private void showCustomModelSwitcherDialog() {
        ScrollView sv = new ScrollView(this);
        sv.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(14), dp(18), dp(10));
        box.setBackgroundColor(Color.TRANSPARENT);
        sv.addView(box);

        TextView title = makeSectionHeader("自定义或切换主模型（支持全厂商/豆包接入点）");
        box.addView(title);

        JSONObject primary = ModelProfileManager.getSlot(this, "primary");
        final String[] selLabel = {primary.optString("label", "主模型")};
        final String[] selProto = {primary.optString("wireProtocol", ModelProfileManager.PROTO_OPENAI)};
        String curBaseUrl = primary.optString("baseUrl", DEFAULT_BASE_URL);
        final String[] activeKeyLink = OnboardingWizard.resolveProviderKeyLink(selLabel[0], curBaseUrl);

        EditText etUrl = makeStyledEdit(curBaseUrl, "模型服务地址（选上方模板会自动填好）", false);
        EditText etMdl = makeStyledEdit(primary.optString("model", "gemini-2.5-flash"), "模型名称（选上方模板会自动填好）", false);
        EditText etK = makeStyledEdit("", "模型密钥（留空则继续用原来的密钥）", true);

        Button btnGetKey = makeActionBtn(activeKeyLink[0], theme.surface, theme.textPrimary);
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

        // 清爽 2 行均分厂商模板网格（0 水平滚动、0 边缘裁切，720p/1080p 一屏全部看全）
        LinearLayout gridWrap = new LinearLayout(this);
        gridWrap.setOrientation(LinearLayout.VERTICAL);
        gridWrap.setPadding(0, dp(8), 0, dp(6));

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
        String[][] templates = ModelProfileManager.PROVIDER_TEMPLATES;
        int firstRowCount = Math.min(4, templates.length);
        for (int i = 0; i < templates.length; i++) {
            final String[] tpl = templates[i];
            boolean isRow1 = (i < firstRowCount);
            LinearLayout targetRow = isRow1 ? row1 : row2;
            int idxInRow = isRow1 ? i : (i - firstRowCount);
            int rowTotal = isRow1 ? firstRowCount : (templates.length - firstRowCount);

            boolean isCur = tpl[1].equals(selLabel[0])
                    || (!tpl[2].isEmpty() && curBaseUrl != null && curBaseUrl.contains(tpl[2]));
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
                for (Button other : chipBtns) {
                    boolean active = (other == cb);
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
            });
            targetRow.addView(cb);
        }
        gridWrap.addView(row1);
        if (row2.getChildCount() > 0) {
            gridWrap.addView(row2);
        }
        box.addView(gridWrap);

        box.addView(makeFieldLabel("模型服务地址（选填，选上方模板会自动填好）"));
        box.addView(etUrl);
        box.addView(makeFieldLabel("模型名称（如 gemini-2.5-flash / deepseek-chat）"));
        box.addView(etMdl);

        Button btnFetch = makeActionBtn("查看可用的模型列表", theme.surface, theme.textPrimary);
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
                        showThemedDialog(createThemedDialogBuilder()
                                .setTitle("选择模型 (" + arr.length + ")")
                                .setAdapter(createThemedListAdapter(arr), (d2, i) -> etMdl.setText(arr[i]))
                                .setNegativeButton("取消", null));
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

        showThemedDialog(createThemedDialogBuilder()
                .setView(sv)
                .setPositiveButton("测通能力并切换", (d, w) -> {
                    String u = etUrl.getText().toString().trim();
                    String m = etMdl.getText().toString().trim();
                    String k = etK.getText().toString().trim();
                    String proto = ModelProfileManager.inferProtocol(u, "");
                    ModelProfileManager.saveCredentialsAndEndpoint(
                            getApplicationContext(), "primary", selLabel[0], u, proto, m, k);
                    refreshModelSpinner();
                    addSystemNote("正在后台测试「" + m + "」是否可用，并检查看图与听声能力…");
                    new Thread(() -> {
                        JSONObject rep = ModelProfileManager.probeCapabilities(getApplicationContext(), "primary");
                        boolean ok = rep != null && rep.optBoolean("reachable", true) && !rep.has("error");
                        String summary = ok
                                ? "模型已测通并保存，现在可以直接开始对话了。"
                                : "模型已保存，但连通测试暂未通过，请检查网络或密钥后重试。";
                        runOnUiThread(() -> addSystemNote(summary));
                    }).start();
                })
                .setNegativeButton("取消", null));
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
            String badge = MonoIcons.stripColorEmoji(result.badge != null ? result.badge : "");
            String body = MonoIcons.stripColorEmoji(result.summary != null ? result.summary : "");
            if (badge.contains("体检")) {
                body = sanitizeDoctorJargon(body)
                        + "\n\n也可从左侧滑开抽屉，点底部「设置」→ 展开「进阶选项」→「设备体检与 12 项零件开关」查看并开启权限。";
            }
            if (!badge.isEmpty() && body.startsWith(badge)) {
                addBubble("随身助理", body, false);
            } else {
                addBubble("本地秒执行", "**" + badge + "**\n" + body, false);
            }
            if (badge.contains("暂存") || badge.contains("速记") || body.contains("随手暂存")) {
                addInlineGentlePillAction("去抽屉看看刚记下的", v -> {
                    if (isDualPaneActive()) {
                        refreshDrawerData();
                        toast("已在左侧「随手暂存」列出刚记下的条目");
                    } else {
                        openMobileDrawer();
                    }
                });
            } else if (badge.contains("离线整理") || badge.contains("整理")) {
                addInlineGentlePillAction("连电脑或配模型解锁更多能力", v -> showPairConnectDialog());
            }
            refreshDrawerData();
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
        runOnUiThread(() -> {
            activePendingStatusView = null;
            if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            addBubble("ShellMind · " + modelTag, markdown, false);
            syncSessionBarFromDiskQuietly();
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
            if (!isBusy) {
                activePendingStatusView = null;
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
                                addSystemNote("已在本地完成「" + selLabel[0] + " / " + m + "」配置与测通（密钥未上传云端）。");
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
     * ShellMind 4.0 分层设置浮层：
     * 1. 基础设置仅露极少人话选项（连接电脑 / 外观主题 / 屏幕边缘轻滑唤起 / 银行与游戏自动隐身 / 换机与记忆备份）；
     * 2. 所有原专业能力完整收纳在默认折叠的「进阶选项（极客模式）」内，确保老功能 0 丢失、小白 0 干扰。
     */
    private void showSettingsDialog() {
        closeMobileDrawer();
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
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

        // 1. 连接电脑
        RemoteWebChannelManager.Config setRemoteCfg = RemoteWebChannelManager.loadConfig(this);
        String connVal = desktopConnectedCached
                ? "已连上 · 局域网"
                : (setRemoteCfg.hasValidUrl() ? ("远程通道 · " + setRemoteCfg.effectiveLabel()) : "未连接 · 点此配对");
        addSettingsActionRow(basicGroup, "连接电脑", connVal, false, v -> {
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

        // 3. 屏幕边缘轻滑唤起（未授权悬浮窗时弹回开关并展示一步说明卡直达本应用授权页）
        final Switch[] edgeSwRef = new Switch[1];
        final boolean[] suppressEdgeSwitch = new boolean[]{false};
        edgeSwRef[0] = addSettingsSwitchRow(basicGroup, "屏幕边缘轻滑唤起", OverlayHudManager.isShowingAny(), true, checked -> {
            if (suppressEdgeSwitch[0]) return;
            if (checked) {
                if (!WirelessAdbPairer.canDrawOverlays(this)) {
                    suppressEdgeSwitch[0] = true;
                    if (edgeSwRef[0] != null) edgeSwRef[0].setChecked(false);
                    suppressEdgeSwitch[0] = false;
                    showOverlayPermissionPromptDialog();
                    return;
                }
                OverlayHudManager.showCapsule(this);
                toast("已开启侧边轻滑唤起");
            } else {
                if (OverlayHudManager.isShowingAny()) {
                    OverlayHudManager.toggleHud(this);
                }
                toast("已关闭侧边轻滑唤起");
            }
        });

        // 4. 银行与游戏自动隐身
        addSettingsSwitchRow(basicGroup, "银行与游戏自动隐身", ConfigManager.isAutoStealthEnabled(this), true, checked -> {
            ConfigManager.setAutoStealthEnabled(this, checked);
            toast(checked ? "进入银行或游戏时将自动隐身" : "已关闭自动场景隐身");
        });

        // 5. 换机与记忆备份（完整导出/恢复管理弹窗）
        addSettingsActionRow(basicGroup, "换机与记忆备份", "导出 / 恢复", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showBackupManageDialog();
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

        // 默认折叠的极客模式容器（完整保留全部 100% 原有专业功能入口）
        LinearLayout advBody = makeSettingsGroupContainer(surfaceColor, borderColor);
        LinearLayout.LayoutParams abLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        abLp.topMargin = dp(8);
        advBody.setLayoutParams(abLp);
        advBody.setVisibility(View.GONE);
        box.addView(advBody);

        String curModel = formatModelDisplayLabel(ModelProfileManager.getSlot(this, "primary").optString("model", ""));
        addSettingsActionRow(advBody, "模型与端点配置", curModel.isEmpty() ? "自动" : curModel, false, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showModelAndApiDialog();
        });
        addSettingsActionRow(advBody, "电脑高级联动与算力档位", "进入", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            switchTab("exo");
        });
        addSettingsActionRow(advBody, "快捷操作与后台权限", "进入", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            switchTab("console");
        });
        addSettingsActionRow(advBody, "应用直达与配方", "进入", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            switchTab("assets");
        });
        addSettingsActionRow(advBody, "设备体检与 12 项零件开关", "进入", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            switchTab("doctor");
        });
        addSettingsActionRow(advBody, "备忘与长期偏好原稿", "进入", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            switchTab("memory");
        });
        addSettingsActionRow(advBody, "运行诊断日志", auditLogs.size() + " 条", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showAuditLogs();
        });
        addSettingsActionRow(advBody, "页面显示防遮挡自检", "立即检查", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            runUiLayoutSelfCheck();
        });
        addSettingsActionRow(advBody, "清空当前对话记忆", "重置", true, v -> {
            CommandCoordinator.clearSessionHistory(this);
            renderActiveHarnessTimeline();
            refreshDrawerData();
            toast("已重置当前对话记录");
            if (dlgRef[0] != null) dlgRef[0].dismiss();
        });

        advTrigger.setOnClickListener(v -> {
            boolean open = advBody.getVisibility() != View.VISIBLE;
            advBody.setVisibility(open ? View.VISIBLE : View.GONE);
            ivAdvChevron.setRotation(open ? 180f : 0f);
        });

        dlgRef[0] = showThemedDialog(createThemedDialogBuilder()
                .setView(scroll)
                .setNegativeButton("关闭", null));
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

        TextView tvDesc = new TextView(this);
        tvDesc.setText("可将外观偏好、功能模块开关与基础配置安全导出到剪贴板，换机后一键恢复（已自动剥离模型密钥与电脑令牌，绝不泄露隐私）。");
        tvDesc.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvDesc.setTextSize(12.5f);
        tvDesc.setLineSpacing(dp(2), 1.0f);
        tvDesc.setPadding(0, 0, 0, dp(12));
        box.addView(tvDesc);

        final TextView tvFeedback = new TextView(this);
        tvFeedback.setTextSize(12f);
        tvFeedback.setPadding(0, dp(8), 0, 0);
        tvFeedback.setVisibility(View.GONE);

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
                tvFeedback.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
                tvFeedback.setVisibility(View.VISIBLE);
                toast("已复制配置备份到剪贴板");
            } else {
                tvFeedback.setText("无法访问系统剪贴板，请重试。");
                tvFeedback.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
                tvFeedback.setVisibility(View.VISIBLE);
            }
        });
        box.addView(btnExport);

        Button btnImport = makeActionBtn("从剪贴板恢复配置", theme.surface, theme.textPrimary);
        applyBtnHeightSpec(btnImport, 42, 12, 8);
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.topMargin = dp(8);
        btnImport.setLayoutParams(ilp);
        btnImport.setOnClickListener(v -> {
            String raw = readClipboardPlainText();
            if (raw.isEmpty()) {
                tvFeedback.setText("剪贴板为空，请先复制导出的备份内容。");
                tvFeedback.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
                tvFeedback.setVisibility(View.VISIBLE);
                return;
            }
            try {
                JSONObject obj = new JSONObject(raw);
                ConfigManager.importSanitizedJson(this, obj);
                applyTheme();
                refreshDrawerData();
                tvFeedback.setText("配置与外观已成功恢复并生效。");
                tvFeedback.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
                tvFeedback.setVisibility(View.VISIBLE);
                toast("配置已恢复并生效");
            } catch (Exception e) {
                tvFeedback.setText("未识别到有效的 ShellMind 备份内容，请核对剪贴板内容。");
                tvFeedback.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
                tvFeedback.setVisibility(View.VISIBLE);
            }
        });
        box.addView(btnImport);
        box.addView(tvFeedback);

        showThemedDialog(createThemedDialogBuilder()
                .setTitle("换机与记忆备份")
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
     * 进阶选项中的完整模型、密钥、思考深度与自定义外观 JSON 编辑弹窗（老功能 0 丢失）。
     */
    private void showModelAndApiDialog() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(16), dp(20), dp(10));
        box.setBackgroundColor(Color.TRANSPARENT);
        scroll.addView(box);

        TextView title = new TextView(this);
        title.setText("模型与端点配置（ShellMind v" + BuildConfig.VERSION_NAME + "）");
        title.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        title.setTextSize(15f);
        title.setTypeface(null, Typeface.BOLD);
        box.addView(title);

        box.addView(makeFieldLabel("模型快捷切换"));
        Button btnPickModel = makeActionBtn("选择主模型或新增自定义端点", theme.surface, theme.textPrimary);
        btnPickModel.setOnClickListener(v -> showCustomModelSwitcherDialog());
        box.addView(btnPickModel);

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
        styleThemedSpinner(spThink, thinkLabels);
        spThink.setMinimumHeight(dp(42));
        spThink.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        String curPolicy = ConfigManager.getThinkingPolicy(this);
        for (int i = 0; i < thinkPolicies.length; i++) {
            if (thinkPolicies[i].equalsIgnoreCase(curPolicy)) spThink.setSelection(i);
        }
        box.addView(spThink);

        final EditText etThemeJson = makeStyledEdit(theme.toJsonString(), "{ ... }", false);
        etThemeJson.setSingleLine(false);
        etThemeJson.setMinLines(4);
        etThemeJson.setMaxLines(7);
        etThemeJson.setTypeface(Typeface.MONOSPACE);
        etThemeJson.setTextSize(11.5f);
        etThemeJson.setVisibility(View.GONE);

        Button btnAdvThemeToggle = makeActionBtn("自定义外观参数（开发者）", theme.surface, theme.textSecondary);
        btnAdvThemeToggle.setTextSize(11.5f);
        applyBtnHeightSpec(btnAdvThemeToggle, 36, 10, 6);
        LinearLayout.LayoutParams advLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        advLp.setMargins(0, dp(10), 0, dp(4));
        btnAdvThemeToggle.setLayoutParams(advLp);
        btnAdvThemeToggle.setOnClickListener(v -> {
            boolean vis = etThemeJson.getVisibility() == View.VISIBLE;
            etThemeJson.setVisibility(vis ? View.GONE : View.VISIBLE);
            btnAdvThemeToggle.setText(vis ? "自定义外观参数（开发者）" : "收起外观参数");
        });
        box.addView(btnAdvThemeToggle);
        box.addView(etThemeJson);

        final String initialJson = theme.toJsonString().trim();
        showThemedDialog(createThemedDialogBuilder()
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
                    if (!editedJson.equals(initialJson)) {
                        try {
                            ThemeManager.applyPatchAndSave(this, new JSONObject(editedJson));
                        } catch (Exception e) {
                            toastLong("外观参数格式有误，已保留原主题");
                        }
                    }
                    applyTheme();
                    toast("模型与外观设置已生效");
                })
                .setNegativeButton("取消", null));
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
        syncActiveRealtimeApprovalsUi();
        styleOverlayBanners();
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
        CommandCoordinator.reloadActiveSessionIntoMemory(this);
        if (!"chat".equals(activeTab)) switchTab("chat");
        renderActiveHarnessTimeline();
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
            tvTitle.setText((isCur ? "▶ " : "") + s.title);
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
        addBubble(sender, text, isUser, true);
    }

    private void addBubble(String sender, String text, boolean isUser, boolean scroll) {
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

            // 右下角极轻操作行 + 外置记忆引用脚印（参考了 N 条记忆）
            List<DualMemoryVault.MemoryCard> matchedMem = DualMemoryVault.matchReferencedCards(
                    getEffectiveMemoryCardsSnapshot(), associatedUserPrompt + " " + safeText, 3);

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

            View spacer = new View(this);
            spacer.setLayoutParams(new LinearLayout.LayoutParams(0, 1, 1f));
            footRow.addView(spacer);

            final LinearLayout memInlineDrawer = new LinearLayout(this);
            memInlineDrawer.setOrientation(LinearLayout.VERTICAL);
            memInlineDrawer.setVisibility(View.GONE);
            if (!matchedMem.isEmpty()) {
                LinearLayout memFootBtn = new LinearLayout(this);
                memFootBtn.setOrientation(LinearLayout.HORIZONTAL);
                memFootBtn.setBaselineAligned(false);
                memFootBtn.setGravity(Gravity.CENTER_VERTICAL);
                memFootBtn.setPadding(dp(9), dp(4), dp(9), dp(4));
                GradientDrawable mfBg = new GradientDrawable();
                mfBg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY));
                mfBg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
                mfBg.setCornerRadius(dp(99));
                memFootBtn.setBackground(mfBg);

                ImageView ivBm = new ImageView(this);
                ivBm.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.BOOKMARK, 12, textSub));
                LinearLayout.LayoutParams bmlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                bmlp.setMarginEnd(dp(5));
                memFootBtn.addView(ivBm, bmlp);

                final TextView tvFootLabel = new TextView(this);
                tvFootLabel.setText("参考了 " + matchedMem.size() + " 条记忆");
                tvFootLabel.setTextColor(textSub);
                tvFootLabel.setTextSize(11.5f);
                memFootBtn.addView(tvFootLabel);

                ImageView ivChev = new ImageView(this);
                ivChev.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CHEVRON_DOWN, 12, textSub));
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                clp.setMarginStart(dp(4));
                memFootBtn.addView(ivChev, clp);

                footRow.addView(memFootBtn);

                GradientDrawable mdBg = new GradientDrawable();
                mdBg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY));
                mdBg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
                mdBg.setCornerRadius(dp(13));
                memInlineDrawer.setBackground(mdBg);
                memInlineDrawer.setPadding(dp(11), dp(8), dp(11), dp(8));
                LinearLayout.LayoutParams midLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                midLp.topMargin = dp(7);
                memInlineDrawer.setLayoutParams(midLp);

                final int[] activeRemain = {matchedMem.size()};
                for (int i = 0; i < matchedMem.size(); i++) {
                    final DualMemoryVault.MemoryCard card = matchedMem.get(i);
                    if (i > 0) {
                        View div = new View(this);
                        div.setBackgroundColor(ThemeManager.parseColorSafe(theme.border, Color.GRAY));
                        memInlineDrawer.addView(div, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
                    }
                    LinearLayout row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setBaselineAligned(false);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(0, dp(5), 0, dp(5));

                    final TextView tvTxt = new TextView(this);
                    tvTxt.setText(card.text);
                    tvTxt.setTextColor(textPrimary);
                    tvTxt.setTextSize(12f);
                    tvTxt.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    row.addView(tvTxt);

                    final TextView btnVoid = new TextView(this);
                    btnVoid.setText("这条作废");
                    btnVoid.setTextColor(textSub);
                    btnVoid.setTextSize(11f);
                    btnVoid.setPadding(dp(8), dp(4), dp(8), dp(4));
                    GradientDrawable vbBg = new GradientDrawable();
                    vbBg.setColor(ThemeManager.parseColorSafe(theme.bg, Color.WHITE));
                    vbBg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
                    vbBg.setCornerRadius(dp(7));
                    btnVoid.setBackground(vbBg);
                    LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    vlp.setMarginStart(dp(10));
                    btnVoid.setLayoutParams(vlp);

                    final boolean[] voided = {false};
                    btnVoid.setOnClickListener(v -> {
                        voided[0] = !voided[0];
                        if (voided[0]) {
                            tvTxt.setPaintFlags(tvTxt.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
                            tvTxt.setTextColor(textMuted);
                            btnVoid.setText("恢复生效");
                            activeRemain[0] = Math.max(0, activeRemain[0] - 1);
                        } else {
                            tvTxt.setPaintFlags(tvTxt.getPaintFlags() & (~android.graphics.Paint.STRIKE_THRU_TEXT_FLAG));
                            tvTxt.setTextColor(textPrimary);
                            btnVoid.setText("这条作废");
                            activeRemain[0]++;
                        }
                        tvFootLabel.setText("参考了 " + activeRemain[0] + " 条记忆");
                        markMemoryCardStaleAndSync(card, voided[0]);
                    });
                    row.addView(btnVoid);
                    memInlineDrawer.addView(row);
                }

                memFootBtn.setOnClickListener(v -> {
                    boolean open = memInlineDrawer.getVisibility() != View.VISIBLE;
                    memInlineDrawer.setVisibility(open ? View.VISIBLE : View.GONE);
                    ivChev.setRotation(open ? 180f : 0f);
                });
            }

            aiBlock.addView(footRow);
            if (!matchedMem.isEmpty()) {
                aiBlock.addView(memInlineDrawer);
            }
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
        Button btnOk = makeActionBtn("满意定稿", theme.primaryBtnBg, theme.primaryBtnFg);
        btnOk.setTextSize(12f);
        applyBtnHeightSpec(btnOk, 32, 13, 5);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp1.setMarginEnd(dp(8));
        btnOk.setLayoutParams(lp1);
        btnOk.setOnClickListener(v -> {
            actionsRow.removeAllViews();
            TextView pill = makeSemanticStatusPill("已满意定稿", theme.greenSoftHex(), theme.greenTextHex());
            actionsRow.addView(pill);
            TextView undoLink = makeSubtleTextLink("撤销改动");
            LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            ulp.setMarginStart(dp(10));
            undoLink.setLayoutParams(ulp);
            undoLink.setOnClickListener(u -> triggerResultRevert(actionsRow, title, content));
            actionsRow.addView(undoLink);
            toast("已定稿并同步到电脑");
        });

        Button btnDetail = makeActionBtn("看详情", theme.bg, theme.textPrimary);
        btnDetail.setTextSize(12f);
        applyBtnHeightSpec(btnDetail, 32, 11, 5);
        GradientDrawable detBg = new GradientDrawable();
        detBg.setColor(ThemeManager.parseColorSafe(theme.bg, Color.WHITE));
        detBg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY));
        detBg.setCornerRadius(dp(9));
        btnDetail.setBackground(detBg);
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp2.setMarginEnd(dp(8));
        btnDetail.setLayoutParams(lp2);
        btnDetail.setOnClickListener(v -> openResultPreviewPane(title, content));

        TextView btnRevert = makeSubtleTextLink("撤销改动");
        btnRevert.setPadding(dp(8), dp(6), dp(8), dp(6));
        btnRevert.setOnClickListener(v -> triggerResultRevert(actionsRow, title, content));

        actionsRow.addView(btnOk);
        actionsRow.addView(btnDetail);
        actionsRow.addView(btnRevert);
    }

    private void triggerResultRevert(LinearLayout actionsRow, String title, String content) {
        String undoMsg = StateSnapshotManager.undoLast(this);
        actionsRow.removeAllViews();
        TextView pill = makeSemanticStatusPill("已撤回并恢复原稿", theme.amberSoftHex(), theme.amberTextHex());
        actionsRow.addView(pill);
        TextView restore = makeSubtleTextLink("重新应用");
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.setMarginStart(dp(10));
        restore.setLayoutParams(rlp);
        restore.setOnClickListener(v -> {
            populateResultCardActions(actionsRow, title, content);
            toast("已重新应用当前结果");
        });
        actionsRow.addView(restore);
        toast(undoMsg != null && !undoMsg.isEmpty() ? MonoIcons.stripColorEmoji(undoMsg) : "已恢复改动前版本");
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

    private void updateTopConnectionPill() {
        if (btnConnPill == null || tvConnStatus == null || viewConnDot == null || theme == null) return;
        boolean stealth = ConfigManager.isCleanShieldStealthActive(this);
        boolean desktopOnline = !stealth && desktopConnectedCached && ConfigManager.isExoPaired(this);
        boolean usbOnline = desktopOnline && !ConfigManager.getEphemeralUsbHubUrl().isEmpty();
        boolean lanOnline = desktopOnline && !usbOnline;
        RemoteWebChannelManager.Config remoteCfg = stealth ? null : RemoteWebChannelManager.loadConfig(this);
        boolean bgReady = !stealth && BgBrowserRelayController.isBgDisplayReady(this);

        RemoteWebChannelManager.TransportResolution tr =
                RemoteWebChannelManager.resolveActiveTransport(usbOnline, lanOnline, remoteCfg, bgReady);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        if (tr.showPillBorder) {
            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY));
            pillBg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
            pillBg.setCornerRadius(dp(99));
            btnConnPill.setBackground(pillBg);

            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            String dotHex = !tr.dotColorHex.isEmpty() ? tr.dotColorHex : ThemeManager.SEMANTIC_GREEN;
            dotBg.setColor(ThemeManager.parseColorSafe(dotHex, Color.GREEN));
            viewConnDot.setBackground(dotBg);
            viewConnDot.setVisibility(View.VISIBLE);

            tvConnStatus.setText(tr.pillText);
            tvConnStatus.setTextSize(13f);
            tvConnStatus.setTextColor(textPrimary);
        } else {
            btnConnPill.setBackground(null);
            viewConnDot.setVisibility(View.GONE);
            tvConnStatus.setText("随身助理");
            tvConnStatus.setTextSize(14.5f);
            tvConnStatus.setTextColor(textPrimary);
        }
    }

    private void probeDesktopConnectionStatusAsync() {
        if (!ConfigManager.isExoPaired(this) || ConfigManager.isCleanShieldStealthActive(this)) {
            desktopConnectedCached = false;
            updateTopConnectionPill();
            return;
        }
        new Thread(() -> {
            ExoRemoteClient.LiveConnectionProbe probe = ExoRemoteClient.probeLiveConnectionWithAutoHeal(getApplicationContext());
            boolean online = probe != null && "ONLINE".equals(probe.status);
            desktopConnectedCached = online || MobileCompanionServer.hasRecentDesktopContact(60_000L);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                updateTopConnectionPill();
                if (desktopConnectedCached) {
                    syncRemoteMemoryCardsAsync();
                }
            });
        }).start();
    }

    private void showPairConnectDialog() {
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(16));
        scroll.addView(box);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(desktopConnectedCached ? "已连上电脑" : "连上电脑一起用");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(15.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        box.addView(tvTitle);

        TextView tvDesc = new TextView(this);
        String deskName = ConfigManager.getHubDesktopName(this);
        if (desktopConnectedCached) {
            String lastOnline = formatLastOnlineLabel(ConfigManager.getHubLastOnlineAt(this), System.currentTimeMillis());
            tvDesc.setText((deskName.isEmpty() ? "桌面工作台" : deskName)
                    + (lastOnline.isEmpty() ? " · 记忆与文件已共享" : (" · " + lastOnline)));
        } else {
            tvDesc.setText("在电脑端打开桌面工作台，输入下面 6 位配对码或点击一键发起连接，手机和电脑立刻共享记忆与文件。");
        }
        tvDesc.setTextColor(textSub);
        tvDesc.setTextSize(12.5f);
        tvDesc.setLineSpacing(dp(2), 1.0f);
        tvDesc.setPadding(0, dp(6), 0, dp(12));
        box.addView(tvDesc);

        String pairCode = ConfigManager.getOrCreateHubPairCode(this);
        String formattedCode = pairCode.length() == 6
                ? (pairCode.substring(0, 3) + " " + pairCode.substring(3))
                : pairCode;
        TextView tvCode = new TextView(this);
        tvCode.setText(formattedCode);
        tvCode.setTextColor(textPrimary);
        tvCode.setTextSize(24f);
        tvCode.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvCode.setGravity(Gravity.CENTER);
        tvCode.setPadding(dp(14), dp(14), dp(14), dp(14));
        GradientDrawable codeBg = new GradientDrawable();
        codeBg.setColor(surfaceColor);
        codeBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
        codeBg.setCornerRadius(dp(14));
        tvCode.setBackground(codeBg);
        box.addView(tvCode);

        final AlertDialog[] dlgRef = new AlertDialog[1];

        Button btnOneTap = makeActionBtn("请求电脑弹窗确认连接（推荐）", theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(btnOneTap, 42, 12, 8);
        LinearLayout.LayoutParams p1 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        p1.topMargin = dp(12);
        btnOneTap.setLayoutParams(p1);
        btnOneTap.setOnClickListener(v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            startDirectionBApprovalFlow(exoDiscoveredTargetUrl);
        });
        box.addView(btnOneTap);

        LinearLayout subRow = new LinearLayout(this);
        subRow.setOrientation(LinearLayout.HORIZONTAL);
        subRow.setBaselineAligned(false);
        subRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        srlp.topMargin = dp(8);
        subRow.setLayoutParams(srlp);

        addFlexBtn(subRow, "输入电脑 6 位码", theme.surface, theme.textPrimary, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showEnterDesktopSixDigitCodeDialog(exoDiscoveredTargetUrl);
        });
        addFlexBtn(subRow, "怎么连？问 AI", theme.surface, theme.textPrimary, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            askAiHowToConnectPc();
        });
        box.addView(subRow);

        LinearLayout subRow2 = new LinearLayout(this);
        subRow2.setOrientation(LinearLayout.HORIZONTAL);
        subRow2.setBaselineAligned(false);
        subRow2.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams srlp2 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        srlp2.topMargin = dp(6);
        subRow2.setLayoutParams(srlp2);

        addFlexBtn(subRow2, "粘贴配对信息", theme.surface, theme.textSecondary, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            openImportPairingDialog();
        });
        addFlexBtn(subRow2, desktopConnectedCached ? "高级联动面板" : "先单独用", theme.surface, theme.textSecondary, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            if (desktopConnectedCached) {
                switchTab("exo");
            }
        });
        box.addView(subRow2);

        // 出门远程连接（免服务器）区块
        View remoteDiv = new View(this);
        remoteDiv.setBackgroundColor(borderColor);
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 1);
        divLp.topMargin = dp(16);
        divLp.bottomMargin = dp(14);
        box.addView(remoteDiv, divLp);

        LinearLayout remoteCard = makeCard(theme.surface, theme.border, 14);
        remoteCard.setPadding(dp(14), dp(12), dp(14), dp(12));
        LinearLayout.LayoutParams rclp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        remoteCard.setLayoutParams(rclp);

        TextView tvRemoteHead = new TextView(this);
        tvRemoteHead.setText("出门远程连接（免服务器）");
        tvRemoteHead.setTextColor(textPrimary);
        tvRemoteHead.setTextSize(14f);
        tvRemoteHead.setTypeface(null, Typeface.BOLD);
        remoteCard.addView(tvRemoteHead);

        TextView tvRemoteDesc = new TextView(this);
        tvRemoteDesc.setText("贴入电脑 AI 软件自带的官方远程连接地址，出门切 4G 直接借手机正版浏览器免密直连。");
        tvRemoteDesc.setTextColor(textSub);
        tvRemoteDesc.setTextSize(12f);
        tvRemoteDesc.setLineSpacing(dp(2), 1.0f);
        tvRemoteDesc.setPadding(0, dp(4), 0, dp(10));
        remoteCard.addView(tvRemoteDesc);

        final RemoteWebChannelManager.Config curRemote = RemoteWebChannelManager.loadConfig(this);
        final int inputBgColor = ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY);
        final int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        final EditText etRemoteUrl = new EditText(this);
        etRemoteUrl.setText(curRemote.url);
        etRemoteUrl.setHint("https://...");
        etRemoteUrl.setSingleLine(true);
        etRemoteUrl.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        etRemoteUrl.setTextColor(textPrimary);
        etRemoteUrl.setHintTextColor(textMuted);
        etRemoteUrl.setTextSize(12.8f);
        etRemoteUrl.setPadding(dp(10), dp(9), dp(10), dp(9));
        GradientDrawable urlInputBg = new GradientDrawable();
        urlInputBg.setColor(inputBgColor);
        urlInputBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
        urlInputBg.setCornerRadius(dp(10));
        etRemoteUrl.setBackground(urlInputBg);
        remoteCard.addView(etRemoteUrl, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 行内校验提示（默认隐藏；非法/空地址或保存成功时原地清晰反馈）
        final TextView tvUrlValidation = new TextView(this);
        tvUrlValidation.setTextSize(11.5f);
        tvUrlValidation.setPadding(dp(2), dp(5), dp(2), 0);
        tvUrlValidation.setVisibility(View.GONE);
        remoteCard.addView(tvUrlValidation);

        etRemoteUrl.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) {
                tvUrlValidation.setVisibility(View.GONE);
            }
        });

        LinearLayout urlUtilRow = new LinearLayout(this);
        urlUtilRow.setOrientation(LinearLayout.HORIZONTAL);
        urlUtilRow.setBaselineAligned(false);
        urlUtilRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams uurlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        uurlp.topMargin = dp(6);
        urlUtilRow.setLayoutParams(uurlp);

        addFlexBtn(urlUtilRow, "粘贴并识别网址", theme.inputBg, theme.textPrimary, v -> {
            String clip = readClipboardPlainText();
            String extracted = RemoteWebChannelManager.extractFirstValidUrlFromText(clip);
            if (extracted.isEmpty()) {
                tvUrlValidation.setText("剪贴板里没有找到以 https:// 开头的有效远程网址");
                tvUrlValidation.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
                tvUrlValidation.setVisibility(View.VISIBLE);
            } else {
                etRemoteUrl.setText(extracted);
                etRemoteUrl.setSelection(extracted.length());
                tvUrlValidation.setText("已识别并填入远程网址");
                tvUrlValidation.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
                tvUrlValidation.setVisibility(View.VISIBLE);
            }
        });
        remoteCard.addView(urlUtilRow);

        TextView tvPasteTip = new TextView(this);
        tvPasteTip.setText("电脑端复制官方远程链接后直接粘贴");
        tvPasteTip.setTextColor(textMuted);
        tvPasteTip.setTextSize(11.2f);
        tvPasteTip.setPadding(dp(2), dp(4), dp(2), 0);
        remoteCard.addView(tvPasteTip);

        final EditText etRemoteLabel = new EditText(this);
        boolean hasCustomLabel = curRemote.hasValidUrl()
                && curRemote.label != null
                && !curRemote.label.trim().isEmpty()
                && !RemoteWebChannelManager.DEFAULT_LABEL.equals(curRemote.label.trim());
        etRemoteLabel.setText(hasCustomLabel ? curRemote.label.trim() : "");
        etRemoteLabel.setHint("通道名称（选填，默认：远程通道）");
        etRemoteLabel.setSingleLine(true);
        etRemoteLabel.setTextColor(textPrimary);
        etRemoteLabel.setHintTextColor(textMuted);
        etRemoteLabel.setTextSize(12.8f);
        etRemoteLabel.setPadding(dp(10), dp(9), dp(10), dp(9));
        GradientDrawable lblInputBg = new GradientDrawable();
        lblInputBg.setColor(inputBgColor);
        lblInputBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
        lblInputBg.setCornerRadius(dp(10));
        etRemoteLabel.setBackground(lblInputBg);
        LinearLayout.LayoutParams lbllp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lbllp.topMargin = dp(8);
        remoteCard.addView(etRemoteLabel, lbllp);

        final List<RemoteWebChannelManager.BrowserInfo> detectedBrowsers =
                RemoteWebChannelManager.queryCustomTabsBrowsers(this);
        final String[] selectedBrowserPkgHolder = new String[]{curRemote.preferredBrowserPackage};
        final boolean initialRelayActive = curRemote.relayEnabled && BgBrowserRelayController.isBgDisplayReady(this);
        final boolean[] relayEnabledHolder = new boolean[]{initialRelayActive};

        // 后台小屏接管开关（未激活后台副屏时严禁保存为开启，立刻弹回并拉起一步一关向导）
        LinearLayout relayRow = new LinearLayout(this);
        relayRow.setOrientation(LinearLayout.HORIZONTAL);
        relayRow.setBaselineAligned(false);
        relayRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rswlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rswlp.topMargin = dp(10);
        relayRow.setLayoutParams(rswlp);

        TextView tvRelayLabel = new TextView(this);
        tvRelayLabel.setText("在后台小屏接管对话（允许家里电脑回呼手机）");
        tvRelayLabel.setTextColor(textPrimary);
        tvRelayLabel.setTextSize(12.3f);
        tvRelayLabel.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        relayRow.addView(tvRelayLabel);

        final Switch swRelay = new Switch(this);
        swRelay.setChecked(initialRelayActive);
        styleSwitch(swRelay);
        final boolean[] suppressRelaySwitch = new boolean[]{false};
        swRelay.setOnCheckedChangeListener((btnView, checked) -> {
            if (suppressRelaySwitch[0]) return;
            if (checked && !BgBrowserRelayController.isBgDisplayReady(MainActivity.this)) {
                suppressRelaySwitch[0] = true;
                swRelay.setChecked(false);
                suppressRelaySwitch[0] = false;
                relayEnabledHolder[0] = false;
                toast("请先完成后台副屏开启向导");
                showWirelessPairingStepWizard();
                return;
            }
            relayEnabledHolder[0] = checked;
        });
        relayRow.addView(swRelay);
        remoteCard.addView(relayRow);

        TextView tvRelayHint = new TextView(this);
        tvRelayHint.setText("后台副屏未开启时，点「打开远程页」即可直接免密使用。");
        tvRelayHint.setTextColor(textSub);
        tvRelayHint.setTextSize(11.2f);
        tvRelayHint.setPadding(0, dp(2), 0, dp(8));
        remoteCard.addView(tvRelayHint);

        // 专用浏览器选择行（动态列出本机已装浏览器 + 自动推荐）
        LinearLayout browserRow = new LinearLayout(this);
        browserRow.setOrientation(LinearLayout.HORIZONTAL);
        browserRow.setBaselineAligned(false);
        browserRow.setGravity(Gravity.CENTER_VERTICAL);
        browserRow.setPadding(dp(10), dp(8), dp(10), dp(8));
        GradientDrawable browBg = new GradientDrawable();
        browBg.setColor(inputBgColor);
        browBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
        browBg.setCornerRadius(dp(10));
        browserRow.setBackground(browBg);

        TextView tvBrowserTitle = new TextView(this);
        tvBrowserTitle.setText("专用浏览器");
        tvBrowserTitle.setTextColor(textSub);
        tvBrowserTitle.setTextSize(12f);
        tvBrowserTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        browserRow.addView(tvBrowserTitle);

        final TextView tvBrowserValue = new TextView(this);
        String curBrowserDisplay = "自动推荐";
        for (RemoteWebChannelManager.BrowserInfo bi : detectedBrowsers) {
            if (bi.packageName.equals(selectedBrowserPkgHolder[0])) {
                curBrowserDisplay = bi.label;
                break;
            }
        }
        tvBrowserValue.setText(curBrowserDisplay);
        tvBrowserValue.setTextColor(textPrimary);
        tvBrowserValue.setTextSize(12f);
        tvBrowserValue.setSingleLine(true);
        tvBrowserValue.setEllipsize(TextUtils.TruncateAt.END);
        browserRow.addView(tvBrowserValue);

        browserRow.setOnClickListener(v -> {
            final List<String> names = new ArrayList<>();
            final List<String> pkgs = new ArrayList<>();
            names.add("自动推荐（优先本机正版浏览器）");
            pkgs.add("");
            for (RemoteWebChannelManager.BrowserInfo bi : detectedBrowsers) {
                names.add(bi.label + (bi.supportsCustomTabs ? " · 推荐" : ""));
                pkgs.add(bi.packageName);
            }
            int checkedIdx = 0;
            for (int i = 0; i < pkgs.size(); i++) {
                if (pkgs.get(i).equals(selectedBrowserPkgHolder[0])) {
                    checkedIdx = i;
                    break;
                }
            }
            String[] nameArr = names.toArray(new String[0]);
            showThemedDialog(createThemedDialogBuilder()
                    .setTitle("选择远程通道专用浏览器")
                    .setSingleChoiceItems(createThemedSingleChoiceAdapter(nameArr), checkedIdx, (d, which) -> {
                        selectedBrowserPkgHolder[0] = pkgs.get(which);
                        tvBrowserValue.setText(which == 0 ? "自动推荐" : detectedBrowsers.get(which - 1).label);
                        d.dismiss();
                    })
                    .setNegativeButton("取消", null));
        });
        remoteCard.addView(browserRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        // 按钮行：保存通道 / 打开远程页
        LinearLayout remoteBtnRow = new LinearLayout(this);
        remoteBtnRow.setOrientation(LinearLayout.HORIZONTAL);
        remoteBtnRow.setBaselineAligned(false);
        remoteBtnRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rblp.topMargin = dp(10);
        remoteBtnRow.setLayoutParams(rblp);

        addFlexBtn(remoteBtnRow, "保存通道", theme.bg, theme.textPrimary, v -> {
            String rawUrl = etRemoteUrl.getText().toString().trim();
            String label = resolveRemoteChannelLabel(etRemoteLabel.getText().toString());
            if (rawUrl.isEmpty()) {
                if (RemoteWebChannelManager.loadConfig(this).hasValidUrl()) {
                    RemoteWebChannelManager.clearConfig(this);
                    updateTopConnectionPill();
                    refreshDrawerData();
                    tvUrlValidation.setText("已清空远程通道配置");
                    tvUrlValidation.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
                    tvUrlValidation.setVisibility(View.VISIBLE);
                } else {
                    tvUrlValidation.setText("请先贴入以 https:// 开头的有效远程网址");
                    tvUrlValidation.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
                    tvUrlValidation.setVisibility(View.VISIBLE);
                }
                return;
            }
            String validUrl = RemoteWebChannelManager.sanitizeAndValidateUrl(rawUrl);
            if (validUrl.isEmpty()) {
                tvUrlValidation.setText("网址格式无效：请输入以 https:// 开头的官方远程链接");
                tvUrlValidation.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
                tvUrlValidation.setVisibility(View.VISIBLE);
                return;
            }
            boolean safeRelay = relayEnabledHolder[0] && BgBrowserRelayController.isBgDisplayReady(this);
            RemoteWebChannelManager.saveConfig(
                    this, validUrl, label, safeRelay, selectedBrowserPkgHolder[0]);
            updateTopConnectionPill();
            refreshDrawerData();
            tvUrlValidation.setText("已保存");
            tvUrlValidation.setTextColor(ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY));
            tvUrlValidation.setVisibility(View.VISIBLE);
            toast("已保存远程通道");
        });

        addFlexBtn(remoteBtnRow, "打开远程页", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            String rawUrl = etRemoteUrl.getText().toString().trim();
            String validUrl = RemoteWebChannelManager.sanitizeAndValidateUrl(rawUrl);
            if (validUrl.isEmpty()) {
                tvUrlValidation.setText(rawUrl.isEmpty()
                        ? "请先贴入以 https:// 开头的有效远程网址"
                        : "网址格式无效：请输入以 https:// 开头的官方远程链接");
                tvUrlValidation.setTextColor(ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED));
                tvUrlValidation.setVisibility(View.VISIBLE);
                return;
            }
            String label = resolveRemoteChannelLabel(etRemoteLabel.getText().toString());
            boolean safeRelay = relayEnabledHolder[0] && BgBrowserRelayController.isBgDisplayReady(this);
            RemoteWebChannelManager.saveConfig(
                    this, validUrl, label, safeRelay, selectedBrowserPkgHolder[0]);
            updateTopConnectionPill();
            refreshDrawerData();
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            boolean opened = RemoteWebChannelManager.openInCustomTab(
                    this, validUrl, theme.isDark, selectedBrowserPkgHolder[0]);
            if (!opened) {
                toastLong("未能拉起本机浏览器，请检查系统浏览器设置");
            }
        });
        remoteCard.addView(remoteBtnRow);
        box.addView(remoteCard);

        dlgRef[0] = showThemedDialog(createThemedDialogBuilder()
                .setView(scroll));
    }

    private void buildPlusSheet() {
        if (plusSheet == null || theme == null) return;
        plusSheet.removeAllViews();
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        Object[][] tiles = {
                {MonoIcons.Icon.CAMERA, "拍图传电脑"},
                {MonoIcons.Icon.IMAGE, "选相册"},
                {MonoIcons.Icon.FILE, "传文件"},
                {MonoIcons.Icon.BOOKMARK, "随手暂存"}
        };
        for (int i = 0; i < tiles.length; i++) {
            final int idx = i;
            MonoIcons.Icon ic = (MonoIcons.Icon) tiles[i][0];
            String title = (String) tiles[i][1];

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
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i < tiles.length - 1) tlp.setMarginEnd(dp(8));
            tile.setLayoutParams(tlp);

            ImageView iv = new ImageView(this);
            iv.setImageDrawable(MonoIcons.create(this, ic, 18, textSub));
            tile.addView(iv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView tv = new TextView(this);
            tv.setText(title);
            tv.setTextColor(textSub);
            tv.setTextSize(11.5f);
            tv.setGravity(Gravity.CENTER);
            tv.setPadding(0, dp(6), 0, 0);
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            tile.addView(tv, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            tile.setOnClickListener(v -> {
                setPlusSheetOpen(false);
                if (idx == 0) {
                    if (!desktopConnectedCached && !ConfigManager.isExoPaired(this)) {
                        removeWelcomeCardIfPresent();
                        showPhotoNeedPcPromptCard();
                    } else if (!desktopConnectedCached) {
                        toastLong("电脑当前未在线，拍照后可改发给手机模型或先检查电脑连接");
                        removeWelcomeCardIfPresent();
                        showPhotoNeedPcPromptCard();
                    } else {
                        launchCameraCapture(CAMERA_MODE_EXO);
                    }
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
        boolean listening = UniversalVoiceEngine.isListening();

        int bgColor = listening
                ? ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN)
                : ThemeManager.parseColorSafe(theme.primaryBtnBg, Color.BLACK);
        int fgColor = listening
                ? Color.WHITE
                : ThemeManager.parseColorSafe(theme.primaryBtnFg, Color.WHITE);

        GradientDrawable pill = new GradientDrawable();
        pill.setColor(bgColor);
        pill.setCornerRadius(dp(20));
        btnVoiceSend.setBackground(pill);

        if (hasContent && !listening) {
            ivVoiceSendIcon.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.SEND_UP, 17, fgColor));
            tvVoiceSendLabel.setVisibility(View.GONE);
            btnVoiceSend.setPadding(dp(11), dp(8), dp(11), dp(8));
        } else if (listening) {
            ivVoiceSendIcon.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.MIC, 16, fgColor));
            tvVoiceSendLabel.setVisibility(View.VISIBLE);
            tvVoiceSendLabel.setText("松开发送");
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
                .setTitle("记一条随手暂存")
                .setView(box)
                .setPositiveButton("存下", (d, w) -> {
                    String topic = etTopic.getText().toString().trim();
                    String note = etNote.getText().toString().trim();
                    if (!topic.isEmpty()) {
                        DualMemoryVault.addPocketItem(this, "errand", topic, note, 24);
                        refreshDrawerData();
                        toast("已存入随手暂存");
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

        // 段 1：随手暂存
        drawerTempCount = addDrawerSectionHeader(body, "随手暂存", "0 项", false);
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
        List<DualMemoryVault.MemoryCard> local = DualMemoryVault.loadHumanMemoryCards(this);
        if (cachedMemoryCards.isEmpty()) {
            return local;
        }
        return DualMemoryVault.mergeLocalAndRemoteCards(local, cachedMemoryCards);
    }

    private void syncRemoteMemoryCardsAsync() {
        if (!ConfigManager.isExoPaired(this) || ConfigManager.isCleanShieldStealthActive(this)) {
            memorySyncedWithDesktop = false;
            return;
        }
        new Thread(() -> {
            ExoRemoteClient.MemoryCardsSyncResult res = ExoRemoteClient.fetchExoskeletonMemoryCards(getApplicationContext());
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (res != null && res.ok) {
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

    private void markMemoryCardStaleAndSync(DualMemoryVault.MemoryCard card, boolean stale) {
        if (card == null) return;
        DualMemoryVault.markMemoryCardStale(this, card.id, card.text, stale);
        long now = System.currentTimeMillis();
        for (int i = 0; i < cachedMemoryCards.size(); i++) {
            DualMemoryVault.MemoryCard cur = cachedMemoryCards.get(i);
            if (cur == null) continue;
            boolean samePath = !card.remotePath.isEmpty() && card.remotePath.equals(cur.remotePath);
            boolean sameId = !card.id.isEmpty() && card.id.equals(cur.id);
            boolean sameText = !card.text.isEmpty() && card.text.equals(cur.text);
            if (samePath || sameId || sameText) {
                cachedMemoryCards.set(i, cur.withStale(stale, now));
            }
        }
        refreshDrawerData();
        toast(stale ? "已标为过时，之后不再沿用" : "已恢复该条记忆");
        if (card.isDesktopCortexCard()
                && ConfigManager.isExoPaired(this)
                && !ConfigManager.isCleanShieldStealthActive(this)) {
            final String remotePath = card.remotePath;
            final String cardId = card.id;
            final String cardText = card.text;
            new Thread(() -> ExoRemoteClient.syncMemoryCardMarkStale(
                    getApplicationContext(), remotePath, cardId, cardText, stale)).start();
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
        if (drawerRemoteShortcutRow != null) {
            RemoteWebChannelManager.Config rc = RemoteWebChannelManager.loadConfig(this);
            if (rc.hasValidUrl()) {
                if (tvDrawerRemoteLabel != null) {
                    tvDrawerRemoteLabel.setText("打开远程页 · " + rc.effectiveLabel());
                }
                drawerRemoteShortcutRow.setVisibility(View.VISIBLE);
            } else {
                drawerRemoteShortcutRow.setVisibility(View.GONE);
            }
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
            tvStale.setOnClickListener(v -> markMemoryCardStaleAndSync(card, !card.stale));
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
        currentPreviewTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "成品预览";
        currentPreviewBody = content != null ? content : "";
        currentPreviewSummary = "已在电脑保留改前快照，不满意随时可撤回恢复原稿。";
        rightPreviewOpen = true;
        applySplitPaneLayout(true);
    }

    private void renderResultPreviewIntoSidePane() {
        if (layoutTabPanel == null || theme == null) return;
        if (tvPreviewTitle != null) {
            tvPreviewTitle.setText(currentPreviewTitle.isEmpty() ? "成品预览" : currentPreviewTitle);
        }
        layoutTabPanel.removeAllViews();

        LinearLayout docCard = makeCard(theme.bg, theme.border, 14);
        LinearLayout mdBox = new LinearLayout(this);
        mdBox.setOrientation(LinearLayout.VERTICAL);
        mdBox.setPadding(0, dp(2), 0, dp(4));
        MarkdownRenderer.renderInto(this, mdBox,
                currentPreviewBody.isEmpty() ? "暂无待预览成品，在对话中点「看详情」即可在此展开查看。" : currentPreviewBody,
                theme, 13f, theme.textPrimary);
        docCard.addView(mdBox);
        layoutTabPanel.addView(docCard);

        LinearLayout noteCard = makeCard(theme.bg, theme.border, 14);
        TextView tvNt = new TextView(this);
        tvNt.setText("改动留档说明");
        tvNt.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvNt.setTextSize(13f);
        tvNt.setTypeface(null, Typeface.BOLD);
        noteCard.addView(tvNt);

        TextView tvNd = new TextView(this);
        tvNd.setText(currentPreviewSummary.isEmpty()
                ? "关键改动均留有回退点，不满意可一键撤回。" : currentPreviewSummary);
        tvNd.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvNd.setTextSize(12f);
        tvNd.setPadding(0, dp(4), 0, dp(10));
        noteCard.addView(tvNd);

        LinearLayout footRow = new LinearLayout(this);
        footRow.setOrientation(LinearLayout.HORIZONTAL);
        footRow.setBaselineAligned(false);
        footRow.setGravity(Gravity.CENTER_VERTICAL);
        addFlexBtn(footRow, "满意定稿", theme.primaryBtnBg, theme.primaryBtnFg, v -> toast("已定稿并同步"));
        addFlexBtn(footRow, "撤销改动", theme.surface, theme.textPrimary, v -> {
            String msg = StateSnapshotManager.undoLast(this);
            toast(MonoIcons.stripColorEmoji(msg));
        });
        noteCard.addView(footRow);
        layoutTabPanel.addView(noteCard);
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

    private void renderShareIntakeCard(String title, String preview, String fullText, String imageB64) {
        if (shareIntakeContainer == null || theme == null) return;
        shareIntakeContainer.removeAllViews();
        shareIntakeContainer.setVisibility(View.VISIBLE);

        LinearLayout card = makeCard(theme.surface, theme.border, 16);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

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
        ivClose.setOnClickListener(v -> {
            shareIntakeContainer.removeAllViews();
            shareIntakeContainer.setVisibility(View.GONE);
        });
        head.addView(ivClose, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        card.addView(head);

        TextView tvPrev = new TextView(this);
        tvPrev.setText(preview);
        tvPrev.setTextColor(textSub);
        tvPrev.setTextSize(12.2f);
        tvPrev.setPadding(0, dp(6), 0, dp(10));
        card.addView(tvPrev);

        LinearLayout btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setBaselineAligned(false);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);

        addFlexBtn(btnRow, "存进记忆", theme.bg, theme.textPrimary, v -> {
            String noteText = (fullText != null && !fullText.isEmpty()) ? fullText : preview;
            DualMemoryVault.appendDreamingMemory(this, "share", "分享收藏", noteText, true);
            refreshDrawerData();
            shareIntakeContainer.removeAllViews();
            shareIntakeContainer.setVisibility(View.GONE);
            toast("已存进我的记忆");
        });
        addFlexBtn(btnRow, "发到电脑", theme.bg, theme.textPrimary, v -> {
            shareIntakeContainer.removeAllViews();
            shareIntakeContainer.setVisibility(View.GONE);
            if (imageB64 != null && !imageB64.isEmpty()) {
                promptNoteAndSendToExo(imageB64, "系统分享图片");
            } else {
                CommandCoordinator.dispatchAsync(this, "把这段内容同步发到电脑：" + fullText, false);
            }
        });
        addFlexBtn(btnRow, "帮我处理", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            shareIntakeContainer.removeAllViews();
            shareIntakeContainer.setVisibility(View.GONE);
            if (imageB64 != null && !imageB64.isEmpty()) {
                CommandCoordinator.dispatchMultimodalAsync(this, "帮我看看这张分享过来的图并整理要点", imageB64, null, false);
            } else {
                CommandCoordinator.dispatchAsync(this, "帮我整理并处理这条分享内容：\n" + fullText, false);
            }
        });
        card.addView(btnRow);
        shareIntakeContainer.addView(card);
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
