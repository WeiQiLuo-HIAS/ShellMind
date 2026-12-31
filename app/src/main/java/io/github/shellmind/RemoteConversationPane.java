package io.github.shellmind;

import android.app.Activity;
import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.text.InputType;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.view.ViewTreeObserver;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.lang.ref.WeakReference;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Date;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;

import static io.github.shellmind.RemoteCodexChat.*;

/**
 * 现代多模态远程会话 Harness：
 * 支持零延迟乐观消息气泡、实时思考活态与自适应受控轮询、增量气泡更新保住文本选区、
 * 多观察者远端图片加载防灰块、亮暗双态主题化圆角弹窗，以及防抢焦的「有新消息」悬浮回底胶囊。
 */
final class RemoteConversationPane {

    /** 增量气泡差分快照（纯 JVM 可单测）。 */
    static final class RowSnapshot {
        final String key;
        final String fingerprint;

        RowSnapshot(String key, String fingerprint) {
            this.key = key == null ? "" : key;
            this.fingerprint = fingerprint == null ? "" : fingerprint;
        }
    }

    enum RowActionKind {
        REUSE,
        REPLACE,
        INSERT
    }

    static final class RowAction {
        final RowActionKind kind;
        final String key;
        final int nextIndex;

        RowAction(RowActionKind kind, String key, int nextIndex) {
            this.kind = kind;
            this.key = key;
            this.nextIndex = nextIndex;
        }
    }

    static final class TimelineDiffPlan {
        final List<RowAction> actions;
        final Set<String> removedKeys;
        final int reusedCount;
        final int replacedCount;
        final int insertedCount;

        TimelineDiffPlan(List<RowAction> actions, Set<String> removedKeys,
                         int reusedCount, int replacedCount, int insertedCount) {
            this.actions = Collections.unmodifiableList(actions);
            this.removedKeys = Collections.unmodifiableSet(removedKeys);
            this.reusedCount = reusedCount;
            this.replacedCount = replacedCount;
            this.insertedCount = insertedCount;
        }
    }

    /** 按稳定 rowKey 差分，确保仅变动的单行重建，未变气泡原地保留（保住文本选区与已加载图片）。 */
    static TimelineDiffPlan computeIncrementalPlan(List<RowSnapshot> previous, List<RowSnapshot> next) {
        Map<String, String> prevMap = new LinkedHashMap<>();
        if (previous != null) {
            for (RowSnapshot snap : previous) {
                if (snap != null && !snap.key.isEmpty()) {
                    prevMap.put(snap.key, snap.fingerprint);
                }
            }
        }
        List<RowAction> actions = new ArrayList<>();
        Set<String> nextKeys = new LinkedHashSet<>();
        int reused = 0, replaced = 0, inserted = 0;
        if (next != null) {
            for (int i = 0; i < next.size(); i++) {
                RowSnapshot cur = next.get(i);
                if (cur == null || cur.key.isEmpty()) continue;
                nextKeys.add(cur.key);
                String oldFp = prevMap.get(cur.key);
                if (oldFp == null) {
                    actions.add(new RowAction(RowActionKind.INSERT, cur.key, i));
                    inserted++;
                } else if (oldFp.equals(cur.fingerprint)) {
                    actions.add(new RowAction(RowActionKind.REUSE, cur.key, i));
                    reused++;
                } else {
                    actions.add(new RowAction(RowActionKind.REPLACE, cur.key, i));
                    replaced++;
                }
            }
        }
        Set<String> removed = new LinkedHashSet<>();
        for (String oldKey : prevMap.keySet()) {
            if (!nextKeys.contains(oldKey)) {
                removed.add(oldKey);
            }
        }
        return new TimelineDiffPlan(actions, removed, reused, replaced, inserted);
    }

    /**
     * 多观察者远端媒体加载协调器（纯 JVM 可单测）：
     * 同一 mediaToken 在下载期间若视图重建或被多处绑定，所有新观察者都会入队并在下载完成后全部收到回调，
     * 根治旧版 ConcurrentHashMap.newKeySet() 丢弃新观察者导致的远端图片永久灰块。
     */
    static final class MediaObserverRegistry<T> {
        private final Map<String, List<T>> inFlight = new HashMap<>();

        synchronized boolean register(String token, T observer) {
            if (token == null || token.isEmpty() || observer == null) return false;
            List<T> list = inFlight.get(token);
            if (list == null) {
                list = new ArrayList<>();
                list.add(observer);
                inFlight.put(token, list);
                return true;
            }
            list.add(observer);
            return false;
        }

        synchronized List<T> completeAndDrain(String token) {
            if (token == null || token.isEmpty()) return Collections.emptyList();
            List<T> removed = inFlight.remove(token);
            return removed == null ? Collections.emptyList() : new ArrayList<>(removed);
        }

        synchronized void failAndClear(String token) {
            if (token == null || token.isEmpty()) return;
            inFlight.remove(token);
        }

        synchronized int pendingObserverCount(String token) {
            List<T> list = token == null ? null : inFlight.get(token);
            return list == null ? 0 : list.size();
        }

        synchronized void clearAll() {
            inFlight.clear();
        }
    }

    /** 聊天内 1 步跨会话/群快速切换回调。 */
    interface QuickSwitcherCallback {
        void onSwitchSpace(RecentSpacesStore.SpaceEntry entry);
        default void onLongPressSpace(RecentSpacesStore.SpaceEntry entry) {}
        default void onReturnToInbox() {}
        default void onNewLocalChat() {}
        default void onManageLocalSessions() {}
        default void onCreateTopicRoom() {}
        default void onOpenToolbox() {}
        default void onOpenRightDrawer() {}
    }

    /**
     * 单调递增 loadEpoch + pendingReload 脏标志协调器（纯 JVM 可单测）：
     * - 发送成功回调触发 load(false, true) 时若已有在途拉取，绝不直接 return 丢弃，而是标 pendingReload = true；
     * - 在途拉取结束瞬间自动补拉一轮；
     * - 丢弃任何 reqEpoch < loadEpoch 的过期快照，彻底杜绝旧响应覆盖新消息。
     */
    static final class ReloadCoordinator {
        private int loadEpoch = 0;
        private boolean loading = false;
        private boolean pendingReload = false;
        private boolean pendingManual = false;

        synchronized int bumpEpoch() {
            loadEpoch++;
            loading = false;
            pendingReload = false;
            pendingManual = false;
            return loadEpoch;
        }

        synchronized int currentEpoch() {
            return loadEpoch;
        }

        synchronized boolean isLoading() {
            return loading;
        }

        synchronized boolean hasPendingReload() {
            return pendingReload;
        }

        /**
         * 尝试启动拉取。返回 >= 0 的 reqEpoch 表示允许立即发请求；返回 -1 表示当前在途已排队挂起。
         */
        synchronized int tryBeginLoad(boolean earlier, boolean manual) {
            if (loading) {
                if (!earlier) {
                    pendingReload = true;
                    pendingManual = pendingManual || manual;
                }
                return -1;
            }
            loading = true;
            return loadEpoch;
        }

        synchronized boolean isEpochCurrent(int reqEpoch) {
            return reqEpoch == loadEpoch;
        }

        /**
         * 结束一次在途拉取，返回 true 表示期间收到过新的刷新请求，需立即补拉一轮最新消息。
         */
        synchronized boolean finishLoadAndShouldReplay(int reqEpoch) {
            if (reqEpoch != loadEpoch) {
                return false;
            }
            loading = false;
            if (pendingReload) {
                pendingReload = false;
                return true;
            }
            return false;
        }

        synchronized boolean consumePendingManual() {
            boolean m = pendingManual;
            pendingManual = false;
            return m;
        }
    }

    /** 仅当确实有活跃的 session 实时推送通道时才允许放宽 HTTP 兜底轮询频率，杜绝伪降频。 */
    static boolean shouldSlowDownFallbackPoll(boolean streamConnected, boolean hasActiveSessionPush) {
        return streamConnected && hasActiveSessionPush;
    }

    /** 轮询生命周期只绑定“已挂载可见且宿主 Activity 在前台”，绝不被软键盘/选图器导致的 hasWindowFocus=false 掐断。 */
    static boolean shouldPollRemoteSession(boolean active, boolean hostResumed) {
        return active && hostResumed;
    }

    /** E2EE 实时流在线时降低 HTTP 兜底轮询频率；流断开时回退正常轮询间隔。 */
    static long computeAdaptivePollDelayMs(long baseDelayMs, boolean streamOnline, boolean hasThinkingTurn) {
        long safeBase = Math.max(1000L, baseDelayMs);
        if (!streamOnline) return safeBase;
        return hasThinkingTurn
                ? Math.max(safeBase * 3L, 8_000L)
                : Math.max(safeBase * 3L, 20_000L);
    }

    /**
     * 合并来自列表或历史分页的 runState：
     * - 传入 UNKNOWN 时绝不覆盖已有确定状态（如 RUNNING / WAITING / IDLE），仅当当前为空或本就 UNKNOWN 时记录；
     * - 传入确定状态（非空且非 UNKNOWN）时直接更新。
     */
    static String mergeCatalogRunState(String currentRunState, String incomingRunState) {
        String cur = cleanText(currentRunState);
        String inc = cleanText(incomingRunState);
        if (inc.isEmpty()) return cur;
        if (isUnknownState(inc)) {
            return (cur.isEmpty() || isUnknownState(cur)) ? inc : cur;
        }
        return inc;
    }

    /**
     * 实时解析聊天顶栏状态词（纯 JVM 可单测）：
     * - 本地有思考中回合 -> 「思考中」；
     * - 收到最终回复 final_answer 且 hostBusy=false -> 立即切回「空闲」，绝不继续卡「运行中」；
     * - 其余场景结合 hostBusy、最新会话列表状态与待确认态准确展示，绝不拼接目录名。
     */
    static String resolveLiveHeaderStateWord(
            Target target,
            boolean thinking,
            boolean hostBusy,
            boolean historyLoaded,
            String latestCatalogRunState,
            Collection<Message> serverMessages
    ) {
        if (thinking) return "思考中";
        Message lastNonPending = null;
        if (serverMessages != null) {
            for (Message m : serverMessages) {
                if (m != null && !m.pendingSync) {
                    lastNonPending = m;
                }
            }
        }
        boolean tailIsFinalAnswer = lastNonPending != null
                && "assistant".equals(lastNonPending.role)
                && "final_answer".equals(lastNonPending.phase);
        if (tailIsFinalAnswer && !hostBusy) {
            return "空闲";
        }
        if (hostBusy) {
            return "思考中";
        }
        String effectiveRunState = (latestCatalogRunState != null && !latestCatalogRunState.trim().isEmpty())
                ? latestCatalogRunState
                : (target != null ? target.runState : "");
        if (isWaitingState(effectiveRunState)) {
            return "待确认";
        }
        if (!tailIsFinalAnswer && isRunningState(effectiveRunState)) {
            return "运行中";
        }
        if (!tailIsFinalAnswer && isUnknownState(effectiveRunState)) {
            return "待核实";
        }
        return historyLoaded ? "空闲" : formatStateLabel(effectiveRunState);
    }

    static String buildLiveHeaderSubtitle(Target target, String stateWord) {
        if (target == null) return "";
        String word = cleanText(stateWord).isEmpty() ? "空闲" : cleanText(stateWord);
        return word + " · " + target.hostName();
    }

    static final class ImageTileLayoutSpec {
        final int widthPx;
        final int heightPx;
        final boolean useFitCenter;

        ImageTileLayoutSpec(int widthPx, int heightPx, boolean useFitCenter) {
            this.widthPx = widthPx;
            this.heightPx = heightPx;
            this.useFitCenter = useFitCenter;
        }
    }

    /**
     * 按解码后图片的真实宽高比计算单图气泡外框尺寸与缩放模式（纯 JVM 可单测）：
     * - 宽范围：120dp ~ 238dp；高范围：56dp ~ 240dp；
     * - 横宽比 > 1.8（超宽横幅截图）或竖长比 > 2.0（长截屏）：使用 FIT_CENTER 零裁切；
     * - 正常比例图片（0.5 ~ 1.8）：保持 CENTER_CROP 并贴合真实比例显示。
     */
    static ImageTileLayoutSpec computeSingleImageTileLayout(int bmpWidth, int bmpHeight, float density) {
        float d = density > 0f ? density : 1f;
        int minW = Math.round(120 * d);
        int maxW = Math.round(238 * d);
        int minH = Math.round(56 * d);
        int maxH = Math.round(240 * d);
        if (bmpWidth <= 0 || bmpHeight <= 0) {
            return new ImageTileLayoutSpec(Math.round(224 * d), Math.round(168 * d), false);
        }
        float aspect = (float) bmpWidth / (float) bmpHeight;
        boolean ultraWide = aspect > 1.8f;
        boolean ultraTall = (1.0f / aspect) > 2.0f;
        boolean useFitCenter = ultraWide || ultraTall;
        int targetW;
        int targetH;
        if (aspect >= 1.0f) {
            targetW = maxW;
            targetH = Math.max(minH, Math.min(maxH, Math.round(targetW / aspect)));
        } else {
            targetH = maxH;
            targetW = Math.max(minW, Math.min(maxW, Math.round(targetH * aspect)));
        }
        return new ImageTileLayoutSpec(targetW, targetH, useFitCenter);
    }

    /** 多图网格（2+张）对极端宽高比图片（>2.4:1 或 <1:2.4）自动切换 FIT_CENTER，避免字迹糊成色块。 */
    static boolean shouldUseFitCenterForMultiGrid(int bmpWidth, int bmpHeight) {
        if (bmpWidth <= 0 || bmpHeight <= 0) return false;
        float aspect = (float) bmpWidth / (float) bmpHeight;
        return aspect > 2.4f || aspect < (1.0f / 2.4f);
    }

    /**
     * 收到 preview.updated 广播时判断是否应刷新顶部「电脑推送」横条（纯 JVM 可单测）：
     * 无绑定目录、当前已处全机聚合模式、广播无目录或匹配当前目录时均立即刷新。
     */
    static boolean shouldRefreshOnPreviewPush(
            Target currentTarget,
            String pushedWorkspaceDir,
            boolean globalPreviewMode
    ) {
        if (currentTarget == null) return false;
        if (globalPreviewMode) return true;
        if (!PushedPreviewLauncher.isRealWorkspaceDir(currentTarget.workspace)) return true;
        String cleanWs = cleanText(pushedWorkspaceDir);
        return cleanWs.isEmpty() || ProjectRoomClient.sameWorkspaceDir(currentTarget.workspace, cleanWs);
    }

    private static final class ImageBindObserver {
        final WeakReference<FrameLayout> frameRef;
        final WeakReference<View> placeholderRef;
        final WeakReference<ImageView> viewRef;
        final String cacheKey;
        final int reqPx;
        final int revision;
        final Target target;
        final boolean isSingleTile;

        ImageBindObserver(
                FrameLayout frame,
                View placeholder,
                ImageView view,
                String cacheKey,
                int reqPx,
                int revision,
                Target target,
                boolean isSingleTile
        ) {
            this.frameRef = new WeakReference<>(frame);
            this.placeholderRef = new WeakReference<>(placeholder);
            this.viewRef = new WeakReference<>(view);
            this.cacheKey = cacheKey;
            this.reqPx = reqPx;
            this.revision = revision;
            this.target = target;
            this.isSingleTile = isSingleTile;
        }
    }

    private static final class BoundTimelineRow {
        final String key;
        final String fingerprint;
        final View view;

        BoundTimelineRow(String key, String fingerprint, View view) {
            this.key = key;
            this.fingerprint = fingerprint;
            this.view = view;
        }
    }

    private final Activity app;
    private final ExoHostProfileStore.HostProfile computer;
    private final RemoteCodexChat client;
    private final RemoteConversationState state;
    private final RemoteAttachmentStore attachmentStore;
    private final Set<String> inFlightFileDownloads = Collections.synchronizedSet(new java.util.HashSet<>());
    private final RecentSpacesStore recentSpaces;
    private final String pairKey;
    private final ThemeManager theme;
    private final Dialog screen;
    private final ReloadCoordinator reloadCoordinator = new ReloadCoordinator();
    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService pollExecutor = Executors.newSingleThreadExecutor(r -> {
        Thread th = new Thread(r, "sm-remote-poll");
        th.setDaemon(true);
        return th;
    });
    private final ExecutorService mediaPool = Executors.newFixedThreadPool(2, r -> {
        Thread th = new Thread(r, "sm-remote-media");
        th.setDaemon(true);
        return th;
    });
    private final LruCache<String, Bitmap> thumbCache = new LruCache<>(24);
    private final MediaObserverRegistry<ImageBindObserver> mediaObservers = new MediaObserverRegistry<>();

    private final LinearLayout root, menu, drawer, threads, timeline, previewStrip, bannerRow, emptyBox;
    private final HorizontalScrollView previewScroll;
    private final TextView name, summary, subtitle, bannerText, jumpToBottom, emptyTitle, emptySub;
    private final View headerStatusDot, shade, moreBadgeDot;
    private final TextView older;
    private final Button send;
    private final FrameLayout leftNavBtnHost;
    private final TextView closeBtn;
    private final FrameLayout attach;
    private final ScrollView history;
    private final EditText filter, input;
    private final boolean wide;
    private int cachedTurnCount;
    private int cachedPendingTurnCount;
    private boolean initialHistoryLoaded;
    private String currentCatalogRunState = "";

    private final Map<String, String> labels = new HashMap<>();
    private final LinkedHashMap<String, Message> messages = new LinkedHashMap<>();
    private final Map<String, BoundTimelineRow> boundTimelineRows = new LinkedHashMap<>();
    private List<RowSnapshot> renderedRowSnapshots = new ArrayList<>();
    private View thinkingBubbleView;
    private final List<Dialog> openDialogs = new ArrayList<>();
    private final List<View> pulseDots = new ArrayList<>();

    private List<Target> catalog = new ArrayList<>();
    private String cursor = "";
    private String scope = "";
    private long nextLookup;
    private int pendingIndex;
    private int listRequest;
    private int pulseStep;
    private boolean checking;
    private boolean serverReceiptSupported = true;
    private boolean userPinnedToBottom = true;
    private boolean hasUnreadBelow;
    private boolean bannerClickableForReceipt;
    private boolean windowHasFocus = true;
    private boolean hostResumed = true;
    private boolean embeddedMode = false;
    private boolean embeddedAttached = false;
    private boolean applyingDraftToInput = false;
    private ViewGroup embeddedHost;
    private Runnable embeddedCloseCallback;
    private Runnable embeddedDrawerCallback;
    private QuickSwitcherCallback quickSwitcherCallback;
    private Dialog quickSwitcherDialog;
    private String lastServerMessageTailId = "";
    private Consumer<String> returnToRoom;
    private String roomDestination = "";
    private LinearLayout readyUpdateBannerHost;
    private LinearLayout pushedPreviewStripHost;
    private int previewLoadEpoch = 0;
    private boolean pushedPreviewGlobalMode = false;
    private final ExoStreamHub.SessionUpdateListener sessionUpdateListener = this::onSessionUpdatePush;
    private final ExoStreamHub.PreviewUpdateListener previewUpdateListener = this::onPreviewUpdatePush;
    private final SelfUpdateOrchestrator.BannerListener readyUpdateBannerListener = this::onReadyUpdateBannerChanged;

    private void onReadyUpdateBannerChanged(SelfUpdateOrchestrator.ReadyUpdateSnapshot snapshot) {
        if (app == null || app.isFinishing() || app.isDestroyed()) return;
        app.runOnUiThread(() -> {
            if (!active() || readyUpdateBannerHost == null) return;
            SelfUpdateOrchestrator.renderReadyUpdateBanner(app, readyUpdateBannerHost, theme);
        });
    }

    private void onPreviewUpdatePush(String wsDir, String versionId, String label, String kind) {
        if (app == null || app.isFinishing() || app.isDestroyed()) return;
        app.runOnUiThread(() -> {
            if (!active()) return;
            Target cur = state.current;
            if (!shouldRefreshOnPreviewPush(cur, wsDir, pushedPreviewGlobalMode)) return;
            refreshPushedPreviewsForTarget(cur);
        });
    }

    private void refreshPushedPreviewsForTarget(final Target target) {
        if (pushedPreviewStripHost == null) return;
        final int reqVer = ++previewLoadEpoch;
        if (target == null || computer == null) {
            pushedPreviewGlobalMode = false;
            pushedPreviewStripHost.removeAllViews();
            pushedPreviewStripHost.setVisibility(View.GONE);
            return;
        }
        final boolean hasRealWorkspace = PushedPreviewLauncher.isRealWorkspaceDir(target.workspace);
        final String targetWs = hasRealWorkspace ? target.workspace : "";
        final ExoHostProfileStore.HostProfile host = computer;
        final Runnable onOpenAll = (app instanceof MainActivity)
                ? () -> ((MainActivity) app).openDesktopFilesPushedTab()
                : null;
        AppExecutors.runIo(() -> {
            ExoMobileFilesClient.PushedPreviewsResult res;
            boolean globalMode;
            if (hasRealWorkspace) {
                res = ExoMobileFilesClient.fetchPushedPreviews(app.getApplicationContext(), host, targetWs, 10);
                if (res.ok && !res.items.isEmpty()) {
                    globalMode = false;
                } else {
                    res = ExoMobileFilesClient.fetchPushedPreviews(app.getApplicationContext(), host, "", 10);
                    globalMode = true;
                }
            } else {
                res = ExoMobileFilesClient.fetchPushedPreviews(app.getApplicationContext(), host, "", 10);
                globalMode = true;
            }
            final ExoMobileFilesClient.PushedPreviewsResult finalRes = res;
            final boolean finalGlobalMode = globalMode;
            app.runOnUiThread(() -> {
                if (!active() || reqVer != previewLoadEpoch || state.current != target) return;
                pushedPreviewGlobalMode = finalGlobalMode;
                if (finalRes.ok && !finalRes.items.isEmpty()) {
                    PushedPreviewLauncher.bindInlinePreviewStrip(
                            pushedPreviewStripHost, finalRes.items, theme, onOpenAll, null, finalGlobalMode);
                } else {
                    pushedPreviewStripHost.removeAllViews();
                    pushedPreviewStripHost.setVisibility(View.GONE);
                }
            });
        });
    }

    private void onSessionUpdatePush(
            String pushHostId, String pushSessionId, String deliveryId, String requestId, String pushState) {
        if (app == null || app.isFinishing() || app.isDestroyed()) return;
        app.runOnUiThread(() -> {
            if (!active()) return;
            Target cur = state.current;
            if (cur == null) return;
            if (!cur.hostId.equalsIgnoreCase(cleanText(pushHostId))) return;
            if (!cleanText(pushSessionId).isEmpty() && !cur.session.equals(cleanText(pushSessionId))) return;
            state.applySessionUpdate(cur, deliveryId, requestId, pushState);
            renderTimeline(cur, userPinnedToBottom, false);
            scheduleNextTick();
            load(false, false);
        });
    }

    private int dp(int n) { return Math.round(n * app.getResources().getDisplayMetrics().density); }
    private int color(String hex) { return ThemeManager.parseColorSafe(hex, Color.GRAY); }
    private LinearLayout.LayoutParams flex() { return new LinearLayout.LayoutParams(0, -2, 1f); }

    private LinearLayout col() {
        LinearLayout x = new LinearLayout(app);
        x.setOrientation(LinearLayout.VERTICAL);
        return x;
    }

    private LinearLayout row() {
        LinearLayout x = new LinearLayout(app);
        x.setOrientation(LinearLayout.HORIZONTAL);
        x.setGravity(Gravity.CENTER_VERTICAL);
        x.setBaselineAligned(false);
        return x;
    }

    private GradientDrawable cardFill(String fillHex, String strokeHex, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(radiusDp));
        d.setColor(color(fillHex));
        if (strokeHex != null && !strokeHex.isEmpty()) {
            d.setStroke(Math.max(1, dp(1) / 2), color(strokeHex));
        }
        return d;
    }

    private GradientDrawable bubbleFill(String fillHex, String strokeHex, boolean self) {
        GradientDrawable d = new GradientDrawable();
        float big = dp(16);
        float corner = dp(5);
        d.setCornerRadii(self
                ? new float[]{big, big, big, big, corner, corner, big, big}
                : new float[]{big, big, big, big, big, big, corner, corner});
        d.setColor(color(fillHex));
        if (strokeHex != null && !strokeHex.isEmpty()) {
            d.setStroke(Math.max(1, dp(1) / 2), color(strokeHex));
        }
        return d;
    }

    private View dividerLine() {
        View v = new View(app);
        v.setBackgroundColor(color(theme.border));
        v.setLayoutParams(new LinearLayout.LayoutParams(-1, Math.max(1, dp(1) / 2)));
        return v;
    }

    private TextView text(String value, float size, boolean bold) {
        TextView t = new TextView(app);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color(bold ? theme.textPrimary : theme.textSecondary));
        if (bold) t.setTypeface(null, Typeface.BOLD);
        return t;
    }

    private Button button(String label, boolean accent) {
        Button v = new Button(app);
        v.setText(label);
        v.setAllCaps(false);
        v.setTypeface(null, Typeface.BOLD);
        v.setMinWidth(dp(48));
        v.setMinimumWidth(dp(48));
        v.setTextSize(13.5f);
        v.setMinHeight(dp(40));
        v.setMinimumHeight(dp(40));
        v.setPadding(dp(14), dp(6), dp(14), dp(6));
        v.setTextColor(color(accent ? theme.primaryBtnFg : theme.textPrimary));
        v.setBackground(cardFill(accent ? theme.primaryBtnBg : theme.surface,
                accent ? null : theme.border, 12));
        return v;
    }

    private EditText field(String hint) {
        EditText e = new EditText(app);
        e.setHint(hint);
        e.setTextSize(14.5f);
        e.setTextColor(color(theme.textPrimary));
        e.setHintTextColor(color(theme.textMuted));
        e.setBackground(cardFill(theme.inputBg, theme.border, 16));
        e.setPadding(dp(13), dp(9), dp(13), dp(9));
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        e.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        e.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        e.setSaveEnabled(false);
        return e;
    }

    private static void bind(EditText field, Consumer<String> changed) {
        field.addTextChangedListener(new android.text.TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(android.text.Editable s) { changed.accept(s.toString()); }
        });
    }

    private void applyRoundedOutline(View view, int radiusDp) {
        final int radiusPx = dp(radiusDp);
        view.setClipToOutline(true);
        view.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View v, Outline outline) {
                outline.setRoundRect(0, 0, v.getWidth(), v.getHeight(), radiusPx);
            }
        });
    }

    static LinearLayout tabs(Activity app, ThemeManager theme, String active, Consumer<String> select) {
        LinearLayout strip = new LinearLayout(app);
        strip.setBaselineAligned(false);
        strip.setGravity(Gravity.CENTER_VERTICAL);
        float d = app.getResources().getDisplayMetrics().density;
        int pad = Math.round(8 * d);
        strip.setPadding(pad, Math.round(5 * d), pad, Math.round(5 * d));
        strip.setBackgroundColor(ThemeManager.parseColorSafe(theme.surface, Color.WHITE));
        int h = Math.round(32 * d);
        String[] ids = {"codex", "antigravity", "dsh", "all", "project", "reports"};
        String[] names = {"Codex", "反重力", "DSH", "总群", "项目群", "汇报"};
        for (int i = 0; i < ids.length; i++) {
            String id = ids[i];
            boolean selected = id.equals(active);
            TextView tab = new TextView(app);
            tab.setText(names[i]);
            tab.setTextSize(12f);
            tab.setGravity(Gravity.CENTER);
            tab.setSingleLine(true);
            tab.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            tab.setTextColor(ThemeManager.parseColorSafe(selected ? theme.primaryBtnFg : theme.textSecondary, Color.GRAY));
            GradientDrawable pill = new GradientDrawable();
            pill.setCornerRadius(Math.round(99 * d));
            pill.setColor(ThemeManager.parseColorSafe(selected ? theme.primaryBtnBg : theme.bg, Color.TRANSPARENT));
            if (!selected) {
                pill.setStroke(Math.max(1, Math.round(0.6f * d)), ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
            }
            tab.setBackground(pill);
            tab.setSelected(selected);
            tab.setFocusable(true);
            tab.setContentDescription("reports".equals(id) ? "电脑汇报" : names[i]);
            tab.setOnClickListener(v -> select.accept(id));
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, h, i == 0 || i == 1 || i == 4 ? 1.23f : 1f);
            if (i > 0) lp.setMarginStart(Math.round(4 * d));
            strip.addView(tab, lp);
        }
        return strip;
    }

    RemoteConversationPane(Activity activity, ExoHostProfileStore.HostProfile host,
                           RemoteConversationState state, Consumer<String> returnToRoom) {
        this(activity, host, state);
        this.returnToRoom = returnToRoom;
    }

    RemoteConversationPane(Activity activity, ExoHostProfileStore.HostProfile host, RemoteConversationState state) {
        this.app = activity;
        this.computer = host;
        this.client = new RemoteCodexChat(app, host);
        this.state = state;
        if (this.state != null && activity != null) {
            this.state.attachPersistence(activity.getSharedPreferences(
                    "shellmind_remote_conv_state_v1", Context.MODE_PRIVATE));
        }
        this.attachmentStore = new RemoteAttachmentStore(app);
        this.recentSpaces = RecentSpacesStore.global(app);
        this.pairKey = host != null ? RemoteTurnStore.pairKey(host) : "";
        this.theme = ThemeManager.load(app);
        this.screen = new Dialog(activity, theme.isDark
                ? android.R.style.Theme_DeviceDefault_NoActionBar
                : android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        this.wide = app.getResources().getConfiguration().screenWidthDp >= 680;

        root = col();
        root.setBackgroundColor(color(theme.bg));
        root.setFitsSystemWindows(true);

        menu = col();
        root.addView(menu);

        // ===== 极简 3 控件单行导航栏：[≡ 或 ←] + [点击可切换的会话标题 ▾ + 真实状态副标] + [···] =====
        LinearLayout heading = row();
        heading.setBackgroundColor(color(theme.surface));
        heading.setPadding(dp(10), dp(7), dp(10), dp(7));

        leftNavBtnHost = new FrameLayout(app);
        closeBtn = new TextView(app);
        closeBtn.setText("←");
        closeBtn.setTextSize(18f);
        closeBtn.setTypeface(null, Typeface.BOLD);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setTextColor(color(theme.textPrimary));
        closeBtn.setBackground(cardFill(theme.bg, theme.border, 10));
        closeBtn.setContentDescription("返回");
        closeBtn.setOnClickListener(v -> {
            if (embeddedMode) {
                requestCloseEmbedded();
            } else {
                screen.dismiss();
            }
        });
        leftNavBtnHost.addView(closeBtn, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        heading.addView(leftNavBtnHost, closeLp);

        LinearLayout titleBox = col();
        titleBox.setPadding(dp(12), 0, dp(10), 0);
        titleBox.setOnClickListener(v -> {
            if (embeddedMode && quickSwitcherCallback != null) {
                openQuickSwitcher();
            } else {
                drawerVisible(true);
                fetchList();
            }
        });
        name = text("", 15.2f, true);
        name.setSingleLine(true);
        name.setEllipsize(TextUtils.TruncateAt.END);
        titleBox.addView(name);

        LinearLayout statusLine = row();
        LinearLayout.LayoutParams statusLineLp = new LinearLayout.LayoutParams(-1, -2);
        statusLineLp.topMargin = dp(2);
        headerStatusDot = new View(app);
        GradientDrawable dotShape = new GradientDrawable();
        dotShape.setShape(GradientDrawable.OVAL);
        dotShape.setColor(color(theme.textMuted));
        headerStatusDot.setBackground(dotShape);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dp(7), dp(7));
        dotLp.setMarginEnd(dp(5));
        statusLine.addView(headerStatusDot, dotLp);

        subtitle = text("", 11.6f, false);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        subtitle.setTextColor(color(theme.textSecondary));
        statusLine.addView(subtitle, flex());
        titleBox.addView(statusLine, statusLineLp);
        heading.addView(titleBox, flex());

        FrameLayout moreBtn = new FrameLayout(app);
        moreBtn.setBackground(cardFill(theme.bg, theme.border, 10));
        moreBtn.setContentDescription("打开右侧工作栏");
        ImageView moreIcon = new ImageView(app);
        moreIcon.setImageDrawable(MonoIcons.create(app, MonoIcons.Icon.SPLIT_PANE, 17, color(theme.textPrimary)));
        moreIcon.setPadding(dp(8), dp(8), dp(8), dp(8));
        moreBtn.addView(moreIcon, new FrameLayout.LayoutParams(-1, -1, Gravity.CENTER));

        moreBadgeDot = new View(app);
        moreBadgeDot.setVisibility(View.GONE);
        moreBtn.setOnClickListener(v -> {
            if (embeddedMode && quickSwitcherCallback != null) {
                quickSwitcherCallback.onOpenRightDrawer();
            } else {
                showHeaderMoreMenu();
            }
        });
        heading.addView(moreBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        root.addView(heading);
        root.addView(dividerLine());

        readyUpdateBannerHost = col();
        readyUpdateBannerHost.setPadding(dp(10), dp(6), dp(10), dp(4));
        readyUpdateBannerHost.setVisibility(View.GONE);
        root.addView(readyUpdateBannerHost, new LinearLayout.LayoutParams(-1, -2));

        pushedPreviewStripHost = col();
        pushedPreviewStripHost.setVisibility(View.GONE);
        root.addView(pushedPreviewStripHost, new LinearLayout.LayoutParams(-1, -2));

        // ===== 主体分栏（左侧抽屉 + 右侧对话舞台） =====
        FrameLayout split = new FrameLayout(app);
        root.addView(split, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout main = col();
        FrameLayout.LayoutParams full = new FrameLayout.LayoutParams(-1, -1);
        if (wide) full.leftMargin = dp(290);
        split.addView(main, full);

        // 对话流容器（带悬浮「有新消息」回底胶囊）
        FrameLayout chatStage = new FrameLayout(app);
        history = new ScrollView(app);
        history.setBackgroundColor(color(theme.bg));
        history.setFillViewport(true);
        history.setClipToPadding(false);
        history.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int oldH = ob - ot;
            int newH = b - t;
            if (oldH > 0 && newH > 0 && newH < oldH
                    && (userPinnedToBottom || isInputFocused())) {
                history.post(() -> {
                    if (active()) scrollToBottom(false);
                });
            }
        });

        LinearLayout pages = col();
        pages.setPadding(dp(6), dp(8), dp(6), dp(24));
        history.addView(pages, new FrameLayout.LayoutParams(-1, -2));

        older = text("加载更早消息", 12.2f, true);
        older.setGravity(Gravity.CENTER);
        older.setPadding(dp(14), dp(7), dp(14), dp(7));
        older.setTextColor(color(theme.textSecondary));
        older.setBackground(cardFill(theme.surface, theme.border, 99));
        older.setVisibility(View.GONE);
        older.setOnClickListener(v -> load(true, true));
        LinearLayout.LayoutParams olderLp = new LinearLayout.LayoutParams(-2, -2);
        olderLp.gravity = Gravity.CENTER_HORIZONTAL;
        olderLp.setMargins(0, dp(2), 0, dp(10));
        pages.addView(older, olderLp);

        emptyBox = col();
        emptyBox.setGravity(Gravity.CENTER);
        emptyBox.setPadding(dp(28), dp(48), dp(28), dp(36));
        ImageView emptyIcon = new ImageView(app);
        emptyIcon.setImageDrawable(MonoIcons.create(app, MonoIcons.Icon.CHAT_BUBBLE, 28, color(theme.textMuted)));
        emptyBox.addView(emptyIcon, new LinearLayout.LayoutParams(dp(28), dp(28)));
        emptyTitle = text("选择一条电脑对话开始交流", 14.5f, true);
        emptyTitle.setGravity(Gravity.CENTER);
        emptyTitle.setPadding(0, dp(10), 0, dp(4));
        emptyBox.addView(emptyTitle);
        emptySub = text("可发送文字、图片、PDF 或代码文件，回复会实时同步。", 12.5f, false);
        emptySub.setGravity(Gravity.CENTER);
        emptySub.setTextColor(color(theme.textMuted));
        emptyBox.addView(emptySub);
        pages.addView(emptyBox);

        timeline = col();
        pages.addView(timeline);

        chatStage.addView(history, new FrameLayout.LayoutParams(-1, -1));

        // 悬浮「↓ 有新消息」回底胶囊
        jumpToBottom = new TextView(app);
        jumpToBottom.setText("↓ 有新消息");
        jumpToBottom.setTextSize(12.5f);
        jumpToBottom.setTypeface(null, Typeface.BOLD);
        jumpToBottom.setTextColor(color(theme.primaryBtnFg));
        jumpToBottom.setPadding(dp(16), dp(8), dp(16), dp(8));
        jumpToBottom.setBackground(cardFill(theme.primaryBtnBg, null, 99));
        jumpToBottom.setElevation(dp(4));
        jumpToBottom.setVisibility(View.GONE);
        jumpToBottom.setOnClickListener(v -> scrollToBottom(true));
        FrameLayout.LayoutParams jumpLp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        jumpLp.bottomMargin = dp(12);
        chatStage.addView(jumpToBottom, jumpLp);

        main.addView(chatStage, new LinearLayout.LayoutParams(-1, 0, 1f));

        // ===== 柔和按需提示条（出错或待核实时才出现，平时隐藏） =====
        bannerRow = row();
        bannerRow.setVisibility(View.GONE);
        bannerRow.setPadding(dp(12), dp(8), dp(10), dp(8));
        bannerText = text("", 12.3f, false);
        bannerText.setMaxLines(2);
        bannerText.setEllipsize(TextUtils.TruncateAt.END);
        bannerText.setOnClickListener(v -> {
            if (bannerClickableForReceipt && state.current != null) {
                showReceiptDetailDialog(bannerText.getText().toString());
            }
        });
        bannerRow.addView(bannerText, flex());
        TextView dismissBanner = new TextView(app);
        dismissBanner.setText("×");
        dismissBanner.setTextSize(16f);
        dismissBanner.setTypeface(null, Typeface.BOLD);
        dismissBanner.setPadding(dp(8), dp(2), dp(4), dp(2));
        dismissBanner.setTextColor(color(theme.textSecondary));
        dismissBanner.setOnClickListener(v -> hideBanner());
        bannerRow.addView(dismissBanner);
        LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(-1, -2);
        bannerLp.setMargins(dp(10), dp(4), dp(10), dp(4));
        main.addView(bannerRow, bannerLp);

        // ===== 底部输入舱（真实多模态预览条 + 简洁输入栏） =====
        LinearLayout composerDock = col();
        composerDock.setBackgroundColor(color(theme.surface));
        composerDock.addView(dividerLine());

        previewScroll = new HorizontalScrollView(app);
        previewScroll.setHorizontalScrollBarEnabled(false);
        previewScroll.setVisibility(View.GONE);
        previewScroll.setPadding(dp(10), dp(8), dp(10), dp(2));
        previewScroll.setClipToPadding(false);
        previewStrip = row();
        previewScroll.addView(previewStrip);
        composerDock.addView(previewScroll);

        LinearLayout composer = row();
        composer.setPadding(dp(8), dp(7), dp(8), dp(8));

        attach = AdaptiveCameraLauncher.createUnifiedPlusButton(
                app,
                theme,
                "添加资料：拍照、相册或文件",
                v -> openUnifiedAttachmentSheet());
        LinearLayout.LayoutParams attachBoxLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        attachBoxLp.setMarginEnd(dp(8));
        composer.addView(attach, attachBoxLp);

        input = field("先选一条对话");
        input.setMaxLines(5);
        bind(input, textVal -> {
            state.edit(textVal);
            if (!applyingDraftToInput && state.current != null && recentSpaces != null) {
                recentSpaces.updateDraft(spaceIdFor(state.current), textVal);
            }
        });
        composer.addView(input, flex());

        send = button("发送", true);
        send.setBackground(cardFill(theme.primaryBtnBg, null, 14));
        send.setOnClickListener(v -> submit());
        LinearLayout.LayoutParams sendLp = new LinearLayout.LayoutParams(-2, dp(40));
        sendLp.setMarginStart(dp(7));
        composer.addView(send, sendLp);

        composerDock.addView(composer);
        main.addView(composerDock);

        // ===== 左侧会话抽屉 =====
        shade = new View(app);
        shade.setBackgroundColor(ThemeManager.parseColorSafe(theme.scrimHex(), 0x55000000));
        shade.setOnClickListener(v -> drawerVisible(false));
        split.addView(shade, new FrameLayout.LayoutParams(-1, -1));

        drawer = col();
        drawer.setClickable(true);
        drawer.setBackgroundColor(color(theme.bg));
        drawer.setPadding(dp(10), dp(8), dp(10), dp(10));
        split.addView(drawer, new FrameLayout.LayoutParams(
                wide ? dp(290) : Math.min(dp(348), Math.round(app.getResources().getDisplayMetrics().widthPixels * .88f)),
                -1, Gravity.START));

        summary = text("", 13.5f, true);
        summary.setPadding(dp(4), dp(4), dp(4), dp(8));
        drawer.addView(summary);

        filter = field("搜索对话名称或项目");
        filter.setSingleLine(true);
        bind(filter, q -> rows());
        LinearLayout.LayoutParams filterLp = new LinearLayout.LayoutParams(-1, -2);
        filterLp.bottomMargin = dp(8);
        drawer.addView(filter, filterLp);

        ScrollView list = new ScrollView(app);
        threads = col();
        list.addView(threads);
        drawer.addView(list, new LinearLayout.LayoutParams(-1, 0, 1f));

        LinearLayout footer = row();
        footer.setPadding(0, dp(8), 0, 0);
        Button again = button("刷新会话列表", false);
        again.setOnClickListener(v -> fetchList());
        footer.addView(again, flex());

        Button replies = button("离线回复", false);
        replies.setOnClickListener(v -> {
            if (sameComputer()) app.startActivity(TurnReplyAlerts.open(app, ""));
        });
        LinearLayout.LayoutParams repLp = new LinearLayout.LayoutParams(-2, dp(40));
        repLp.setMarginStart(dp(6));
        footer.addView(replies, repLp);
        drawer.addView(footer);

        screen.setOnKeyListener((d, k, e) -> {
            if (k != android.view.KeyEvent.KEYCODE_BACK || wide || drawer.getVisibility() != View.VISIBLE) return false;
            if (e.getAction() == android.view.KeyEvent.ACTION_UP) {
                if (state.current == null) screen.dismiss();
                else drawerVisible(false);
            }
            return true;
        });
    }

    private final ViewTreeObserver.OnScrollChangedListener scrollWatcher = this::onHistoryScrolled;
    private final ViewTreeObserver.OnWindowFocusChangeListener windowFocusWatcher = this::onWindowFocusChanged;

    private void onWindowFocusChanged(boolean hasFocus) {
        windowHasFocus = hasFocus;
        syncReplyFocus();
        if (!hasFocus) {
            stopThinkingPulse();
        } else if (active()) {
            if (thinkingBubbleView != null && !pulseDots.isEmpty()) {
                startThinkingPulse();
            }
        }
    }

    private void onHistoryScrolled() {
        boolean near = isNearBottom();
        userPinnedToBottom = near;
        if (near && hasUnreadBelow) {
            hasUnreadBelow = false;
            jumpToBottom.setVisibility(View.GONE);
        }
        Target cur = state.current;
        if (cur != null) {
            int y = Math.max(0, history.getScrollY());
            state.saveScrollY(cur.key(), y);
            if (recentSpaces != null) {
                recentSpaces.updateScroll(spaceIdFor(cur), y, "");
            }
        }
    }

    private String spaceIdFor(Target t) {
        if (t == null) return "";
        return RecentSpacesStore.directSpaceId(pairKey, t.hostId, t.session);
    }

    String getCurrentSpaceId() {
        return spaceIdFor(state.current);
    }

    boolean hasUnsentDraft() {
        Target cur = state.current;
        if (cur == null) return false;
        String textVal = input != null && input.getText() != null ? input.getText().toString().trim() : "";
        return !textVal.isEmpty() || !state.draft(cur).trim().isEmpty() || state.attached(cur);
    }

    private void persistCurrentSessionSnapshot() {
        Target cur = state.current;
        if (cur == null) return;
        int y = Math.max(0, history.getScrollY());
        state.saveScrollY(cur.key(), y);
        if (!messages.isEmpty()) {
            state.putCachedMessages(cur.key(), new ArrayList<>(messages.values()));
        }
        String draftText = input != null && input.getText() != null ? input.getText().toString() : state.draft(cur);
        if (recentSpaces != null) {
            String sid = spaceIdFor(cur);
            recentSpaces.updateScroll(sid, y, "");
            recentSpaces.updateDraft(sid, draftText);
        }
    }

    void setHostResumed(boolean resumed) {
        hostResumed = resumed;
        if (resumed && active()) {
            scheduleNextTick();
            if (state.current != null && (wide || drawer.getVisibility() != View.VISIBLE)) {
                load(false, false);
            }
        } else if (!resumed) {
            persistCurrentSessionSnapshot();
            mainHandler.removeCallbacks(tick);
            stopThinkingPulse();
        }
    }

    boolean handleBackPress() {
        if (quickSwitcherDialog != null && quickSwitcherDialog.isShowing()) {
            quickSwitcherDialog.dismiss();
            quickSwitcherDialog = null;
            return true;
        }
        if (!openDialogs.isEmpty()) {
            Dialog top = openDialogs.remove(openDialogs.size() - 1);
            if (top != null && top.isShowing()) {
                top.dismiss();
                return true;
            }
        }
        if (!wide && drawer.getVisibility() == View.VISIBLE && state.current != null) {
            drawerVisible(false);
            return true;
        }
        return false;
    }

    private void requestCloseEmbedded() {
        persistCurrentSessionSnapshot();
        Runnable cb = embeddedCloseCallback;
        if (cb != null) {
            cb.run();
        } else {
            detachEmbedded();
        }
    }

    private void openQuickSwitcher() {
        if (quickSwitcherCallback == null || app.isFinishing() || app.isDestroyed()) return;
        persistCurrentSessionSnapshot();
        List<RecentSpacesStore.SpaceEntry> spaces = (app instanceof MainActivity)
                ? ((MainActivity) app).buildUnifiedMessagesEntriesSnapshot()
                : QuickSpaceSwitcherSheet.buildMergedSpacesForSwitcher(recentSpaces, pairKey);
        if (quickSwitcherDialog != null && quickSwitcherDialog.isShowing()) {
            quickSwitcherDialog.dismiss();
        }
        quickSwitcherDialog = QuickSpaceSwitcherSheet.show(
                app,
                theme,
                getCurrentSpaceId(),
                spaces,
                false,
                true,
                new QuickSpaceSwitcherSheet.Callback() {
                    @Override
                    public void onSwitchSpace(RecentSpacesStore.SpaceEntry entry) {
                        quickSwitcherDialog = null;
                        if (entry == null) return;
                        if (entry.spaceId.equals(getCurrentSpaceId())) return;
                        if (entry.spaceKind == RecentSpacesStore.SpaceKind.DIRECT_HOST
                                && entry.hostId.equals(state.host)
                                && !entry.sessionId.isEmpty()) {
                            Target matched = findTargetInCatalogOrCache(entry.hostId, entry.sessionId, entry);
                            if (matched != null && matched.ready()) {
                                select(matched);
                                return;
                            }
                        }
                        if (quickSwitcherCallback != null) {
                            quickSwitcherCallback.onSwitchSpace(entry);
                        }
                    }

                    @Override
                    public void onLongPressSpace(RecentSpacesStore.SpaceEntry entry) {
                        quickSwitcherDialog = null;
                        if (quickSwitcherCallback != null) quickSwitcherCallback.onLongPressSpace(entry);
                    }

                    @Override
                    public void onReturnToInbox() {
                        quickSwitcherDialog = null;
                        if (quickSwitcherCallback != null) quickSwitcherCallback.onReturnToInbox();
                    }

                    @Override
                    public void onNewLocalChat() {
                        quickSwitcherDialog = null;
                        if (quickSwitcherCallback != null) quickSwitcherCallback.onNewLocalChat();
                    }

                    @Override
                    public void onManageLocalSessions() {
                        quickSwitcherDialog = null;
                        if (quickSwitcherCallback != null) quickSwitcherCallback.onManageLocalSessions();
                    }

                    @Override
                    public void onCreateTopicRoom() {
                        quickSwitcherDialog = null;
                        if (quickSwitcherCallback != null) quickSwitcherCallback.onCreateTopicRoom();
                    }

                    @Override
                    public void onDismissed() {
                        quickSwitcherDialog = null;
                    }
                }
        );
    }

    private Target findTargetInCatalogOrCache(String hostId, String sessionId, RecentSpacesStore.SpaceEntry fallback) {
        if (catalog != null) {
            for (Target t : catalog) {
                if (t != null && sessionId.equals(t.session) && hostId.equals(t.hostId)) return t;
            }
        }
        if (recentSpaces != null) {
            for (Target t : recentSpaces.loadHostTargets(pairKey, hostId)) {
                if (t != null && sessionId.equals(t.session)) return t;
            }
        }
        if (fallback != null && supported(hostId) && !sessionId.isEmpty()) {
            return new Target(hostId, sessionId, fallback.workspaceDir, fallback.title);
        }
        return null;
    }

    private Target findAutoRestoreTarget(String hostId) {
        List<Target> cached = recentSpaces != null
                ? recentSpaces.loadHostTargets(pairKey, hostId)
                : Collections.emptyList();
        if (cached != null && !cached.isEmpty()) {
            for (Target t : cached) {
                if (t != null && t.ready() && state.selected(t)) return t;
            }
        }
        if (catalog != null && !catalog.isEmpty()) {
            for (Target t : catalog) {
                if (t != null && t.ready() && hostId.equals(t.hostId) && state.selected(t)) return t;
            }
        }
        if (recentSpaces != null) {
            for (RecentSpacesStore.SpaceEntry e : recentSpaces.listOrderedSpacesForPair(pairKey)) {
                if (e != null && e.spaceKind == RecentSpacesStore.SpaceKind.DIRECT_HOST
                        && hostId.equals(e.hostId) && !e.sessionId.isEmpty()) {
                    Target t = findTargetInCatalogOrCache(hostId, e.sessionId, e);
                    if (t != null && t.ready()) return t;
                }
            }
        }
        if (cached != null) {
            for (Target t : cached) {
                if (t != null && t.ready()) return t;
            }
        }
        return null;
    }

    void attachEmbedded(
            ViewGroup hostContainer,
            String hostId,
            Target target,
            Runnable onRequestClose,
            QuickSwitcherCallback onSwitchRequested
    ) {
        attachEmbedded(hostContainer, hostId, target, onRequestClose, onSwitchRequested, null);
    }

    void attachEmbedded(
            ViewGroup hostContainer,
            String hostId,
            Target target,
            Runnable onRequestClose,
            QuickSwitcherCallback onSwitchRequested,
            Runnable onOpenDrawer
    ) {
        if (hostContainer == null || !supported(hostId) || computer == null) {
            Toast.makeText(app, "请先连接有此会话的电脑。", Toast.LENGTH_SHORT).show();
            return;
        }
        embeddedMode = true;
        embeddedAttached = true;
        hostResumed = true;
        windowHasFocus = true;
        embeddedHost = hostContainer;
        embeddedCloseCallback = onRequestClose;
        embeddedDrawerCallback = onOpenDrawer;
        quickSwitcherCallback = onSwitchRequested;
        applyLeftNavButtonForMode();

        root.setFitsSystemWindows(false);
        menu.setVisibility(View.GONE);
        if (root.getParent() instanceof ViewGroup) {
            ((ViewGroup) root.getParent()).removeView(root);
        }
        hostContainer.removeAllViews();
        hostContainer.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        root.getViewTreeObserver().addOnWindowFocusChangeListener(windowFocusWatcher);
        history.getViewTreeObserver().addOnScrollChangedListener(scrollWatcher);
        ExoStreamHub.addSessionUpdateListener(sessionUpdateListener);
        ExoStreamHub.addPreviewUpdateListener(previewUpdateListener);
        SelfUpdateOrchestrator.renderReadyUpdateBanner(app, readyUpdateBannerHost, theme);
        SelfUpdateOrchestrator.addBannerListener(readyUpdateBannerListener);

        Target resolvedTarget = (target != null && target.ready() && hostId.equals(target.hostId))
                ? target
                : findAutoRestoreTarget(hostId);
        switchHostInternal(hostId, resolvedTarget == null);
        if (resolvedTarget != null && resolvedTarget.ready()) {
            select(resolvedTarget);
        }
        scheduleNextTick();
    }

    void detachEmbedded() {
        if (!embeddedMode && !embeddedAttached) return;
        persistCurrentSessionSnapshot();
        embeddedAttached = false;
        hostResumed = false;
        windowHasFocus = false;
        TurnReplyAlerts.focus(root, computer, null);
        ExoStreamHub.removeSessionUpdateListener(sessionUpdateListener);
        ExoStreamHub.removePreviewUpdateListener(previewUpdateListener);
        SelfUpdateOrchestrator.removeBannerListener(readyUpdateBannerListener);
        mainHandler.removeCallbacks(tick);
        stopThinkingPulse();
        try {
            root.getViewTreeObserver().removeOnWindowFocusChangeListener(windowFocusWatcher);
        } catch (Throwable ignored) {}
        try {
            history.getViewTreeObserver().removeOnScrollChangedListener(scrollWatcher);
        } catch (Throwable ignored) {}
        if (quickSwitcherDialog != null && quickSwitcherDialog.isShowing()) {
            try { quickSwitcherDialog.dismiss(); } catch (Throwable ignored) {}
        }
        quickSwitcherDialog = null;
        dismissOpenDialogs();
        mediaObservers.clearAll();
        pollExecutor.shutdownNow();
        mediaPool.shutdownNow();
        thumbCache.evictAll();
        boundTimelineRows.clear();
        renderedRowSnapshots.clear();
        thinkingBubbleView = null;
        state.close();
        if (embeddedHost != null && root.getParent() == embeddedHost) {
            embeddedHost.removeView(root);
        } else if (root.getParent() instanceof ViewGroup) {
            ((ViewGroup) root.getParent()).removeView(root);
        }
        embeddedHost = null;
        embeddedCloseCallback = null;
        embeddedDrawerCallback = null;
        quickSwitcherCallback = null;
    }

    private void applyLeftNavButtonForMode() {
        if (leftNavBtnHost == null) return;
        leftNavBtnHost.removeAllViews();
        if (embeddedMode && embeddedDrawerCallback != null) {
            ImageView drawerBtn = new ImageView(app);
            drawerBtn.setImageDrawable(MonoIcons.create(app, MonoIcons.Icon.MENU, 20, color(theme.textPrimary)));
            drawerBtn.setPadding(dp(8), dp(8), dp(8), dp(8));
            drawerBtn.setContentDescription("展开左侧栏");
            drawerBtn.setClickable(true);
            drawerBtn.setFocusable(true);
            drawerBtn.setOnClickListener(v -> {
                if (embeddedDrawerCallback != null) embeddedDrawerCallback.run();
            });
            leftNavBtnHost.addView(drawerBtn, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));
        } else {
            leftNavBtnHost.addView(closeBtn, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));
        }
    }

    private boolean isInputFocused() {
        return input != null && input.hasFocus();
    }

    void onKeyboardShown() {
        if (!active() || history == null) return;
        if (userPinnedToBottom || isInputFocused()) {
            history.post(() -> {
                if (active()) scrollToBottom(false);
            });
        }
    }

    private boolean isNearBottom() {
        if (history.getChildCount() == 0) return true;
        View child = history.getChildAt(0);
        int maxScroll = Math.max(0, child.getHeight() - history.getHeight());
        return maxScroll <= dp(24) || (maxScroll - history.getScrollY()) <= dp(56);
    }

    private void scrollToBottom(boolean smooth) {
        hasUnreadBelow = false;
        userPinnedToBottom = true;
        jumpToBottom.setVisibility(View.GONE);
        history.post(() -> {
            if (!active() || history.getChildCount() == 0) return;
            int targetY = Math.max(0, history.getChildAt(0).getHeight() - history.getHeight() + dp(64));
            if (smooth) history.smoothScrollTo(0, targetY);
            else history.scrollTo(0, targetY);
        });
    }

    void open(String hostId, Target target) {
        if (!supported(hostId) || computer == null) {
            Toast.makeText(app, "请先连接有此会话的电脑。", Toast.LENGTH_SHORT).show();
            return;
        }
        embeddedMode = false;
        embeddedAttached = false;
        hostResumed = true;
        windowHasFocus = true;
        root.setFitsSystemWindows(true);
        menu.setVisibility(View.VISIBLE);
        screen.setContentView(root, new ViewGroup.LayoutParams(-1, -1));
        root.getViewTreeObserver().addOnWindowFocusChangeListener(windowFocusWatcher);
        history.getViewTreeObserver().addOnScrollChangedListener(scrollWatcher);
        ExoStreamHub.addSessionUpdateListener(sessionUpdateListener);
        ExoStreamHub.addPreviewUpdateListener(previewUpdateListener);
        SelfUpdateOrchestrator.renderReadyUpdateBanner(app, readyUpdateBannerHost, theme);
        SelfUpdateOrchestrator.addBannerListener(readyUpdateBannerListener);
        screen.setOnDismissListener(d -> {
            persistCurrentSessionSnapshot();
            hostResumed = false;
            windowHasFocus = false;
            TurnReplyAlerts.focus(root, computer, null);
            ExoStreamHub.removeSessionUpdateListener(sessionUpdateListener);
            ExoStreamHub.removePreviewUpdateListener(previewUpdateListener);
            SelfUpdateOrchestrator.removeBannerListener(readyUpdateBannerListener);
            mainHandler.removeCallbacks(tick);
            stopThinkingPulse();
            try {
                root.getViewTreeObserver().removeOnWindowFocusChangeListener(windowFocusWatcher);
            } catch (Throwable ignored) {}
            try {
                history.getViewTreeObserver().removeOnScrollChangedListener(scrollWatcher);
            } catch (Throwable ignored) {}
            if (quickSwitcherDialog != null && quickSwitcherDialog.isShowing()) {
                try { quickSwitcherDialog.dismiss(); } catch (Throwable ignored) {}
            }
            quickSwitcherDialog = null;
            dismissOpenDialogs();
            mediaObservers.clearAll();
            pollExecutor.shutdownNow();
            mediaPool.shutdownNow();
            thumbCache.evictAll();
            boundTimelineRows.clear();
            renderedRowSnapshots.clear();
            thinkingBubbleView = null;
            state.close();
            Consumer<String> back = returnToRoom;
            returnToRoom = null;
            if (back != null) back.accept(roomDestination);
        });
        screen.show();
        if (screen.getWindow() != null) {
            screen.getWindow().setLayout(-1, -1);
            screen.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        Target resolvedTarget = (target != null && target.ready() && hostId.equals(target.hostId))
                ? target
                : findAutoRestoreTarget(hostId);
        switchHostInternal(hostId, resolvedTarget == null);
        if (resolvedTarget != null && resolvedTarget.ready()) select(resolvedTarget);
        scheduleNextTick();
    }

    private void syncReplyFocus() {
        Target visibleTarget = (wide || drawer.getVisibility() != View.VISIBLE) ? state.current : null;
        TurnReplyAlerts.focus(root, computer, visibleTarget);
        if (visibleTarget != null && visibleTarget.ready() && root.isShown()) {
            TurnReplyAlerts.markTargetSeen(app, computer, visibleTarget);
        }
    }

    private void drawerVisible(boolean open) {
        drawer.setVisibility(open || wide ? View.VISIBLE : View.GONE);
        shade.setVisibility(open && !wide ? View.VISIBLE : View.GONE);
        syncReplyFocus();
        if (open && !wide) {
            drawer.setTranslationX(-dp(36));
            drawer.animate().translationX(0).setDuration(135).start();
        }
        if (!wide) {
            input.clearFocus();
            filter.clearFocus();
            InputMethodManager keyboard = app.getSystemService(InputMethodManager.class);
            if (keyboard != null) keyboard.hideSoftInputFromWindow(root.getWindowToken(), 0);
        }
    }

    private void switchHost(String hostId) {
        switchHostInternal(hostId, true);
    }

    private void switchHostInternal(String hostId, boolean openDrawerNow) {
        if (!supported(hostId)) {
            boolean nested = returnToRoom != null;
            if (nested && ("all".equals(hostId) || "project".equals(hostId))) roomDestination = hostId;
            if (embeddedMode) requestCloseEmbedded();
            else screen.dismiss();
            if ("reports".equals(hostId)) app.startActivity(new Intent(app, DesktopReportActivity.class));
            else if (!nested) {
                ExoHostProfileStore.HostProfile freshHost = resolveFreshHost();
                ExoHostProfileStore.HostProfile targetHost = freshHost != null ? freshHost : computer;
                if (app instanceof MainActivity) {
                    ((MainActivity) app).openProjectRoomDirect(targetHost, "", "project".equals(hostId));
                } else {
                    new ProjectRoomDialog(app, targetHost, "project".equals(hostId), state).show();
                }
            }
            return;
        }
        if (!hostId.equals(state.host) || state.current == null) {
            persistCurrentSessionSnapshot();
            state.switchHost(hostId);
            clear();
            List<Target> cachedBucket = recentSpaces != null
                    ? recentSpaces.loadHostTargets(pairKey, hostId)
                    : Collections.emptyList();
            catalog = new ArrayList<>(cachedBucket);
            filter.setText("");
            name.setText(embeddedMode ? "选择一条对话 ▾" : "选择一条对话");
            subtitle.setText(computer.shortLabel() + " · 点左侧会话切换");
            updateHeaderDot(false, false);
            if (!embeddedMode) {
                menu.removeAllViews();
                menu.addView(tabs(app, theme, hostId, this::switchHost));
            }
            rows();
        }
        drawerVisible(openDrawerNow);
        fetchList();
    }

    private boolean active() {
        if (app == null || app.isFinishing() || app.isDestroyed()) return false;
        if (embeddedMode) {
            return embeddedAttached && root.getParent() != null;
        }
        return screen != null && screen.isShowing();
    }

    private void fetchList() {
        if (pollExecutor.isShutdown()) return;
        final int id = ++listRequest;
        final String host = state.host;
        if (catalog.isEmpty()) {
            summary.setText("正在从电脑读取对话…");
        }
        pollExecutor.execute(() -> {
            try {
                List<Target> list = client.list(host);
                if (recentSpaces != null) {
                    recentSpaces.saveHostTargets(pairKey, host, list);
                }
                app.runOnUiThread(() -> {
                    if (!active() || id != listRequest || !host.equals(state.host)) return;
                    catalog = list;
                    Target cur = state.current;
                    if (cur != null) {
                        for (Target item : list) {
                            if (item != null && cur.key().equals(item.key())) {
                                currentCatalogRunState = mergeCatalogRunState(currentCatalogRunState, item.runState);
                                updateHeaderMeta(cur, state.hasThinkingTurn(cur));
                                break;
                            }
                        }
                    }
                    rows();
                });
            } catch (Exception problem) {
                app.runOnUiThread(() -> {
                    if (active() && id == listRequest && catalog.isEmpty()) summary.setText(error(problem));
                });
            }
        });
    }

    private void rows() {
        threads.removeAllViews();
        String q = filter.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<Target> ordered = sortTargets(catalog);
        int runningCount = 0;
        for (Target t : ordered) {
            if (!t.matchesQuery(q)) continue;
            if (t.isRunning()) runningCount++;
            boolean selected = state.selected(t);
            LinearLayout rowCard = col();
            rowCard.setPadding(dp(10), dp(9), dp(10), dp(9));
            rowCard.setBackground(cardFill(selected ? theme.accentSoftHex() : theme.surface,
                    selected ? theme.accent : theme.border, 12));
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
            rlp.setMargins(0, dp(3), 0, dp(3));
            rowCard.setLayoutParams(rlp);

            LinearLayout titleRow = row();
            if (t.isRunning()) {
                View dot = new View(app);
                GradientDrawable dotBg = new GradientDrawable();
                dotBg.setShape(GradientDrawable.OVAL);
                dotBg.setColor(color(ThemeManager.SEMANTIC_GREEN));
                dot.setBackground(dotBg);
                int dotPx = dp(8);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dotPx, dotPx);
                dlp.setMarginEnd(dp(6));
                titleRow.addView(dot, dlp);
            }
            TextView title = text((selected ? "[当前] " : "") + t.title, 13.8f, true);
            title.setMaxLines(2);
            title.setEllipsize(TextUtils.TruncateAt.END);
            titleRow.addView(title, flex());
            if (t.isRunning()) {
                TextView badge = new TextView(app);
                badge.setText("运行中");
                badge.setTextSize(10.5f);
                badge.setTypeface(null, Typeface.BOLD);
                badge.setSingleLine(true);
                badge.setTextColor(color(theme.accentTextHex()));
                badge.setPadding(dp(7), dp(2), dp(7), dp(2));
                badge.setBackground(cardFill(theme.accentSoftHex(), null, 99));
                titleRow.addView(badge);
            }
            rowCard.addView(titleRow);

            String note = state.draft(t).isEmpty() && !state.attached(t) ? "" : " · 草稿";
            TextView meta = text(t.subtitle() + note, 11.8f, false);
            meta.setPadding(0, dp(4), 0, 0);
            meta.setMaxLines(2);
            meta.setEllipsize(TextUtils.TruncateAt.END);
            rowCard.addView(meta);
            rowCard.setEnabled(t.ready());
            rowCard.setAlpha(t.ready() ? 1f : .6f);
            if (t.ready()) rowCard.setOnClickListener(v -> select(t));
            threads.addView(rowCard);
        }
        String hostTitle = "codex".equals(state.host) ? "Codex" : "antigravity".equals(state.host) ? "反重力" : "DSH";
        int shown = threads.getChildCount();
        String runSuffix = runningCount > 0 ? "（" + runningCount + " 个运行中）" : "";
        summary.setText(hostTitle + (shown == 0 ? " · 暂无匹配对话" : " · 共 " + shown + " 个对话" + runSuffix));
    }

    private void updateHeaderDot(boolean running, boolean thinking) {
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        if (thinking) dot.setColor(color(theme.accent));
        else if (running) dot.setColor(color(ThemeManager.SEMANTIC_GREEN));
        else dot.setColor(color(theme.textMuted));
        headerStatusDot.setBackground(dot);
    }

    private void showBanner(String message, String tone, boolean openReceiptOnTap) {
        String clean = cleanText(message);
        if (clean.isEmpty()) {
            hideBanner();
            return;
        }
        bannerClickableForReceipt = openReceiptOnTap;
        String bgHex = theme.accentSoftHex();
        String fgHex = theme.accentTextHex();
        String borderHex = theme.border;
        if ("error".equals(tone)) {
            bgHex = theme.redSoftHex();
            fgHex = theme.redTextHex();
            borderHex = ThemeManager.SEMANTIC_RED;
        } else if ("warn".equals(tone)) {
            bgHex = theme.amberSoftHex();
            fgHex = theme.amberTextHex();
            borderHex = ThemeManager.SEMANTIC_AMBER;
        }
        bannerRow.setBackground(cardFill(bgHex, borderHex, 12));
        bannerText.setTextColor(color(fgHex));
        bannerText.setText(clean);
        bannerRow.setVisibility(View.VISIBLE);
    }

    private void hideBanner() {
        bannerRow.setVisibility(View.GONE);
        bannerText.setText("");
        bannerClickableForReceipt = false;
    }

    private void clear() {
        TurnReplyAlerts.focus(root, computer, null);
        reloadCoordinator.bumpEpoch();
        checking = false;
        serverReceiptSupported = true;
        userPinnedToBottom = true;
        hasUnreadBelow = false;
        initialHistoryLoaded = false;
        currentCatalogRunState = "";
        cachedTurnCount = 0;
        cachedPendingTurnCount = 0;
        pendingIndex = 0;
        nextLookup = 0;
        lastServerMessageTailId = "";
        stopThinkingPulse();
        dismissOpenDialogs();
        moreBadgeDot.setVisibility(View.GONE);
        previewLoadEpoch++;
        pushedPreviewGlobalMode = false;
        if (pushedPreviewStripHost != null) {
            pushedPreviewStripHost.removeAllViews();
            pushedPreviewStripHost.setVisibility(View.GONE);
        }
        labels.clear();
        scope = cursor = "";
        messages.clear();
        boundTimelineRows.clear();
        renderedRowSnapshots.clear();
        thinkingBubbleView = null;
        timeline.removeAllViews();
        older.setVisibility(View.GONE);
        jumpToBottom.setVisibility(View.GONE);
        emptyBox.setVisibility(View.VISIBLE);
        emptyTitle.setText("选择一条电脑对话开始交流");
        emptySub.setText("可发送文字、图片、PDF 或代码文件，回复会实时同步。");
        subtitle.setText("");
        updateHeaderDot(false, false);
        hideBanner();
        applyingDraftToInput = true;
        try {
            input.setText("");
        } finally {
            applyingDraftToInput = false;
        }
        input.setHint("先选一条对话");
        input.setEnabled(false);
        send.setEnabled(false);
        attach.setEnabled(false);
        attach.setAlpha(0.5f);
        previewStrip.removeAllViews();
        previewScroll.setVisibility(View.GONE);
    }

    private void select(Target target) {
        if (!target.ready() || !state.host.equals(target.hostId)) return;
        persistCurrentSessionSnapshot();
        state.switchHost(target.hostId);
        clear();
        state.choose(target);
        drawerVisible(false);
        rows();
        String displayTitle = MobileRedesignViews.sanitizeDirectTargetTitle(target);
        name.setText(displayTitle + " ▾");
        currentCatalogRunState = target.runState;
        updateHeaderMeta(target, false);
        refreshPushedPreviewsForTarget(target);

        String sid = spaceIdFor(target);
        if (recentSpaces != null) {
            RecentSpacesStore.SpaceEntry existingEntry = recentSpaces.getSpace(sid);
            String resolvedPreview = MobileRedesignViews.resolveDirectTargetMessagePreview(target);
            String visitSubtitle = (!cleanText(target.summary).isEmpty()
                    || existingEntry == null || existingEntry.subtitle.isEmpty())
                    ? resolvedPreview
                    : "";
            recentSpaces.recordVisit(RecentSpacesStore.SpaceEntry.builder(sid, RecentSpacesStore.SpaceKind.DIRECT_HOST)
                    .pairKey(pairKey)
                    .hostId(target.hostId)
                    .sessionId(target.session)
                    .workspaceDir(target.workspace)
                    .title(displayTitle)
                    .subtitle(visitSubtitle)
                    .busy(target.isRunning())
                    .needsAttention(target.isWaiting())
                    .lastActivityMs(target.updatedAtMs > 0L ? target.updatedAtMs : System.currentTimeMillis())
                    .build());
        }

        String restoredDraft = state.draft(target);
        if (restoredDraft.isEmpty() && recentSpaces != null) {
            restoredDraft = recentSpaces.getDraftText(sid);
            if (!restoredDraft.isEmpty()) {
                state.edit(restoredDraft);
            }
        }
        applyingDraftToInput = true;
        try {
            input.setText(restoredDraft);
            input.setSelection(input.getText().length());
        } finally {
            applyingDraftToInput = false;
        }
        // 0ms 秒开：优先命中内存热缓存，未命中则读取本地持久化 12 会话页缓存 + 无损滚动位恢复
        List<Message> cachedMessages = state.getBestCachedMessages(target.key());
        int savedScrollY = state.getScrollY(target.key());
        if (savedScrollY <= 0 && recentSpaces != null) {
            RecentSpacesStore.SpaceEntry savedEntry = recentSpaces.getSpace(sid);
            if (savedEntry != null) savedScrollY = savedEntry.scrollY;
        }
        boolean hasCached = !cachedMessages.isEmpty();
        initialHistoryLoaded = hasCached;
        if (hasCached) {
            for (Message m : cachedMessages) {
                if (m != null && !m.id.isEmpty()) {
                    messages.put(m.id, m);
                }
            }
            lastServerMessageTailId = lastServerId();
            state.pruneStaleFailedTurns(target, cachedMessages, System.currentTimeMillis());
        }
        controls();
        Receipt last = latest(target);
        if (last != null && last.unconfirmed()) {
            boolean stillUncertain = state.hasActiveUncertainTurn(target) || !hasCached;
            state.uncertain(target, stillUncertain);
            if (stillUncertain) {
                showBanner("上一条消息状态待确认，点此查看发送记录或先刷新。", "warn", true);
            } else {
                hideBanner();
            }
        } else {
            state.uncertain(target, false);
            hideBanner();
        }
        final boolean restoreExactScroll = hasCached && savedScrollY > 0;
        final int targetScrollY = savedScrollY;
        renderTimeline(target, !restoreExactScroll, false);
        if (restoreExactScroll) {
            userPinnedToBottom = false;
            history.post(() -> {
                if (active() && state.current != null && target.key().equals(state.current.key())) {
                    history.scrollTo(0, targetScrollY);
                    userPinnedToBottom = isNearBottom();
                }
            });
        }
        load(false, !hasCached);
        scheduleNextTick();
    }

    private void updateHeaderMeta(Target target, boolean thinking) {
        if (target == null) return;
        boolean hostBusy = state.isHostBusy(target);
        String stateWord = resolveLiveHeaderStateWord(
                target, thinking, hostBusy, initialHistoryLoaded, currentCatalogRunState, messages.values());
        subtitle.setText(buildLiveHeaderSubtitle(target, stateWord));
        boolean isThinkingWord = "思考中".equals(stateWord);
        boolean isRunningWord = "运行中".equals(stateWord);
        updateHeaderDot(isRunningWord, isThinkingWord);
    }

    String getCurrentHostId() {
        if (state.current != null && !state.current.hostId.isEmpty()) return state.current.hostId;
        return cleanText(state.host);
    }

    String getCurrentWorkspaceDir() {
        return state.current != null ? cleanText(state.current.workspace) : "";
    }

    void triggerRefreshFromRightDrawer() {
        if (!active()) return;
        if (state.current == null) {
            fetchList();
        } else {
            nextLookup = 0;
            load(false, true);
        }
    }

    void triggerNewDesktopSessionFromRightDrawer() {
        if (!active()) return;
        openNewDesktopSessionFromMoreMenu();
    }

    void triggerShowTurnsFromRightDrawer() {
        if (!active()) return;
        if (state.current != null) {
            showTurns();
        } else {
            Toast.makeText(app, "当前尚未打开会话", Toast.LENGTH_SHORT).show();
        }
    }

    private void showHeaderMoreMenu() {
        Target cur = state.current;
        LinearLayout list = col();
        final Dialog[] dlgRef = new Dialog[1];

        if (embeddedMode && quickSwitcherCallback != null) {
            addMoreMenuRow(list, MonoIcons.Icon.TOOLBOX, "快捷百宝箱", "直接打开任务与定时、电脑汇报、文件等面板", () -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                quickSwitcherCallback.onOpenToolbox();
            });
        }
        addMoreMenuRow(list, MonoIcons.Icon.NEW_CHAT, "新建电脑对话", "在电脑端开启新的 AI 对话", () -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            openNewDesktopSessionFromMoreMenu();
        });
        addMoreMenuRow(list, MonoIcons.Icon.LIST, "切换会话列表", "查看并切换其他电脑会话", () -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            if (embeddedMode && quickSwitcherCallback != null) {
                openQuickSwitcher();
            } else {
                drawerVisible(true);
                fetchList();
            }
        });
        addMoreMenuRow(list, MonoIcons.Icon.REFRESH, "刷新当前对话", "立即从电脑同步最新消息", () -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            if (state.current == null) {
                fetchList();
            } else {
                nextLookup = 0;
                load(false, true);
            }
        });
        if (cur != null) {
            String receiptSub = cachedTurnCount > 0
                    ? ("共 " + cachedTurnCount + " 条" + (cachedPendingTurnCount > 0 ? " · " + cachedPendingTurnCount + " 条待确认" : ""))
                    : "查看发送记录";
            addMoreMenuRow(list, MonoIcons.Icon.CHECK, "查看发送记录", receiptSub, () -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                showTurns();
            });
        }
        addMoreMenuRow(list, MonoIcons.Icon.BELL, "离线回复", "查看离开页面后收到的电脑回复", () -> {
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            if (sameComputer()) app.startActivity(TurnReplyAlerts.open(app, ""));
        });

        dlgRef[0] = showThemedDialog("会话操作", null, list, null, null, "关闭", null);
    }

    private void openNewDesktopSessionFromMoreMenu() {
        if (!active()) return;
        ExoHostProfileStore.HostProfile freshHost = resolveFreshHost();
        ExoHostProfileStore.HostProfile targetHost = freshHost != null ? freshHost : computer;
        if (targetHost == null || !PairedUpdate.hasEncryptedUpdateChannel(targetHost)) {
            Toast.makeText(app, "请先在“我的电脑”配对并连接电脑。", Toast.LENGTH_SHORT).show();
            return;
        }
        String prefHost = getCurrentHostId();
        String prefWs = getCurrentWorkspaceDir();
        Dialog createDlg = NewDesktopSessionDialog.showAndReturn(
                app,
                theme,
                targetHost,
                prefHost,
                prefWs,
                this::onNewDesktopSessionCreatedInPane);
        if (createDlg != null) {
            openDialogs.add(createDlg);
            createDlg.setOnDismissListener(d -> openDialogs.remove(createDlg));
        }
    }

    private void onNewDesktopSessionCreatedInPane(CreatedDesktopSession created, String initialPrompt) {
        if (!active() || created == null || created.target == null || !created.target.ready()) return;
        Target target = created.target;
        List<Target> mergedBucket = prependTargetToBucket(
                recentSpaces != null ? recentSpaces.loadHostTargets(pairKey, target.hostId) : Collections.emptyList(),
                target);
        if (recentSpaces != null) {
            recentSpaces.saveHostTargets(pairKey, target.hostId, mergedBucket);
            long nowMs = System.currentTimeMillis();
            String sid = spaceIdFor(target);
            String cleanTitle = MobileRedesignViews.sanitizeDirectTargetTitle(target);
            String initialPreview = !created.reply.isEmpty()
                    ? compactSummaryTitle(created.reply)
                    : compactSummaryTitle(initialPrompt);
            if (initialPreview.isEmpty()) {
                initialPreview = MobileRedesignViews.resolveDirectTargetMessagePreview(target);
            }
            recentSpaces.recordVisit(RecentSpacesStore.SpaceEntry.builder(sid, RecentSpacesStore.SpaceKind.DIRECT_HOST)
                    .pairKey(pairKey)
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
        }
        state.seedCreatedDesktopSession(created, initialPrompt);
        if (created.receiptSupported) {
            client.markCapability(target, true);
        }
        if (!target.hostId.equals(state.host)) {
            persistCurrentSessionSnapshot();
            state.switchHost(target.hostId);
            if (!embeddedMode) {
                menu.removeAllViews();
                menu.addView(tabs(app, theme, target.hostId, this::switchHost));
            }
            catalog = new ArrayList<>(mergedBucket);
        } else {
            catalog = new ArrayList<>(prependTargetToBucket(catalog, target));
        }
        select(target);
        fetchList();
        if (app instanceof MainActivity) {
            ((MainActivity) app).onExternalDesktopSessionCreatedSync();
        }
    }

    void markCreatedTargetReceiptSupported(Target target, boolean supported) {
        if (supported && target != null && target.ready()) {
            client.markCapability(target, true);
        }
    }

    private void addMoreMenuRow(LinearLayout container, MonoIcons.Icon icon, String titleStr, String subStr, Runnable onClick) {
        LinearLayout item = row();
        item.setPadding(dp(12), dp(11), dp(12), dp(11));
        item.setBackground(cardFill(theme.bg, theme.border, 12));
        ImageView iv = new ImageView(app);
        iv.setImageDrawable(MonoIcons.create(app, icon, 18, color(theme.accentTextHex())));
        item.addView(iv, new LinearLayout.LayoutParams(dp(18), dp(18)));

        LinearLayout textCol = col();
        textCol.setPadding(dp(10), 0, 0, 0);
        textCol.addView(text(titleStr, 14f, true));
        if (subStr != null && !subStr.isEmpty()) {
            TextView sub = text(subStr, 11.6f, false);
            sub.setTextColor(color(theme.textSecondary));
            sub.setPadding(0, dp(2), 0, 0);
            textCol.addView(sub);
        }
        item.addView(textCol, flex());
        item.setOnClickListener(v -> onClick.run());

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(0, dp(4), 0, dp(4));
        container.addView(item, lp);
    }

    private void controls() {
        Target t = state.current;
        if (t == null) return;
        boolean busy = state.busy(t) || state.reading(t);
        attach.setEnabled(!busy);
        attach.setAlpha(busy ? 0.5f : 1f);
        input.setEnabled(!state.reading(t));
        input.setHint(state.attached(t)
                ? "补充图片或文件说明（可选，直接点发送即可）"
                : "给 " + t.hostName() + " 发消息…");
        send.setEnabled(!busy);
        send.setText(state.reading(t) ? "读取中" : state.busy(t) ? "发送中" : "发送");
        renderMaterialPreviewStrip(t, busy);
        renderTurns(t);
    }

    /**
     * 输入框上方真实多模态预览条：图片显示 64dp 圆角真实缩略图（点图全屏高清确认）+ 右上角 ×；
     * PDF / 文本 / 其他文件显示带类型徽标的圆角卡片 + 文件名 + 大小 + 右上角 ×。
     */
    private void renderMaterialPreviewStrip(Target t, boolean busy) {
        previewStrip.removeAllViews();
        if (t == null || !state.attached(t) || state.busy(t)) {
            previewScroll.setVisibility(View.GONE);
            return;
        }
        ConversationMaterials.Draft draft = state.materials(t);
        List<ConversationMaterials.Item> items = draft.items();
        if (items.isEmpty()) {
            previewScroll.setVisibility(View.GONE);
            return;
        }
        previewScroll.setVisibility(View.VISIBLE);
        final int rev = state.revision();
        for (int i = 0; i < items.size(); i++) {
            final int index = i;
            final ConversationMaterials.Item item = items.get(i);
            FrameLayout chip = new FrameLayout(app);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    item.isImage() ? dp(68) : dp(164), dp(68));
            if (i > 0) clp.setMarginStart(dp(8));
            chip.setLayoutParams(clp);

            if (item.isImage()) {
                FrameLayout thumbWrap = new FrameLayout(app);
                thumbWrap.setBackground(cardFill(theme.inputBg, theme.border, 12));
                ImageView iv = new ImageView(app);
                iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
                applyRoundedOutline(iv, 11);
                Attachment previewAtt = item.toPreviewAttachment();
                bindImageView(iv, previewAtt, t, dp(96));
                thumbWrap.addView(iv, new FrameLayout.LayoutParams(-1, -1));
                thumbWrap.setOnClickListener(v -> showImageLightbox(
                        item.name, sizeLabel(item.size), item.file, "", t));
                FrameLayout.LayoutParams twlp = new FrameLayout.LayoutParams(dp(64), dp(64), Gravity.BOTTOM | Gravity.START);
                chip.addView(thumbWrap, twlp);
            } else {
                LinearLayout fileCard = row();
                fileCard.setPadding(dp(8), dp(8), dp(22), dp(8));
                fileCard.setBackground(cardFill(theme.inputBg, theme.border, 12));
                TextView badge = buildFileTypeBadge(item.kind(), item.badgeLabel());
                fileCard.addView(badge);

                LinearLayout metaCol = col();
                metaCol.setPadding(dp(8), 0, 0, 0);
                TextView fn = text(item.name, 12.2f, true);
                fn.setSingleLine(true);
                fn.setEllipsize(TextUtils.TruncateAt.END);
                metaCol.addView(fn);
                TextView sz = text(sizeLabel(item.size), 11f, false);
                sz.setTextColor(color(theme.textMuted));
                metaCol.addView(sz);
                fileCard.addView(metaCol, flex());

                FrameLayout.LayoutParams fclp = new FrameLayout.LayoutParams(dp(160), dp(64), Gravity.BOTTOM | Gravity.START);
                chip.addView(fileCard, fclp);
            }

            // 右上角清爽圆形移除按钮
            TextView removeBtn = new TextView(app);
            removeBtn.setText("×");
            removeBtn.setTextSize(13f);
            removeBtn.setTypeface(null, Typeface.BOLD);
            removeBtn.setGravity(Gravity.CENTER);
            removeBtn.setTextColor(Color.WHITE);
            GradientDrawable removeBg = new GradientDrawable();
            removeBg.setShape(GradientDrawable.OVAL);
            removeBg.setColor(0xCC1E201E);
            removeBg.setStroke(Math.max(1, dp(1)), color(theme.surface));
            removeBtn.setBackground(removeBg);
            removeBtn.setContentDescription("移除 " + item.name);
            removeBtn.setEnabled(!busy);
            removeBtn.setOnClickListener(v -> {
                if (current(rev, t) && !state.busy(t) && index < draft.count()) {
                    draft.remove(index);
                    if (draft.count() == 0 && input.getText().toString().equals(ConversationMaterials.DEFAULT_TEXT)) {
                        input.setText("");
                    }
                    controls();
                }
            });
            FrameLayout.LayoutParams rblp = new FrameLayout.LayoutParams(dp(20), dp(20), Gravity.TOP | Gravity.END);
            chip.addView(removeBtn, rblp);
            previewStrip.addView(chip);
        }
    }

    private TextView buildFileTypeBadge(String kind, String badgeLabel) {
        TextView badge = new TextView(app);
        badge.setText(badgeLabel);
        badge.setTextSize(10.2f);
        badge.setTypeface(null, Typeface.BOLD);
        badge.setGravity(Gravity.CENTER);
        badge.setSingleLine(true);
        badge.setPadding(dp(7), dp(4), dp(7), dp(4));
        if ("pdf".equals(kind)) {
            badge.setTextColor(color(theme.amberTextHex()));
            badge.setBackground(cardFill(theme.amberSoftHex(), null, 8));
        } else if ("text".equals(kind)) {
            badge.setTextColor(color(theme.accentTextHex()));
            badge.setBackground(cardFill(theme.accentSoftHex(), null, 8));
        } else {
            badge.setTextColor(color(theme.textSecondary));
            badge.setBackground(cardFill(theme.surface, theme.border, 8));
        }
        return badge;
    }

    private String error(Exception problem) {
        return problem instanceof IllegalStateException && problem.getMessage() != null
                ? problem.getMessage() : "本次连接中断，请刷新后再试。";
    }

    private void scheduleNextTick() {
        mainHandler.removeCallbacks(tick);
        if (!shouldPollRemoteSession(active(), hostResumed)) return;
        Target cur = state.current;
        long baseDelay = state.pollIntervalMs(cur);
        boolean streamConnected = computer != null
                && ExoStreamHub.isStreamConnected()
                && ExoStreamHub.connectedToComputer(computer.hostId);
        boolean hasRealSessionPush = shouldSlowDownFallbackPoll(
                streamConnected, ExoStreamHub.hasActiveSessionPush());
        boolean thinking = cur != null && state.hasThinkingTurn(cur);
        long delay = computeAdaptivePollDelayMs(baseDelay, hasRealSessionPush, thinking);
        mainHandler.postDelayed(tick, delay);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!shouldPollRemoteSession(active(), hostResumed)) return;
            if (state.current != null && (wide || drawer.getVisibility() != View.VISIBLE)) {
                load(false, false);
                checkReceipt();
            }
            scheduleNextTick();
        }
    };

    private boolean current(int request, Target target) {
        return active() && state.accepts(request, target);
    }

    private void load(boolean earlier, boolean manual) {
        final Target t = state.current;
        final int rev = state.revision();
        if (t == null || pollExecutor.isShutdown()) return;
        final int reqEpoch = reloadCoordinator.tryBeginLoad(earlier, manual);
        if (reqEpoch < 0) return;
        older.setEnabled(false);
        String page = earlier ? cursor : "";
        pollExecutor.execute(() -> {
            try {
                Page data = client.history(t, page, manual);
                app.runOnUiThread(() -> {
                    if (!current(rev, t) || !reloadCoordinator.isEpochCurrent(reqEpoch)) {
                        return;
                    }
                    boolean needReplay = reloadCoordinator.finishLoadAndShouldReplay(reqEpoch);
                    boolean firstLoadCompleted = !initialHistoryLoaded;
                    initialHistoryLoaded = true;
                    older.setEnabled(true);
                    serverReceiptSupported = data.receiptSupported;
                    scope = data.notice;
                    if (!cleanText(data.runState).isEmpty()) {
                        String existingState = !cleanText(currentCatalogRunState).isEmpty()
                                ? currentCatalogRunState
                                : t.runState;
                        currentCatalogRunState = mergeCatalogRunState(existingState, data.runState);
                    }
                    boolean first = messages.isEmpty();
                    int prevY = history.getScrollY();
                    int prevHeight = timeline.getHeight();
                    boolean wasNearBottom = first || userPinnedToBottom || isNearBottom();
                    boolean changed = first || firstLoadCompleted || earlier || manual;

                    boolean pageChanged = RemoteConversationState.mergeServerPage(
                            messages, data.messages, earlier, !manual && data.receiptSupported);
                    if (pageChanged) {
                        changed = true;
                    }
                    state.putCachedMessages(t.key(), new ArrayList<>(messages.values()));
                    String newTailId = lastServerId();
                    boolean gotBrandNewMessage = !first && !earlier && !newTailId.isEmpty()
                            && !newTailId.equals(lastServerMessageTailId);
                    lastServerMessageTailId = newTailId;

                    // 收到最终回复后立即结束 hostBusy，确保顶栏与首页列表状态实时回到「空闲」
                    Message tailMsgForStatus = !newTailId.isEmpty() ? messages.get(newTailId) : null;
                    if (tailMsgForStatus != null
                            && "assistant".equals(tailMsgForStatus.role)
                            && "final_answer".equals(tailMsgForStatus.phase)
                            && !state.hasThinkingTurn(t)) {
                        state.setHostBusy(t, false);
                    }

                    if (earlier || first) cursor = data.nextCursor;
                    older.setVisibility(cursor.isEmpty() ? View.GONE : View.VISIBLE);

                    String liveStateWord = resolveLiveHeaderStateWord(
                            t, state.hasThinkingTurn(t), state.isHostBusy(t),
                            initialHistoryLoaded, currentCatalogRunState, messages.values());
                    boolean liveBusy = "思考中".equals(liveStateWord) || "运行中".equals(liveStateWord);
                    if (recentSpaces != null && !messages.isEmpty()) {
                        Message tailMsg = messages.get(newTailId);
                        String preview = tailMsg != null ? compactSummaryTitle(tailMsg.text) : "";
                        recentSpaces.updateLiveStatus(
                                spaceIdFor(t),
                                !preview.isEmpty() ? preview : null,
                                0,
                                liveBusy,
                                t.isWaiting(),
                                gotBrandNewMessage ? System.currentTimeMillis() : 0L);
                    }

                    if (changed) {
                        renderTimeline(t, wasNearBottom, earlier, prevY, prevHeight, gotBrandNewMessage);
                    } else {
                        updateHeaderMeta(t, state.hasThinkingTurn(t));
                    }
                    if (!state.hasActiveUncertainTurn(t) && !messages.isEmpty()) {
                        state.uncertain(t, false);
                        if (bannerClickableForReceipt) {
                            hideBanner();
                        }
                    }
                    if (!earlier && manual && nextLookup == 0) checkReceipt();
                    if (needReplay) {
                        load(false, reloadCoordinator.consumePendingManual());
                        return;
                    }
                    scheduleNextTick();
                });
            } catch (Exception problem) {
                app.runOnUiThread(() -> {
                    if (!current(rev, t) || !reloadCoordinator.isEpochCurrent(reqEpoch)) {
                        return;
                    }
                    boolean needReplay = reloadCoordinator.finishLoadAndShouldReplay(reqEpoch);
                    boolean firstLoadCompleted = !initialHistoryLoaded;
                    initialHistoryLoaded = true;
                    older.setEnabled(true);
                    if (firstLoadCompleted && messages.isEmpty()) {
                        renderTimeline(t, false, false);
                    }
                    if (manual || messages.isEmpty()) {
                        showBanner(error(problem), "error", false);
                    }
                    if (needReplay) {
                        load(false, reloadCoordinator.consumePendingManual());
                    }
                });
            }
        });
    }

    private String lastServerId() {
        String id = "";
        for (Message m : messages.values()) id = m.id;
        return id;
    }

    private void renderTimeline(Target t, boolean autoScrollBottom, boolean preserveEarlierScroll) {
        renderTimeline(t, autoScrollBottom, preserveEarlierScroll, history.getScrollY(), timeline.getHeight(), false);
    }

    private void renderTimeline(
            Target t,
            boolean autoScrollBottom,
            boolean preserveEarlierScroll,
            int prevScrollY,
            int prevTimelineHeight,
            boolean showNewBelowPillIfScrolledUp
    ) {
        if (t == null) return;
        int rev = state.revision();
        List<RemoteTurnStore.Entry> routes = renderTurns(t);
        RemoteConversationState.MergedTimeline merged = state.mergeTimeline(t, messages.values(), attachmentStore);

        if (merged.items.isEmpty() && !merged.showThinkingBubble) {
            stopThinkingPulse();
            boundTimelineRows.clear();
            renderedRowSnapshots.clear();
            thinkingBubbleView = null;
            timeline.removeAllViews();
            emptyBox.setVisibility(View.VISIBLE);
            if (!initialHistoryLoaded) {
                emptyTitle.setText("正在同步最近对话…");
                emptySub.setText("正在从电脑拉取 " + t.hostName() + " 的最近消息");
            } else {
                emptyTitle.setText("还没有可见对话消息");
                emptySub.setText("发一句消息或点左下角 + 附一张图给 " + t.hostName() + " 试试看。");
            }
            updateHeaderMeta(t, false);
            return;
        }
        emptyBox.setVisibility(View.GONE);

        // 为每条气泡构建稳定 rowKey 与 fingerprint，执行增量更新，保住用户文本选区与已加载缩略图
        List<RowSnapshot> nextSnapshots = new ArrayList<>(merged.items.size());
        Map<String, RemoteConversationState.DisplayItem> itemByKey = new LinkedHashMap<>();
        Set<String> usedKeys = new LinkedHashSet<>();
        for (int i = 0; i < merged.items.size(); i++) {
            RemoteConversationState.DisplayItem item = merged.items.get(i);
            String key = buildStableRowKey(item, i, usedKeys);
            usedKeys.add(key);
            String fp = buildRowFingerprint(item, serverReceiptSupported, routes);
            nextSnapshots.add(new RowSnapshot(key, fp));
            itemByKey.put(key, item);
        }

        TimelineDiffPlan diff = computeIncrementalPlan(renderedRowSnapshots, nextSnapshots);
        boolean structureChanged = !diff.removedKeys.isEmpty() || diff.replacedCount > 0 || diff.insertedCount > 0;

        for (String removedKey : diff.removedKeys) {
            BoundTimelineRow old = boundTimelineRows.remove(removedKey);
            if (old != null && old.view.getParent() == timeline) {
                timeline.removeView(old.view);
            }
        }

        List<View> orderedViews = new ArrayList<>(nextSnapshots.size() + 1);
        Map<String, BoundTimelineRow> nextBoundRows = new LinkedHashMap<>();
        for (RowAction action : diff.actions) {
            RemoteConversationState.DisplayItem item = itemByKey.get(action.key);
            RowSnapshot snap = nextSnapshots.get(action.nextIndex);
            BoundTimelineRow existing = boundTimelineRows.get(action.key);
            View rowView;
            if (action.kind == RowActionKind.REUSE && existing != null) {
                rowView = existing.view;
            } else {
                if (existing != null && existing.view.getParent() == timeline) {
                    timeline.removeView(existing.view);
                }
                rowView = buildMessageRow(t, rev, item, routes);
            }
            nextBoundRows.put(action.key, new BoundTimelineRow(action.key, snap.fingerprint, rowView));
            orderedViews.add(rowView);
        }
        boundTimelineRows.clear();
        boundTimelineRows.putAll(nextBoundRows);
        renderedRowSnapshots = nextSnapshots;

        if (merged.showThinkingBubble) {
            if (thinkingBubbleView == null) {
                thinkingBubbleView = buildThinkingBubble(t);
                if (windowHasFocus) startThinkingPulse();
                structureChanged = true;
            }
            orderedViews.add(thinkingBubbleView);
        } else if (thinkingBubbleView != null) {
            stopThinkingPulse();
            if (thinkingBubbleView.getParent() == timeline) {
                timeline.removeView(thinkingBubbleView);
            }
            thinkingBubbleView = null;
            structureChanged = true;
        }

        // 就地对齐子 View 顺序，未变且已在正确位置的 View 完全不 detach
        Set<View> retained = new LinkedHashSet<>(orderedViews);
        for (int i = timeline.getChildCount() - 1; i >= 0; i--) {
            if (!retained.contains(timeline.getChildAt(i))) {
                timeline.removeViewAt(i);
            }
        }
        for (int i = 0; i < orderedViews.size(); i++) {
            View v = orderedViews.get(i);
            if (i < timeline.getChildCount() && timeline.getChildAt(i) == v) continue;
            if (v.getParent() == timeline) timeline.removeView(v);
            timeline.addView(v, i);
        }

        updateHeaderMeta(t, merged.showThinkingBubble);

        if (!structureChanged && !preserveEarlierScroll) {
            return;
        }
        history.post(() -> {
            if (!current(rev, t)) return;
            if (preserveEarlierScroll) {
                history.scrollTo(0, prevScrollY + Math.max(0, timeline.getHeight() - prevTimelineHeight));
            } else if (autoScrollBottom) {
                scrollToBottom(false);
            } else if (showNewBelowPillIfScrolledUp && !isNearBottom()) {
                hasUnreadBelow = true;
                jumpToBottom.setVisibility(View.VISIBLE);
            }
        });
    }

    private static String buildStableRowKey(
            RemoteConversationState.DisplayItem item,
            int index,
            Set<String> usedKeys
    ) {
        String base;
        if (item.fromServer && item.message != null && !item.message.id.isEmpty()) {
            base = "srv:" + item.message.id;
        } else if (item.optimistic != null && !item.optimistic.localId.isEmpty()) {
            base = (item.message != null && "assistant".equals(item.message.role) ? "opt-r:" : "opt:")
                    + item.optimistic.localId;
        } else {
            base = "idx:" + index;
        }
        String candidate = base;
        int suffix = 1;
        while (usedKeys.contains(candidate)) {
            candidate = base + "#" + (suffix++);
        }
        return candidate;
    }

    private static String buildRowFingerprint(
            RemoteConversationState.DisplayItem item,
            boolean receiptSupported,
            List<RemoteTurnStore.Entry> routes
    ) {
        Message m = item.message;
        StringBuilder sb = new StringBuilder();
        sb.append(item.fromServer ? 'S' : 'O').append('|')
                .append(m.id).append('|').append(m.role).append('|').append(m.phase)
                .append('|').append(m.text.length()).append(':').append(m.text.hashCode())
                .append('|').append(m.deliveryId).append('|').append(m.attachments.size());
        for (Attachment att : m.attachments) {
            sb.append(',').append(att.attachmentId).append('/')
                    .append(att.localPath.hashCode()).append('/')
                    .append(att.mediaToken).append('/').append(att.remoteUrl);
        }
        if (item.collapsedCommentary != null) {
            sb.append("|cc:").append(item.collapsedCommentary.id).append(':')
                    .append(item.commentaryAlmostIdentical ? '1' : '0');
        }
        if (m.isInternalRelay()) {
            sb.append("|relay:").append(m.relaySenderLabel()).append(':')
                    .append(m.relayDisplayBody().hashCode());
        }
        if (item.optimistic != null) {
            sb.append('|').append(item.optimistic.status).append(':')
                    .append(item.optimistic.progressText).append(':')
                    .append(item.optimistic.errorDetail);
        }
        if (receiptSupported && item.fromServer && "user".equals(m.role)) {
            Receipt route = RemoteTurnStore.exact(routes, m);
            sb.append('|').append(route != null ? route.requestId + ":" + route.state + ":" + route.statusText : "");
        }
        return sb.toString();
    }

    private View buildMessageRow(
            Target t,
            int rev,
            RemoteConversationState.DisplayItem item,
            List<RemoteTurnStore.Entry> routes
    ) {
        Message message = item.message;
        RemoteConversationState.OptimisticTurn opt = item.optimistic;
        boolean internalRelay = message.isInternalRelay();
        boolean self = "user".equals(message.role) && !internalRelay;

        LinearLayout outer = col();
        LinearLayout.LayoutParams outerLp = new LinearLayout.LayoutParams(-1, -2);
        outerLp.setMargins(dp(self ? 44 : 8), dp(5), dp(self ? 8 : 28), dp(5));
        outer.setLayoutParams(outerLp);

        LinearLayout bubble = col();
        if (internalRelay) {
            // 内部协作信封脱壳：左对齐柔和来源卡，绝不冒充机主绿气泡
            bubble.setBackground(cardFill(theme.inputBg, theme.border, 14));
            bubble.setPadding(dp(12), dp(10), dp(12), dp(10));

            LinearLayout relayHead = row();
            relayHead.setPadding(0, 0, 0, dp(6));
            ImageView linkIcon = new ImageView(app);
            linkIcon.setImageDrawable(MonoIcons.create(app, MonoIcons.Icon.LINK, 13, color(theme.accentTextHex())));
            relayHead.addView(linkIcon, new LinearLayout.LayoutParams(dp(13), dp(13)));
            TextView relayTitle = text(message.relaySenderLabel(), 12f, true);
            relayTitle.setTextColor(color(theme.accentTextHex()));
            LinearLayout.LayoutParams rtlp = new LinearLayout.LayoutParams(-2, -2);
            rtlp.setMarginStart(dp(6));
            relayHead.addView(relayTitle, rtlp);
            bubble.addView(relayHead);

            if (!message.attachments.isEmpty()) {
                bubble.addView(buildAttachmentsContainer(message.attachments, t));
            }
            String cleanRelayBody = message.relayDisplayBody();
            if (!cleanRelayBody.trim().isEmpty()) {
                LinearLayout body = col();
                if (!message.attachments.isEmpty()) body.setPadding(0, dp(6), 0, 0);
                MarkdownRenderer.renderInto(app, body, cleanRelayBody, theme, 14f, theme.textPrimary);
                bubble.addView(body);
            }
            if (!cleanRelayBody.trim().isEmpty()) {
                LinearLayout relayMetaBar = row();
                relayMetaBar.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
                relayMetaBar.setPadding(0, dp(6), 0, 0);
                TextView copyLink = text("复制", 11f, false);
                copyLink.setTextColor(color(theme.textMuted));
                copyLink.setPadding(dp(2), dp(2), dp(2), dp(2));
                copyLink.setOnClickListener(v -> copyToClipboard(cleanRelayBody));
                relayMetaBar.addView(copyLink);
                bubble.addView(relayMetaBar);
            }
            outer.addView(bubble);
            return outer;
        }

        String strokeHex = (opt != null && opt.status == RemoteConversationState.OptimisticStatus.FAILED)
                ? ThemeManager.SEMANTIC_RED
                : (opt != null && (opt.status == RemoteConversationState.OptimisticStatus.UNCERTAIN
                        || opt.status == RemoteConversationState.OptimisticStatus.ENDED))
                ? ThemeManager.SEMANTIC_AMBER
                : theme.border;
        bubble.setBackground(bubbleFill(self ? theme.userCard : theme.surface, strokeHex, self));
        bubble.setPadding(dp(12), dp(9), dp(12), dp(9));

        if (!self) {
            LinearLayout headerRow = row();
            headerRow.setPadding(0, 0, 0, dp(5));
            ImageView spark = new ImageView(app);
            spark.setImageDrawable(MonoIcons.create(app, MonoIcons.Icon.SPARK, 13, color(theme.accentTextHex())));
            headerRow.addView(spark, new LinearLayout.LayoutParams(dp(13), dp(13)));
            TextView senderName = text(message.hostName.isEmpty() ? t.hostName() : message.hostName, 12f, true);
            senderName.setTextColor(color(theme.accentTextHex()));
            LinearLayout.LayoutParams snlp = new LinearLayout.LayoutParams(-2, -2);
            snlp.setMarginStart(dp(5));
            headerRow.addView(senderName, snlp);
            if ("commentary".equals(message.phase)) {
                TextView phaseTag = new TextView(app);
                phaseTag.setText("工作进展");
                phaseTag.setTextSize(10.3f);
                phaseTag.setTypeface(null, Typeface.BOLD);
                phaseTag.setTextColor(color(theme.textSecondary));
                phaseTag.setPadding(dp(6), dp(1), dp(6), dp(1));
                phaseTag.setBackground(cardFill(theme.bg, theme.border, 99));
                LinearLayout.LayoutParams ptlp = new LinearLayout.LayoutParams(-2, -2);
                ptlp.setMarginStart(dp(6));
                headerRow.addView(phaseTag, ptlp);
            }
            bubble.addView(headerRow);

            // 若前一条高度重合的 commentary 含少量额外过程信息，提供 1 行可按需展开的轻折叠条；几乎完全相同时静默折叠
            if (item.collapsedCommentary != null && !item.commentaryAlmostIdentical
                    && !item.collapsedCommentary.text.trim().isEmpty()) {
                LinearLayout collapseWrap = col();
                collapseWrap.setPadding(dp(8), dp(5), dp(8), dp(5));
                collapseWrap.setBackground(cardFill(theme.bg, theme.border, 10));
                LinearLayout.LayoutParams cwLp = new LinearLayout.LayoutParams(-1, -2);
                cwLp.bottomMargin = dp(6);
                collapseWrap.setLayoutParams(cwLp);

                TextView toggleNote = text("已折叠重复工作进展 ▾", 11.5f, false);
                toggleNote.setTextColor(color(theme.textSecondary));
                collapseWrap.addView(toggleNote);

                LinearLayout collapsedBody = col();
                collapsedBody.setVisibility(View.GONE);
                collapsedBody.setPadding(0, dp(4), 0, 0);
                MarkdownRenderer.renderInto(
                        app, collapsedBody, item.collapsedCommentary.text, theme, 13f, theme.textSecondary);
                collapseWrap.addView(collapsedBody);

                toggleNote.setOnClickListener(v -> {
                    boolean show = collapsedBody.getVisibility() != View.VISIBLE;
                    collapsedBody.setVisibility(show ? View.VISIBLE : View.GONE);
                    toggleNote.setText(show ? "收起工作进展 ▴" : "已折叠重复工作进展 ▾");
                });
                bubble.addView(collapseWrap);
            }
        }

        // 气泡内多模态图片网格与文件卡片
        if (!message.attachments.isEmpty()) {
            View mediaBlock = buildAttachmentsContainer(message.attachments, t);
            bubble.addView(mediaBlock);
        }

        // 正文（用户气泡自动剥离电脑注入的「来自手机 · 时间」机器前缀；纯默认附件占位句不重复显示）
        String bodyText = self ? stripMobileTimePrefix(message.text) : message.text;
        boolean hideRedundantDefault = self && !message.attachments.isEmpty()
                && (ConversationMaterials.DEFAULT_TEXT.equals(bodyText.trim())
                || "[发送了图片/附件]".equals(bodyText.trim()));
        if (!hideRedundantDefault && !bodyText.trim().isEmpty()) {
            LinearLayout body = col();
            if (!message.attachments.isEmpty()) {
                body.setPadding(0, dp(6), 0, 0);
            }
            MarkdownRenderer.renderInto(app, body, bodyText, theme, 14.3f, theme.textPrimary);
            bubble.addView(body);
        }

        // 极简底部状态与轻操作行
        LinearLayout metaBar = row();
        metaBar.setGravity(self ? (Gravity.CENTER_VERTICAL | Gravity.END) : (Gravity.CENTER_VERTICAL | Gravity.START));
        metaBar.setPadding(0, dp(6), 0, 0);

        if (self && opt != null) {
            String badge = opt.statusBadgeText();
            if (!badge.isEmpty()) {
                TextView statusLabel = text(badge, 11f, opt.status == RemoteConversationState.OptimisticStatus.FAILED
                        || opt.status == RemoteConversationState.OptimisticStatus.UNCERTAIN
                        || opt.status == RemoteConversationState.OptimisticStatus.ENDED);
                if (opt.status == RemoteConversationState.OptimisticStatus.FAILED) {
                    statusLabel.setTextColor(color(theme.redTextHex()));
                    statusLabel.setOnClickListener(v -> retryFailedOptimistic(t, opt));
                } else if (opt.status == RemoteConversationState.OptimisticStatus.ENDED) {
                    statusLabel.setTextColor(color(theme.amberTextHex()));
                    Receipt route = findRouteForTurn(routes, message, opt);
                    if (route != null && serverReceiptSupported) {
                        statusLabel.setOnClickListener(v -> {
                            if (current(rev, t)) query(t, route, true);
                        });
                    }
                } else if (opt.status == RemoteConversationState.OptimisticStatus.UNCERTAIN) {
                    statusLabel.setTextColor(color(theme.amberTextHex()));
                    statusLabel.setOnClickListener(v -> {
                        if (current(rev, t)) {
                            load(false, true);
                            checkReceipt();
                        }
                    });
                } else if (opt.status == RemoteConversationState.OptimisticStatus.SENT_THINKING) {
                    statusLabel.setTextColor(color(theme.accentTextHex()));
                } else {
                    statusLabel.setTextColor(color(theme.textMuted));
                }
                metaBar.addView(statusLabel);
                if (opt.status == RemoteConversationState.OptimisticStatus.FAILED) {
                    TextView deleteLink = text("删除", 11f, false);
                    deleteLink.setTextColor(color(theme.redTextHex()));
                    deleteLink.setPadding(dp(10), dp(2), dp(2), dp(2));
                    deleteLink.setOnClickListener(v -> deleteFailedOptimistic(t, opt));
                    metaBar.addView(deleteLink);
                } else if (opt.status == RemoteConversationState.OptimisticStatus.UNCERTAIN
                        || opt.status == RemoteConversationState.OptimisticStatus.ENDED
                        || (!item.fromServer
                        && opt.status == RemoteConversationState.OptimisticStatus.SENT_THINKING
                        && !state.hasThinkingTurn(t))) {
                    TextView removeLink = text("移除", 11f, false);
                    removeLink.setTextColor(color(theme.textMuted));
                    removeLink.setPadding(dp(10), dp(2), dp(2), dp(2));
                    removeLink.setOnClickListener(v -> deleteFailedOptimistic(t, opt));
                    metaBar.addView(removeLink);
                }
            }
        }

        if (!bodyText.trim().isEmpty()) {
            TextView copyLink = text("复制", 11f, false);
            copyLink.setTextColor(color(theme.textMuted));
            copyLink.setPadding(dp(8), dp(2), dp(2), dp(2));
            copyLink.setOnClickListener(v -> copyToClipboard(bodyText));
            metaBar.addView(copyLink);
        }

        if (self && serverReceiptSupported && item.fromServer) {
            Receipt route = RemoteTurnStore.exact(routes, message);
            if (route != null) {
                TextView lookupLink = text("查看进度", 11f, false);
                lookupLink.setTextColor(color(theme.accentTextHex()));
                lookupLink.setPadding(dp(8), dp(2), dp(2), dp(2));
                lookupLink.setOnClickListener(v -> {
                    if (current(rev, t)) query(t, route, true);
                });
                metaBar.addView(lookupLink);
            }
        }

        if (metaBar.getChildCount() > 0) {
            bubble.addView(metaBar);
        }

        outer.addView(bubble);
        return outer;
    }

    private View buildAttachmentsContainer(List<Attachment> list, Target target) {
        LinearLayout container = col();
        List<Attachment> images = new ArrayList<>();
        List<Attachment> files = new ArrayList<>();
        for (Attachment att : list) {
            if (att.isImage()) images.add(att);
            else files.add(att);
        }

        if (images.size() == 1) {
            Attachment img = images.get(0);
            FrameLayout card = buildSingleImageTile(img, target, dp(224), dp(168), true);
            container.addView(card);
        } else if (images.size() > 1) {
            LinearLayout grid = col();
            for (int i = 0; i < images.size(); i += 2) {
                LinearLayout pair = row();
                if (i > 0) {
                    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-1, -2);
                    plp.topMargin = dp(6);
                    pair.setLayoutParams(plp);
                }
                FrameLayout left = buildSingleImageTile(images.get(i), target, dp(108), dp(108), false);
                pair.addView(left, new LinearLayout.LayoutParams(dp(108), dp(108)));
                if (i + 1 < images.size()) {
                    FrameLayout right = buildSingleImageTile(images.get(i + 1), target, dp(108), dp(108), false);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(dp(108), dp(108));
                    rlp.setMarginStart(dp(6));
                    pair.addView(right, rlp);
                }
                grid.addView(pair);
            }
            container.addView(grid);
        }

        for (int i = 0; i < files.size(); i++) {
            Attachment fileAtt = files.get(i);
            LinearLayout fileCard = row();
            fileCard.setPadding(dp(9), dp(8), dp(10), dp(8));
            fileCard.setBackground(cardFill(theme.bg, theme.border, 10));
            LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(-1, -2);
            if (i > 0 || !images.isEmpty()) flp.topMargin = dp(6);
            fileCard.setLayoutParams(flp);

            fileCard.addView(buildFileTypeBadge(fileAtt.kind, fileAtt.badgeLabel()));
            LinearLayout textCol = col();
            textCol.setPadding(dp(8), 0, 0, 0);
            TextView fn = text(fileAtt.name, 12.6f, true);
            fn.setSingleLine(true);
            fn.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(fn);
            if (fileAtt.sizeBytes > 0) {
                TextView sz = text(sizeLabel(fileAtt.sizeBytes), 11f, false);
                sz.setTextColor(color(theme.textMuted));
                textCol.addView(sz);
            }
            fileCard.addView(textCol, flex());
            boolean cachedOrLocal = resolveExistingFile(fileAtt) != null;
            boolean hasRemote = !cleanText(fileAtt.mediaToken).isEmpty();
            TextView actionLbl = text(cachedOrLocal || hasRemote ? "打开" : "", 12f, true);
            actionLbl.setTextColor(color(theme.accentTextHex()));
            actionLbl.setPadding(dp(8), dp(2), dp(2), dp(2));
            if (cachedOrLocal || hasRemote) {
                fileCard.addView(actionLbl);
                fileCard.setClickable(true);
                fileCard.setOnClickListener(v -> openFileAttachment(fileAtt, target, actionLbl));
                if (!cachedOrLocal && hasRemote
                        && (fileAtt.sizeBytes <= 0 || fileAtt.sizeBytes <= RemoteCodexChat.MAX_MEDIA_DOWNLOAD_BYTES)) {
                    prefetchFileAttachment(fileAtt, target);
                }
            }
            container.addView(fileCard);
        }
        return container;
    }

    private void prefetchFileAttachment(Attachment att, Target target) {
        if (att == null || target == null || mediaPool.isShutdown()) return;
        String token = cleanText(att.mediaToken);
        if (token.isEmpty() || attachmentStore.getCachedMediaFile(token) != null) return;
        if (!inFlightFileDownloads.add(token)) return;
        mediaPool.execute(() -> {
            try {
                MediaPayload payload = client.fetchSessionMedia(target, token);
                attachmentStore.saveDownloadedMediaWithName(
                        token,
                        payload.name.isEmpty() ? att.name : payload.name,
                        payload.mimeType,
                        payload.bytes);
            } catch (Throwable ignored) {
                // 静默预下载失败不影响用户点击时手动下载重试
            } finally {
                inFlightFileDownloads.remove(token);
            }
        });
    }

    private void openFileAttachment(Attachment att, Target target, TextView actionLabel) {
        if (att == null) return;
        File existing = resolveExistingFile(att);
        if (existing != null && existing.isFile()) {
            launchLocalFileView(existing, att.name, "");
            return;
        }
        String token = cleanText(att.mediaToken);
        if (token.isEmpty() || target == null || mediaPool.isShutdown()) {
            Toast.makeText(app, "该文件暂不支持直接打开", Toast.LENGTH_SHORT).show();
            return;
        }
        if (actionLabel != null) actionLabel.setText("下载中…");
        mediaPool.execute(() -> {
            File file = attachmentStore.getCachedMediaFile(token);
            String mime = "";
            String finalName = att.name;
            String err = "";
            if (file == null || !file.isFile()) {
                try {
                    MediaPayload payload = client.fetchSessionMedia(target, token);
                    mime = payload.mimeType;
                    if (!payload.name.isEmpty()) finalName = payload.name;
                    file = attachmentStore.saveDownloadedMediaWithName(token, finalName, mime, payload.bytes);
                } catch (Exception e) {
                    err = error(e);
                }
            }
            final File readyFile = file;
            final String readyMime = mime;
            final String readyName = finalName;
            final String failMsg = err;
            mainHandler.post(() -> {
                if (actionLabel != null) actionLabel.setText("打开");
                if (!active()) return;
                if (readyFile != null && readyFile.isFile()) {
                    launchLocalFileView(readyFile, readyName, readyMime);
                } else {
                    Toast.makeText(app, failMsg.isEmpty() ? "文件下载失败，请稍后重试" : failMsg, Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private void launchLocalFileView(File file, String displayName, String mimeHint) {
        if (file == null || !file.isFile()) return;
        String safeName = cleanText(displayName).isEmpty() ? file.getName() : displayName.trim();
        String mime = (!cleanText(mimeHint).isEmpty() && !"application/octet-stream".equalsIgnoreCase(mimeHint.trim()))
                ? mimeHint.trim()
                : CameraCaptureProvider.inferMimeForName(safeName);
        mediaPool.execute(() -> {
            byte[] bytes = null;
            try (java.io.FileInputStream fis = new java.io.FileInputStream(file)) {
                java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream((int) Math.min(file.length(), 1024 * 1024));
                byte[] buf = new byte[16384];
                int n;
                while ((n = fis.read(buf)) > 0) bos.write(buf, 0, n);
                bytes = bos.toByteArray();
            } catch (Throwable ignored) {}
            final byte[] data = bytes;
            if (data == null || data.length == 0) {
                mainHandler.post(() -> Toast.makeText(app, "无法读取文件内容", Toast.LENGTH_SHORT).show());
                return;
            }
            android.net.Uri sharedUri = null;
            try {
                sharedUri = CameraCaptureProvider.saveAndCreateSharedFileUri(
                        app.getApplicationContext(), safeName, data);
            } catch (Throwable ignored) {}
            final android.net.Uri uri = sharedUri;
            Runnable openExternal = uri == null ? null : () -> {
                try {
                    Intent view = new Intent(Intent.ACTION_VIEW);
                    view.setDataAndType(uri, mime);
                    view.setClipData(android.content.ClipData.newRawUri("", uri));
                    view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    app.startActivity(view);
                    return;
                } catch (Throwable ignored) {}
                try {
                    Intent view = new Intent(Intent.ACTION_VIEW);
                    view.setDataAndType(uri, mime);
                    view.setClipData(android.content.ClipData.newRawUri("", uri));
                    view.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    Intent chooser = Intent.createChooser(view, "选择应用打开文件");
                    chooser.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    app.startActivity(chooser);
                } catch (Throwable ignored) {
                    Toast.makeText(app, "手机里暂时没有能打开这类文件的应用", Toast.LENGTH_SHORT).show();
                }
            };
            mainHandler.post(() -> {
                if (!active()) return;
                if (ChatAttachmentMedia.tryOpenInlineDocument(
                        app, data, safeName, mime, openExternal,
                        (previewTitle, targetItemName, feedbackText) -> {
                            String formatted = RichContentViewerDialog.formatFeedbackMessage(
                                    previewTitle, targetItemName, feedbackText);
                            if (!formatted.isEmpty()) {
                                input.setText(formatted);
                                input.setSelection(formatted.length());
                                submit();
                            }
                        })) {
                    return;
                }
                if (openExternal != null) {
                    openExternal.run();
                } else {
                    Toast.makeText(app, "手机里暂时没有能打开这类文件的应用", Toast.LENGTH_SHORT).show();
                }
            });
        });
    }

    private FrameLayout buildSingleImageTile(
            Attachment img, Target target, int widthPx, int heightPx, boolean isSingleTile) {
        FrameLayout frame = new FrameLayout(app);
        frame.setLayoutParams(new LinearLayout.LayoutParams(widthPx, heightPx));
        frame.setBackground(cardFill(theme.inputBg, theme.border, 12));

        // 柔和占位（图片未解码或老记录无本机/服务端副本时仍优雅展示）
        LinearLayout placeholder = col();
        placeholder.setGravity(Gravity.CENTER);
        placeholder.setPadding(dp(8), dp(8), dp(8), dp(8));
        ImageView phIcon = new ImageView(app);
        phIcon.setImageDrawable(MonoIcons.create(app, MonoIcons.Icon.IMAGE, 22, color(theme.textMuted)));
        placeholder.addView(phIcon, new LinearLayout.LayoutParams(dp(22), dp(22)));
        TextView phName = text(img.name, 11f, false);
        phName.setGravity(Gravity.CENTER);
        phName.setSingleLine(true);
        phName.setEllipsize(TextUtils.TruncateAt.END);
        phName.setTextColor(color(theme.textMuted));
        phName.setPadding(0, dp(4), 0, 0);
        placeholder.addView(phName);
        frame.addView(placeholder, new FrameLayout.LayoutParams(-1, -1));

        ImageView iv = new ImageView(app);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        applyRoundedOutline(iv, 11);
        frame.addView(iv, new FrameLayout.LayoutParams(-1, -1));

        int reqPx = isSingleTile ? Math.max(dp(238), dp(240)) : Math.max(widthPx, heightPx);
        bindImageView(frame, placeholder, iv, img, target, reqPx, isSingleTile);
        frame.setOnClickListener(v -> {
            File localFile = resolveExistingFile(img);
            if (localFile != null || !img.mediaToken.isEmpty()) {
                showImageLightbox(img.name,
                        img.sizeBytes > 0 ? sizeLabel(img.sizeBytes) : "",
                        localFile, img.mediaToken, target);
            } else {
                Toast.makeText(app, "旧记录未保存原图，电脑端更新后支持云端原图回看。", Toast.LENGTH_SHORT).show();
            }
        });
        return frame;
    }

    private void applyBitmapToImageTile(
            FrameLayout frame,
            View placeholder,
            ImageView iv,
            Bitmap bmp,
            boolean isSingleTile
    ) {
        if (iv == null || bmp == null || bmp.isRecycled()) return;
        int bw = bmp.getWidth();
        int bh = bmp.getHeight();
        if (isSingleTile && frame != null && bw > 0 && bh > 0) {
            float density = app.getResources().getDisplayMetrics().density;
            ImageTileLayoutSpec spec = computeSingleImageTileLayout(bw, bh, density);
            iv.setScaleType(spec.useFitCenter ? ImageView.ScaleType.FIT_CENTER : ImageView.ScaleType.CENTER_CROP);
            ViewGroup.LayoutParams lp = frame.getLayoutParams();
            if (lp != null && (lp.width != spec.widthPx || lp.height != spec.heightPx)) {
                lp.width = spec.widthPx;
                lp.height = spec.heightPx;
                frame.setLayoutParams(lp);
            }
        } else if (!isSingleTile && bw > 0 && bh > 0) {
            iv.setScaleType(shouldUseFitCenterForMultiGrid(bw, bh)
                    ? ImageView.ScaleType.FIT_CENTER
                    : ImageView.ScaleType.CENTER_CROP);
        }
        if (placeholder != null) {
            placeholder.setVisibility(View.GONE);
        }
        iv.setImageBitmap(bmp);
    }

    private File resolveExistingFile(Attachment att) {
        if (att == null) return null;
        if (!att.localPath.isEmpty()) {
            File f = new File(att.localPath);
            if (f.isFile() && f.length() > 0) return f;
        }
        if (!att.mediaToken.isEmpty()) {
            return attachmentStore.getCachedMediaFile(att.mediaToken);
        }
        return null;
    }

    private void bindImageView(ImageView iv, Attachment att, Target target, int reqPx) {
        bindImageView(null, null, iv, att, target, reqPx, false);
    }

    private void bindImageView(
            FrameLayout frame,
            View placeholder,
            ImageView iv,
            Attachment att,
            Target target,
            int reqPx,
            boolean isSingleTile
    ) {
        if (iv == null || att == null) return;
        String cacheKey = !att.localPath.isEmpty()
                ? "p:" + att.localPath + ":" + reqPx
                : (!att.mediaToken.isEmpty() ? "t:" + att.mediaToken + ":" + reqPx : "");
        if (cacheKey.isEmpty()) return;
        iv.setTag(cacheKey);
        Bitmap cached = thumbCache.get(cacheKey);
        if (cached != null && !cached.isRecycled()) {
            applyBitmapToImageTile(frame, placeholder, iv, cached, isSingleTile);
            return;
        }
        File existing = resolveExistingFile(att);
        if (existing != null) {
            decodeFileAsync(frame, placeholder, iv, cacheKey, existing, reqPx, isSingleTile);
            return;
        }
        if (!att.mediaToken.isEmpty() && target != null) {
            fetchRemoteMediaAndBind(frame, placeholder, iv, cacheKey, att, target, reqPx, isSingleTile);
        }
    }

    private void decodeFileAsync(
            FrameLayout frame,
            View placeholder,
            ImageView iv,
            String cacheKey,
            File file,
            int reqPx,
            boolean isSingleTile
    ) {
        if (mediaPool.isShutdown()) return;
        mediaPool.execute(() -> {
            Bitmap bmp = RemoteAttachmentStore.decodeSampledBitmap(file, reqPx, reqPx);
            if (bmp == null) return;
            thumbCache.put(cacheKey, bmp);
            mainHandler.post(() -> {
                if (active() && cacheKey.equals(iv.getTag()) && !bmp.isRecycled()) {
                    applyBitmapToImageTile(frame, placeholder, iv, bmp, isSingleTile);
                }
            });
        });
    }

    private void fetchRemoteMediaAndBind(
            FrameLayout frame,
            View placeholder,
            ImageView iv,
            String cacheKey,
            Attachment att,
            Target target,
            int reqPx,
            boolean isSingleTile
    ) {
        if (mediaPool.isShutdown() || iv == null || att == null || att.mediaToken.isEmpty()) return;
        final int rev = state.revision();
        ImageBindObserver observer = new ImageBindObserver(
                frame, placeholder, iv, cacheKey, reqPx, rev, target, isSingleTile);
        // 即使已有在途下载，也把新 ImageView 挂入多观察者队列，彻底杜绝视图重建后永久灰块
        boolean shouldStartDownload = mediaObservers.register(att.mediaToken, observer);
        if (!shouldStartDownload) return;
        mediaPool.execute(() -> {
            try {
                MediaPayload payload = client.fetchSessionMedia(target, att.mediaToken);
                File saved = attachmentStore.saveDownloadedMedia(att.mediaToken, payload.mimeType, payload.bytes);
                List<ImageBindObserver> waiters = mediaObservers.completeAndDrain(att.mediaToken);
                if (saved == null || waiters.isEmpty()) return;
                Map<Integer, Bitmap> decodedBySize = new HashMap<>();
                for (ImageBindObserver w : waiters) {
                    ImageView view = w.viewRef.get();
                    if (view == null) continue;
                    Bitmap bmp = decodedBySize.get(w.reqPx);
                    if (bmp == null) {
                        bmp = RemoteAttachmentStore.decodeSampledBitmap(saved, w.reqPx, w.reqPx);
                        if (bmp != null) {
                            decodedBySize.put(w.reqPx, bmp);
                        }
                    }
                    if (bmp != null) {
                        thumbCache.put(w.cacheKey, bmp);
                        final Bitmap finalBmp = bmp;
                        mainHandler.post(() -> {
                            ImageView liveView = w.viewRef.get();
                            if (liveView != null && current(w.revision, w.target)
                                    && w.cacheKey.equals(liveView.getTag()) && !finalBmp.isRecycled()) {
                                applyBitmapToImageTile(
                                        w.frameRef.get(), w.placeholderRef.get(), liveView, finalBmp, w.isSingleTile);
                            }
                        });
                    }
                }
            } catch (Throwable ignored) {
                // 拉取失败清空在途队列，保留占位卡以便下次刷新或点击看图重试
                mediaObservers.failAndClear(att.mediaToken);
            }
        });
    }

    /**
     * 动态「正在思考与执行…」活态气泡（紧跟在已送达的用户气泡下方）。
     */
    private View buildThinkingBubble(Target target) {
        LinearLayout outer = col();
        LinearLayout.LayoutParams outerLp = new LinearLayout.LayoutParams(-1, -2);
        outerLp.setMargins(dp(8), dp(5), dp(42), dp(6));
        outer.setLayoutParams(outerLp);

        LinearLayout card = col();
        card.setPadding(dp(13), dp(11), dp(14), dp(11));
        card.setBackground(bubbleFill(theme.surface, theme.accent, false));

        LinearLayout top = row();
        pulseDots.clear();
        for (int i = 0; i < 3; i++) {
            View dot = new View(app);
            GradientDrawable shape = new GradientDrawable();
            shape.setShape(GradientDrawable.OVAL);
            shape.setColor(color(theme.accent));
            dot.setBackground(shape);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dp(7), dp(7));
            if (i > 0) dlp.setMarginStart(dp(5));
            top.addView(dot, dlp);
            pulseDots.add(dot);
        }
        TextView title = text(target.hostName() + "正在思考与处理…", 13.5f, true);
        title.setTextColor(color(theme.accentTextHex()));
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-2, -2);
        tlp.setMarginStart(dp(10));
        top.addView(title, tlp);
        card.addView(top);

        TextView sub = text("实时同步中，回复到达后自动呈现", 11.4f, false);
        sub.setTextColor(color(theme.textMuted));
        sub.setPadding(0, dp(4), 0, 0);
        card.addView(sub);

        outer.addView(card);
        return outer;
    }

    private final Runnable thinkingPulseTask = new Runnable() {
        @Override
        public void run() {
            if (!active() || pulseDots.isEmpty()) return;
            pulseStep = (pulseStep + 1) % 3;
            for (int i = 0; i < pulseDots.size(); i++) {
                View dot = pulseDots.get(i);
                boolean lit = i == pulseStep;
                dot.animate().alpha(lit ? 1f : 0.3f).scaleX(lit ? 1.25f : 0.85f)
                        .scaleY(lit ? 1.25f : 0.85f).setDuration(240).start();
            }
            mainHandler.postDelayed(this, 360);
        }
    };

    private void startThinkingPulse() {
        mainHandler.removeCallbacks(thinkingPulseTask);
        if (!pulseDots.isEmpty()) {
            mainHandler.post(thinkingPulseTask);
        }
    }

    private void stopThinkingPulse() {
        mainHandler.removeCallbacks(thinkingPulseTask);
        for (View dot : pulseDots) {
            if (dot != null) {
                try { dot.animate().cancel(); } catch (Throwable ignored) {}
            }
        }
        pulseDots.clear();
    }

    private void copyToClipboard(String content) {
        ClipboardManager cm = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("ShellMind Message", content));
            Toast.makeText(app, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
        }
    }

    // ================= 主题化圆角弹窗 & 全屏高清看图弹窗（0 裸 AlertDialog.Builder） =================

    private void dismissOpenDialogs() {
        for (Dialog d : new ArrayList<>(openDialogs)) {
            try {
                if (d != null && d.isShowing()) d.dismiss();
            } catch (Throwable ignored) {}
        }
        openDialogs.clear();
    }

    private Dialog showThemedDialog(
            String titleText,
            String subtitleText,
            View bodyView,
            String positiveLabel,
            Runnable onPositive,
            String negativeLabel,
            Runnable onNegative
    ) {
        Dialog dlg = new Dialog(app, theme.isDark
                ? android.R.style.Theme_DeviceDefault_Dialog
                : android.R.style.Theme_DeviceDefault_Light_Dialog);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = col();
        card.setPadding(dp(18), dp(16), dp(18), dp(14));
        card.setBackground(cardFill(theme.surface, theme.borderStrong, 18));

        if (titleText != null && !titleText.isEmpty()) {
            TextView tvTitle = text(titleText, 16f, true);
            card.addView(tvTitle);
        }
        if (subtitleText != null && !subtitleText.isEmpty()) {
            TextView tvSub = text(subtitleText, 12.2f, false);
            tvSub.setTextColor(color(theme.textSecondary));
            tvSub.setPadding(0, dp(4), 0, dp(8));
            card.addView(tvSub);
        }
        if (bodyView != null) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
            blp.topMargin = dp(8);
            blp.bottomMargin = dp(12);
            card.addView(bodyView, blp);
        }

        LinearLayout btnBar = row();
        btnBar.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        if (negativeLabel != null && !negativeLabel.isEmpty()) {
            Button neg = button(negativeLabel, false);
            neg.setOnClickListener(v -> {
                dlg.dismiss();
                if (onNegative != null) onNegative.run();
            });
            btnBar.addView(neg);
        }
        if (positiveLabel != null && !positiveLabel.isEmpty()) {
            Button pos = button(positiveLabel, true);
            pos.setOnClickListener(v -> {
                dlg.dismiss();
                if (onPositive != null) onPositive.run();
            });
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(-2, dp(40));
            plp.setMarginStart(dp(8));
            btnBar.addView(pos, plp);
        }
        card.addView(btnBar);

        dlg.setContentView(card);
        dlg.setOnDismissListener(d -> openDialogs.remove(dlg));
        openDialogs.add(dlg);
        dlg.show();
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = app.getResources().getDisplayMetrics().widthPixels;
            int maxW = Math.min(dp(420), Math.round(screenW * 0.90f));
            win.setLayout(maxW, WindowManager.LayoutParams.WRAP_CONTENT);
        }
        return dlg;
    }

    private void showImageLightbox(String titleText, String metaText, File localFile, String mediaToken, Target target) {
        Dialog dlg = new Dialog(app, android.R.style.Theme_DeviceDefault_NoActionBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout stage = new FrameLayout(app);
        stage.setBackgroundColor(0xF20B0E0D);

        ImageView fullImage = new ImageView(app);
        fullImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
        final boolean[] zoomed = {false};
        fullImage.setOnClickListener(v -> {
            zoomed[0] = !zoomed[0];
            fullImage.animate()
                    .scaleX(zoomed[0] ? 2.1f : 1f)
                    .scaleY(zoomed[0] ? 2.1f : 1f)
                    .setDuration(180)
                    .start();
        });
        stage.addView(fullImage, new FrameLayout.LayoutParams(-1, -1));

        TextView loadingHint = text("正在加载高清原图…", 13.5f, false);
        loadingHint.setTextColor(0xFFD8DFDC);
        loadingHint.setGravity(Gravity.CENTER);
        stage.addView(loadingHint, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));

        LinearLayout topBar = row();
        topBar.setBackgroundColor(0x88000000);
        topBar.setPadding(dp(14), dp(14), dp(14), dp(12));
        LinearLayout info = col();
        TextView fn = text(cleanText(titleText).isEmpty() ? "图片预览" : titleText, 14.5f, true);
        fn.setTextColor(Color.WHITE);
        fn.setSingleLine(true);
        fn.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(fn);
        if (!cleanText(metaText).isEmpty()) {
            TextView mt = text(metaText + " · 轻点缩放", 11.5f, false);
            mt.setTextColor(0xFFB8C2BE);
            info.addView(mt);
        }
        topBar.addView(info, flex());

        TextView closeX = new TextView(app);
        closeX.setText("×");
        closeX.setTextSize(20f);
        closeX.setTypeface(null, Typeface.BOLD);
        closeX.setGravity(Gravity.CENTER);
        closeX.setTextColor(Color.WHITE);
        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setShape(GradientDrawable.OVAL);
        closeBg.setColor(0x66FFFFFF);
        closeX.setBackground(closeBg);
        closeX.setOnClickListener(v -> dlg.dismiss());
        topBar.addView(closeX, new LinearLayout.LayoutParams(dp(36), dp(36)));
        stage.addView(topBar, new FrameLayout.LayoutParams(-1, -2, Gravity.TOP));

        dlg.setContentView(stage);
        dlg.setOnDismissListener(d -> openDialogs.remove(dlg));
        openDialogs.add(dlg);
        dlg.show();
        if (dlg.getWindow() != null) {
            dlg.getWindow().setLayout(-1, -1);
        }

        if (mediaPool.isShutdown()) return;
        mediaPool.execute(() -> {
            File file = localFile;
            String err = "";
            if ((file == null || !file.isFile()) && !cleanText(mediaToken).isEmpty() && target != null) {
                file = attachmentStore.getCachedMediaFile(mediaToken);
                if (file == null) {
                    try {
                        MediaPayload payload = client.fetchSessionMedia(target, mediaToken);
                        file = attachmentStore.saveDownloadedMedia(mediaToken, payload.mimeType, payload.bytes);
                    } catch (Exception e) {
                        err = error(e);
                    }
                }
            }
            Bitmap bmp = file != null ? RemoteAttachmentStore.decodeSampledBitmap(file, 2048, 2048) : null;
            final Bitmap finalBmp = bmp;
            final String finalErr = err;
            mainHandler.post(() -> {
                if (!dlg.isShowing()) return;
                if (finalBmp != null) {
                    loadingHint.setVisibility(View.GONE);
                    fullImage.setImageBitmap(finalBmp);
                } else {
                    loadingHint.setText(finalErr.isEmpty() ? "暂时无法加载高清原图" : finalErr);
                }
            });
        });
    }

    private void showReceiptDetailDialog(String messageText) {
        TextView body = text(messageText, 13.5f, false);
        body.setTextColor(color(theme.textPrimary));
        body.setTextIsSelectable(true);
        ScrollView sv = new ScrollView(app);
        sv.addView(body);
        showThemedDialog(
                "发送状态",
                state.current != null ? computer.shortLabel() + " · " + state.current.hostName() : "",
                sv,
                "刷新核对",
                () -> {
                    load(false, true);
                    checkReceipt();
                },
                "关闭",
                null
        );
    }

    // ================= 回执列表与查收逻辑 =================

    private List<RemoteTurnStore.Entry> routes(Target t) {
        try { return client.entries(t); }
        catch (IllegalStateException error) {
            showBanner(error.getMessage(), "error", false);
            return new ArrayList<>();
        }
    }

    private Receipt latest(Target t) {
        List<RemoteTurnStore.Entry> list = routes(t);
        return list.isEmpty() ? null : list.get(0).route;
    }

    private static Receipt findRouteForTurn(
            List<RemoteTurnStore.Entry> routes,
            Message message,
            RemoteConversationState.OptimisticTurn opt
    ) {
        if (routes == null || routes.isEmpty()) return null;
        if (message != null) {
            Receipt exact = RemoteTurnStore.exact(routes, message);
            if (exact != null) return exact;
        }
        if (opt == null) return null;
        String req = cleanText(opt.requestId);
        String del = cleanText(opt.deliveryId);
        if (req.isEmpty() && del.isEmpty()) return null;
        Receipt found = null;
        for (RemoteTurnStore.Entry e : routes) {
            if (e == null || e.route == null) continue;
            Receipt r = e.route;
            boolean match = (!req.isEmpty() && req.equals(r.requestId))
                    || (!del.isEmpty() && del.equals(r.deliveryId));
            if (!match) continue;
            if (found != null) return null;
            found = r;
        }
        return found;
    }

    private List<RemoteTurnStore.Entry> renderTurns(Target t) {
        List<RemoteTurnStore.Entry> list = routes(t);
        int pendingCount = 0;
        for (RemoteTurnStore.Entry e : list) {
            if (!e.route.terminal) pendingCount++;
        }
        cachedTurnCount = list.size();
        cachedPendingTurnCount = pendingCount;
        // 顶栏右侧栏入口保持简洁无常亮干扰小点，发送记录统一在右侧工作栏中按需查看
        moreBadgeDot.setVisibility(View.GONE);
        return list;
    }

    private void showTurns() {
        Target t = state.current;
        if (t == null || !sameComputer()) return;
        int rev = state.revision();
        if (!client.canLookup(t)) {
            String hint = client.known(t)
                    ? "这台电脑暂不支持查询单条发送记录。请直接刷新对话查看，不会重复发送。"
                    : "暂时无法确认这台电脑的支持范围，请刷新对话。";
            TextView msg = text(hint, 13.5f, false);
            msg.setTextColor(color(theme.textPrimary));
            showThemedDialog("发送记录", null, msg, "知道了", null, null, null);
            return;
        }
        List<RemoteTurnStore.Entry> list = routes(t);
        if (list.isEmpty()) {
            Toast.makeText(app, "这条对话还没有从手机发出的记录", Toast.LENGTH_SHORT).show();
            return;
        }
        for (Message msg : messages.values()) {
            if ("user".equals(msg.role)) labels.put(RemoteTurnStore.hash(msg.text.trim()), msg.text);
        }

        ScrollView scroll = new ScrollView(app);
        LinearLayout rowsBox = col();
        scroll.addView(rowsBox);
        final Dialog[] sheetRef = new Dialog[1];

        for (RemoteTurnStore.Entry e : list) {
            Receipt r = e.route;
            String time = e.at > 0
                    ? new SimpleDateFormat("MM-dd HH:mm:ss", Locale.getDefault()).format(new Date(e.at))
                    : "旧版记录";
            String shortId = r.requestId.substring(0, Math.min(8, r.requestId.length()));
            LinearLayout rowCard = col();
            rowCard.setPadding(dp(11), dp(9), dp(11), dp(9));
            rowCard.setBackground(cardFill(theme.bg, theme.border, 12));
            rowCard.addView(text(time + " · " + shortId + (e.attachments > 0 ? " · " + e.attachments + " 份资料" : ""), 11.5f, false));
            String label = labels.get(e.messageHash);
            if (label != null && !label.trim().isEmpty()) {
                TextView preview = text(label, 13.5f, true);
                preview.setMaxLines(2);
                preview.setEllipsize(TextUtils.TruncateAt.END);
                preview.setPadding(0, dp(3), 0, dp(3));
                rowCard.addView(preview);
            }
            TextView statusLine = text(r.title() + " ›", 12.5f, true);
            statusLine.setTextColor(color(theme.accentTextHex()));
            rowCard.addView(statusLine);
            rowCard.setOnClickListener(v -> {
                if (sheetRef[0] != null) sheetRef[0].dismiss();
                if (current(rev, t)) query(t, r, true);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.setMargins(0, dp(4), 0, dp(4));
            rowsBox.addView(rowCard, lp);
        }

        sheetRef[0] = showThemedDialog(
                "发送记录 · " + list.size() + " 条",
                computer.shortLabel() + " · " + t.hostName() + " · 点一条即可查看进度，不会重复发送",
                scroll,
                null,
                null,
                "返回",
                null
        );
    }

    private void checkReceipt() {
        Target t = state.current;
        if (t == null || checking || state.busy(t) || state.reading(t) || !client.canLookup(t)
                || !sameComputer() || SystemClock.elapsedRealtime() < nextLookup) return;
        List<RemoteTurnStore.Entry> list = routes(t);
        List<Receipt> waiting = new ArrayList<>();
        for (RemoteTurnStore.Entry e : list) {
            if (!e.route.terminal) waiting.add(e.route);
        }
        if (waiting.isEmpty()) return;
        if (pendingIndex >= waiting.size()) pendingIndex = 0;
        query(t, waiting.get(pendingIndex++), false);
    }

    private void query(Target t, Receipt route, boolean manual) {
        if (!sameComputer() || !client.canLookup(t)) return;
        if (checking || state.busy(t)) {
            if (manual) Toast.makeText(app, "正在核对本会话，请稍后查收。", Toast.LENGTH_SHORT).show();
            return;
        }
        final int rev = state.revision();
        nextLookup = SystemClock.elapsedRealtime() + 18000L;
        checking = true;
        LinearLayout fullBox = new LinearLayout(app);
        fullBox.setOrientation(LinearLayout.VERTICAL);
        MarkdownRenderer.renderInto(app, fullBox, "正在核对原请求…", theme, 13.8f, theme.textPrimary);
        final Dialog popup;
        if (manual) {
            ScrollView scroll = new ScrollView(app);
            scroll.addView(fullBox);
            popup = showThemedDialog(
                    "发送详情",
                    computer.shortLabel() + " · " + t.hostName() + " · " + t.scopeName(),
                    scroll,
                    "刷新",
                    () -> {
                        if (!checking && current(rev, t)) query(t, route, true);
                    },
                    "返回",
                    null
            );
        } else {
            popup = null;
        }
        if (pollExecutor.isShutdown()) {
            checking = false;
            return;
        }
        pollExecutor.execute(() -> {
            Receipt received = null;
            String failure = "";
            try { received = client.exchange(t, route, null); }
            catch (Exception e) { failure = error(e) + "\n未重复发送。"; }
            final Receipt result = received;
            final String problem = failure;
            app.runOnUiThread(() -> {
                if (!current(rev, t)) return;
                checking = false;
                if (!sameComputer()) {
                    if (popup != null && popup.isShowing()) popup.dismiss();
                    return;
                }
                List<RemoteTurnStore.Entry> list = renderTurns(t);
                boolean isLatest = !list.isEmpty() && route.requestId.equals(list.get(0).route.requestId);
                String value = result == null ? problem : receiptText(result);
                if (popup != null && popup.isShowing()) {
                    MarkdownRenderer.renderInto(app, fullBox,
                            "请求号 `" + route.requestId + "`\n\n" + value,
                            theme, 13.8f, theme.textPrimary);
                }
                if (result != null) {
                    if (!result.deliveryId.isEmpty()) {
                        attachmentStore.bindDelivery(t, result.requestId, result.deliveryId);
                    }
                    state.applyReceiptUpdate(t, result);
                }
                if (!isLatest || state.busy(t)) return;
                if (result == null) {
                    if (manual) showBanner(value, "error", false);
                    return;
                }
                state.note(t, value);
                state.uncertain(t, result.unconfirmed());
                if (state.recovered(t, result)) {
                    input.setText("");
                    controls();
                }
                if (result.unconfirmed()) {
                    showBanner(result.title() + "，点此查看详情。", "warn", true);
                } else {
                    hideBanner();
                }
                renderTimeline(t, userPinnedToBottom, false);
                scheduleNextTick();
                if (route.waitingForId() && result.accepted()) load(false, true);
                else if (result.completed || (result.terminal && !result.completed)) load(false, false);
            });
        });
    }

    private String receiptText(Receipt result) {
        String materials = state.accepted(result.requestId);
        return (materials.isEmpty() ? "" : materials + "\n")
                + result.title() + " · "
                + (result.deliveryId.isEmpty() ? "编号 " + result.requestId : "记录号 " + result.deliveryId)
                + ("accepted".equals(result.wake) ? "\n提醒已收到" :
                "failed".equals(result.wake) || "rejected".equals(result.wake) ? "\n提醒未成功" : "")
                + (result.readConfirmed && !result.title().contains("已收到") && !result.title().contains("已签收")
                        && !materials.contains("已收到") && !materials.contains("已签收") ? "\n对方已收到" : "")
                + (result.reply.isEmpty() ? "" : "\n\n" + result.reply);
    }

    private static String sizeLabel(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1048576) return String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0);
        return String.format(Locale.ROOT, "%.2f MiB", bytes / 1048576.0);
    }

    private ExoHostProfileStore.HostProfile resolveFreshHost() {
        return ExoHostProfileStore.resolveFreshSamePairHost(app, computer);
    }

    private boolean sameComputer() {
        return resolveFreshHost() != null;
    }

    // ================= 统一极简「+」三项附件选择与无阻断多模态发送 =================

    private void openUnifiedAttachmentSheet() {
        Target t = state.current;
        if (t == null || state.busy(t) || state.reading(t)) return;
        if (!sameComputer()) {
            showBanner("所选电脑已变化，已保留原草稿。", "warn", false);
            return;
        }
        ConversationMaterials.Draft draft = state.materials(t);
        if (draft.count() >= ConversationMaterials.FILES) {
            showBanner("一次最多 8 份资料，点缩略图右上角 × 可移除。", "warn", false);
            return;
        }
        Dialog sheet = AdaptiveCameraLauncher.showUnifiedPlusSheet(
                app,
                theme,
                new AdaptiveCameraLauncher.AttachmentSheetCallbacks() {
                    @Override
                    public void onTakePhoto() {
                        launchCameraForMaterials();
                    }

                    @Override
                    public void onPickGallery() {
                        launchGalleryForMaterials();
                    }

                    @Override
                    public void onPickFile() {
                        pickMaterials();
                    }
                });
        if (sheet != null) {
            sheet.setOnDismissListener(d -> openDialogs.remove(sheet));
            openDialogs.add(sheet);
        }
    }

    private void launchCameraForMaterials() {
        Target t = state.current;
        if (t == null || state.busy(t) || state.reading(t)) return;
        if (!sameComputer()) {
            showBanner("所选电脑已变化，已保留原草稿。", "warn", false);
            return;
        }
        final ConversationMaterials.Draft draft = state.materials(t);
        if (draft.count() >= ConversationMaterials.FILES) {
            showBanner("一次最多 8 份资料，点缩略图右上角 × 可移除。", "warn", false);
            return;
        }
        final int rev = state.revision();
        AdaptiveCameraLauncher.launchCamera(app, new AdaptiveCameraLauncher.CaptureCallback() {
            @Override
            public void onCaptured(AdaptiveCameraLauncher.CameraResult result) {
                if (!current(rev, t) || !sameComputer()) {
                    if (active()) Toast.makeText(app, "当前对话已切换，未添加本次拍照资料。", Toast.LENGTH_LONG).show();
                    return;
                }
                if (result == null || result.imageFile == null || !result.imageFile.isFile()) {
                    showBanner("拍照未获取到有效图片，请重试。", "error", false);
                    return;
                }
                int remainingBytes = Math.max(0, ConversationMaterials.TOTAL - draft.bytes());
                state.reading(t, true);
                controls();
                AppExecutors.runBackground(() -> {
                    try {
                        ConversationMaterials.Item item = AdaptiveCameraLauncher.copyImageFileToMaterialItem(
                                app, result.imageFile, result.displayName, remainingBytes);
                        List<ConversationMaterials.Item> single = Collections.singletonList(item);
                        app.runOnUiThread(() -> {
                            state.reading(t, false);
                            if (state.disposed() || !sameComputer()) {
                                item.remove();
                                if (current(rev, t)) {
                                    controls();
                                    showBanner("电脑已切换，未添加本次拍照资料。", "warn", false);
                                }
                                return;
                            }
                            try {
                                draft.add(single);
                                hideBanner();
                            } catch (IllegalStateException err) {
                                showBanner(err.getMessage(), "error", false);
                            }
                            if (active() && state.current != null && t.key().equals(state.current.key())) {
                                controls();
                            }
                        });
                    } catch (Exception problem) {
                        app.runOnUiThread(() -> {
                            state.reading(t, false);
                            showBanner(error(problem), "error", false);
                            if (active() && state.current != null && t.key().equals(state.current.key())) controls();
                        });
                    }
                });
            }

            @Override
            public void onFailed(String humanReason) {
                if (current(rev, t) && humanReason != null && !humanReason.trim().isEmpty()) {
                    showBanner(humanReason, "warn", false);
                }
            }
        });
    }

    private void launchGalleryForMaterials() {
        Target t = state.current;
        if (t == null || state.busy(t) || state.reading(t)) return;
        if (!sameComputer()) {
            showBanner("所选电脑已变化，已保留原草稿。", "warn", false);
            return;
        }
        ConversationMaterials.Draft draft = state.materials(t);
        if (draft.count() >= ConversationMaterials.FILES) {
            showBanner("一次最多 8 份资料，点缩略图右上角 × 可移除。", "warn", false);
            return;
        }
        final int rev = state.revision();
        AdaptiveCameraLauncher.launchGallery(app, true, data -> importPickedIntentToDraft(t, rev, data));
    }

    private void pickMaterials() {
        Target t = state.current;
        if (t == null || state.busy(t) || state.reading(t)) return;
        if (!sameComputer()) {
            showBanner("所选电脑已变化，已保留原草稿。", "warn", false);
            return;
        }
        ConversationMaterials.Draft draft = state.materials(t);
        if (draft.count() >= ConversationMaterials.FILES) {
            showBanner("一次最多 8 份资料，点缩略图右上角 × 可移除。", "warn", false);
            return;
        }
        int rev = state.revision();
        try {
            state.picker.open(app, data -> importPickedIntentToDraft(t, rev, data));
        } catch (IllegalStateException e) {
            showBanner(e.getMessage(), "error", false);
        }
    }

    private void importPickedIntentToDraft(Target t, int rev, Intent data) {
        if (!current(rev, t) || !sameComputer()) {
            if (active()) Toast.makeText(app, "当前对话已切换，未添加本次资料。", Toast.LENGTH_LONG).show();
            return;
        }
        ConversationMaterials.Draft draft = state.materials(t);
        int count = draft.count(), bytes = draft.bytes();
        state.reading(t, true);
        controls();
        AppExecutors.runBackground(() -> {
            try {
                List<ConversationMaterials.Item> files = ConversationFilePicker.copy(app, data, count, bytes);
                app.runOnUiThread(() -> {
                    state.reading(t, false);
                    if (state.disposed() || !sameComputer()) {
                        for (ConversationMaterials.Item item : files) item.remove();
                        if (current(rev, t)) {
                            controls();
                            showBanner("电脑已切换，未添加本次资料。", "warn", false);
                        }
                        return;
                    }
                    try {
                        draft.add(files);
                        hideBanner();
                    } catch (IllegalStateException error) {
                        showBanner(error.getMessage(), "error", false);
                    }
                    if (active() && state.current != null && t.key().equals(state.current.key())) {
                        controls();
                    }
                });
            } catch (Exception problem) {
                app.runOnUiThread(() -> {
                    state.reading(t, false);
                    showBanner(error(problem), "error", false);
                    if (active() && state.current != null && t.key().equals(state.current.key())) controls();
                });
            }
        });
    }

    boolean submitExternalFeedback(String feedbackText) {
        String text = feedbackText == null ? "" : feedbackText.trim();
        if (text.isEmpty() || input == null || state.current == null) return false;
        input.setText(text);
        input.setSelection(text.length());
        submit();
        return true;
    }

    private void submit() {
        Target t = state.current;
        if (t == null || state.busy(t) || state.reading(t)) return;
        if (!sameComputer()) {
            showBanner("电脑已切换，原草稿没有发送。", "warn", false);
            return;
        }
        String rawBody = input.getText().toString();
        if (state.attached(t)) {
            submitMaterials(t, rawBody);
            return;
        }
        if (rawBody.length() > 6000) {
            showBanner("普通消息最多 6000 字，已保留全文，请缩短后再发。", "warn", false);
            return;
        }
        if (rawBody.trim().isEmpty()) {
            Toast.makeText(app, "请输入消息内容", Toast.LENGTH_SHORT).show();
            return;
        }
        int rev = state.revision();
        if (state.uncertain(t)) {
            TextView msg = text("上一条消息还在确认中。另发一条会重新提交，可能重复消耗额度。", 13.5f, false);
            msg.setTextColor(color(theme.textPrimary));
            showThemedDialog(
                    "上一条消息待核实",
                    null,
                    msg,
                    "另发一封",
                    () -> {
                        if (current(rev, t)) dispatch(t, rawBody, null);
                    },
                    "先刷新查收",
                    () -> {
                        if (current(rev, t)) {
                            load(false, true);
                            checkReceipt();
                        }
                    }
            );
        } else {
            dispatch(t, rawBody, null);
        }
    }

    /**
     * 有附件时直接平滑发送（用户在预览条已亲眼确认缩略图/文件名），
     * 仅在上一条状态不明（uncertain）或同一批已 post 待核实时才弹窗防重复扣费。
     */
    private void submitMaterials(Target t, String rawBody) {
        ConversationMaterials.Draft draft = state.materials(t);
        String body = rawBody.trim().isEmpty() ? ConversationMaterials.DEFAULT_TEXT : rawBody;
        ConversationMaterials.Attempt request;
        try {
            request = draft.prepare(t, body, client.scope(t));
        } catch (IllegalStateException e) {
            showBanner(e.getMessage(), "error", false);
            return;
        }
        if (request.posted && client.canLookup(t)) {
            for (RemoteTurnStore.Entry row : routes(t)) {
                if (request.requestId.equals(row.route.requestId)) {
                    query(t, row.route, true);
                    return;
                }
            }
            showBanner("上一条消息还在确认中，请先查看发送记录，未重复发送。", "warn", true);
            return;
        }
        int rev = state.revision();
        if (request.posted || state.uncertain(t)) {
            String hint = request.posted
                    ? "上一次带资料的提交尚待核实，继续将沿用同一请求号，不会重复创建。"
                    : "上一条消息还未核实，继续将作为新消息发送，可能重复使用额度。";
            TextView msg = text(hint, 13.5f, false);
            msg.setTextColor(color(theme.textPrimary));
            showThemedDialog(
                    request.posted ? "确认同号重试" : "上一条消息待核实",
                    draft.count() + " 份资料 · " + sizeLabel(draft.bytes()),
                    msg,
                    request.posted ? "同号重试" : "继续发送",
                    () -> {
                        if (current(rev, t) && sameComputer()) {
                            dispatchMaterials(t, body, request);
                        }
                    },
                    "先刷新查收",
                    () -> {
                        if (current(rev, t)) {
                            load(false, true);
                            checkReceipt();
                        }
                    }
            );
            return;
        }
        dispatchMaterials(t, body, request);
    }

    private void dispatchMaterials(Target t, String body, ConversationMaterials.Attempt request) {
        if (!state.submit(t)) return;
        hideBanner();
        labels.put(RemoteTurnStore.hash(body.trim()), body);
        boolean previous = state.uncertain(t);
        List<ConversationMaterials.Item> snapshotItems = state.materials(t).items();
        List<Attachment> instantAttachments = new ArrayList<>(snapshotItems.size());
        for (ConversationMaterials.Item item : snapshotItems) {
            instantAttachments.add(item.toPreviewAttachment());
        }

        // 0ms 立刻上屏带真实缩略图与文件卡片的右侧用户气泡，并清空输入框
        reloadCoordinator.bumpEpoch();
        RemoteConversationState.OptimisticTurn opt = state.beginOptimistic(
                t, request.requestId, body, instantAttachments,
                messages.size(), lastServerId(), true);
        applyingDraftToInput = true;
        try {
            input.setText("");
        } finally {
            applyingDraftToInput = false;
        }
        if (recentSpaces != null) {
            String sid = spaceIdFor(t);
            recentSpaces.updateDraft(sid, "");
            recentSpaces.updateLiveStatus(sid, compactSummaryTitle(body), 0, true, false, System.currentTimeMillis());
        }
        controls();
        renderTimeline(t, true, false);
        scrollToBottom(true);

        AppExecutors.runIo(() -> {
            // 立刻把本机图片轻高清副本与索引持久化到 files/remote_media/
            List<Attachment> persisted = attachmentStore.saveOutgoing(t, request.requestId, body, snapshotItems);
            if (!persisted.isEmpty()) {
                app.runOnUiThread(() -> state.updateOptimisticAttachments(t, opt.localId, persisted));
            }
            boolean confirmed = false;
            String message;
            try {
                message = client.materials(t, request, progress -> app.runOnUiThread(() -> {
                    if (!state.busy(t)) return;
                    state.note(t, progress);
                    state.updateOptimisticProgress(t, opt.localId, progress);
                    if (active() && state.current != null && t.key().equals(state.current.key())) {
                        renderTimeline(t, userPinnedToBottom, false);
                    }
                }));
                confirmed = true;
            } catch (Exception problem) {
                message = error(problem) + (request.posted
                        ? "\n资料已暂存，发送状态待确认。请先刷新，不会自动重发。"
                        : "\n资料和草稿已保留，本次未发出。");
            }
            final String update = message;
            final boolean ok = confirmed;
            app.runOnUiThread(() -> {
                state.returned(t, body, update, ok);
                if (ok) {
                    state.accepted(request.requestId, update);
                    String deliveryId = RemoteCodexChat.extractDeliveryId(update);
                    if (!deliveryId.isEmpty()) {
                        attachmentStore.bindDelivery(t, request.requestId, deliveryId);
                    }
                    state.markOptimisticSent(t, opt.localId, request.requestId, deliveryId, false, "");
                    hideBanner();
                } else if (request.posted) {
                    state.await(t, request.requestId, body);
                    state.markOptimisticUncertain(t, opt.localId, request.requestId, update);
                    showBanner("资料已暂存，状态待确认，点此查看发送记录。", "warn", true);
                } else {
                    state.markOptimisticFailed(t, opt.localId, update);
                    showBanner(update, "error", false);
                }
                state.uncertain(t, !ok && (request.posted || previous));
                if (!active() || state.current == null || !state.current.key().equals(t.key())) return;
                controls();
                renderTimeline(t, true, false);
                scheduleNextTick();
                if (ok) load(false, true);
            });
        });
    }

    private void dispatch(Target t, String body, String retryLocalId) {
        if (!state.submit(t)) return;
        hideBanner();
        if (retryLocalId != null) {
            state.removeOptimistic(t, retryLocalId);
        }
        String trimmed = body.trim();
        labels.put(RemoteTurnStore.hash(trimmed), body);
        String clientRequestId = UUID.randomUUID().toString();

        // 0ms 立刻在对话框末尾生成右侧用户气泡并清空输入框
        reloadCoordinator.bumpEpoch();
        RemoteConversationState.OptimisticTurn opt = state.beginOptimistic(
                t, clientRequestId, trimmed, Collections.emptyList(),
                messages.size(), lastServerId(), false);
        applyingDraftToInput = true;
        try {
            input.setText("");
        } finally {
            applyingDraftToInput = false;
        }
        if (recentSpaces != null) {
            String sid = spaceIdFor(t);
            recentSpaces.updateDraft(sid, "");
            recentSpaces.updateLiveStatus(sid, compactSummaryTitle(trimmed), 0, true, false, System.currentTimeMillis());
        }
        controls();
        renderTimeline(t, true, false);
        scrollToBottom(true);

        AppExecutors.runIo(() -> {
            boolean accepted = false, pending = false, completed = false, ended = false;
            String message, id = clientRequestId, deliveryId = "", inlineReply = "", endedTitle = "";
            try {
                Receipt request = client.begin(t, body, clientRequestId);
                id = request.requestId;
                pending = true;
                if (client.canLookup(t)) {
                    Receipt result = client.exchange(t, request, body);
                    pending = result.unconfirmed();
                    message = receiptText(result);
                    accepted = result.accepted();
                    completed = result.completed;
                    deliveryId = result.deliveryId;
                    inlineReply = result.reply;
                    ended = result.terminal && !result.completed && !result.deliveryId.isEmpty();
                    if (ended) {
                        endedTitle = result.title();
                    }
                } else {
                    message = client.relay(t, request, body);
                    pending = false;
                    accepted = true;
                }
            } catch (Exception problem) {
                message = error(problem) + (pending ? "\n请先刷新，不会自动重发。" : "");
            }
            final String update = message;
            final boolean ok = accepted, unknown = pending, done = completed, deliveredEnded = ended;
            final String sentId = id, sentDelivery = deliveryId, replyText = inlineReply, stopTitle = endedTitle;
            app.runOnUiThread(() -> {
                state.returned(t, body, update, ok || deliveredEnded);
                if (ok) {
                    state.markOptimisticSent(t, opt.localId, sentId, sentDelivery, done, replyText);
                    hideBanner();
                } else if (deliveredEnded) {
                    state.markOptimisticEnded(t, opt.localId, sentId, sentDelivery, stopTitle);
                    showBanner(stopTitle + "，点此查看发送记录。", "warn", true);
                } else if (unknown) {
                    state.await(t, sentId, body);
                    state.markOptimisticUncertain(t, opt.localId, sentId, update);
                    showBanner("状态待核实，点此查收或刷新确认。", "warn", true);
                } else {
                    state.markOptimisticFailed(t, opt.localId, update);
                    showBanner(update, "error", false);
                }
                state.uncertain(t, unknown);
                if (!active() || state.current == null || !state.current.key().equals(t.key())) return;
                controls();
                renderTimeline(t, true, false);
                scheduleNextTick();
                if (ok || unknown) load(false, true);
                else if (deliveredEnded) load(false, false);
            });
        });
    }

    private void deleteFailedOptimistic(Target t, RemoteConversationState.OptimisticTurn opt) {
        if (t == null || opt == null) return;
        boolean removed = state.dismissFailedOptimistic(t, opt.localId);
        if (!removed) return;
        hideBanner();
        if (!active() || state.current == null || !state.current.key().equals(t.key())) return;
        controls();
        renderTimeline(t, false, false);
        Toast.makeText(app, "已删除发送失败的消息", Toast.LENGTH_SHORT).show();
    }

    private void retryFailedOptimistic(Target t, RemoteConversationState.OptimisticTurn opt) {
        if (t == null || opt == null || state.busy(t) || state.reading(t)) return;
        if (!sameComputer()) {
            showBanner("电脑已切换，原消息未重新发送。", "warn", false);
            return;
        }
        if (opt.hasMaterials) {
            if (state.attached(t)) {
                state.removeOptimistic(t, opt.localId);
                submitMaterials(t, opt.text);
                return;
            }
            List<ConversationMaterials.RestorableFile> restorable = new ArrayList<>();
            if (opt.attachments != null) {
                for (Attachment att : opt.attachments) {
                    File existing = resolveExistingFile(att);
                    if (existing != null && existing.isFile() && existing.length() > 0L) {
                        restorable.add(new ConversationMaterials.RestorableFile(
                                existing, att.name, att.mimeType, att.kind));
                    }
                }
            }
            if (restorable.isEmpty()) {
                Toast.makeText(app, "原待发资料的本地缓存已不存在，可点旁边的「删除」移除后重新选图发送。", Toast.LENGTH_SHORT).show();
                return;
            }
            final int rev = state.revision();
            final ConversationMaterials.Draft draft = state.materials(t);
            final int existingCount = draft.count();
            final int existingBytes = draft.bytes();
            final File cacheRoot = new File(app.getCacheDir(), "conversation_materials");
            state.reading(t, true);
            controls();
            AppExecutors.runBackground(() -> {
                List<ConversationMaterials.Item> restoredItems = null;
                String failReason = "";
                try {
                    restoredItems = ConversationMaterials.copyLocalFilesToItems(
                            cacheRoot, restorable, existingCount, existingBytes);
                } catch (Exception problem) {
                    failReason = error(problem);
                }
                final List<ConversationMaterials.Item> items = restoredItems;
                final String reason = failReason;
                app.runOnUiThread(() -> {
                    state.reading(t, false);
                    if (state.disposed() || !current(rev, t) || !sameComputer()) {
                        if (items != null) {
                            for (ConversationMaterials.Item item : items) item.remove();
                        }
                        if (active() && state.current != null && t.key().equals(state.current.key())) {
                            controls();
                        }
                        return;
                    }
                    if (items == null || items.isEmpty()) {
                        controls();
                        if (!reason.isEmpty()) {
                            showBanner(reason, "error", false);
                        } else {
                            Toast.makeText(app, "原待发资料的本地缓存已不存在，请重新选择后再发送。", Toast.LENGTH_SHORT).show();
                        }
                        return;
                    }
                    try {
                        draft.add(items);
                        hideBanner();
                    } catch (IllegalStateException err) {
                        controls();
                        showBanner(err.getMessage(), "error", false);
                        return;
                    }
                    controls();
                    state.removeOptimistic(t, opt.localId);
                    submitMaterials(t, opt.text);
                });
            });
            return;
        }
        dispatch(t, opt.text, opt.localId);
    }
}
