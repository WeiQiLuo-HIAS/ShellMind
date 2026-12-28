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

    /** E2EE 实时流在线时降低 HTTP 兜底轮询频率；流断开时回退正常轮询间隔。 */
    static long computeAdaptivePollDelayMs(long baseDelayMs, boolean streamOnline, boolean hasThinkingTurn) {
        long safeBase = Math.max(1000L, baseDelayMs);
        if (!streamOnline) return safeBase;
        return hasThinkingTurn
                ? Math.max(safeBase * 3L, 8_000L)
                : Math.max(safeBase * 3L, 20_000L);
    }

    private static final class ImageBindObserver {
        final WeakReference<ImageView> viewRef;
        final String cacheKey;
        final int reqPx;
        final int revision;
        final Target target;

        ImageBindObserver(ImageView view, String cacheKey, int reqPx, int revision, Target target) {
            this.viewRef = new WeakReference<>(view);
            this.cacheKey = cacheKey;
            this.reqPx = reqPx;
            this.revision = revision;
            this.target = target;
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
    private final ThemeManager theme;
    private final Dialog screen;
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
    private final TextView name, summary, subtitle, bannerText, jumpToBottom, turnsBadge, emptyTitle, emptySub;
    private final View headerStatusDot, shade;
    private final TextView older;
    private final Button send;
    private final LinearLayout attach;
    private final ScrollView history;
    private final EditText filter, input;
    private final boolean wide;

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
    private boolean loading, checking;
    private boolean serverReceiptSupported = true;
    private boolean userPinnedToBottom = true;
    private boolean hasUnreadBelow;
    private boolean bannerClickableForReceipt;
    private boolean windowHasFocus = true;
    private String lastServerMessageTailId = "";
    private Consumer<String> returnToRoom;
    private String roomDestination = "";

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
        this.attachmentStore = new RemoteAttachmentStore(app);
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

        // ===== 清爽单行现代导航栏 =====
        LinearLayout heading = row();
        heading.setBackgroundColor(color(theme.surface));
        heading.setPadding(dp(8), dp(6), dp(8), dp(6));

        TextView closeBtn = new TextView(app);
        closeBtn.setText("←");
        closeBtn.setTextSize(18f);
        closeBtn.setTypeface(null, Typeface.BOLD);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setTextColor(color(theme.textPrimary));
        closeBtn.setBackground(cardFill(theme.bg, theme.border, 10));
        closeBtn.setContentDescription("返回");
        closeBtn.setOnClickListener(v -> screen.dismiss());
        LinearLayout.LayoutParams closeLp = new LinearLayout.LayoutParams(dp(36), dp(36));
        heading.addView(closeBtn, closeLp);

        LinearLayout sessionsBtn = row();
        sessionsBtn.setGravity(Gravity.CENTER);
        sessionsBtn.setPadding(dp(9), dp(6), dp(10), dp(6));
        sessionsBtn.setBackground(cardFill(theme.bg, theme.border, 10));
        ImageView listIcon = new ImageView(app);
        listIcon.setImageDrawable(MonoIcons.create(app, MonoIcons.Icon.LIST, 15, color(theme.textPrimary)));
        sessionsBtn.addView(listIcon, new LinearLayout.LayoutParams(dp(15), dp(15)));
        TextView sessionsLabel = text("会话", 12.2f, true);
        sessionsLabel.setSingleLine(true);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(-2, -2);
        slp.setMarginStart(dp(4));
        sessionsBtn.addView(sessionsLabel, slp);
        sessionsBtn.setContentDescription("会话列表");
        sessionsBtn.setOnClickListener(v -> { drawerVisible(true); fetchList(); });
        LinearLayout.LayoutParams toggleLp = new LinearLayout.LayoutParams(-2, dp(36));
        toggleLp.setMarginStart(dp(6));
        heading.addView(sessionsBtn, toggleLp);

        LinearLayout titleBox = col();
        titleBox.setPadding(dp(10), 0, dp(8), 0);
        titleBox.setOnClickListener(v -> { drawerVisible(true); fetchList(); });
        name = text("", 14.8f, true);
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

        subtitle = text("", 11.4f, false);
        subtitle.setSingleLine(true);
        subtitle.setEllipsize(TextUtils.TruncateAt.END);
        subtitle.setTextColor(color(theme.textSecondary));
        statusLine.addView(subtitle, flex());
        titleBox.addView(statusLine, statusLineLp);
        heading.addView(titleBox, flex());

        turnsBadge = text("回执", 11.8f, true);
        turnsBadge.setSingleLine(true);
        turnsBadge.setGravity(Gravity.CENTER);
        turnsBadge.setPadding(dp(10), dp(6), dp(10), dp(6));
        turnsBadge.setTextColor(color(theme.textSecondary));
        turnsBadge.setBackground(cardFill(theme.bg, theme.border, 99));
        turnsBadge.setVisibility(View.GONE);
        turnsBadge.setOnClickListener(v -> showTurns());
        LinearLayout.LayoutParams turnsLp = new LinearLayout.LayoutParams(-2, dp(34));
        turnsLp.setMarginEnd(dp(6));
        heading.addView(turnsBadge, turnsLp);

        FrameLayout refreshBtn = new FrameLayout(app);
        refreshBtn.setBackground(cardFill(theme.bg, theme.border, 10));
        refreshBtn.setContentDescription("刷新");
        ImageView refreshIcon = new ImageView(app);
        refreshIcon.setImageDrawable(MonoIcons.create(app, MonoIcons.Icon.REFRESH, 16, color(theme.textPrimary)));
        FrameLayout.LayoutParams rilp = new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.CENTER);
        refreshBtn.addView(refreshIcon, rilp);
        refreshBtn.setOnClickListener(v -> {
            if (state.current == null) fetchList();
            else {
                nextLookup = 0;
                load(false, true);
            }
        });
        heading.addView(refreshBtn, new LinearLayout.LayoutParams(dp(36), dp(36)));

        root.addView(heading);
        root.addView(dividerLine());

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

        attach = row();
        attach.setGravity(Gravity.CENTER);
        attach.setPadding(dp(10), dp(8), dp(11), dp(8));
        attach.setBackground(cardFill(theme.bg, theme.border, 14));
        attach.setContentDescription("添加图片、PDF 或 UTF-8 文本");
        ImageView attachIcon = new ImageView(app);
        attachIcon.setImageDrawable(MonoIcons.create(app, MonoIcons.Icon.IMAGE, 16, color(theme.textPrimary)));
        attach.addView(attachIcon, new LinearLayout.LayoutParams(dp(16), dp(16)));
        TextView attachLabel = text("资料", 12.5f, true);
        LinearLayout.LayoutParams alp = new LinearLayout.LayoutParams(-2, -2);
        alp.setMarginStart(dp(4));
        attach.addView(attachLabel, alp);
        attach.setOnClickListener(v -> pickMaterials());
        LinearLayout.LayoutParams attachBoxLp = new LinearLayout.LayoutParams(-2, dp(40));
        attachBoxLp.setMarginEnd(dp(7));
        composer.addView(attach, attachBoxLp);

        input = field("先选择原会话");
        input.setMaxLines(5);
        bind(input, state::edit);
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

        Button replies = button("回信", false);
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
            mainHandler.removeCallbacks(tick);
            stopThinkingPulse();
        } else if (active()) {
            scheduleNextTick();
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
        windowHasFocus = true;
        screen.setContentView(root, new ViewGroup.LayoutParams(-1, -1));
        root.getViewTreeObserver().addOnWindowFocusChangeListener(windowFocusWatcher);
        history.getViewTreeObserver().addOnScrollChangedListener(scrollWatcher);
        screen.setOnDismissListener(d -> {
            windowHasFocus = false;
            TurnReplyAlerts.focus(root, computer, null);
            mainHandler.removeCallbacks(tick);
            stopThinkingPulse();
            try {
                root.getViewTreeObserver().removeOnWindowFocusChangeListener(windowFocusWatcher);
            } catch (Throwable ignored) {}
            try {
                history.getViewTreeObserver().removeOnScrollChangedListener(scrollWatcher);
            } catch (Throwable ignored) {}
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
        switchHost(hostId);
        if (target != null && target.ready() && hostId.equals(target.hostId)) select(target);
        scheduleNextTick();
    }

    private void syncReplyFocus() {
        TurnReplyAlerts.focus(root, computer, wide || drawer.getVisibility() != View.VISIBLE ? state.current : null);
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
        if (!supported(hostId)) {
            boolean nested = returnToRoom != null;
            if (nested && ("all".equals(hostId) || "project".equals(hostId))) roomDestination = hostId;
            screen.dismiss();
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
            state.switchHost(hostId);
            clear();
            catalog = new ArrayList<>();
            filter.setText("");
            name.setText("选择一条对话");
            subtitle.setText(computer.shortLabel() + " · 点左侧会话切换");
            updateHeaderDot(false, false);
            menu.removeAllViews();
            menu.addView(tabs(app, theme, hostId, this::switchHost));
        }
        drawerVisible(true);
        fetchList();
    }

    private boolean active() { return screen.isShowing() && !app.isFinishing() && !app.isDestroyed(); }

    private void fetchList() {
        if (pollExecutor.isShutdown()) return;
        final int id = ++listRequest;
        final String host = state.host;
        summary.setText("正在从电脑读取对话…");
        pollExecutor.execute(() -> {
            try {
                List<Target> list = client.list(host);
                app.runOnUiThread(() -> {
                    if (!active() || id != listRequest || !host.equals(state.host)) return;
                    catalog = list;
                    rows();
                });
            } catch (Exception problem) {
                app.runOnUiThread(() -> {
                    if (active() && id == listRequest) summary.setText(error(problem));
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
        loading = checking = false;
        serverReceiptSupported = true;
        userPinnedToBottom = true;
        hasUnreadBelow = false;
        pendingIndex = 0;
        nextLookup = 0;
        lastServerMessageTailId = "";
        stopThinkingPulse();
        dismissOpenDialogs();
        turnsBadge.setVisibility(View.GONE);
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
        input.setText("");
        input.setHint("先选择原会话");
        input.setEnabled(false);
        send.setEnabled(false);
        attach.setEnabled(false);
        attach.setAlpha(0.5f);
        previewStrip.removeAllViews();
        previewScroll.setVisibility(View.GONE);
    }

    private void select(Target target) {
        if (!target.ready() || !state.host.equals(target.hostId)) return;
        state.switchHost(target.hostId);
        clear();
        state.choose(target);
        drawerVisible(false);
        rows();
        name.setText(target.title);
        updateHeaderMeta(target, false);
        input.setText(state.draft(target));
        input.setSelection(input.getText().length());
        controls();
        Receipt last = latest(target);
        if (last != null) {
            state.uncertain(target, last.unconfirmed());
            if (last.unconfirmed()) {
                showBanner("上一条投递状态待核实，点此查看回执或先刷新确认。", "warn", true);
            }
        }
        renderTimeline(target, true, false);
        load(false, true);
        scheduleNextTick();
    }

    private void updateHeaderMeta(Target target, boolean thinking) {
        if (target == null) return;
        String stateWord = thinking ? "思考中" : target.stateLabel();
        subtitle.setText(stateWord + " · " + target.hostName() + " · " + target.scopeName());
        updateHeaderDot(target.isRunning(), thinking);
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
        if (!active() || !windowHasFocus || !root.hasWindowFocus()) return;
        Target cur = state.current;
        long baseDelay = state.pollIntervalMs(cur);
        boolean streamOnline = computer != null
                && ExoStreamHub.isStreamConnected()
                && ExoStreamHub.connectedToComputer(computer.hostId);
        boolean thinking = cur != null && state.hasThinkingTurn(cur);
        long delay = computeAdaptivePollDelayMs(baseDelay, streamOnline, thinking);
        mainHandler.postDelayed(tick, delay);
    }

    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!active() || !windowHasFocus || !root.hasWindowFocus()) return;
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
        if (loading || t == null || pollExecutor.isShutdown()) return;
        loading = true;
        older.setEnabled(false);
        String page = earlier ? cursor : "";
        pollExecutor.execute(() -> {
            try {
                Page data = client.history(t, page, manual);
                app.runOnUiThread(() -> {
                    if (!current(rev, t)) return;
                    loading = false;
                    older.setEnabled(true);
                    serverReceiptSupported = data.receiptSupported;
                    scope = data.notice;
                    boolean first = messages.isEmpty();
                    int prevY = history.getScrollY();
                    int prevHeight = timeline.getHeight();
                    boolean wasNearBottom = first || userPinnedToBottom || isNearBottom();
                    boolean changed = first || earlier || manual;

                    boolean pageChanged = RemoteConversationState.mergeServerPage(
                            messages, data.messages, earlier, !manual && data.receiptSupported);
                    if (pageChanged) {
                        changed = true;
                    }
                    String newTailId = lastServerId();
                    boolean gotBrandNewMessage = !first && !earlier && !newTailId.isEmpty()
                            && !newTailId.equals(lastServerMessageTailId);
                    lastServerMessageTailId = newTailId;

                    if (earlier || first) cursor = data.nextCursor;
                    older.setVisibility(cursor.isEmpty() ? View.GONE : View.VISIBLE);

                    if (changed) {
                        renderTimeline(t, wasNearBottom, earlier, prevY, prevHeight, gotBrandNewMessage);
                    }
                    if (!earlier && manual && nextLookup == 0) checkReceipt();
                    scheduleNextTick();
                });
            } catch (Exception problem) {
                app.runOnUiThread(() -> {
                    if (!current(rev, t)) return;
                    loading = false;
                    older.setEnabled(true);
                    if (manual || messages.isEmpty()) {
                        showBanner(error(problem), "error", false);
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
            emptyTitle.setText("还没有可见对话消息");
            emptySub.setText("发一句消息或附一张图给 " + t.hostName() + " 试试看。");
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
        if (item.optimistic != null) {
            sb.append('|').append(item.optimistic.status).append(':').append(item.optimistic.progressText);
        }
        if (receiptSupported && item.fromServer && "user".equals(m.role)) {
            Receipt route = RemoteTurnStore.exact(routes, m);
            sb.append('|').append(route != null ? route.requestId + ":" + route.state : "");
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
        boolean self = "user".equals(message.role);

        LinearLayout outer = col();
        LinearLayout.LayoutParams outerLp = new LinearLayout.LayoutParams(-1, -2);
        outerLp.setMargins(dp(self ? 44 : 8), dp(5), dp(self ? 8 : 28), dp(5));
        outer.setLayoutParams(outerLp);

        LinearLayout bubble = col();
        String strokeHex = (opt != null && opt.status == RemoteConversationState.OptimisticStatus.FAILED)
                ? ThemeManager.SEMANTIC_RED
                : (opt != null && opt.status == RemoteConversationState.OptimisticStatus.UNCERTAIN)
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
        }

        // 气泡内多模态图片网格与文件卡片
        if (!message.attachments.isEmpty()) {
            View mediaBlock = buildAttachmentsContainer(message.attachments, t);
            bubble.addView(mediaBlock);
        }

        // 正文（如果附带了真实多模态卡片且文本仅为默认占位提示，不重复渲染冗余默认句）
        String bodyText = message.text;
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
                        || opt.status == RemoteConversationState.OptimisticStatus.UNCERTAIN);
                if (opt.status == RemoteConversationState.OptimisticStatus.FAILED) {
                    statusLabel.setTextColor(color(theme.redTextHex()));
                    statusLabel.setOnClickListener(v -> retryFailedOptimistic(t, opt));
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
                TextView lookupLink = text("查看回执", 11f, false);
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
            FrameLayout card = buildSingleImageTile(img, target, dp(224), dp(168));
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
                FrameLayout left = buildSingleImageTile(images.get(i), target, dp(108), dp(108));
                pair.addView(left, new LinearLayout.LayoutParams(dp(108), dp(108)));
                if (i + 1 < images.size()) {
                    FrameLayout right = buildSingleImageTile(images.get(i + 1), target, dp(108), dp(108));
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
            container.addView(fileCard);
        }
        return container;
    }

    private FrameLayout buildSingleImageTile(Attachment img, Target target, int widthPx, int heightPx) {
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

        bindImageView(iv, img, target, Math.max(widthPx, heightPx));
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
        if (iv == null || att == null) return;
        String cacheKey = !att.localPath.isEmpty()
                ? "p:" + att.localPath + ":" + reqPx
                : (!att.mediaToken.isEmpty() ? "t:" + att.mediaToken + ":" + reqPx : "");
        if (cacheKey.isEmpty()) return;
        iv.setTag(cacheKey);
        Bitmap cached = thumbCache.get(cacheKey);
        if (cached != null && !cached.isRecycled()) {
            iv.setImageBitmap(cached);
            return;
        }
        File existing = resolveExistingFile(att);
        if (existing != null) {
            decodeFileAsync(iv, cacheKey, existing, reqPx);
            return;
        }
        if (!att.mediaToken.isEmpty() && target != null) {
            fetchRemoteMediaAndBind(iv, cacheKey, att, target, reqPx);
        }
    }

    private void decodeFileAsync(ImageView iv, String cacheKey, File file, int reqPx) {
        if (mediaPool.isShutdown()) return;
        mediaPool.execute(() -> {
            Bitmap bmp = RemoteAttachmentStore.decodeSampledBitmap(file, reqPx, reqPx);
            if (bmp == null) return;
            thumbCache.put(cacheKey, bmp);
            mainHandler.post(() -> {
                if (active() && cacheKey.equals(iv.getTag()) && !bmp.isRecycled()) {
                    iv.setImageBitmap(bmp);
                }
            });
        });
    }

    private void fetchRemoteMediaAndBind(ImageView iv, String cacheKey, Attachment att, Target target, int reqPx) {
        if (mediaPool.isShutdown() || iv == null || att == null || att.mediaToken.isEmpty()) return;
        final int rev = state.revision();
        ImageBindObserver observer = new ImageBindObserver(iv, cacheKey, reqPx, rev, target);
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
                                liveView.setImageBitmap(finalBmp);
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
                "投递与回执状态",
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

    private List<RemoteTurnStore.Entry> renderTurns(Target t) {
        List<RemoteTurnStore.Entry> list = routes(t);
        turnsBadge.setVisibility(View.VISIBLE);
        int pendingCount = 0;
        for (RemoteTurnStore.Entry e : list) {
            if (!e.route.terminal) pendingCount++;
        }
        turnsBadge.setText(list.isEmpty() ? "回执" : "回执 · " + list.size());
        turnsBadge.setContentDescription("本会话回执 " + list.size() + " 条");
        if (pendingCount > 0) {
            turnsBadge.setTextColor(color(theme.accentTextHex()));
            turnsBadge.setBackground(cardFill(theme.accentSoftHex(), theme.accent, 99));
        } else {
            turnsBadge.setTextColor(color(theme.textSecondary));
            turnsBadge.setBackground(cardFill(theme.bg, theme.border, 99));
        }
        return list;
    }

    private void showTurns() {
        Target t = state.current;
        if (t == null || !sameComputer()) return;
        int rev = state.revision();
        if (!client.canLookup(t)) {
            String hint = client.known(t)
                    ? "这台电脑尚未支持按请求查收。请直接回看原会话记录，不会把查询发成新消息。"
                    : "暂时无法确认这台电脑的支持范围。请刷新原会话。";
            TextView msg = text(hint, 13.5f, false);
            msg.setTextColor(color(theme.textPrimary));
            showThemedDialog("本会话回执", null, msg, "知道了", null, null, null);
            return;
        }
        List<RemoteTurnStore.Entry> list = routes(t);
        if (list.isEmpty()) {
            Toast.makeText(app, "本机还没有这条会话的可查投递。", Toast.LENGTH_SHORT).show();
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
                "本会话回执 · " + list.size() + " 条",
                computer.shortLabel() + " · " + t.hostName() + " · 点击一条核对原请求，不会再次发信",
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
        TextView full = text("正在核对原请求…", 13.8f, false);
        full.setTextColor(color(theme.textPrimary));
        full.setTextIsSelectable(true);
        final Dialog popup;
        if (manual) {
            ScrollView scroll = new ScrollView(app);
            scroll.addView(full);
            popup = showThemedDialog(
                    "原消息回执",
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
            catch (Exception e) { failure = error(e) + "\n未重新投递。"; }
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
                    full.setText("请求号 " + route.requestId + "\n\n" + value);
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
                else if (result.completed) load(false, false);
            });
        });
    }

    private String receiptText(Receipt result) {
        String materials = state.accepted(result.requestId);
        return (materials.isEmpty() ? "" : materials + "\n")
                + result.title() + " · "
                + (result.deliveryId.isEmpty() ? "请求号 " + result.requestId : "投递号 " + result.deliveryId)
                + ("accepted".equals(result.wake) ? "\n提醒已受理" :
                "failed".equals(result.wake) || "rejected".equals(result.wake) ? "\n提醒未成功" : "")
                + (result.readConfirmed && !result.title().contains("已签收") && !materials.contains("已签收") ? "\n原会话已签收" : "")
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

    // ================= 附件选择与无阻断多模态发送 =================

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
            state.picker.open(app, data -> {
                if (!current(rev, t) || !sameComputer()) {
                    if (active()) Toast.makeText(app, "原会话已变化，未添加本次资料。", Toast.LENGTH_LONG).show();
                    return;
                }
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
            });
        } catch (IllegalStateException e) {
            showBanner(e.getMessage(), "error", false);
        }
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
            TextView msg = text("上一条投递状态尚未核实。另发一封会创建新的投递，可能重复使用额度。", 13.5f, false);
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
            showBanner("原投递状态待核实，请先在回执中查收。未重新发送。", "warn", true);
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
        RemoteConversationState.OptimisticTurn opt = state.beginOptimistic(
                t, request.requestId, body, instantAttachments,
                messages.size(), lastServerId(), true);
        input.setText("");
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
                        ? "\n资料已暂存，投递待核实。请先刷新，不会自动重发。"
                        : "\n资料和草稿已保留，本次尚未投递。");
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
                    showBanner("资料已暂存，投递待核实，点此查看回执。", "warn", true);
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
        RemoteConversationState.OptimisticTurn opt = state.beginOptimistic(
                t, clientRequestId, trimmed, Collections.emptyList(),
                messages.size(), lastServerId(), false);
        input.setText("");
        controls();
        renderTimeline(t, true, false);
        scrollToBottom(true);

        AppExecutors.runIo(() -> {
            boolean accepted = false, pending = false, completed = false;
            String message, id = clientRequestId, deliveryId = "", inlineReply = "";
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
                } else {
                    message = client.relay(t, request, body);
                    pending = false;
                    accepted = true;
                }
            } catch (Exception problem) {
                message = error(problem) + (pending ? "\n请先刷新，不会自动重发。" : "");
            }
            final String update = message;
            final boolean ok = accepted, unknown = pending, done = completed;
            final String sentId = id, sentDelivery = deliveryId, replyText = inlineReply;
            app.runOnUiThread(() -> {
                state.returned(t, body, update, ok);
                if (ok) {
                    state.markOptimisticSent(t, opt.localId, sentId, sentDelivery, done, replyText);
                    hideBanner();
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
            });
        });
    }

    private void retryFailedOptimistic(Target t, RemoteConversationState.OptimisticTurn opt) {
        if (t == null || opt == null || state.busy(t) || state.reading(t)) return;
        if (opt.hasMaterials) {
            if (state.attached(t)) {
                state.removeOptimistic(t, opt.localId);
                submitMaterials(t, opt.text);
            } else {
                Toast.makeText(app, "请重新选择待发资料后再发送。", Toast.LENGTH_SHORT).show();
            }
            return;
        }
        dispatch(t, opt.text, opt.localId);
    }
}
