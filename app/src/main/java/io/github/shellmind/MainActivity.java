package io.github.shellmind;

import android.Manifest;
import android.animation.Animator;
import android.animation.AnimatorListenerAdapter;
import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.BatteryManager;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Outline;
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
import android.view.ViewOutlineProvider;
import android.view.Window;
import android.view.WindowManager;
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

    private final WirelessPairingWizardDialog wirelessPairingWizardDialog = new WirelessPairingWizardDialog(this);
    private final ModelApiSettingsDialog modelApiSettingsDialog = new ModelApiSettingsDialog(this);
    private final AgentHostSwitcherDialog agentHostSwitcherDialog = new AgentHostSwitcherDialog(this);
    private final DesktopFilesBrowserDialog desktopFilesBrowserDialog = new DesktopFilesBrowserDialog(this);
    private final PairConnectDialogController pairConnectDialogController = new PairConnectDialogController(this);
    private final MainDrawerController mainDrawerController = new MainDrawerController(this);
    private final RightDrawerController rightDrawerController = new RightDrawerController(this);
    private final PocketAndMemoryDialogController pocketAndMemoryDialogController = new PocketAndMemoryDialogController(this);
    private final NotificationAndScheduleDialogController notificationAndScheduleDialogController =
            new NotificationAndScheduleDialogController(this);
    private final QuickScenesDialogController quickScenesDialogController =
            new QuickScenesDialogController(this);
    private final EnhancedShareAndVisualController enhancedShareAndVisualController =
            new EnhancedShareAndVisualController(this);
    private final LegacyModuleTabsController legacyModuleTabsController =
            new LegacyModuleTabsController(this);
    private final ExoDesktopPanelController exoDesktopPanelController =
            new ExoDesktopPanelController(this);
    private final ChatTimelineCardRenderer chatTimelineCardRenderer =
            new ChatTimelineCardRenderer(this);
    private LinearLayout quickScenesStripHost;
    private boolean quickScenesStripExpanded = false;

    static final String ACCESS_MODE_LABEL_STANDARD = "高危先问我";
    static final String ACCESS_MODE_LABEL_FULL = "直接放行";

    static String formatAccessModePlainLabel(HarnessV2Contracts.AccessMode mode) {
        return mode == HarnessV2Contracts.AccessMode.FULL_ACCESS
                ? ACCESS_MODE_LABEL_FULL
                : ACCESS_MODE_LABEL_STANDARD;
    }

    static final String EXTRA_OPEN_SPACE_KIND = "sm_open_space_kind";
    static final String EXTRA_OPEN_HOST_ID = "sm_open_host_id";
    static final String EXTRA_OPEN_SESSION_ID = "sm_open_session_id";
    static final String EXTRA_OPEN_WORKSPACE_DIR = "sm_open_workspace_dir";
    static final String EXTRA_OPEN_TITLE = "sm_open_title";

    static final String BACK_EXIT_TOAST_TEXT = "再划一次退出 ShellMind";
    static final String DRAFT_SAVED_TOAST_TEXT = "草稿已暂存，点顶部第 1 条即可继续";
    static final long DOUBLE_BACK_EXIT_WINDOW_MS = 2000L;

    enum StageMode {
        TAB_ROOT,
        LOCAL_CHAT,
        REMOTE_CHAT,
        ROOM_CHAT
    }

    enum BackAction {
        CLOSE_OVERLAY,
        OPEN_DRAWER,
        EXIT_CHAT_TO_MESSAGES,
        SWITCH_TO_MESSAGES_TAB,
        PROMPT_DOUBLE_BACK_EXIT,
        EXIT_APP
    }

    static Intent createOpenDirectSessionIntent(Context ctx, RemoteCodexChat.Target target) {
        Intent intent = new Intent(ctx, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        intent.putExtra(EXTRA_OPEN_SPACE_KIND, RecentSpacesStore.SpaceKind.DIRECT_HOST.wire);
        if (target != null) {
            intent.putExtra(EXTRA_OPEN_HOST_ID, target.hostId);
            intent.putExtra(EXTRA_OPEN_SESSION_ID, target.session);
            intent.putExtra(EXTRA_OPEN_WORKSPACE_DIR, target.workspace);
            intent.putExtra(EXTRA_OPEN_TITLE, target.title);
        }
        return intent;
    }

    static Intent createOpenRoomIntent(Context ctx, String workspaceDir, String title) {
        Intent intent = new Intent(ctx, MainActivity.class);
        intent.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        String dir = workspaceDir == null ? "" : workspaceDir.trim();
        RecentSpacesStore.SpaceKind kind = "@all".equals(dir)
                ? RecentSpacesStore.SpaceKind.GLOBAL_ROOM
                : RecentSpacesStore.SpaceKind.PROJECT_ROOM;
        intent.putExtra(EXTRA_OPEN_SPACE_KIND, kind.wire);
        intent.putExtra(EXTRA_OPEN_WORKSPACE_DIR, dir);
        if (title != null && !title.trim().isEmpty()) {
            intent.putExtra(EXTRA_OPEN_TITLE, title.trim());
        }
        return intent;
    }

    /**
     * 方案 B 统一侧滑/返回状态机（纯 JVM 可单测）：
     * 层级 1：关闭子浮层（快切面板 / 嵌入式聊天内子浮层 / 抽屉 / + 栏 / 右预览）；
     * 层级 2：任一活跃会话（随身 / 电脑原会话 / 群聊）在手机单栏态展开全局左侧栏，平板双栏态无损回消息列表；
     * 层级 3：「百宝箱」/「我的」Tab 回到 Tab 0「消息」；
     * 层级 4：已在 Tab 0「消息」根视图 -> 2 秒内再划一次退出应用。
     */
    static BackAction resolveUnifiedBackAction(
            boolean hasQuickSwitcher,
            boolean hasEmbeddedInnerOverlay,
            boolean drawerOpen,
            boolean plusSheetOpen,
            boolean rightPreviewOpen,
            StageMode stageMode,
            String activeNavTab,
            long nowMs,
            long lastExitPromptMs
    ) {
        return resolveUnifiedBackAction(
                hasQuickSwitcher, hasEmbeddedInnerOverlay, drawerOpen, plusSheetOpen, rightPreviewOpen,
                false, stageMode, activeNavTab, nowMs, lastExitPromptMs);
    }

    static BackAction resolveUnifiedBackAction(
            boolean hasQuickSwitcher,
            boolean hasEmbeddedInnerOverlay,
            boolean drawerOpen,
            boolean plusSheetOpen,
            boolean rightPreviewOpen,
            boolean dualPane,
            StageMode stageMode,
            String activeNavTab,
            long nowMs,
            long lastExitPromptMs
    ) {
        if (hasQuickSwitcher || hasEmbeddedInnerOverlay || drawerOpen || plusSheetOpen || rightPreviewOpen) {
            return BackAction.CLOSE_OVERLAY;
        }
        if (stageMode != null && stageMode != StageMode.TAB_ROOT) {
            return BackAction.EXIT_CHAT_TO_MESSAGES;
        }
        if (!MobileRedesignViews.TAB_MESSAGES.equals(MobileRedesignViews.normalizeNavTab(activeNavTab))) {
            return BackAction.SWITCH_TO_MESSAGES_TAB;
        }
        if (lastExitPromptMs > 0L && nowMs >= lastExitPromptMs
                && (nowMs - lastExitPromptMs) <= DOUBLE_BACK_EXIT_WINDOW_MS) {
            return BackAction.EXIT_APP;
        }
        return BackAction.PROMPT_DOUBLE_BACK_EXIT;
    }

    /** 仅在具体会话页（随身/电脑单聊/群聊）且手机单栏态允许侧滑或点击打开左侧抽屉；在首页会话列表等 TAB_ROOT 一级页面禁止套娃滑出。 */
    static boolean shouldAllowMobileDrawerInStage(StageMode stageMode, boolean dualPane) {
        return !dualPane && stageMode != null && stageMode != StageMode.TAB_ROOT;
    }

    /** 手机单栏态在任意会话内向右水平滑动（避开横向滚动区）展开全局左侧栏。 */
    static boolean shouldTriggerSwipeOpenDrawer(
            boolean drawerOpen,
            boolean dualPane,
            boolean insideHorizontalScrollable,
            float dxPx,
            float dyPx,
            int thresholdPx
    ) {
        if (drawerOpen || dualPane || insideHorizontalScrollable) return false;
        int minDx = Math.max(1, thresholdPx);
        return dxPx > minDx && dxPx > Math.abs(dyPx) * 1.20f;
    }

    static boolean shouldTriggerSwipeOpenDrawer(
            StageMode stageMode,
            boolean drawerOpen,
            boolean dualPane,
            boolean insideHorizontalScrollable,
            float dxPx,
            float dyPx,
            int thresholdPx
    ) {
        if (!shouldAllowMobileDrawerInStage(stageMode, dualPane)) return false;
        return shouldTriggerSwipeOpenDrawer(drawerOpen, dualPane, insideHorizontalScrollable, dxPx, dyPx, thresholdPx);
    }

    /** 手机单栏态在具体会话内向左水平滑动（避开横向滚动区与首页列表）从右侧拉出工作栏。 */
    static boolean shouldTriggerSwipeOpenRightDrawer(
            StageMode stageMode,
            boolean leftDrawerOpen,
            boolean rightDrawerOpen,
            boolean dualPane,
            boolean insideHorizontalScrollable,
            float dxPx,
            float dyPx,
            int thresholdPx
    ) {
        if (!shouldAllowMobileDrawerInStage(stageMode, dualPane)) return false;
        if (leftDrawerOpen || rightDrawerOpen || insideHorizontalScrollable) return false;
        int minDx = Math.max(1, thresholdPx);
        return dxPx < -minDx && Math.abs(dxPx) > Math.abs(dyPx) * 1.20f;
    }

    /** 计算跟手拉出/推回左侧栏的实时进度 [0f, 1f]。 */
    static float computeInteractiveDrawerProgress(boolean opening, float dxPx, float drawerWidthPx) {
        float width = Math.max(1f, drawerWidthPx);
        float raw = opening ? (dxPx / width) : (1f + (dxPx / width));
        return Math.max(0f, Math.min(1f, raw));
    }

    /** 计算跟手拉出/推回右侧工作栏的实时进度 [0f, 1f]（左拉 dx<0 打开，右推 dx>0 收起）。 */
    static float computeInteractiveRightDrawerProgress(boolean opening, float dxPx, float drawerWidthPx) {
        return computeInteractiveDrawerProgress(opening, -dxPx, drawerWidthPx);
    }

    /** 松手吸附判定：拉出超过 12%（约 36dp）或同向轻甩即可直接展开，屏幕中间短划也顺手；明显往回拉才取消。 */
    static boolean shouldSettleDrawerOpen(boolean opening, float progress, float velocityXPxPerSec) {
        if (opening) {
            if (velocityXPxPerSec <= -240f && progress < 0.45f) return false;
            return progress >= 0.12f || (progress > 0.04f && velocityXPxPerSec >= 220f);
        }
        if (velocityXPxPerSec >= 240f && progress > 0.55f) return true;
        return !(progress <= 0.88f || (progress < 0.96f && velocityXPxPerSec <= -220f));
    }

    /** 右侧栏松手吸附判定（与左侧栏方向镜像对称）。 */
    static boolean shouldSettleRightDrawerOpen(boolean opening, float progress, float velocityXPxPerSec) {
        return shouldSettleDrawerOpen(opening, progress, -velocityXPxPerSec);
    }

    /** 空白欢迎态以外收起输入框上方与百宝箱重复的固定快捷胶囊，把手机聊天视野留给对话流。 */
    static boolean shouldShowAssistantQuickChips(int timelineEventCount) {
        return timelineEventCount <= 0;
    }

    UnifiedHarnessShellController harnessShellController;
    final UnifiedSessionDrawerController unifiedSessionDrawerController = new UnifiedSessionDrawerController();
    UnifiedSessionDrawerController.FilterTab activeUnifiedDrawerFilter = UnifiedSessionDrawerController.FilterTab.ALL;
    LinearLayout unifiedDrawerSessionHost;
    private final DualSpeedGroupTimelineView.ApprovalLedger inlinePolicyApprovalLedger =
            new DualSpeedGroupTimelineView.ApprovalLedger();
    private boolean syncingDrawerFromShell = false;
    private boolean applyingRestoredDraft = false;
    private boolean syncingSpaceFromRoomDialog = false;
    private ProjectRoomDialog activeProjectRoomDialog = null;
    private RemoteConversationPane activeEmbeddedRemotePane = null;
    private android.app.Dialog activeQuickSwitcherDialog = null;
    private StageMode activeStageMode = StageMode.TAB_ROOT;
    private long lastBackExitPromptMs = 0L;
    private Object onBackInvokedCallbackObj = null;
    private boolean recentSpacesRefreshScheduled = false;
    private final Runnable recentSpacesRefreshRunnable = () -> {
        recentSpacesRefreshScheduled = false;
        if (!isFinishing() && !isDestroyed() && this.activeStageMode == StageMode.TAB_ROOT
                && MobileRedesignViews.TAB_MESSAGES.equals(this.activeNavTab)) {
            refreshRedesignChromeAndPages();
        }
    };
    private final RecentSpacesStore.Listener recentSpacesListener = () -> {
        if (isFinishing() || isDestroyed()) return;
        if (this.activeStageMode != StageMode.TAB_ROOT
                || !MobileRedesignViews.TAB_MESSAGES.equals(this.activeNavTab)) {
            return;
        }
        android.view.View anchor = getWindow() != null ? getWindow().getDecorView() : null;
        if (anchor != null) {
            if (!recentSpacesRefreshScheduled) {
                recentSpacesRefreshScheduled = true;
                anchor.post(recentSpacesRefreshRunnable);
            }
        } else {
            new android.os.Handler(android.os.Looper.getMainLooper()).post(recentSpacesRefreshRunnable);
        }
    };
    private volatile boolean remoteConversationPaneOpen = false;
    private volatile boolean bgVirtualDisplayTaskActive = false;
    private volatile boolean pendingPreserveRouteAfterModelSave = false;
    private volatile String routeModeBeforeModelDialog = MobileRedesignViews.ROUTE_AUTO;
    private volatile String lastSubmittedUserDraft = "";
    private boolean edgeSwipeConsumed = false;
    private final java.util.concurrent.atomic.AtomicInteger drawerSearchGen =
            new java.util.concurrent.atomic.AtomicInteger(0);
    private final Runnable drawerSearchDebounceRunnable = this::runDrawerSearchAsyncNow;

    /**
     * 待人工确认交互卡（内联策略审批 / 凭证录入 / 高危命令确认）统一生命周期注册表：
     * 1) 切深浅主题重绘时间线后，自动用新主题把所有未决交互卡安全重绑回消息流底部，绝不因 removeAllViews 挂死后台线程 3~5 分钟；
     * 2) onDestroy() 释放锁前显式写入拒绝/取消结果再 countDown，绝不让唤醒线程按默认通过继续执行。
     */
    static final class PendingApprovalLatchRegistry {
        static final class Entry {
            final CountDownLatch latch;
            final Runnable onForceCancel;
            final Runnable reattachCardUi;
            final AtomicBoolean resolved = new AtomicBoolean(false);

            Entry(CountDownLatch latch, Runnable onForceCancel, Runnable reattachCardUi) {
                this.latch = latch;
                this.onForceCancel = onForceCancel;
                this.reattachCardUi = reattachCardUi;
            }

            void markResolved() {
                resolved.set(true);
            }

            boolean isPending() {
                return !resolved.get() && latch != null && latch.getCount() > 0;
            }
        }

        private final List<Entry> entries = new CopyOnWriteArrayList<>();

        void register(Entry entry) {
            if (entry != null) entries.add(entry);
        }

        void unregister(Entry entry) {
            if (entry != null) {
                entry.markResolved();
                entries.remove(entry);
            }
        }

        int size() {
            return entries.size();
        }

        void reattachAllPendingCards() {
            for (Entry e : entries) {
                if (e != null && e.isPending() && e.reattachCardUi != null) {
                    try {
                        e.reattachCardUi.run();
                    } catch (Throwable ignored) {}
                }
            }
        }

        void cancelAllAndRelease() {
            List<Entry> snapshot = new ArrayList<>(entries);
            entries.clear();
            for (Entry e : snapshot) {
                if (e == null) continue;
                if (e.resolved.compareAndSet(false, true)) {
                    if (e.onForceCancel != null) {
                        try {
                            e.onForceCancel.run();
                        } catch (Throwable ignored) {}
                    }
                    if (e.latch != null) {
                        e.latch.countDown();
                    }
                }
            }
        }
    }

    private final PendingApprovalLatchRegistry pendingApprovalRegistry = new PendingApprovalLatchRegistry();

    /** 填写本地模型密钥后不再把路由强行锁死为 local_only：若原为 prefer_exo 则保留，原为 local_only 则尊重用户选择，否则保持 auto。 */
    static String resolveRouteModeAfterSavingLocalKey(String previousRouteMode, boolean hasPairedDesktop) {
        String prev = MobileRedesignViews.normalizeRouteModeKey(previousRouteMode);
        if (MobileRedesignViews.ROUTE_PREFER_EXO.equals(prev)) {
            return MobileRedesignViews.ROUTE_PREFER_EXO;
        }
        if (MobileRedesignViews.ROUTE_LOCAL_ONLY.equals(prev)) {
            return MobileRedesignViews.ROUTE_LOCAL_ONLY;
        }
        return MobileRedesignViews.ROUTE_AUTO;
    }

    /** 仅当后台虚拟副屏或后台应用操作真实在执行时才亮「后台隐身副屏执行中」，纯文字思考绝不触发假卡片。 */
    static boolean resolveRealBgStealthTaskActive(
            boolean agentLoopRunning,
            boolean bgAppActionActive,
            int activeBgDisplayId,
            boolean bgDisplayReady
    ) {
        if (!agentLoopRunning) return false;
        if (bgAppActionActive) return true;
        return bgDisplayReady && activeBgDisplayId > 0;
    }

    /** 诚实判定当前助理聊天画布是否处于用户可见前台（避免在其他 Tab 或全屏弹窗盖住时误吞通知）。 */
    static boolean computeChatPaneVisible(
            String activeNavTab,
            boolean projectRoomDialogShowing,
            boolean remoteConversationPaneShowing,
            boolean mobileDrawerOpen,
            boolean rightPreviewCoveringChat
    ) {
        return computeChatPaneVisible(
                StageMode.LOCAL_CHAT, activeNavTab, projectRoomDialogShowing,
                remoteConversationPaneShowing, mobileDrawerOpen, rightPreviewCoveringChat);
    }

    static boolean computeChatPaneVisible(
            StageMode stageMode,
            String activeNavTab,
            boolean projectRoomDialogShowing,
            boolean remoteConversationPaneShowing,
            boolean mobileDrawerOpen,
            boolean rightPreviewCoveringChat
    ) {
        if (stageMode != StageMode.LOCAL_CHAT) {
            return false;
        }
        if (!MobileRedesignViews.TAB_MESSAGES.equals(MobileRedesignViews.normalizeNavTab(activeNavTab))) {
            return false;
        }
        if (projectRoomDialogShowing || remoteConversationPaneShowing) {
            return false;
        }
        return !mobileDrawerOpen && !rightPreviewCoveringChat;
    }

    /** 避开横向滑动容器与 Android 10+ 全面屏系统侧滑返回热区的左边缘抽屉追踪判定。 */
    static boolean shouldTrackEdgeDrawerOpen(
            boolean drawerOpen,
            float startX,
            int systemGestureLeftPx,
            int edgeBandPx,
            boolean insideHorizontalScrollable
    ) {
        if (drawerOpen || insideHorizontalScrollable) return false;
        if (edgeBandPx <= 0) return false;
        if (systemGestureLeftPx > 0) {
            return startX >= systemGestureLeftPx && startX <= (systemGestureLeftPx + edgeBandPx);
        }
        return startX >= 0f && startX <= edgeBandPx;
    }

    /** 发送前校验：无内容或当前已有任务执行中（非 /doctor）时拒绝发包并保留用户草稿与附件。 */
    static boolean shouldAllowWorkbenchSendAndClearDraft(String text, boolean hasMedia, boolean agentLoopRunning) {
        String clean = text == null ? "" : text.trim();
        if (clean.isEmpty() && !hasMedia) return false;
        if (("/doctor".equalsIgnoreCase(clean) || "\uFF0Fdoctor".equalsIgnoreCase(clean)) && !hasMedia) {
            return true;
        }
        return !agentLoopRunning;
    }

    static String resolvePreservedOriginalPrompt(String originalText, String lastSubmittedDraft) {
        if (originalText != null && !originalText.trim().isEmpty()) {
            return originalText.trim();
        }
        return lastSubmittedDraft != null ? lastSubmittedDraft.trim() : "";
    }

    void runInsideRoomDialogSpaceSync(Runnable action) {
        if (action == null) return;
        boolean prev = syncingSpaceFromRoomDialog;
        syncingSpaceFromRoomDialog = true;
        try {
            action.run();
        } finally {
            syncingSpaceFromRoomDialog = prev;
        }
    }

    void onProjectRoomDialogDismissed(ProjectRoomDialog dlg) {
        if (activeProjectRoomDialog == dlg) {
            activeProjectRoomDialog = null;
        }
        if (activeStageMode == StageMode.ROOM_CHAT) {
            activeStageMode = StageMode.TAB_ROOT;
            applySingleCanvasStageChrome();
        }
        updateChatForegroundVisible();
    }

    void onRemoteConversationPaneDismissed() {
        remoteConversationPaneOpen = false;
        activeEmbeddedRemotePane = null;
        if (activeStageMode == StageMode.REMOTE_CHAT) {
            activeStageMode = StageMode.TAB_ROOT;
            applySingleCanvasStageChrome();
        }
        updateChatForegroundVisible();
    }

    static final String DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com/v1beta";
    private static final String EXO_SPINNER_ITEM = "用电脑里的 AI";
    static final int REQ_PICK_IMAGE = 2001;
    private static final int REQ_RECORD_AUDIO = 2002;
    static final int REQ_POST_NOTIFICATIONS = 2003;
    private static final int REQ_CAPTURE_CAMERA = 2004;
    static final int REQ_PICK_FILE = 2005;
    static final int REQ_PICK_LOCAL_DOC = 2006;
    static final int CAMERA_MODE_CHAT = 1;
    static final int CAMERA_MODE_EXO = 2;
    static final int CAMERA_MODE_OFFLINE_OCR = 3;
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


    private FrameLayout rootContainer, activeChatStageHost;
    private LinearLayout mainSplitContainer, tabletDrawerHost, chatPane, topBar, topBarCenterWrap, topBarRight, btnConnPill;
    private LinearLayout topBarPcStatusPill;
    private View topBarPcStatusDot;
    private TextView tvTopBarPcStatus;
    LinearLayout shareIntakeContainer, layoutMessages, composerWrap, plusSheet, bottomBar, btnVoiceSend;
    private LinearLayout layoutAssembledDeck;
    private LinearLayout assistantPageContainer, pairedUpdateBannerHost, bgStealthMicroCardHost, quickActionChipsHost;
    private final SelfUpdateOrchestrator.BannerListener mainSelfUpdateBannerListener =
            this::onMainReadyUpdateBannerChanged;

    private void onMainReadyUpdateBannerChanged(SelfUpdateOrchestrator.ReadyUpdateSnapshot snap) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || pairedUpdateBannerHost == null) return;
            if (snap != null) {
                SelfUpdateOrchestrator.renderReadyUpdateBanner(MainActivity.this, pairedUpdateBannerHost, theme);
            } else {
                refreshRedesignChromeAndPages();
            }
        });
    }
    private volatile PairedUpdate.Manifest availablePairedUpdate;
    private volatile String notifiedPairedUpdateIdentity = "";
    private LinearLayout roomsPageContainer, toolboxPageContainer, mePageContainer, bottomNavBar;
    private FrameLayout tabContentFrame;
    private ScrollView roomsPageScroll, toolboxPageScroll, mePageScroll;
    private View bottomNavDivider;
    private TextView tvPageTitle, btnBackToInbox;
    private ImageView btnCapsuleToggle;
    private String activeNavTab = MobileRedesignViews.TAB_MESSAGES;
    private String activeMessagesFilter = QuickSpaceSwitcherSheet.FILTER_ALL;
    private String activeMessagesSearchQuery = "";
    private UnifiedHarnessShellController.CrossHostDrawerFilter activeCrossHostDrawerFilter =
            UnifiedHarnessShellController.CrossHostDrawerFilter.ALL;
    private static final String PREF_USER_UNPINNED_SPACES = "sm_user_unpinned_spaces_v1";
    private final java.util.Map<String, String> localMessagePreviewCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    private volatile boolean wifiConnectedCached = false;
    private volatile boolean hotspotActiveCached = false;
    private volatile long lastNetworkStateProbeMs = 0L;
    private final AtomicBoolean networkStateProbeInFlight = new AtomicBoolean(false);
    private static final long NETWORK_STATE_CACHE_TTL_MS = 8_000L;
    private String activeRoomsSegment = MobileRedesignViews.ROOMS_SEG_GROUPS;
    private String activeDirectHostId = "codex";
    private boolean roomsProjectsLoading = false;
    private String roomsProjectsError = "";
    private List<ProjectRoomClient.Project> cachedRoomProjects = Collections.emptyList();
    private boolean directTargetsLoading = false;
    private boolean directTargetsExpanded = false;
    private String directTargetsError = "";
    private List<RemoteCodexChat.Target> cachedDirectTargets = Collections.emptyList();
    private volatile long lastBackgroundWarmupMs = 0L;
    private final java.util.concurrent.atomic.AtomicInteger roomsFetchGen = new java.util.concurrent.atomic.AtomicInteger(0);
    private final java.util.concurrent.atomic.AtomicInteger directFetchGen = new java.util.concurrent.atomic.AtomicInteger(0);
    LinearLayout tabletPreviewPane, previewHeader, layoutTabPanel, mobileDrawerHost, mobileRightDrawerHost;
    private LinearLayout bgProgressBanner, bgPeekPanel, realtimeApprovalContainer;
    LinearLayout handoffResumeBanner;
    private LinearLayout engineHostStrip, engineHostChipBtn, engineControlChipBtn, compactProgressBar, compactProgressDetailBox, engineQuestionsContainer;
    LinearLayout drawerContentRoot, drawerActionSearchSection, drawerActionSearchList, drawerTempList, drawerMemList, drawerHistoryList;
    LinearLayout drawerRemoteShortcutRow;
    private boolean engineQuestionsExpanded = false;
    private View tabletDrawerDivider, topBarDivider, composerDivider, splitDivider, previewHeaderDivider;
    View viewConnDot, drawerScrim, bgProgressDot, engineHostDot, compactProgressDot;
    private ImageView btnDrawerToggle, btnPreviewToggle, btnNewSession, btnPlus, ivVoiceSendIcon;
    ImageView ivPreviewHeadIcon, btnClosePreview, drawerThemeBtn;
    private TextView tvConnStatus, tvVoiceSendLabel, tvPreviewTitle, tvBgProgressPill, tvBgPeekDetail, tvBgStopLink;
    private TextView tvEngineChannelBadge, tvEngineHostChipLabel, tvEngineControlChipLabel, tvCompactProgressSummary, tvCompactProgressToggle, tvCompactProgressDetail;
    volatile ExoStreamHub.MirrorSnapshot latestStreamMirror = null;
    TextView activePendingStatusView, drawerTempCount, drawerMemSyncLabel, tvDrawerRemoteLabel;
    private java.lang.ref.WeakReference<AlertDialog> activeSettingsDialogRef;
    String activeShareCardTitle = null;
    String activeShareCardPreview = null;
    String activeShareCardFullText = null;
    String activeShareCardImageB64 = null;
    EditText etInput, etDrawerSearch;
    private Button btnHandoffContinue;
    private final java.util.Map<String, View> activeApprovalInlineViews = new java.util.LinkedHashMap<>();
    private ScrollView scrollView, scrollTabPanel;
    private FrameLayout chatScrollFrame;
    private LinearLayout btnScrollToBottomPill;
    private TextView tvScrollToBottomLabel;
    private HorizontalScrollView pendingAttachmentPreviewScroll;
    private LinearLayout pendingAttachmentPreviewHost;
    private volatile boolean userScrolledUp = false;
    private volatile boolean unreadContentWhileScrolledUp = false;

    private static final class PendingAttachmentDraft {
        final HarnessSessionStore.Attachment attachment;
        final String imageBase64;
        final int width;
        final int height;

        PendingAttachmentDraft(HarnessSessionStore.Attachment attachment, String imageBase64, int width, int height) {
            this.attachment = attachment;
            this.imageBase64 = imageBase64;
            this.width = width;
            this.height = height;
        }
    }

    private final List<PendingAttachmentDraft> pendingAttachmentDrafts = new ArrayList<>();

    boolean mobileDrawerOpen = false;
    boolean mobileRightDrawerOpen = false;
    boolean rightPreviewOpen = false;
    private boolean plusSheetOpen = false;
    private boolean bgTaskPaused = false;
    private static final String PREF_AI_CONSULTANT_WELCOMED_V1 = "sm_ai_consultant_welcomed_v1";
    private static final String FIRST_CONSULTANT_GREETING_FALLBACK =
            "我已经连上了。你平时用手机和电脑最常干什么、最烦哪类琐事？直接说就行，我按你的习惯把最顺手的功能摆到眼前。";
    private final AtomicBoolean firstConsultantGreetingClaimed = new AtomicBoolean(false);
    boolean usbConnectedCached = false;
    boolean desktopConnectedCached = false;
    boolean remoteEngineOnlineCached = false;
    final OfflineDemoController offlineDemoController = new OfflineDemoController();
    List<ExoRemoteClient.AgentHostInfo> cachedEngineHosts = Collections.emptyList();
    List<ExoRemoteClient.DiscoveredEngineHost> cachedUdpDiscoveredHosts = Collections.emptyList();
    private final List<ExoRemoteClient.EngineQuestion> activeEngineQuestions = new ArrayList<>();
    static final long RESUME_ENGINE_SYNC_DELAY_MS = 300L;
    static final long RESUME_ENGINE_SYNC_DEBOUNCE_MS = 3_000L;
    volatile long lastEngineStatusSuccessMs = 0L;
    private final AtomicBoolean resumeEngineStatusSyncInFlight = new AtomicBoolean(false);
    private final Runnable resumeEngineStatusSyncRunnable = this::triggerSilentEngineStatusSyncOnResume;
    private String lastShownDisconnectDiagKey = "";
    private final Runnable disconnectNoticeCheckRunnable = this::checkDisconnectDiagnosticNoticeOnUiThread;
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
    String drawerSearchQuery = "";
    private final List<DualMemoryVault.MemoryCard> cachedMemoryCards = new ArrayList<>();
    private boolean remoteMemoryCacheLoaded = false;
    boolean memorySyncedWithDesktop = false;
    private String currentPreviewKind = "result"; // "result" | "module"
    private String currentPreviewTitle = "成品预览";
    private String currentPreviewBody = "";
    private String currentPreviewSummary = "";
    private float edgeTouchStartX = -1f;
    private float edgeTouchStartY = -1f;
    private boolean edgeSwipeTracking = false;
    private boolean rightSwipeTracking = false;
    private boolean rightDrawerCloseSwipeTracking = false;
    private boolean drawerDragActive = false;
    private boolean drawerDragIsRight = false;
    private boolean drawerDragOpening = true;
    private float drawerDragAnchorX = 0f;
    private float drawerDragLastX = 0f;
    private long drawerDragLastTimeMs = 0L;
    private float drawerDragVelocityX = 0f;
    private float drawerDragProgress = 0f;
    private boolean drawerCloseSwipeTracking = false;
    private boolean voiceHoldToTalkActive = false;
    private boolean voiceHoldCancelPending = false;
    private float voiceHoldStartY = 0f;

    private WorkspaceLayoutConfig workspaceConfig;
    private ScreenLayoutSpec currentLayoutSpec;
    private String activeSideTab = "console";
    private int systemBarVerticalInsetPx = 0;
    private int lastImeBottomPx = 0;
    private int lastRootWidthPx = -1;
    private int lastRootHeightPx = -1;
    private boolean alignTopBarPending = false;
    private String lastTopBarRenderSignature = "";
    private String lastPlusSheetSignature = "";
    private boolean drawerDataDirty = false;
    private boolean suppressNextPanelDropAnim = false;
    private final Runnable viewportRelayoutRunnable = this::recomputeViewportAndApply;
    private final Runnable alignTopBarRunnable = () -> {
        alignTopBarPending = false;
        alignTopBarTitleStrictlyCentered();
    };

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
    String activeTab = "chat";
    private final List<String> auditLogs = Collections.synchronizedList(new ArrayList<>());
    private final List<CountDownLatch> pendingLatches = new CopyOnWriteArrayList<>();
    private final DualMemoryVault.VaultChangeListener vaultChangeListener = scope -> scheduleLiveVaultDeckRefresh();
    private final Runnable liveVaultDeckRefreshRunnable = () -> {
        if (isFinishing() || isDestroyed()) return;
        refreshDrawerData();
        warmupAllSpacesInBackgroundAsync(false);
        refreshRedesignChromeAndPages();
        if (isModulePaneVisible() && "memory".equals(activeSideTab)) {
            renderActiveTabPanel();
        }
    };
    private final List<String> spinnerModelItems = new ArrayList<>();
    private final List<String> spinnerDisplayLabels = new ArrayList<>();
    private volatile String pendingImageJpegB64 = null;
    volatile boolean pendingSandboxUploadAfterPick = false;
    private volatile Uri pendingCameraUri = null;
    private volatile int pendingCameraMode = 0;
    private volatile boolean startVoiceAfterRecordPerm = false;
    volatile boolean pendingAutoOpenWirelessPairAfterNotifPerm = false;
    private volatile boolean activityVisible = false;
    private volatile int consecutiveSilentVoiceTimeouts = 0;
    volatile boolean manualVoiceStop = false;
    private boolean suppressModelSpinnerEvent = false;
    private volatile boolean busy = false;
    private boolean exoManualDrawerExpanded = false;
    boolean exoSettingsOpen = false;
    boolean exoSettingsManualOverride = false;
    boolean exoAdvancedDrawerOpen = false;
    volatile String exoDiscoveredTargetUrl = "";
    private volatile String activeIncomingPairDialogReqId = "";
    String exoLastDynSummary = "";
    ExoRemoteClient.ProbeStatus lastExoProbeStatus = null;
    private String lastRenderedSessionId = null;
    private long lastRenderedUpdatedAt = -1L;
    private int lastRenderedMsgCount = -1;
    private int lastRenderedTimelineCount = -1;
    private long lastRenderedLastEventTs = -1L;
    private String lastRenderedStatus = null;
    String lastTrackedUserPrompt = "";
    private final java.util.concurrent.atomic.AtomicReference<String> pendingBgRetryPrompt =
            new java.util.concurrent.atomic.AtomicReference<>("");
    String pendingHandoffResumePrompt = "";

    private final Shizuku.OnBinderReceivedListener binderReceivedListener = () -> {
        PrivilegeExecutor.ensureUserServiceAsync();
        runOnUiThread(this::onPrivilegeHubStateChangedUi);
    };

    private final Shizuku.OnBinderDeadListener binderDeadListener = () -> runOnUiThread(this::onPrivilegeHubStateChangedUi);

    private final Shizuku.OnRequestPermissionResultListener permResultListener = (requestCode, grantResult) -> {
        if (grantResult == PackageManager.PERMISSION_GRANTED) {
            PrivilegeExecutor.ensureUserServiceAsync();
            currentMode = PrivilegeExecutor.Mode.SHIZUKU;
        }
        runOnUiThread(this::onPrivilegeHubStateChangedUi);
    };

    static String consumePendingBgRetryPrompt(
            java.util.concurrent.atomic.AtomicReference<String> pendingRef,
            boolean bgDisplayReady,
            boolean busyRunning
    ) {
        if (pendingRef == null || !bgDisplayReady || busyRunning) return "";
        String current = pendingRef.get();
        if (current == null || current.trim().isEmpty()) return "";
        if (pendingRef.compareAndSet(current, "")) {
            return current.trim();
        }
        return "";
    }

    boolean maybeResumePendingBgRetryTaskIfReady(boolean forceReadyHint) {
        if (isFinishing() || isDestroyed()) return false;
        String current = pendingBgRetryPrompt.get();
        if (current == null || current.trim().isEmpty()) return false;
        boolean ready = forceReadyHint
                || captureCurrentConnectionSnapshot().bgDisplayReady
                || BgBrowserRelayController.isBgDisplayReady(getApplicationContext());
        String retry = consumePendingBgRetryPrompt(
                pendingBgRetryPrompt, ready, busy || CommandCoordinator.isAgentLoopRunning());
        if (retry.isEmpty()) return false;
        if (!"chat".equals(activeTab)) {
            switchTab("chat");
        }
        addSystemNote("后台副屏已就绪，正在自动续跑刚才的任务：" + retry);
        toast("后台副屏已就绪，正在自动续跑刚才的任务");
        CommandCoordinator.dispatchMultimodalAsync(this, retry, null, null, false);
        return true;
    }

    void onPrivilegeHubStateChangedUi() {
        if (isFinishing() || isDestroyed()) return;
        updateTopConnectionPill();
        refreshWirelessPairWizardIfShowing();
        refreshRedesignChromeAndPages();
        maybeResumePendingBgRetryTaskIfReady(false);
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        RichContentViewerDialog.installGlobalHook();
        setContentView(R.layout.activity_main);

        PrivilegeExecutor.init(this);
        CommandCoordinator.attachSink(this);
        DualMemoryVault.addChangeListener(vaultChangeListener);

        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener);
            Shizuku.addBinderDeadListener(binderDeadListener);
            Shizuku.addRequestPermissionResultListener(permResultListener);
        } catch (Throwable ignored) {}

        rootContainer = findViewById(R.id.rootContainer);
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && rootContainer != null) {
            try {
                if (getWindow() != null) {
                    getWindow().setDecorFitsSystemWindows(false);
                }
            } catch (Throwable ignored) {}
            rootContainer.setOnApplyWindowInsetsListener((v, insets) -> {
                Insets sysBars = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                Insets imeInsets = insets.getInsets(WindowInsets.Type.ime());
                systemBarVerticalInsetPx = sysBars.top + sysBars.bottom;
                int bottomInset = Math.max(sysBars.bottom, imeInsets.bottom);
                if (v.getPaddingLeft() != sysBars.left || v.getPaddingTop() != sysBars.top
                        || v.getPaddingRight() != sysBars.right || v.getPaddingBottom() != bottomInset) {
                    v.setPadding(sysBars.left, sysBars.top, sysBars.right, bottomInset);
                }
                boolean imeExpanded = imeInsets.bottom > sysBars.bottom && imeInsets.bottom > lastImeBottomPx;
                lastImeBottomPx = imeInsets.bottom;
                if (imeExpanded) {
                    onSoftKeyboardShownForActiveChat();
                }
                return WindowInsets.CONSUMED;
            });
        } else if (rootContainer != null) {
            rootContainer.setFitsSystemWindows(true);
        }

        mainSplitContainer = findViewById(R.id.mainSplitContainer);
        tabletDrawerHost = findViewById(R.id.tabletDrawerHost);
        tabletDrawerDivider = findViewById(R.id.tabletDrawerDivider);
        chatPane = findViewById(R.id.chatPane);
        activeChatStageHost = findViewById(R.id.activeChatStageHost);
        tabContentFrame = findViewById(R.id.tabContentFrame);
        topBar = findViewById(R.id.topBar);
        topBarCenterWrap = findViewById(R.id.topBarCenterWrap);
        topBarRight = findViewById(R.id.topBarRight);
        topBarDivider = findViewById(R.id.topBarDivider);
        btnDrawerToggle = findViewById(R.id.btnDrawerToggle);
        btnBackToInbox = findViewById(R.id.btnBackToInbox);
        btnConnPill = findViewById(R.id.btnConnPill);
        viewConnDot = findViewById(R.id.viewConnDot);
        tvConnStatus = findViewById(R.id.tvConnStatus);
        tvPageTitle = findViewById(R.id.tvPageTitle);
        btnCapsuleToggle = findViewById(R.id.btnCapsuleToggle);
        btnPreviewToggle = findViewById(R.id.btnPreviewToggle);
        btnNewSession = findViewById(R.id.btnNewSession);
        setupTopBarCenterAndPcStatusPill();
        if (topBar != null) {
            topBar.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                if ((r - l) != (or - ol)) {
                    scheduleAlignTopBarTitle();
                }
            });
        }
        assistantPageContainer = findViewById(R.id.assistantPageContainer);
        pairedUpdateBannerHost = findViewById(R.id.pairedUpdateBannerHost);
        RichContentViewerDialog.setDefaultFeedbackListener((previewTitle, targetItemName, feedbackText) -> {
            String formatted = RichContentViewerDialog.formatFeedbackMessage(previewTitle, targetItemName, feedbackText);
            if (formatted == null || formatted.trim().isEmpty()) return;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (activeEmbeddedRemotePane != null && activeEmbeddedRemotePane.submitExternalFeedback(formatted)) {
                    Toast.makeText(getApplicationContext(), "修改意见已发送给当前会话", Toast.LENGTH_SHORT).show();
                    return;
                }
                if (etInput != null) {
                    etInput.setText(formatted);
                    etInput.setSelection(formatted.length());
                    submitInputFromWorkbench();
                    Toast.makeText(getApplicationContext(), "修改意见已发送", Toast.LENGTH_SHORT).show();
                }
            });
        });
        SelfUpdateOrchestrator.addBannerListener(mainSelfUpdateBannerListener);
        bgStealthMicroCardHost = findViewById(R.id.bgStealthMicroCardHost);
        quickActionChipsHost = findViewById(R.id.quickActionChipsHost);
        layoutAssembledDeck = findViewById(R.id.layoutAssembledDeck);
        if (layoutAssembledDeck != null) {
            layoutAssembledDeck.setVisibility(View.GONE);
        }
        shareIntakeContainer = findViewById(R.id.shareIntakeContainer);
        chatScrollFrame = findViewById(R.id.chatScrollFrame);
        scrollView = findViewById(R.id.scrollView);
        btnScrollToBottomPill = findViewById(R.id.btnScrollToBottomPill);
        tvScrollToBottomLabel = findViewById(R.id.tvScrollToBottomLabel);
        layoutMessages = findViewById(R.id.layoutMessages);
        roomsPageScroll = findViewById(R.id.roomsPageScroll);
        roomsPageContainer = findViewById(R.id.roomsPageContainer);
        toolboxPageScroll = findViewById(R.id.toolboxPageScroll);
        toolboxPageContainer = findViewById(R.id.toolboxPageContainer);
        mePageScroll = findViewById(R.id.mePageScroll);
        mePageContainer = findViewById(R.id.mePageContainer);
        bottomNavDivider = findViewById(R.id.bottomNavDivider);
        bottomNavBar = findViewById(R.id.bottomNavBar);
        composerWrap = findViewById(R.id.composerWrap);
        if (composerWrap != null) {
            quickScenesStripHost = new LinearLayout(this);
            quickScenesStripHost.setOrientation(LinearLayout.VERTICAL);
            quickScenesStripHost.setVisibility(View.GONE);
            composerWrap.addView(quickScenesStripHost, 0, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        }
        composerDivider = findViewById(R.id.composerDivider);
        plusSheet = findViewById(R.id.plusSheet);
        pendingAttachmentPreviewScroll = findViewById(R.id.pendingAttachmentPreviewScroll);
        pendingAttachmentPreviewHost = findViewById(R.id.pendingAttachmentPreviewHost);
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
        mobileRightDrawerHost = findViewById(R.id.mobileRightDrawerHost);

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
        if (btnBackToInbox != null) {
            btnBackToInbox.setOnClickListener(v -> exitActiveChatToMessagesList());
        }
        if (drawerScrim != null) {
            drawerScrim.setOnClickListener(v -> {
                closeMobileDrawer();
                closeMobileRightDrawer();
            });
        }
        if (btnConnPill != null) {
            btnConnPill.setOnClickListener(v -> {
                if (activeStageMode == StageMode.LOCAL_CHAT) {
                    openUnifiedQuickSwitcherFromLocalChat();
                } else {
                    showAgentHostSwitcherDialog();
                }
            });
        }
        if (btnNewSession != null) {
            btnNewSession.setOnClickListener(v -> createAndSwitchNewSession());
        }
        if (btnCapsuleToggle != null) {
            btnCapsuleToggle.setOnClickListener(v -> toggleFloatingCapsuleFromUi());
        }
        if (btnPreviewToggle != null) {
            btnPreviewToggle.setOnClickListener(v -> {
                if (!isDualPaneActive() && canOpenMobileDrawerInCurrentStage()) {
                    toggleMobileRightDrawer();
                } else {
                    toggleRightPreviewPane();
                }
            });
        }
        if (btnClosePreview != null) {
            btnClosePreview.setOnClickListener(v -> closeRightPreviewPane());
        }
        if (btnPlus != null) {
            btnPlus.setOnClickListener(v -> togglePlusSheet());
        }
        if (scrollView != null) {
            scrollView.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
                int oldH = ob - ot;
                int newH = b - t;
                if (oldH > 0 && newH > 0 && newH < oldH
                        && activeStageMode == StageMode.LOCAL_CHAT
                        && (!userScrolledUp || (etInput != null && etInput.hasFocus()))) {
                    scrollView.post(() -> {
                        if (scrollView != null && activeStageMode == StageMode.LOCAL_CHAT) {
                            scrollView.fullScroll(View.FOCUS_DOWN);
                        }
                    });
                }
            });
            scrollView.setOnScrollChangeListener((v, scrollX, scrollY, oldScrollX, oldScrollY) -> {
                View child = scrollView.getChildCount() > 0 ? scrollView.getChildAt(0) : null;
                int contentH = child != null ? child.getHeight() : 0;
                int viewportH = scrollView.getHeight();
                boolean atBottom = isNearScrollBottom(scrollY, viewportH, contentH, dp(64));
                userScrolledUp = !atBottom;
                if (atBottom) {
                    unreadContentWhileScrolledUp = false;
                }
                updateScrollToBottomPillState();
                syncCurrentLocalViewStateToShell(scrollY);
            });
        }
        if (btnScrollToBottomPill != null) {
            btnScrollToBottomPill.setOnClickListener(v -> scrollToBottomForce());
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
                    if (!applyingRestoredDraft && s != null && s.length() > 0) {
                        UniversalVoiceEngine.cancelPendingImeVoiceTakeover("main_manual_typing");
                    }
                    updateVoiceSendButtonUi();
                    if (!applyingRestoredDraft) {
                        syncCurrentLocalViewStateToShell(scrollView != null ? scrollView.getScrollY() : 0);
                    }
                }
            });
        }

        initUnifiedHarnessShellController();
        registerUnifiedBackInvokedCallback();
        RecentSpacesStore.global(this).addListener(recentSpacesListener);

        desktopConnectedCached = false;
        applyTheme();
        updateTopConnectionPill();
        ensureLocalAssistantSeededInRecentSpaces();
        switchMainNavTab(MobileRedesignViews.TAB_MESSAGES);
        applyResponsiveLayoutChrome();
        applySplitPaneLayout(false);

        CommandCoordinator.reloadActiveSessionIntoMemory(this);
        restoreOrSyncUnifiedShellSession();
        renderActiveHarnessTimeline();
        refreshDrawerData();
        refreshRedesignChromeAndPages();
        FeedbackController.setBargeInCallback(() -> runOnUiThread(() -> {
            if (!isFinishing() && !isDestroyed() && !UniversalVoiceEngine.isListening()) {
                startChatVoiceCapture(false);
            }
        }));
        handleIncomingTabIntent(getIntent());

        // 冷启动主线程减负：网络/热点探测与非首帧必须的磁盘/包扫描全部切到后台线程异步执行并缓存
        refreshNetworkStateCacheAsync(true);
        View decorForDeferred = getWindow() != null ? getWindow().getDecorView() : rootContainer;
        Runnable deferredWarmup = () -> {
            if (isFinishing() || isDestroyed()) return;
            new Thread(() -> {
                Context appCtx = getApplicationContext();
                ModelProfileManager.syncPrimaryFromPrefs(appCtx);
                PrivilegeExecutor.Mode bestMode = PrivilegeExecutor.detectBestMode();
                currentMode = bestMode;
                DeviceAssetCard.ensureLoaded(appCtx);
                try {
                    TaskSchedulerEngine.rescheduleAllActiveTasks(appCtx);
                } catch (Throwable ignored) {}
            }, "sm-cold-warmup").start();
            syncRemoteMemoryCardsAsync();
        };
        if (decorForDeferred != null) {
            decorForDeferred.postDelayed(deferredWarmup, 420L);
        } else {
            deferredWarmup.run();
        }
    }

    /**
     * 提取 exo://pair... 深链接（兼容 ACTION_VIEW、无 action 直带 URI 及大小写变体），
     * 避免 MainActivity 在前后台运行收到深链时被静默忽略。
     */
    static String extractExoPairDeepLink(Intent intent) {
        if (intent == null) return "";
        Uri dataUri = intent.getData();
        if (dataUri != null) {
            String scheme = dataUri.getScheme();
            String host = dataUri.getHost();
            String raw = dataUri.toString();
            if ("exo".equalsIgnoreCase(scheme)) {
                if ("pair".equalsIgnoreCase(host)) {
                    return raw != null ? raw.trim() : "";
                }
                String ssp = dataUri.getSchemeSpecificPart();
                if (ssp != null) {
                    String lowSsp = ssp.trim().toLowerCase(Locale.ROOT);
                    if (lowSsp.startsWith("pair") || lowSsp.startsWith("//pair")) {
                        return raw != null ? raw.trim() : "";
                    }
                }
            }
        }
        String dataStr = intent.getDataString();
        if (dataStr != null) {
            String trimmed = dataStr.trim();
            if (trimmed.toLowerCase(Locale.ROOT).startsWith("exo://pair")) {
                return trimmed;
            }
        }
        return "";
    }

    private void handleExoPairDeepLinkIntent(Intent intent) {
        final String pairUri = extractExoPairDeepLink(intent);
        if (pairUri.isEmpty()) return;
        // 消费掉 data 防止配置变更或二次触发重复导入
        try {
            intent.setData(null);
        } catch (Throwable ignored) {}
        Runnable runImport = () -> {
            if (isFinishing() || isDestroyed()) return;
            if (mobileDrawerOpen) {
                closeMobileDrawer();
            }
            if (activeQuickSwitcherDialog != null && activeQuickSwitcherDialog.isShowing()) {
                try { activeQuickSwitcherDialog.dismiss(); } catch (Throwable ignored) {}
                activeQuickSwitcherDialog = null;
            }
            if (activeStageMode == StageMode.REMOTE_CHAT || activeStageMode == StageMode.ROOM_CHAT) {
                detachAnyEmbeddedChatControllers();
                activeStageMode = StageMode.TAB_ROOT;
                activeNavTab = MobileRedesignViews.TAB_MESSAGES;
                applySingleCanvasStageChrome();
            }
            if (AutoStealthGuard.isLevel1ManualStealthActive(this)) {
                toastLong("已收到电脑配对链接，当前处于隐私隐身模式，退出隐身后点「连接电脑」即可完成配对");
                refreshRedesignChromeAndPages();
                return;
            }
            boolean ok = importExoPairUriAndConnect(pairUri, true);
            if (ok) {
                refreshNetworkStateCacheAsync(true);
                refreshPairConnectDialogIfNeeded(false);
                warmupAllSpacesInBackgroundAsync(true);
                refreshRedesignChromeAndPages();
            }
        };
        if (rootContainer != null) {
            rootContainer.post(runImport);
        } else {
            runImport.run();
        }
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (intent == null) return;
        setIntent(intent);
        handleIncomingTabIntent(intent);
    }

    private void handleIncomingTabIntent(Intent intent) {
        if (intent != null && !extractExoPairDeepLink(intent).isEmpty()) {
            handleExoPairDeepLinkIntent(intent);
        }
        if (intent != null && ShareIntakeHelper.isSupportedShareIntent(intent)) {
            handleEnhancedShareIntent(intent);
        }
        if (intent != null && intent.hasExtra(EXTRA_OPEN_SPACE_KIND)) {
            final String kindWire = intent.getStringExtra(EXTRA_OPEN_SPACE_KIND);
            final String hostIdExtra = intent.getStringExtra(EXTRA_OPEN_HOST_ID);
            final String sessionIdExtra = intent.getStringExtra(EXTRA_OPEN_SESSION_ID);
            final String workspaceDirExtra = intent.getStringExtra(EXTRA_OPEN_WORKSPACE_DIR);
            final String titleExtra = intent.getStringExtra(EXTRA_OPEN_TITLE);
            intent.removeExtra(EXTRA_OPEN_SPACE_KIND);
            Runnable openRoutedSpace = () -> {
                if (isFinishing() || isDestroyed()) return;
                RecentSpacesStore.SpaceKind kind = RecentSpacesStore.SpaceKind.fromWire(kindWire);
                ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(this);
                if (kind == RecentSpacesStore.SpaceKind.LOCAL) {
                    openLocalAssistantChat(sessionIdExtra);
                } else if (kind == RecentSpacesStore.SpaceKind.DIRECT_HOST) {
                    RemoteCodexChat.Target routedTarget = (hostIdExtra != null && sessionIdExtra != null
                            && !hostIdExtra.trim().isEmpty() && !sessionIdExtra.trim().isEmpty())
                            ? new RemoteCodexChat.Target(hostIdExtra, sessionIdExtra,
                                    workspaceDirExtra != null ? workspaceDirExtra : "",
                                    titleExtra != null ? titleExtra : "")
                            : null;
                    showDesktopPane(activeHost,
                            hostIdExtra != null && !hostIdExtra.trim().isEmpty() ? hostIdExtra : "codex",
                            routedTarget);
                } else {
                    String dir = workspaceDirExtra != null ? workspaceDirExtra.trim() : "";
                    boolean projOnly = kind == RecentSpacesStore.SpaceKind.PROJECT_ROOM && !"@all".equals(dir);
                    openProjectRoomDirect(activeHost, dir, projOnly);
                }
            };
            if (rootContainer != null) rootContainer.post(openRoutedSpace);
            else openRoutedSpace.run();
        }
        if (intent != null && ProcessTextActivity.ACTION_CONTINUE_IN_CHAT.equals(intent.getAction())) {
            String prefill = intent.getStringExtra(ProcessTextActivity.EXTRA_PREFILL_PROMPT);
            if (prefill != null && !prefill.trim().isEmpty()) {
                openLocalAssistantChat(null);
                if (etInput != null) {
                    etInput.setText(prefill.trim());
                    etInput.setSelection(etInput.getText().length());
                    etInput.requestFocus();
                }
                toast("已带入划词内容，点发送即可继续深聊");
            }
        }
        if (intent != null && ShellMindQuickWidgetProvider.ACTION_WIDGET_QUICK.equals(intent.getAction())) {
            String feat = intent.getStringExtra(ShellMindQuickWidgetProvider.EXTRA_WIDGET_FEATURE);
            if (ShellMindQuickWidgetProvider.FEATURE_SCREEN_OCR.equals(feat)) {
                ScreenCircleOverlayActivity.launchWithAutoCapture(this);
            } else if (ShellMindQuickWidgetProvider.FEATURE_ASK_WITH_SCREEN.equals(feat)) {
                LiveVisionCameraActivity.launch(this, LiveVisionCameraActivity.MODE_LOOK_AND_ASK);
            } else if (ShellMindQuickWidgetProvider.FEATURE_QUICK_NOTE.equals(feat)) {
                Runnable openMemo = () -> {
                    if (!isFinishing() && !isDestroyed()) {
                        showQuickTempMemoDialog();
                    }
                };
                if (rootContainer != null) rootContainer.post(openMemo);
                else openMemo.run();
            }
        }
        if (intent != null && AdaptiveCameraLauncher.handleNewIntentIfVisualCapture(this, intent)) {
            return;
        }
        if (intent != null && ScreenCircleOverlayActivity.ACTION_VISUAL_ASK_RESULT.equals(intent.getAction())) {
            handleVisualAskResultIntent(intent);
        }
        if (intent != null && intent.hasExtra(TaskSchedulerEngine.EXTRA_TASK_ID)) {
            Runnable openNotifHub = () -> {
                if (!isFinishing() && !isDestroyed()) {
                    showNotificationHubAndSchedulerDialog();
                }
            };
            if (rootContainer != null) rootContainer.post(openNotifHub);
            else openNotifHub.run();
        }
        if (intent != null && intent.hasExtra("tab")) {
            String tab = intent.getStringExtra("tab");
            if ("tab_exo".equals(tab)) {
                tab = "exo";
            }
            if ("doctor".equalsIgnoreCase(tab)) {
                Runnable openHealth = () -> {
                    if (!isFinishing() && !isDestroyed()) {
                        showDeviceHealthDialog();
                    }
                };
                if (rootContainer != null) {
                    rootContainer.post(openHealth);
                } else {
                    openHealth.run();
                }
            } else if (tab != null && !tab.isEmpty()) {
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

    private int getSystemGestureLeftInsetPx() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && rootContainer != null) {
            try {
                WindowInsets insets = rootContainer.getRootWindowInsets();
                if (insets != null) {
                    Insets gest = insets.getSystemGestureInsets();
                    if (gest != null && gest.left > 0) {
                        return gest.left;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return 0;
    }

    private boolean isTouchInsideHorizontalScrollable(View view, float rawX, float rawY) {
        if (view == null || view.getVisibility() != View.VISIBLE) return false;
        int[] loc = new int[2];
        view.getLocationOnScreen(loc);
        if (rawX < loc[0] || rawX > loc[0] + view.getWidth()
                || rawY < loc[1] || rawY > loc[1] + view.getHeight()) {
            return false;
        }
        if (view instanceof HorizontalScrollView
                || view.canScrollHorizontally(-1)
                || view.canScrollHorizontally(1)) {
            return true;
        }
        if (view instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) view;
            for (int i = vg.getChildCount() - 1; i >= 0; i--) {
                if (isTouchInsideHorizontalScrollable(vg.getChildAt(i), rawX, rawY)) {
                    return true;
                }
            }
        }
        return false;
    }

    private void dispatchCancelEventToChildren(MotionEvent source) {
        if (source == null) return;
        MotionEvent cancel = MotionEvent.obtain(source);
        try {
            cancel.setAction(MotionEvent.ACTION_CANCEL);
            super.dispatchTouchEvent(cancel);
        } finally {
            cancel.recycle();
        }
    }

    @Override
    public boolean dispatchTouchEvent(MotionEvent ev) {
        if (!isDualPaneActive() && ev != null) {
            int action = ev.getActionMasked();
            if (action == MotionEvent.ACTION_DOWN) {
                edgeTouchStartX = ev.getX();
                edgeTouchStartY = ev.getY();
                edgeSwipeConsumed = false;
                drawerDragActive = false;
                drawerDragIsRight = false;
                drawerDragVelocityX = 0f;
                drawerDragProgress = (mobileDrawerOpen || mobileRightDrawerOpen) ? 1f : 0f;
                drawerDragLastX = ev.getX();
                drawerDragLastTimeMs = ev.getEventTime();
                boolean insideHoriz = isTouchInsideHorizontalScrollable(rootContainer, ev.getRawX(), ev.getRawY());
                // 仅在具体会话内支持双向跟手拉出左右侧栏（首页一级页禁用），不接管系统返回
                boolean allowDrawerSwipe = shouldAllowMobileDrawerInStage(activeStageMode, isDualPaneActive());
                boolean noneOpen = !mobileDrawerOpen && !mobileRightDrawerOpen;
                edgeSwipeTracking = allowDrawerSwipe && noneOpen && !insideHoriz;
                rightSwipeTracking = allowDrawerSwipe && noneOpen && !insideHoriz;
                drawerCloseSwipeTracking = mobileDrawerOpen && !insideHoriz;
                rightDrawerCloseSwipeTracking = mobileRightDrawerOpen && !insideHoriz;
            } else if (drawerDragActive) {
                float curX = ev.getX();
                long curTime = ev.getEventTime();
                long dt = curTime - drawerDragLastTimeMs;
                float stepDx = curX - drawerDragLastX;
                if (dt > 0L && Math.abs(stepDx) >= 1f) {
                    drawerDragVelocityX = (stepDx * 1000f) / (float) dt;
                }
                drawerDragLastX = curX;
                drawerDragLastTimeMs = curTime;
                float drawerWidth = Math.max(1f, drawerDragIsRight
                        ? rightDrawerController.drawerWidthPx()
                        : mainDrawerController.drawerWidthPx());
                if (action == MotionEvent.ACTION_MOVE) {
                    // 使用相对初始按下点 edgeTouchStartX 的真实全行程，避免启动阈值吃掉用户短划行程
                    float fullDelta = curX - edgeTouchStartX;
                    if (drawerDragIsRight) {
                        drawerDragProgress = computeInteractiveRightDrawerProgress(drawerDragOpening, fullDelta, drawerWidth);
                        rightDrawerController.updateInteractiveDrag(drawerDragProgress);
                    } else {
                        drawerDragProgress = computeInteractiveDrawerProgress(drawerDragOpening, fullDelta, drawerWidth);
                        mainDrawerController.updateInteractiveDrag(drawerDragProgress);
                    }
                    return true;
                } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    boolean openTarget = action != MotionEvent.ACTION_CANCEL && (drawerDragIsRight
                            ? shouldSettleRightDrawerOpen(drawerDragOpening, drawerDragProgress, drawerDragVelocityX)
                            : shouldSettleDrawerOpen(drawerDragOpening, drawerDragProgress, drawerDragVelocityX));
                    boolean wasRight = drawerDragIsRight;
                    drawerDragActive = false;
                    drawerDragIsRight = false;
                    edgeSwipeTracking = false;
                    rightSwipeTracking = false;
                    drawerCloseSwipeTracking = false;
                    rightDrawerCloseSwipeTracking = false;
                    edgeSwipeConsumed = false;
                    if (wasRight) {
                        rightDrawerController.settleInteractiveDrag(openTarget);
                    } else {
                        mainDrawerController.settleInteractiveDrag(openTarget);
                    }
                    return true;
                }
                return true;
            } else if (edgeSwipeConsumed) {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    edgeSwipeConsumed = false;
                }
                return true;
            } else if (action == MotionEvent.ACTION_MOVE) {
                float dx = ev.getX() - edgeTouchStartX;
                float dy = Math.abs(ev.getY() - edgeTouchStartY);
                if (dy > dp(24) && dy > Math.abs(dx) * 1.25f) {
                    edgeSwipeTracking = false;
                    rightSwipeTracking = false;
                    drawerCloseSwipeTracking = false;
                    rightDrawerCloseSwipeTracking = false;
                } else if (edgeSwipeTracking && shouldTriggerSwipeOpenDrawer(
                        activeStageMode, mobileDrawerOpen, isDualPaneActive(), false, dx, dy, dp(12))) {
                    edgeSwipeTracking = false;
                    rightSwipeTracking = false;
                    drawerDragActive = true;
                    drawerDragIsRight = false;
                    drawerDragOpening = true;
                    drawerDragAnchorX = ev.getX();
                    drawerDragLastX = ev.getX();
                    drawerDragLastTimeMs = ev.getEventTime();
                    drawerDragVelocityX = 0f;
                    dispatchCancelEventToChildren(ev);
                    mainDrawerController.beginInteractiveDrag(true);
                    float drawerWidth = Math.max(1f, mainDrawerController.drawerWidthPx());
                    drawerDragProgress = computeInteractiveDrawerProgress(true, dx, drawerWidth);
                    mainDrawerController.updateInteractiveDrag(drawerDragProgress);
                    return true;
                } else if (rightSwipeTracking && shouldTriggerSwipeOpenRightDrawer(
                        activeStageMode, mobileDrawerOpen, mobileRightDrawerOpen, isDualPaneActive(), false, dx, dy, dp(12))) {
                    edgeSwipeTracking = false;
                    rightSwipeTracking = false;
                    drawerDragActive = true;
                    drawerDragIsRight = true;
                    drawerDragOpening = true;
                    drawerDragAnchorX = ev.getX();
                    drawerDragLastX = ev.getX();
                    drawerDragLastTimeMs = ev.getEventTime();
                    drawerDragVelocityX = 0f;
                    dispatchCancelEventToChildren(ev);
                    rightDrawerController.beginInteractiveDrag(true);
                    float drawerWidth = Math.max(1f, rightDrawerController.drawerWidthPx());
                    drawerDragProgress = computeInteractiveRightDrawerProgress(true, dx, drawerWidth);
                    rightDrawerController.updateInteractiveDrag(drawerDragProgress);
                    return true;
                } else if (drawerCloseSwipeTracking && dx < -dp(12) && Math.abs(dx) > dy * 1.20f) {
                    drawerCloseSwipeTracking = false;
                    drawerDragActive = true;
                    drawerDragIsRight = false;
                    drawerDragOpening = false;
                    drawerDragAnchorX = ev.getX();
                    drawerDragLastX = ev.getX();
                    drawerDragLastTimeMs = ev.getEventTime();
                    drawerDragVelocityX = 0f;
                    dispatchCancelEventToChildren(ev);
                    mainDrawerController.beginInteractiveDrag(false);
                    float drawerWidth = Math.max(1f, mainDrawerController.drawerWidthPx());
                    drawerDragProgress = computeInteractiveDrawerProgress(false, dx, drawerWidth);
                    mainDrawerController.updateInteractiveDrag(drawerDragProgress);
                    return true;
                } else if (rightDrawerCloseSwipeTracking && dx > dp(12) && dx > dy * 1.20f) {
                    rightDrawerCloseSwipeTracking = false;
                    drawerDragActive = true;
                    drawerDragIsRight = true;
                    drawerDragOpening = false;
                    drawerDragAnchorX = ev.getX();
                    drawerDragLastX = ev.getX();
                    drawerDragLastTimeMs = ev.getEventTime();
                    drawerDragVelocityX = 0f;
                    dispatchCancelEventToChildren(ev);
                    rightDrawerController.beginInteractiveDrag(false);
                    float drawerWidth = Math.max(1f, rightDrawerController.drawerWidthPx());
                    drawerDragProgress = computeInteractiveRightDrawerProgress(false, dx, drawerWidth);
                    rightDrawerController.updateInteractiveDrag(drawerDragProgress);
                    return true;
                }
            } else if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                edgeSwipeTracking = false;
                rightSwipeTracking = false;
                drawerCloseSwipeTracking = false;
                rightDrawerCloseSwipeTracking = false;
                edgeSwipeConsumed = false;
            }
        }
        return super.dispatchTouchEvent(ev);
    }

    private void registerUnifiedBackInvokedCallback() {
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                android.window.OnBackInvokedCallback cb = this::handleUnifiedBackPress;
                getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                        android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, cb);
                onBackInvokedCallbackObj = cb;
            } catch (Throwable ignored) {}
        }
    }

    private void unregisterUnifiedBackInvokedCallback() {
        if (Build.VERSION.SDK_INT >= 33 && onBackInvokedCallbackObj instanceof android.window.OnBackInvokedCallback) {
            try {
                getOnBackInvokedDispatcher().unregisterOnBackInvokedCallback(
                        (android.window.OnBackInvokedCallback) onBackInvokedCallbackObj);
            } catch (Throwable ignored) {}
            onBackInvokedCallbackObj = null;
        }
    }

    @Override
    public void onBackPressed() {
        handleUnifiedBackPress();
    }

    /** 方案 B 统一四层无损侧滑返回中枢（Android 15 OnBackInvokedCallback 与 onBackPressed 共用）。 */
    void handleUnifiedBackPress() {
        // 层级 1：先关内部子浮层（快切面板 / 嵌入式聊天的内部抽屉、讨论串、子弹窗 / 左抽屉 / + 栏 / 右预览）
        if (activeQuickSwitcherDialog != null && activeQuickSwitcherDialog.isShowing()) {
            try { activeQuickSwitcherDialog.dismiss(); } catch (Throwable ignored) {}
            activeQuickSwitcherDialog = null;
            return;
        }
        if (activeStageMode == StageMode.REMOTE_CHAT && activeEmbeddedRemotePane != null
                && activeEmbeddedRemotePane.handleBackPress()) {
            return;
        }
        if (activeStageMode == StageMode.ROOM_CHAT && activeProjectRoomDialog != null
                && activeProjectRoomDialog.handleBackPress()) {
            return;
        }
        if (mobileRightDrawerOpen) {
            closeMobileRightDrawer();
            return;
        }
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
        if (activeStageMode == StageMode.LOCAL_CHAT
                && harnessShellController != null && harnessShellController.handleBackPress()) {
            return;
        }

        long nowMs = System.currentTimeMillis();
        BackAction action = resolveUnifiedBackAction(
                false, false, false, false, false,
                isDualPaneActive(), activeStageMode, activeNavTab, nowMs, lastBackExitPromptMs);
        switch (action) {
            case OPEN_DRAWER:
                lastBackExitPromptMs = 0L;
                openMobileDrawer();
                return;
            case EXIT_CHAT_TO_MESSAGES:
                lastBackExitPromptMs = 0L;
                exitActiveChatToMessagesList();
                return;
            case SWITCH_TO_MESSAGES_TAB:
                lastBackExitPromptMs = 0L;
                switchMainNavTab(MobileRedesignViews.TAB_MESSAGES);
                return;
            case PROMPT_DOUBLE_BACK_EXIT:
                lastBackExitPromptMs = nowMs;
                toast(BACK_EXIT_TOAST_TEXT);
                return;
            case EXIT_APP:
                lastBackExitPromptMs = 0L;
                finish();
                return;
            case CLOSE_OVERLAY:
            default:
                return;
        }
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

    boolean isDualPaneActive() {
        return currentLayoutSpec != null && currentLayoutSpec.dualPane;
    }

    private boolean isChatPaneVisible() {
        boolean roomShowing = activeProjectRoomDialog != null && activeProjectRoomDialog.isShowing();
        boolean previewCovering = rightPreviewOpen && !isDualPaneActive();
        return computeChatPaneVisible(
                activeStageMode, activeNavTab, roomShowing, remoteConversationPaneOpen, mobileDrawerOpen, previewCovering);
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

    void mountDrawerIntoHost(LinearLayout targetHost) {
        if (drawerContentRoot == null || targetHost == null) return;
        if (drawerContentRoot.getParent() == targetHost) return;
        if (drawerContentRoot.getParent() instanceof ViewGroup) {
            ((ViewGroup) drawerContentRoot.getParent()).removeView(drawerContentRoot);
        }
        targetHost.removeAllViews();
        targetHost.addView(drawerContentRoot, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT));
    }

    void applySplitPaneLayout(boolean animateModulePane) {
        if (chatPane == null) return;
        boolean dual = isDualPaneActive();
        if (dual) {
            mobileDrawerOpen = false;
            mobileRightDrawerOpen = false;
            if (drawerScrim != null) drawerScrim.setVisibility(View.GONE);
            if (mobileDrawerHost != null) mobileDrawerHost.setVisibility(View.GONE);
            if (mobileRightDrawerHost != null) mobileRightDrawerHost.setVisibility(View.GONE);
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
            if (btnDrawerToggle != null) {
                btnDrawerToggle.setVisibility(shouldAllowMobileDrawerInStage(activeStageMode, false)
                        ? View.VISIBLE : View.GONE);
            }
            if (btnPreviewToggle != null) {
                btnPreviewToggle.setVisibility(activeStageMode == StageMode.LOCAL_CHAT
                        ? View.VISIBLE : View.GONE);
            }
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
            refreshDrawerData();
            refreshRedesignChromeAndPages();
        });
    }

    @Override
    public void onOpenOrganDeckRequested() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            switchMainNavTab(MobileRedesignViews.TAB_TOOLBOX);
        });
    }

    @Override
    public void onOpenDeviceHealthRequested() {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            showDeviceHealthDialog();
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
        if (AutoStealthGuard.isTrueStealthActive(this)) {
            OverlayHudManager.dismissAll(this);
        }
        activityVisible = true;
        sActivityVisible = true;
        if (activeEmbeddedRemotePane != null) {
            activeEmbeddedRemotePane.setHostResumed(true);
        }
        if (activeProjectRoomDialog != null) {
            activeProjectRoomDialog.setHostResumed(true);
        }
        updateChatForegroundVisible();
        UiLayoutInspector.registerForeground(this);
        CommandCoordinator.attachSink(this);
        PrivilegeExecutor.ensureUserServiceAsync();
        View decorForResume = getWindow() != null ? getWindow().getDecorView() : rootContainer;
        Runnable resumeNetworkInit = () -> {
            if (isFinishing() || isDestroyed() || !activityVisible) return;
            if (!AutoStealthGuard.isLevel1ManualStealthActive(MainActivity.this)) {
                ExoRemoteClient.startOrEnsureMobileWorkerLoop(getApplicationContext());
                RemoteRelayCommandPoller.ensureSyncedWithHostState(getApplicationContext());
                ExoStreamHub.ensureSyncedWithHostState(getApplicationContext());
                SelfUpdateOrchestrator.pollAndPreDownloadIfPaired(getApplicationContext(), false);
                if (!ExoStreamHub.isStreamConnected()) {
                    // 息屏 Doze 唤醒回前台时立即打断退避或半开僵死连接，秒级拉起全双工加密直连
                    ExoStreamHub.notifyNetworkChanged(getApplicationContext());
                }
                ExoRemoteClient.registerNetworkChangeListener(getApplicationContext(), () -> runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || !activityVisible) return;
                    if (AutoStealthGuard.isLevel1ManualStealthActive(MainActivity.this)) return;
                    refreshNetworkStateCacheAsync(true);
                    AppExecutors.runIo(() -> ExoConnectionResilienceEngine.forceResetCircuitAndReprobeAllChannels(
                            getApplicationContext(), null));
                    RemoteRelayCommandPoller.notifyNetworkChanged(getApplicationContext());
                    ExoStreamHub.notifyNetworkChanged(getApplicationContext());
                    probeDesktopConnectionStatusAsync();
                    refreshPairConnectDialogIfNeeded(false);
                    if (isModuleVisible("exo") && activeExoProbeRunner != null) {
                        activeExoProbeRunner.run();
                    }
                }));
                refreshNetworkStateCacheAsync(true);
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
        refreshDrawerData();
        warmupAllSpacesInBackgroundAsync(false);
        refreshRedesignChromeAndPages();
        syncActiveRealtimeApprovalsUi();
        List<ExoRemoteClient.EngineQuestion> pendingPushed = CommandCoordinator.getPendingRemoteQuestions(getApplicationContext());
        if (!pendingPushed.isEmpty() && !offlineDemoController.isActive()) {
            mergeAndRenderEngineQuestions(pendingPushed);
        }
        showNextPendingIncomingPairRequestIfAny();
        refreshWirelessPairWizardIfShowing();
        refreshPairConnectDialogIfNeeded(true);
        maybeResumePendingBgRetryTaskIfReady(false);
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

    private void stopActiveVoiceCaptureSafely() {
        voiceHoldToTalkActive = false;
        voiceHoldCancelPending = false;
        manualVoiceStop = true;
        try {
            CommandCoordinator.cancelPendingContinuousVoiceTurn();
        } catch (Throwable ignored) {}
        try {
            UniversalVoiceEngine.cancelPendingImeVoiceTakeover("main_stop_voice");
            if (UniversalVoiceEngine.isListening()) {
                UniversalVoiceEngine.stopListening(this);
            }
        } catch (Throwable ignored) {}
    }

    @Override
    protected void onPause() {
        activityVisible = false;
        sActivityVisible = false;
        if (activeEmbeddedRemotePane != null) {
            activeEmbeddedRemotePane.setHostResumed(false);
        }
        if (activeProjectRoomDialog != null) {
            activeProjectRoomDialog.setHostResumed(false);
        }
        persistActiveLocalChatDraftAndScroll();
        stopActiveVoiceCaptureSafely();
        if (harnessShellController != null) {
            harnessShellController.flushLocalViewState();
        }
        compactProgressHandler.removeCallbacks(drawerSearchDebounceRunnable);
        compactProgressHandler.removeCallbacks(disconnectNoticeCheckRunnable);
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
    protected void onStop() {
        stopActiveVoiceCaptureSafely();
        if (harnessShellController != null) {
            harnessShellController.flushLocalViewState();
        }
        super.onStop();
    }

    @Override
    protected void onDestroy() {
        AdaptiveCameraLauncher.clearPendingSessions();
        RichContentViewerDialog.setDefaultFeedbackListener(null);
        SelfUpdateOrchestrator.removeBannerListener(mainSelfUpdateBannerListener);
        stopActiveVoiceCaptureSafely();
        unregisterUnifiedBackInvokedCallback();
        RecentSpacesStore.global(this).removeListener(recentSpacesListener);
        if (activeQuickSwitcherDialog != null && activeQuickSwitcherDialog.isShowing()) {
            try { activeQuickSwitcherDialog.dismiss(); } catch (Throwable ignored) {}
        }
        activeQuickSwitcherDialog = null;
        detachAnyEmbeddedChatControllers();
        if (harnessShellController != null) {
            harnessShellController.release();
        }
        for(RemoteConversationState saved:conversationStates.values())saved.dispose();
        conversationStates.clear();
        activityVisible = false;
        sActivityVisible = false;
        updateChatForegroundVisible();
        cancelActivePairApprovalPoll();
        compactProgressHandler.removeCallbacks(drawerSearchDebounceRunnable);
        compactProgressHandler.removeCallbacks(resumeEngineStatusSyncRunnable);
        compactProgressHandler.removeCallbacks(liveVaultDeckRefreshRunnable);
        stopCompactProgressTicker();
        removeActiveThinkingCard();
        if (rootContainer != null) rootContainer.removeCallbacks(viewportRelayoutRunnable);
        ModuleCraneAnimator.cancelAndReset(layoutTabPanel);
        ExoRemoteClient.unregisterNetworkChangeListener(getApplicationContext());
        // 先显式写入拒绝/取消结果再释放锁，防止唤醒线程按默认通过继续执行
        pendingApprovalRegistry.cancelAllAndRelease();
        for (CountDownLatch l : pendingLatches) {
            l.countDown();
        }
        pendingLatches.clear();
        UiLayoutInspector.clearForeground(this);
        FeedbackController.setBargeInCallback(null);
        FeedbackController.stopSpeaking();
        DualMemoryVault.removeChangeListener(vaultChangeListener);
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

    void switchTab(String rawTabId) {
        if (rawTabId == null || rawTabId.trim().isEmpty()) return;
        String tabId = rawTabId.trim();
        if ("apps".equalsIgnoreCase(tabId)) {
            tabId = "assets";
        } else if ("tab_exo".equalsIgnoreCase(tabId)) {
            tabId = "exo";
        } else if ("doctor".equalsIgnoreCase(tabId)) {
            closeMobileDrawer();
            showDeviceHealthDialog();
            return;
        }
        if ("chat".equals(tabId)) {
            if ("exo".equals(activeSideTab)) {
                cancelActivePairApprovalPoll();
            }
            activeTab = "chat";
            rightPreviewOpen = false;
            openLocalAssistantChat(null);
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

    void renderActiveTabPanel() {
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
            showDeviceHealthDialog();
        }
        if (scrollTabPanel != null) {
            scrollTabPanel.post(() -> scrollTabPanel.scrollTo(0, 0));
        }
    }

    private String getPlainModuleTitle(String tabId) {
        if ("exo".equals(tabId)) return "电脑高级联动";
        if ("console".equals(tabId)) return "快捷操作与后台副屏";
        if ("assets".equals(tabId)) return "应用直达与配方";
        if ("memory".equals(tabId)) return "备忘与长期偏好原稿";
        if ("doctor".equals(tabId)) return "设备体检与零件开关";
        return "进阶工具";
    }

    int getCurrentCardCols() {
        return currentLayoutSpec != null ? Math.max(1, currentLayoutSpec.cardCols) : 1;
    }

    /**
     * 自适应多列卡片网格：单列时纵向直排，多列时按列等宽排布并自动随文字撑高。
     */
    void addResponsiveCardGrid(LinearLayout parent, List<View> cards, int cols) {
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

    private void renderCapabilitiesTab() {
        legacyModuleTabsController.renderCapabilitiesTab();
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
        addFlexBtn(row3, "隐私隐身模式", theme.greenSoftHex(), theme.greenTextHex(),
                v -> runQuickLocal("开启隐身"));
        addFlexBtn(row3, "退出隐身恢复调试", theme.bg, theme.textPrimary,
                v -> runQuickLocal("退出隐身"));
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
        tvContTitle.setText("连续对话");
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
                    checked ? "连续对话：开" : "连续对话：关",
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
        tvShzHint.setText("不用装额外工具就能开启后台小屏幕（在后台查软件，不打断当前屏幕）；勾选下方应用可共享权限。玩游戏或开银行软件前点「隐私隐身模式」可立即关掉，需要时点「退出隐身恢复调试」恢复。");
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

    private void renderMemoryTab() {
        legacyModuleTabsController.renderMemoryTab();
    }

    void showEditPocketItemDialog(long itemId, String curTopic, String curNote) {
        pocketAndMemoryDialogController.showEditPocketItemDialog(itemId, curTopic, curNote);
    }

    /**
     * Tab 2: 🖥 电脑联动 (双向无线联动中心)
     */
    TextView activeExoDynSummaryView;
    LinearLayout activeExoPendingQuestionsBox;
    Runnable activeExoProbeRunner;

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

    String resolvePreferredDesktopTargetUrl(String explicitHint) {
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

    LinearLayout buildZeroFrictionPairActionsCard(String targetUrlHint, boolean showDiscoveredBanner) {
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
        pairConnectDialogController.cancelActivePairApprovalPoll();
    }

    private boolean hasLocalLanOrUsbLinkForPairing() {
        return pairConnectDialogController.hasLocalLanOrUsbLinkForPairing();
    }

    private void showNeedWifiForLanPairingDialog() {
        pairConnectDialogController.showNeedWifiForLanPairingDialog();
    }

    void startDirectionBApprovalFlow(String targetUrlHint) {
        pairConnectDialogController.startDirectionBApprovalFlow(targetUrlHint);
    }

    void showEnterDesktopSixDigitCodeDialog(String targetUrlHint) {
        pairConnectDialogController.showEnterDesktopSixDigitCodeDialog(targetUrlHint);
    }

    void submitDesktopSixDigitCodeAsync(String targetUrlHint, String sixDigitCode) {
        pairConnectDialogController.submitDesktopSixDigitCodeAsync(targetUrlHint, sixDigitCode);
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

    void askAiHowToConnectPc() {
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
                String stealthTip = "当前已开启隐私隐身模式，已停用所有网络探测（0 流量）。请先退出隐身后再搜寻电脑。";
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

    void applyCardColors(LinearLayout card, String fillHex, String strokeHex) {
        if (card == null) return;
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(ThemeManager.parseColorSafe(fillHex, ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY)));
        gd.setStroke(Math.max(1, dp(1)), ThemeManager.parseColorSafe(strokeHex, ThemeManager.parseColorSafe(theme.border, Color.GRAY)));
        gd.setCornerRadius(dp(theme.cornerRadiusDp));
        card.setBackground(gd);
    }

    private void renderExoPairedState() {
        exoDesktopPanelController.renderExoPairedState();
    }

    LinearLayout buildDeveloperManualFieldsBox(boolean includeDisconnect) {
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

    private void renderPendingQuestionsBox(
            LinearLayout container, ExoRemoteClient.ProbeStatus ps, TextView tvDynSummary) {
        exoDesktopPanelController.renderPendingQuestionsBox(container, ps, tvDynSummary);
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
            if (totalQuestions > 0) sb.append(totalQuestions).append(" 项待确认事项");
            sb.append("（请点下方按钮）");
            return sb.toString();
        }
        return "\n当前没有需要你审批或确认的卡点，可以直接在上方派活或传图。";
    }

    private String formatHumanExoDynamics(ExoRemoteClient.ProbeStatus ps) {
        return exoDesktopPanelController.formatHumanExoDynamics(ps);
    }

    private void openImportPairingDialog() {
        exoDesktopPanelController.openImportPairingDialog();
    }

    String readClipboardPlainText() {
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

    void copyPlainTextToClipboard(String label, String text, String toastMsg) {
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText(label, text != null ? text : ""));
            Toast.makeText(getApplicationContext(), toastMsg, Toast.LENGTH_SHORT).show();
        } else {
            Toast.makeText(getApplicationContext(), "无法访问系统剪贴板", Toast.LENGTH_SHORT).show();
        }
    }

    /**
     * 相机二合一路由判定（纯静态可单测）：
     * 优先拉起应用内 {@link LiveVisionCameraActivity}（顶栏自带「边看边问 / 实时离线提字」双模式切换），
     * 仅在隐身态、无相机硬件、权限不可用或应用内相机组件被禁用时优雅降级到系统相机。
     */
    static boolean shouldUseLiveVisionCamera(
            boolean stealthActive,
            boolean hasCameraHardware,
            boolean liveActivityAvailable,
            boolean cameraPermissionBlocked
    ) {
        return !stealthActive && hasCameraHardware && liveActivityAvailable && !cameraPermissionBlocked;
    }

    /**
     * 统一相机入口：优先拉起应用内 {@link LiveVisionCameraActivity}（兼顾单拍识图、边看边问与实时离线提字），
     * 若无相机权限/组件被禁用/拉起失败则自动优雅降级旧系统相机，彻底消除“拍照识图 vs 边看边问”双钮纠结。
     */
    void launchUnifiedCameraEntry(boolean preferLiveOcr) {
        int fallbackMode = preferLiveOcr ? CAMERA_MODE_OFFLINE_OCR : CAMERA_MODE_CHAT;
        boolean stealthActive = AutoStealthGuard.isTrueStealthActive(this);
        boolean hasCameraHardware = false;
        boolean liveActivityAvailable = false;
        boolean cameraPermissionBlocked = false;
        try {
            PackageManager pm = getPackageManager();
            if (pm != null) {
                hasCameraHardware = pm.hasSystemFeature(PackageManager.FEATURE_CAMERA_ANY)
                        || pm.hasSystemFeature(PackageManager.FEATURE_CAMERA);
                Intent probe = LiveVisionCameraActivity.buildLaunchIntent(
                        this,
                        preferLiveOcr ? LiveVisionCameraActivity.MODE_LIVE_OCR
                                : LiveVisionCameraActivity.MODE_LOOK_AND_ASK);
                liveActivityAvailable = pm.resolveActivity(probe, PackageManager.MATCH_DEFAULT_ONLY) != null;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                boolean granted = checkSelfPermission(android.Manifest.permission.CAMERA)
                        == PackageManager.PERMISSION_GRANTED;
                if (!granted) {
                    boolean askedBefore = getSharedPreferences("sm_runtime_perms", MODE_PRIVATE)
                            .getBoolean("camera_asked_once", false);
                    if (askedBefore && !shouldShowRequestPermissionRationale(android.Manifest.permission.CAMERA)) {
                        cameraPermissionBlocked = true;
                    } else {
                        getSharedPreferences("sm_runtime_perms", MODE_PRIVATE)
                                .edit().putBoolean("camera_asked_once", true).apply();
                    }
                }
            }
        } catch (Throwable ignored) {}

        if (shouldUseLiveVisionCamera(stealthActive, hasCameraHardware, liveActivityAvailable, cameraPermissionBlocked)) {
            try {
                String mode = preferLiveOcr
                        ? LiveVisionCameraActivity.MODE_LIVE_OCR
                        : LiveVisionCameraActivity.MODE_LOOK_AND_ASK;
                startActivity(LiveVisionCameraActivity.buildLaunchIntent(this, mode));
                return;
            } catch (Throwable ignored) {}
        }
        launchCameraCapture(fallbackMode);
    }

    void launchCameraCapture(int cameraMode) {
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
            SelfDiagnostics.log("CAMERA", "launchCameraCapture err: " + t.getMessage());
            Toast.makeText(getApplicationContext(), "暂时无法启动相机，请检查相机权限或改用相册选图", Toast.LENGTH_LONG).show();
        }
    }

    void promptNoteAndSendToExo(final String imageB64, final String defaultLabel) {
        exoDesktopPanelController.promptNoteAndSendToExo(imageB64, defaultLabel);
    }

    private static String buildAiOnboardingCardText(Context ctx) {
        return ExoDesktopPanelController.buildAiOnboardingCardText(ctx);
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

    private void renderDoctorReadinessCards(LinearLayout reportBox, ShellMindDoctor.DoctorReport rep) {
        legacyModuleTabsController.renderDoctorReadinessCards(reportBox, rep);
    }

    private static String sanitizeDoctorJargon(String raw) {
        return LegacyModuleTabsController.sanitizeDoctorJargon(raw);
    }

    void runQuickLocal(String phrase) {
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

    void requestMicrophonePermission() {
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

    void launchSettingsIntentWithFallback(Intent intent) {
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

    Button addFlexBtnRet(LinearLayout row, String label, String bgHex, String fgHex, View.OnClickListener listener) {
        addFlexBtn(row, label, bgHex, fgHex, listener);
        return (Button) row.getChildAt(row.getChildCount() - 1);
    }

    TextView makeSectionHeader(String text) {
        ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK));
        tv.setTextSize(13.5f);
        tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    // ==================== Chat 台面欢迎卡与消息流 ====================

    private boolean welcomeCardShowingBootstrap = false;

    private void addWelcomeCard() {
        boolean needsInitialSetup = AiBootstrapCoordinator.shouldShowInitialBootstrap(this);
        welcomeCardShowingBootstrap = needsInitialSetup;

        LinearLayout emptyWrap = new LinearLayout(this);
        emptyWrap.setTag("welcome_card");
        emptyWrap.setOrientation(LinearLayout.VERTICAL);
        emptyWrap.setGravity(Gravity.CENTER_HORIZONTAL);
        emptyWrap.setPadding(dp(12), dp(42), dp(12), dp(22));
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
        int eIconPx = dp(22);
        FrameLayout.LayoutParams eIconLp = new FrameLayout.LayoutParams(eIconPx, eIconPx, Gravity.CENTER);
        emblemBox.addView(ivEmblem, eIconLp);
        LinearLayout.LayoutParams emblemLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        emblemLp.bottomMargin = dp(16);
        emptyWrap.addView(emblemBox, emblemLp);

        TextView tvTitle = new TextView(this);
        tvTitle.setText(needsInitialSetup ? "你想用哪位 AI 帮忙？" : "有什么事，直接说就行");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(19.5f * theme.fontScale);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setGravity(Gravity.CENTER);
        emptyWrap.addView(tvTitle);

        TextView tvSub = new TextView(this);
        tvSub.setText(needsInitialSetup
                ? "接好以后，直接告诉我你想做什么。需要操作手机或联系电脑时，我会带你准备好。"
                : "记备忘、整理笔记、查看电脑文件，或者在下方输入框直接提问。");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12.8f * theme.fontScale);
        tvSub.setGravity(Gravity.CENTER);
        tvSub.setLineSpacing(dp(2), 1.0f);
        tvSub.setPadding(dp(14), dp(6), dp(14), dp(22));
        emptyWrap.addView(tvSub);

        LinearLayout chipList = new LinearLayout(this);
        chipList.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams listLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        chipList.setLayoutParams(listLp);

        if (needsInitialSetup) {
            Object[][] onboardingCards = {
                    {MonoIcons.Icon.SETTINGS, "在手机上接入 AI",
                            "只有手机也可以，可先从 DeepSeek 或其他官方服务开始",
                            (Runnable) this::showSimpleAiBootstrapDialog},
                    {MonoIcons.Icon.LINK, "连接电脑上的助手",
                            "连接电脑并查看哪些现有助手能帮上忙",
                            (Runnable) this::showPairConnectDialog},
                    {MonoIcons.Icon.CAMERA, "暂时跳过",
                            "先用本机拍照识字、记备忘等已可用功能",
                            (Runnable) () -> {
                                AiBootstrapCoordinator.markUserSkippedBootstrap(MainActivity.this, true);
                                removeWelcomeCardIfPresent();
                                addBubble("随身助理",
                                        "好，已先跳过接入。点左下角「+」可直接使用拍照识字或记备忘；以后随时点顶部即可接入 AI。",
                                        false);
                                addInlineGentlePillAction("马上拍照识字", v -> launchCameraCapture(CAMERA_MODE_OFFLINE_OCR));
                                addInlineGentlePillAction("记一条临时备忘", v -> showQuickTempMemoDialog());
                            }}
            };
            for (Object[] item : onboardingCards) {
                MonoIcons.Icon icon = (MonoIcons.Icon) item[0];
                String label = (String) item[1];
                String sub = (String) item[2];
                Runnable action = (Runnable) item[3];

                LinearLayout card = new LinearLayout(this);
                card.setOrientation(LinearLayout.HORIZONTAL);
                card.setBaselineAligned(false);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(dp(15), dp(13), dp(14), dp(13));
                GradientDrawable cbg = new GradientDrawable();
                cbg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY));
                cbg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
                cbg.setCornerRadius(dp(15));
                card.setBackground(cbg);
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                clp.bottomMargin = dp(10);
                card.setLayoutParams(clp);

                ImageView ivLeft = new ImageView(this);
                ivLeft.setImageDrawable(MonoIcons.create(this, icon, 17, textPrimary));
                LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                ilp.setMarginEnd(dp(11));
                card.addView(ivLeft, ilp);

                LinearLayout txtCol = new LinearLayout(this);
                txtCol.setOrientation(LinearLayout.VERTICAL);
                txtCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

                TextView tvLbl = new TextView(this);
                tvLbl.setText(label);
                tvLbl.setTextColor(textPrimary);
                tvLbl.setTextSize(13.8f * theme.fontScale);
                tvLbl.setTypeface(null, Typeface.BOLD);
                txtCol.addView(tvLbl);

                TextView tvDesc = new TextView(this);
                tvDesc.setText(sub);
                tvDesc.setTextColor(textSub);
                tvDesc.setTextSize(11.6f * theme.fontScale);
                tvDesc.setPadding(0, dp(3), 0, 0);
                txtCol.addView(tvDesc);
                card.addView(txtCol);

                ImageView ivArrow = new ImageView(this);
                ivArrow.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CHEVRON_RIGHT, 14, textMuted));
                card.addView(ivArrow, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

                card.setOnClickListener(v -> action.run());
                chipList.addView(card);
            }

            TextView tvDirectAdv = new TextView(this);
            tvDirectAdv.setText("已有密钥或自己的模型服务？直接设置");
            tvDirectAdv.setTextColor(textSub);
            tvDirectAdv.setTextSize(12f);
            tvDirectAdv.setGravity(Gravity.CENTER);
            tvDirectAdv.setPadding(dp(8), dp(6), dp(8), dp(6));
            tvDirectAdv.setOnClickListener(v -> showModelAndApiDialog());
            chipList.addView(tvDirectAdv);
        } else {
            Object[][] starters = {
                    {MonoIcons.Icon.FILE, "帮我记个取件码", "帮我记个取件码：菜鸟驿站 4-2-1088（体验可划掉）"},
                    {MonoIcons.Icon.LIST, "整理一段零碎笔记", "帮我整理这段文字：明天上午九点找导师签字，顺便去打印店拿报告，下午两点开组会，记得带电脑充电器"},
                    {MonoIcons.Icon.SETTINGS, "帮我打开系统设置", "帮我打开系统设置"}
            };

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
            md.append("\n也可以从左侧滑开抽屉，点底部「设置」→ 展开「更多设置」查看应用直达或开启更多权限。");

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

    private boolean hasUsableLiveAgentNow() {
        ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
        boolean usingPhoneLocal = "local_only".equals(ConfigManager.getExoRouteMode(this));
        if (!usingPhoneLocal && snap.isEngineConnected()) {
            return true;
        }
        if (snap.localModelConfigured) {
            CapabilityEvidenceStore.ModelEvidence ev = CapabilityEvidenceStore.getPrimaryModelEvidence(this);
            return !ev.isKnownBroken();
        }
        return false;
    }

    private void submitInputFromWorkbench() {
        String text = etInput != null ? etInput.getText().toString().trim() : "";
        String img = pendingImageJpegB64;
        List<HarnessSessionStore.Attachment> savedAttachments = new ArrayList<>();
        for (PendingAttachmentDraft draft : pendingAttachmentDrafts) {
            if (draft != null && draft.attachment != null) {
                savedAttachments.add(draft.attachment);
                if ((img == null || img.isEmpty()) && draft.imageBase64 != null && !draft.imageBase64.isEmpty()) {
                    img = draft.imageBase64;
                }
            }
        }
        boolean hasMedia = (img != null && !img.isEmpty()) || !savedAttachments.isEmpty();
        if (text.isEmpty() && !hasMedia) return;
        if (!shouldAllowWorkbenchSendAndClearDraft(text, hasMedia, CommandCoordinator.isAgentLoopRunning())) {
            toast("当前有任务正在处理，请稍候或先点停下后再发送（草稿已保留）");
            return;
        }
        if (("/doctor".equalsIgnoreCase(text) || "\uFF0Fdoctor".equalsIgnoreCase(text))
                && !hasMedia) {
            if (etInput != null) etInput.setText("");
            clearPendingAttachments();
            setPlusSheetOpen(false);
            updateVoiceSendButtonUi();
            showDeviceHealthDialog();
            return;
        }
        // 严格遵守“有可用 Agent 全交 Agent，仅无可用 Agent 时本机兜底直达”原则，绝不硬截胡正常愿望
        if (!hasMedia && !hasUsableLiveAgentNow()) {
            FeatureActionCatalog.ActionEntry direct = FeatureActionCatalog.matchDirectIntent(text);
            if (direct != null) {
                if (etInput != null) etInput.setText("");
                clearPendingAttachments();
                setPlusSheetOpen(false);
                updateVoiceSendButtonUi();
                removeWelcomeCardIfPresent();
                addBubble("我", text, true);
                addBubble("随身助理", "已为你打开「" + direct.title + "」。" + direct.subtitle + "。", false);
                addInlineGentlePillAction("再次打开「" + direct.title + "」",
                        v -> executeFeatureActionById(direct.id));
                executeFeatureActionById(direct.id);
                return;
            }
        }
        lastSubmittedUserDraft = text;
        CommandCoordinator.dispatchMultimodalAsync(this, text, img, null, false, false, savedAttachments);
        if (etInput != null) etInput.setText("");
        clearPendingAttachments();
        setPlusSheetOpen(false);
        updateVoiceSendButtonUi();
    }

    void executeFeatureActionById(String actionId) {
        if (actionId == null || actionId.isEmpty()) return;
        if (FeatureActionCatalog.ACTION_MODEL_KEY.equals(actionId)) {
            showModelAndApiDialog();
        } else if (FeatureActionCatalog.ACTION_PAIR_PC.equals(actionId)
                || FeatureActionCatalog.ACTION_REMOTE_RELAY.equals(actionId)) {
            showPairConnectDialog();
        } else if (FeatureActionCatalog.ACTION_PC_FILES.equals(actionId)) {
            showDesktopFilesBrowserDialog();
        } else if (FeatureActionCatalog.ACTION_PC_CONTROL.equals(actionId)) {
            if (captureCurrentConnectionSnapshot().isEngineConnected()) {
                showDesktopQuickControlDialog();
            } else {
                toast("当前暂未连上电脑，请先连接电脑");
                showPairConnectDialog();
            }
        } else if (FeatureActionCatalog.ACTION_BG_DISPLAY.equals(actionId)) {
            showWirelessPairingStepWizard();
        } else if (FeatureActionCatalog.ACTION_STEALTH.equals(actionId)) {
            showPrivacyAndStealthDialog();
        } else if (FeatureActionCatalog.ACTION_OFFLINE_OCR.equals(actionId)) {
            launchCameraCapture(CAMERA_MODE_OFFLINE_OCR);
        } else if (FeatureActionCatalog.ACTION_DIAGNOSTICS.equals(actionId)) {
            showDeviceHealthDialog();
        } else if (FeatureActionCatalog.ACTION_DESKTOP_REPORTS.equals(actionId)) {
            startActivity(new Intent(this, DesktopReportActivity.class));
        } else if (FeatureActionCatalog.ACTION_PROJECT_ROOM.equals(actionId)) {
            openProjectRoom(ExoHostProfileStore.getActiveHost(this));
        } else if (FeatureActionCatalog.ACTION_MULTI_BRAIN_TOPIC.equals(actionId)) {
            showMultiBrainTopicEntryDialog();
        } else if (FeatureActionCatalog.ACTION_APP_UPDATE.equals(actionId)) {
            showAboutAndUpdateDialog();
        } else if (FeatureActionCatalog.ACTION_TURN_REPLIES.equals(actionId)) {
            startActivity(TurnReplyAlerts.open(this, ""));
        } else if (FeatureActionCatalog.ACTION_TOOLBOX.equals(actionId)) {
            showToolboxQuickSheetDialog();
        } else if (FeatureActionCatalog.ACTION_TASKS_SCHEDULE.equals(actionId)) {
            showNotificationHubAndSchedulerDialog();
        }
    }

    void handlePickedOrCapturedImageForChat(
            final VisionGateway.ImagePayload payload,
            final String sourceLabel
    ) {
        if (payload == null) {
            Toast.makeText(getApplicationContext(), "图片读取失败", Toast.LENGTH_SHORT).show();
            return;
        }
        ConnectionStateEngine.Snapshot curSnap = captureCurrentConnectionSnapshot();
        boolean usingPhoneLocal = "local_only".equals(ConfigManager.getExoRouteMode(this))
                || !curSnap.isEngineConnected();
        boolean hasAiBrain = curSnap.localModelConfigured || curSnap.isEngineConnected();
        if (!hasAiBrain) {
            runOfflineOcrOnJpegBase64Async(payload.base64, sourceLabel);
            return;
        }
        // 仅当当前主模型经真实上游调用明确拒收过图片时才弹窗提醒，未实测模型允许直接传图验证
        if (usingPhoneLocal && curSnap.localModelConfigured) {
            CapabilityEvidenceStore.ModelEvidence ev = CapabilityEvidenceStore.getPrimaryModelEvidence(this);
            if (ev.isVisionExplicitlyUnsupported()) {
                String modelLabel = resolveLocalModelShortLabel();
                showThemedDialog(createThemedDialogBuilder()
                        .setTitle("当前助手只能读文字")
                        .setMessage("「" + modelLabel + "」不支持直接看图片。你可以选择：\n\n"
                                + "1. 仅用手机离线提取图中的文字（原图留在本机，不上传）\n"
                                + "2. 切换到支持看图的助手或电脑")
                        .setPositiveButton("离线提取图中文字", (d, w) ->
                                runOfflineOcrOnJpegBase64Async(payload.base64, sourceLabel))
                        .setNeutralButton("切换助手", (d, w) -> showAgentHostSwitcherDialog())
                        .setNegativeButton("取消", null));
                return;
            }
        }
        addPendingImageAttachmentDraft(payload, sourceLabel);
    }

    private void addPendingImageAttachmentDraft(
            final VisionGateway.ImagePayload payload,
            final String sourceLabel
    ) {
        if (payload == null || payload.base64 == null || payload.base64.isEmpty()) return;
        final String label = (sourceLabel != null && !sourceLabel.trim().isEmpty())
                ? sourceLabel.trim() : "图片";
        final String fileName = label.endsWith(".jpg") || label.endsWith(".jpeg") || label.endsWith(".png")
                ? label : (label + ".jpg");
        pendingImageJpegB64 = payload.base64;
        updateVoiceSendButtonUi();
        AppExecutors.runBackground(() -> {
            HarnessSessionStore.Attachment saved = ChatAttachmentMedia.saveJpegBase64AsAttachment(
                    getApplicationContext(), payload.base64, fileName);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (saved == null) {
                    toast("图片暂存失败，请重试");
                    return;
                }
                pendingAttachmentDrafts.add(new PendingAttachmentDraft(
                        saved, payload.base64, payload.width, payload.height));
                pendingImageJpegB64 = payload.base64;
                renderPendingAttachmentsPreviewBar();
                updateVoiceSendButtonUi();
            });
        });
    }

    private void clearPendingAttachments() {
        pendingAttachmentDrafts.clear();
        pendingImageJpegB64 = null;
        renderPendingAttachmentsPreviewBar();
    }

    private void renderPendingAttachmentsPreviewBar() {
        if (pendingAttachmentPreviewScroll == null || pendingAttachmentPreviewHost == null || theme == null) return;
        pendingAttachmentPreviewHost.removeAllViews();
        if (pendingAttachmentDrafts.isEmpty()) {
            pendingAttachmentPreviewScroll.setVisibility(View.GONE);
            return;
        }
        pendingAttachmentPreviewScroll.setVisibility(View.VISIBLE);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.WHITE);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.LTGRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int thumbPx = dp(64);
        int cornerPx = dp(10);

        for (int i = 0; i < pendingAttachmentDrafts.size(); i++) {
            final int idx = i;
            final PendingAttachmentDraft draft = pendingAttachmentDrafts.get(i);
            if (draft == null || draft.attachment == null) continue;
            final HarnessSessionStore.Attachment att = draft.attachment;

            FrameLayout chipWrap = new FrameLayout(this);
            LinearLayout.LayoutParams cwLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            cwLp.setMarginEnd(dp(10));
            chipWrap.setLayoutParams(cwLp);

            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.HORIZONTAL);
            card.setBaselineAligned(false);
            card.setGravity(Gravity.CENTER_VERTICAL);
            GradientDrawable cardBg = new GradientDrawable();
            cardBg.setColor(surfaceColor);
            cardBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
            cardBg.setCornerRadius(dp(12));
            card.setBackground(cardBg);
            card.setPadding(dp(6), dp(6), dp(26), dp(6));

            ImageView ivThumb = new ImageView(this);
            ivThumb.setScaleType(ImageView.ScaleType.CENTER_CROP);
            ivThumb.setBackgroundColor(ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY));
            ivThumb.setClipToOutline(true);
            ivThumb.setOutlineProvider(new ViewOutlineProvider() {
                @Override
                public void getOutline(View view, Outline outline) {
                    outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), cornerPx);
                }
            });
            ivThumb.setLayoutParams(new LinearLayout.LayoutParams(thumbPx, thumbPx));
            ChatAttachmentMedia.loadThumbnailAsync(ivThumb, att.localPath, thumbPx * 2, thumbPx * 2);
            card.addView(ivThumb);

            LinearLayout infoCol = new LinearLayout(this);
            infoCol.setOrientation(LinearLayout.VERTICAL);
            infoCol.setPadding(dp(9), 0, dp(2), 0);
            infoCol.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            TextView tvName = new TextView(this);
            tvName.setText(!att.displayName.isEmpty() ? att.displayName : "图片");
            tvName.setTextColor(textPrimary);
            tvName.setTextSize(12.2f);
            tvName.setTypeface(null, Typeface.BOLD);
            tvName.setMaxWidth(dp(128));
            tvName.setSingleLine(true);
            tvName.setEllipsize(TextUtils.TruncateAt.END);
            infoCol.addView(tvName);

            String meta = (draft.width > 0 && draft.height > 0 ? (draft.width + "×" + draft.height + " · ") : "")
                    + HarnessSessionStore.Attachment.formatSize(att.sizeBytes);
            TextView tvMeta = new TextView(this);
            tvMeta.setText(!meta.isEmpty() ? meta : "点此看原图");
            tvMeta.setTextColor(textSub);
            tvMeta.setTextSize(11f);
            tvMeta.setSingleLine(true);
            tvMeta.setPadding(0, dp(3), 0, 0);
            infoCol.addView(tvMeta);

            TextView tvPreviewTip = new TextView(this);
            tvPreviewTip.setText("点击看大图");
            tvPreviewTip.setTextColor(ThemeManager.parseColorSafe(theme.accent, Color.DKGRAY));
            tvPreviewTip.setTextSize(10.8f);
            tvPreviewTip.setPadding(0, dp(2), 0, 0);
            infoCol.addView(tvPreviewTip);

            card.addView(infoCol);
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(v -> ChatAttachmentMedia.showFullImageViewer(
                    MainActivity.this, new File(att.localPath), att.displayName));

            FrameLayout.LayoutParams cardLp = new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT);
            cardLp.topMargin = dp(4);
            cardLp.setMarginEnd(dp(4));
            chipWrap.addView(card, cardLp);

            ImageView btnRemove = new ImageView(this);
            int rmSize = dp(22);
            btnRemove.setPadding(dp(5), dp(5), dp(5), dp(5));
            btnRemove.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CLOSE, 11, Color.WHITE));
            GradientDrawable rmBg = new GradientDrawable();
            rmBg.setShape(GradientDrawable.OVAL);
            rmBg.setColor(0xCC222624);
            btnRemove.setBackground(rmBg);
            btnRemove.setContentDescription("移除附件");
            btnRemove.setOnClickListener(v -> {
                if (idx >= 0 && idx < pendingAttachmentDrafts.size()) {
                    pendingAttachmentDrafts.remove(idx);
                }
                pendingImageJpegB64 = pendingAttachmentDrafts.isEmpty()
                        ? null
                        : pendingAttachmentDrafts.get(pendingAttachmentDrafts.size() - 1).imageBase64;
                renderPendingAttachmentsPreviewBar();
                updateVoiceSendButtonUi();
            });
            FrameLayout.LayoutParams rmLp = new FrameLayout.LayoutParams(rmSize, rmSize, Gravity.TOP | Gravity.END);
            chipWrap.addView(btnRemove, rmLp);

            pendingAttachmentPreviewHost.addView(chipWrap);
        }
    }

    private void runOfflineOcrOnJpegBase64Async(final String jpegB64, final String sourceLabel) {
        if (jpegB64 == null || jpegB64.isEmpty()) {
            toast("图片读取失败");
            return;
        }
        removeWelcomeCardIfPresent();
        addSystemNote("正在离线识别图片中的文字（无需联网和密钥）…");
        new Thread(() -> {
            LocalOcrEngine.OcrResult res = LocalOcrEngine.recognizeJpegBase64Sync(
                    getApplicationContext(), jpegB64, 0, 0, LocalOcrEngine.COLD_START_TIMEOUT_MS);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (res != null && res.hasReadableText()) {
                    addBubble("离线识字 · " + sourceLabel, res.compactText, false);
                    addInlineGentlePillAction("连电脑或配 AI 深度解读图片",
                            v -> showAgentHostSwitcherDialog());
                } else {
                    addBubble("离线识字", "这张图片里没有识别到清晰文字，换个角度拍清晰一点再试，或者接上 AI 模型帮你看图。", false);
                }
            });
        }, "sm-offline-ocr").start();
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
        if ("deepseek-flash".equalsIgnoreCase(rawModel)) return "DeepSeek Flash";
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
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                && !UniversalVoiceEngine.canUseImeWithoutRecordAudio(getApplicationContext(), true)) {
            startVoiceAfterRecordPerm = false;
            requestMicrophonePermission();
            return;
        }
        startChatVoiceCapture(false);
    }

    private void resetVoiceInputButtonUi() {
        runOnUiThread(() -> {
            updateVoiceSendButtonUi();
            updateTopConnectionPill();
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
                    if (isFinishing() || isDestroyed()) return;
                    if (etInput != null) {
                        etInput.requestFocus();
                        etInput.setHint("正在打开输入法语音...");
                        android.view.inputmethod.InputMethodManager imm =
                                (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                        if (imm != null) imm.showSoftInput(etInput, 0);
                    }
                });
            }

            @Override
            public boolean isImeTargetEditTextFocused() {
                return !isFinishing() && !isDestroyed() && activityVisible
                        && activeStageMode == StageMode.LOCAL_CHAT
                        && etInput != null && etInput.isFocused();
            }

            @Override
            public void onImeAutoVoiceResult(UniversalVoiceEngine.ImeVoiceOutcome outcome, String honestHint) {
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed() || outcome == UniversalVoiceEngine.ImeVoiceOutcome.CANCELLED) {
                        return;
                    }
                    if (outcome == UniversalVoiceEngine.ImeVoiceOutcome.CLICKED) {
                        if (etInput != null) {
                            etInput.setHint("正在用输入法语音听写，说完点发送...");
                        }
                        return;
                    }
                    // 未找到或未点中输入法语音键时：保持键盘打开、光标留在输入框，给出诚实平静提示
                    if (etInput != null) {
                        etInput.requestFocus();
                        etInput.setHint("键盘已打开，点输入法语音键说话或直接打字...");
                    }
                    if (honestHint != null && !honestHint.trim().isEmpty()) {
                        Toast.makeText(getApplicationContext(), honestHint.trim(), Toast.LENGTH_SHORT).show();
                    }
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
        wirelessPairingWizardDialog.refreshIfShowing();
    }

    private boolean isWifiAdbEnabledNow() {
        return wirelessPairingWizardDialog.isWifiAdbEnabledNow();
    }

    private void showBgDisplayRunningStatusDialog() {
        wirelessPairingWizardDialog.showBgDisplayRunningStatusDialog();
    }

    public void showWirelessPairingStepWizard() {
        wirelessPairingWizardDialog.showWirelessPairingStepWizard();
    }

    private void openAttachmentMenu() {
        List<String> labels = new ArrayList<>();
        labels.add("现场拍照发给助理");
        labels.add("从相册选择图片");
        labels.add("抓取当前画面");
        labels.add("检查页面显示有没有遮挡");
        labels.add("让电脑深度思考回答");
        if (pendingImageJpegB64 != null || !pendingAttachmentDrafts.isEmpty()) {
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
                                    addPendingImageAttachmentDraft(payload, "当前画面截屏");
                                } else {
                                    Toast.makeText(getApplicationContext(), "抓屏失败，请改从相册选图", Toast.LENGTH_SHORT).show();
                                }
                            });
                        }).start();
                    } else if (which == 3) {
                        runUiLayoutSelfCheck();
                    } else if (which == 4) {
                        String cur = etInput != null ? etInput.getText().toString().trim() : "";
                        if (!shouldAllowWorkbenchSendAndClearDraft(cur, false, CommandCoordinator.isAgentLoopRunning())) {
                            toast(cur.isEmpty()
                                    ? "请先输入想让电脑深度思考的问题"
                                    : "当前有任务正在处理，请稍候后再发（草稿已保留）");
                            return;
                        }
                        lastSubmittedUserDraft = cur;
                        switchTab("chat");
                        CommandCoordinator.dispatchEscalatedToMainBrainAsync(this, cur);
                        if (etInput != null) etInput.setText("");
                    } else if (which == 5) {
                        clearPendingAttachments();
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
        if (AdaptiveCameraLauncher.handleActivityResult(this, requestCode, resultCode, data)) return;
        if(PairedUpdate.activityResult(this,requestCode,resultCode))return;
        if (conversationState != null && conversationState.picker.result(requestCode,resultCode,data)) return;
        if (requestCode == REQ_PICK_IMAGE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            final Uri uri = data.getData();
            final boolean uploadToSandbox = pendingSandboxUploadAfterPick;
            pendingSandboxUploadAfterPick = false;
            AppExecutors.runBackground(() -> {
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
                runOnUiThread(() -> handlePickedOrCapturedImageForChat(payload, "相册图片"));
            });
        } else if (requestCode == REQ_PICK_IMAGE) {
            pendingSandboxUploadAfterPick = false;
        } else if (requestCode == REQ_PICK_FILE && resultCode == RESULT_OK && data != null && data.getData() != null) {
            handlePickedFileForShareOrSend(data.getData());
        } else if (requestCode == REQ_PICK_LOCAL_DOC && resultCode == RESULT_OK && data != null && data.getData() != null) {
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
            AppExecutors.runBackground(() -> {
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
                    } else if (camMode == CAMERA_MODE_OFFLINE_OCR) {
                        runOfflineOcrOnJpegBase64Async(finalPayload.base64, "现场拍照");
                    } else {
                        handlePickedOrCapturedImageForChat(finalPayload, "现场拍照");
                    }
                });
            });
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
                if (wirelessPairingWizardDialog.isShowing()) {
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
        onUserTurn(text, Collections.emptyList());
    }

    @Override
    public void onUserTurn(final String text, final List<HarnessSessionStore.Attachment> attachments) {
        runOnUiThread(() -> {
            if (offlineDemoController.isActive()) {
                exitOfflineDemoMode();
            }
            if (!"chat".equals(activeTab)) switchTab("chat");
            removeWelcomeCardIfPresent();
            activePendingStatusView = null;
            removeActiveThinkingCard();
            if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            trackUserPrompt(text);
            addBubble("你", text, true, false, Collections.emptyList(), attachments);
            showActiveThinkingCard("正在思考中…");
            scrollToBottomForce();
            syncSessionBarFromDiskQuietly();
        });
    }

    @Override
    public void onFastReflexHit(FastNluEngine.FastResult result) {
        recordAudit(true, "本地秒执行", result.badge, "已自动备份操作前状态", result.summary);
        runOnUiThread(() -> {
            activePendingStatusView = null;
            removeActiveThinkingCard();
            if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            String badge = MonoIcons.stripColorEmoji(result.badge != null ? result.badge : "");
            String body = MonoIcons.stripColorEmoji(result.summary != null ? result.summary : "");
            if (badge.contains("体检")) {
                body = sanitizeDoctorJargon(body)
                        + "\n\n也可从左侧滑开抽屉，点底部「设置」→ 展开「更多设置」→「设备状态体检」查看并开启权限。";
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
            syncSessionBarFromDiskQuietly();
        });
    }

    private void addInlineGentlePillAction(String label, View.OnClickListener listener) {
        chatTimelineCardRenderer.addInlineGentlePillAction(label, listener);
    }

    @Override
    public void onNeedAiSetupPrompt(final String userText, final String shortMsg) {
        if (userText != null && !userText.trim().isEmpty()) {
            AiBootstrapCoordinator.savePendingWish(getApplicationContext(), userText);
        }
        runOnUiThread(() -> {
            activePendingStatusView = null;
            removeActiveThinkingCard();
            if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
            addNeedAiSetupCard(shortMsg);
            syncSessionBarFromDiskQuietly();
        });
    }

    private void addNeedAiSetupCard(String shortMsg) {
        chatTimelineCardRenderer.addNeedAiSetupCard(shortMsg);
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
            removeActiveThinkingCard();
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
    public void onDesktopConnectionLost(final String reason) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            clearDesktopOnlineCacheAndRefreshUi(reason);
        });
    }

    @Override
    public void onStreamStateChanged(final String transportMode, final String channelUsed, final boolean fullDuplex) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (fullDuplex && channelUsed != null && !channelUsed.trim().isEmpty()) {
                ChannelSyncState next = reconcileChannelCacheAfterEngineSuccess(
                        usbConnectedCached, desktopConnectedCached, remoteEngineOnlineCached, channelUsed);
                usbConnectedCached = next.usbConnected;
                desktopConnectedCached = next.desktopConnected;
                remoteEngineOnlineCached = next.remoteEngineOnline;
            }
            updateTopConnectionPill();
            refreshDrawerData();
            refreshPairConnectDialogIfNeeded(false);
        });
    }

    @Override
    public void onStreamMirrorUpdated(final ExoStreamHub.MirrorSnapshot mirror) {
        if (mirror == null) return;
        latestStreamMirror = mirror;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (!mirror.hosts.isEmpty()) {
                cachedEngineHosts = mirror.hosts;
                ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(getApplicationContext());
                syncSelectedAgentHostDisplayNameFromLiveHosts(activeHost, mirror.hosts);
            }
            updateTopConnectionPill();
        });
    }

    @Override
    public void onStreamAssistantDelta(
            final String requestId,
            final String actorLabel,
            final String accumulatedText,
            final String stageNote,
            final JSONObject artifact
    ) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            renderOrUpdateStreamingAssistantBubble(requestId, actorLabel, accumulatedText, stageNote, artifact);
        });
    }

    @Override
    public void onStreamAssistantDone(
            final String requestId,
            final String actorLabel,
            final String finalText,
            final boolean ok,
            final String error
    ) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            finalizeStreamingAssistantBubble(requestId, actorLabel, finalText, ok, error);
        });
    }

    @Override
    public void onStreamDecisionRevoked(final List<String> resolvedIds) {
        if (resolvedIds == null || resolvedIds.isEmpty()) return;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            boolean removed = false;
            for (int i = activeEngineQuestions.size() - 1; i >= 0; i--) {
                ExoRemoteClient.EngineQuestion q = activeEngineQuestions.get(i);
                if (q != null && resolvedIds.contains(q.questionId)) {
                    activeEngineQuestions.remove(i);
                    removed = true;
                }
            }
            if (removed) {
                renderEngineQuestionsUi();
            }
        });
    }

    @Override
    public void onStreamControlAck(
            final String action, final boolean ok, final String message, final JSONObject raw) {
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            String cleanMsg = MonoIcons.stripColorEmoji(message != null ? message : "").trim();
            if (ok) {
                toast(!cleanMsg.isEmpty() ? cleanMsg : ExoStreamHub.formatDefaultControlSuccessMessage(action));
            } else {
                toastLong(!cleanMsg.isEmpty() ? ("电脑控制未生效：" + cleanMsg) : "电脑控制指令执行失败");
            }
            updateTopConnectionPill();
        });
    }

    private void renderOrUpdateStreamingAssistantBubble(
            String requestId,
            String actorLabel,
            String accumulatedText,
            String stageNote,
            JSONObject artifact
    ) {
        chatTimelineCardRenderer.renderOrUpdateStreamingAssistantBubble(
                requestId, actorLabel, accumulatedText, stageNote, artifact);
    }

    private void finalizeStreamingAssistantBubble(
            String requestId,
            String actorLabel,
            String finalText,
            boolean ok,
            String error
    ) {
        chatTimelineCardRenderer.finalizeStreamingAssistantBubble(
                requestId, actorLabel, finalText, ok, error);
    }

    @Override
    public boolean isDesktopOnlineCachedForRouting() {
        return !AutoStealthGuard.isLevel1ManualStealthActive(this)
                && (usbConnectedCached || desktopConnectedCached || remoteEngineOnlineCached);
    }

    @Override
    public void onRemoteChannelHandoff(
            final String message, final String url, final String channelLabel, final String userPrompt) {
        runOnUiThread(() -> {
            activePendingStatusView = null;
            removeActiveThinkingCard();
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
            boolean prevBgActive = bgVirtualDisplayTaskActive;
            bgVirtualDisplayTaskActive = backgroundAppActive;
            if (bgProgressBanner != null && tvBgProgressPill != null) {
                if (backgroundAppActive) {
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
                    chatTimelineCardRenderer.updateActiveThinkingTextIfVisible(label);
                } else {
                    bgProgressBanner.setVisibility(View.GONE);
                    if (bgPeekPanel != null) bgPeekPanel.setVisibility(View.GONE);
                    // 纯文字思考步骤只刷新思考卡文字，绝不触发后台隐身副屏假卡片
                    if (!cleanStep.isEmpty()) {
                        chatTimelineCardRenderer.updateActiveThinkingTextIfVisible(
                                cleanStep.length() > 36 ? cleanStep.substring(0, 36) + "..." : cleanStep);
                    }
                }
            }
            if (prevBgActive != bgVirtualDisplayTaskActive) {
                refreshRedesignChromeAndPages();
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
                chatTimelineCardRenderer.updateActiveThinkingTextIfVisible(cleanSummary);
            } else {
                hideCompactProgressBar();
                if (!busy) {
                    removeActiveThinkingCard();
                }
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
            removeActiveThinkingCard();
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
            removeActiveThinkingCard();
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
            HarnessSessionStore.SessionMeta cur = HarnessSessionStore.ensureActiveSession(this);
            if (cur == null || lastRenderedSessionId == null
                    || !cur.id.equals(lastRenderedSessionId)
                    || cur.messageCount == 0) {
                pendingBgRetryPrompt.set("");
            }
            if (!"chat".equals(activeTab)) switchTab("chat");
            renderActiveHarnessTimeline();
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
    public void onVaultDataUpdated(String scope) {
        scheduleLiveVaultDeckRefresh();
    }

    private void scheduleLiveVaultDeckRefresh() {
        if (isFinishing() || isDestroyed()) return;
        compactProgressHandler.removeCallbacks(liveVaultDeckRefreshRunnable);
        compactProgressHandler.postDelayed(liveVaultDeckRefreshRunnable, 40L);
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
    public HarnessV2Contracts.ApprovalDecision requestInlinePolicyApproval(
            HarnessV2Contracts.InlineApprovalRequest request,
            String purpose,
            String expectedChange
    ) {
        if (request == null || isFinishing() || isDestroyed()) {
            return HarnessV2Contracts.ApprovalDecision.DENY;
        }
        CountDownLatch latch = new CountDownLatch(1);
        pendingLatches.add(latch);
        final HarnessV2Contracts.ApprovalDecision[] holder = {HarnessV2Contracts.ApprovalDecision.DENY};
        final LinearLayout[] cardRef = new LinearLayout[1];
        final PendingApprovalLatchRegistry.Entry[] entryRef = new PendingApprovalLatchRegistry.Entry[1];
        final Runnable attachInlineApprovalCard = () -> {
            if (isFinishing() || isDestroyed() || layoutMessages == null) return;
            if (entryRef[0] != null && !entryRef[0].isPending()) return;
            DualSpeedGroupTimelineView.TimelineCallbacks cb = new DualSpeedGroupTimelineView.TimelineCallbacks() {
                @Override public void onToggleThread(String threadId, boolean expand) {}
                @Override public void onInterjectThread(String threadId, String refMessageId, String refVersionId) {}
                @Override public void onCatchupBulletSelected(HarnessV2Contracts.CatchupBullet bullet) {}
                @Override public void onContextualActionPrimary(HarnessV2Contracts.ContextualActionCard card) {}
                @Override public void onContextualActionSecondary(HarnessV2Contracts.ContextualActionCard card) {}
                @Override public void onCancelVersionLockedReply() {}
                @Override public void onAttachmentPreviewRequested(
                        HarnessV2Contracts.DualSpeedMessage message, RemoteCodexChat.Attachment attachment) {}

                @Override
                public void onInlineApprovalDecided(
                        HarnessV2Contracts.InlineApprovalRequest req,
                        HarnessV2Contracts.ApprovalDecision decision
                ) {
                    if (req == null || decision == null) return;
                    if (entryRef[0] != null && !entryRef[0].resolved.compareAndSet(false, true)) return;
                    AccessPolicyManager.recordInlineDecision(req.approvalId, decision);
                    inlinePolicyApprovalLedger.confirm(req.approvalId, decision);
                    holder[0] = decision;
                    if (cardRef[0] != null) {
                        int idx = layoutMessages.indexOfChild(cardRef[0]);
                        if (idx >= 0) {
                            layoutMessages.removeViewAt(idx);
                            layoutMessages.addView(
                                    DualSpeedGroupTimelineView.renderInlineApprovalCard(
                                            MainActivity.this, req, theme, null, inlinePolicyApprovalLedger),
                                    idx);
                        }
                    }
                    latch.countDown();
                }
            };
            cardRef[0] = DualSpeedGroupTimelineView.renderInlineApprovalCard(
                    this, request, theme, cb, inlinePolicyApprovalLedger);
            layoutMessages.addView(cardRef[0]);
            scrollToBottom();
        };
        entryRef[0] = new PendingApprovalLatchRegistry.Entry(
                latch,
                () -> holder[0] = HarnessV2Contracts.ApprovalDecision.DENY,
                attachInlineApprovalCard);
        pendingApprovalRegistry.register(entryRef[0]);
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || layoutMessages == null) {
                holder[0] = HarnessV2Contracts.ApprovalDecision.DENY;
                if (entryRef[0] != null) entryRef[0].markResolved();
                latch.countDown();
                return;
            }
            switchTab("chat");
            attachInlineApprovalCard.run();
        });
        try {
            latch.await(3, TimeUnit.MINUTES);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            pendingApprovalRegistry.unregister(entryRef[0]);
            pendingLatches.remove(latch);
        }
        return holder[0];
    }

    @Override
    public void onNaturalIntentCandidates(
            NaturalIntentBridge.IntentAnalysis analysis,
            String originalText
    ) {
        if (analysis == null) return;
        final String preservedPrompt = resolvePreservedOriginalPrompt(originalText, lastSubmittedUserDraft);
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || layoutMessages == null) return;
            switchTab("chat");
            // 歧义选会话时先将用户原话回填至本地输入框防丢失，点选目标后再完整带入目标会话草稿
            if (!preservedPrompt.isEmpty() && etInput != null && etInput.getText().toString().trim().isEmpty()) {
                applyingRestoredDraft = true;
                try {
                    etInput.setText(preservedPrompt);
                    etInput.setSelection(preservedPrompt.length());
                } finally {
                    applyingRestoredDraft = false;
                }
                updateVoiceSendButtonUi();
            }
            LinearLayout card = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
            if (!preservedPrompt.isEmpty()) {
                String preview = preservedPrompt.length() > 48
                        ? (preservedPrompt.substring(0, 48) + "…")
                        : preservedPrompt;
                TextView tvOrig = new TextView(this);
                tvOrig.setText("已保留你的原话：「" + preview + "」");
                tvOrig.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
                tvOrig.setTextSize(12f);
                tvOrig.setPadding(0, 0, 0, dp(6));
                card.addView(tvOrig);
            }
            if (analysis.requiresRoomSelection && !analysis.candidateRooms.isEmpty()) {
                card.addView(makeSectionHeader("请先选择要查看的群聊"));
                for (NaturalIntentBridge.RoomCandidate rc : analysis.candidateRooms) {
                    Button btn = makeActionBtn(rc.displayLabel, theme.accentSoftHex(), theme.accentTextHex());
                    applyBtnHeightSpec(btn, 38, 10, 6);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    lp.topMargin = dp(6);
                    btn.setOnClickListener(v -> {
                        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(MainActivity.this);
                        if (harnessShellController != null && !preservedPrompt.isEmpty()) {
                            harnessShellController.seedPairedRoomDraftIfEmpty(rc.roomId, host, preservedPrompt);
                        }
                        openProjectRoomDirect(host, rc.roomId, !"@all".equals(rc.roomId));
                        if (!preservedPrompt.isEmpty()) {
                            toast("已将刚才的原话带入该群聊草稿");
                        }
                    });
                    card.addView(btn, lp);
                }
            } else if (analysis.requiresTargetSelection && !analysis.candidateSummaries.isEmpty()) {
                card.addView(makeSectionHeader("有多个匹配的电脑原会话，请点选确认"));
                for (NaturalIntentBridge.SessionCandidate sc : analysis.candidateSummaries) {
                    Button btn = makeActionBtn(sc.displayLabel, theme.accentSoftHex(), theme.accentTextHex());
                    applyBtnHeightSpec(btn, 40, 10, 6);
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    lp.topMargin = dp(6);
                    btn.setOnClickListener(v -> {
                        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(MainActivity.this);
                        if (host == null) {
                            toastLong("请先在「我的电脑」配对已加密的电脑");
                            return;
                        }
                        RemoteCodexChat.Target matched = findCachedDirectTarget(sc.hostId, sc.sessionId);
                        if (matched == null) {
                            matched = new RemoteCodexChat.Target(sc.hostId, sc.sessionId, sc.projectLabel, sc.title);
                        }
                        if (!preservedPrompt.isEmpty() && matched.ready()) {
                            String pairKey = RemoteTurnStore.pairKey(host);
                            RemoteConversationState st = conversationStates.computeIfAbsent(
                                    pairKey, k -> new RemoteConversationState());
                            try {
                                st.switchHost(sc.hostId);
                                st.choose(matched);
                                if (st.draft(matched).isEmpty()) {
                                    st.edit(preservedPrompt);
                                }
                            } catch (Throwable ignored) {}
                        }
                        showDesktopPane(host, sc.hostId, matched);
                        if (!preservedPrompt.isEmpty()) {
                            toast("已将刚才的原话带入该会话草稿");
                        }
                    });
                    card.addView(btn, lp);
                }
            } else {
                return;
            }
            layoutMessages.addView(card);
            scrollToBottom();
        });
    }

    @Override
    public void onMultiBrainTopicReady(LocalUtilityToolPack.MultiBrainTopicResult result) {
        if (result == null) return;
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || layoutMessages == null) return;
            if (result.ok && !result.roomId.isEmpty()) {
                String label = result.title.isEmpty() ? "打开议题群聊" : ("打开「" + result.title + "」");
                addInlineGentlePillAction(label, v -> {
                    ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(MainActivity.this);
                    openProjectRoomDirect(host, result.roomId, !"@all".equals(result.roomId));
                });
            } else if (result.offline) {
                addInlineGentlePillAction("存为本机待讨论备忘", v -> {
                    String topic = result.title.isEmpty() ? "待讨论议题" : result.title;
                    String note = lastSubmittedUserDraft != null && !lastSubmittedUserDraft.trim().isEmpty()
                            ? lastSubmittedUserDraft.trim() : topic;
                    DualMemoryVault.addPocketItem(MainActivity.this, "errand", topic, note, 48);
                    toast("已记入本机临时备忘，连电脑后可一键发起");
                });
                addInlineGentlePillAction("去连接电脑", v -> showPairConnectDialog());
            }
        });
    }

    private void showMultiBrainTopicEntryDialog() {
        final ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(this);
        final boolean desktopReady = captureCurrentConnectionSnapshot().isEngineConnected()
                && PairedUpdate.hasEncryptedUpdateChannel(activeHost);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(10));

        TextView tvTitle = new TextView(this);
        tvTitle.setText("拉群一起讨论");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(16f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        box.addView(tvTitle);

        TextView tvSub = new TextView(this);
        tvSub.setText(desktopReady
                ? "写下问题即可拉起电脑在线助手一起讨论。"
                : "电脑未连接，暂时只能由手机助手单独回答；可先存为待讨论备忘，或连接电脑后再发起。");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, dp(4), 0, dp(10));
        box.addView(tvSub);

        final EditText etTopic = makeStyledEdit("", "输入想让多个助手一起讨论的问题…", false);
        etTopic.setMinLines(2);
        box.addView(etTopic);

        final boolean[] anonymousRef = {false};
        final Button[] modeBtnRef = new Button[2];
        if (desktopReady) {
            LinearLayout modeRow = new LinearLayout(this);
            modeRow.setOrientation(LinearLayout.HORIZONTAL);
            modeRow.setBaselineAligned(false);
            LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            mLp.topMargin = dp(8);
            modeRow.setLayoutParams(mLp);

            final Runnable syncModeBtns = () -> {
                boolean anon = anonymousRef[0];
                if (modeBtnRef[0] != null) {
                    modeBtnRef[0].setText(anon ? "普通群聊" : "当前：普通群聊");
                }
                if (modeBtnRef[1] != null) {
                    modeBtnRef[1].setText(anon ? "当前：匿名讨论" : "匿名讨论");
                }
            };
            modeBtnRef[0] = makeActionBtn("当前：普通群聊", theme.accentSoftHex(), theme.accentTextHex());
            applyBtnHeightSpec(modeBtnRef[0], 36, 8, 5);
            modeBtnRef[0].setTextSize(11.8f);
            modeBtnRef[0].setOnClickListener(v -> {
                anonymousRef[0] = false;
                syncModeBtns.run();
            });
            LinearLayout.LayoutParams b0Lp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            b0Lp.setMarginEnd(dp(6));
            modeRow.addView(modeBtnRef[0], b0Lp);

            modeBtnRef[1] = makeActionBtn("匿名讨论", theme.surface, theme.textPrimary);
            applyBtnHeightSpec(modeBtnRef[1], 36, 8, 5);
            modeBtnRef[1].setTextSize(11.8f);
            modeBtnRef[1].setOnClickListener(v -> {
                anonymousRef[0] = true;
                syncModeBtns.run();
            });
            modeRow.addView(modeBtnRef[1], new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            box.addView(modeRow);
        }

        final AlertDialog[] dlgRef = new AlertDialog[1];
        AlertDialog.Builder b = createThemedDialogBuilder()
                .setView(box)
                .setNegativeButton("取消", null);
        if (desktopReady) {
            b.setPositiveButton("发起讨论", (d, w) -> {
                String question = etTopic.getText().toString().trim();
                if (question.isEmpty()) {
                    toast("请先写下要讨论的问题");
                    return;
                }
                toast("正在发起群聊讨论…");
                final boolean anon = anonymousRef[0];
                AppExecutors.runIo(() -> {
                    LocalUtilityToolPack.MultiBrainTopicRequest req =
                            new LocalUtilityToolPack.MultiBrainTopicRequest(
                                    question,
                                    anon,
                                    NaturalIntentBridge.extractPreferredModelHints(question),
                                    "",
                                    "",
                                    LocalUtilityToolPack.DEFAULT_DELEGATE_TIMEOUT_MS);
                    LocalUtilityToolPack.DesktopTransportPort port =
                            LocalUtilityToolPack.pairedDesktop(getApplicationContext(), activeHost, Collections.emptyList());
                    LocalUtilityToolPack.MultiBrainTopicResult res =
                            LocalUtilityToolPack.startMultiBrainTopic(req, port);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        switchTab("chat");
                        removeWelcomeCardIfPresent();
                        addBubble("我", question, true);
                        addBubble("群聊讨论", CommandCoordinator.formatMultiBrainTopicReplyMarkdown(res), false);
                        onMultiBrainTopicReady(res);
                    });
                });
            });
        } else {
            b.setPositiveButton("存为待讨论备忘", (d, w) -> {
                String question = etTopic.getText().toString().trim();
                if (question.isEmpty()) {
                    toast("请先写下要记的议题");
                    return;
                }
                DualMemoryVault.addPocketItem(this, "errand", "待讨论议题", question, 48);
                toast("已存为本机待讨论备忘，连电脑后可一键拉群");
            });
            b.setNeutralButton("连接电脑", (d, w) -> showPairConnectDialog());
        }
        dlgRef[0] = showThemedDialog(b);
    }

    @Override
    public void onBusyStateChanged(boolean isBusy) {
        this.busy = isBusy;
        if (!isBusy) {
            this.bgVirtualDisplayTaskActive = false;
        }
        runOnUiThread(() -> {
            updateVoiceSendButtonUi();
            if (isBusy) {
                if (!compactProgressActive) {
                    showCompactProgressBar("正在思考处理", "正在为你规划与整理回答");
                }
                if (!chatTimelineCardRenderer.hasActiveThinkingOrStreamingCard()) {
                    showActiveThinkingCard("正在思考处理…");
                }
            } else {
                activePendingStatusView = null;
                removeActiveThinkingCard();
                hideCompactProgressBar();
                if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
                if (bgPeekPanel != null) bgPeekPanel.setVisibility(View.GONE);
                refreshRedesignChromeAndPages();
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
        final LinearLayout[] credCardRef = new LinearLayout[1];
        final PendingApprovalLatchRegistry.Entry[] credEntryRef = new PendingApprovalLatchRegistry.Entry[1];
        credEntryRef[0] = new PendingApprovalLatchRegistry.Entry(
                latch,
                () -> resultHolder[0] = "{\"cancelled\":true,\"message\":\"界面已关闭，已取消配置\"}",
                () -> {
                    if (isFinishing() || isDestroyed() || layoutMessages == null) return;
                    if (credCardRef[0] != null) {
                        if (credCardRef[0].getParent() instanceof ViewGroup) {
                            ((ViewGroup) credCardRef[0].getParent()).removeView(credCardRef[0]);
                        }
                        layoutMessages.addView(credCardRef[0]);
                        scrollToBottom();
                    }
                });
        pendingApprovalRegistry.register(credEntryRef[0]);
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) {
                resultHolder[0] = "{\"cancelled\":true,\"message\":\"界面已关闭，已取消配置\"}";
                if (credEntryRef[0] != null) credEntryRef[0].markResolved();
                latch.countDown();
                return;
            }
            switchTab("chat");
            String targetSlot = "helper".equals(slot) ? "helper" : "primary";
            LinearLayout card = makeCard(theme.surface, theme.border, theme.cornerRadiusDp);
            credCardRef[0] = card;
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
                        SelfDiagnostics.log("MODEL_API", "fetchRemoteModels inline err: " + err.getMessage());
                        runOnUiThread(() -> Toast.makeText(getApplicationContext(),
                                "获取模型列表失败，请检查服务地址、API 密钥和网络连接后重试", Toast.LENGTH_SHORT).show());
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
                            if (credEntryRef[0] != null) credEntryRef[0].markResolved();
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
                if (credEntryRef[0] != null) credEntryRef[0].markResolved();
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
            Thread.currentThread().interrupt();
        } finally {
            pendingApprovalRegistry.unregister(credEntryRef[0]);
            pendingLatches.remove(latch);
        }
        return resultHolder[0];
    }

    // ==================== 主题、设置与 UI 组件方法 ====================

    void applyTheme() {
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
        if (mobileRightDrawerHost != null) {
            mobileRightDrawerHost.setBackgroundColor(surfaceColor);
            if (mobileRightDrawerOpen) rightDrawerController.refreshRightDrawerContent();
        }
        if (tabletPreviewPane != null) tabletPreviewPane.setBackgroundColor(surfaceColor);
        if (previewHeader != null) previewHeader.setBackgroundColor(bgColor);
        if (drawerScrim != null) drawerScrim.setBackgroundColor(ThemeManager.parseColorSafe(theme.scrimHex(), 0x52000000));

        if (tabletDrawerDivider != null) tabletDrawerDivider.setBackgroundColor(borderColor);
        if (topBarDivider != null) topBarDivider.setBackgroundColor(borderColor);
        if (composerDivider != null) composerDivider.setBackgroundColor(borderColor);
        if (bottomNavDivider != null) bottomNavDivider.setBackgroundColor(borderColor);
        if (bottomNavBar != null) bottomNavBar.setBackgroundColor(surfaceColor);
        if (roomsPageScroll != null) roomsPageScroll.setBackgroundColor(bgColor);
        if (toolboxPageScroll != null) toolboxPageScroll.setBackgroundColor(bgColor);
        if (mePageScroll != null) mePageScroll.setBackgroundColor(bgColor);
        if (tvPageTitle != null) tvPageTitle.setTextColor(textPrimary);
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
        styleScrollToBottomPill();
        renderPendingAttachmentsPreviewBar();
        buildPlusSheet();
        buildDrawerContent();
        if (isDualPaneActive()) {
            mountDrawerIntoHost(tabletDrawerHost);
        } else {
            mountDrawerIntoHost(mobileDrawerHost);
        }
        refreshDrawerData();
        if (activeShareCardTitle != null && shareIntakeContainer != null
                && shareIntakeContainer.getVisibility() == View.VISIBLE) {
            renderShareIntakeCard(
                    activeShareCardTitle,
                    activeShareCardPreview != null ? activeShareCardPreview : "",
                    activeShareCardFullText,
                    activeShareCardImageB64);
        }
        renderActiveHarnessTimeline();
        refreshRedesignChromeAndPages();
        if (rightPreviewOpen) {
            renderRightPreviewContent();
        }
    }

    private void applySystemBarAppearance() {
        Window win = getWindow();
        if (win == null || theme == null) return;
        int bgColor = ThemeManager.parseColorSafe(
                theme.bg, theme.isDark ? ThemeManager.parseColorSafe(ThemeManager.DARK_BG, 0xFF141716) : Color.WHITE);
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

    AlertDialog.Builder createThemedDialogBuilder() {
        ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        int resId = t.isDark
                ? android.R.style.Theme_DeviceDefault_Dialog_Alert
                : android.R.style.Theme_DeviceDefault_Light_Dialog_Alert;
        return new AlertDialog.Builder(this, resId);
    }

    AlertDialog showThemedDialog(AlertDialog.Builder builder) {
        AlertDialog dlg = builder.create();
        dlg.show();
        styleRoundedDialog(dlg);
        return dlg;
    }

    ArrayAdapter<String> createThemedListAdapter(String[] items) {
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
                    ? new int[]{Color.parseColor("#3BA387"), Color.parseColor("#8A948F")}
                    : new int[]{Color.parseColor("#1F6F5B"), Color.parseColor("#FFFFFF")};
            int[] trackColors = t.isDark
                    ? new int[]{Color.parseColor("#1C352E"), Color.parseColor("#2E3532")}
                    : new int[]{Color.parseColor("#B5DDD1"), Color.parseColor("#D6D4CC")};
            sw.setThumbTintList(new ColorStateList(states, thumbColors));
            sw.setTrackTintList(new ColorStateList(states, trackColors));
        }
    }

    void styleThemedSpinner(Spinner spinner, String[] items) {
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

    void styleRoundedDialog(AlertDialog dialog) {
        if (dialog == null) return;
        ThemeManager t = theme != null ? theme : ThemeManager.load(this);
        int bgColor = ThemeManager.parseColorSafe(
                t.bg, t.isDark ? ThemeManager.parseColorSafe(ThemeManager.DARK_BG, 0xFF141716) : Color.WHITE);
        int borderColor = ThemeManager.parseColorSafe(t.borderStrong, Color.GRAY);
        int dividerColor = ThemeManager.parseColorSafe(t.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY);

        Window win = dialog.getWindow();
        if (win != null) {
            GradientDrawable dlgBg = new GradientDrawable();
            dlgBg.setColor(bgColor);
            dlgBg.setCornerRadius(dp(16));
            dlgBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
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
        int accentColor = ThemeManager.parseColorSafe(t.accent, textPrimary);
        Button pos = dialog.getButton(AlertDialog.BUTTON_POSITIVE);
        Button neg = dialog.getButton(AlertDialog.BUTTON_NEGATIVE);
        Button neu = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
        if (pos != null) {
            pos.setTextColor(accentColor);
            pos.setTypeface(null, Typeface.BOLD);
            pos.setAllCaps(false);
        }
        if (neg != null) {
            neg.setTextColor(pos != null ? textSub : accentColor);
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
        // 收到 Binder 或权限状态变更时同步刷新顶栏连接胶囊、主幕功能卡片与功能面板弹窗
        onPrivilegeHubStateChangedUi();
    }

    SharedPreferences prefs() {
        return getSharedPreferences("shellmind_cfg", MODE_PRIVATE);
    }

    private String getApiKey() {
        return SecureCredentialStore.getSlotApiKey(this, "primary");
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

        // 基础设置分组卡：聚焦全局偏好与开关，避免与「我的」页 4 大设备卡片重复套娃
        LinearLayout basicGroup = makeSettingsGroupContainer(surfaceColor, borderColor);
        box.addView(basicGroup);

        // 1. 回答优先路线（三档路由模式：仅手机 / 智能协同·优先手机 / 优先电脑）
        addSettingsActionRow(basicGroup, "回答优先路线",
                MobileRedesignViews.formatRouteModeLabel(ConfigManager.getExoRouteMode(this)), false, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showRouteModePickerDialog();
        });

        // 2. 语音播报（TTS）开关与场景档位
        addSettingsActionRow(basicGroup, "语音播报",
                MobileRedesignViews.formatTtsModeLabel(ConfigManager.getTtsMode(this)), true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showTtsModePickerDialog();
        });

        // 3. 操作确认模式（F2 两档大白话切换：标准模式 / 完全访问，绝不暴露内部英文枚举）
        addSettingsActionRow(basicGroup, "操作确认模式",
                formatAccessModePlainLabel(AccessPolicyManager.getAccessMode(this)), true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showAccessModePickerDialog();
        });

        // 4. 隐私与隐身（统一收拢自动隐身、一键隐身与边缘轻滑唤起）
        final boolean manualStealthNow = AutoStealthGuard.isLevel1ManualStealthActive(this);
        String privacySummary = manualStealthNow
                ? "已隐身 · 点此恢复"
                : (AutoStealthGuard.isAutoStealthEnabled(this) ? "自动隐身已开" : "隐身与悬浮球");
        addSettingsActionRow(basicGroup, "隐私与隐身", privacySummary, true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showPrivacyAndStealthDialog();
        });

        // 5. 外观主题（跟随系统 / 亮色 / 暗色）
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

        // 折叠收拢区：设备与诊断快捷直达（默认收起，避免与「我的」页 12 项重复平铺套娃，同时保留抽屉直达可达性）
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
        tvAdvLabel.setText("更多设置（设备与诊断直达）");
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
                : "去填入密钥";
        addSettingsActionRow(advBody, "手机独立模型与密钥", modelVal, false, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showModelAndApiDialog();
        });
        String pcSettingSummary = snap.isEngineConnected()
                ? (snap.activeHostName.isEmpty() ? "已连上" : ("已连上 · " + snap.activeHostName))
                : (ExoHostProfileStore.getActiveHost(this) != null ? "暂未连接" : "去连接");
        addSettingsActionRow(advBody, "我的电脑", pcSettingSummary, true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showPairConnectDialog();
        });
        addSettingsActionRow(advBody, "后台副屏与无线调试", snap.bgDisplayReady ? "已就绪" : "去开启", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showWirelessPairingStepWizard();
        });
        addSettingsActionRow(advBody, "换机与记忆备份", "导出 / 恢复", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showBackupManageDialog();
        });
        addSettingsActionRow(advBody, "关于与更新", "v" + BuildConfig.VERSION_NAME, true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showAboutAndUpdateDialog();
        });
        addSettingsActionRow(advBody, "设备状态体检", "查看权限准备度", true, v -> {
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
        addSettingsActionRow(advBody, ProductTruthRegistry.SETTINGS_DEV_OPTIONS,
                ConfigManager.isDeveloperModeEnabled(this) ? "已开启" : "已关闭", true, v -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            showDeveloperOptionsDialog();
        });

        advTrigger.setOnClickListener(v -> {
            boolean open = advBody.getVisibility() != View.VISIBLE;
            advBody.setVisibility(open ? View.VISIBLE : View.GONE);
            ivAdvChevron.setRotation(open ? 180f : 0f);
        });

        AlertDialog prevSettings = activeSettingsDialogRef != null ? activeSettingsDialogRef.get() : null;
        if (prevSettings != null && prevSettings.isShowing()) {
            try { prevSettings.dismiss(); } catch (Throwable ignored) {}
        }
        dlgRef[0] = showThemedDialog(createThemedDialogBuilder()
                .setView(scroll)
                .setNegativeButton("关闭", null));
        activeSettingsDialogRef = new java.lang.ref.WeakReference<>(dlgRef[0]);
        dlgRef[0].setOnDismissListener(d -> {
            if (activeSettingsDialogRef != null && activeSettingsDialogRef.get() == d) {
                activeSettingsDialogRef = null;
            }
        });
    }

    private void showRouteModePickerDialog() {
        String current = MobileRedesignViews.normalizeRouteModeKey(ConfigManager.getExoRouteMode(this));
        String[] labels = new String[MobileRedesignViews.ROUTE_MODE_OPTIONS.length];
        int checkedIdx = 1;
        for (int i = 0; i < MobileRedesignViews.ROUTE_MODE_OPTIONS.length; i++) {
            labels[i] = MobileRedesignViews.ROUTE_MODE_OPTIONS[i][1];
            if (MobileRedesignViews.ROUTE_MODE_OPTIONS[i][0].equals(current)) {
                checkedIdx = i;
            }
        }
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("回答优先路线")
                .setSingleChoiceItems(labels, checkedIdx, (d, which) -> {
                    d.dismiss();
                    if (which >= 0 && which < MobileRedesignViews.ROUTE_MODE_OPTIONS.length) {
                        applyExoRouteModeSelection(MobileRedesignViews.ROUTE_MODE_OPTIONS[which][0]);
                    }
                })
                .setNegativeButton("取消", null));
    }

    private void applyExoRouteModeSelection(String modeKey) {
        String norm = MobileRedesignViews.normalizeRouteModeKey(modeKey);
        ConfigManager.setExoRouteMode(this, norm);
        refreshModelSpinner();
        refreshRedesignChromeAndPages();
        if (isModulePaneVisible()) {
            renderActiveTabPanel();
        }
        toast("已切换路线：" + MobileRedesignViews.formatRouteModeLabel(norm));
    }

    private void showTtsModePickerDialog() {
        String current = ConfigManager.getTtsMode(this);
        String[] labels = new String[TTS_MODES.length];
        int checkedIdx = 0;
        for (int i = 0; i < TTS_MODES.length; i++) {
            labels[i] = MobileRedesignViews.formatTtsModeLabel(TTS_MODES[i]);
            if (TTS_MODES[i].equalsIgnoreCase(current)) {
                checkedIdx = i;
            }
        }
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("语音播报")
                .setSingleChoiceItems(labels, checkedIdx, (d, which) -> {
                    d.dismiss();
                    if (which >= 0 && which < TTS_MODES.length) {
                        applyTtsModeSelection(TTS_MODES[which]);
                    }
                })
                .setNegativeButton("取消", null));
    }

    private void applyTtsModeSelection(String ttsMode) {
        String norm = ttsMode == null ? ConfigManager.TTS_OFF : ttsMode.trim().toUpperCase(Locale.ROOT);
        ConfigManager.setTtsMode(this, norm);
        if (ConfigManager.TTS_OFF.equals(norm)) {
            FeedbackController.stopSpeaking();
        }
        refreshRedesignChromeAndPages();
        toast("语音播报已设为：" + MobileRedesignViews.formatTtsModeLabel(norm));
    }

    private void showAccessModePickerDialog() {
        HarnessV2Contracts.AccessMode current = AccessPolicyManager.getAccessMode(this);
        String[] labels = {ACCESS_MODE_LABEL_STANDARD, ACCESS_MODE_LABEL_FULL};
        int checkedIdx = current == HarnessV2Contracts.AccessMode.FULL_ACCESS ? 1 : 0;
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("操作确认模式")
                .setSingleChoiceItems(labels, checkedIdx, (d, which) -> {
                    d.dismiss();
                    applyAccessModeSelectionAsync(which == 1
                            ? HarnessV2Contracts.AccessMode.FULL_ACCESS
                            : HarnessV2Contracts.AccessMode.STANDARD);
                })
                .setNegativeButton("取消", null));
    }

    void applyAccessModeSelectionAsync(HarnessV2Contracts.AccessMode targetMode) {
        final HarnessV2Contracts.AccessMode safeTarget =
                targetMode == HarnessV2Contracts.AccessMode.FULL_ACCESS
                        ? HarnessV2Contracts.AccessMode.FULL_ACCESS
                        : HarnessV2Contracts.AccessMode.STANDARD;
        AppExecutors.runIo(() -> {
            boolean ok = AccessPolicyManager.trySetAccessMode(getApplicationContext(), safeTarget);
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (ok) {
                    toast("已切换为：" + formatAccessModePlainLabel(safeTarget));
                } else {
                    toast("未能保存模式切换，当前已保持标准模式");
                }
                updateTopConnectionPill();
                refreshRedesignChromeAndPages();
            });
        });
    }

    private void showPrivacyAndStealthDialog() {
        final ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(16), dp(18), dp(8));
        scroll.addView(box);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("隐私与隐身");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(16f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        box.addView(tvTitle);

        TextView tvSub = new TextView(this);
        tvSub.setText("一站管理侧边悬浮球、银行与游戏自动隐身及自定义隐私黑名单。");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, dp(4), 0, dp(12));
        box.addView(tvSub);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        LinearLayout grp = makeSettingsGroupContainer(surfaceColor, borderColor);
        box.addView(grp);

        final Switch[] edgeCapsuleSwRef = new Switch[1];
        final boolean[] revertingEdgeCapsuleSw = {false};
        edgeCapsuleSwRef[0] = addSettingsGatedSwitchRow(
                grp,
                "屏幕边缘轻滑唤起",
                snap.overlayBallGate.isReady(),
                snap.overlayBallGate.isReady() ? "" : "允许「显示在其他应用上层」后启用",
                "去开启",
                v -> WirelessAdbPairer.openOverlayPermissionSettings(this),
                snap.overlayBallGate.isReady() && OverlayHudManager.isShowingAny(),
                false,
                checked -> {
                    if (revertingEdgeCapsuleSw[0]) return;
                    if (checked) {
                        if (AutoStealthGuard.isTrueStealthActive(this)) {
                            toast("当前处于隐身模式，请先退出隐身再开启悬浮球");
                            if (edgeCapsuleSwRef[0] != null) {
                                revertingEdgeCapsuleSw[0] = true;
                                try {
                                    edgeCapsuleSwRef[0].setChecked(false);
                                } finally {
                                    revertingEdgeCapsuleSw[0] = false;
                                }
                            }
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
                    refreshRedesignChromeAndPages();
                });

        addSettingsGatedSwitchRow(
                grp,
                "银行与游戏自动隐身",
                snap.autoStealthGate.isReady(),
                snap.autoStealthGate.isReady() ? "" : "授权「使用情况访问」后自动隐身",
                "去开启",
                v -> AutoStealthGuard.openUsageStatsSettings(this),
                snap.autoStealthGate.isReady() && AutoStealthGuard.isAutoStealthEnabled(this),
                true,
                checked -> {
                    ConfigManager.setAutoStealthEnabled(this, checked);
                    AutoStealthGuard.syncWatcherLifecycle(getApplicationContext());
                    toast(checked ? "已开启自动隐身" : "已关闭自动隐身");
                    refreshRedesignChromeAndPages();
                });

        addSettingsGatedSwitchRow(
                grp,
                "自动识别常见游戏",
                true,
                "玩游戏切前台时自动收起悬浮球",
                "",
                null,
                ConfigManager.isAutoStealthGamesEnabled(this),
                true,
                checked -> {
                    ConfigManager.setAutoStealthGamesEnabled(this, checked);
                    AutoStealthGuard.syncWatcherLifecycle(getApplicationContext());
                    toast(checked ? "已开启游戏自动隐身" : "已关闭游戏自动隐身");
                    refreshRedesignChromeAndPages();
                });

        int blacklistCount = ConfigManager.getPrivacyBlacklistSet(this).size();
        addSettingsActionRow(
                grp,
                "自定义隐私黑名单",
                "已选 " + blacklistCount + " 个应用 · 点击增删",
                true,
                v -> showPrivacyBlacklistPickerDialog(() -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    showPrivacyAndStealthDialog();
                }));

        final boolean manualStealthNow = AutoStealthGuard.isLevel1ManualStealthActive(this);
        addSettingsActionRow(
                grp,
                manualStealthNow ? "退出隐身恢复状态" : "立即一键隐身",
                manualStealthNow ? "已隐身 · 点此恢复" : "隐藏入口与悬浮球",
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
                            refreshRedesignChromeAndPages();
                            toast(msg);
                        });
                    }, "sm-manual-stealth").start();
                });

        dlgRef[0] = showThemedDialog(createThemedDialogBuilder()
                .setView(scroll)
                .setNegativeButton("关闭", null));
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
            AppExecutors.runBackground(() -> {
                ShellMindDoctor.DoctorReport rep = ShellMindDoctor.runAll(getApplicationContext());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    renderDoctorReadinessCards(reportBox, rep);
                });
            });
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
                btnImport.setText("已检测到剪贴板中的配置备份，点击恢复");
                tvImportHint.setText("已检测到剪贴板中的配置备份，点击即可恢复。");
                tvImportHint.setTextColor(greenText);
            } else {
                btnImport.setText("从剪贴板恢复配置");
                tvImportHint.setText("先在旧手机点「复制配置备份」复制到剪贴板，这里会自动亮起");
                tvImportHint.setTextColor(textMuted);
            }
        };

        Button btnExport = makeActionBtn("复制配置备份（不含密钥）", theme.primaryBtnBg, theme.primaryBtnFg);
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
     * 设置 / 我的 -> 关于与更新：
     * 1. 面向全体普通用户的主按钮为「检查正式版更新」（经 AppSelfUpdater 检查、SHA-256 校验与系统安装器无损覆盖升级）；
     * 2. 连点版本号 5 次或点底部低调入口可切换「开发者模式」，开启后才显示「开发者专属 · 从配对电脑接收测试包（云端静默安装）」。
     */
    private void showAboutAndUpdateDialog() {
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        int greenText = ThemeManager.parseColorSafe(theme.greenTextHex(), Color.DKGRAY);
        int redText = ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.WHITE);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.LTGRAY);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(14), dp(20), dp(10));
        scroll.addView(box);

        final LinearLayout dialogReadyUpdateBannerHost = new LinearLayout(this);
        dialogReadyUpdateBannerHost.setOrientation(LinearLayout.VERTICAL);
        dialogReadyUpdateBannerHost.setVisibility(View.GONE);
        LinearLayout.LayoutParams readyHostLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        readyHostLp.bottomMargin = dp(10);
        box.addView(dialogReadyUpdateBannerHost, readyHostLp);
        if (SelfUpdateOrchestrator.getReadyUpdate() != null) {
            SelfUpdateOrchestrator.renderReadyUpdateBanner(this, dialogReadyUpdateBannerHost, theme);
        }

        final TextView tvVer = new TextView(this);
        tvVer.setText("ShellMind v" + BuildConfig.VERSION_NAME + " (" + BuildConfig.VERSION_CODE + ")");
        tvVer.setTextColor(textPrimary);
        tvVer.setTextSize(15.5f);
        tvVer.setTypeface(null, Typeface.BOLD);
        tvVer.setClickable(true);
        tvVer.setFocusable(true);
        box.addView(tvVer);

        TextView tvDesc = new TextView(this);
        tvDesc.setText("检查新版并安全升级，聊天记录和配置都会保留。");
        tvDesc.setTextColor(textSub);
        tvDesc.setTextSize(12.4f);
        tvDesc.setLineSpacing(dp(2), 1.0f);
        tvDesc.setPadding(0, dp(6), 0, dp(10));
        box.addView(tvDesc);

        final TextView tvStatus = new TextView(this);
        tvStatus.setText("当前版本：v" + BuildConfig.VERSION_NAME + " · 点击下方按钮检查正式版更新");
        tvStatus.setTextColor(textSub);
        tvStatus.setTextSize(12f);
        tvStatus.setLineSpacing(dp(2), 1.0f);
        tvStatus.setPadding(0, 0, 0, dp(10));
        box.addView(tvStatus);

        final Button btnReleaseAction = makeActionBtn(
                ProductTruthRegistry.BTN_CHECK_RELEASE_UPDATE, theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(btnReleaseAction, 46, 14, 10);
        LinearLayout.LayoutParams releaseLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        releaseLp.bottomMargin = dp(12);
        box.addView(btnReleaseAction, releaseLp);

        final AppSelfUpdater.ReleaseInfo[] foundRelease = new AppSelfUpdater.ReleaseInfo[1];
        final java.io.File[] verifiedApkRef = new java.io.File[1];

        btnReleaseAction.setOnClickListener(v -> {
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
                btnReleaseAction.setEnabled(false);
                btnReleaseAction.setAlpha(0.55f);
                tvStatus.setText("正在下载并校验安装包…");
                tvStatus.setTextColor(textSub);
                AppExecutors.runIo(() -> {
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
                        btnReleaseAction.setEnabled(true);
                        btnReleaseAction.setAlpha(1.0f);
                        if (dr.ok && dr.apkFile != null) {
                            verifiedApkRef[0] = dr.apkFile;
                            tvStatus.setText("校验通过，正在安装更新…");
                            tvStatus.setTextColor(greenText);
                            btnReleaseAction.setText("立即安装更新");
                            AppSelfUpdater.InstallLaunchResult ir =
                                    AppSelfUpdater.launchSystemInstaller(MainActivity.this, dr.apkFile);
                            tvStatus.setText(ir.message);
                            tvStatus.setTextColor(ir.launched ? greenText : textSub);
                        } else {
                            tvStatus.setText(dr.message);
                            tvStatus.setTextColor(redText);
                            btnReleaseAction.setText("重新下载并校验");
                        }
                    });
                });
                return;
            }

            btnReleaseAction.setEnabled(false);
            btnReleaseAction.setAlpha(0.55f);
            tvStatus.setText("正在检查正式版发布信息…");
            tvStatus.setTextColor(textSub);
            AppExecutors.runIo(() -> {
                AppSelfUpdater.UpdateCheckResult res = AppSelfUpdater.checkLatestRelease(getApplicationContext());
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    btnReleaseAction.setEnabled(true);
                    btnReleaseAction.setAlpha(1.0f);
                    if (!res.ok) {
                        tvStatus.setText(res.message);
                        tvStatus.setTextColor(redText);
                        return;
                    }
                    if (!res.hasUpdate || res.latestRelease == null) {
                        tvStatus.setText(res.message);
                        tvStatus.setTextColor(greenText);
                        btnReleaseAction.setText("再次检查正式版更新");
                        return;
                    }
                    foundRelease[0] = res.latestRelease;
                    String notes = res.latestRelease.releaseNotes;
                    if (notes.length() > 160) notes = notes.substring(0, 159).trim() + "…";
                    String summary = "发现新版本 v" + res.latestRelease.versionName
                            + (!notes.isEmpty() ? ("\n" + notes) : "");
                    tvStatus.setText(summary);
                    tvStatus.setTextColor(greenText);
                    btnReleaseAction.setText("下载并校验更新");
                });
            });
        });

        // 普通用户可见：已配对电脑或存在电脑配置时，展示「可信电脑自动静默更新」开关卡
        boolean hasPairedPcConfig = ExoHostProfileStore.getActiveHost(this) != null
                || !ExoHostProfileStore.listHosts(this).isEmpty();
        if (hasPairedPcConfig) {
            LinearLayout autoUpdateCard = makeSettingsGroupContainer(surfaceColor, borderColor);
            LinearLayout.LayoutParams autoCardLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            autoCardLp.bottomMargin = dp(10);
            autoUpdateCard.setLayoutParams(autoCardLp);

            LinearLayout autoHeaderRow = new LinearLayout(this);
            autoHeaderRow.setOrientation(LinearLayout.HORIZONTAL);
            autoHeaderRow.setBaselineAligned(false);
            autoHeaderRow.setGravity(Gravity.CENTER_VERTICAL);
            autoHeaderRow.setPadding(dp(12), dp(10), dp(10), dp(6));

            TextView tvAutoTitle = new TextView(this);
            tvAutoTitle.setText("可信电脑自动静默更新");
            tvAutoTitle.setTextColor(textPrimary);
            tvAutoTitle.setTextSize(13.2f);
            tvAutoTitle.setTypeface(null, Typeface.BOLD);
            tvAutoTitle.setLayoutParams(new LinearLayout.LayoutParams(
                    0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            autoHeaderRow.addView(tvAutoTitle);

            Switch swTrustedAutoUpdate = new Switch(this);
            styleSwitch(swTrustedAutoUpdate);
            swTrustedAutoUpdate.setChecked(SelfUpdateOrchestrator.isTrustedPcAutoUpdateEnabled(this));
            autoHeaderRow.addView(swTrustedAutoUpdate);
            autoUpdateCard.addView(autoHeaderRow);

            final TextView tvAutoCapSummary = new TextView(this);
            tvAutoCapSummary.setText(SelfUpdateOrchestrator.probeLiveCapability(this).summary);
            tvAutoCapSummary.setTextColor(textSub);
            tvAutoCapSummary.setTextSize(11.6f);
            tvAutoCapSummary.setLineSpacing(dp(2), 1.0f);
            tvAutoCapSummary.setPadding(dp(12), 0, dp(12), dp(10));
            autoUpdateCard.addView(tvAutoCapSummary);

            swTrustedAutoUpdate.setOnCheckedChangeListener((buttonView, isChecked) -> {
                SelfUpdateOrchestrator.setTrustedPcAutoUpdateEnabled(MainActivity.this, isChecked);
                SelfUpdateOrchestrator.CapabilityProbe cap =
                        SelfUpdateOrchestrator.probeLiveCapability(MainActivity.this);
                if (isChecked) {
                    boolean hasReady = SelfUpdateOrchestrator.getReadyUpdate() != null;
                    tvAutoCapSummary.setText(hasReady
                            ? (cap.summary + "\n已检测到待装新版，正在自动接管更新（下次收到新版也会立即生效）。")
                            : (cap.summary + "\n下次收到已配对电脑推送的新版时立即生效。"));
                    toast(hasReady
                            ? "已开启自动静默更新，正在接管待装新版…"
                            : "已开启可信电脑自动静默更新");
                    SelfUpdateOrchestrator.pollAndPreDownloadIfPaired(getApplicationContext(), true);
                } else {
                    tvAutoCapSummary.setText(cap.summary);
                    toast("已关闭自动静默更新");
                }
            });
            box.addView(autoUpdateCard);
        }

        // 开发者专属独立分组：仅开启开发者模式时可见，完全不干扰普通用户
        final LinearLayout devPairedBox = new LinearLayout(this);
        devPairedBox.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable devBg = new GradientDrawable();
        devBg.setColor(surfaceColor);
        devBg.setStroke(Math.max(1, dp(1) / 2), borderColor);
        devBg.setCornerRadius(dp(12));
        devPairedBox.setBackground(devBg);
        devPairedBox.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams devBoxLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        devBoxLp.bottomMargin = dp(8);
        devPairedBox.setLayoutParams(devBoxLp);

        TextView tvDevTitle = new TextView(this);
        tvDevTitle.setText("开发者专属 · 从电脑安装测试版");
        tvDevTitle.setTextColor(textPrimary);
        tvDevTitle.setTextSize(12.6f);
        tvDevTitle.setTypeface(null, Typeface.BOLD);
        devPairedBox.addView(tvDevTitle);

        TextView tvDevDesc = new TextView(this);
        tvDevDesc.setText("通过已配对电脑的加密连接拉取测试版安装包，校验通过后直接安装更新，聊天记录和配置都会保留。");
        tvDevDesc.setTextColor(textSub);
        tvDevDesc.setTextSize(11.6f);
        tvDevDesc.setLineSpacing(dp(2), 1.0f);
        tvDevDesc.setPadding(0, dp(4), 0, dp(8));
        devPairedBox.addView(tvDevDesc);

        final PairedUpdate.Manifest detected = availablePairedUpdate != null && availablePairedUpdate.newer()
                ? availablePairedUpdate
                : PairedUpdate.getCachedAvailableUpdate(ExoHostProfileStore.getActiveHost(this));
        if (detected != null) {
            TextView tvFound = new TextView(this);
            tvFound.setText("发现配对电脑测试版：" + detected.summary());
            tvFound.setTextColor(greenText);
            tvFound.setTextSize(12f);
            tvFound.setTypeface(null, Typeface.BOLD);
            tvFound.setPadding(0, 0, 0, dp(8));
            devPairedBox.addView(tvFound);
        }

        Button btnPairedDev = makeActionBtn(
                ProductTruthRegistry.BTN_CHECK_PAIRED_UPDATE, theme.bg, theme.textPrimary);
        applyBtnHeightSpec(btnPairedDev, 40, 12, 8);
        btnPairedDev.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        btnPairedDev.setOnClickListener(v -> {
            ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(this);
            if (detected != null && activeHost != null) {
                PairedUpdate.showAutoInstall(this, activeHost, detected);
            } else {
                PairedUpdate.show(this);
            }
        });
        devPairedBox.addView(btnPairedDev);
        box.addView(devPairedBox);

        final TextView tvDevToggle = new TextView(this);
        tvDevToggle.setTextColor(textMuted);
        tvDevToggle.setTextSize(11.8f);
        tvDevToggle.setPadding(dp(2), dp(6), dp(2), dp(4));
        tvDevToggle.setClickable(true);
        tvDevToggle.setFocusable(true);
        box.addView(tvDevToggle);

        final Runnable syncDevSectionUi = () -> {
            boolean devOn = ConfigManager.isDeveloperModeEnabled(MainActivity.this);
            devPairedBox.setVisibility(devOn ? View.VISIBLE : View.GONE);
            tvDevToggle.setText(devOn
                    ? "开发者模式已开启（点此关闭，或再连点版本号 5 次）"
                    : "开发者选项（连点版本号 5 次或点此开启）");
        };
        syncDevSectionUi.run();

        final Runnable toggleDevMode = () -> {
            boolean next = !ConfigManager.isDeveloperModeEnabled(MainActivity.this);
            ConfigManager.setDeveloperModeEnabled(MainActivity.this, next);
            syncDevSectionUi.run();
            if (next) {
                triggerSilentPairedUpdateCheck(false);
                toast("已开启开发者模式（可从电脑安装测试版）");
            } else {
                toast("已关闭开发者模式");
            }
            refreshRedesignChromeAndPages();
        };

        // 经典彩蛋：连点 5 次版本号切换开发者模式
        final int[] verTapCount = {0};
        final long[] lastVerTapMs = {0L};
        tvVer.setOnClickListener(v -> {
            long now = System.currentTimeMillis();
            if (now - lastVerTapMs[0] > 1500L) {
                verTapCount[0] = 0;
            }
            lastVerTapMs[0] = now;
            verTapCount[0]++;
            if (verTapCount[0] >= 5) {
                verTapCount[0] = 0;
                toggleDevMode.run();
            } else if (verTapCount[0] >= 3) {
                int remain = 5 - verTapCount[0];
                boolean devOn = ConfigManager.isDeveloperModeEnabled(MainActivity.this);
                toast("再点 " + remain + " 次" + (devOn ? "关闭" : "开启") + "开发者模式");
            }
        });

        tvDevToggle.setOnClickListener(v -> toggleDevMode.run());

        final SelfUpdateOrchestrator.BannerListener dialogBannerListener = snap -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) return;
            SelfUpdateOrchestrator.renderReadyUpdateBanner(MainActivity.this, dialogReadyUpdateBannerHost, theme);
        });
        SelfUpdateOrchestrator.addBannerListener(dialogBannerListener);

        AlertDialog aboutDlg = showThemedDialog(createThemedDialogBuilder()
                .setTitle("关于与更新")
                .setView(scroll)
                .setNegativeButton("关闭", null));
        if (aboutDlg != null) {
            aboutDlg.setOnDismissListener(d -> SelfUpdateOrchestrator.removeBannerListener(dialogBannerListener));
        }
    }

    private void showDeveloperOptionsDialog() {
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.WHITE);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.LTGRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(18), dp(14), dp(18), dp(8));

        TextView tvIntro = new TextView(this);
        tvIntro.setText("普通用户无需开启。开启后可在「关于与更新」与「我的」页解锁从配对电脑直接安装测试版入口。");
        tvIntro.setTextColor(textSub);
        tvIntro.setTextSize(12.2f);
        tvIntro.setLineSpacing(dp(2), 1.0f);
        tvIntro.setPadding(0, 0, 0, dp(12));
        box.addView(tvIntro);

        LinearLayout group = makeSettingsGroupContainer(surfaceColor, borderColor);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(14), dp(12), dp(12), dp(12));

        LinearLayout labelCol = new LinearLayout(this);
        labelCol.setOrientation(LinearLayout.VERTICAL);
        labelCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView tvTitle = new TextView(this);
        tvTitle.setText("启用开发者模式（从电脑安装测试版）");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(13.4f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        labelCol.addView(tvTitle);

        TextView tvTip = new TextView(this);
        tvTip.setText("也可在「关于与更新」里连点版本号 5 次快速切换");
        tvTip.setTextColor(textSub);
        tvTip.setTextSize(11.4f);
        tvTip.setPadding(0, dp(3), 0, 0);
        labelCol.addView(tvTip);
        row.addView(labelCol);

        Switch swDev = new Switch(this);
        styleSwitch(swDev);
        boolean initialOn = ConfigManager.isDeveloperModeEnabled(this);
        swDev.setChecked(initialOn);
        row.addView(swDev);
        group.addView(row);
        box.addView(group);

        final Button btnQuickPush = makeActionBtn("立即从配对电脑检查开发包", theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(btnQuickPush, 42, 12, 8);
        LinearLayout.LayoutParams qpLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        qpLp.topMargin = dp(12);
        btnQuickPush.setLayoutParams(qpLp);
        btnQuickPush.setVisibility(initialOn ? View.VISIBLE : View.GONE);
        btnQuickPush.setOnClickListener(v -> PairedUpdate.show(MainActivity.this));
        box.addView(btnQuickPush);

        swDev.setOnCheckedChangeListener((buttonView, isChecked) -> {
            ConfigManager.setDeveloperModeEnabled(MainActivity.this, isChecked);
            btnQuickPush.setVisibility(isChecked ? View.VISIBLE : View.GONE);
            if (isChecked) {
                triggerSilentPairedUpdateCheck(false);
                toast("已开启开发者模式（可从电脑安装测试版）");
            } else {
                toast("已关闭开发者模式");
            }
            refreshRedesignChromeAndPages();
        });

        showThemedDialog(createThemedDialogBuilder()
                .setTitle(ProductTruthRegistry.SETTINGS_DEV_OPTIONS)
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
        routeModeBeforeModelDialog = ConfigManager.getExoRouteMode(this);
        pendingPreserveRouteAfterModelSave = true;
        modelApiSettingsDialog.showModelAndApiDialog();
    }

    void showSimpleAiBootstrapDialog() {
        routeModeBeforeModelDialog = ConfigManager.getExoRouteMode(this);
        pendingPreserveRouteAfterModelSave = true;
        modelApiSettingsDialog.showSimpleAiBootstrapDialog();
    }

    private void showBootstrapReadyConfirmDialog(String providerLabel, String verifySummary) {
        modelApiSettingsDialog.showBootstrapReadyConfirmDialog(providerLabel, verifySummary);
    }

    TextView makeFieldLabel(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tv.setTextSize(12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setPadding(0, dp(10), 0, dp(4));
        return tv;
    }

    EditText makeStyledEdit(String value, String hint, boolean password) {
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
        final LinearLayout[] cardRef = new LinearLayout[1];
        final PendingApprovalLatchRegistry.Entry[] entryRef = new PendingApprovalLatchRegistry.Entry[1];
        final Runnable attachHighRiskCard = () -> {
            if (isFinishing() || isDestroyed() || layoutMessages == null) return;
            if (entryRef[0] != null && !entryRef[0].isPending()) return;
            LinearLayout card = makeCard(theme.surface, ThemeManager.SEMANTIC_RED, 16);
            TextView title = new TextView(this);
            title.setText("高危操作安全确认（高风险）");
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

            ok.setOnClickListener(v -> {
                if (entryRef[0] != null && !entryRef[0].resolved.compareAndSet(false, true)) return;
                layoutMessages.removeView(card);
                result.set(true);
                latch.countDown();
            });
            no.setOnClickListener(v -> {
                if (entryRef[0] != null && !entryRef[0].resolved.compareAndSet(false, true)) return;
                layoutMessages.removeView(card);
                result.set(false);
                latch.countDown();
            });

            row.addView(ok);
            row.addView(no);
            card.addView(row);
            cardRef[0] = card;
            layoutMessages.addView(card);
            scrollToBottom();
        };
        entryRef[0] = new PendingApprovalLatchRegistry.Entry(
                latch,
                () -> result.set(false),
                attachHighRiskCard);
        pendingApprovalRegistry.register(entryRef[0]);
        runOnUiThread(() -> {
            if (isFinishing() || isDestroyed()) {
                result.set(false);
                if (entryRef[0] != null) entryRef[0].markResolved();
                latch.countDown();
                return;
            }
            switchTab("chat");
            attachHighRiskCard.run();
        });
        try {
            latch.await(5, TimeUnit.MINUTES);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        } finally {
            pendingApprovalRegistry.unregister(entryRef[0]);
            pendingLatches.remove(latch);
        }
        return result.get();
    }

    // ==================== Harness 会话栏与时间轴持久化恢复 ====================

    void removeWelcomeCardIfPresent() {
        if (layoutMessages == null) return;
        for (int i = layoutMessages.getChildCount() - 1; i >= 0; i--) {
            View child = layoutMessages.getChildAt(i);
            if ("welcome_card".equals(child.getTag())) {
                layoutMessages.removeViewAt(i);
            }
        }
        welcomeCardShowingBootstrap = false;
        if (lastRenderedTimelineCount == 0) {
            lastRenderedTimelineCount = 1;
        }
        updateAssistantQuickChipsVisibility();
    }

    private void refreshWelcomeCardStateIfNeeded() {
        if (layoutMessages == null) return;
        int welcomeCount = 0;
        int otherCount = 0;
        for (int i = 0; i < layoutMessages.getChildCount(); i++) {
            View child = layoutMessages.getChildAt(i);
            if ("welcome_card".equals(child.getTag())) {
                welcomeCount++;
            } else {
                otherCount++;
            }
        }
        if (welcomeCount == 0) return;
        if (otherCount > 0) {
            removeWelcomeCardIfPresent();
            return;
        }
        boolean needsInitialSetup = AiBootstrapCoordinator.shouldShowInitialBootstrap(this);
        if (welcomeCardShowingBootstrap && !needsInitialSetup) {
            for (int i = layoutMessages.getChildCount() - 1; i >= 0; i--) {
                if ("welcome_card".equals(layoutMessages.getChildAt(i).getTag())) {
                    layoutMessages.removeViewAt(i);
                }
            }
            addWelcomeCard();
        }
    }

    void runCommandWithCurrentContext(String prompt) {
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
        LinearLayout bannerHost = assistantPageContainer != null ? assistantPageContainer : chatPane;
        View scrollHost = chatScrollFrame != null ? chatScrollFrame : scrollView;
        if (bannerHost == null || scrollHost == null) return;
        int insertIdx = bannerHost.indexOfChild(scrollHost);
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

        engineControlChipBtn = new LinearLayout(this);
        engineControlChipBtn.setOrientation(LinearLayout.HORIZONTAL);
        engineControlChipBtn.setBaselineAligned(false);
        engineControlChipBtn.setGravity(Gravity.CENTER_VERTICAL);
        engineControlChipBtn.setPadding(dp(9), dp(4), dp(8), dp(4));
        engineControlChipBtn.setMinimumHeight(dp(28));
        engineControlChipBtn.setClickable(true);
        engineControlChipBtn.setFocusable(true);
        engineControlChipBtn.setVisibility(View.GONE);

        tvEngineControlChipLabel = new TextView(this);
        tvEngineControlChipLabel.setText("操控 ▾");
        tvEngineControlChipLabel.setTextSize(11.8f);
        tvEngineControlChipLabel.setTypeface(null, Typeface.BOLD);
        tvEngineControlChipLabel.setSingleLine(true);
        engineControlChipBtn.addView(tvEngineControlChipLabel);
        engineControlChipBtn.setOnClickListener(v -> showDesktopQuickControlDialog());

        LinearLayout.LayoutParams ctlChipLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ctlChipLp.setMarginStart(dp(6));
        engineHostStrip.addView(engineControlChipBtn, ctlChipLp);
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

    void showCompactProgressBar(String baseSummary, String detail) {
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

    String resolveLocalModelShortLabel() {
        JSONObject primary = ModelProfileManager.getSlot(this, "primary");
        String rawModel = primary.optString("model", ConfigManager.getPreferredModel(this));
        String pretty = formatModelDisplayLabel(rawModel);
        if (!pretty.isEmpty()) return pretty;
        String label = primary.optString("label", "").trim();
        return !label.isEmpty() ? label : "手机自带 AI";
    }

    private void updateEngineHostStripUi(ConnectionStateEngine.Snapshot snap) {
        if (engineHostStrip == null) return;
        // 首页极简减法：取消第二行常驻灰色副条，电脑文件与电脑控制统一归位至底部「+」唯一动作抽屉
        engineHostStrip.setVisibility(View.GONE);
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
        // 使用后台异步缓存的 Wi-Fi/热点状态，严禁在主线程调用 reflectIsWifiApEnabled 造成掉帧
        refreshNetworkStateCacheAsync(false);
        if (host.hasLan() && (wifiConnectedCached || hotspotActiveCached || WirelessAdbPairer.isWifiConnected(ctx))) {
            return true;
        }
        return host.hasRemoteEngine() && isGeneralNetworkConnected(ctx);
    }

    void syncSelectedAgentHostDisplayNameFromLiveHosts(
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

    void applySuccessfulEngineStatusOnUiThread(ExoRemoteClient.EngineStatusResult status) {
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
        refreshSecondaryHostsDecisionsAsync();
        warmupAllSpacesInBackgroundAsync(true);
        refreshWelcomeCardStateIfNeeded();
    }

    private void refreshSecondaryHostsDecisionsAsync() {
        final Context app = getApplicationContext();
        final ExoHostProfileStore.HostProfile active = ExoHostProfileStore.getActiveHost(app);
        final List<ExoHostProfileStore.HostProfile> allHosts = ExoHostProfileStore.listHosts(app);
        if (allHosts.size() <= 1) return;
        int checked = 0;
        for (final ExoHostProfileStore.HostProfile h : allHosts) {
            if (h == null || !h.hasAnyEndpoint()) continue;
            if (active != null && active.hostId.equals(h.hostId)) continue;
            if (++checked > 4) break;
            AppExecutors.runIo(() -> {
                try {
                    ExoRemoteClient.EngineStatusResult st = ExoRemoteClient.fetchEngineStatus(app, h);
                    if (st != null && st.ok && st.questions != null && !st.questions.isEmpty()) {
                        final List<ExoRemoteClient.EngineQuestion> tagged = new ArrayList<>();
                        for (ExoRemoteClient.EngineQuestion q : st.questions) {
                            if (q != null && !q.questionId.isEmpty()) {
                                tagged.add(q.withSourceHost(h.hostId, h.hostName));
                            }
                        }
                        if (!tagged.isEmpty()) {
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) {
                                    mergeAndRenderEngineQuestions(tagged);
                                }
                            });
                        }
                    }
                } catch (Throwable ignored) {}
            });
        }
    }

    static ChannelSyncState reconcileChannelCacheAfterEngineDisconnect() {
        return new ChannelSyncState(false, false, false);
    }

    static String formatEngineApprovalReceiptNote(ExoRemoteClient.EngineQuestion q, String choice) {
        String cleanChoice = MonoIcons.stripColorEmoji(choice != null ? choice : "").trim();
        if (cleanChoice.isEmpty()) cleanChoice = "已确认";
        return "已确认：" + cleanChoice;
    }

    private void clearDesktopOnlineCacheAndRefreshUi(String reason) {
        ChannelSyncState offline = reconcileChannelCacheAfterEngineDisconnect();
        usbConnectedCached = offline.usbConnected;
        desktopConnectedCached = offline.desktopConnected;
        remoteEngineOnlineCached = offline.remoteEngineOnline;
        lastEngineStatusSuccessMs = 0L;
        cachedEngineHosts = Collections.emptyList();
        if (ConfigManager.isUsbLoopbackUrl(exoDiscoveredTargetUrl)) {
            exoDiscoveredTargetUrl = "";
        }
        ExoRemoteClient.clearUsbDirectCache();
        boolean hardClearEndpoint = reason != null
                && (reason.contains("stealth") || reason.contains("auth") || reason.contains("host_switched"));
        if (hardClearEndpoint) {
            ExoRemoteClient.clearActiveEngineChannelCache();
        } else {
            // 回前台/临时失联保留上次活跃且仍有效的远程或局域网端点记忆，防止被重置回死链 LAN
            ExoRemoteClient.markEngineTemporarilyOfflineKeepEndpoint();
        }
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(getApplicationContext());
        if (activeHost != null && !activeHost.hostId.isEmpty()) {
            ExoHostProfileStore.updateLastChannelStatus(
                    getApplicationContext(), activeHost.hostId, ExoHostProfileStore.CHANNEL_OFFLINE, 0L);
        }
        if (!offlineDemoController.isActive()) {
            ExoNotificationSync.cancelTaskProgress(getApplicationContext(), "engine_status");
            hideCompactProgressBar();
        }
        updateTopConnectionPill();
        refreshDrawerData();
        refreshPairConnectDialogIfNeeded(false);
        scheduleOrCancelDisconnectNoticeTimer();
    }

    private void scheduleOrCancelDisconnectNoticeTimer() {
        compactProgressHandler.removeCallbacks(disconnectNoticeCheckRunnable);
        if (isFinishing() || isDestroyed() || !activityVisible || offlineDemoController.isActive()) return;
        if (AutoStealthGuard.isLevel1ManualStealthActive(this)) {
            ExoConnectionResilienceEngine.global().getNoticeTimer().reset();
            return;
        }
        Context app = getApplicationContext();
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(app);
        boolean hasConfigured = activeHost != null && activeHost.hasAnyEndpoint();
        boolean verifiedOnline = usbConnectedCached || desktopConnectedCached || remoteEngineOnlineCached
                || ExoStreamHub.isStreamConnected();
        if (!hasConfigured || verifiedOnline) {
            ExoConnectionResilienceEngine.global().getNoticeTimer().reset();
            lastShownDisconnectDiagKey = "";
            return;
        }
        boolean netAvailable = RemoteRelayCommandPoller.isAnyNetworkAvailable(app);
        long nowMs = System.currentTimeMillis();
        ExoConnectionResilienceEngine.DiagnosticReport latestDiag =
                ExoConnectionResilienceEngine.global().getLatestDiagnostic();
        ExoConnectionResilienceEngine.DiagnosticReport due = ExoConnectionResilienceEngine.global()
                .getNoticeTimer().evaluate(true, netAvailable, false, nowMs, latestDiag);
        if (due != null && due.hasIssue()) {
            maybeShowDisconnectDiagnosticOnce(activeHost.hostId, due);
            return;
        }
        if (netAvailable) {
            long elapsed = ExoConnectionResilienceEngine.global().getNoticeTimer().getElapsedWithNetworkMs(nowMs);
            long remaining = Math.max(500L, ExoConnectionResilienceEngine.UNREACHABLE_NOTICE_THRESHOLD_MS - elapsed);
            compactProgressHandler.postDelayed(disconnectNoticeCheckRunnable, remaining);
        }
    }

    private void checkDisconnectDiagnosticNoticeOnUiThread() {
        if (isFinishing() || isDestroyed() || !activityVisible || offlineDemoController.isActive()) return;
        Context app = getApplicationContext();
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(app);
        boolean hasConfigured = activeHost != null && activeHost.hasAnyEndpoint();
        boolean verifiedOnline = usbConnectedCached || desktopConnectedCached || remoteEngineOnlineCached
                || ExoStreamHub.isStreamConnected();
        if (!hasConfigured || verifiedOnline) {
            ExoConnectionResilienceEngine.global().getNoticeTimer().reset();
            lastShownDisconnectDiagKey = "";
            return;
        }
        boolean netAvailable = RemoteRelayCommandPoller.isAnyNetworkAvailable(app);
        ExoConnectionResilienceEngine.DiagnosticReport latestDiag =
                ExoConnectionResilienceEngine.global().getLatestDiagnostic();
        ExoConnectionResilienceEngine.DiagnosticReport due = ExoConnectionResilienceEngine.global()
                .getNoticeTimer().evaluate(true, netAvailable, false, System.currentTimeMillis(), latestDiag);
        if (due != null && due.hasIssue()) {
            maybeShowDisconnectDiagnosticOnce(activeHost.hostId, due);
        }
    }

    private void maybeShowDisconnectDiagnosticOnce(
            String hostId, ExoConnectionResilienceEngine.DiagnosticReport report) {
        if (report == null || !report.hasIssue()) return;
        String key = (hostId != null ? hostId : "") + "|" + report.hop.name() + "|" + report.headline;
        if (key.equals(lastShownDisconnectDiagKey)) return;
        lastShownDisconnectDiagKey = key;
        toastLong(report.detail);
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
        final String expectedHostId = activeHost != null ? activeHost.hostId : "";
        AppExecutors.runIo(() -> {
            try {
                ExoRemoteClient.EngineStatusResult st = ExoRemoteClient.fetchEngineStatus(app, activeHost);
                final long completedGen = ExoConnectionResilienceEngine.global().currentGeneration();
                if (st.ok) {
                    lastEngineStatusSuccessMs = System.currentTimeMillis();
                    if (!st.hosts.isEmpty()) {
                        cachedEngineHosts = st.hosts;
                        syncSelectedAgentHostDisplayNameFromLiveHosts(activeHost, st.hosts);
                    }
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || offlineDemoController.isActive()) return;
                        if (completedGen != ExoConnectionResilienceEngine.global().currentGeneration()) return;
                        ExoHostProfileStore.HostProfile cur = ExoHostProfileStore.getActiveHost(app);
                        if (!expectedHostId.isEmpty() && (cur == null || !expectedHostId.equals(cur.hostId))) return;
                        applySuccessfulEngineStatusOnUiThread(st);
                        scheduleOrCancelDisconnectNoticeTimer();
                    });
                } else {
                    ExoRemoteClient.clearUsbDirectCache();
                    ExoRemoteClient.markEngineTemporarilyOfflineKeepEndpoint();
                    if (activeHost != null && !activeHost.hostId.isEmpty()) {
                        ExoHostProfileStore.updateLastChannelStatus(
                                app, activeHost.hostId, ExoHostProfileStore.CHANNEL_OFFLINE, 0L);
                    }
                    boolean lanCapableNow = WirelessAdbPairer.isWifiConnected(app)
                            || ExoRemoteClient.isMobileHotspotActive(app);
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed() || offlineDemoController.isActive()) return;
                        if (completedGen != ExoConnectionResilienceEngine.global().currentGeneration()) return;
                        clearDesktopOnlineCacheAndRefreshUi("resume_status_sync_failed");
                        if (lanCapableNow && activityVisible
                                && !AutoStealthGuard.isLevel1ManualStealthActive(app)) {
                            probeDesktopConnectionStatusAsync();
                        }
                    });
                }
            } catch (Throwable ignored) {
            } finally {
                resumeEngineStatusSyncInFlight.set(false);
            }
        });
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
        if (!AutoStealthGuard.isLevel1ManualStealthActive(this)) {
            RemoteRelayCommandPoller.ensureSyncedWithHostState(getApplicationContext());
            ExoStreamHub.ensureSyncedWithHostState(getApplicationContext());
        }
        updateTopConnectionPill();
        refreshDrawerData();
        triggerSilentPairedUpdateCheck(false);
    }

    private void triggerSilentPairedUpdateCheck(boolean force) {
        if (!force && !ConfigManager.isDeveloperModeEnabled(getApplicationContext())) {
            return;
        }
        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(getApplicationContext());
        if (host == null || !PairedUpdate.hasEncryptedUpdateChannel(host)) return;
        PairedUpdate.Manifest cached = PairedUpdate.getCachedAvailableUpdate(host);
        if (cached != null && availablePairedUpdate == null) {
            availablePairedUpdate = cached;
            refreshRedesignChromeAndPages();
        }
        PairedUpdate.checkUpdateSilentlyIfNeeded(getApplicationContext(), host, force, found -> runOnUiThread(() -> {
            if (isFinishing() || isDestroyed() || found == null || !found.newer()) return;
            availablePairedUpdate = found;
            refreshRedesignChromeAndPages();
            if (!ConfigManager.isDeveloperModeEnabled(getApplicationContext())) return;
            String id = found.identity();
            if (!id.equals(notifiedPairedUpdateIdentity)) {
                notifiedPairedUpdateIdentity = id;
                toastLong("电脑有新测试版 v" + found.name + "，点顶部卡片可直接升级");
            }
        }));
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
            for (String rid : resolvedIds) {
                CommandCoordinator.removePendingRemoteQuestion(getApplicationContext(), rid);
            }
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
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(getApplicationContext());
        String defaultHostId = activeHost != null ? activeHost.hostId : "";
        String defaultHostName = activeHost != null ? activeHost.hostName : "";
        for (ExoRemoteClient.EngineQuestion raw : incoming) {
            if (raw == null || raw.questionId.isEmpty()) continue;
            ExoRemoteClient.EngineQuestion q = raw.sourceHostId.isEmpty()
                    ? raw.withSourceHost(defaultHostId, defaultHostName)
                    : raw;
            String key = q.sourceHostId + "::" + q.questionId;
            boolean exists = false;
            for (int i = 0; i < activeEngineQuestions.size(); i++) {
                ExoRemoteClient.EngineQuestion cur = activeEngineQuestions.get(i);
                String curKey = cur.sourceHostId + "::" + cur.questionId;
                if (key.equals(curKey) || (cur.sourceHostId.isEmpty() && q.questionId.equals(cur.questionId))) {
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
            engineQuestionsExpanded = false;
            engineQuestionsContainer.setVisibility(View.GONE);
            return;
        }
        engineQuestionsContainer.setVisibility(View.VISIBLE);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int amberText = ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY);

        List<ExoRemoteClient.EngineQuestion> snapshotList = new ArrayList<>(activeEngineQuestions);
        int limit = engineQuestionsExpanded ? snapshotList.size() : Math.min(2, snapshotList.size());

        for (int idx = 0; idx < limit; idx++) {
            final ExoRemoteClient.EngineQuestion q = snapshotList.get(idx);
            LinearLayout card = makeCard(theme.surface, ThemeManager.SEMANTIC_AMBER, 14);
            card.setPadding(dp(13), dp(11), dp(13), dp(11));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            clp.bottomMargin = dp(6);
            card.setLayoutParams(clp);

            TextView tvTag = new TextView(this);
            String hostPrefix = !q.hostName.isEmpty() ? ("等你决定 · " + q.hostName) : "等你决定";
            tvTag.setText(hostPrefix);
            tvTag.setTextColor(amberText);
            tvTag.setTextSize(11.2f);
            tvTag.setTypeface(null, Typeface.BOLD);
            card.addView(tvTag);

            TextView tvQ = new TextView(this);
            tvQ.setText(!q.title.isEmpty() ? q.title : "电脑任务正在等你确认下一步");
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

        if (snapshotList.size() > 2) {
            TextView tvToggle = new TextView(this);
            int hiddenCount = snapshotList.size() - 2;
            tvToggle.setText(engineQuestionsExpanded
                    ? "收起其余待决定事项"
                    : ("还有 " + hiddenCount + " 项待决定 · 点此展开"));
            tvToggle.setTextColor(textSub);
            tvToggle.setTextSize(12f);
            tvToggle.setGravity(Gravity.CENTER);
            tvToggle.setPadding(dp(10), dp(6), dp(10), dp(8));
            tvToggle.setOnClickListener(v -> {
                engineQuestionsExpanded = !engineQuestionsExpanded;
                renderEngineQuestionsUi();
            });
            engineQuestionsContainer.addView(tvToggle);
        }
    }

    /**
     * A1 审批消卡唯一门禁（纯 JVM 可单测）：
     * 仅当服务端明确返回有效生效（ok && (resolved || applied || already_resolved)）时才允许删卡、消通知；
     * 任何 not_found / conflict / matched==false / error / 网络失败一律保留待办卡！
     */
    static boolean shouldDismissEngineQuestionAfterApproval(ExoRemoteClient.EngineApprovalResult res) {
        return res != null && res.isAuthoritativelyResolved();
    }

    static String formatApprovalRejectionMessage(ExoRemoteClient.EngineApprovalResult res) {
        if (res == null) return "提交未生效，卡片已保留，请检查电脑连接后重试";
        if ("conflict".equals(res.resolutionStatus)) {
            return "该待办存在状态冲突（可能已在电脑端处理），卡片已保留并正在核对最新状态";
        }
        if ("not_found".equals(res.resolutionStatus) || !res.matched) {
            return "电脑端未匹配到该待办，卡片已保留，正在同步最新待办列表";
        }
        if (!res.error.isEmpty() && !res.error.startsWith("http_") && !res.error.contains("_")) {
            return "提交未生效（" + res.error + "），卡片已保留";
        }
        return "提交未生效，卡片已保留，请检查电脑连接后重试";
    }

    private void submitEngineQuestionChoiceAsync(final ExoRemoteClient.EngineQuestion q, final String choice) {
        if (q == null || q.questionId.isEmpty()) return;
        if (offlineDemoController.isActive() && OfflineDemoController.DEMO_QUESTION_ID.equals(q.questionId)) {
            handleOfflineDemoApprovalClick(choice);
            return;
        }
        toast("正在提交：" + choice);
        new Thread(() -> {
            ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(getApplicationContext());
            ExoHostProfileStore.HostProfile targetHost = (!q.sourceHostId.isEmpty())
                    ? ExoHostProfileStore.getHostById(getApplicationContext(), q.sourceHostId)
                    : null;
            if (targetHost == null && !q.sourceHostId.isEmpty()) {
                runOnUiThread(() -> toastLong("原电脑未连接，已保留待办，没有转交其他电脑。"));
                return;
            }
            if (targetHost == null) targetHost = activeHost;
            boolean isActiveHostTarget = (targetHost != null && activeHost != null
                    && targetHost.hostId.equals(activeHost.hostId));
            ExoRemoteClient.EngineApprovalResult resolvedRes = null;
            if (isActiveHostTarget && ExoStreamHub.connectedToComputer(targetHost.hostId)) {
                resolvedRes = ExoStreamHub.resolveDecisionSync(
                        q.questionId, choice, "", q.workspaceDir, q.artifactVersion, ExoStreamHub.DEFAULT_DECISION_TIMEOUT_MS);
            }
            if (resolvedRes == null) {
                resolvedRes = ExoRemoteClient.submitEngineApproval(
                        getApplicationContext(), targetHost, q.questionId, choice, "", q.artifactVersion, q.workspaceDir);
            }
            final ExoRemoteClient.EngineApprovalResult res = resolvedRes;
            final boolean shouldDismiss = shouldDismissEngineQuestionAfterApproval(res);
            if (shouldDismiss) {
                CommandCoordinator.removePendingRemoteQuestion(getApplicationContext(), q.questionId);
                ExoNotificationSync.cancelApprovalNotification(getApplicationContext(), q.questionId);
            }
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (shouldDismiss) {
                    for (int i = activeEngineQuestions.size() - 1; i >= 0; i--) {
                        if (q.questionId.equals(activeEngineQuestions.get(i).questionId)) {
                            activeEngineQuestions.remove(i);
                        }
                    }
                    renderEngineQuestionsUi();
                    String receiptNote = formatEngineApprovalReceiptNote(q, choice);
                    HarnessSessionStore.SessionMeta activeSession = HarnessSessionStore.ensureActiveSession(MainActivity.this);
                    if (activeSession != null) {
                        HarnessSessionStore.appendTimelineEvent(
                                MainActivity.this,
                                activeSession.id,
                                HarnessSessionStore.TYPE_SYSTEM,
                                "已确认",
                                receiptNote,
                                true,
                                null);
                    }
                    removeWelcomeCardIfPresent();
                    addSystemNote(receiptNote);
                    syncSessionBarFromDiskQuietly();
                    toast(!res.message.isEmpty() ? res.message : ("已提交选择：" + choice));
                } else {
                    // 未匹配/冲突/失败：坚决保留待办卡，给出明确提示并立即重查电脑权威状态
                    renderEngineQuestionsUi();
                    toastLong(formatApprovalRejectionMessage(res));
                    probeDesktopConnectionStatusAsync();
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
                Collections.singletonList("由电脑助手按当前在线服务自动分配"),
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
    private static String formatFriendlyWorkspaceLabel(String rawPath) {
        return AgentHostSwitcherDialog.formatFriendlyWorkspaceLabel(rawPath);
    }

    private static String formatPlainHostShortName(String rawHostId) {
        return AgentHostSwitcherDialog.formatPlainHostShortName(rawHostId);
    }

    private void openProjectRoom(ExoHostProfileStore.HostProfile host) {
        if (host == null) { toastLong("请先在“我的电脑”连接已配对的电脑。"); return; }
        showDesktopPane(host,"all",null);
    }

    Button projectRoomButton(ExoHostProfileStore.HostProfile host) {
        Button button = makeActionBtn("项目群聊", theme.bg, theme.textPrimary);
        applyBtnHeightSpec(button, 42, 10, 8);
        button.setOnClickListener(v -> openProjectRoom(host));
        return button;
    }

    Button remoteCodexButton(ExoHostProfileStore.HostProfile host) {
        Button button = makeActionBtn("远程 Codex 对话", theme.primaryBtnBg, theme.primaryBtnFg);
        applyBtnHeightSpec(button, 44, 10, 8);
        button.setOnClickListener(v -> showDesktopPane(host,"codex",null));
        return button;
    }

    LinearLayout buildQuickRemoteSessionBar(ExoHostProfileStore.HostProfile host) {
        LinearLayout wrap = new LinearLayout(this);
        wrap.setOrientation(LinearLayout.VERTICAL);

        TextView tvQuickRemote = new TextView(this);
        tvQuickRemote.setText("直达电脑原会话");
        tvQuickRemote.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvQuickRemote.setTextSize(12f);
        tvQuickRemote.setTypeface(null, Typeface.BOLD);
        tvQuickRemote.setPadding(dp(2), 0, 0, dp(6));
        wrap.addView(tvQuickRemote);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rowLp.bottomMargin = dp(8);
        row.setLayoutParams(rowLp);

        for (int i = 0; i < MobileRedesignViews.DIRECT_HOST_IDS.length; i++) {
            final String targetAppId = MobileRedesignViews.DIRECT_HOST_IDS[i];
            Button btnApp = makeActionBtn(MobileRedesignViews.DIRECT_HOST_LABELS[i], theme.primaryBtnBg, theme.primaryBtnFg);
            applyBtnHeightSpec(btnApp, 40, 8, 6);
            btnApp.setTextSize(13f);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) blp.setMarginStart(dp(6));
            btnApp.setOnClickListener(v -> showDesktopPane(host, targetAppId, null));
            row.addView(btnApp, blp);
        }
        wrap.addView(row);
        return wrap;
    }

    private final java.util.Map<String,RemoteConversationState> conversationStates = new java.util.HashMap<>();
    private RemoteConversationState conversationState;

    private void detachAnyEmbeddedChatControllers() {
        if (activeEmbeddedRemotePane != null) {
            try {
                activeEmbeddedRemotePane.detachEmbedded();
            } catch (Throwable ignored) {}
            activeEmbeddedRemotePane = null;
        }
        remoteConversationPaneOpen = false;
        if (activeProjectRoomDialog != null) {
            try {
                activeProjectRoomDialog.detachEmbedded();
            } catch (Throwable ignored) {}
            activeProjectRoomDialog = null;
        }
        if (activeChatStageHost != null) {
            activeChatStageHost.removeAllViews();
        }
    }

    private RemoteConversationPane.QuickSwitcherCallback createEmbeddedQuickSwitcherCallback() {
        return new RemoteConversationPane.QuickSwitcherCallback() {
            @Override
            public void onSwitchSpace(RecentSpacesStore.SpaceEntry entry) {
                openSpaceEntryInSingleCanvas(entry);
            }

            @Override
            public void onLongPressSpace(RecentSpacesStore.SpaceEntry entry) {
                showSpaceLongPressMenuDialog(entry);
            }

            @Override
            public void onReturnToInbox() {
                exitActiveChatToMessagesList();
            }

            @Override
            public void onNewLocalChat() {
                createAndSwitchNewSession();
            }

            @Override
            public void onManageLocalSessions() {
                showSessionManagerDialog();
            }

            @Override
            public void onCreateTopicRoom() {
                openCreateTopicRoomFlow();
            }

            @Override
            public void onOpenToolbox() {
                showToolboxQuickSheetDialog();
            }

            @Override
            public void onOpenRightDrawer() {
                openMobileRightDrawer();
            }
        };
    }

    private void applySingleCanvasStageChrome() {
        boolean embeddedFullStage = activeStageMode == StageMode.REMOTE_CHAT
                || activeStageMode == StageMode.ROOM_CHAT;
        boolean inLocalChat = activeStageMode == StageMode.LOCAL_CHAT;
        boolean inTabRoot = activeStageMode == StageMode.TAB_ROOT;

        if (activeChatStageHost != null) {
            activeChatStageHost.setVisibility(embeddedFullStage ? View.VISIBLE : View.GONE);
        }
        if (topBar != null) {
            topBar.setVisibility(embeddedFullStage ? View.GONE : View.VISIBLE);
        }
        if (topBarDivider != null) {
            topBarDivider.setVisibility(embeddedFullStage ? View.GONE : View.VISIBLE);
        }
        if (tabContentFrame != null) {
            tabContentFrame.setVisibility(embeddedFullStage ? View.GONE : View.VISIBLE);
        }
        if (bottomNavBar != null) {
            bottomNavBar.setVisibility(inTabRoot ? View.VISIBLE : View.GONE);
        }
        if (bottomNavDivider != null) {
            bottomNavDivider.setVisibility(inTabRoot ? View.VISIBLE : View.GONE);
        }
        if (assistantPageContainer != null) {
            assistantPageContainer.setVisibility(inLocalChat ? View.VISIBLE : View.GONE);
        }
        if (roomsPageScroll != null) {
            roomsPageScroll.setVisibility(inTabRoot && MobileRedesignViews.TAB_MESSAGES.equals(activeNavTab)
                    ? View.VISIBLE : View.GONE);
        }
        if (toolboxPageScroll != null) {
            toolboxPageScroll.setVisibility(inTabRoot && MobileRedesignViews.TAB_TOOLBOX.equals(activeNavTab)
                    ? View.VISIBLE : View.GONE);
        }
        if (mePageScroll != null) {
            mePageScroll.setVisibility(inTabRoot && MobileRedesignViews.TAB_ME.equals(activeNavTab)
                    ? View.VISIBLE : View.GONE);
        }
        updateChatForegroundVisible();
    }

    void openSpaceEntryInSingleCanvas(RecentSpacesStore.SpaceEntry entry) {
        if (entry == null) return;
        if (entry.spaceKind == RecentSpacesStore.SpaceKind.LOCAL) {
            openLocalAssistantChat(entry.sessionId);
            return;
        }
        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(this);
        if (host == null) {
            toastLong("请先在“我的电脑”连接已配对的电脑。");
            showPairConnectDialog();
            return;
        }
        if (entry.spaceKind == RecentSpacesStore.SpaceKind.DIRECT_HOST) {
            String hid = !entry.hostId.isEmpty() ? entry.hostId : "codex";
            RemoteCodexChat.Target matched = findCachedDirectTarget(hid, entry.sessionId);
            if (matched == null && !entry.sessionId.isEmpty()) {
                matched = new RemoteCodexChat.Target(hid, entry.sessionId, entry.workspaceDir, entry.title);
            }
            showDesktopPane(host, hid, matched);
            return;
        }
        String wsDir = !entry.workspaceDir.isEmpty() ? entry.workspaceDir : "@all";
        boolean projOnly = entry.spaceKind == RecentSpacesStore.SpaceKind.PROJECT_ROOM && !"@all".equals(wsDir);
        openProjectRoomDirect(host, wsDir, projOnly);
    }

    void openLocalAssistantChat(String sessionId) {
        UniversalVoiceEngine.cancelPendingImeVoiceTakeover("open_local_chat");
        detachAnyEmbeddedChatControllers();
        if (sessionId != null && !sessionId.trim().isEmpty()) {
            HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(this);
            if (active == null || !sessionId.trim().equals(active.id)) {
                HarnessSessionStore.switchSession(this, sessionId.trim());
                CommandCoordinator.reloadActiveSessionIntoMemory(this);
                renderActiveHarnessTimeline();
            }
        }
        activeStageMode = StageMode.LOCAL_CHAT;
        activeNavTab = MobileRedesignViews.TAB_MESSAGES;
        closeMobileDrawer();
        closeMobileRightDrawer();
        if (plusSheetOpen) setPlusSheetOpen(false);

        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(this);
        if (meta != null) {
            String sid = RecentSpacesStore.localSpaceId(meta.id);
            String title = resolveLocalAssistantEntryTitle(meta);
            RecentSpacesStore store = RecentSpacesStore.global(this);
            store.recordVisit(RecentSpacesStore.SpaceEntry.builder(sid, RecentSpacesStore.SpaceKind.LOCAL)
                    .sessionId(meta.id)
                    .title(title)
                    .subtitle(resolveLocalAssistantEntrySubtitle(meta))
                    .pinned(true)
                    .lastActivityMs(meta.updatedAt > 0L ? meta.updatedAt : System.currentTimeMillis())
                    .build());
            if (harnessShellController != null) {
                HarnessV2Contracts.LocalViewState restored = harnessShellController.selectSpace(
                        buildLocalUnifiedSessionItem(meta));
                restoreLocalViewStateIntoMainCanvas(restored);
            }
            if (etInput != null && etInput.getText().toString().isEmpty()) {
                String cachedDraft = store.getDraftText(sid);
                if (!cachedDraft.isEmpty()) {
                    applyingRestoredDraft = true;
                    try {
                        etInput.setText(cachedDraft);
                        etInput.setSelection(cachedDraft.length());
                    } finally {
                        applyingRestoredDraft = false;
                    }
                }
            }
        }
        applySingleCanvasStageChrome();
        refreshTimelineFromDiskIfStale();
        refreshWelcomeCardStateIfNeeded();
        updateAssistantQuickChipsVisibility();
        refreshRedesignChromeAndPages();
    }

    private void persistActiveLocalChatDraftAndScroll() {
        if (activeStageMode != StageMode.LOCAL_CHAT) return;
        int scrollY = scrollView != null ? Math.max(0, scrollView.getScrollY()) : 0;
        syncCurrentLocalViewStateToShell(scrollY);
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(this);
        if (meta != null) {
            String sid = RecentSpacesStore.localSpaceId(meta.id);
            String draft = etInput != null && etInput.getText() != null ? etInput.getText().toString() : "";
            RecentSpacesStore store = RecentSpacesStore.global(this);
            store.updateScroll(sid, scrollY, "");
            store.updateDraft(sid, draft);
        }
    }

    void exitActiveChatToMessagesList() {
        UniversalVoiceEngine.cancelPendingImeVoiceTakeover("exit_active_chat");
        boolean hadDraft = false;
        if (activeStageMode == StageMode.LOCAL_CHAT) {
            persistActiveLocalChatDraftAndScroll();
            hadDraft = etInput != null && etInput.getText() != null && !etInput.getText().toString().trim().isEmpty();
        } else if (activeStageMode == StageMode.REMOTE_CHAT && activeEmbeddedRemotePane != null) {
            hadDraft = activeEmbeddedRemotePane.hasUnsentDraft();
        } else if (activeStageMode == StageMode.ROOM_CHAT && activeProjectRoomDialog != null) {
            hadDraft = activeProjectRoomDialog.hasUnsentDraft();
        }
        // 无损保存后卸载嵌入式控制器，绝不调用任何洗回本地会话的方法！
        detachAnyEmbeddedChatControllers();
        closeMobileDrawer();
        closeMobileRightDrawer();
        if (plusSheetOpen) setPlusSheetOpen(false);
        activeStageMode = StageMode.TAB_ROOT;
        activeNavTab = MobileRedesignViews.TAB_MESSAGES;
        applySingleCanvasStageChrome();
        refreshRedesignChromeAndPages();
        if (hadDraft) {
            toast(DRAFT_SAVED_TOAST_TEXT);
        }
    }

    /**
     * 跨端全局会话秒切抽屉统一入口（供随身助理、Codex/反重力/DSH 单聊与项目群聊共同调用）：
     * 顶部自带「全部 / 随身 / 群聊 / 反重力 / Codex / DSH」6 组快捷分组标签，
     * 允许用户在任意单聊或群聊中 1 步秒切到其他软件、项目群聊或随身助理，底部无「回信」工程按钮。
     */
    void openGlobalSessionDrawer(String currentSpaceId) {
        if (isFinishing() || isDestroyed()) return;
        if (activeStageMode == StageMode.LOCAL_CHAT) {
            persistActiveLocalChatDraftAndScroll();
        }
        String resolvedCurrentId = currentSpaceId != null ? currentSpaceId.trim() : "";
        if (resolvedCurrentId.isEmpty()) {
            if (activeStageMode == StageMode.LOCAL_CHAT) {
                HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(this);
                if (meta != null) resolvedCurrentId = RecentSpacesStore.localSpaceId(meta.id);
            } else if (activeStageMode == StageMode.REMOTE_CHAT && activeEmbeddedRemotePane != null) {
                resolvedCurrentId = activeEmbeddedRemotePane.getCurrentSpaceId();
            } else if (activeStageMode == StageMode.ROOM_CHAT && activeProjectRoomDialog != null) {
                resolvedCurrentId = activeProjectRoomDialog.getCurrentSpaceId();
            }
        }
        final String effectiveCurrentId = resolvedCurrentId;
        List<RecentSpacesStore.SpaceEntry> spaces = buildUnifiedMessagesEntriesSnapshot();
        if (activeQuickSwitcherDialog != null && activeQuickSwitcherDialog.isShowing()) {
            try { activeQuickSwitcherDialog.dismiss(); } catch (Throwable ignored) {}
        }
        activeQuickSwitcherDialog = UnifiedHarnessShellController.showGlobalSessionDrawerDialog(
                this,
                currentTheme(),
                effectiveCurrentId,
                spaces,
                UnifiedHarnessShellController.CrossHostDrawerFilter.ALL,
                new UnifiedHarnessShellController.GlobalSessionDrawerCallbacks() {
                    @Override
                    public void onSelectSpace(RecentSpacesStore.SpaceEntry entry) {
                        activeQuickSwitcherDialog = null;
                        if (entry != null && !entry.spaceId.equals(effectiveCurrentId)) {
                            openSpaceEntryInSingleCanvas(entry);
                        }
                    }

                    @Override
                    public void onLongClickSpace(RecentSpacesStore.SpaceEntry entry) {
                        activeQuickSwitcherDialog = null;
                        showSpaceLongPressMenuDialog(entry);
                    }

                    @Override
                    public void onReturnToInbox() {
                        activeQuickSwitcherDialog = null;
                        exitActiveChatToMessagesList();
                    }

                    @Override
                    public void onNewLocalChat() {
                        activeQuickSwitcherDialog = null;
                        if (hasPairedConnectedDesktop()) {
                            showMessagesNewMenuDialog();
                        } else {
                            createAndSwitchNewSession();
                        }
                    }

                    @Override
                    public void onRefreshRequested() {
                        activeQuickSwitcherDialog = null;
                        warmupAllSpacesInBackgroundAsync(true);
                        toast("正在同步最新会话与群聊");
                    }

                    @Override
                    public void onDismissed() {
                        activeQuickSwitcherDialog = null;
                    }
                }
        );
    }

    /**
     * 非侵入桥接单聊嵌入舞台中的会话抽屉入口：
     * 1) 将旧版单软件「会话列表」按钮统一转接到跨端全局 6 组秒切抽屉（允许从 Codex 私聊 1 步直切群聊或随身助理）；
     * 2) 隐藏旧版抽屉底部工程味的「回信」按钮，不修改禁区文件。
     */
    private void bridgeLegacyPaneDrawerToGlobal(View rootView) {
        if (rootView == null) return;
        CharSequence cd = rootView.getContentDescription();
        if (cd != null && "会话列表".contentEquals(cd)) {
            rootView.setOnClickListener(v -> openGlobalSessionDrawer(
                    activeEmbeddedRemotePane != null ? activeEmbeddedRemotePane.getCurrentSpaceId() : ""));
        }
        if (rootView instanceof Button) {
            CharSequence txt = ((Button) rootView).getText();
            if (txt != null && "回信".contentEquals(txt.toString().trim())) {
                rootView.setVisibility(View.GONE);
            }
        }
        if (rootView instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) rootView;
            for (int i = 0; i < vg.getChildCount(); i++) {
                bridgeLegacyPaneDrawerToGlobal(vg.getChildAt(i));
            }
        }
    }

    private void openUnifiedQuickSwitcherFromLocalChat() {
        if (isFinishing() || isDestroyed()) return;
        persistActiveLocalChatDraftAndScroll();
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(this);
        String currentSpaceId = meta != null ? RecentSpacesStore.localSpaceId(meta.id) : "";
        openGlobalSessionDrawer(currentSpaceId);
    }

    private void openCreateTopicRoomFlow() {
        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(this);
        if (host == null) {
            toastLong("请先连接已配对的电脑，再新建多助手话题群。");
            showPairConnectDialog();
            return;
        }
        openProjectRoomDirect(host, "@all", false);
        if (activeProjectRoomDialog != null) {
            if (activeChatStageHost != null) {
                activeChatStageHost.post(() -> {
                    if (activeProjectRoomDialog != null && activeProjectRoomDialog.isShowing()) {
                        activeProjectRoomDialog.openCreateTopicDialogFromHost();
                    }
                });
            }
        }
    }

    void showDesktopPane(ExoHostProfileStore.HostProfile host,String hostId,RemoteCodexChat.Target target) {
        if ("reports".equals(hostId)) {
            startActivity(new Intent(this,DesktopReportActivity.class));
            return;
        }
        if (host == null) { toastLong("请先在“我的电脑”连接已配对的电脑。"); return; }
        String key = RemoteTurnStore.pairKey(host);
        conversationState = conversationStates.computeIfAbsent(key, k -> {
            RemoteConversationState s = new RemoteConversationState();
            s.attachPersistence(getSharedPreferences("shellmind_remote_conv_state_v1", Context.MODE_PRIVATE));
            return s;
        });
        if ("all".equals(hostId) || "project".equals(hostId)) {
            openProjectRoomDirect(host, "", "project".equals(hostId));
            return;
        }
        UniversalVoiceEngine.cancelPendingImeVoiceTakeover("switch_to_remote_chat");
        persistActiveLocalChatDraftAndScroll();
        detachAnyEmbeddedChatControllers();
        closeMobileDrawer();
        closeMobileRightDrawer();
        if (plusSheetOpen) setPlusSheetOpen(false);
        activeStageMode = StageMode.REMOTE_CHAT;
        remoteConversationPaneOpen = true;
        applySingleCanvasStageChrome();
        RemoteConversationPane pane = new RemoteConversationPane(this, host, conversationState);
        activeEmbeddedRemotePane = pane;
        pane.attachEmbedded(
                activeChatStageHost,
                hostId,
                target,
                this::exitActiveChatToMessagesList,
                createEmbeddedQuickSwitcherCallback(),
                this::openMobileDrawer);
        bridgeLegacyPaneDrawerToGlobal(activeChatStageHost);
        updateChatForegroundVisible();
    }

    void openProjectRoomDirect(ExoHostProfileStore.HostProfile host, String initialDir, boolean projectOnly) {
        if (host == null) {
            toastLong("请先在“我的电脑”连接已配对的电脑。");
            return;
        }
        String key = RemoteTurnStore.pairKey(host);
        conversationState = conversationStates.computeIfAbsent(key, k -> {
            RemoteConversationState s = new RemoteConversationState();
            s.attachPersistence(getSharedPreferences("shellmind_remote_conv_state_v1", Context.MODE_PRIVATE));
            return s;
        });
        UniversalVoiceEngine.cancelPendingImeVoiceTakeover("switch_to_room_chat");
        persistActiveLocalChatDraftAndScroll();
        detachAnyEmbeddedChatControllers();
        closeMobileDrawer();
        closeMobileRightDrawer();
        if (plusSheetOpen) setPlusSheetOpen(false);
        String targetDir = initialDir != null ? initialDir.trim() : "";
        if (targetDir.isEmpty() && !projectOnly) {
            targetDir = "@all";
        }
        List<ProjectRoomClient.Project> cachedProjects = RecentSpacesStore.global(this).loadRoomProjects(key);
        ProjectRoomClient.Project preloaded = ProjectRoomDialog.resolvePreloadedProject(null, targetDir, cachedProjects);
        activeStageMode = StageMode.ROOM_CHAT;
        applySingleCanvasStageChrome();
        ProjectRoomDialog room = new ProjectRoomDialog(this, host, projectOnly, targetDir, conversationState, harnessShellController);
        activeProjectRoomDialog = room;
        room.attachEmbedded(
                activeChatStageHost,
                preloaded,
                targetDir,
                this::exitActiveChatToMessagesList,
                createEmbeddedQuickSwitcherCallback(),
                this::openMobileDrawer);
        updateChatForegroundVisible();
    }

    private void showAgentHostSwitcherDialog() {
        agentHostSwitcherDialog.showAgentHostSwitcherDialog();
    }

    private void showDesktopQuickControlDialog() {
        agentHostSwitcherDialog.showDesktopQuickControlDialog();
    }

    private void dispatchDesktopControlActionAsync(
            final String action, final JSONObject payload, final String pendingToast) {
        agentHostSwitcherDialog.dispatchDesktopControlActionAsync(action, payload, pendingToast);
    }

    void appendMirrorMessagesTailToUi(ExoStreamHub.MirrorSnapshot mirror) {
        if (mirror == null || mirror.messages.isEmpty() || layoutMessages == null) return;
        removeWelcomeCardIfPresent();
        int total = mirror.messages.size();
        int start = Math.max(0, total - 6);
        for (int i = start; i < total; i++) {
            ExoStreamHub.MirrorMessage m = mirror.messages.get(i);
            if (m == null || m.text.isEmpty()) continue;
            boolean isUser = "user".equals(m.role);
            String sender = isUser ? "我" : (!m.sender.isEmpty() ? ("电脑 · " + m.sender) : "电脑助手");
            addBubble(sender, m.text, isUser, i == total - 1);
        }
    }

    /**
     * 极简外部网页书签（仅收容于 设置 → 进阶选项，不在主界面与连接弹窗露出）。
     */
    private void showExternalWebBookmarkDialog() {
        agentHostSwitcherDialog.showExternalWebBookmarkDialog();
    }

    /**
     * 解析并导入 exo://pair?... / JSON / 远程引擎地址，立刻切换为活跃主机并触发原生引擎连通性检测。
     */
    private boolean importExoPairUriAndConnect(String rawText, boolean showFeedbackToast) {
        return pairConnectDialogController.importExoPairUriAndConnect(rawText, showFeedbackToast);
    }

    private void showPasteExoPairDialog() {
        pairConnectDialogController.showPasteExoPairDialog();
    }

    private void showRemoteEngineManualDialog() {
        pairConnectDialogController.showRemoteEngineManualDialog();
    }

    private void testHostConnectionAsync(final ExoHostProfileStore.HostProfile host, final boolean reopenConnectDialogOnDone) {
        pairConnectDialogController.testHostConnectionAsync(host, reopenConnectDialogOnDone);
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
            if (engineControlChipBtn != null) {
                GradientDrawable ctlBg = new GradientDrawable();
                ctlBg.setColor(bgColor);
                ctlBg.setStroke(Math.max(1, dp(1) / 2), borderStrong);
                ctlBg.setCornerRadius(dp(99));
                engineControlChipBtn.setBackground(ctlBg);
            }
            if (tvEngineControlChipLabel != null) tvEngineControlChipLabel.setTextColor(textPrimary);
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

    static boolean shouldSkipDiskTimelineReload(boolean agentLoopRunning, int pendingLatchCount) {
        return agentLoopRunning || pendingLatchCount > 0;
    }

    private void refreshTimelineFromDiskIfStale() {
        // 活跃 Agent 执行或阻塞等待人工确认/凭证卡期间，严禁从磁盘旧快照覆写内存 SESSION_HISTORY 或冲掉当前交互卡
        if (shouldSkipDiskTimelineReload(CommandCoordinator.isAgentLoopRunning(), pendingLatches.size())) {
            syncSessionBarFromDiskQuietly();
            return;
        }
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

    void syncSessionBarFromDiskQuietly() {
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(this);
        updateHarnessSessionBar(meta);
    }

    void renderActiveHarnessTimeline() {
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(this);
        updateHarnessSessionBar(meta);
        if (layoutMessages == null) return;
        removeActiveThinkingCard();
        layoutMessages.removeAllViews();
        activePendingStatusView = null;
        if (bgProgressBanner != null) bgProgressBanner.setVisibility(View.GONE);
        lastTrackedUserPrompt = "";

        List<HarnessSessionStore.TimelineEvent> events = HarnessSessionStore.loadTimelineEvents(this, meta.id);
        lastRenderedTimelineCount = events.size();
        lastRenderedLastEventTs = events.isEmpty() ? 0L : events.get(events.size() - 1).ts;
        updateAssistantQuickChipsVisibility();
        if (events.isEmpty()) {
            addWelcomeCard();
            userScrolledUp = false;
            unreadContentWhileScrolledUp = false;
            updateScrollToBottomPillState();
            pendingApprovalRegistry.reattachAllPendingCards();
            return;
        }
        for (HarnessSessionStore.TimelineEvent ev : events) {
            String t = ev.type != null ? ev.type : HarnessSessionStore.TYPE_SYSTEM;
            if (HarnessSessionStore.TYPE_USER.equals(t)) {
                String speaker = (ev.title != null && !ev.title.isEmpty()) ? ev.title : "你";
                trackUserPrompt(ev.body);
                addBubble(speaker, ev.body, true, false, Collections.emptyList(), ev.attachments);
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
        // 切换深浅主题重绘时间线后，立即以新主题安全重绑所有未决审批卡/确认卡/凭证卡，防止挂死后台 CountDownLatch
        pendingApprovalRegistry.reattachAllPendingCards();
        scrollToBottomForce();
    }

    void createAndSwitchNewSession() {
        if (CommandCoordinator.isAgentLoopRunning()) {
            Toast.makeText(getApplicationContext(), "当前有任务正在执行，请先等待完成或点击停下", Toast.LENGTH_SHORT).show();
            return;
        }
        HarnessSessionStore.SessionMeta prev = HarnessSessionStore.ensureActiveSession(this);
        HarnessSessionStore.SessionMeta next = HarnessSessionStore.createOrReuseEmptySession(this, null);
        boolean reusedEmpty = prev != null && next != null && prev.id.equals(next.id);
        pendingBgRetryPrompt.set("");
        DynamicSurfaceAssembler.clearEphemeralOnNewSession(this);
        CommandCoordinator.reloadActiveSessionIntoMemory(this);
        if (harnessShellController != null && next != null) {
            harnessShellController.selectSpace(buildLocalUnifiedSessionItem(next));
        }
        if (!"chat".equals(activeTab)) switchTab("chat");
        else openLocalAssistantChat(next != null ? next.id : null);
        renderActiveHarnessTimeline();
        refreshDrawerData();
        Toast.makeText(getApplicationContext(),
                reusedEmpty ? "当前已是新对话，直接说就行" : "已新建对话",
                Toast.LENGTH_SHORT).show();
    }

    private void updateAssistantQuickChipsVisibility() {
        if (quickActionChipsHost == null) return;
        quickActionChipsHost.setVisibility(
                shouldShowAssistantQuickChips(lastRenderedTimelineCount) ? View.VISIBLE : View.GONE);
    }

    void showSessionManagerDialog() {
        pocketAndMemoryDialogController.showSessionManagerDialog();
    }

    private void addCheckpointCard(JSONObject cp, boolean scroll) {
        chatTimelineCardRenderer.addCheckpointCard(cp, scroll);
    }

    private void renderFailureRecoveryCard(HarnessSessionStore.FailureMeta meta) {
        renderFailureRecoveryCard(meta, true);
    }

    private void renderFailureRecoveryCard(HarnessSessionStore.FailureMeta meta, boolean scroll) {
        chatTimelineCardRenderer.renderFailureRecoveryCard(meta, scroll);
    }

    private void addThoughtCard(String thought) {
        addThoughtCard(thought, true);
    }

    private void addThoughtCard(String thought, boolean scroll) {
        chatTimelineCardRenderer.addThoughtCard(thought, scroll);
    }

    private void addCmdResultCard(boolean approved, String cmd, String output) {
        addCmdResultCard(approved, cmd, output, true);
    }

    static boolean isSecurityBlockedAudit(String cmd, String output) {
        String c = cmd != null ? cmd : "";
        String o = output != null ? output : "";
        String combined = c + "\n" + o;
        String low = combined.toLowerCase(Locale.ROOT);
        if (combined.contains("高危命令已被拦截")
                || combined.contains("已拦截最终付款")
                || combined.contains("最终付款")
                || combined.contains("检测到敏感界面")
                || combined.contains("隐私黑名单")
                || combined.contains("签名拦截")
                || combined.contains("支付密码")
                || combined.contains("安全拦截")
                || low.contains("payment_blocked")) {
            return true;
        }
        if ((combined.contains("APK") || combined.contains("apk") || combined.contains("隐身"))
                && combined.contains("拦截")) {
            return true;
        }
        return false;
    }

    private void addCmdResultCard(boolean approved, String cmd, String output, boolean scroll) {
        chatTimelineCardRenderer.addCmdResultCard(approved, cmd, output, scroll);
    }

    static boolean isRemoteDesktopMessageSource(String sender) {
        String s = MonoIcons.stripColorEmoji(sender != null ? sender : "").trim();
        if (s.isEmpty()) return false;
        return s.contains("电脑")
                || s.contains("桌面")
                || s.contains("远程")
                || s.contains("外骨骼引擎")
                || s.contains("加密直连");
    }

    static String resolveResultCardMetaLabel(String sender) {
        return isRemoteDesktopMessageSource(sender) ? "电脑完成" : "本机完成";
    }

    void addBubble(String sender, String text, boolean isUser) {
        addBubble(sender, text, isUser, true, Collections.emptyList(), Collections.emptyList());
    }

    private void addBubble(String sender, String text, boolean isUser, boolean scroll) {
        addBubble(sender, text, isUser, scroll, Collections.emptyList(), Collections.emptyList());
    }

    private void addBubble(
            String sender,
            String text,
            boolean isUser,
            boolean scroll,
            final List<ExoRemoteClient.MemoryRef> memoryRefs
    ) {
        addBubble(sender, text, isUser, scroll, memoryRefs, Collections.emptyList());
    }

    private void addBubble(
            String sender,
            String text,
            boolean isUser,
            boolean scroll,
            final List<ExoRemoteClient.MemoryRef> memoryRefs,
            final List<HarnessSessionStore.Attachment> attachments
    ) {
        removeWelcomeCardIfPresent();
        final String cleanSender = MonoIcons.stripColorEmoji(sender != null ? sender : "");
        final String resultMetaLabel = resolveResultCardMetaLabel(cleanSender);
        chatTimelineCardRenderer.addBubble(
                text, isUser, scroll, memoryRefs, attachments, cleanSender, resultMetaLabel);
    }

    private void showActiveThinkingCard(String statusText) {
        chatTimelineCardRenderer.showActiveThinkingCard(statusText);
    }

    private void removeActiveThinkingCard() {
        chatTimelineCardRenderer.removeActiveThinkingCard();
    }

    static String formatMemoryRefsFootprintLabel(int count) {
        return String.format(Locale.ROOT, "参考了 %d 条记忆", Math.max(0, count));
    }

    /**
     * 真实记忆出处脚印弹窗：展示本条回复引用的外置皮层记忆摘要，支持一键「标为过时」同步桌面。
     */
    void showMemoryRefsSheetDialog(
            final List<ExoRemoteClient.MemoryRef> refs,
            final boolean isDemoOnly
    ) {
        pocketAndMemoryDialogController.showMemoryRefsSheetDialog(refs, isDemoOnly);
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

    TextView makeSubtleTextLink(String label) {
        TextView tv = new TextView(this);
        tv.setText(label);
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tv.setTextSize(12f);
        tv.setPadding(dp(4), dp(3), dp(4), dp(3));
        return tv;
    }

    TextView addSystemNote(String text) {
        return addSystemNote(text, true);
    }

    TextView addSystemNote(String text, boolean scroll) {
        TextView tv = new TextView(this);
        tv.setText(MonoIcons.stripColorEmoji(text != null ? text : ""));
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tv.setTextSize(12f);
        tv.setPadding(dp(4), dp(5), dp(4), dp(5));
        layoutMessages.addView(tv);
        if (scroll) scrollToBottom();
        return tv;
    }

    LinearLayout makeCard(String fillHex, String strokeHex, int radiusDp) {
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

    void applyBtnHeightSpec(Button b, int minHeightDp, int padHDp, int padVDp) {
        int mh = dp(minHeightDp);
        b.setMinHeight(mh);
        b.setMinimumHeight(mh);
        b.setPadding(dp(padHDp), dp(padVDp), dp(padHDp), dp(padVDp));
    }

    Button makeActionBtn(String text, String bgHex, String fgHex) {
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
            gd.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(t.border, Color.GRAY));
        }
        gd.setCornerRadius(dp(12));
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
        chatTimelineCardRenderer.addRemoteChannelHandoffBubble(message, url, channelLabel, userPrompt);
    }

    boolean isUsbDataOrChargePlugged() {
        try {
            Intent bat = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
            if (bat != null) {
                int plugged = bat.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0);
                if ((plugged & BatteryManager.BATTERY_PLUGGED_USB) != 0) {
                    return true;
                }
            }
        } catch (Throwable ignored) {}
        return ExoRemoteClient.isUsbDirectDetected() || usbConnectedCached;
    }

    /**
     * 后台异步探测并缓存 Wi-Fi 与手机个人热点状态，彻底根除主线程调用
     * reflectIsWifiApEnabled / NetworkInterface.getNetworkInterfaces() 导致的冷启动与刷新卡顿。
     */
    private void refreshNetworkStateCacheAsync(boolean force) {
        long now = System.currentTimeMillis();
        if (!force && lastNetworkStateProbeMs > 0L && (now - lastNetworkStateProbeMs) < NETWORK_STATE_CACHE_TTL_MS) {
            return;
        }
        if (!networkStateProbeInFlight.compareAndSet(false, true)) {
            return;
        }
        final Context app = getApplicationContext();
        AppExecutors.runIo(() -> {
            try {
                boolean wifi = app != null && WirelessAdbPairer.isWifiConnected(app);
                boolean hotspot = app != null && ExoRemoteClient.isMobileHotspotActive(app);
                boolean changed = (wifi != wifiConnectedCached) || (hotspot != hotspotActiveCached);
                wifiConnectedCached = wifi;
                hotspotActiveCached = hotspot;
                lastNetworkStateProbeMs = System.currentTimeMillis();
                if (changed) {
                    runOnUiThread(() -> {
                        if (isFinishing() || isDestroyed()) return;
                        updateTopConnectionPill();
                    });
                }
            } catch (Throwable ignored) {
            } finally {
                networkStateProbeInFlight.set(false);
            }
        });
    }

    ConnectionStateEngine.Snapshot captureCurrentConnectionSnapshot() {
        refreshNetworkStateCacheAsync(false);
        boolean stealth = AutoStealthGuard.isLevel1ManualStealthActive(this);
        Context app = getApplicationContext() != null ? getApplicationContext() : this;
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(app);
        boolean hasPairedOrHost = ConfigManager.isExoPaired(app)
                || (activeHost != null && activeHost.hasAnyEndpoint());
        boolean streamLive = !stealth && ExoStreamHub.isStreamConnected();
        String streamChannel = streamLive ? ExoStreamHub.getActiveChannel() : "";
        boolean desktopOnline = !stealth && hasPairedOrHost
                && (desktopConnectedCached || (streamLive && !ExoHostProfileStore.CHANNEL_REMOTE.equals(streamChannel)));
        boolean remoteOnline = !stealth && activeHost != null
                && (remoteEngineOnlineCached || (streamLive && ExoHostProfileStore.CHANNEL_REMOTE.equals(streamChannel)));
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
                : ConfigManager.getDesktopName(app);
        boolean wifiNow = wifiConnectedCached;
        boolean hotspotNow = hotspotActiveCached;
        boolean localModelReady = false;
        try {
            localModelReady = SecureCredentialStore.hasSlotApiKey(app, "primary")
                    || SecureCredentialStore.hasSlotApiKey(app, "helper")
                    || !ModelProfileManager.getApiKeyForSlot(app, "primary").isEmpty()
                    || !getApiKey().isEmpty();
        } catch (Throwable ignored) {}
        boolean overlayPerm = WirelessAdbPairer.canDrawOverlays(app);
        boolean notifPerm = WirelessAdbPairer.hasNotificationPermission(app);
        boolean devOpts = WirelessAdbPairer.isDeveloperOptionsEnabled(app);
        boolean usagePerm = AutoStealthGuard.hasUsageStatsPermission(app);
        String precomputedCode = ConfigManager.ensurePrecomputedPairCode(app);

        if (stealth) {
            return ConnectionStateEngine.evaluate(
                    ConnectionStateEngine.RawInputs.builder()
                            .wifiConnected(wifiNow)
                            .hotspotActive(hotspotNow)
                            .localModelConfigured(localModelReady)
                            .overlayPermGranted(overlayPerm)
                            .notifPermGranted(notifPerm)
                            .devOptionsEnabled(devOpts)
                            .usageStatsPermGranted(usagePerm)
                            .precomputedPairCode(precomputedCode)
                            .build());
        }

        boolean usbTunnelReady = !ConfigManager.getEphemeralUsbHubUrl().isEmpty()
                || ConfigManager.isUsbLoopbackUrl(discoveredUrl)
                || ExoRemoteClient.isUsbDirectDetected();
        boolean desktopPaired = ConfigManager.isExoPaired(app);
        List<ExoHostProfileStore.HostProfile> hosts = ExoHostProfileStore.listHosts(app);
        int savedHostCount = hosts.size();
        boolean remoteEngineConfigured = false;
        String activeHostName = "";
        String selectedAgentHostId = "";
        String selectedAgentHostLabel = "";
        String remoteEndpointUrl = "";
        String remoteTransportLabel = "";
        if (activeHost != null) {
            activeHostName = activeHost.hostName;
            if (desktopName.isEmpty()) desktopName = activeHost.hostName;
            remoteEngineConfigured = activeHost.hasRemoteEngine();
            if (activeHost.hasToken() || activeHost.hasAnyEndpoint()) {
                desktopPaired = true;
            }
            if (desktopOnline || remoteOnline) {
                selectedAgentHostId = activeHost.selectedAgentHostId;
                selectedAgentHostLabel = activeHost.selectedAgentHostName;
            }
            String activeEndpoint = ExoRemoteClient.getLastActiveEngineEndpoint();
            String streamEndpoint = ExoStreamHub.getActiveEndpointUrl();
            if (ExoStreamHub.isStreamConnected() && !streamEndpoint.isEmpty()) {
                remoteEndpointUrl = streamEndpoint;
                String streamLbl = ExoStreamHub.getActiveTransportLabel();
                if (!streamLbl.isEmpty()) remoteTransportLabel = streamLbl;
            } else if (remoteOnline && !activeEndpoint.isEmpty()) {
                remoteEndpointUrl = activeEndpoint;
            } else if (!activeHost.primaryFrpUrl().isEmpty()) {
                remoteEndpointUrl = activeHost.primaryFrpUrl();
            } else {
                remoteEndpointUrl = activeHost.primaryRemoteUrl();
            }
            if (!activeHost.customFrpUrl.isEmpty()
                    && (activeHost.customFrpUrl.equals(remoteEndpointUrl) || !remoteOnline)) {
                remoteTransportLabel = "frp";
            }
        }
        boolean remoteChannelConfigured = false;
        String remoteChannelLabel = RemoteWebChannelManager.DEFAULT_LABEL;
        RemoteWebChannelManager.Config remoteCfg = RemoteWebChannelManager.loadConfig(app);
        if (remoteCfg != null) {
            remoteChannelConfigured = remoteCfg.hasValidUrl();
            remoteChannelLabel = remoteCfg.effectiveLabel();
        }
        boolean bgDisplayReady = BgBrowserRelayController.isBgDisplayReady(app);
        boolean fullDuplexActive = ExoStreamHub.isStreamConnected();
        boolean relayPollingNow = !fullDuplexActive && RemoteRelayCommandPoller.isActiveRunning();

        long lastRecentMs = 0L;
        long verifiedNowMs = 0L;
        long engineVerifiedAt = ExoRemoteClient.getLastVerifiedEngineOnlineAtMs();
        ExoConnectionResilienceEngine.DiagnosticReport latestDiag =
                ExoConnectionResilienceEngine.global().getLatestDiagnostic();
        if (activeHost != null) {
            lastRecentMs = Math.max(
                    activeHost.lastOnlineAtMs,
                    ExoConnectionResilienceEngine.global().getLastVerifiedAtMsForHost(activeHost.hostId));
            String verifiedHostId = ExoRemoteClient.getLastActiveEngineHostId();
            if (!verifiedHostId.isEmpty() && !activeHost.hostId.equals(verifiedHostId)) {
                engineVerifiedAt = 0L;
            }
        } else {
            lastRecentMs = ConfigManager.getHubLastOnlineAt(app);
        }
        lastRecentMs = Math.max(lastRecentMs, engineVerifiedAt);
        if (desktopOnline || remoteOnline) {
            verifiedNowMs = engineVerifiedAt > 0L ? engineVerifiedAt : lastRecentMs;
            lastRecentMs = Math.max(lastRecentMs, verifiedNowMs);
        }

        return ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder()
                        .wifiConnected(wifiNow)
                        .hotspotActive(hotspotNow)
                        .usbTunnelReady(usbTunnelReady)
                        .desktopPaired(desktopPaired)
                        .desktopOnline(desktopOnline)
                        .desktopName(desktopName)
                        .discoveredLanUrl(discoveredUrl)
                        .remoteChannelConfigured(remoteChannelConfigured)
                        .remoteChannelLabel(remoteChannelLabel)
                        .localModelConfigured(localModelReady)
                        .bgDisplayReady(bgDisplayReady)
                        .overlayPermGranted(overlayPerm)
                        .notifPermGranted(notifPerm)
                        .devOptionsEnabled(devOpts)
                        .usageStatsPermGranted(usagePerm)
                        .precomputedPairCode(precomputedCode)
                        .remoteEngineConfigured(remoteEngineConfigured)
                        .remoteEngineOnline(remoteOnline)
                        .activeHostName(activeHostName)
                        .selectedAgentHostId(selectedAgentHostId)
                        .selectedAgentHostLabel(selectedAgentHostLabel)
                        .savedHostCount(savedHostCount)
                        .remoteEndpointUrl(remoteEndpointUrl)
                        .remoteTransportLabel(remoteTransportLabel)
                        .fullDuplexStreamActive(fullDuplexActive)
                        .relayPollingActive(relayPollingNow)
                        .lastRecentlyReachableAtMs(lastRecentMs)
                        .verifiedOnlineAtMs(verifiedNowMs)
                        .diagnosticReport(latestDiag)
                        .build());
    }

    static final String INPUT_HINT_NEED_AI_OR_OFFLINE = "接入 AI，或直接试试离线功能…";
    static final String INPUT_HINT_DESKTOP_AUTO = "给电脑助手发消息…";

    static String formatDesktopRouteInputHint(String hostChip) {
        String clean = hostChip != null ? hostChip.trim() : "";
        if (clean.isEmpty() || "自动".equals(clean) || "自动分派".equals(clean)) {
            return INPUT_HINT_DESKTOP_AUTO;
        }
        return "给 " + clean + " 发消息…";
    }

    void updateTopConnectionPill() {
        if (btnConnPill == null || tvConnStatus == null || viewConnDot == null || theme == null) return;
        ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        boolean stealth = AutoStealthGuard.isLevel1ManualStealthActive(this);
        String routeMode = MobileRedesignViews.normalizeRouteModeKey(ConfigManager.getExoRouteMode(this));
        boolean pcConnected = snap.isEngineConnected();
        boolean hasLocalKey = snap.localModelConfigured;
        boolean preferPhoneDisplay = MobileRedesignViews.ROUTE_LOCAL_ONLY.equals(routeMode)
                || !pcConnected
                || (MobileRedesignViews.ROUTE_AUTO.equals(routeMode) && hasLocalKey);

        String displayTitle;
        String displayDotHex;
        String inputHint = snap.inputHintText;
        if (stealth) {
            displayTitle = snap.topPillText;
            displayDotHex = snap.topPillDotColorHex;
        } else if (preferPhoneDisplay) {
            if (hasLocalKey) {
                String localLabel = resolveLocalModelShortLabel();
                CapabilityEvidenceStore.ModelEvidence ev = CapabilityEvidenceStore.getPrimaryModelEvidence(this);
                if (ev.isKnownBroken()) {
                    displayTitle = localLabel + " · " + ev.badgeLabel() + " ▾";
                    displayDotHex = CapabilityEvidenceStore.CRED_INVALID_401.equals(ev.credentialState)
                            ? theme.redTextHex()
                            : ThemeManager.SEMANTIC_AMBER;
                    inputHint = "点上方更换助手或核对密钥…";
                } else {
                    boolean autoWithPc = MobileRedesignViews.ROUTE_AUTO.equals(routeMode) && pcConnected;
                    displayTitle = autoWithPc ? (localLabel + " · 可协同电脑 ▾") : (localLabel + " ▾");
                    displayDotHex = ThemeManager.SEMANTIC_GREEN;
                    inputHint = "跟 " + localLabel + " 聊聊…";
                }
            } else {
                displayTitle = "选助手 / 接入 AI ▾";
                displayDotHex = ThemeManager.SEMANTIC_AMBER;
                inputHint = INPUT_HINT_NEED_AI_OR_OFFLINE;
            }
        } else {
            ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(this);
            String hostChip = activeHost != null
                    ? ExoHostProfileStore.resolvePreferredAgentHostDisplayName(
                            activeHost.selectedAgentHostId,
                            activeHost.selectedAgentHostName,
                            cachedEngineHosts)
                    : "自动";
            if ("自动分派".equals(hostChip)) hostChip = "自动";
            String activeLabel=activeHost!=null && ExoHostProfileStore.listHosts(this).size()>1
                    ? activeHost.shortLabel()+" · " : "";
            displayTitle = activeLabel+"电脑 · " + hostChip + " ▾";
            displayDotHex = ThemeManager.SEMANTIC_GREEN;
            inputHint = formatDesktopRouteInputHint(hostChip);
        }

        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY));
        pillBg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.GRAY));
        pillBg.setCornerRadius(dp(99));
        btnConnPill.setBackground(pillBg);

        if (!displayDotHex.isEmpty()) {
            GradientDrawable dotBg = new GradientDrawable();
            dotBg.setShape(GradientDrawable.OVAL);
            dotBg.setColor(ThemeManager.parseColorSafe(displayDotHex, Color.GREEN));
            viewConnDot.setBackground(dotBg);
            viewConnDot.setVisibility(View.VISIBLE);
        } else {
            viewConnDot.setVisibility(View.GONE);
        }
        tvConnStatus.setText(displayTitle);
        tvConnStatus.setTextSize(13.2f);
        tvConnStatus.setTextColor(textPrimary);

        if (etInput != null && !UniversalVoiceEngine.isListening()) {
            etInput.setHint(inputHint);
        }
        updateEngineHostStripUi(snap);
        buildPlusSheet(snap);
        refreshRedesignChromeAndPages();
    }

    void probeDesktopConnectionStatusAsync() {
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
        scheduleOrCancelDisconnectNoticeTimer();
        new Thread(() -> {
            ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(app);
            final String expectedHostId = activeHost != null ? activeHost.hostId : "";

            // 1. 独立短超时探测 USB 有线回环（完全不受无 Wi-Fi 影响！）
            ExoRemoteClient.probeUsbDirectEndpoint(app, activeHost);

            boolean localOrLanOnline = false;
            boolean remoteOnline = false;
            ExoRemoteClient.EngineStatusResult engineSt = null;

            // 2. 若有已保存主机，优先调用配对验签级 Happy Eyeballs 并发探测（USB > LAN/REMOTE 并发，熔断 LAN 直走中转）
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
            final long observedGen = ExoConnectionResilienceEngine.global().currentGeneration();

            // 3. 若未连通且手机连着 Wi-Fi 或开着个人热点，且当前 Wi-Fi 未熔断 LAN，静默发 UDP 8956 广播自动发现并自连已配对主机！
            boolean lanCapableNow = WirelessAdbPairer.isWifiConnected(app)
                    || ExoRemoteClient.isMobileHotspotActive(app);
            boolean lanCircuitOpenNow = lanCapableNow && ExoConnectionResilienceEngine.global().getLanBreaker()
                    .isOpen(ExoConnectionResilienceEngine.resolveCurrentNetworkKey(app), System.currentTimeMillis());
            if (!localOrLanOnline && !remoteOnline && lanCapableNow && !lanCircuitOpenNow) {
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

            // 4. 兼容旧版 /api/workbench-v2 工作台探活（仅在局域网或 USB 回环可达时尝试，且严禁拿过期被动联系戳伪造在线）
            if (!localOrLanOnline && !remoteOnline && ConfigManager.isExoPaired(app)
                    && (lanCapableNow || ExoRemoteClient.isUsbDirectDetected())) {
                ExoRemoteClient.LiveConnectionProbe probe = ExoRemoteClient.probeLiveConnectionWithAutoHeal(app);
                boolean online = probe != null && "ONLINE".equals(probe.status);
                if (probe != null && probe.desktopName != null && !probe.desktopName.trim().isEmpty()) {
                    ConfigManager.saveDesktopName(app, probe.desktopName.trim());
                }
                if (probe != null && probe.hubUrl != null && !probe.hubUrl.trim().isEmpty() && !online) {
                    exoDiscoveredTargetUrl = probe.hubUrl.trim();
                }
                localOrLanOnline = online;
            }

            if (!localOrLanOnline && !remoteOnline && ExoStreamHub.isStreamConnected()) {
                String liveCh = ExoStreamHub.getActiveChannel();
                if (ExoHostProfileStore.CHANNEL_REMOTE.equals(liveCh)) {
                    remoteOnline = true;
                } else {
                    localOrLanOnline = true;
                }
            }
            if ((localOrLanOnline || remoteOnline) && !ExoStreamHub.isStreamConnected()) {
                ExoStreamHub.ensureSyncedWithHostState(app);
            }
            if (!localOrLanOnline && !remoteOnline) {
                ExoRemoteClient.clearUsbDirectCache();
                ExoRemoteClient.markEngineTemporarilyOfflineKeepEndpoint();
                if (activeHost != null && !activeHost.hostId.isEmpty()) {
                    ExoHostProfileStore.updateLastChannelStatus(
                            app, activeHost.hostId, ExoHostProfileStore.CHANNEL_OFFLINE, 0L);
                }
            }

            final boolean finalLocalOnline = localOrLanOnline;
            final boolean finalRemoteOnline = remoteOnline;
            final ExoRemoteClient.EngineStatusResult finalStatus = engineSt;

            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (observedGen != ExoConnectionResilienceEngine.global().currentGeneration()) return;
                ExoHostProfileStore.HostProfile cur = ExoHostProfileStore.getActiveHost(app);
                if (!expectedHostId.isEmpty() && (cur == null || !expectedHostId.equals(cur.hostId))) return;
                if (finalStatus != null && finalStatus.ok) {
                    applySuccessfulEngineStatusOnUiThread(finalStatus);
                } else {
                    if (!finalLocalOnline && !finalRemoteOnline) {
                        cachedEngineHosts = Collections.emptyList();
                        lastEngineStatusSuccessMs = 0L;
                    }
                    usbConnectedCached = finalLocalOnline && ExoRemoteClient.isUsbDirectDetected();
                    desktopConnectedCached = finalLocalOnline;
                    remoteEngineOnlineCached = finalRemoteOnline;
                    updateTopConnectionPill();
                    refreshDrawerData();
                }
                scheduleOrCancelDisconnectNoticeTimer();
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
    void maybeTriggerFirstAiConsultantGreeting() {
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
        final String modelTag = desktopReady ? "电脑协作" : "随身助理";
        // 严禁在未经用户显式确认的情况下后台发起可能计费的模型请求，直接使用零费用温和问候
        CommandCoordinator.appendConsultantGreetingToActiveSession(
                appCtx, FIRST_CONSULTANT_GREETING_FALLBACK, modelTag);
    }

    private void refreshPairConnectDialogIfNeeded(boolean fromOnResume) {
        pairConnectDialogController.refreshPairConnectDialogIfNeeded(fromOnResume);
    }

    private void showPairConnectDialog() {
        pairConnectDialogController.showPairConnectDialog();
    }

    static final class PlusSheetTileSpec {
        final String actionId;
        final String title;
        final MonoIcons.Icon icon;
        final int rowIndex;

        PlusSheetTileSpec(String actionId, String title, MonoIcons.Icon icon, int rowIndex) {
            this.actionId = actionId;
            this.title = title;
            this.icon = icon;
            this.rowIndex = rowIndex;
        }
    }

    /**
     * 手机永远是独立随身大脑 + 后台小屏跨 App 跑腿，电脑外骨骼是平权加分项：
     * 无论电脑是否在线，前四位永远固定保留手机独立大脑高频能力，电脑联动独立并列展示、绝不偷换本地入口。
     */
    static List<PlusSheetTileSpec> buildPlusSheetSpecs(
            boolean engineOnline,
            boolean hasSavedPc,
            boolean localModelConfigured
    ) {
        List<PlusSheetTileSpec> specs = new ArrayList<>(6);
        specs.add(new PlusSheetTileSpec("camera_local", "拍照识图", MonoIcons.Icon.CAMERA, 0));
        specs.add(new PlusSheetTileSpec("gallery_local", "从相册选图", MonoIcons.Icon.IMAGE, 0));
        specs.add(new PlusSheetTileSpec("bg_small_screen", "后台小窗办事", MonoIcons.Icon.PHONE, 0));
        specs.add(new PlusSheetTileSpec("memo_local", "记条备忘", MonoIcons.Icon.BOOKMARK, 0));
        specs.add(new PlusSheetTileSpec("send_to_pc", "传图/文件给电脑", MonoIcons.Icon.FILE, 1));
        specs.add(new PlusSheetTileSpec("remote_pc_session", "遥控电脑会话", MonoIcons.Icon.MONITOR, 1));
        return specs;
    }

    private void buildPlusSheet() {
        buildPlusSheet(captureCurrentConnectionSnapshot());
    }

    private void buildPlusSheet(ConnectionStateEngine.Snapshot snapInput) {
        if (plusSheet == null || theme == null) return;
        final ConnectionStateEngine.Snapshot snap = snapInput != null ? snapInput : captureCurrentConnectionSnapshot();
        final boolean engineOnline = snap.isEngineConnected();
        final boolean hasSavedPc = ExoHostProfileStore.hasAnyConfiguredHost(this);
        final boolean localModelConfigured = snap.localModelConfigured;
        String plusSig = (theme.isDark ? "D|" : "L|") + theme.surface + "|" + theme.accent
                + "|" + engineOnline + "|" + hasSavedPc + "|" + localModelConfigured;
        if (!plusSheetOpen && plusSheet.getChildCount() > 0 && plusSig.equals(lastPlusSheetSignature)) {
            return;
        }
        if (plusSig.equals(lastPlusSheetSignature) && plusSheet.getChildCount() > 0) {
            return;
        }
        lastPlusSheetSignature = plusSig;
        plusSheet.removeAllViews();
        plusSheet.setOrientation(LinearLayout.VERTICAL);

        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int accentSoft = ThemeManager.parseColorSafe(theme.accentSoftHex(), surfaceColor);
        int accentText = ThemeManager.parseColorSafe(theme.accentTextHex(), Color.BLACK);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        List<PlusSheetTileSpec> specs = buildPlusSheetSpecs(engineOnline, hasSavedPc, localModelConfigured);

        LinearLayout localRow = new LinearLayout(this);
        localRow.setOrientation(LinearLayout.HORIZONTAL);
        localRow.setBaselineAligned(false);

        LinearLayout pcRow = new LinearLayout(this);
        pcRow.setOrientation(LinearLayout.HORIZONTAL);
        pcRow.setBaselineAligned(false);
        LinearLayout.LayoutParams pcRowLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        pcRowLp.topMargin = dp(8);
        pcRow.setLayoutParams(pcRowLp);

        List<PlusSheetTileSpec> row0 = new ArrayList<>();
        List<PlusSheetTileSpec> row1 = new ArrayList<>();
        for (PlusSheetTileSpec sp : specs) {
            if (sp.rowIndex == 0) row0.add(sp);
            else row1.add(sp);
        }

        for (int i = 0; i < row0.size(); i++) {
            final PlusSheetTileSpec spec = row0.get(i);
            LinearLayout tile = buildPlusSheetTileView(
                    spec, surfaceColor, borderColor, textPrimary, i + 1 < row0.size(), false);
            tile.setOnClickListener(v -> {
                setPlusSheetOpen(false);
                handlePlusSheetTileClick(spec.actionId, snap);
            });
            localRow.addView(tile);
        }

        for (int i = 0; i < row1.size(); i++) {
            final PlusSheetTileSpec spec = row1.get(i);
            int bgCol = engineOnline ? accentSoft : surfaceColor;
            int fgCol = engineOnline ? accentText : textPrimary;
            LinearLayout tile = buildPlusSheetTileView(
                    spec, bgCol, borderColor, fgCol, i + 1 < row1.size(), true);
            tile.setOnClickListener(v -> {
                setPlusSheetOpen(false);
                handlePlusSheetTileClick(spec.actionId, snap);
            });
            pcRow.addView(tile);
        }

        plusSheet.addView(localRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        plusSheet.addView(pcRow);

        // 方案 E+ 极简补充行：仅保留 1 行 2 枚等宽胶囊（零横滑、零杂烩）
        LinearLayout extraRow = new LinearLayout(this);
        extraRow.setOrientation(LinearLayout.HORIZONTAL);
        extraRow.setBaselineAligned(false);
        LinearLayout.LayoutParams extraLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        extraLp.topMargin = dp(8);
        extraRow.setLayoutParams(extraLp);

        LinearLayout docTile = buildPlusSheetTileView(
                new PlusSheetTileSpec("local_doc", "发手机文件", MonoIcons.Icon.DOC, 2),
                surfaceColor, borderColor, textPrimary, true, true);
        docTile.setOnClickListener(v -> {
            setPlusSheetOpen(false);
            Intent pickDoc = new Intent(Intent.ACTION_GET_CONTENT);
            pickDoc.setType("*/*");
            pickDoc.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                    "application/pdf", "text/plain", "text/markdown", "text/csv", "application/json"
            });
            pickDoc.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(pickDoc, "选择手机上的 PDF 或文档"), REQ_PICK_LOCAL_DOC);
        });
        extraRow.addView(docTile);

        LinearLayout quickTile = buildPlusSheetTileView(
                new PlusSheetTileSpec("quick_scenes", "一键快捷语", MonoIcons.Icon.SPARK, 2),
                accentSoft, borderColor, accentText, false, true);
        quickTile.setOnClickListener(v -> {
            setPlusSheetOpen(false);
            toggleCollapsibleQuickScenesStrip();
        });
        extraRow.addView(quickTile);

        plusSheet.addView(extraRow);
    }

    private LinearLayout buildPlusSheetTileView(
            PlusSheetTileSpec spec,
            int fillColor,
            int borderColor,
            int fgColor,
            boolean addEndGap,
            boolean horizontalCompact
    ) {
        LinearLayout tile = new LinearLayout(this);
        tile.setOrientation(horizontalCompact ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
        tile.setBaselineAligned(false);
        tile.setGravity(Gravity.CENTER);
        tile.setPadding(dp(horizontalCompact ? 8 : 4), dp(horizontalCompact ? 9 : 10),
                dp(horizontalCompact ? 8 : 4), dp(horizontalCompact ? 9 : 10));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(fillColor);
        bg.setStroke(Math.max(1, dp(1) / 2), borderColor);
        bg.setCornerRadius(dp(12));
        tile.setBackground(bg);

        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.MATCH_PARENT, 1f);
        if (addEndGap) tlp.setMarginEnd(dp(8));
        tile.setLayoutParams(tlp);

        ImageView iv = new ImageView(this);
        iv.setImageDrawable(MonoIcons.create(this, spec.icon, horizontalCompact ? 16 : 18, fgColor));
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        if (horizontalCompact) {
            ivLp.setMarginEnd(dp(6));
        } else {
            ivLp.gravity = Gravity.CENTER_HORIZONTAL;
        }
        tile.addView(iv, ivLp);

        TextView tv = new TextView(this);
        tv.setText(spec.title);
        tv.setTextColor(fgColor);
        tv.setTextSize(horizontalCompact ? 12f : 11.2f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        if (!horizontalCompact) {
            tv.setPadding(0, dp(6), 0, 0);
        }
        tv.setSingleLine(true);
        tv.setEllipsize(TextUtils.TruncateAt.END);
        tile.addView(tv, new LinearLayout.LayoutParams(
                horizontalCompact ? LinearLayout.LayoutParams.WRAP_CONTENT : LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        tile.setEnabled(true);
        tile.setClickable(true);
        return tile;
    }

    private void handlePlusSheetTileClick(String actionId, ConnectionStateEngine.Snapshot snap) {
        if ("camera_local".equals(actionId)) {
            boolean hasAiVision = snap != null && (snap.localModelConfigured || snap.isEngineConnected());
            launchUnifiedCameraEntry(!hasAiVision);
        } else if ("gallery_local".equals(actionId)) {
            pendingSandboxUploadAfterPick = false;
            Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
            pick.setType("image/*");
            pick.addCategory(Intent.CATEGORY_OPENABLE);
            startActivityForResult(Intent.createChooser(pick, "选择图片"), REQ_PICK_IMAGE);
        } else if ("bg_small_screen".equals(actionId)) {
            showBgSmallScreenQuickDialog(snap);
        } else if ("memo_local".equals(actionId)) {
            showQuickTempMemoDialog();
        } else if ("send_to_pc".equals(actionId)) {
            showSendToPcQuickDialog(snap);
        } else if ("remote_pc_session".equals(actionId)) {
            showRemotePcSessionQuickDialog(snap);
        }
    }

    private void showBgSmallScreenQuickDialog(ConnectionStateEngine.Snapshot snap) {
        boolean bgReady = snap != null && snap.bgDisplayReady;
        if (!bgReady) {
            showWirelessPairingStepWizard();
            return;
        }
        CharSequence[] items = {
                "让后台小窗帮我跨 App 办事（填入对话指令）",
                "查看后台小窗状态与设置"
        };
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("后台小窗办事")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        openLocalAssistantChat(null);
                        if (etInput != null) {
                            etInput.setText("帮我在后台小窗打开");
                            etInput.setSelection(etInput.getText().length());
                            etInput.requestFocus();
                        }
                        toast("说出要打开的软件和要办的事，我直接在后台小窗替你跑腿");
                    } else {
                        showBgDisplayRunningStatusDialog();
                    }
                })
                .setNegativeButton("取消", null));
    }

    private void showSendToPcQuickDialog(ConnectionStateEngine.Snapshot snap) {
        boolean engineOnline = snap != null && snap.isEngineConnected();
        boolean hasSavedPc = ExoHostProfileStore.hasAnyConfiguredHost(this);
        if (!engineOnline && !hasSavedPc) {
            showPairConnectDialog();
            return;
        }
        CharSequence[] items = {
                "拍照直接传给电脑",
                "从相册选图传给电脑",
                "选择手机文件传给电脑",
                "查看电脑文件（含本地缓存）"
        };
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("传图/文件给电脑")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        if (!engineOnline) {
                            toast("当前未连上电脑，请先检查电脑连接");
                            showPairConnectDialog();
                            return;
                        }
                        launchCameraCapture(CAMERA_MODE_EXO);
                    } else if (which == 1) {
                        if (!engineOnline) {
                            toast("当前未连上电脑，请先检查电脑连接");
                            showPairConnectDialog();
                            return;
                        }
                        pendingSandboxUploadAfterPick = true;
                        Intent pick = new Intent(Intent.ACTION_GET_CONTENT);
                        pick.setType("image/*");
                        pick.addCategory(Intent.CATEGORY_OPENABLE);
                        startActivityForResult(Intent.createChooser(pick, "选择要传给电脑的图片"), REQ_PICK_IMAGE);
                    } else if (which == 2) {
                        if (!engineOnline) {
                            toast("当前未连上电脑，请先检查电脑连接");
                            showPairConnectDialog();
                            return;
                        }
                        Intent pickFile = new Intent(Intent.ACTION_GET_CONTENT);
                        pickFile.setType("*/*");
                        pickFile.addCategory(Intent.CATEGORY_OPENABLE);
                        startActivityForResult(Intent.createChooser(pickFile, "选择要发送给电脑的文件"), REQ_PICK_FILE);
                    } else {
                        showDesktopFilesBrowserDialog();
                    }
                })
                .setNegativeButton("取消", null));
    }

    private void showRemotePcSessionQuickDialog(ConnectionStateEngine.Snapshot snap) {
        boolean engineOnline = snap != null && snap.isEngineConnected();
        boolean hasSavedPc = ExoHostProfileStore.hasAnyConfiguredHost(this);
        if (!engineOnline && !hasSavedPc) {
            showPairConnectDialog();
            return;
        }
        CharSequence[] items = {
                "切换电脑对话",
                "暂停或撤回电脑任务",
                "切换或配对电脑"
        };
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("遥控电脑会话")
                .setItems(items, (d, which) -> {
                    if (which == 0) {
                        activeRoomsSegment = MobileRedesignViews.ROOMS_SEG_DIRECT;
                        if (QuickSpaceSwitcherSheet.FILTER_LOCAL.equals(activeMessagesFilter)
                                || QuickSpaceSwitcherSheet.FILTER_ROOMS.equals(activeMessagesFilter)) {
                            activeMessagesFilter = QuickSpaceSwitcherSheet.FILTER_ALL;
                        }
                        switchMainNavTab(MobileRedesignViews.TAB_ROOMS);
                    } else if (which == 1) {
                        if (!engineOnline) {
                            toast("当前未连上电脑，先检查电脑连接");
                            showPairConnectDialog();
                            return;
                        }
                        showDesktopQuickControlDialog();
                    } else {
                        showPairConnectDialog();
                    }
                })
                .setNegativeButton("取消", null));
    }

    /**
     * 电脑图纸 / PDF 加密直取浏览器（纯 4G / 局域网通用）：
     * - 经 exo-e2ee-v1 只读拉取电脑端 ChemSmith 反应图、PDF 与工作区文档；
     * - 图片直接内置高清预览并支持用系统相册打开；PDF 经原生 FileProvider 直接调起系统 PDF 阅读器打开；
     * - 底部保留「传手机文件给电脑」入口，不丢原有双向能力。
     */
    private void showDesktopFilesBrowserDialog() {
        desktopFilesBrowserDialog.show();
    }

    void openDesktopFilesPushedTab() {
        desktopFilesBrowserDialog.showPushedPreviews();
    }

    private void showPhotoNeedPcPromptCard() {
        desktopFilesBrowserDialog.showPhotoNeedPcPromptCard();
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

    private boolean hasComposerDraftContent() {
        String text = etInput != null ? etInput.getText().toString().trim() : "";
        return !text.isEmpty()
                || (pendingImageJpegB64 != null && !pendingImageJpegB64.isEmpty())
                || !pendingAttachmentDrafts.isEmpty();
    }

    private void updateVoiceSendButtonUi() {
        if (btnVoiceSend == null || ivVoiceSendIcon == null || tvVoiceSendLabel == null || theme == null) return;
        boolean hasContent = hasComposerDraftContent();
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
        boolean hasContent = hasComposerDraftContent();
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
        boolean hasContent = hasComposerDraftContent();
        if (hasContent && !UniversalVoiceEngine.isListening()) {
            submitInputFromWorkbench();
        } else {
            handleVoiceButtonClick();
        }
    }

    void showQuickTempMemoDialog() {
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
            String ocrNotice = "";
            File tempCopy = null;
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
                String safeExt = name.contains(".") ? name.substring(name.lastIndexOf('.')) : ".txt";
                if (!safeExt.matches("\\.[A-Za-z0-9]{1,10}")) safeExt = ".txt";
                tempCopy = File.createTempFile("sm_doc_", safeExt, getCacheDir());
                try (java.io.InputStream is = getContentResolver().openInputStream(uri);
                     java.io.FileOutputStream fos = new java.io.FileOutputStream(tempCopy)) {
                    if (is != null) {
                        byte[] buf = new byte[8192];
                        long total = 0L;
                        int n;
                        while ((n = is.read(buf)) > 0 && total < LocalUtilityToolPack.MAX_PDF_FILE_BYTES) {
                            fos.write(buf, 0, n);
                            total += n;
                        }
                    }
                }
                LocalUtilityToolPack.DocumentReadResult docRes =
                        LocalUtilityToolPack.readLocalDocument(getApplicationContext(), tempCopy, 4000);
                if (docRes != null && docRes.ok && !docRes.excerpt.isEmpty()) {
                    previewText = docRes.excerpt;
                    if (docRes.reviewRequired && !docRes.ocrWarning.isEmpty()) {
                        ocrNotice = docRes.ocrWarning;
                    }
                }
            } catch (Throwable ignored) {
            } finally {
                if (tempCopy != null) {
                    try { tempCopy.delete(); } catch (Throwable ignored) {}
                }
            }
            final String finalName = name;
            final String finalOcrNotice = ocrNotice;
            final String finalPreview = previewText;
            final String combinedFull = finalOcrNotice.isEmpty()
                    ? (!finalPreview.isEmpty() ? finalPreview : ("文件：" + finalName))
                    : ("【扫描件识字核对提醒】" + finalOcrNotice + "\n\n" + finalPreview);
            final String shortPreview = !finalOcrNotice.isEmpty()
                    ? (finalOcrNotice + "\n" + (finalPreview.length() > 100 ? finalPreview.substring(0, 100) + "..." : finalPreview))
                    : (!finalPreview.isEmpty()
                            ? (finalPreview.length() > 140 ? finalPreview.substring(0, 140) + "..." : finalPreview)
                            : ("文件名：" + finalName));
            runOnUiThread(() -> renderShareIntakeCard(
                    "已选择文件：" + finalName,
                    shortPreview,
                    combinedFull,
                    null));
        }).start();
    }

    // ==================== 左滑抽屉与华为平板常驻左栏 ====================

    private void buildDrawerContent() {
        mainDrawerController.buildDrawerContent();
        installAsyncDrawerSearchInterceptor();
    }

    /** 接管抽屉搜索框，将全盘扫描聊天文件移入 AppExecutors.runIo(...) 防抖后台执行，彻底消除主线程卡顿。 */
    private void installAsyncDrawerSearchInterceptor() {
        if (etDrawerSearch == null || !(etDrawerSearch.getParent() instanceof ViewGroup)) return;
        ViewGroup parent = (ViewGroup) etDrawerSearch.getParent();
        int idx = parent.indexOfChild(etDrawerSearch);
        if (idx < 0) return;
        ViewGroup.LayoutParams lp = etDrawerSearch.getLayoutParams();
        EditText asyncEdit = new EditText(this);
        asyncEdit.setText(drawerSearchQuery);
        asyncEdit.setHint(etDrawerSearch.getHint());
        asyncEdit.setTextColor(etDrawerSearch.getCurrentTextColor());
        asyncEdit.setHintTextColor(etDrawerSearch.getCurrentHintTextColor());
        asyncEdit.setTextSize(TypedValue.COMPLEX_UNIT_PX, etDrawerSearch.getTextSize());
        asyncEdit.setSingleLine(true);
        asyncEdit.setBackground(null);
        asyncEdit.setPadding(
                etDrawerSearch.getPaddingLeft(),
                etDrawerSearch.getPaddingTop(),
                etDrawerSearch.getPaddingRight(),
                etDrawerSearch.getPaddingBottom());
        asyncEdit.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                drawerSearchQuery = s != null ? s.toString().trim() : "";
                scheduleAsyncDrawerSearch();
            }
        });
        parent.removeViewAt(idx);
        parent.addView(asyncEdit, idx, lp);
        etDrawerSearch = asyncEdit;
    }

    private void scheduleAsyncDrawerSearch() {
        compactProgressHandler.removeCallbacks(drawerSearchDebounceRunnable);
        if (drawerSearchQuery == null || drawerSearchQuery.trim().isEmpty()) {
            drawerSearchGen.incrementAndGet();
            mainDrawerController.refreshDrawerData();
            return;
        }
        compactProgressHandler.postDelayed(drawerSearchDebounceRunnable, 160L);
    }

    private void runDrawerSearchAsyncNow() {
        if (isFinishing() || isDestroyed()) return;
        final String rawQuery = drawerSearchQuery != null ? drawerSearchQuery.trim() : "";
        if (rawQuery.isEmpty()) {
            mainDrawerController.refreshDrawerData();
            return;
        }
        final String q = rawQuery.toLowerCase(Locale.ROOT);
        final int gen = drawerSearchGen.incrementAndGet();
        final Context appCtx = getApplicationContext();
        final List<HarnessV2Contracts.UnifiedSessionItem> allUnified = buildUnifiedSessionItemsSnapshot();
        final List<DualMemoryVault.MemoryCard> allMemCards = getEffectiveMemoryCardsSnapshot();

        AppExecutors.runIo(() -> {
            List<HarnessV2Contracts.UnifiedSessionItem> matchedSessions =
                    UnifiedSessionDrawerController.filterSessionsByQuery(appCtx, allUnified, q);
            List<FeatureActionCatalog.ActionEntry> matchedActions =
                    FeatureActionCatalog.searchForDrawer(q, 4);
            JSONArray pocketArr = DualMemoryVault.loadPocketItems(appCtx, false);
            List<JSONObject> matchedPockets = new ArrayList<>();
            int activePocketCount = 0;
            for (int i = 0; i < pocketArr.length(); i++) {
                JSONObject item = pocketArr.optJSONObject(i);
                if (item == null) continue;
                String st = item.optString("status", "active");
                if ("expired".equals(st)) continue;
                if ("active".equals(st)) activePocketCount++;
                String topic = item.optString("topic", "").trim();
                String note = item.optString("note", "").trim();
                if ((topic + " " + note).toLowerCase(Locale.ROOT).contains(q) && matchedPockets.size() < 6) {
                    matchedPockets.add(item);
                }
            }
            List<DualMemoryVault.MemoryCard> matchedMemories = new ArrayList<>();
            for (DualMemoryVault.MemoryCard card : allMemCards) {
                if (card == null) continue;
                if ((card.text + " " + card.category).toLowerCase(Locale.ROOT).contains(q)) {
                    matchedMemories.add(card);
                    if (matchedMemories.size() >= 6) break;
                }
            }
            final int finalActivePocketCount = activePocketCount;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || gen != drawerSearchGen.get()) return;
                renderAsyncDrawerSearchResultsOnUi(
                        rawQuery, matchedSessions, matchedActions, matchedPockets, finalActivePocketCount, matchedMemories);
            });
        });
    }

    private void renderAsyncDrawerSearchResultsOnUi(
            String rawQuery,
            List<HarnessV2Contracts.UnifiedSessionItem> visibleUnified,
            List<FeatureActionCatalog.ActionEntry> matchedActions,
            List<JSONObject> matchedPockets,
            int activePocketCount,
            List<DualMemoryVault.MemoryCard> matchedMemories
    ) {
        if (drawerTempList == null || drawerMemList == null || drawerHistoryList == null || theme == null) return;
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int borderStrong = ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        if (unifiedDrawerSessionHost != null) {
            unifiedDrawerSessionHost.setVisibility(View.VISIBLE);
            renderCrossHostDrawerSectionInMainDrawer(rawQuery, visibleUnified);
        }

        drawerHistoryList.removeAllViews();
        if (visibleUnified.isEmpty()) {
            drawerHistoryList.setVisibility(View.VISIBLE);
            TextView tvAskAi = new TextView(this);
            tvAskAi.setText("没翻到？点这里让助理帮你找「" + rawQuery + "」");
            tvAskAi.setTextColor(textPrimary);
            tvAskAi.setTextSize(12.5f);
            tvAskAi.setPadding(dp(8), dp(6), dp(8), dp(6));
            tvAskAi.setOnClickListener(v -> {
                closeMobileDrawer();
                CommandCoordinator.dispatchAsync(this, "帮我从记忆和历史记录里找一下关于：" + rawQuery, false);
            });
            drawerHistoryList.addView(tvAskAi);
        } else {
            drawerHistoryList.setVisibility(View.GONE);
        }

        if (drawerActionSearchSection != null && drawerActionSearchList != null) {
            drawerActionSearchList.removeAllViews();
            if (matchedActions.isEmpty()) {
                drawerActionSearchSection.setVisibility(View.GONE);
            } else {
                drawerActionSearchSection.setVisibility(View.VISIBLE);
                for (final FeatureActionCatalog.ActionEntry act : matchedActions) {
                    LinearLayout row = new LinearLayout(this);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setBaselineAligned(false);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(dp(11), dp(9), dp(11), dp(9));
                    GradientDrawable rbg = new GradientDrawable();
                    rbg.setColor(bgColor);
                    rbg.setStroke(Math.max(1, dp(1) / 2), borderStrong);
                    rbg.setCornerRadius(dp(12));
                    row.setBackground(rbg);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = dp(6);
                    row.setLayoutParams(rlp);

                    LinearLayout col = new LinearLayout(this);
                    col.setOrientation(LinearLayout.VERTICAL);
                    col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    TextView tvT = new TextView(this);
                    tvT.setText(act.title);
                    tvT.setTextColor(textPrimary);
                    tvT.setTextSize(13f);
                    tvT.setTypeface(null, Typeface.BOLD);
                    col.addView(tvT);

                    TextView tvS = new TextView(this);
                    tvS.setText(act.subtitle);
                    tvS.setTextColor(textSub);
                    tvS.setTextSize(11f);
                    tvS.setSingleLine(true);
                    tvS.setEllipsize(TextUtils.TruncateAt.END);
                    col.addView(tvS);
                    row.addView(col);

                    ImageView ivGo = new ImageView(this);
                    ivGo.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CHEVRON_RIGHT, 13, textMuted));
                    row.addView(ivGo, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                    row.setOnClickListener(v -> {
                        closeMobileDrawer();
                        executeFeatureActionById(act.id);
                    });
                    drawerActionSearchList.addView(row);
                }
            }
        }

        drawerTempList.removeAllViews();
        for (JSONObject item : matchedPockets) {
            String st = item.optString("status", "active");
            String topic = item.optString("topic", "").trim();
            String note = item.optString("note", "").trim();
            String idStr = item.optString("id", "");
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
            if (done) tvMain.setPaintFlags(tvMain.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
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
            drawerTempCount.setText(activePocketCount > 0 ? (activePocketCount + " 项待办") : "暂无");
        }
        if (matchedPockets.isEmpty()) {
            TextView tvEmpty = new TextView(this);
            tvEmpty.setText("没有找到匹配的暂存");
            tvEmpty.setTextColor(textMuted);
            tvEmpty.setTextSize(12f);
            tvEmpty.setPadding(dp(4), dp(4), dp(4), dp(4));
            drawerTempList.addView(tvEmpty);
        }

        drawerMemList.removeAllViews();
        if (drawerMemSyncLabel != null) {
            drawerMemSyncLabel.setText(memorySyncedWithDesktop ? "与电脑同步" : "本机保存");
        }
        for (DualMemoryVault.MemoryCard card : matchedMemories) {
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
            tvText.setMaxLines(3);
            tvText.setEllipsize(TextUtils.TruncateAt.END);
            if (card.stale) tvText.setPaintFlags(tvText.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
            mc.addView(tvText);

            LinearLayout foot = new LinearLayout(this);
            foot.setOrientation(LinearLayout.HORIZONTAL);
            foot.setBaselineAligned(false);
            foot.setGravity(Gravity.CENTER_VERTICAL);
            foot.setPadding(0, dp(4), 0, 0);
            TextView tvCat = new TextView(this);
            String catLabel = DualMemoryVault.localizeCategoryLabel(card.category, "", "个人习惯");
            tvCat.setText(card.stale ? (catLabel + " · 已过时") : catLabel);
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
        if (matchedMemories.isEmpty()) {
            TextView tvEmpty = new TextView(this);
            tvEmpty.setText("没有找到匹配的记忆");
            tvEmpty.setTextColor(textMuted);
            tvEmpty.setTextSize(12f);
            tvEmpty.setPadding(dp(4), dp(4), dp(4), dp(4));
            drawerMemList.addView(tvEmpty);
        }
    }

    List<DualMemoryVault.MemoryCard> getEffectiveMemoryCardsSnapshot() {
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

    private boolean canSyncDesktopMemoryNow() {
        if (AutoStealthGuard.isLevel1ManualStealthActive(this)) {
            return false;
        }
        return ExoRemoteClient.canSyncDesktopMemory(this)
                || usbConnectedCached
                || desktopConnectedCached
                || remoteEngineOnlineCached;
    }

    void syncRemoteMemoryCardsAsync() {
        if (!canSyncDesktopMemoryNow()) {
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

    void confirmAndMarkMemoryCardStale(DualMemoryVault.MemoryCard card, boolean stale) {
        confirmAndMarkMemoryCardStale(card, stale, null);
    }

    void confirmAndMarkMemoryCardStale(DualMemoryVault.MemoryCard card, boolean stale, Runnable onCommitted) {
        if (card == null) return;
        if (stale && isCanonMemoryCard(card)) {
            showThemedDialog(createThemedDialogBuilder()
                    .setTitle("确认标为过时")
                    .setMessage("这条属于电脑核心原则记忆，标为过时后电脑端的我的记忆也会同步归档。确认继续吗？")
                    .setNegativeButton("取消", null)
                    .setPositiveButton("确认标过时", (d, w) -> {
                        markMemoryCardStaleAndSync(card, true, true);
                        if (onCommitted != null) onCommitted.run();
                    }));
            return;
        }
        markMemoryCardStaleAndSync(card, stale, false);
        if (onCommitted != null) onCommitted.run();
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
        toast(stale ? "已标为过时，之后不再沿用" : "已恢复该条记忆");
        if (card.isDesktopCortexCard() && canSyncDesktopMemoryNow()) {
            final String remotePath = card.remotePath;
            final String cardId = card.id;
            final String cardText = card.text;
            final boolean sendConfirmed = confirmed;
            AppExecutors.runIo(() -> ExoRemoteClient.syncMemoryCardMarkStale(
                    getApplicationContext(), remotePath, cardId, cardText, stale, sendConfirmed));
        }
    }

    private void renderCrossHostDrawerSectionInMainDrawer(
            String searchQuery,
            List<HarnessV2Contracts.UnifiedSessionItem> asyncSearchSubset
    ) {
        if (unifiedDrawerSessionHost == null || theme == null) return;
        List<RecentSpacesStore.SpaceEntry> allEntries = buildUnifiedMessagesEntriesSnapshot();
        List<RecentSpacesStore.SpaceEntry> targetEntries = allEntries;
        if (asyncSearchSubset != null && searchQuery != null && !searchQuery.trim().isEmpty()) {
            java.util.HashSet<String> matchedIds = new java.util.HashSet<>();
            for (HarnessV2Contracts.UnifiedSessionItem item : asyncSearchSubset) {
                if (item != null && !item.id.isEmpty()) matchedIds.add(item.id);
            }
            List<RecentSpacesStore.SpaceEntry> filtered = new ArrayList<>();
            for (RecentSpacesStore.SpaceEntry e : allEntries) {
                if (e == null) continue;
                boolean hit = matchedIds.contains(e.sessionId)
                        || matchedIds.contains(e.workspaceDir)
                        || matchedIds.contains(e.spaceId)
                        || QuickSpaceSwitcherSheet.matchesQuery(e, searchQuery);
                if (hit) filtered.add(e);
            }
            targetEntries = filtered;
        }
        String currentSpaceId = "";
        if (activeStageMode == StageMode.LOCAL_CHAT) {
            HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(this);
            if (meta != null) currentSpaceId = RecentSpacesStore.localSpaceId(meta.id);
        } else if (activeStageMode == StageMode.REMOTE_CHAT && activeEmbeddedRemotePane != null) {
            currentSpaceId = activeEmbeddedRemotePane.getCurrentSpaceId();
        } else if (activeStageMode == StageMode.ROOM_CHAT && activeProjectRoomDialog != null) {
            currentSpaceId = activeProjectRoomDialog.getCurrentSpaceId();
        }
        UnifiedHarnessShellController.renderCrossHostEmbeddedSection(
                unifiedDrawerSessionHost,
                targetEntries,
                (searchQuery != null && !searchQuery.trim().isEmpty())
                        ? UnifiedHarnessShellController.CrossHostDrawerFilter.ALL
                        : activeCrossHostDrawerFilter,
                searchQuery != null ? searchQuery : "",
                currentSpaceId,
                theme,
                new UnifiedHarnessShellController.GlobalSessionDrawerCallbacks() {
                    @Override
                    public void onSelectSpace(RecentSpacesStore.SpaceEntry entry) {
                        closeMobileDrawer();
                        openSpaceEntryInSingleCanvas(entry);
                    }

                    @Override
                    public void onLongClickSpace(RecentSpacesStore.SpaceEntry entry) {
                        closeMobileDrawer();
                        showSpaceLongPressMenuDialog(entry);
                    }

                    @Override
                    public void onFilterChanged(UnifiedHarnessShellController.CrossHostDrawerFilter filter) {
                        if (filter != null) {
                            activeCrossHostDrawerFilter = filter;
                        }
                    }
                });
    }

    void refreshDrawerData() {
        if (!mobileDrawerOpen && !isDualPaneActive()) {
            drawerDataDirty = true;
            return;
        }
        drawerDataDirty = false;
        if (drawerSearchQuery != null && !drawerSearchQuery.trim().isEmpty()) {
            scheduleAsyncDrawerSearch();
            return;
        }
        mainDrawerController.refreshDrawerData();
        renderCrossHostDrawerSectionInMainDrawer("", null);
    }

    void hideSoftKeyboardForDrawer() {
        try {
            android.view.inputmethod.InputMethodManager imm =
                    (android.view.inputmethod.InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            View focus = getCurrentFocus();
            if (focus == null && rootContainer != null) focus = rootContainer;
            if (imm != null && focus != null && focus.getWindowToken() != null) {
                imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
            }
        } catch (Throwable ignored) {}
    }

    private void onSoftKeyboardShownForActiveChat() {
        if (isFinishing() || isDestroyed()) return;
        if (activeStageMode == StageMode.LOCAL_CHAT) {
            if (scrollView != null && (!userScrolledUp || (etInput != null && etInput.hasFocus()))) {
                scrollView.post(() -> {
                    if (scrollView != null && activeStageMode == StageMode.LOCAL_CHAT) {
                        scrollView.fullScroll(View.FOCUS_DOWN);
                    }
                });
            }
        } else if (activeStageMode == StageMode.REMOTE_CHAT && activeEmbeddedRemotePane != null) {
            activeEmbeddedRemotePane.onKeyboardShown();
        } else if (activeStageMode == StageMode.ROOM_CHAT && activeProjectRoomDialog != null) {
            activeProjectRoomDialog.onKeyboardShown();
        }
    }

    boolean canOpenMobileDrawerInCurrentStage() {
        return shouldAllowMobileDrawerInStage(activeStageMode, isDualPaneActive());
    }

    StageMode currentStageModeBridge() {
        return activeStageMode;
    }

    MobileRedesignViews.UiStateSnapshot buildRedesignStateSnapshotBridge() {
        return buildRedesignStateSnapshot();
    }

    void closeMobileDrawerQuietlyForRightDrawer() {
        mobileDrawerOpen = false;
        syncDrawerOpenToHarnessShell(false);
        if (mobileDrawerHost != null) {
            mobileDrawerHost.animate().cancel();
            mobileDrawerHost.setVisibility(View.GONE);
        }
    }

    void closeMobileRightDrawerQuietlyForLeftDrawer() {
        mobileRightDrawerOpen = false;
        if (mobileRightDrawerHost != null) {
            mobileRightDrawerHost.animate().cancel();
            mobileRightDrawerHost.setVisibility(View.GONE);
        }
    }

    void openMobileRightDrawer() {
        rightDrawerController.openRightDrawer();
    }

    void closeMobileRightDrawer() {
        rightDrawerController.closeRightDrawer();
    }

    void toggleMobileRightDrawer() {
        rightDrawerController.toggleRightDrawer();
    }

    void openNotificationAndTasksDialogBridge() {
        showNotificationHubAndSchedulerDialog();
    }

    void openDesktopReportsBridge() {
        startActivity(new Intent(this, DesktopReportActivity.class));
    }

    void openTurnReplyInboxBridge() {
        startActivity(TurnReplyAlerts.open(this, ""));
    }

    void openPocketFromRightDrawerBridge() {
        showPocketManagerDialog();
    }

    void openMemoryFromRightDrawerBridge() {
        showMemoryManagerDialog();
    }

    void openBgDisplayFromRightDrawerBridge() {
        showWirelessPairingStepWizard();
    }

    void toggleFloatingCapsuleFromRightDrawerBridge() {
        toggleFloatingCapsuleFromUi();
    }

    void openOcrFromRightDrawerBridge() {
        launchUnifiedCameraEntry(true);
    }

    void openPrivacyFromRightDrawerBridge() {
        showPrivacyAndStealthDialog();
    }

    void openQuickScenesFromRightDrawerBridge() {
        showQuickScenesDialog();
    }

    void openPairConnectFromRightDrawerBridge() {
        showPairConnectDialog();
    }

    void openHostSwitcherFromRightDrawerBridge() {
        showAgentHostSwitcherDialog();
    }

    void openDesktopControlFromRightDrawerBridge() {
        if (captureCurrentConnectionSnapshot().isEngineConnected()) {
            showDesktopQuickControlDialog();
        } else {
            toast("当前暂未连上电脑，请先连接电脑");
            showPairConnectDialog();
        }
    }

    void triggerActiveSessionRefreshBridge() {
        if (activeStageMode == StageMode.REMOTE_CHAT && activeEmbeddedRemotePane != null) {
            activeEmbeddedRemotePane.triggerRefreshFromRightDrawer();
        } else if (activeStageMode == StageMode.ROOM_CHAT && activeProjectRoomDialog != null) {
            activeProjectRoomDialog.triggerRefreshFromRightDrawer();
        }
    }

    void triggerActiveSessionNewBridge() {
        if (activeStageMode == StageMode.REMOTE_CHAT && activeEmbeddedRemotePane != null) {
            activeEmbeddedRemotePane.triggerNewDesktopSessionFromRightDrawer();
        } else {
            createAndSwitchNewSession();
        }
    }

    void triggerActiveSessionTurnsBridge() {
        if (activeStageMode == StageMode.REMOTE_CHAT && activeEmbeddedRemotePane != null) {
            activeEmbeddedRemotePane.triggerShowTurnsFromRightDrawer();
        } else {
            openTurnReplyInboxBridge();
        }
    }

    void triggerActiveRoomCatchupBridge() {
        if (activeStageMode == StageMode.ROOM_CHAT && activeProjectRoomDialog != null) {
            activeProjectRoomDialog.triggerCatchupFromRightDrawer();
        }
    }

    void triggerActiveRoomInviteBridge() {
        if (activeStageMode == StageMode.ROOM_CHAT && activeProjectRoomDialog != null) {
            activeProjectRoomDialog.triggerInviteFromRightDrawer();
        }
    }

    void triggerActiveRoomExpandToggleBridge() {
        if (activeStageMode == StageMode.ROOM_CHAT && activeProjectRoomDialog != null) {
            activeProjectRoomDialog.triggerToggleExpandAllFromRightDrawer();
        }
    }

    /**
     * 在任意会话内统一打开「右侧工作栏」（复用百宝箱全部高频工具与当前会话操作，不退回主页）；
     * 若当前已在首页一级页或平板双栏态，则直接切到百宝箱分页。
     */
    void showToolboxQuickSheetDialog() {
        if (isFinishing() || isDestroyed()) return;
        if (canOpenMobileDrawerInCurrentStage()) {
            openMobileRightDrawer();
        } else {
            switchMainNavTab(MobileRedesignViews.TAB_TOOLBOX);
        }
    }

    private void toggleMobileDrawer() {
        mainDrawerController.toggleMobileDrawer();
        updateChatForegroundVisible();
    }

    private void openMobileDrawer() {
        mainDrawerController.openMobileDrawer();
        updateChatForegroundVisible();
    }

    private void closeMobileDrawer() {
        mainDrawerController.closeMobileDrawer();
        updateChatForegroundVisible();
    }

    // ==================== 华为平板右侧成品预览画板 ====================

    private void toggleRightPreviewPane() {
        if (rightPreviewOpen) {
            closeRightPreviewPane();
        } else {
            currentPreviewKind = "result";
            rightPreviewOpen = true;
            applySplitPaneLayout(true);
            updateChatForegroundVisible();
        }
    }

    private void closeRightPreviewPane() {
        if (!rightPreviewOpen) return;
        rightPreviewOpen = false;
        activeTab = "chat";
        applySplitPaneLayout(false);
        updateChatForegroundVisible();
    }

    void openResultPreviewPane(String title, String content) {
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
        if (retryPrompt != null && !retryPrompt.trim().isEmpty()) {
            pendingBgRetryPrompt.set(retryPrompt.trim());
        }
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
            pendingBgRetryPrompt.set("");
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

    // ==================== 系统分享直投承接与独立弹窗委托 ====================

    /** 微信/相册分享进门时自动切回助理 Tab 并关闭遮挡的群聊/设置/配对弹窗，确保用户一眼看到分享卡片。 */
    private void prepareAssistantCanvasForIncomingShare() {
        closeMobileDrawer();
        if (plusSheetOpen) {
            setPlusSheetOpen(false);
        }
        if (rightPreviewOpen && !isDualPaneActive()) {
            closeRightPreviewPane();
        }
        if (activeProjectRoomDialog != null && activeProjectRoomDialog.isShowing()) {
            try {
                activeProjectRoomDialog.dismiss();
            } catch (Throwable ignored) {}
            activeProjectRoomDialog = null;
        }
        AlertDialog settingsDlg = activeSettingsDialogRef != null ? activeSettingsDialogRef.get() : null;
        if (settingsDlg != null && settingsDlg.isShowing()) {
            try {
                settingsDlg.dismiss();
            } catch (Throwable ignored) {}
        }
        pairConnectDialogController.dismissIfShowing();
        openLocalAssistantChat(null);
        updateChatForegroundVisible();
    }

    private void handleEnhancedShareIntent(Intent intent) {
        if (intent != null && ShareIntakeHelper.isSupportedShareIntent(intent)) {
            prepareAssistantCanvasForIncomingShare();
        }
        enhancedShareAndVisualController.handleEnhancedShareIntent(intent);
    }

    private void handleVisualAskResultIntent(Intent intent) {
        enhancedShareAndVisualController.handleVisualAskResultIntent(intent);
    }

    private void showPrivacyBlacklistPickerDialog(final Runnable onSaved) {
        AppExecutors.runIo(() -> {
            final List<AutoStealthGuard.SelectablePrivacyApp> apps =
                    AutoStealthGuard.listSelectablePrivacyApps(getApplicationContext());
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed()) return;
                if (apps == null || apps.isEmpty()) {
                    toast("未读取到可勾选的应用列表");
                    return;
                }
                final CharSequence[] labels = new CharSequence[apps.size()];
                final boolean[] checked = new boolean[apps.size()];
                for (int i = 0; i < apps.size(); i++) {
                    AutoStealthGuard.SelectablePrivacyApp item = apps.get(i);
                    String tag = item.isGame ? " [游戏]" : "";
                    labels[i] = item.label + tag;
                    checked[i] = item.blacklisted;
                }
                showThemedDialog(createThemedDialogBuilder()
                        .setTitle("自定义隐私隐身黑名单")
                        .setMultiChoiceItems(labels, checked, (d, which, isChecked) -> checked[which] = isChecked)
                        .setPositiveButton("保存名单", (d, w) -> {
                            Set<String> selected = new LinkedHashSet<>();
                            for (int i = 0; i < apps.size(); i++) {
                                if (checked[i]) selected.add(apps.get(i).packageName);
                            }
                            ConfigManager.setPrivacyBlacklist(this, selected);
                            AutoStealthGuard.syncWatcherLifecycle(getApplicationContext());
                            toast("已更新隐私黑名单（共 " + selected.size() + " 个应用）");
                            if (onSaved != null) onSaved.run();
                        })
                        .setNegativeButton("取消", null));
            });
        });
    }

    private void showNotificationHubAndSchedulerDialog() {
        notificationAndScheduleDialogController.showNotificationHubAndSchedulerDialog();
    }

    private void showQuickScenesDialog() {
        quickScenesDialogController.showQuickScenesDialog();
    }

    private void toggleCollapsibleQuickScenesStrip() {
        quickScenesStripExpanded = !quickScenesStripExpanded;
        if (quickScenesStripHost != null) {
            quickScenesDialogController.renderCollapsibleQuickScenesStrip(
                    quickScenesStripHost,
                    quickScenesStripExpanded,
                    () -> {
                        quickScenesStripExpanded = false;
                        quickScenesDialogController.renderCollapsibleQuickScenesStrip(
                                quickScenesStripHost, false, null);
                    });
        } else {
            showQuickScenesDialog();
        }
    }

    void handleShareSendIntent(Intent intent) {
        if (intent == null) return;
        prepareAssistantCanvasForIncomingShare();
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

    void clearShareIntakeCard() {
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
        final boolean hasDirectAi = snap.isEngineConnected() || snap.localModelConfigured;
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
            if (snap.isEngineConnected()) {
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
            String remoteBtnLabel = isImageShare ? "打开备用远程网页（本机免密）" : "复制并打开备用远程网页（本机免密）";
            addFlexBtn(aiRow, remoteBtnLabel, theme.primaryBtnBg, theme.primaryBtnFg, v -> {
                clearShareIntakeCard();
                if (!isImageShare && fullText != null && !fullText.trim().isEmpty()) {
                    copyPlainTextToClipboard("ShellMind 分享内容", fullText.trim(), "已复制分享内容，正在打开备用远程网页");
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

    GradientDrawable makeDashedCardBg(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setStroke(Math.max(1, dp(1) / 2), strokeColor, dp(5), dp(3));
        d.setCornerRadius(dp(radiusDp));
        return d;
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

    static boolean isNearScrollBottom(int scrollY, int viewportHeight, int contentHeight, int thresholdPx) {
        if (contentHeight <= viewportHeight) return true;
        return (scrollY + viewportHeight) >= (contentHeight - Math.max(0, thresholdPx));
    }

    private void styleScrollToBottomPill() {
        if (btnScrollToBottomPill == null || tvScrollToBottomLabel == null || theme == null) return;
        GradientDrawable pillBg = new GradientDrawable();
        pillBg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.WHITE));
        pillBg.setStroke(Math.max(1, dp(1)), ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY));
        pillBg.setCornerRadius(dp(99));
        btnScrollToBottomPill.setBackground(pillBg);
        tvScrollToBottomLabel.setTextColor(ThemeManager.parseColorSafe(theme.accentTextHex(), Color.BLACK));
    }

    private void updateScrollToBottomPillState() {
        if (btnScrollToBottomPill == null || tvScrollToBottomLabel == null) return;
        if (userScrolledUp) {
            tvScrollToBottomLabel.setText(unreadContentWhileScrolledUp ? "↓ 新消息 · 回到底部" : "↓ 回到底部");
            btnScrollToBottomPill.setVisibility(View.VISIBLE);
        } else {
            btnScrollToBottomPill.setVisibility(View.GONE);
        }
    }

    void scrollToBottom() {
        if (scrollView == null) return;
        if (userScrolledUp) {
            unreadContentWhileScrolledUp = true;
            updateScrollToBottomPillState();
            return;
        }
        scrollView.post(() -> {
            if (scrollView == null || userScrolledUp) return;
            scrollView.fullScroll(View.FOCUS_DOWN);
        });
    }

    void scrollToBottomForce() {
        userScrolledUp = false;
        unreadContentWhileScrolledUp = false;
        updateScrollToBottomPillState();
        if (scrollView == null) return;
        scrollView.post(() -> {
            if (scrollView == null) return;
            scrollView.fullScroll(View.FOCUS_DOWN);
            userScrolledUp = false;
            unreadContentWhileScrolledUp = false;
            updateScrollToBottomPillState();
        });
    }

    void scrollToViewTop(final View targetView) {
        if (scrollView == null || targetView == null) return;
        scrollView.post(() -> {
            if (scrollView == null || targetView == null) return;
            int y = Math.max(0, targetView.getTop() - dp(8));
            scrollView.smoothScrollTo(0, y);
        });
    }

    void toast(String msg) {
        Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_SHORT).show();
    }

    void toastLong(String msg) {
        Toast.makeText(getApplicationContext(), msg, Toast.LENGTH_LONG).show();
    }

    // ==================== 方案 B 单一主画布 3-Tab 调度、多宿主分桶预热与统一消息列表 ====================

    void switchMainNavTab(String rawTabId) {
        String next = MobileRedesignViews.normalizeNavTab(rawTabId);
        if (activeStageMode != StageMode.TAB_ROOT) {
            persistActiveLocalChatDraftAndScroll();
            detachAnyEmbeddedChatControllers();
            activeStageMode = StageMode.TAB_ROOT;
        }
        activeNavTab = next;
        if (plusSheetOpen) {
            setPlusSheetOpen(false);
        }
        applySingleCanvasStageChrome();
        refreshRedesignChromeAndPages();
        if (MobileRedesignViews.TAB_MESSAGES.equals(next)) {
            warmupAllSpacesInBackgroundAsync(false);
        }
    }

    void refreshRedesignChromeAndPages() {
        if (theme == null || isFinishing() || isDestroyed()) return;
        refreshTopBarForActiveNavTab();
        MobileRedesignViews.UiStateSnapshot st = buildRedesignStateSnapshot();
        MobileRedesignViews.Callbacks cb = createRedesignCallbacks();

        if (bottomNavBar != null) {
            MobileRedesignViews.renderBottomNavBar(this, bottomNavBar, theme, activeNavTab, cb);
        }
        if (pairedUpdateBannerHost != null) {
            if (SelfUpdateOrchestrator.getReadyUpdate() != null) {
                SelfUpdateOrchestrator.renderReadyUpdateBanner(this, pairedUpdateBannerHost, theme);
            } else {
                MobileRedesignViews.renderPairedUpdateBanner(this, pairedUpdateBannerHost, st, cb);
            }
        }
        if (bgStealthMicroCardHost != null) {
            MobileRedesignViews.renderBgStealthMicroCard(this, bgStealthMicroCardHost, st, cb);
        }
        if (quickActionChipsHost != null) {
            if (shouldShowAssistantQuickChips(lastRenderedTimelineCount)) {
                MobileRedesignViews.renderQuickActionChipsBar(this, quickActionChipsHost, st, cb);
            } else {
                quickActionChipsHost.setVisibility(View.GONE);
            }
        }
        if (quickScenesStripHost != null) {
            quickScenesDialogController.renderCollapsibleQuickScenesStrip(
                    quickScenesStripHost,
                    quickScenesStripExpanded,
                    () -> {
                        quickScenesStripExpanded = false;
                        quickScenesDialogController.renderCollapsibleQuickScenesStrip(
                                quickScenesStripHost, false, null);
                    });
        }
        if (activeStageMode == StageMode.TAB_ROOT) {
            if (MobileRedesignViews.TAB_MESSAGES.equals(activeNavTab) && roomsPageContainer != null) {
                MobileRedesignViews.renderRoomsPage(this, roomsPageContainer, st, cb);
            } else if (MobileRedesignViews.TAB_TOOLBOX.equals(activeNavTab) && toolboxPageContainer != null) {
                MobileRedesignViews.renderToolboxPage(this, toolboxPageContainer, st, cb);
            } else if (MobileRedesignViews.TAB_ME.equals(activeNavTab) && mePageContainer != null) {
                MobileRedesignViews.renderMePage(this, mePageContainer, st, cb);
            }
        }
    }

    private void setupTopBarCenterAndPcStatusPill() {
        if (topBarCenterWrap == null) return;
        topBarCenterWrap.setOrientation(LinearLayout.VERTICAL);
        topBarCenterWrap.setGravity(Gravity.CENTER);
        if (tvPageTitle != null) {
            tvPageTitle.setGravity(Gravity.CENTER);
        }
        if (topBarPcStatusPill != null) return;

        topBarPcStatusPill = new LinearLayout(this);
        topBarPcStatusPill.setOrientation(LinearLayout.HORIZONTAL);
        topBarPcStatusPill.setBaselineAligned(false);
        topBarPcStatusPill.setGravity(Gravity.CENTER_VERTICAL);
        topBarPcStatusPill.setPadding(dp(8), dp(2), dp(8), dp(2));
        topBarPcStatusPill.setClickable(true);
        topBarPcStatusPill.setFocusable(true);
        topBarPcStatusPill.setContentDescription("电脑连接状态，点击配对或自检");
        topBarPcStatusPill.setOnClickListener(v -> showPairConnectDialog());

        topBarPcStatusDot = new View(this);
        int dotPx = dp(6);
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dotPx, dotPx);
        dlp.setMarginEnd(dp(5));
        topBarPcStatusPill.addView(topBarPcStatusDot, dlp);

        tvTopBarPcStatus = new TextView(this);
        tvTopBarPcStatus.setText("仅手机");
        tvTopBarPcStatus.setTextSize(10.8f);
        tvTopBarPcStatus.setSingleLine(true);
        tvTopBarPcStatus.setIncludeFontPadding(false);
        topBarPcStatusPill.addView(tvTopBarPcStatus);

        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        plp.topMargin = dp(2);
        topBarPcStatusPill.setVisibility(View.GONE);
        topBarCenterWrap.addView(topBarPcStatusPill, plp);
    }

    /**
     * 像素级对称补偿顶栏左右控件宽度差异，确保「消息」「随身百宝箱」「我与设备」
     * 在深/浅色模式与不同右侧按钮显隐状态下均严格水平居中。
     */
    private void alignTopBarTitleStrictlyCentered() {
        if (topBar == null || topBarCenterWrap == null) return;
        int leftW = 0;
        if (btnDrawerToggle != null && btnDrawerToggle.getVisibility() == View.VISIBLE) {
            leftW += btnDrawerToggle.getWidth() > 0 ? btnDrawerToggle.getWidth() : dp(36);
        }
        if (btnBackToInbox != null && btnBackToInbox.getVisibility() == View.VISIBLE) {
            leftW += btnBackToInbox.getWidth() > 0 ? btnBackToInbox.getWidth() : dp(36);
        }
        int rightW = 0;
        if (topBarRight != null && topBarRight.getVisibility() == View.VISIBLE) {
            rightW = topBarRight.getWidth();
            if (rightW <= 0) {
                if (btnCapsuleToggle != null && btnCapsuleToggle.getVisibility() == View.VISIBLE) rightW += dp(38);
                if (btnPreviewToggle != null && btnPreviewToggle.getVisibility() == View.VISIBLE) rightW += dp(38);
                if (btnNewSession != null && btnNewSession.getVisibility() == View.VISIBLE) rightW += dp(36);
            }
        }
        int totalW = topBar.getWidth();
        int maxComp = totalW > 0 ? Math.max(0, totalW / 4) : dp(72);
        int padStart = Math.min(maxComp, Math.max(0, rightW - leftW));
        int padEnd = Math.min(maxComp, Math.max(0, leftW - rightW));
        if (topBarCenterWrap.getPaddingStart() != padStart || topBarCenterWrap.getPaddingEnd() != padEnd) {
            topBarCenterWrap.setPaddingRelative(padStart, 0, padEnd, 0);
        }
    }

    private void scheduleAlignTopBarTitle() {
        if (topBar == null || alignTopBarPending) return;
        alignTopBarPending = true;
        topBar.post(alignTopBarRunnable);
    }

    private void refreshTopBarForActiveNavTab() {
        if (theme == null) return;
        boolean inLocalChat = activeStageMode == StageMode.LOCAL_CHAT;
        boolean inMessagesHome = activeStageMode == StageMode.TAB_ROOT
                && MobileRedesignViews.TAB_MESSAGES.equals(activeNavTab);
        boolean dual = isDualPaneActive();
        boolean stealth = AutoStealthGuard.isLevel1ManualStealthActive(this);
        boolean pcOnline = !stealth && (desktopConnectedCached || usbConnectedCached
                || remoteEngineOnlineCached || ExoStreamHub.isStreamConnected());
        boolean hasSavedPc = ExoHostProfileStore.hasAnyConfiguredHost(this);
        boolean showingOrb = OverlayHudManager.isShowingAny();
        String topSig = (theme.isDark ? "D|" : "L|") + theme.accent + "|" + theme.textPrimary
                + "|" + activeStageMode + "|" + activeNavTab + "|" + dual
                + "|" + stealth + "|" + pcOnline + "|" + hasSavedPc + "|" + showingOrb;
        if (topSig.equals(lastTopBarRenderSignature)) {
            return;
        }
        lastTopBarRenderSignature = topSig;

        if (btnBackToInbox != null) {
            btnBackToInbox.setVisibility(View.GONE);
            btnBackToInbox.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        }
        if (btnDrawerToggle != null) {
            btnDrawerToggle.setVisibility(shouldAllowMobileDrawerInStage(activeStageMode, dual)
                    ? View.VISIBLE : View.GONE);
        }
        if (btnConnPill != null) {
            btnConnPill.setVisibility(inLocalChat ? View.VISIBLE : View.GONE);
        }
        if (tvPageTitle != null) {
            tvPageTitle.setVisibility(inLocalChat ? View.GONE : View.VISIBLE);
            tvPageTitle.setText(MobileRedesignViews.resolveTopBarTitle(activeNavTab));
            tvPageTitle.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            tvPageTitle.setGravity(Gravity.CENTER);
        }
        if (topBarPcStatusPill != null && topBarPcStatusDot != null && tvTopBarPcStatus != null) {
            topBarPcStatusPill.setVisibility(inMessagesHome ? View.VISIBLE : View.GONE);
            if (inMessagesHome) {
                String pillBgHex = pcOnline ? theme.accentSoftHex() : theme.inputBg;
                String pillFgHex = pcOnline ? theme.accentTextHex() : theme.textSecondary;
                String dotHex = stealth ? ThemeManager.SEMANTIC_AMBER
                        : (pcOnline ? ThemeManager.SEMANTIC_GREEN : theme.textMuted);
                String statusText = stealth ? "隐私隐身" : (pcOnline ? "电脑在线" : (hasSavedPc ? "电脑离线" : "仅手机"));
                GradientDrawable pillBg = new GradientDrawable();
                pillBg.setColor(ThemeManager.parseColorSafe(pillBgHex, Color.LTGRAY));
                pillBg.setCornerRadius(dp(99));
                topBarPcStatusPill.setBackground(pillBg);

                GradientDrawable dotBg = new GradientDrawable();
                dotBg.setShape(GradientDrawable.OVAL);
                dotBg.setColor(ThemeManager.parseColorSafe(dotHex, Color.GRAY));
                topBarPcStatusDot.setBackground(dotBg);

                tvTopBarPcStatus.setText(statusText);
                tvTopBarPcStatus.setTextColor(ThemeManager.parseColorSafe(pillFgHex, Color.GRAY));
                tvTopBarPcStatus.setTypeface(null, pcOnline ? Typeface.BOLD : Typeface.NORMAL);
            }
        }
        if (btnNewSession != null) {
            btnNewSession.setVisibility(inLocalChat ? View.VISIBLE : View.GONE);
        }
        if (btnPreviewToggle != null) {
            btnPreviewToggle.setVisibility(dual || inLocalChat ? View.VISIBLE : View.GONE);
            btnPreviewToggle.setContentDescription(dual ? "成品预览" : "打开右侧工作栏");
        }
        if (btnCapsuleToggle != null) {
            btnCapsuleToggle.setVisibility(inLocalChat || MobileRedesignViews.TAB_MESSAGES.equals(activeNavTab)
                    ? View.VISIBLE : View.GONE);
            int iconColor = ThemeManager.parseColorSafe(
                    showingOrb ? theme.accent : theme.textSecondary, Color.GRAY);
            btnCapsuleToggle.setImageDrawable(OverlayHudManager.createFloatingOrbIcon(this, 20, iconColor, showingOrb));
            btnCapsuleToggle.setContentDescription(showingOrb ? "悬浮球（已开启）" : "开启悬浮球");
            if (showingOrb) {
                GradientDrawable bg = new GradientDrawable();
                bg.setColor(ThemeManager.parseColorSafe(theme.accentSoftHex(), Color.LTGRAY));
                bg.setCornerRadius(dp(99));
                btnCapsuleToggle.setBackground(bg);
            } else {
                btnCapsuleToggle.setBackground(null);
            }
        }
        if (topBar != null) {
            scheduleAlignTopBarTitle();
        }
    }

    private String currentPairKey() {
        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(this);
        return host != null ? RemoteTurnStore.pairKey(host) : "";
    }

    private boolean isSpaceExplicitlyUnpinned(String spaceId) {
        if (spaceId == null || spaceId.trim().isEmpty()) return false;
        try {
            SharedPreferences sp = getSharedPreferences("shellmind_cfg", Context.MODE_PRIVATE);
            Set<String> set = sp != null ? sp.getStringSet(PREF_USER_UNPINNED_SPACES, null) : null;
            return set != null && set.contains(spaceId.trim());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private void setSpaceExplicitlyUnpinned(String spaceId, boolean unpinned) {
        if (spaceId == null || spaceId.trim().isEmpty()) return;
        try {
            SharedPreferences sp = getSharedPreferences("shellmind_cfg", Context.MODE_PRIVATE);
            if (sp == null) return;
            Set<String> existing = sp.getStringSet(PREF_USER_UNPINNED_SPACES, null);
            Set<String> next = existing != null ? new LinkedHashSet<>(existing) : new LinkedHashSet<>();
            if (unpinned) next.add(spaceId.trim());
            else next.remove(spaceId.trim());
            sp.edit().putStringSet(PREF_USER_UNPINNED_SPACES, next).apply();
        } catch (Throwable ignored) {}
    }

    private String resolveLocalAssistantEntryTitle(HarnessSessionStore.SessionMeta meta) {
        if (meta != null && meta.title != null && !meta.title.trim().isEmpty()
                && !HarnessSessionStore.DEFAULT_SESSION_TITLE.equals(meta.title.trim())) {
            return "随身助理 · " + meta.title.trim();
        }
        return "随身助理";
    }

    private String resolveLocalAssistantLatestMessagePreview(HarnessSessionStore.SessionMeta meta) {
        if (meta == null || meta.id == null || meta.id.trim().isEmpty()) return "";
        if (meta.messageCount <= 0) return "";
        String cacheKey = meta.id + "@" + meta.updatedAt + ":" + meta.messageCount;
        String cached = localMessagePreviewCache.get(cacheKey);
        if (cached != null) return cached;
        String found = "";
        try {
            List<HarnessSessionStore.TimelineEvent> tail = HarnessSessionStore.loadTimelineWindow(this, meta.id, 10);
            for (int i = tail.size() - 1; i >= 0; i--) {
                HarnessSessionStore.TimelineEvent ev = tail.get(i);
                if (ev == null) continue;
                if (!HarnessSessionStore.TYPE_ASSISTANT.equals(ev.type)
                        && !HarnessSessionStore.TYPE_USER.equals(ev.type)) {
                    continue;
                }
                String body = ev.body != null ? ev.body.trim() : "";
                if (!body.isEmpty()) {
                    String plain = MarkdownRenderer.toPlainSummary(body);
                    plain = plain.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
                    if (!plain.isEmpty()) {
                        found = plain.length() > 72 ? plain.substring(0, 72) + "…" : plain;
                        break;
                    }
                } else if (ev.attachments != null && !ev.attachments.isEmpty()) {
                    HarnessSessionStore.Attachment first = ev.attachments.get(0);
                    found = first != null && !first.displayName.isEmpty()
                            ? ("[附件] " + first.displayName)
                            : "[图片/文件]";
                    break;
                }
            }
        } catch (Throwable ignored) {}
        if (localMessagePreviewCache.size() > 64) {
            localMessagePreviewCache.clear();
        }
        localMessagePreviewCache.put(cacheKey, found);
        return found;
    }

    private String resolveLocalAssistantEntrySubtitle(HarnessSessionStore.SessionMeta meta) {
        if (meta != null) {
            if (HarnessSessionStore.STATUS_RUNNING.equals(meta.status)) return "正在回复中…";
            if (HarnessSessionStore.STATUS_WAITING_HUMAN.equals(meta.status)) return "等待你确认下一步";
            String latestPreview = resolveLocalAssistantLatestMessagePreview(meta);
            if (!latestPreview.isEmpty()) return latestPreview;
        }
        return "手机随时在线 · 语音、识屏与离线可用";
    }

    private String resolveDirectTargetBestPreview(String pairKey, RemoteCodexChat.Target target) {
        if (target == null) return "";
        if (pairKey != null && !pairKey.isEmpty()) {
            RemoteConversationState st = conversationStates.get(pairKey);
            if (st != null) {
                List<RemoteCodexChat.Message> cachedMsgs = st.getCachedMessages(target.key());
                if (cachedMsgs != null && !cachedMsgs.isEmpty()) {
                    for (int i = cachedMsgs.size() - 1; i >= 0; i--) {
                        RemoteCodexChat.Message m = cachedMsgs.get(i);
                        if (m == null) continue;
                        String raw = m.text != null ? m.text.trim() : "";
                        if (!raw.isEmpty()) {
                            String plain = MarkdownRenderer.toPlainSummary(raw);
                            plain = plain.replace('\r', ' ').replace('\n', ' ').replaceAll("\\s+", " ").trim();
                            if (!plain.isEmpty()) {
                                return plain.length() > 72 ? plain.substring(0, 72) + "…" : plain;
                            }
                        } else if (m.attachments != null && !m.attachments.isEmpty()) {
                            RemoteCodexChat.Attachment att = m.attachments.get(0);
                            return att != null && !att.name.isEmpty() ? ("[附件] " + att.name) : "[图片/文件]";
                        }
                    }
                }
            }
        }
        return MobileRedesignViews.resolveDirectTargetMessagePreview(target);
    }

    private void ensureLocalAssistantSeededInRecentSpaces() {
        HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(this);
        if (active == null) return;
        RecentSpacesStore store = RecentSpacesStore.global(this);
        String sid = RecentSpacesStore.localSpaceId(active.id);
        RecentSpacesStore.SpaceEntry existing = store.getSpace(sid);
        String nextTitle = resolveLocalAssistantEntryTitle(active);
        String nextSubtitle = resolveLocalAssistantEntrySubtitle(active);
        boolean nextBusy = HarnessSessionStore.STATUS_RUNNING.equals(active.status);
        boolean nextAttn = HarnessSessionStore.STATUS_WAITING_HUMAN.equals(active.status);
        long metaTs = active.updatedAt > 0L ? active.updatedAt : active.createdAt;
        if (existing == null) {
            long ts = metaTs > 0L ? metaTs : System.currentTimeMillis();
            store.upsertSpace(RecentSpacesStore.SpaceEntry.builder(sid, RecentSpacesStore.SpaceKind.LOCAL)
                    .sessionId(active.id)
                    .title(nextTitle)
                    .subtitle(nextSubtitle)
                    .pinned(true)
                    .lastVisitedMs(ts)
                    .lastActivityMs(ts)
                    .busy(nextBusy)
                    .needsAttention(nextAttn)
                    .build());
        } else {
            long nextActivity = Math.max(existing.lastActivityMs, metaTs);
            if (nextTitle.equals(existing.title)
                    && nextSubtitle.equals(existing.subtitle)
                    && nextBusy == existing.busy
                    && nextAttn == existing.needsAttention
                    && nextActivity == existing.lastActivityMs) {
                return;
            }
            store.upsertSpace(existing.toBuilder()
                    .title(nextTitle)
                    .subtitle(nextSubtitle)
                    .busy(nextBusy)
                    .needsAttention(nextAttn)
                    .lastActivityMs(nextActivity)
                    .build());
        }
    }

    /** 组装 Tab 0「消息」与跨端抽屉共用的 4 类平等统一空间列表（纯只读快照，随身助理置顶第 1 + 核心活跃群聊自动置顶）。 */
    List<RecentSpacesStore.SpaceEntry> buildUnifiedMessagesEntriesSnapshot() {
        RecentSpacesStore store = RecentSpacesStore.global(this);
        String pk = currentPairKey();

        List<RecentSpacesStore.SpaceEntry> base = new ArrayList<>(store.listOrderedSpacesForPair(pk));
        java.util.LinkedHashMap<String, RecentSpacesStore.SpaceEntry> byId = new java.util.LinkedHashMap<>();
        for (RecentSpacesStore.SpaceEntry e : base) {
            if (e != null && !e.spaceId.isEmpty()) {
                byId.put(e.spaceId, e);
            }
        }
        // 合并全部手机本地随身对话（不限于当前 1 条），并清理账本中已删除的僵尸 LOCAL 条目（纯只读快照，绝不在此写盘）
        HarnessSessionStore.SessionMeta activeLocal = HarnessSessionStore.ensureActiveSession(this);
        final String activeLocalId = activeLocal != null ? activeLocal.id : "";
        final String primaryLocalSpaceId = !activeLocalId.isEmpty() ? RecentSpacesStore.localSpaceId(activeLocalId) : "";
        List<HarnessSessionStore.SessionMeta> allLocalSessions = HarnessSessionStore.listSessions(this);
        if ((allLocalSessions == null || allLocalSessions.isEmpty()) && activeLocal != null) {
            allLocalSessions = Collections.singletonList(activeLocal);
        }
        java.util.HashSet<String> validLocalSpaceIds = new java.util.HashSet<>();
        if (allLocalSessions != null) {
            for (HarnessSessionStore.SessionMeta localMeta : allLocalSessions) {
                if (localMeta != null && localMeta.id != null && !localMeta.id.trim().isEmpty()) {
                    validLocalSpaceIds.add(RecentSpacesStore.localSpaceId(localMeta.id));
                }
            }
        }
        java.util.Iterator<java.util.Map.Entry<String, RecentSpacesStore.SpaceEntry>> it = byId.entrySet().iterator();
        while (it.hasNext()) {
            RecentSpacesStore.SpaceEntry candidate = it.next().getValue();
            if (candidate != null && candidate.spaceKind == RecentSpacesStore.SpaceKind.LOCAL
                    && !validLocalSpaceIds.contains(candidate.spaceId)) {
                it.remove();
            }
        }
        if (allLocalSessions != null) {
            for (HarnessSessionStore.SessionMeta localMeta : allLocalSessions) {
                if (localMeta == null || localMeta.id == null || localMeta.id.trim().isEmpty()) continue;
                String localSid = RecentSpacesStore.localSpaceId(localMeta.id);
                RecentSpacesStore.SpaceEntry existingLocal = byId.get(localSid);
                String localTitle = resolveLocalAssistantEntryTitle(localMeta);
                String localSubtitle = resolveLocalAssistantEntrySubtitle(localMeta);
                boolean localBusy = HarnessSessionStore.STATUS_RUNNING.equals(localMeta.status);
                boolean localAttn = HarnessSessionStore.STATUS_WAITING_HUMAN.equals(localMeta.status);
                long localTs = localMeta.updatedAt > 0L ? localMeta.updatedAt : localMeta.createdAt;
                boolean isDefaultActive = localMeta.id.equals(activeLocalId);
                boolean shouldPinLocal = isDefaultActive
                        ? !isSpaceExplicitlyUnpinned(localSid)
                        : (existingLocal != null && existingLocal.pinned);
                if (existingLocal == null) {
                    byId.put(localSid, RecentSpacesStore.SpaceEntry.builder(localSid, RecentSpacesStore.SpaceKind.LOCAL)
                            .sessionId(localMeta.id)
                            .title(localTitle)
                            .subtitle(localSubtitle)
                            .pinned(shouldPinLocal)
                            .lastVisitedMs(localTs)
                            .lastActivityMs(localTs)
                            .busy(localBusy)
                            .needsAttention(localAttn)
                            .build());
                } else {
                    byId.put(localSid, existingLocal.toBuilder()
                            .title(localTitle)
                            .subtitle(localSubtitle)
                            .pinned(existingLocal.pinned || shouldPinLocal)
                            .busy(localBusy)
                            .needsAttention(localAttn)
                            .lastActivityMs(Math.max(existingLocal.lastActivityMs, localTs))
                            .build());
                }
            }
        }

        // 合并群聊热缓存：已连电脑且存在活跃项目群聊时，自动置顶核心群聊（最多 2 个：当前活跃项目群 + 全员大群），不再沉底
        boolean pcOnlineNow = desktopConnectedCached || usbConnectedCached
                || remoteEngineOnlineCached || ExoStreamHub.isStreamConnected();
        if (!pk.isEmpty()) {
            List<ProjectRoomClient.Project> cachedRooms = store.loadRoomProjects(pk);
            if ((cachedRooms == null || cachedRooms.isEmpty()) && cachedRoomProjects != null && !cachedRoomProjects.isEmpty()) {
                cachedRooms = cachedRoomProjects;
            }
            // 选出最核心的活跃项目群（优先 active==true，其次最近活跃）
            String coreProjectDir = "";
            long bestProjAt = -1L;
            if (cachedRooms != null) {
                for (ProjectRoomClient.Project p : cachedRooms) {
                    if (p == null || p.dir.isEmpty() || "@all".equals(p.dir)) continue;
                    if (p.active) {
                        coreProjectDir = p.dir;
                        break;
                    }
                    if (p.lastAtMs > bestProjAt) {
                        bestProjAt = p.lastAtMs;
                        coreProjectDir = p.dir;
                    }
                }
                for (ProjectRoomClient.Project p : cachedRooms) {
                    if (p == null || p.dir.isEmpty()) continue;
                    boolean isGlobal = "@all".equals(p.dir);
                    String sid = isGlobal
                            ? RecentSpacesStore.globalRoomSpaceId(pk)
                            : RecentSpacesStore.roomSpaceId(pk, p.dir);
                    boolean isCoreRoom = isGlobal || p.dir.equals(coreProjectDir);
                    boolean autoPinRoom = (pcOnlineNow || p.active || p.unreadCount > 0)
                            && isCoreRoom
                            && !isSpaceExplicitlyUnpinned(sid);
                    String roomPreview = !p.lastPreview.isEmpty()
                            ? MarkdownRenderer.toPlainSummary(p.lastPreview)
                            : (p.memberCount > 0 ? p.memberCount + " 位助手在线 · 群聊" : "点击进入群聊");
                    RecentSpacesStore.SpaceEntry existingRoom = byId.get(sid);
                    if (existingRoom == null) {
                        byId.put(sid, RecentSpacesStore.SpaceEntry.builder(
                                        sid, isGlobal ? RecentSpacesStore.SpaceKind.GLOBAL_ROOM : RecentSpacesStore.SpaceKind.PROJECT_ROOM)
                                .pairKey(pk)
                                .workspaceDir(p.dir)
                                .title(MobileRedesignViews.sanitizeRoomTitle(p))
                                .subtitle(roomPreview)
                                .pinned(autoPinRoom)
                                .unreadCount(p.unreadCount)
                                .lastActivityMs(p.lastAtMs)
                                .build());
                    } else {
                        String bestSub = !p.lastPreview.isEmpty() ? roomPreview : existingRoom.subtitle;
                        byId.put(sid, existingRoom.toBuilder()
                                .title(MobileRedesignViews.sanitizeRoomTitle(p))
                                .subtitle(bestSub)
                                .pinned(existingRoom.pinned || autoPinRoom)
                                .unreadCount(Math.max(existingRoom.unreadCount, p.unreadCount))
                                .lastActivityMs(Math.max(existingRoom.lastActivityMs, p.lastAtMs))
                                .build());
                    }
                }
            }
            // 合并 3 个电脑软件的独立分桶会话缓存（antigravity / codex / dsh 互不清空），优先填充真实消息摘要
            for (String hid : MobileRedesignViews.DIRECT_HOST_IDS) {
                List<RemoteCodexChat.Target> targets = store.loadHostTargets(pk, hid);
                for (RemoteCodexChat.Target t : targets) {
                    if (t == null || t.session.isEmpty()) continue;
                    String sid = RecentSpacesStore.directSpaceId(pk, t.hostId, t.session);
                    String cleanTitle = MobileRedesignViews.sanitizeDirectTargetTitle(t);
                    String realPreview = resolveDirectTargetBestPreview(pk, t);
                    RecentSpacesStore.SpaceEntry existingDirect = byId.get(sid);
                    if (existingDirect == null) {
                        byId.put(sid, RecentSpacesStore.SpaceEntry.builder(sid, RecentSpacesStore.SpaceKind.DIRECT_HOST)
                                .pairKey(pk)
                                .hostId(t.hostId)
                                .sessionId(t.session)
                                .workspaceDir(t.workspace)
                                .title(cleanTitle)
                                .subtitle(realPreview)
                                .busy(t.isRunning())
                                .needsAttention(t.isWaiting())
                                .lastActivityMs(t.updatedAtMs)
                                .build());
                    } else {
                        String nextSub = !realPreview.isEmpty() ? realPreview : existingDirect.subtitle;
                        byId.put(sid, existingDirect.toBuilder()
                                .title(cleanTitle)
                                .subtitle(nextSub)
                                .busy(t.isRunning())
                                .needsAttention(t.isWaiting())
                                .lastActivityMs(Math.max(existingDirect.lastActivityMs, t.updatedAtMs))
                                .build());
                    }
                }
            }
        }

        List<RecentSpacesStore.SpaceEntry> out = new ArrayList<>(byId.values());
        out.sort((a, b) -> {
            if (a == b) return 0;
            if (a == null) return 1;
            if (b == null) return -1;
            if (a.pinned != b.pinned) return a.pinned ? -1 : 1;
            if (a.pinned) {
                // 置顶区双核铁律：豆包手机级「随身助理」永远稳居第 1 位，其后紧跟核心群聊与其他置顶项
                boolean aPrimaryLocal = !primaryLocalSpaceId.isEmpty() && primaryLocalSpaceId.equals(a.spaceId);
                boolean bPrimaryLocal = !primaryLocalSpaceId.isEmpty() && primaryLocalSpaceId.equals(b.spaceId);
                if (aPrimaryLocal != bPrimaryLocal) return aPrimaryLocal ? -1 : 1;
                boolean aRoom = a.spaceKind == RecentSpacesStore.SpaceKind.PROJECT_ROOM
                        || a.spaceKind == RecentSpacesStore.SpaceKind.GLOBAL_ROOM;
                boolean bRoom = b.spaceKind == RecentSpacesStore.SpaceKind.PROJECT_ROOM
                        || b.spaceKind == RecentSpacesStore.SpaceKind.GLOBAL_ROOM;
                if (aRoom != bRoom) return aRoom ? -1 : 1;
                long actA = Math.max(a.lastActivityMs, a.lastVisitedMs);
                long actB = Math.max(b.lastActivityMs, b.lastVisitedMs);
                if (actA != actB) return Long.compare(actB, actA);
            } else {
                long actA = Math.max(a.lastActivityMs, a.lastVisitedMs);
                long actB = Math.max(b.lastActivityMs, b.lastVisitedMs);
                if (actA != actB) return Long.compare(actB, actA);
            }
            return a.spaceId.compareTo(b.spaceId);
        });
        return out;
    }

    private MobileRedesignViews.UiStateSnapshot buildRedesignStateSnapshot() {
        MobileRedesignViews.UiStateSnapshot st = new MobileRedesignViews.UiStateSnapshot();
        ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
        st.theme = theme != null ? theme : ThemeManager.load(this);
        st.connSnap = snap;
        st.hubAlive = ShizukuCompatHub.isHubAlive();
        int activeBgDisplayId = PrivilegeExecutor.getActiveBgDisplayId();
        st.bgVirtualDisplayCreated = activeBgDisplayId > 0;
        st.bgTaskActive = resolveRealBgStealthTaskActive(
                CommandCoordinator.isAgentLoopRunning(),
                bgVirtualDisplayTaskActive,
                activeBgDisplayId,
                st.hubAlive || snap.bgDisplayReady);
        st.overlayShowing = OverlayHudManager.isShowingAny();
        st.overlayPermGranted = snap.overlayBallGate != null && snap.overlayBallGate.isReady();
        st.manualStealthActive = AutoStealthGuard.isLevel1ManualStealthActive(this);
        st.autoStealthEnabled = AutoStealthGuard.isAutoStealthEnabled(this);
        st.localModelConfigured = snap.localModelConfigured;
        st.localModelLabel = resolveLocalModelShortLabel();
        st.pcConnected = snap.isEngineConnected();
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(this);
        st.hasSavedPc = activeHost != null || ExoHostProfileStore.hasAnyConfiguredHost(this);
        st.pcDisplayName = !snap.activeHostName.isEmpty()
                ? snap.activeHostName
                : (activeHost != null ? activeHost.shortLabel() : ConfigManager.getDesktopName(this));
        String streamCh = ExoStreamHub.isStreamConnected() ? ExoStreamHub.getActiveChannel() : "";
        st.pcChannelLabel = usbConnectedCached ? "有线直连"
                : (remoteEngineOnlineCached || ExoHostProfileStore.CHANNEL_REMOTE.equals(streamCh) ? "4G 加密直连"
                : (desktopConnectedCached || !streamCh.isEmpty() ? "局域网直连" : ""));
        st.activePocketCount = countActivePocketItems();
        st.activeScheduledTaskCount = TaskSchedulerEngine.listActiveTasks(this).size();
        st.quickSceneCount = QuickSceneVault.listScenes(this).size();
        st.memoryCardCount = getEffectiveMemoryCardsSnapshot().size();
        st.auditLogCount = auditLogs.size();
        st.themeModeDesc = ThemeManager.describeThemeMode(this);
        st.versionName = BuildConfig.VERSION_NAME;
        st.versionCode = BuildConfig.VERSION_CODE;
        st.activeRoomsSegment = activeRoomsSegment;
        st.activeDirectHostId = activeDirectHostId;
        st.roomsLoading = roomsProjectsLoading;
        st.roomsError = roomsProjectsError;
        st.roomProjects = cachedRoomProjects;
        st.directTargetsLoading = directTargetsLoading;
        st.directTargetsExpanded = directTargetsExpanded;
        st.directTargetsError = directTargetsError;
        st.directTargets = cachedDirectTargets;
        st.liveEngineHosts = cachedEngineHosts;
        st.developerModeEnabled = ConfigManager.isDeveloperModeEnabled(this);
        st.fullAccessModeEnabled = AccessPolicyManager.isFullAccessEnabled(this);
        st.exoRouteMode = MobileRedesignViews.normalizeRouteModeKey(ConfigManager.getExoRouteMode(this));
        st.ttsMode = ConfigManager.getTtsMode(this);
        st.messagesFilter = activeMessagesFilter;
        st.messagesSearchQuery = activeMessagesSearchQuery;
        st.messagesSyncing = roomsProjectsLoading || directTargetsLoading;
        st.unreadOfflineReplyCount = countUnreadOfflineReplies();
        st.unifiedSpaces = buildUnifiedMessagesEntriesSnapshot();
        PairedUpdate.Manifest liveUpdate = availablePairedUpdate != null && availablePairedUpdate.newer()
                ? availablePairedUpdate
                : PairedUpdate.getCachedAvailableUpdate(activeHost);
        st.availablePairedUpdate = st.developerModeEnabled ? liveUpdate : null;
        return st;
    }

    private int countUnreadOfflineReplies() {
        try {
            ExoHostProfileStore.HostProfile active = ExoHostProfileStore.getActiveHost(this);
            if (active == null || !active.hasE2ee()) return 0;
            long now = System.currentTimeMillis();
            List<TurnReplyIndex.Ref> refs = TurnReplyAlerts.index(this, active).all();
            int count = 0;
            for (TurnReplyIndex.Ref ref : refs) {
                if (ref != null && ref.answer && !ref.seen && !ref.expired(now)) {
                    count++;
                }
            }
            return count;
        } catch (Throwable ignored) {
            return 0;
        }
    }

    private boolean hasPairedConnectedDesktop() {
        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(this);
        if (host == null || !host.hasAnyEndpoint() || !PairedUpdate.hasEncryptedUpdateChannel(host)) {
            return false;
        }
        return desktopConnectedCached || usbConnectedCached
                || remoteEngineOnlineCached || ExoStreamHub.isStreamConnected();
    }

    private void showMessagesNewMenuDialog() {
        if (isFinishing() || isDestroyed()) return;
        ScrollView sv = new ScrollView(this);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(16), dp(8), dp(16), dp(8));
        sv.addView(box, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final AlertDialog[] dlgRef = new AlertDialog[1];
        boolean pcOnline = hasPairedConnectedDesktop();
        String newDesktopSub = pcOnline
                ? "直接开启电脑端的反重力、DSH 等新对话"
                : "连接电脑后可远程新建桌面 AI 对话";
        String[][] actions = {
                {"new_desktop", "新建电脑 AI 对话", newDesktopSub},
                {"new_local", "新建随身助理对话", "手机本地独立对话，离线可用"},
                {"new_topic", "拉群一起讨论", "邀请电脑端助手一起讨论话题"},
                {"open_all", "进入全员活跃大群", "与电脑端全部在线助手同群协作"},
                {"manage_local", "管理 / 删除对话", "查看全部随身助理对话，支持重命名、清空或删除"},
                {"replies", "离线回复", "查看离开后电脑发回的离线回复"}
        };
        for (String[] act : actions) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.VERTICAL);
            row.setPadding(dp(12), dp(10), dp(12), dp(10));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(ThemeManager.parseColorSafe(theme.bg, Color.WHITE));
            bg.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
            bg.setCornerRadius(dp(12));
            row.setBackground(bg);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = dp(8);
            row.setLayoutParams(rlp);

            TextView tvT = new TextView(this);
            tvT.setText(act[1]);
            tvT.setTextSize(14.2f);
            tvT.setTypeface(null, Typeface.BOLD);
            tvT.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            row.addView(tvT);

            TextView tvS = new TextView(this);
            tvS.setText(act[2]);
            tvS.setTextSize(11.8f);
            tvS.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
            tvS.setPadding(0, dp(2), 0, 0);
            row.addView(tvS);

            row.setOnClickListener(v -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                if ("new_desktop".equals(act[0])) {
                    String prefHost = (activeStageMode == StageMode.REMOTE_CHAT && activeEmbeddedRemotePane != null)
                            ? activeEmbeddedRemotePane.getCurrentHostId()
                            : "";
                    String prefWs = (activeStageMode == StageMode.REMOTE_CHAT && activeEmbeddedRemotePane != null)
                            ? activeEmbeddedRemotePane.getCurrentWorkspaceDir()
                            : "";
                    openNewDesktopSessionFlow(prefHost, prefWs);
                } else if ("new_local".equals(act[0])) {
                    createAndSwitchNewSession();
                } else if ("manage_local".equals(act[0])) {
                    showSessionManagerDialog();
                } else if ("new_topic".equals(act[0])) {
                    openCreateTopicRoomFlow();
                } else if ("open_all".equals(act[0])) {
                    openProjectRoomDirect(ExoHostProfileStore.getActiveHost(MainActivity.this), "@all", false);
                } else if ("replies".equals(act[0])) {
                    startActivity(TurnReplyAlerts.open(MainActivity.this, ""));
                }
            });
            box.addView(row);
        }
        dlgRef[0] = showThemedDialog(createThemedDialogBuilder()
                .setTitle("新建或直达")
                .setView(sv)
                .setNegativeButton("取消", null));
    }

    void openNewDesktopSessionFlow(String preferredHostId, String preferredWorkspaceDir) {
        if (isFinishing() || isDestroyed()) return;
        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(this);
        if (host == null || !host.hasAnyEndpoint() || !PairedUpdate.hasEncryptedUpdateChannel(host)) {
            toastLong("请先在“我的电脑”配对并连接电脑，再远程新建电脑 AI 对话。");
            showPairConnectDialog();
            return;
        }
        NewDesktopSessionDialog.show(
                this,
                currentTheme(),
                host,
                preferredHostId,
                preferredWorkspaceDir,
                (created, initialPrompt) -> onDesktopSessionCreated(host, created, initialPrompt));
    }

    private void onDesktopSessionCreated(
            ExoHostProfileStore.HostProfile host,
            RemoteCodexChat.CreatedDesktopSession created,
            String initialPrompt
    ) {
        if (isFinishing() || isDestroyed() || host == null || created == null
                || created.target == null || !created.target.ready()) {
            return;
        }
        RemoteCodexChat.Target target = created.target;
        String pk = RemoteTurnStore.pairKey(host);
        RecentSpacesStore store = RecentSpacesStore.global(this);
        List<RemoteCodexChat.Target> prevBucket = store.loadHostTargets(pk, target.hostId);
        List<RemoteCodexChat.Target> nextBucket = RemoteCodexChat.prependTargetToBucket(prevBucket, target);
        store.saveHostTargets(pk, target.hostId, nextBucket);

        long nowMs = System.currentTimeMillis();
        String sid = RecentSpacesStore.directSpaceId(pk, target.hostId, target.session);
        String cleanTitle = MobileRedesignViews.sanitizeDirectTargetTitle(target);
        String initialPreview = !created.reply.isEmpty()
                ? RemoteCodexChat.compactSummaryTitle(created.reply)
                : RemoteCodexChat.compactSummaryTitle(initialPrompt);
        if (initialPreview.isEmpty()) {
            initialPreview = MobileRedesignViews.resolveDirectTargetMessagePreview(target);
        }
        store.recordVisit(RecentSpacesStore.SpaceEntry.builder(sid, RecentSpacesStore.SpaceKind.DIRECT_HOST)
                .pairKey(pk)
                .hostId(target.hostId)
                .sessionId(target.session)
                .workspaceDir(target.workspace)
                .title(cleanTitle)
                .subtitle(initialPreview)
                .busy(!created.completed && created.reply.isEmpty())
                .needsAttention(target.isWaiting())
                .lastVisitedMs(nowMs)
                .lastActivityMs(Math.max(nowMs, target.updatedAtMs))
                .build());

        RemoteConversationState st = conversationStates.computeIfAbsent(pk, k -> {
            RemoteConversationState s = new RemoteConversationState();
            s.attachPersistence(getSharedPreferences("shellmind_remote_conv_state_v1", Context.MODE_PRIVATE));
            return s;
        });
        conversationState = st;
        st.seedCreatedDesktopSession(created, initialPrompt);

        if (target.hostId.equals(activeDirectHostId)) {
            cachedDirectTargets = nextBucket;
        }
        showDesktopPane(host, target.hostId, target);
        if (activeEmbeddedRemotePane != null && created.receiptSupported) {
            activeEmbeddedRemotePane.markCreatedTargetReceiptSupported(target, true);
        }
        syncUnifiedSessionsSnapshotToCoordinator();
        refreshRedesignChromeAndPages();
        warmupAllSpacesInBackgroundAsync(true);
    }

    void onExternalDesktopSessionCreatedSync() {
        if (isFinishing() || isDestroyed()) return;
        syncUnifiedSessionsSnapshotToCoordinator();
        refreshRedesignChromeAndPages();
        warmupAllSpacesInBackgroundAsync(true);
    }

    private String resolveLocalSessionIdFromEntry(RecentSpacesStore.SpaceEntry entry) {
        if (entry == null) return "";
        if (entry.sessionId != null && !entry.sessionId.trim().isEmpty()) {
            return entry.sessionId.trim();
        }
        String sid = entry.spaceId != null ? entry.spaceId.trim() : "";
        if (sid.startsWith("local:")) {
            return sid.substring("local:".length()).trim();
        }
        return sid;
    }

    void syncLocalSessionTitleToRecentSpaces(String sessionId, String newRawTitle) {
        if (sessionId == null || sessionId.trim().isEmpty()) return;
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.getSessionMeta(this, sessionId.trim());
        RecentSpacesStore store = RecentSpacesStore.global(this);
        String spaceId = RecentSpacesStore.localSpaceId(sessionId.trim());
        RecentSpacesStore.SpaceEntry existing = store.getSpace(spaceId);
        String displayTitle = meta != null
                ? resolveLocalAssistantEntryTitle(meta)
                : ((newRawTitle == null || newRawTitle.trim().isEmpty()
                        || HarnessSessionStore.DEFAULT_SESSION_TITLE.equals(newRawTitle.trim()))
                        ? "随身助理"
                        : ("随身助理 · " + newRawTitle.trim()));
        if (existing != null) {
            store.upsertSpace(existing.toBuilder()
                    .title(displayTitle)
                    .lastActivityMs(Math.max(existing.lastActivityMs, System.currentTimeMillis()))
                    .build());
        } else if (meta != null) {
            store.upsertSpace(RecentSpacesStore.SpaceEntry.builder(spaceId, RecentSpacesStore.SpaceKind.LOCAL)
                    .sessionId(meta.id)
                    .title(displayTitle)
                    .subtitle(resolveLocalAssistantEntrySubtitle(meta))
                    .lastActivityMs(meta.updatedAt > 0L ? meta.updatedAt : System.currentTimeMillis())
                    .build());
        }
    }

    private void showRenameLocalSessionDialog(String sessionId, String fallbackTitle) {
        if (sessionId == null || sessionId.trim().isEmpty() || isFinishing() || isDestroyed()) return;
        final String targetId = sessionId.trim();
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.getSessionMeta(this, targetId);
        String initialTitle = meta != null && meta.title != null && !meta.title.trim().isEmpty()
                ? meta.title.trim()
                : (fallbackTitle != null ? fallbackTitle.trim() : "");
        LinearLayout rBox = new LinearLayout(this);
        rBox.setOrientation(LinearLayout.VERTICAL);
        rBox.setPadding(dp(18), dp(12), dp(18), dp(6));
        EditText etName = makeStyledEdit(initialTitle, "输入新对话标题", false);
        etName.setSingleLine(true);
        rBox.addView(etName);
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("重命名对话")
                .setView(rBox)
                .setPositiveButton("保存", (d, w) -> {
                    String nt = etName.getText() != null ? etName.getText().toString().trim() : "";
                    if (nt.isEmpty()) {
                        toast("标题不能为空");
                        return;
                    }
                    boolean ok = HarnessSessionStore.renameSession(MainActivity.this, targetId, nt);
                    if (ok) {
                        syncLocalSessionTitleToRecentSpaces(targetId, nt);
                        syncSessionBarFromDiskQuietly();
                        refreshDrawerData();
                        refreshRedesignChromeAndPages();
                        toast("已重命名为「" + nt + "」");
                    } else {
                        toast("未能更新该对话标题");
                    }
                })
                .setNegativeButton("取消", null));
    }

    private void confirmAndClearLocalSessionMessages(String sessionId, String displayTitle) {
        if (sessionId == null || sessionId.trim().isEmpty() || isFinishing() || isDestroyed()) return;
        final String targetId = sessionId.trim();
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("清空聊天记录")
                .setMessage("确定清空「" + displayTitle + "」内的全部聊天记录吗？对话条目本身会保留。")
                .setPositiveButton("确定清空", (d, w) -> {
                    if (CommandCoordinator.isAgentLoopRunning()) {
                        toast("当前有任务执行中，请先停止再清空记录");
                        return;
                    }
                    HarnessSessionStore.clearSessionMessages(MainActivity.this, targetId);
                    String spaceId = RecentSpacesStore.localSpaceId(targetId);
                    RecentSpacesStore store = RecentSpacesStore.global(MainActivity.this);
                    store.updateDraft(spaceId, "");
                    HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(MainActivity.this);
                    if (active != null && targetId.equals(active.id)) {
                        CommandCoordinator.reloadActiveSessionIntoMemory(MainActivity.this);
                        renderActiveHarnessTimeline();
                    }
                    ensureLocalAssistantSeededInRecentSpaces();
                    refreshDrawerData();
                    refreshRedesignChromeAndPages();
                    toast("已清空该对话的聊天记录");
                })
                .setNegativeButton("取消", null));
    }

    void confirmAndDeleteLocalSession(String sessionId, String displayTitle, Runnable onDeleted) {
        if (sessionId == null || sessionId.trim().isEmpty() || isFinishing() || isDestroyed()) return;
        final String targetId = sessionId.trim();
        String label = (displayTitle == null || displayTitle.trim().isEmpty()) ? "此对话" : displayTitle.trim();
        showThemedDialog(createThemedDialogBuilder()
                .setTitle("删除此对话")
                .setMessage("确定永久删除「" + label + "」及其本机聊天记录吗？删除后无法恢复。")
                .setPositiveButton("确认删除", (d, w) -> {
                    if (deleteLocalSessionAndSyncUi(targetId) && onDeleted != null) {
                        onDeleted.run();
                    }
                })
                .setNegativeButton("取消", null));
    }

    boolean deleteLocalSessionAndSyncUi(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) return false;
        if (CommandCoordinator.isAgentLoopRunning()) {
            toast("任务执行中，请先停止再删除对话");
            return false;
        }
        String targetId = sessionId.trim();
        HarnessSessionStore.SessionMeta prevActive = HarnessSessionStore.ensureActiveSession(this);
        boolean deletedWasActive = prevActive != null && targetId.equals(prevActive.id);

        String deletedSpaceId = RecentSpacesStore.localSpaceId(targetId);
        HarnessSessionStore.SessionMeta nextActive = HarnessSessionStore.deleteSession(this, targetId);
        RecentSpacesStore store = RecentSpacesStore.global(this);
        store.remove(deletedSpaceId);
        ensureLocalAssistantSeededInRecentSpaces();

        if (deletedWasActive) {
            CommandCoordinator.reloadActiveSessionIntoMemory(this);
            if (etInput != null) {
                applyingRestoredDraft = true;
                try {
                    etInput.setText("");
                } finally {
                    applyingRestoredDraft = false;
                }
            }
            if (harnessShellController != null && nextActive != null) {
                runInsideRoomDialogSpaceSync(() ->
                        harnessShellController.selectSpace(buildLocalUnifiedSessionItem(nextActive)));
            }
            renderActiveHarnessTimeline();
        }
        syncSessionBarFromDiskQuietly();
        refreshDrawerData();
        refreshRedesignChromeAndPages();
        toast(deletedWasActive ? "已删除对话并切换到可用对话" : "已删除该本机对话");
        return true;
    }

    void showLocalSessionLongPressMenuById(String sessionId) {
        if (sessionId == null || sessionId.trim().isEmpty()) return;
        String targetId = sessionId.trim();
        RecentSpacesStore store = RecentSpacesStore.global(this);
        String spaceId = RecentSpacesStore.localSpaceId(targetId);
        RecentSpacesStore.SpaceEntry entry = store.getSpace(spaceId);
        if (entry == null) {
            HarnessSessionStore.SessionMeta meta = HarnessSessionStore.getSessionMeta(this, targetId);
            if (meta == null) return;
            entry = RecentSpacesStore.SpaceEntry.builder(spaceId, RecentSpacesStore.SpaceKind.LOCAL)
                    .sessionId(meta.id)
                    .title(resolveLocalAssistantEntryTitle(meta))
                    .subtitle(resolveLocalAssistantEntrySubtitle(meta))
                    .lastActivityMs(meta.updatedAt > 0L ? meta.updatedAt : meta.createdAt)
                    .build();
        }
        showSpaceLongPressMenuDialog(entry);
    }

    void showUnifiedDrawerSessionLongPressMenu(HarnessV2Contracts.UnifiedSessionItem item) {
        if (item == null || isFinishing() || isDestroyed()) return;
        if (item.spaceKind == HarnessV2Contracts.SpaceKind.DIRECT_LOCAL) {
            showLocalSessionLongPressMenuById(item.id);
            return;
        }
        String pk = currentPairKey();
        RecentSpacesStore store = RecentSpacesStore.global(this);
        String spaceId;
        RecentSpacesStore.SpaceKind mappedKind;
        if (item.spaceKind == HarnessV2Contracts.SpaceKind.DIRECT_HOST) {
            spaceId = RecentSpacesStore.directSpaceId(pk, item.hostId, item.id);
            mappedKind = RecentSpacesStore.SpaceKind.DIRECT_HOST;
        } else if (item.spaceKind == HarnessV2Contracts.SpaceKind.GLOBAL_ROOM || "@all".equals(item.workspaceDir)) {
            spaceId = RecentSpacesStore.globalRoomSpaceId(pk);
            mappedKind = RecentSpacesStore.SpaceKind.GLOBAL_ROOM;
        } else {
            String dir = !item.workspaceDir.isEmpty() ? item.workspaceDir : item.id;
            spaceId = RecentSpacesStore.roomSpaceId(pk, dir);
            mappedKind = RecentSpacesStore.SpaceKind.PROJECT_ROOM;
        }
        RecentSpacesStore.SpaceEntry entry = store.getSpace(spaceId);
        if (entry == null) {
            entry = RecentSpacesStore.SpaceEntry.builder(spaceId, mappedKind)
                    .pairKey(pk)
                    .hostId(item.hostId)
                    .sessionId(item.id)
                    .workspaceDir(item.workspaceDir)
                    .title(item.title)
                    .subtitle(item.subtitle)
                    .lastActivityMs(item.lastActiveMs)
                    .build();
        }
        showSpaceLongPressMenuDialog(entry);
    }

    void showSpaceLongPressMenuDialog(RecentSpacesStore.SpaceEntry entry) {
        if (entry == null || isFinishing() || isDestroyed()) return;
        RecentSpacesStore store = RecentSpacesStore.global(this);
        // 先确保已落盘进账本，再允许置顶/取消置顶
        if (store.getSpace(entry.spaceId) == null) {
            store.upsertSpace(entry);
        }
        String cleanTitle = QuickSpaceSwitcherSheet.cleanTitleFor(entry);
        String pinActionLabel = entry.pinned ? "取消置顶" : "置顶此对话";
        if (entry.spaceKind == RecentSpacesStore.SpaceKind.LOCAL) {
            final String localSessionId = resolveLocalSessionIdFromEntry(entry);
            String[] localLabels = new String[]{
                    pinActionLabel,
                    "重命名对话",
                    "清空聊天记录",
                    "删除此对话",
                    "新开随身对话"
            };
            showThemedDialog(createThemedDialogBuilder()
                    .setTitle(cleanTitle)
                    .setItems(localLabels, (d, which) -> {
                        if (which == 0) {
                            boolean nextPinned = !entry.pinned;
                            setSpaceExplicitlyUnpinned(entry.spaceId, !nextPinned);
                            store.setPinned(entry.spaceId, nextPinned);
                            toast(nextPinned ? "已置顶到列表顶部" : "已取消置顶");
                            refreshRedesignChromeAndPages();
                        } else if (which == 1) {
                            showRenameLocalSessionDialog(localSessionId, cleanTitle);
                        } else if (which == 2) {
                            confirmAndClearLocalSessionMessages(localSessionId, cleanTitle);
                        } else if (which == 3) {
                            confirmAndDeleteLocalSession(localSessionId, cleanTitle, null);
                        } else if (which == 4) {
                            createAndSwitchNewSession();
                        }
                    })
                    .setNegativeButton("取消", null));
            return;
        }

        List<String> labels = new ArrayList<>();
        labels.add(pinActionLabel);
        labels.add("新开随身对话");
        labels.add("从最近列表移除");
        showThemedDialog(createThemedDialogBuilder()
                .setTitle(cleanTitle)
                .setItems(labels.toArray(new String[0]), (d, which) -> {
                    if (which == 0) {
                        boolean nextPinned = !entry.pinned;
                        setSpaceExplicitlyUnpinned(entry.spaceId, !nextPinned);
                        store.setPinned(entry.spaceId, nextPinned);
                        toast(nextPinned ? "已置顶到列表顶部" : "已取消置顶");
                        refreshRedesignChromeAndPages();
                    } else if (which == 1) {
                        createAndSwitchNewSession();
                    } else if (which == 2) {
                        store.remove(entry.spaceId);
                        toast("已从最近列表移除");
                        refreshRedesignChromeAndPages();
                    }
                })
                .setNegativeButton("取消", null));
    }

    private int countActivePocketItems() {
        int count = 0;
        try {
            JSONArray pocket = DualMemoryVault.loadPocketItems(this, false);
            for (int i = 0; i < pocket.length(); i++) {
                JSONObject item = pocket.optJSONObject(i);
                if (item != null && "active".equals(item.optString("status", "active"))) {
                    count++;
                }
            }
        } catch (Throwable ignored) {}
        return count;
    }

    private MobileRedesignViews.Callbacks createRedesignCallbacks() {
        return new MobileRedesignViews.Callbacks() {
            @Override public void onSelectNavTab(String tabId) { switchMainNavTab(tabId); }
            @Override public void onBgStealthTrial() { showWirelessPairingStepWizard(); }
            @Override public void onBgStealthPause() {
                if (bgVirtualDisplayTaskActive || CommandCoordinator.isAgentLoopRunning()) {
                    bgVirtualDisplayTaskActive = false;
                    CommandCoordinator.requestEmergencyStop(MainActivity.this, "已手动暂停后台小窗任务");
                    toast("已暂停当前后台任务");
                    refreshRedesignChromeAndPages();
                } else if (ShizukuCompatHub.isHubAlive() || PrivilegeExecutor.getActiveBgDisplayId() > 0) {
                    toast("后台小窗当前待命中，可在此管理或关闭");
                    showBgDisplayRunningStatusDialog();
                } else {
                    toast("当前没有正在运行的后台任务");
                }
            }
            @Override public void onQuickChipOcr() { launchUnifiedCameraEntry(true); }
            @Override public void onQuickChipPocket() { showPocketManagerDialog(); }
            @Override public void onQuickChipPrivacy() { showPrivacyAndStealthDialog(); }
            @Override public void onQuickChipRepeatLast() { triggerRepeatLastHabitOrPrompt(); }
            @Override public void onMessagesFilterChanged(String filterKey) {
                activeMessagesFilter = filterKey != null ? filterKey : QuickSpaceSwitcherSheet.FILTER_ALL;
                refreshRedesignChromeAndPages();
            }
            @Override public void onMessagesSearchChanged(String query) {
                activeMessagesSearchQuery = query != null ? query : "";
                refreshRedesignChromeAndPages();
            }
            @Override public void onMessagesNewClicked() {
                showMessagesNewMenuDialog();
            }
            @Override public void onMessagesSpaceClicked(RecentSpacesStore.SpaceEntry entry) {
                openSpaceEntryInSingleCanvas(entry);
            }
            @Override public void onMessagesSpaceLongClicked(RecentSpacesStore.SpaceEntry entry) {
                showSpaceLongPressMenuDialog(entry);
            }
            @Override public void onRoomsSegmentChanged(String segment) {
                activeRoomsSegment = MobileRedesignViews.ROOMS_SEG_DIRECT.equals(segment)
                        ? MobileRedesignViews.ROOMS_SEG_DIRECT
                        : MobileRedesignViews.ROOMS_SEG_GROUPS;
                refreshRedesignChromeAndPages();
                warmupAllSpacesInBackgroundAsync(true);
            }
            @Override public void onDirectHostSelected(String hostId) {
                activeDirectHostId = hostId != null ? hostId : "codex";
                // 绝不清空其他宿主的独立分桶缓存！直接先读对应分桶热缓存，后台再静默刷新
                String pk = currentPairKey();
                cachedDirectTargets = !pk.isEmpty()
                        ? RecentSpacesStore.global(MainActivity.this).loadHostTargets(pk, activeDirectHostId)
                        : Collections.emptyList();
                directTargetsExpanded = false;
                directTargetsError = "";
                refreshRedesignChromeAndPages();
                fetchDirectTargetsForTabAsync(activeDirectHostId);
            }
            @Override public void onRefreshRoomsData() {
                warmupAllSpacesInBackgroundAsync(true);
            }
            @Override public void onOpenAllRoom() {
                openProjectRoomDirect(ExoHostProfileStore.getActiveHost(MainActivity.this), "@all", false);
            }
            @Override public void onOpenProjectRoom(ProjectRoomClient.Project project) {
                if (project == null) {
                    onOpenAllRoom();
                    return;
                }
                openProjectRoomDirect(ExoHostProfileStore.getActiveHost(MainActivity.this), project.dir, true);
            }
            @Override public void onOpenDirectConversation(String hostId, RemoteCodexChat.Target target) {
                showDesktopPane(ExoHostProfileStore.getActiveHost(MainActivity.this), hostId, target);
            }
            @Override public void onToggleExpandDirectTargets() {
                directTargetsExpanded = !directTargetsExpanded;
                refreshRedesignChromeAndPages();
            }
            @Override public void onOpenTurnReplyInbox() {
                startActivity(TurnReplyAlerts.open(MainActivity.this, ""));
            }
            @Override public void onToggleFloatingCapsule() { toggleFloatingCapsuleFromUi(); }
            @Override public void onOpenNotificationHubAndScheduler() { showNotificationHubAndSchedulerDialog(); }
            @Override public void onOpenQuickScenes() { showQuickScenesDialog(); }
            @Override public void onOpenMemoryManager() { showMemoryManagerDialog(); }
            @Override public void onOpenDesktopFiles() { showDesktopFilesBrowserDialog(); }
            @Override public void onOpenDesktopReports() {
                startActivity(new Intent(MainActivity.this, DesktopReportActivity.class));
            }
            @Override public void onOpenPairConnect() { showPairConnectDialog(); }
            @Override public void onOpenModelAndApi() { showModelAndApiDialog(); }
            @Override public void onOpenHostSwitcher() { showAgentHostSwitcherDialog(); }
            @Override public void onOpenAboutAndUpdate() { showAboutAndUpdateDialog(); }
            @Override public void onOpenDeveloperOptions() { showDeveloperOptionsDialog(); }
            @Override public void onCheckPairedUpdateDirect() { PairedUpdate.show(MainActivity.this); }
            @Override public void onTriggerAvailablePairedUpdate(PairedUpdate.Manifest manifest) {
                ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(MainActivity.this);
                if (host != null && manifest != null && manifest.newer()) {
                    PairedUpdate.showAutoInstall(MainActivity.this, host, manifest);
                } else {
                    PairedUpdate.show(MainActivity.this);
                }
            }
            @Override public void onOpenBackupManage() { showBackupManageDialog(); }
            @Override public void onOpenDeviceHealth() { showDeviceHealthDialog(); }
            @Override public void onOpenAuditLogs() { showAuditLogs(); }
            @Override public void onOpenSettingsDialog() { showSettingsDialog(); }
            @Override public void onOpenExternalWebBookmark() { showExternalWebBookmarkDialog(); }
            @Override public void onToggleLightDark() {
                ThemeManager.toggleLightDark(MainActivity.this);
                applyTheme();
                toast(theme.isDark ? "已切换为墨绿深色" : "已切换为暖纸白亮色");
            }
            @Override public void onToggleAccessMode(boolean enableFullAccess) {
                applyAccessModeSelectionAsync(enableFullAccess
                        ? HarnessV2Contracts.AccessMode.FULL_ACCESS
                        : HarnessV2Contracts.AccessMode.STANDARD);
            }
            @Override public void onSelectExoRouteMode(String routeMode) {
                applyExoRouteModeSelection(routeMode);
            }
            @Override public void onSelectTtsMode(String ttsMode) {
                applyTtsModeSelection(ttsMode);
            }
        };
    }

    /**
     * 连线成功与 onResume 时后台静默并发预热：
     * 1. 拉取群列表写入 RecentSpacesStore.saveRoomProjects(pairKey, ...)；
     * 2. 分别拉取 antigravity / codex / dsh 三个宿主的原会话列表并独立分桶写入 saveHostTargets(pairKey, hostId, ...)；
     * 绝不因切换某一个软件而清空其他软件的缓存！
     */
    void warmupAllSpacesInBackgroundAsync(boolean force) {
        if (offlineDemoController.isActive() || AutoStealthGuard.isLevel1ManualStealthActive(this)) return;
        final ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(this);
        if (host == null || !host.hasAnyEndpoint()) return;
        long now = System.currentTimeMillis();
        if (!force && (now - lastBackgroundWarmupMs) < 15_000L) {
            return;
        }
        lastBackgroundWarmupMs = now;
        fetchRoomsProjectsForTabAsync();
        for (final String hid : MobileRedesignViews.DIRECT_HOST_IDS) {
            fetchDirectTargetsIntoBucketAsync(host, hid);
        }
    }

    private void fetchDirectTargetsIntoBucketAsync(final ExoHostProfileStore.HostProfile host, final String hostId) {
        if (host == null || hostId == null || hostId.isEmpty()) return;
        final String pk = RemoteTurnStore.pairKey(host);
        AppExecutors.runIo(() -> {
            try {
                List<RemoteCodexChat.Target> list = new RemoteCodexChat(getApplicationContext(), host).list(hostId);
                RecentSpacesStore store = RecentSpacesStore.global(getApplicationContext());
                store.saveHostTargets(pk, hostId, list);
                for (RemoteCodexChat.Target t : list) {
                    if (t == null || t.session.isEmpty()) continue;
                    String sid = RecentSpacesStore.directSpaceId(pk, t.hostId, t.session);
                    RecentSpacesStore.SpaceEntry existing = store.getSpace(sid);
                    if (existing != null) {
                        String nextPreview = resolveDirectTargetBestPreview(pk, t);
                        store.updateLiveStatus(
                                sid,
                                !nextPreview.isEmpty() ? nextPreview : existing.subtitle,
                                existing.unreadCount,
                                t.isRunning(),
                                t.isWaiting(),
                                t.updatedAtMs);
                    }
                }
                runOnUiThread(() -> {
                    if (isFinishing() || isDestroyed()) return;
                    if (hostId.equals(activeDirectHostId)) {
                        cachedDirectTargets = list;
                    }
                    syncUnifiedSessionsSnapshotToCoordinator();
                    refreshRedesignChromeAndPages();
                });
            } catch (Throwable ignored) {}
        });
    }

    private void fetchRoomsProjectsForTabAsync() {
        final ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(this);
        if (host == null || !host.hasAnyEndpoint()) {
            roomsProjectsLoading = false;
            roomsProjectsError = "";
            cachedRoomProjects = Collections.emptyList();
            refreshRedesignChromeAndPages();
            return;
        }
        final String pk = RemoteTurnStore.pairKey(host);
        final int gen = roomsFetchGen.incrementAndGet();
        roomsProjectsLoading = true;
        roomsProjectsError = "";
        refreshRedesignChromeAndPages();
        AppExecutors.runIo(() -> {
            List<ProjectRoomClient.Project> list = Collections.emptyList();
            String err = "";
            try {
                list = new ProjectRoomClient(getApplicationContext(), host).loadProjects();
                RecentSpacesStore store = RecentSpacesStore.global(getApplicationContext());
                store.saveRoomProjects(pk, list);
                for (ProjectRoomClient.Project p : list) {
                    if (p == null || p.dir.isEmpty()) continue;
                    boolean isGlobal = "@all".equals(p.dir);
                    String sid = isGlobal
                            ? RecentSpacesStore.globalRoomSpaceId(pk)
                            : RecentSpacesStore.roomSpaceId(pk, p.dir);
                    store.upsertSpace(RecentSpacesStore.SpaceEntry.builder(
                                    sid, isGlobal ? RecentSpacesStore.SpaceKind.GLOBAL_ROOM : RecentSpacesStore.SpaceKind.PROJECT_ROOM)
                            .pairKey(pk)
                            .workspaceDir(p.dir)
                            .title(MobileRedesignViews.sanitizeRoomTitle(p))
                            .subtitle(!p.lastPreview.isEmpty() ? p.lastPreview
                                    : (p.memberCount > 0 ? p.memberCount + " 位成员 · 群聊" : "点击进入群聊"))
                            .unreadCount(p.unreadCount)
                            .lastActivityMs(p.lastAtMs)
                            .build());
                }
            } catch (Exception e) {
                err = e instanceof IllegalStateException && e.getMessage() != null
                        ? e.getMessage()
                        : "当前暂未连通电脑，可先点「去连接电脑」或先用随身助理聊。";
            }
            final List<ProjectRoomClient.Project> finalList = list;
            final String finalErr = err;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || gen != roomsFetchGen.get()) return;
                roomsProjectsLoading = false;
                roomsProjectsError = finalErr;
                if (finalErr.isEmpty()) {
                    cachedRoomProjects = finalList;
                    syncUnifiedSessionsSnapshotToCoordinator();
                }
                refreshRedesignChromeAndPages();
            });
        });
    }

    private void fetchDirectTargetsForTabAsync(final String hostId) {
        final ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(this);
        if (host == null || !host.hasAnyEndpoint()) {
            directTargetsLoading = false;
            directTargetsError = "";
            cachedDirectTargets = Collections.emptyList();
            refreshRedesignChromeAndPages();
            return;
        }
        final String pk = RemoteTurnStore.pairKey(host);
        final int gen = directFetchGen.incrementAndGet();
        directTargetsLoading = true;
        directTargetsError = "";
        refreshRedesignChromeAndPages();
        AppExecutors.runIo(() -> {
            List<RemoteCodexChat.Target> list = Collections.emptyList();
            String err = "";
            try {
                list = new RemoteCodexChat(getApplicationContext(), host).list(hostId);
                RecentSpacesStore.global(getApplicationContext()).saveHostTargets(pk, hostId, list);
            } catch (Exception e) {
                err = e instanceof IllegalStateException && e.getMessage() != null
                        ? e.getMessage()
                        : "暂时未能读取原会话列表，请确认电脑在线后刷新。";
            }
            final List<RemoteCodexChat.Target> finalList = list;
            final String finalErr = err;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || gen != directFetchGen.get() || !hostId.equals(activeDirectHostId)) {
                    return;
                }
                directTargetsLoading = false;
                directTargetsError = finalErr;
                if (finalErr.isEmpty()) {
                    cachedDirectTargets = finalList;
                    syncUnifiedSessionsSnapshotToCoordinator();
                }
                refreshRedesignChromeAndPages();
            });
        });
    }

    private void toggleFloatingCapsuleFromUi() {
        ConnectionStateEngine.Snapshot snap = captureCurrentConnectionSnapshot();
        if (snap.overlayBallGate == null || !snap.overlayBallGate.isReady()) {
            showOverlayPermissionPromptDialog();
            return;
        }
        if (OverlayHudManager.isShowingAny()) {
            OverlayHudManager.toggleHud(this);
            toast("已关闭悬浮球");
        } else {
            if (AutoStealthGuard.isTrueStealthActive(this)) {
                toast("当前处于隐私隐身模式，请先退出隐身再开启悬浮球");
                return;
            }
            OverlayHudManager.showCapsule(this);
            toast(OverlayHudManager.buildFloatingOrbEnabledHint());
        }
        refreshRedesignChromeAndPages();
    }

    private void showPocketManagerDialog() {
        pocketAndMemoryDialogController.showPocketManagerDialog();
    }

    private void showMemoryManagerDialog() {
        pocketAndMemoryDialogController.showMemoryManagerDialog();
    }

    void triggerRepeatLastHabitOrPrompt() {
        openLocalAssistantChat(null);
        if (lastTrackedUserPrompt != null && !lastTrackedUserPrompt.trim().isEmpty()) {
            String repeatPrompt = "照上次的来：" + lastTrackedUserPrompt.trim();
            CommandCoordinator.dispatchAsync(this, repeatPrompt, false);
            return;
        }
        List<DualMemoryVault.MemoryCard> cards = getEffectiveMemoryCardsSnapshot();
        if (!cards.isEmpty()) {
            for (DualMemoryVault.MemoryCard c : cards) {
                if (c != null && !c.stale && !c.text.isEmpty()) {
                    if (etInput != null) {
                        etInput.setText("照上次的习惯帮我处理：");
                        etInput.setSelection(etInput.getText().length());
                        etInput.requestFocus();
                    }
                    toast("已带入你的习惯前缀，继续说想办的事就行");
                    return;
                }
            }
        }
        showMemoryManagerDialog();
    }

    // ==================== F4 统一主画布与侧栏控制器接线 ====================

    private void initUnifiedHarnessShellController() {
        UnifiedHarnessShellController.LocalViewStateStore store =
                new UnifiedHarnessShellController.LocalViewStateStore(this);
        harnessShellController = new UnifiedHarnessShellController(
                store,
                new UnifiedHarnessShellController.ShellHostCallbacks() {
                    @Override
                    public void onSelectSpace(
                            HarnessV2Contracts.UnifiedSessionItem item,
                            HarnessV2Contracts.LocalViewState restoredState
                    ) {
                        if (item == null || isFinishing() || isDestroyed()) return;
                        if (syncingSpaceFromRoomDialog) {
                            syncUnifiedSessionsSnapshotToCoordinator();
                            return;
                        }
                        if (item.spaceKind == HarnessV2Contracts.SpaceKind.DIRECT_LOCAL) {
                            UniversalVoiceEngine.cancelPendingImeVoiceTakeover("switch_local_session");
                            HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(MainActivity.this);
                            if (active == null || !item.id.equals(active.id)) {
                                HarnessSessionStore.switchSession(MainActivity.this, item.id);
                                CommandCoordinator.reloadActiveSessionIntoMemory(MainActivity.this);
                                renderActiveHarnessTimeline();
                            }
                            if (activeStageMode != StageMode.LOCAL_CHAT) {
                                openLocalAssistantChat(item.id);
                            }
                            if (restoredState != null) {
                                restoreLocalViewStateIntoMainCanvas(restoredState);
                            }
                        } else if (item.spaceKind == HarnessV2Contracts.SpaceKind.DIRECT_HOST) {
                            ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(MainActivity.this);
                            RemoteCodexChat.Target matched = findCachedDirectTarget(item.hostId, item.id);
                            showDesktopPane(host, item.hostId, matched);
                        } else {
                            if (syncingSpaceFromRoomDialog) {
                                syncUnifiedSessionsSnapshotToCoordinator();
                                return;
                            }
                            ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(MainActivity.this);
                            String roomDir = !item.workspaceDir.isEmpty() ? item.workspaceDir : item.id;
                            openProjectRoomDirect(host, roomDir,
                                    item.spaceKind == HarnessV2Contracts.SpaceKind.PROJECT_ROOM);
                        }
                        syncUnifiedSessionsSnapshotToCoordinator();
                    }

                    @Override
                    public void onOpenDrawerRequested() {
                        if (syncingDrawerFromShell) return;
                        syncingDrawerFromShell = true;
                        try { openMobileDrawer(); } finally { syncingDrawerFromShell = false; }
                    }

                    @Override
                    public void onCloseDrawerRequested() {
                        if (syncingDrawerFromShell) return;
                        syncingDrawerFromShell = true;
                        try { closeMobileDrawer(); } finally { syncingDrawerFromShell = false; }
                    }

                    @Override
                    public void onSendMessageWithVersionLock(
                            String spaceId, String text, String refMessageId, String refVersionId, String threadId) {
                        if (text == null || text.trim().isEmpty()) return;
                        CommandCoordinator.dispatchAsync(MainActivity.this, text.trim(), false);
                    }

                    @Override
                    public void onRequestOfflineCatchup(String spaceId, String sinceMessageId) {
                        if (spaceId == null || spaceId.isEmpty()) return;
                        AppExecutors.runIo(() -> {
                            LocalUtilityToolPack.DesktopTransportPort port = null;
                            try {
                                ExoHostProfileStore.HostProfile activeHost =
                                        ExoHostProfileStore.getActiveHost(MainActivity.this);
                                if (PairedUpdate.hasEncryptedUpdateChannel(activeHost)) {
                                    port = LocalUtilityToolPack.pairedDesktop(
                                            MainActivity.this, activeHost, Collections.emptyList());
                                }
                            } catch (Throwable ignored) {}
                            HarnessV2Contracts.CatchupBrief brief = LocalUtilityToolPack.fetchReturnCatchup(
                                    spaceId, sinceMessageId, port, CommandCoordinator.getSharedUtilityState());
                            String md = CommandCoordinator.formatCatchupBriefMarkdown(brief);
                            runOnUiThread(() -> {
                                if (!isFinishing() && !isDestroyed()) {
                                    addSystemNote(md);
                                }
                            });
                        });
                    }

                    @Override
                    public void onRespondInlineApproval(
                            String spaceId, String approvalId, HarnessV2Contracts.ApprovalDecision decision) {
                        AccessPolicyManager.recordInlineDecision(approvalId, decision);
                        inlinePolicyApprovalLedger.confirm(approvalId, decision);
                    }

                    @Override
                    public void onJumpToCrossSessionToast(String targetSpaceId) {
                        if (targetSpaceId == null || targetSpaceId.isEmpty() || harnessShellController == null) return;
                        for (HarnessV2Contracts.UnifiedSessionItem item : buildUnifiedSessionItemsSnapshot()) {
                            if (targetSpaceId.equals(item.id)) {
                                harnessShellController.selectSpace(item);
                                return;
                            }
                        }
                    }

                    @Override
                    public void onNewLocalChatRequested() {
                        createAndSwitchNewSession();
                    }

                    @Override
                    public void onUtilityActionSelected(UnifiedSessionDrawerController.UtilityAction action) {
                        onUnifiedUtilityActionSelected(action);
                    }

                    @Override
                    public void onBackgroundStopRequested() {
                        CommandCoordinator.requestEmergencyStop(MainActivity.this, "已手动停止后台任务");
                        toast("已停止当前后台任务");
                    }
                }
        );
    }

    private void restoreOrSyncUnifiedShellSession() {
        if (harnessShellController == null) return;
        List<HarnessV2Contracts.UnifiedSessionItem> all = buildUnifiedSessionItemsSnapshot();
        HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(this);
        // 静默同步本地会话账本与草稿/滚动位，绝不在冷启动自动抢切出 Tab 0「消息」首页
        runInsideRoomDialogSpaceSync(() -> {
            if (active != null) {
                HarnessV2Contracts.LocalViewState restored =
                        harnessShellController.selectSpace(buildLocalUnifiedSessionItem(active));
                restoreLocalViewStateIntoMainCanvas(restored);
            } else if (!all.isEmpty()) {
                harnessShellController.restoreLastSession(all);
            }
        });
        syncUnifiedSessionsSnapshotToCoordinator();
    }

    private void restoreLocalViewStateIntoMainCanvas(HarnessV2Contracts.LocalViewState state) {
        if (state == null) return;
        if (etInput != null && !state.draftText.equals(etInput.getText().toString())) {
            applyingRestoredDraft = true;
            try {
                etInput.setText(state.draftText);
                etInput.setSelection(state.draftText.length());
            } finally {
                applyingRestoredDraft = false;
            }
        }
        if (scrollView != null && state.scrollOffsetPx > 0) {
            final int targetY = state.scrollOffsetPx;
            scrollView.post(() -> {
                if (scrollView != null && !isFinishing() && !isDestroyed()) {
                    scrollView.scrollTo(0, targetY);
                }
            });
        }
    }

    private void syncCurrentLocalViewStateToShell(int scrollY) {
        if (harnessShellController == null) return;
        HarnessV2Contracts.UnifiedSessionItem cur = harnessShellController.getActiveSession();
        if (cur == null || cur.spaceKind != HarnessV2Contracts.SpaceKind.DIRECT_LOCAL) return;
        String draft = etInput != null ? etInput.getText().toString() : "";
        harnessShellController.updateCurrentLocalDraftAndScroll(Math.max(0, scrollY), draft, "", "");
        RecentSpacesStore store = RecentSpacesStore.global(this);
        String sid = RecentSpacesStore.localSpaceId(cur.id);
        store.updateScroll(sid, Math.max(0, scrollY), "");
        store.updateDraft(sid, draft);
        syncUnifiedSessionsSnapshotToCoordinator();
    }

    void syncDrawerOpenToHarnessShell(boolean open) {
        if (harnessShellController == null || syncingDrawerFromShell) return;
        syncingDrawerFromShell = true;
        try {
            harnessShellController.setDrawerOpen(open);
        } finally {
            syncingDrawerFromShell = false;
        }
    }

    void onUnifiedDrawerSessionSelected(HarnessV2Contracts.UnifiedSessionItem item) {
        if (item == null) return;
        if (CommandCoordinator.isAgentLoopRunning()
                && item.spaceKind == HarnessV2Contracts.SpaceKind.DIRECT_LOCAL) {
            toast("当前有任务执行中，请稍候");
            return;
        }
        if (harnessShellController != null) {
            harnessShellController.selectSpace(item);
        }
    }

    void onUnifiedUtilityActionSelected(UnifiedSessionDrawerController.UtilityAction action) {
        if (action == null) return;
        switch (action) {
            case DESKTOP_FILES:
                showDesktopFilesBrowserDialog();
                break;
            case DEVICE_PERMISSIONS:
                showDeviceHealthDialog();
                break;
            case MORE_SETTINGS:
            default:
                showSettingsDialog();
                break;
        }
    }

    List<String> getUnifiedRecentSpaceIds() {
        return harnessShellController != null
                ? harnessShellController.getViewStateStore().loadRecentSpaceIds()
                : Collections.emptyList();
    }

    String getActiveUnifiedSpaceId() {
        if (harnessShellController != null && harnessShellController.getActiveSession() != null) {
            return harnessShellController.getActiveSession().id;
        }
        HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(this);
        return active != null ? active.id : "";
    }

    private HarnessV2Contracts.UnifiedSessionItem buildLocalUnifiedSessionItem(HarnessSessionStore.SessionMeta s) {
        String title = (s.title != null && !s.title.trim().isEmpty())
                ? s.title.trim()
                : HarnessSessionStore.DEFAULT_SESSION_TITLE;
        boolean running = HarnessSessionStore.STATUS_RUNNING.equals(s.status);
        boolean waiting = HarnessSessionStore.STATUS_WAITING_HUMAN.equals(s.status);
        HarnessV2Contracts.LiveState state = running
                ? HarnessV2Contracts.LiveState.WORKING
                : (waiting ? HarnessV2Contracts.LiveState.WAITING : HarnessV2Contracts.LiveState.REPLIED);
        return new HarnessV2Contracts.UnifiedSessionItem(
                s.id,
                HarnessV2Contracts.SpaceKind.DIRECT_LOCAL,
                "",
                title,
                running ? "正在处理" : (waiting ? "待你确认" : ""),
                "",
                state,
                waiting,
                0,
                s.updatedAt > 0 ? s.updatedAt : s.createdAt
        );
    }

    List<HarnessV2Contracts.UnifiedSessionItem> buildUnifiedSessionItemsSnapshot() {
        List<HarnessV2Contracts.UnifiedSessionItem> items = new ArrayList<>();
        List<HarnessSessionStore.SessionMeta> localSessions = HarnessSessionStore.listSessions(this);
        for (HarnessSessionStore.SessionMeta s : localSessions) {
            if (s != null && s.id != null && !s.id.isEmpty()) {
                items.add(buildLocalUnifiedSessionItem(s));
            }
        }
        boolean pcOnline = desktopConnectedCached || usbConnectedCached || remoteEngineOnlineCached
                || ExoStreamHub.isStreamConnected();
        String pk = currentPairKey();
        RecentSpacesStore store = RecentSpacesStore.global(this);
        java.util.HashSet<String> seenDirect = new java.util.HashSet<>();
        if (!pk.isEmpty()) {
            for (String hid : MobileRedesignViews.DIRECT_HOST_IDS) {
                for (RemoteCodexChat.Target t : store.loadHostTargets(pk, hid)) {
                    if (t == null || t.session == null || t.session.isEmpty()) continue;
                    if (!seenDirect.add(t.hostId + "|" + t.session)) continue;
                    HarnessV2Contracts.LiveState state = !pcOnline
                            ? HarnessV2Contracts.LiveState.OFFLINE
                            : (t.isRunning() ? HarnessV2Contracts.LiveState.WORKING
                                    : (t.isWaiting() ? HarnessV2Contracts.LiveState.WAITING : HarnessV2Contracts.LiveState.REPLIED));
                    items.add(new HarnessV2Contracts.UnifiedSessionItem(
                            t.session,
                            HarnessV2Contracts.SpaceKind.DIRECT_HOST,
                            t.hostId,
                            MobileRedesignViews.sanitizeDirectTargetTitle(t),
                            resolveDirectTargetBestPreview(pk, t),
                            t.workspace,
                            state,
                            t.isWaiting(),
                            0,
                            t.updatedAtMs
                    ));
                }
            }
        }
        if (cachedDirectTargets != null) {
            for (RemoteCodexChat.Target t : cachedDirectTargets) {
                if (t == null || t.session == null || t.session.isEmpty()) continue;
                if (!seenDirect.add(t.hostId + "|" + t.session)) continue;
                HarnessV2Contracts.LiveState state = !pcOnline
                        ? HarnessV2Contracts.LiveState.OFFLINE
                        : (t.isRunning() ? HarnessV2Contracts.LiveState.WORKING
                                : (t.isWaiting() ? HarnessV2Contracts.LiveState.WAITING : HarnessV2Contracts.LiveState.REPLIED));
                items.add(new HarnessV2Contracts.UnifiedSessionItem(
                        t.session,
                        HarnessV2Contracts.SpaceKind.DIRECT_HOST,
                        t.hostId,
                        MobileRedesignViews.sanitizeDirectTargetTitle(t),
                        resolveDirectTargetBestPreview(pk, t),
                        t.workspace,
                        state,
                        t.isWaiting(),
                        0,
                        t.updatedAtMs
                ));
            }
        }
        List<ProjectRoomClient.Project> rooms = !pk.isEmpty() ? store.loadRoomProjects(pk) : Collections.emptyList();
        if ((rooms == null || rooms.isEmpty()) && cachedRoomProjects != null) {
            rooms = cachedRoomProjects;
        }
        if (rooms != null) {
            for (ProjectRoomClient.Project p : rooms) {
                if (p == null || p.dir == null || p.dir.isEmpty()) continue;
                boolean isGlobal = "@all".equals(p.dir);
                boolean isCustomGroup = p.isCustomGroup;
                String sub = !pcOnline
                        ? "电脑离线"
                        : (!p.lastPreview.isEmpty()
                            ? MarkdownRenderer.toPlainSummary(p.lastPreview)
                            : (isGlobal ? "全员协作大群" : (isCustomGroup ? "自建群聊" : "项目小群")));
                items.add(new HarnessV2Contracts.UnifiedSessionItem(
                        p.dir,
                        isGlobal ? HarnessV2Contracts.SpaceKind.GLOBAL_ROOM : HarnessV2Contracts.SpaceKind.PROJECT_ROOM,
                        "",
                        MobileRedesignViews.sanitizeRoomTitle(p),
                        sub,
                        p.dir,
                        pcOnline ? HarnessV2Contracts.LiveState.REPLIED : HarnessV2Contracts.LiveState.OFFLINE,
                        false,
                        p.unreadCount,
                        p.lastAtMs > 0 ? p.lastAtMs : 1L
                ));
            }
        }
        return items;
    }

    private void syncUnifiedSessionsSnapshotToCoordinator() {
        List<HarnessV2Contracts.UnifiedSessionItem> all = buildUnifiedSessionItemsSnapshot();
        HarnessV2Contracts.LocalViewState activeState = null;
        if (harnessShellController != null && harnessShellController.getActiveSession() != null) {
            activeState = harnessShellController.getViewStateStore()
                    .loadViewState(harnessShellController.getActiveSession().id);
        }
        CommandCoordinator.updateUnifiedSessionsSnapshot(all, activeState);
    }

    private RemoteCodexChat.Target findCachedDirectTarget(String hostId, String sessionId) {
        if (sessionId == null || sessionId.isEmpty()) return null;
        String pk = currentPairKey();
        if (!pk.isEmpty()) {
            RecentSpacesStore store = RecentSpacesStore.global(this);
            if (hostId != null && !hostId.isEmpty()) {
                for (RemoteCodexChat.Target t : store.loadHostTargets(pk, hostId)) {
                    if (t != null && sessionId.equals(t.session)) return t;
                }
            } else {
                for (String hid : MobileRedesignViews.DIRECT_HOST_IDS) {
                    for (RemoteCodexChat.Target t : store.loadHostTargets(pk, hid)) {
                        if (t != null && sessionId.equals(t.session)) return t;
                    }
                }
            }
        }
        if (cachedDirectTargets != null) {
            for (RemoteCodexChat.Target t : cachedDirectTargets) {
                if (t != null && sessionId.equals(t.session)
                        && (hostId == null || hostId.isEmpty() || hostId.equals(t.hostId))) {
                    return t;
                }
            }
        }
        return null;
    }

    ThemeManager currentTheme() {
        return theme != null ? theme : ThemeManager.load(this);
    }

    void addFlexBtnHelper(LinearLayout row, String label, String bgHex, String fgHex, View.OnClickListener onClick) {
        addFlexBtn(row, label, bgHex, fgHex, onClick);
    }

    void refreshModelSpinnerBridge() {
        if (pendingPreserveRouteAfterModelSave) {
            pendingPreserveRouteAfterModelSave = false;
            boolean hasPairedDesktop = ExoHostProfileStore.hasAnyConfiguredHost(this)
                    || ConfigManager.isExoPaired(this);
            String desired = resolveRouteModeAfterSavingLocalKey(routeModeBeforeModelDialog, hasPairedDesktop);
            String current = MobileRedesignViews.normalizeRouteModeKey(ConfigManager.getExoRouteMode(this));
            if (!desired.equals(current)) {
                ConfigManager.setExoRouteMode(this, desired);
            }
        }
        refreshModelSpinner();
    }

    void notifyEngineChannelSuccess(String channelUsed) {
        applyEngineChannelSuccess(channelUsed);
    }

    void openPairConnectDialog() {
        showPairConnectDialog();
    }

    void openModelAndApiDialog() {
        showModelAndApiDialog();
    }

    void openAgentHostSwitcherDialog() {
        showAgentHostSwitcherDialog();
    }

    void openSettingsDialogBridge() {
        showSettingsDialog();
    }

    void openSessionManagerDialog() {
        showSessionManagerDialog();
    }

    void disposeConversationStateForHost(ExoHostProfileStore.HostProfile host) {
        RemoteConversationState removed = conversationStates.remove(RemoteTurnStore.pairKey(host));
        if (removed != null) removed.dispose();
    }

    int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
