package io.github.shellmind;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Window;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.shellmind.UnifiedHarnessShellController.Ui.*;
import static io.github.shellmind.HarnessV2Contracts.*;

/**
 * Harness v2 手机端唯一主画布控制器（框架 F4）：
 * - 单一主画布 + 极简 48dp 单行顶栏（仅保留菜单、会话标题、极简状态点与新对话）；
 * - 副屏活态按需细进度条（仅真实运行时出现，离线/空闲零占位）；
 * - 跨会话 2 秒轻提示条（支持一键跳转并自动消隐）；
 * - 纯本端视图状态记忆（每个 spaceId 独立持久化滚动位、草稿、引用版本、展开讨论串与上次停留会话，
 *   彻底解决按返回或重开丢会话的问题，绝不参与跨端视图同步）。
 */
public final class UnifiedHarnessShellController {

    public static final int TOP_BAR_HEIGHT_DP = 48;
    public static final long CROSS_SESSION_TOAST_DURATION_MS = 2000L;
    public static final int DEFAULT_RECENT_HISTORY_LIMIT = 24;
    public static final String DEFAULT_PREFS_NAME = "shellmind_harness_v2_local_view_state";

    /**
     * 跨端全局会话秒切抽屉的 6 组快捷分组标签：
     * 无论当前在 Codex、反重力、DSH、项目群聊还是随身助理中，均可 1 步直切任意其他端类会话。
     */
    public enum CrossHostDrawerFilter {
        ALL("all", "全部"),
        LOCAL("local", "随身"),
        ROOMS("rooms", "群聊"),
        ANTIGRAVITY("antigravity", "反重力"),
        CODEX("codex", "Codex"),
        DSH("dsh", "DSH");

        public final String wire;
        public final String label;

        CrossHostDrawerFilter(String wire, String label) {
            this.wire = wire;
            this.label = label;
        }

        public static CrossHostDrawerFilter fromWire(String raw) {
            if (raw == null) return ALL;
            String norm = raw.trim().toLowerCase(Locale.ROOT);
            for (CrossHostDrawerFilter f : values()) {
                if (f.wire.equals(norm) || f.label.equalsIgnoreCase(norm)) return f;
            }
            return ALL;
        }

        public boolean matches(RecentSpacesStore.SpaceEntry entry) {
            if (entry == null) return false;
            switch (this) {
                case LOCAL:
                    return entry.spaceKind == RecentSpacesStore.SpaceKind.LOCAL;
                case ROOMS:
                    return entry.spaceKind == RecentSpacesStore.SpaceKind.GLOBAL_ROOM
                            || entry.spaceKind == RecentSpacesStore.SpaceKind.PROJECT_ROOM;
                case ANTIGRAVITY:
                    return entry.spaceKind == RecentSpacesStore.SpaceKind.DIRECT_HOST
                            && "antigravity".equalsIgnoreCase(entry.hostId);
                case CODEX:
                    return entry.spaceKind == RecentSpacesStore.SpaceKind.DIRECT_HOST
                            && "codex".equalsIgnoreCase(entry.hostId);
                case DSH:
                    return entry.spaceKind == RecentSpacesStore.SpaceKind.DIRECT_HOST
                            && "dsh".equalsIgnoreCase(entry.hostId);
                case ALL:
                default:
                    return true;
            }
        }

        public boolean matches(HarnessV2Contracts.UnifiedSessionItem item) {
            if (item == null) return false;
            switch (this) {
                case LOCAL:
                    return item.spaceKind == HarnessV2Contracts.SpaceKind.DIRECT_LOCAL;
                case ROOMS:
                    return item.spaceKind == HarnessV2Contracts.SpaceKind.GLOBAL_ROOM
                            || item.spaceKind == HarnessV2Contracts.SpaceKind.PROJECT_ROOM;
                case ANTIGRAVITY:
                    return item.spaceKind == HarnessV2Contracts.SpaceKind.DIRECT_HOST
                            && "antigravity".equalsIgnoreCase(item.hostId);
                case CODEX:
                    return item.spaceKind == HarnessV2Contracts.SpaceKind.DIRECT_HOST
                            && "codex".equalsIgnoreCase(item.hostId);
                case DSH:
                    return item.spaceKind == HarnessV2Contracts.SpaceKind.DIRECT_HOST
                            && "dsh".equalsIgnoreCase(item.hostId);
                case ALL:
                default:
                    return true;
            }
        }
    }

    /** 跨端全局会话秒切抽屉回调接口。 */
    public interface GlobalSessionDrawerCallbacks {
        void onSelectSpace(RecentSpacesStore.SpaceEntry entry);
        default void onLongClickSpace(RecentSpacesStore.SpaceEntry entry) {}
        default void onFilterChanged(CrossHostDrawerFilter filter) {}
        default void onReturnToInbox() {}
        default void onNewLocalChat() {}
        default void onRefreshRequested() {}
        default void onDismissed() {}
    }

    /** 纯静态跨端筛选与搜索（供抽屉与单测直接复用）。 */
    public static List<RecentSpacesStore.SpaceEntry> filterGlobalDrawerSpaces(
            List<RecentSpacesStore.SpaceEntry> spaces,
            CrossHostDrawerFilter filter,
            String rawQuery
    ) {
        if (spaces == null || spaces.isEmpty()) return Collections.emptyList();
        CrossHostDrawerFilter active = filter != null ? filter : CrossHostDrawerFilter.ALL;
        List<RecentSpacesStore.SpaceEntry> out = new ArrayList<>();
        for (RecentSpacesStore.SpaceEntry e : spaces) {
            if (e == null) continue;
            if (!active.matches(e)) continue;
            if (!QuickSpaceSwitcherSheet.matchesQuery(e, rawQuery)) continue;
            out.add(e);
        }
        return out;
    }

    private static final class EmbeddedDrawerHolder {
        final LinearLayout tabsRow;
        final LinearLayout listHost;
        GlobalSessionDrawerCallbacks cb;
        CrossHostDrawerFilter activeFilter = CrossHostDrawerFilter.ALL;
        String lastThemeKey = "";
        String lastTabsSig = "";
        String lastListSig = "";
        List<RecentSpacesStore.SpaceEntry> source = Collections.emptyList();
        String searchQuery = "";
        String activeSpaceId = "";

        EmbeddedDrawerHolder(LinearLayout tabsRow, LinearLayout listHost) {
            this.tabsRow = tabsRow;
            this.listHost = listHost;
        }
    }

    private static String computeEmbeddedDrawerListSignature(
            String themeKey,
            CrossHostDrawerFilter filter,
            String searchQuery,
            String activeSpaceId,
            List<RecentSpacesStore.SpaceEntry> visible
    ) {
        StringBuilder sb = new StringBuilder(160);
        sb.append(themeKey).append('|')
                .append(filter != null ? filter.name() : "ALL").append('|')
                .append(searchQuery != null ? searchQuery : "").append('|')
                .append(activeSpaceId != null ? activeSpaceId : "").append('|')
                .append(visible.size()).append(':');
        for (RecentSpacesStore.SpaceEntry e : visible) {
            if (e == null) continue;
            sb.append(e.spaceId).append('#')
                    .append(e.pinned).append('#')
                    .append(e.title).append('#')
                    .append(e.subtitle).append('#')
                    .append(e.unreadCount).append('#')
                    .append(e.busy).append('#')
                    .append(e.needsAttention).append('#')
                    .append(e.lastActivityMs).append(',');
        }
        return sb.toString();
    }

    /**
     * 在主界面左侧抽屉容器内渲染跨端全局会话区（顶部 6 组快捷标签：全部 / 随身 / 群聊 / 反重力 / Codex / DSH），
     * 取消旧版抽屉只切单一来源的限制，且采用签名缓存防闪屏与横向滚动位保留，零工程味、无多余「回信」按钮。
     */
    public static void renderCrossHostEmbeddedSection(
            LinearLayout container,
            List<RecentSpacesStore.SpaceEntry> allSpaces,
            CrossHostDrawerFilter activeFilter,
            String searchQuery,
            String activeSpaceId,
            ThemeManager theme,
            GlobalSessionDrawerCallbacks cb
    ) {
        if (container == null) return;
        Context ctx = container.getContext();
        ThemeManager t = theme != null ? theme : ThemeManager.load(ctx);
        String themeKey = (t.isDark ? "D|" : "L|") + t.surface + "|" + t.accent + "|" + t.border + "|" + t.fontScale;
        CrossHostDrawerFilter safeFilter = activeFilter != null ? activeFilter : CrossHostDrawerFilter.ALL;
        List<RecentSpacesStore.SpaceEntry> source = allSpaces != null ? allSpaces : Collections.emptyList();
        String safeQuery = searchQuery != null ? searchQuery : "";
        String safeActiveId = activeSpaceId != null ? activeSpaceId : "";

        EmbeddedDrawerHolder holder;
        if (container.getTag() instanceof EmbeddedDrawerHolder && container.getChildCount() >= 2) {
            holder = (EmbeddedDrawerHolder) container.getTag();
        } else {
            container.removeAllViews();
            container.setOrientation(LinearLayout.VERTICAL);

            HorizontalScrollView tabsScroll = new HorizontalScrollView(ctx);
            tabsScroll.setHorizontalScrollBarEnabled(false);
            tabsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
            LinearLayout tabsRow = row(ctx);
            tabsScroll.addView(tabsRow, new ViewGroup.LayoutParams(WRAP, WRAP));
            LinearLayout.LayoutParams tslp = new LinearLayout.LayoutParams(MATCH, WRAP);
            tslp.topMargin = dp(ctx, 2);
            tslp.bottomMargin = dp(ctx, 8);
            container.addView(tabsScroll, tslp);

            LinearLayout listHost = column(ctx);
            container.addView(listHost, new LinearLayout.LayoutParams(MATCH, WRAP));

            holder = new EmbeddedDrawerHolder(tabsRow, listHost);
            container.setTag(holder);
        }

        holder.cb = cb;
        holder.activeFilter = safeFilter;
        holder.source = source;
        holder.searchQuery = safeQuery;
        holder.activeSpaceId = safeActiveId;
        holder.lastThemeKey = themeKey;

        final EmbeddedDrawerHolder activeHolder = holder;
        final Runnable[] paint = new Runnable[1];
        paint[0] = () -> {
            CrossHostDrawerFilter cur = activeHolder.activeFilter;
            String tabsSig = activeHolder.lastThemeKey + "|" + cur.name();
            if (!tabsSig.equals(activeHolder.lastTabsSig) || activeHolder.tabsRow.getChildCount() == 0) {
                activeHolder.lastTabsSig = tabsSig;
                activeHolder.tabsRow.removeAllViews();
                for (int i = 0; i < CrossHostDrawerFilter.values().length; i++) {
                    final CrossHostDrawerFilter tab = CrossHostDrawerFilter.values()[i];
                    boolean selected = tab == cur;
                    TextView pill = buildDrawerFilterPill(ctx, t, tab.label, selected);
                    pill.setOnClickListener(v -> {
                        if (activeHolder.activeFilter == tab) return;
                        activeHolder.activeFilter = tab;
                        if (activeHolder.cb != null) activeHolder.cb.onFilterChanged(tab);
                        paint[0].run();
                    });
                    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(WRAP, WRAP);
                    if (i > 0) plp.setMarginStart(dp(ctx, 6));
                    activeHolder.tabsRow.addView(pill, plp);
                }
            }

            List<RecentSpacesStore.SpaceEntry> visible =
                    filterGlobalDrawerSpaces(activeHolder.source, cur, activeHolder.searchQuery);
            String listSig = computeEmbeddedDrawerListSignature(
                    activeHolder.lastThemeKey, cur, activeHolder.searchQuery, activeHolder.activeSpaceId, visible);
            if (listSig.equals(activeHolder.lastListSig) && activeHolder.listHost.getChildCount() > 0) {
                return;
            }
            activeHolder.lastListSig = listSig;
            activeHolder.listHost.removeAllViews();
            long nowMs = System.currentTimeMillis();
            if (visible.isEmpty()) {
                TextView empty = label(ctx,
                        !activeHolder.searchQuery.trim().isEmpty()
                                ? "当前分组下没有匹配的对话"
                                : "当前分组下暂无会话",
                        12.2f, t.textMuted, t);
                empty.setPadding(dp(ctx, 6), dp(ctx, 10), dp(ctx, 6), dp(ctx, 10));
                activeHolder.listHost.addView(empty);
                return;
            }
            boolean shownPinned = false;
            boolean shownRecent = false;
            for (RecentSpacesStore.SpaceEntry entry : visible) {
                if (entry == null) continue;
                if (entry.pinned && !shownPinned) {
                    shownPinned = true;
                    activeHolder.listHost.addView(buildDrawerSubSection(ctx, t, "置顶"));
                } else if (!entry.pinned && !shownRecent) {
                    shownRecent = true;
                    if (shownPinned) {
                        activeHolder.listHost.addView(buildDrawerSubSection(ctx, t, "最近对话"));
                    }
                }
                boolean isCurrent = !activeHolder.activeSpaceId.isEmpty()
                        && activeHolder.activeSpaceId.equals(entry.spaceId);
                activeHolder.listHost.addView(buildDrawerSpaceRow(ctx, t, entry, isCurrent, nowMs, activeHolder.cb));
            }
        };
        paint[0].run();
    }

    /**
     * 跨端全局会话秒切抽屉（全高左侧滑出式弹窗）：
     * 在任意单聊（Codex / 反重力 / DSH）、群聊或随身助理里拉出抽屉或点顶栏切换，
     * 顶部常驻「全部 / 随身 / 群聊 / 反重力 / Codex / DSH」6 组快捷分组标签，
     * 一键秒切任意其他端类会话，底部干净清爽且绝无「回信」工程按钮。
     */
    public static Dialog showGlobalSessionDrawerDialog(
            Activity activity,
            ThemeManager theme,
            String currentSpaceId,
            List<RecentSpacesStore.SpaceEntry> spaces,
            CrossHostDrawerFilter initialFilter,
            GlobalSessionDrawerCallbacks cb
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
        ThemeManager t = theme != null ? theme : ThemeManager.load(activity);
        Dialog dlg = new Dialog(activity, t.isDark
                ? android.R.style.Theme_DeviceDefault_NoActionBar
                : android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout backdrop = new FrameLayout(activity);
        backdrop.setBackgroundColor(ThemeManager.parseColorSafe(t.scrimHex(), 0x52000000));
        backdrop.setOnClickListener(v -> dlg.dismiss());

        int screenW = activity.getResources().getDisplayMetrics().widthPixels;
        int drawerW = Math.min(dp(activity, 336), Math.max(dp(activity, 276), Math.round(screenW * 0.86f)));

        LinearLayout panel = column(activity);
        panel.setBackgroundColor(ink(t.surface));
        panel.setElevation(dp(activity, 12));
        panel.setClickable(true);
        panel.setPadding(dp(activity, 14), dp(activity, 12), dp(activity, 14), dp(activity, 12));

        // 顶栏：标题 + 关闭按钮
        LinearLayout topHead = row(activity);
        ImageView ivBrand = icon(activity, MonoIcons.Icon.SPARK, 18, t.accentTextHex());
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(WRAP, WRAP);
        blp.setMarginEnd(dp(activity, 8));
        topHead.addView(ivBrand, blp);

        TextView tvTitle = label(activity, "快速切换会话", 16f, t.textPrimary, t);
        tvTitle.setTypeface(null, Typeface.BOLD);
        topHead.addView(tvTitle, weight());

        ImageView btnClose = icon(activity, MonoIcons.Icon.CLOSE, 18, t.textSecondary);
        btnClose.setPadding(dp(activity, 8), dp(activity, 8), dp(activity, 8), dp(activity, 8));
        btnClose.setContentDescription("关闭抽屉");
        btnClose.setOnClickListener(v -> dlg.dismiss());
        topHead.addView(btnClose);
        panel.addView(topHead);

        // 搜索框
        LinearLayout searchWrap = row(activity);
        searchWrap.setBackground(rounded(activity, t.inputBg, 13));
        searchWrap.setPadding(dp(activity, 11), dp(activity, 2), dp(activity, 11), dp(activity, 2));
        searchWrap.setMinimumHeight(dp(activity, 38));
        ImageView ivSearch = icon(activity, MonoIcons.Icon.SEARCH, 15, t.textMuted);
        LinearLayout.LayoutParams slpIcon = new LinearLayout.LayoutParams(WRAP, WRAP);
        slpIcon.setMarginEnd(dp(activity, 7));
        searchWrap.addView(ivSearch, slpIcon);

        EditText etSearch = new EditText(activity);
        etSearch.setHint("搜随身、群聊、反重力、Codex 或 DSH");
        etSearch.setSingleLine(true);
        etSearch.setTextSize(13.2f);
        etSearch.setTextColor(ink(t.textPrimary));
        etSearch.setHintTextColor(ink(t.textMuted));
        etSearch.setBackground(null);
        etSearch.setPadding(0, dp(activity, 7), 0, dp(activity, 7));
        etSearch.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        searchWrap.addView(etSearch, weight());

        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(MATCH, WRAP);
        swLp.topMargin = dp(activity, 10);
        swLp.bottomMargin = dp(activity, 10);
        panel.addView(searchWrap, swLp);

        // 顶部 6 组快捷分组标签：全部 / 随身 / 群聊 / 反重力 / Codex / DSH
        HorizontalScrollView filterScroll = new HorizontalScrollView(activity);
        filterScroll.setHorizontalScrollBarEnabled(false);
        filterScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout filterRow = row(activity);
        filterScroll.addView(filterRow, new ViewGroup.LayoutParams(WRAP, WRAP));
        LinearLayout.LayoutParams fslp = new LinearLayout.LayoutParams(MATCH, WRAP);
        fslp.bottomMargin = dp(activity, 10);
        panel.addView(filterScroll, fslp);

        // 会话滚动列表
        ScrollView listScroll = new ScrollView(activity);
        listScroll.setVerticalScrollBarEnabled(false);
        LinearLayout listHost = column(activity);
        listScroll.addView(listHost, new ViewGroup.LayoutParams(MATCH, WRAP));
        panel.addView(listScroll, new LinearLayout.LayoutParams(MATCH, 0, 1f));

        // 底部清爽快捷栏（无「回信」工程按钮）
        View footDiv = new View(activity);
        footDiv.setBackgroundColor(ink(t.border));
        LinearLayout.LayoutParams fdlp = new LinearLayout.LayoutParams(MATCH, 1);
        fdlp.topMargin = dp(activity, 8);
        fdlp.bottomMargin = dp(activity, 10);
        panel.addView(footDiv, fdlp);

        LinearLayout footer = row(activity);
        TextView btnInbox = buildDrawerFooterChip(activity, t, MonoIcons.Icon.CHAT_BUBBLE, "消息首页", false);
        btnInbox.setOnClickListener(v -> {
            dlg.dismiss();
            if (cb != null) cb.onReturnToInbox();
        });
        LinearLayout.LayoutParams inboxLp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        inboxLp.setMarginEnd(dp(activity, 7));
        footer.addView(btnInbox, inboxLp);

        TextView btnNewLocal = buildDrawerFooterChip(activity, t, MonoIcons.Icon.NEW_CHAT, "新对话", true);
        btnNewLocal.setOnClickListener(v -> {
            dlg.dismiss();
            if (cb != null) cb.onNewLocalChat();
        });
        LinearLayout.LayoutParams newLp = new LinearLayout.LayoutParams(0, WRAP, 1f);
        newLp.setMarginEnd(dp(activity, 7));
        footer.addView(btnNewLocal, newLp);

        FrameLayout btnRefresh = new FrameLayout(activity);
        btnRefresh.setBackground(roundedWithStroke(activity, t.bg, t.border, 12));
        btnRefresh.setContentDescription("刷新会话列表");
        btnRefresh.setClickable(true);
        btnRefresh.setFocusable(true);
        ImageView ivRef = icon(activity, MonoIcons.Icon.REFRESH, 16, t.textSecondary);
        btnRefresh.addView(ivRef, new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.CENTER));
        btnRefresh.setOnClickListener(v -> {
            if (cb != null) cb.onRefreshRequested();
            dlg.dismiss();
        });
        footer.addView(btnRefresh, new LinearLayout.LayoutParams(dp(activity, 40), dp(activity, 40)));
        panel.addView(footer);

        backdrop.addView(panel, new FrameLayout.LayoutParams(drawerW, MATCH, Gravity.START));

        final CrossHostDrawerFilter[] activeFilterRef = {
                initialFilter != null ? initialFilter : CrossHostDrawerFilter.ALL
        };
        final List<RecentSpacesStore.SpaceEntry> source = spaces != null ? spaces : Collections.emptyList();

        GlobalSessionDrawerCallbacks wrappedCb = new GlobalSessionDrawerCallbacks() {
            @Override public void onSelectSpace(RecentSpacesStore.SpaceEntry entry) {
                dlg.dismiss();
                if (cb != null) cb.onSelectSpace(entry);
            }
            @Override public void onLongClickSpace(RecentSpacesStore.SpaceEntry entry) {
                dlg.dismiss();
                if (cb != null) cb.onLongClickSpace(entry);
            }
            @Override public void onFilterChanged(CrossHostDrawerFilter filter) {
                if (cb != null) cb.onFilterChanged(filter);
            }
        };

        final Runnable[] renderList = new Runnable[1];
        renderList[0] = () -> {
            filterRow.removeAllViews();
            CrossHostDrawerFilter cur = activeFilterRef[0];
            for (int i = 0; i < CrossHostDrawerFilter.values().length; i++) {
                final CrossHostDrawerFilter tab = CrossHostDrawerFilter.values()[i];
                boolean selected = tab == cur;
                TextView pill = buildDrawerFilterPill(activity, t, tab.label, selected);
                pill.setOnClickListener(v -> {
                    if (activeFilterRef[0] == tab) return;
                    activeFilterRef[0] = tab;
                    wrappedCb.onFilterChanged(tab);
                    renderList[0].run();
                });
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(WRAP, WRAP);
                if (i > 0) plp.setMarginStart(dp(activity, 6));
                filterRow.addView(pill, plp);
            }

            listHost.removeAllViews();
            String q = etSearch.getText() != null ? etSearch.getText().toString() : "";
            List<RecentSpacesStore.SpaceEntry> filtered = filterGlobalDrawerSpaces(source, cur, q);
            long nowMs = System.currentTimeMillis();
            if (filtered.isEmpty()) {
                TextView empty = label(activity,
                        !q.trim().isEmpty() ? "没有找到匹配的会话或群聊" : "该分类下暂无会话",
                        12.8f, t.textMuted, t);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(activity, 12), dp(activity, 32), dp(activity, 12), dp(activity, 32));
                listHost.addView(empty);
                return;
            }
            boolean shownPinned = false;
            boolean shownRecent = false;
            for (RecentSpacesStore.SpaceEntry entry : filtered) {
                if (entry == null) continue;
                if (entry.pinned && !shownPinned) {
                    shownPinned = true;
                    listHost.addView(buildDrawerSubSection(activity, t, "置顶"));
                } else if (!entry.pinned && !shownRecent) {
                    shownRecent = true;
                    if (shownPinned) {
                        listHost.addView(buildDrawerSubSection(activity, t, "最近对话"));
                    }
                }
                boolean isCurrent = currentSpaceId != null && !currentSpaceId.isEmpty()
                        && currentSpaceId.equals(entry.spaceId);
                listHost.addView(buildDrawerSpaceRow(activity, t, entry, isCurrent, nowMs, wrappedCb));
            }
        };

        etSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { renderList[0].run(); }
        });
        renderList[0].run();

        dlg.setContentView(backdrop);
        dlg.setOnDismissListener(d -> {
            if (cb != null) cb.onDismissed();
        });
        dlg.show();
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        panel.setTranslationX(-drawerW);
        panel.animate().translationX(0f).setDuration(200L).start();
        return dlg;
    }

    private static TextView buildDrawerFilterPill(Context ctx, ThemeManager t, String textVal, boolean selected) {
        TextView tv = new TextView(ctx);
        tv.setText(textVal);
        tv.setTextSize(12f);
        tv.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
        tv.setTextColor(ink(selected ? t.primaryBtnFg : t.textSecondary));
        tv.setSingleLine(true);
        tv.setIncludeFontPadding(false);
        tv.setPadding(dp(ctx, 11), dp(ctx, 6), dp(ctx, 11), dp(ctx, 6));
        tv.setBackground(rounded(ctx, selected ? t.primaryBtnBg : t.inputBg, 99));
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private static TextView buildDrawerSubSection(Context ctx, ThemeManager t, String labelText) {
        TextView tv = new TextView(ctx);
        tv.setText(labelText);
        tv.setTextSize(11.2f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(ink(t.textMuted));
        tv.setPadding(dp(ctx, 4), dp(ctx, 6), dp(ctx, 4), dp(ctx, 5));
        return tv;
    }

    private static TextView buildDrawerFooterChip(
            Context ctx, ThemeManager t, MonoIcons.Icon glyph, String textVal, boolean primary
    ) {
        TextView tv = new TextView(ctx);
        tv.setText(textVal);
        tv.setTextSize(12.6f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setMinHeight(dp(ctx, 40));
        tv.setPadding(dp(ctx, 10), dp(ctx, 8), dp(ctx, 10), dp(ctx, 8));
        int fg = ink(primary ? t.primaryBtnFg : t.textPrimary);
        tv.setTextColor(fg);
        tv.setCompoundDrawablesRelative(MonoIcons.createBounds(ctx, glyph, 15, fg), null, null, null);
        tv.setCompoundDrawablePadding(dp(ctx, 6));
        tv.setBackground(primary
                ? rounded(ctx, t.primaryBtnBg, 12)
                : roundedWithStroke(ctx, t.bg, t.border, 12));
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private static View buildDrawerSpaceRow(
            Context ctx,
            ThemeManager t,
            RecentSpacesStore.SpaceEntry entry,
            boolean isCurrent,
            long nowMs,
            GlobalSessionDrawerCallbacks cb
    ) {
        LinearLayout card = row(ctx);
        card.setPadding(dp(ctx, 10), dp(ctx, 9), dp(ctx, 10), dp(ctx, 9));
        card.setBackground(isCurrent
                ? roundedWithStroke(ctx, t.accentSoftHex(), t.border, 13)
                : roundedWithStroke(ctx, t.bg, t.border, 13));
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> {
            if (cb != null) cb.onSelectSpace(entry);
        });
        card.setOnLongClickListener(v -> {
            if (cb != null) {
                cb.onLongClickSpace(entry);
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.bottomMargin = dp(ctx, 6);
        card.setLayoutParams(lp);

        FrameLayout avatar = MobileRedesignViews.buildSpaceAvatarBadge(ctx, t, entry);
        LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(dp(ctx, 36), dp(ctx, 36));
        avLp.setMarginEnd(dp(ctx, 10));
        if (avatar.getChildCount() > 0) {
            View tile = avatar.getChildAt(0);
            tile.setLayoutParams(new FrameLayout.LayoutParams(dp(ctx, 36), dp(ctx, 36)));
        }
        card.addView(avatar, avLp);

        LinearLayout mid = column(ctx);
        mid.setLayoutParams(weight());

        String cleanTitle = QuickSpaceSwitcherSheet.cleanTitleFor(entry);
        LinearLayout top = row(ctx);
        TextView tvTitle = single(label(ctx, cleanTitle, 13.6f,
                isCurrent ? t.accentTextHex() : t.textPrimary, t));
        tvTitle.setTypeface(null, Typeface.BOLD);
        top.addView(tvTitle, weight());

        TextView kindTag = MobileRedesignViews.buildSoftKindTag(ctx, t, entry);
        if (kindTag != null) {
            LinearLayout.LayoutParams klp = new LinearLayout.LayoutParams(WRAP, WRAP);
            klp.setMarginStart(dp(ctx, 5));
            top.addView(kindTag, klp);
        }

        String timeText = QuickSpaceSwitcherSheet.formatRelativeTimeMs(
                Math.max(entry.lastActivityMs, entry.lastVisitedMs), nowMs);
        if (!timeText.isEmpty()) {
            TextView tvTime = label(ctx, timeText, 10.6f, t.textMuted, t);
            tvTime.setPaddingRelative(dp(ctx, 6), 0, 0, 0);
            top.addView(tvTime);
        }
        mid.addView(top);

        String subText;
        String subColor;
        if (entry.hasDraft && !entry.draftPreview.isEmpty()) {
            subText = "[草稿] " + entry.draftPreview;
            subColor = t.amberTextHex();
        } else {
            subText = MobileRedesignViews.formatUnifiedCardSubtitle(entry, cleanTitle);
            subColor = entry.needsAttention ? t.amberTextHex() : t.textSecondary;
        }
        TextView tvSub = single(label(ctx, subText, 11.5f, subColor, t));
        tvSub.setPadding(0, dp(ctx, 2), 0, 0);
        mid.addView(tvSub);
        card.addView(mid);

        if (entry.unreadCount > 0) {
            TextView unread = new TextView(ctx);
            unread.setText(entry.unreadCount > 99 ? "99+" : String.valueOf(entry.unreadCount));
            unread.setTextSize(10f);
            unread.setTypeface(null, Typeface.BOLD);
            unread.setTextColor(ink(t.primaryBtnFg));
            unread.setPadding(dp(ctx, 6), dp(ctx, 2), dp(ctx, 6), dp(ctx, 2));
            unread.setBackground(rounded(ctx, t.primaryBtnBg, 99));
            LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(WRAP, WRAP);
            ulp.setMarginStart(dp(ctx, 6));
            card.addView(unread, ulp);
        }
        return card;
    }

    private static GradientDrawable roundedWithStroke(Context c, String fill, String stroke, int radius) {
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ink(fill));
        if (stroke != null && !stroke.isEmpty()) {
            bg.setStroke(Math.max(1, dp(c, 1) / 2), ink(stroke));
        }
        bg.setCornerRadius(dp(c, radius));
        return bg;
    }

    /** 极简顶栏状态点语义色（对应 ThemeManager 暖纸白 / 墨绿深色双态色板）。 */
    public enum StatusDotTone {
        WORKING("运行中"),
        WAITING("待确认"),
        REPLIED("已回复"),
        OFFLINE("离线");

        public final String defaultLabel;

        StatusDotTone(String defaultLabel) {
            this.defaultLabel = defaultLabel;
        }

        public static StatusDotTone fromSession(HarnessV2Contracts.UnifiedSessionItem item) {
            if (item == null) return OFFLINE;
            if (item.needsHuman || item.liveState == HarnessV2Contracts.LiveState.WAITING) {
                return WAITING;
            }
            if (item.liveState == HarnessV2Contracts.LiveState.WORKING) {
                return WORKING;
            }
            if (item.liveState == HarnessV2Contracts.LiveState.OFFLINE) {
                return OFFLINE;
            }
            return REPLIED;
        }

        public String resolveColorHex(ThemeManager theme) {
            ThemeManager t = theme != null ? theme : ThemeManager.lightPalette();
            switch (this) {
                case WORKING:
                    return t.accent;
                case WAITING:
                    return ThemeManager.SEMANTIC_AMBER;
                case REPLIED:
                    return ThemeManager.SEMANTIC_GREEN;
                case OFFLINE:
                default:
                    return t.textMuted;
            }
        }
    }

    /** 返回键分阶段处理结果，保证绝不把当前活跃会话清空或踢回空白首页。 */
    public enum BackResolution {
        CLOSED_DRAWER,
        CLOSED_DETAILS,
        COLLAPSED_EXPANDED_THREADS,
        KEEP_ACTIVE_SESSION_PASS_TO_SYSTEM
    }

    /** 唯一主画布不可变 UI 状态快照。 */
    public static final class ShellUiModel {
        public final HarnessV2Contracts.UnifiedSessionItem activeSession;
        public final StatusDotTone statusDotTone;
        public final String statusLabel;
        public final boolean bgActivityRunning;
        public final String bgActivityStatusText;
        public final boolean transientToastVisible;
        public final String transientToastSpaceId;
        public final String transientToastLabel;
        public final boolean drawerOpen;
        public final int expandedThreadCount;

        public ShellUiModel(
                HarnessV2Contracts.UnifiedSessionItem activeSession,
                StatusDotTone statusDotTone,
                String statusLabel,
                boolean bgActivityRunning,
                String bgActivityStatusText,
                boolean transientToastVisible,
                String transientToastSpaceId,
                String transientToastLabel,
                boolean drawerOpen,
                int expandedThreadCount
        ) {
            this.activeSession = activeSession;
            this.statusDotTone = statusDotTone == null ? StatusDotTone.OFFLINE : statusDotTone;
            this.statusLabel = safe(statusLabel).isEmpty()
                    ? this.statusDotTone.defaultLabel
                    : safe(statusLabel);
            this.bgActivityRunning = bgActivityRunning;
            this.bgActivityStatusText = bgActivityRunning ? safe(bgActivityStatusText) : "";
            this.transientToastVisible = transientToastVisible && !safe(transientToastLabel).isEmpty();
            this.transientToastSpaceId = this.transientToastVisible ? safe(transientToastSpaceId) : "";
            this.transientToastLabel = this.transientToastVisible ? safe(transientToastLabel) : "";
            this.drawerOpen = drawerOpen;
            this.expandedThreadCount = Math.max(0, expandedThreadCount);
        }

        public String activeTitle() {
            if (activeSession == null || activeSession.title.isEmpty()) {
                return "ShellMind";
            }
            return activeSession.title;
        }
    }

    /**
     * 纯本端视图状态存储（仅写本地 SharedPreferences 或 JVM 内存后端，绝不跨端同步）：
     * 保存每个 spaceId 的滚动位置、未发草稿、版本锁死引用、已展开 threadId 集合及 lastActiveSpaceId。
     * 写穿内存缓存 + 380ms 防抖合并批量落盘，彻底避免高频打字/滚动触发主线程 JSON 解析与 QueuedWork 堆积。
     */
    public static final class LocalViewStateStore {
        private static final String KEY_LAST_ACTIVE_SPACE = "last_active_space_id";
        private static final String KEY_RECENT_SPACES = "recent_space_ids_json";
        private static final String KEY_STATE_PREFIX = "space_view_state_";
        static final long DEFAULT_WRITE_DEBOUNCE_MS = 380L;

        interface DebounceScheduler {
            void schedule(long delayMs, Runnable task);
            void cancel(Runnable task);
        }

        private static final class DefaultDebounceScheduler implements DebounceScheduler {
            private static volatile ScheduledExecutorService fallbackExecutor;
            private final Handler mainHandler;
            private ScheduledFuture<?> pendingFuture;

            DefaultDebounceScheduler() {
                Handler h = null;
                try {
                    Looper looper = Looper.getMainLooper();
                    if (looper != null) {
                        h = new Handler(looper);
                    }
                } catch (Throwable ignored) {
                }
                this.mainHandler = h;
            }

            private static ScheduledExecutorService ensureFallbackExecutor() {
                ScheduledExecutorService ex = fallbackExecutor;
                if (ex == null) {
                    synchronized (DefaultDebounceScheduler.class) {
                        ex = fallbackExecutor;
                        if (ex == null) {
                            ex = Executors.newSingleThreadScheduledExecutor(r -> {
                                Thread t = new Thread(r, "sm-view-state-flush");
                                t.setDaemon(true);
                                return t;
                            });
                            fallbackExecutor = ex;
                        }
                    }
                }
                return ex;
            }

            @Override
            public synchronized void schedule(long delayMs, Runnable task) {
                if (task == null) return;
                long safeDelay = Math.max(0L, delayMs);
                if (mainHandler != null) {
                    try {
                        mainHandler.removeCallbacks(task);
                        if (mainHandler.postDelayed(task, safeDelay)) {
                            return;
                        }
                    } catch (Throwable ignored) {
                    }
                }
                if (pendingFuture != null) {
                    pendingFuture.cancel(false);
                }
                pendingFuture = ensureFallbackExecutor().schedule(task, safeDelay, TimeUnit.MILLISECONDS);
            }

            @Override
            public synchronized void cancel(Runnable task) {
                if (mainHandler != null && task != null) {
                    try {
                        mainHandler.removeCallbacks(task);
                    } catch (Throwable ignored) {
                    }
                }
                if (pendingFuture != null) {
                    pendingFuture.cancel(false);
                    pendingFuture = null;
                }
            }
        }

        private static final class SharedWriteBuffer {
            final SharedPreferences prefs;
            final Map<String, String> memoryCache = new HashMap<>();
            final Map<String, JSONObject> parsedExtraCache = new HashMap<>();
            final Map<String, String> pendingWrites = new LinkedHashMap<>();
            final long debounceMs;
            final DebounceScheduler scheduler;
            final AtomicInteger diskApplyCount = new AtomicInteger(0);
            final Object lock = new Object();
            final Runnable flushTask = this::flushNow;

            SharedWriteBuffer(SharedPreferences prefs, long debounceMs, DebounceScheduler scheduler) {
                this.prefs = prefs;
                this.debounceMs = Math.max(0L, debounceMs);
                this.scheduler = scheduler != null ? scheduler : new DefaultDebounceScheduler();
            }

            String getString(String key, String fallback) {
                synchronized (lock) {
                    if (memoryCache.containsKey(key)) {
                        String cached = memoryCache.get(key);
                        return cached != null ? cached : fallback;
                    }
                }
                if (prefs != null) {
                    try {
                        String v = prefs.getString(key, null);
                        if (v != null) {
                            synchronized (lock) {
                                if (!memoryCache.containsKey(key)) {
                                    memoryCache.put(key, v);
                                }
                                String latest = memoryCache.get(key);
                                return latest != null ? latest : v;
                            }
                        }
                    } catch (Throwable ignored) {
                    }
                }
                return fallback;
            }

            JSONObject getExtraJson(String fullKey) {
                synchronized (lock) {
                    JSONObject cached = parsedExtraCache.get(fullKey);
                    if (cached != null) {
                        return cached;
                    }
                }
                String raw = getString(fullKey, "");
                JSONObject parsed;
                try {
                    parsed = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
                } catch (Exception ignored) {
                    parsed = new JSONObject();
                }
                synchronized (lock) {
                    if (!parsedExtraCache.containsKey(fullKey)) {
                        parsedExtraCache.put(fullKey, parsed);
                    }
                    return parsedExtraCache.get(fullKey);
                }
            }

            void putJson(String fullKey, JSONObject obj, boolean immediate) {
                if (obj == null) return;
                String serialized = obj.toString();
                synchronized (lock) {
                    parsedExtraCache.put(fullKey, obj);
                }
                putString(fullKey, serialized, immediate);
            }

            void putString(String key, String value, boolean immediate) {
                String safeVal = value == null ? "" : value;
                boolean needSchedule = false;
                synchronized (lock) {
                    String prev = memoryCache.get(key);
                    if (prev != null && prev.equals(safeVal) && !pendingWrites.containsKey(key)) {
                        return;
                    }
                    memoryCache.put(key, safeVal);
                    if (prefs == null) {
                        return;
                    }
                    pendingWrites.put(key, safeVal);
                    needSchedule = !immediate && debounceMs > 0L;
                }
                if (needSchedule) {
                    scheduler.schedule(debounceMs, flushTask);
                } else {
                    flushNow();
                }
            }

            void flushNow() {
                scheduler.cancel(flushTask);
                Map<String, String> batch;
                synchronized (lock) {
                    if (prefs == null || pendingWrites.isEmpty()) {
                        return;
                    }
                    batch = new LinkedHashMap<>(pendingWrites);
                    pendingWrites.clear();
                }
                try {
                    SharedPreferences.Editor ed = prefs.edit();
                    for (Map.Entry<String, String> e : batch.entrySet()) {
                        ed.putString(e.getKey(), e.getValue());
                    }
                    ed.apply();
                    diskApplyCount.incrementAndGet();
                } catch (Throwable ignored) {
                }
            }

            int pendingCount() {
                synchronized (lock) {
                    return pendingWrites.size();
                }
            }
        }

        private final SharedWriteBuffer buffer;
        private final String statePrefix;

        public LocalViewStateStore(Context ctx) {
            this(ctx == null ? null : ctx.getSharedPreferences(DEFAULT_PREFS_NAME, Context.MODE_PRIVATE));
        }

        public LocalViewStateStore(SharedPreferences prefs) {
            this(new SharedWriteBuffer(prefs, DEFAULT_WRITE_DEBOUNCE_MS, null), KEY_STATE_PREFIX);
        }

        LocalViewStateStore(SharedPreferences prefs, long debounceMs, DebounceScheduler scheduler) {
            this(new SharedWriteBuffer(prefs, debounceMs, scheduler), KEY_STATE_PREFIX);
        }

        private LocalViewStateStore(SharedWriteBuffer buffer, String prefix) {
            this.buffer = buffer;
            this.statePrefix = prefix;
        }

        // Keep public space ids stable for navigation. Private room data belongs to one pairing.
        private LocalViewStateStore paired(String pair) {
            return new LocalViewStateStore(buffer, "paired_room_v1_" + pair + "_");
        }

        public static LocalViewStateStore inMemory() {
            return new LocalViewStateStore((SharedPreferences) null);
        }

        public void flushPendingWritesNow() {
            buffer.flushNow();
        }

        int getPendingWriteCountForTest() {
            return buffer.pendingCount();
        }

        int getDiskApplyCountForTest() {
            return buffer.diskApplyCount.get();
        }

        public void saveViewState(LocalViewState state) {
            if (state == null) return;
            JSONObject prev = extra(state.spaceId);
            save(state, state.replyRefMessageId.equals(prev.optString("replyRefMessageId"))
                    && state.replyRefVersionId.equals(prev.optString("replyRefVersionId"))
                    ? prev.optString("replyThreadId") : "", prev.optBoolean("showAll"),
                    prev.optString("anchorId"), prev.optInt("anchorDelta"), prev.optJSONObject("room"));
        }

        private JSONObject extra(String spaceId) {
            String clean = safe(spaceId);
            if (clean.isEmpty()) return new JSONObject();
            return buffer.getExtraJson(statePrefix + clean);
        }

        private void save(LocalViewState state, String replyThreadId, boolean showAll,
                          String anchorId, int anchorDelta, JSONObject room) {
            if (state == null || state.spaceId.isEmpty()) return;
            try {
                JSONObject obj = new JSONObject();
                obj.put("spaceId", state.spaceId);
                if (room != null) obj.put("room", room);
                obj.put("replyThreadId", replyThreadId);
                obj.put("showAll", showAll);
                obj.put("anchorId", anchorId);
                obj.put("anchorDelta", anchorDelta);
                obj.put("scrollOffsetPx", Math.max(0, state.scrollOffsetPx));
                obj.put("draftText", state.draftText);
                obj.put("replyRefMessageId", state.replyRefMessageId);
                obj.put("replyRefVersionId", state.replyRefVersionId);
                JSONArray threads = new JSONArray();
                for (String tid : state.expandedThreadIds) {
                    String clean = safe(tid);
                    if (!clean.isEmpty()) threads.put(clean);
                }
                obj.put("expandedThreadIds", threads);
                buffer.putJson(statePrefix + state.spaceId, obj, false);
            } catch (Exception ignored) {
            }
        }

        public HarnessV2Contracts.LocalViewState loadViewState(String spaceId) {
            String cleanId = safe(spaceId);
            if (cleanId.isEmpty()) {
                return emptyViewState("");
            }
            JSONObject obj = buffer.getExtraJson(statePrefix + cleanId);
            if (obj == null || obj.length() == 0) {
                return emptyViewState(cleanId);
            }
            try {
                List<String> expanded = new ArrayList<>();
                JSONArray arr = obj.optJSONArray("expandedThreadIds");
                if (arr != null) {
                    for (int i = 0; i < arr.length(); i++) {
                        String tid = safe(arr.optString(i, ""));
                        if (!tid.isEmpty() && !expanded.contains(tid)) {
                            expanded.add(tid);
                        }
                    }
                }
                return new HarnessV2Contracts.LocalViewState(
                        cleanId,
                        obj.optInt("scrollOffsetPx", 0),
                        obj.optString("draftText", ""),
                        obj.optString("replyRefMessageId", ""),
                        obj.optString("replyRefVersionId", ""),
                        expanded
                );
            } catch (Exception ignored) {
                return emptyViewState(cleanId);
            }
        }

        public void clearDraftAndReplyRef(String spaceId) {
            HarnessV2Contracts.LocalViewState prev = loadViewState(spaceId);
            if (prev.spaceId.isEmpty()) return;
            saveViewState(new HarnessV2Contracts.LocalViewState(
                    prev.spaceId,
                    prev.scrollOffsetPx,
                    "",
                    "",
                    "",
                    prev.expandedThreadIds
            ));
        }

        public void saveLastActiveSpaceId(String spaceId) {
            String cleanId = safe(spaceId);
            if (cleanId.isEmpty()) return;
            buffer.putString(KEY_LAST_ACTIVE_SPACE, cleanId, false);
        }

        public String loadLastActiveSpaceId() {
            return safe(buffer.getString(KEY_LAST_ACTIVE_SPACE, ""));
        }

        public void recordRecentSpaceId(String spaceId, int maxEntries) {
            String cleanId = safe(spaceId);
            if (cleanId.isEmpty()) return;
            int limit = Math.max(1, maxEntries);
            List<String> list = new ArrayList<>(loadRecentSpaceIds());
            list.remove(cleanId);
            list.add(0, cleanId);
            if (list.size() > limit) {
                list = new ArrayList<>(list.subList(0, limit));
            }
            JSONArray arr = new JSONArray();
            for (String id : list) {
                arr.put(id);
            }
            buffer.putString(KEY_RECENT_SPACES, arr.toString(), false);
        }

        public List<String> loadRecentSpaceIds() {
            String raw = buffer.getString(KEY_RECENT_SPACES, "");
            if (raw.isEmpty()) return Collections.emptyList();
            List<String> out = new ArrayList<>();
            try {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length(); i++) {
                    String id = safe(arr.optString(i, ""));
                    if (!id.isEmpty() && !out.contains(id)) {
                        out.add(id);
                    }
                }
            } catch (Exception ignored) {
            }
            return Collections.unmodifiableList(out);
        }

        private static HarnessV2Contracts.LocalViewState emptyViewState(String spaceId) {
            return new HarnessV2Contracts.LocalViewState(
                    spaceId, 0, "", "", "", Collections.emptyList()
            );
        }
    }

    /** 宿主界面（MainActivity）接入统一主画布的回调契约。 */
    public interface ShellHostCallbacks {
        void onSelectSpace(
                HarnessV2Contracts.UnifiedSessionItem item,
                HarnessV2Contracts.LocalViewState restoredState
        );

        void onOpenDrawerRequested();

        void onCloseDrawerRequested();

        void onSendMessageWithVersionLock(
                String spaceId,
                String text,
                String refMessageId,
                String refVersionId,
                String threadId
        );

        void onRequestOfflineCatchup(String spaceId, String sinceMessageId);

        void onRespondInlineApproval(
                String spaceId,
                String approvalId,
                HarnessV2Contracts.ApprovalDecision decision
        );

        void onJumpToCrossSessionToast(String targetSpaceId);

        default void onExpandedThreadsChanged(String spaceId, Set<String> expandedThreadIds) {}

        default void onUiModelChanged(ShellUiModel model) {}

        default void onNewLocalChatRequested() {}
        default void onUtilityActionSelected(UnifiedSessionDrawerController.UtilityAction action) {}
        default void onBackgroundStopRequested() {}
        default void onContextualAction(String spaceId, ContextualActionCard card, boolean primary) {}
        default void onOpenAttachment(String spaceId, DualSpeedMessage message, RemoteCodexChat.Attachment file) {}
        default void onOriginalRequested(String spaceId, CatchupBullet target) {}
        default void onOpenMemberSession(String spaceId, String actor, String sessionId) {}
    }

    private final LocalViewStateStore baseStore;
    private LocalViewStateStore viewStateStore;
    private JSONObject roomState;
    private final ShellHostCallbacks callbacks;

    private HarnessV2Contracts.UnifiedSessionItem activeSession;
    private boolean drawerOpen;
    private boolean bgActivityRunning;
    private String bgActivityStatusText = "";
    private boolean transientToastVisible;
    private String transientToastSpaceId = "";
    private String transientToastLabel = "";

    private int currentScrollOffsetPx;
    private String currentDraftText = "";
    private String currentRefMessageId = "";
    private String currentRefVersionId = "";
    private String replyThreadId = "";
    private boolean showAll;
    private String anchorId = "";
    private int anchorDelta;
    private ShellCanvas canvas;
    private final Map<String, DualSpeedGroupTimelineView.ApprovalLedger> approvals = new HashMap<>();
    private final Set<String> expandedThreadIds = new LinkedHashSet<>();

    private Handler mainHandler;
    private final Runnable dismissToastRunnable = this::dismissTransientCrossSessionToast;

    public UnifiedHarnessShellController(LocalViewStateStore viewStateStore, ShellHostCallbacks callbacks) {
        this.baseStore = viewStateStore != null ? viewStateStore : LocalViewStateStore.inMemory();
        this.viewStateStore = baseStore;
        this.callbacks = callbacks;
    }

    public LocalViewStateStore getViewStateStore() {
        return viewStateStore;
    }

    public HarnessV2Contracts.UnifiedSessionItem getActiveSession() {
        return activeSession;
    }

    public boolean isDrawerOpen() {
        return drawerOpen;
    }

    public Set<String> getExpandedThreadIds() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(expandedThreadIds));
    }

    public ShellUiModel getCurrentUiModel() {
        StatusDotTone tone = StatusDotTone.fromSession(activeSession);
        return new ShellUiModel(
                activeSession,
                tone,
                tone.defaultLabel,
                bgActivityRunning,
                bgActivityStatusText,
                transientToastVisible,
                transientToastSpaceId,
                transientToastLabel,
                drawerOpen,
                expandedThreadIds.size()
        );
    }

    /**
     * 切换当前活跃会话：
     * 1) 自动持久化旧会话本地视图状态；
     * 2) 更新活跃会话、lastActiveSpaceId 与最近访问历史；
     * 3) 恢复目标会话本地滚动位、草稿、引用锁定与展开讨论串集合；
     * 4) 自动收起侧栏并通知宿主刷新画布。
     */
    public HarnessV2Contracts.LocalViewState selectSpace(HarnessV2Contracts.UnifiedSessionItem item) {
        return selectSpace(item, baseStore);
    }

    LocalViewState selectPairedRoom(UnifiedSessionItem item, ExoHostProfileStore.HostProfile host) {
        String key = host == null ? "unbound" : RemoteTurnStore.pairKey(host);
        return selectSpace(item, baseStore.paired(key));
    }

    /** 歧义选群聊时将用户原话预填入目标群聊草稿，不覆盖已有未发草稿。 */
    void seedPairedRoomDraftIfEmpty(String roomSpaceId, ExoHostProfileStore.HostProfile host, String draftText) {
        String cleanSpace = safe(roomSpaceId);
        String cleanDraft = draftText == null ? "" : draftText.trim();
        if (cleanSpace.isEmpty() || cleanDraft.isEmpty()) return;
        String key = host == null ? "unbound" : RemoteTurnStore.pairKey(host);
        LocalViewStateStore pairedStore = baseStore.paired(key);
        LocalViewState existing = pairedStore.loadViewState(cleanSpace);
        if (!existing.draftText.trim().isEmpty()) return;
        pairedStore.saveViewState(new LocalViewState(
                cleanSpace,
                existing.scrollOffsetPx,
                cleanDraft,
                existing.replyRefMessageId,
                existing.replyRefVersionId,
                existing.expandedThreadIds
        ));
        pairedStore.flushPendingWritesNow();
    }

    /** 页面退后台或切空间前立即将防抖队列合并刷盘。 */
    public void flushLocalViewState() {
        persistCurrentViewState();
        viewStateStore.flushPendingWritesNow();
    }

    private LocalViewState selectSpace(UnifiedSessionItem item, LocalViewStateStore nextStore) {
        if (item == null || item.id.isEmpty()) {
            return activeSession != null
                    ? viewStateStore.loadViewState(activeSession.id)
                    : new HarnessV2Contracts.LocalViewState("", 0, "", "", "", Collections.emptyList());
        }
        persistCurrentViewState();
        viewStateStore.flushPendingWritesNow();

        this.viewStateStore = nextStore;
        this.activeSession = item;
        viewStateStore.saveLastActiveSpaceId(item.id);
        viewStateStore.recordRecentSpaceId(item.id, DEFAULT_RECENT_HISTORY_LIMIT);
        viewStateStore.flushPendingWritesNow();

        HarnessV2Contracts.LocalViewState restored = viewStateStore.loadViewState(item.id);
        this.currentScrollOffsetPx = restored.scrollOffsetPx;
        this.currentDraftText = restored.draftText;
        this.currentRefMessageId = restored.replyRefMessageId;
        this.currentRefVersionId = restored.replyRefVersionId;
        JSONObject extra = viewStateStore.extra(item.id);
        roomState = extra.optJSONObject("room");
        replyThreadId = extra.optString("replyThreadId");
        showAll = extra.optBoolean("showAll");
        anchorId = extra.optString("anchorId");
        anchorDelta = extra.optInt("anchorDelta");
        this.expandedThreadIds.clear();
        this.expandedThreadIds.addAll(restored.expandedThreadIds);

        if (this.drawerOpen) {
            this.drawerOpen = false;
            if (callbacks != null) {
                callbacks.onCloseDrawerRequested();
            }
        }
        if (transientToastVisible && item.id.equals(transientToastSpaceId)) {
            clearToastStateInternal();
        }
        if (canvas != null) canvas.bindSession();
        if (callbacks != null) {
            callbacks.onSelectSpace(item, restored);
        }
        emitUiModelChanged();
        return restored;
    }

    /** 冷启动/恢复页面时优先还原上次停留的会话，找不到再回落至列表首条，避免空白首页。 */
    public HarnessV2Contracts.UnifiedSessionItem restoreLastSession(
            List<HarnessV2Contracts.UnifiedSessionItem> availableSessions
    ) {
        if (availableSessions == null || availableSessions.isEmpty()) {
            return activeSession;
        }
        String lastId = viewStateStore.loadLastActiveSpaceId();
        HarnessV2Contracts.UnifiedSessionItem matched = null;
        if (!lastId.isEmpty()) {
            for (HarnessV2Contracts.UnifiedSessionItem candidate : availableSessions) {
                if (candidate != null && lastId.equals(candidate.id)) {
                    matched = candidate;
                    break;
                }
            }
        }
        if (matched == null) {
            for (HarnessV2Contracts.UnifiedSessionItem candidate : availableSessions) {
                if (candidate != null && !candidate.id.isEmpty()) {
                    matched = candidate;
                    break;
                }
            }
        }
        if (matched != null) {
            selectSpace(matched);
        }
        return activeSession;
    }

    public void setDrawerOpen(boolean open) {
        if (this.drawerOpen == open) return;
        this.drawerOpen = open;
        if (callbacks != null) {
            if (open) {
                callbacks.onOpenDrawerRequested();
            } else {
                callbacks.onCloseDrawerRequested();
            }
        }
        emitUiModelChanged();
    }

    JSONObject roomSnapshot(UnifiedSessionItem owner) {
        return owner == activeSession ? viewStateStore.extra(owner.id) : new JSONObject();
    }

    // A stale close callback must not update a newer room (even if its display id is identical).
    void rememberRoom(UnifiedSessionItem owner, int y, String anchor, int delta,
                      String body, String ref, String version, String thread, JSONObject room) {
        if (owner != activeSession) return;
        currentScrollOffsetPx = Math.max(0, y);
        anchorId = anchor;
        anchorDelta = delta;
        currentDraftText = body;
        currentRefMessageId = ref;
        currentRefVersionId = version;
        replyThreadId = thread;
        roomState = room;
        persistCurrentViewState();
    }

    public void updateCurrentLocalDraftAndScroll(
            int scrollOffsetPx,
            String draftText,
            String refMessageId,
            String refVersionId
    ) {
        if (scrollOffsetPx != currentScrollOffsetPx) anchorId = "";
        if (!currentRefMessageId.equals(safe(refMessageId)) || !currentRefVersionId.equals(safe(refVersionId))) {
            replyThreadId = "";
        }
        this.currentScrollOffsetPx = Math.max(0, scrollOffsetPx);
        this.currentDraftText = draftText == null ? "" : draftText;
        this.currentRefMessageId = safe(refMessageId);
        this.currentRefVersionId = safe(refVersionId);
        persistCurrentViewState();
        if (canvas != null) {
            canvas.setDraft(currentDraftText);
            canvas.refreshReply();
        }
    }

    public void setThreadExpanded(String threadId, boolean expanded) {
        String cleanId = safe(threadId);
        if (cleanId.isEmpty()) return;
        boolean changed = expanded ? expandedThreadIds.add(cleanId) : expandedThreadIds.remove(cleanId);
        if (!changed) return;
        persistCurrentViewState();
        if (callbacks != null && activeSession != null) {
            callbacks.onExpandedThreadsChanged(activeSession.id, getExpandedThreadIds());
        }
        emitUiModelChanged();
    }

    public void startReply(String threadId, String messageId, String versionId) {
        if (activeSession == null || (safe(messageId).isEmpty() && safe(versionId).isEmpty())) return;
        replyThreadId = safe(threadId);
        currentRefMessageId = safe(messageId);
        currentRefVersionId = safe(versionId);
        persistCurrentViewState();
        if (canvas != null) canvas.refreshReply();
    }

    public void cancelReply() {
        replyThreadId = currentRefMessageId = currentRefVersionId = "";
        persistCurrentViewState();
        if (canvas != null) canvas.refreshReply();
    }

    public String getReplyThreadId() { return replyThreadId; }
    public boolean isShowingAll() { return showAll; }

    public void showAllMessages(boolean value) {
        showAll = value;
        persistCurrentViewState();
        emitUiModelChanged();
    }

    public void dispatchSendMessage(String text, String threadId) {
        if (callbacks == null || activeSession == null || activeSession.id.isEmpty()) return;
        String cleanText = text == null ? "" : text.trim();
        if (cleanText.isEmpty()) return;
        String destination = activeSession.id;
        String refMsg = currentRefMessageId, refVer = currentRefVersionId, before = currentDraftText;
        String thread = replyThreadId.isEmpty() ? safe(threadId) : replyThreadId;
        callbacks.onSendMessageWithVersionLock(destination, cleanText, refMsg, refVer, thread);
        // The host may navigate or deliver a new edit synchronously. Never erase a different draft.
        if (!destination.equals(activeSession.id)) {
            LocalViewState prev = viewStateStore.loadViewState(destination);
            if (before.equals(prev.draftText) && refMsg.equals(prev.replyRefMessageId)
                    && refVer.equals(prev.replyRefVersionId)) viewStateStore.clearDraftAndReplyRef(destination);
        } else if (before.equals(currentDraftText) && refMsg.equals(currentRefMessageId)
                && refVer.equals(currentRefVersionId)) {
            currentDraftText = "";
            cancelReply();
            if (canvas != null) canvas.setDraft("");
        }
    }

    public void dispatchRequestCatchup(String sinceMessageId) {
        if (activeSession == null || activeSession.id.isEmpty()) return;
        if (callbacks != null) {
            callbacks.onRequestOfflineCatchup(activeSession.id, safe(sinceMessageId));
        }
    }

    public void dispatchInlineApproval(String approvalId, HarnessV2Contracts.ApprovalDecision decision) {
        if (activeSession == null || activeSession.id.isEmpty()) return;
        if (safe(approvalId).isEmpty() || decision == null) return;
        if (callbacks != null) {
            callbacks.onRespondInlineApproval(activeSession.id, safe(approvalId), decision);
        }
    }

    /**
     * 处理返回手势 / 返回键：
     * 1) 若统一侧栏已展开 -> 收起侧栏（消费返回键）；
     * 2) 若当前主画布存在已展开的讨论串 -> 原地折叠全部讨论串（消费返回键）；
     * 3) 以上皆无 -> 不关闭也不清空当前活跃会话（绝不踢回空白首页），返回 false 交由系统处理。
     */
    public boolean handleBackPress() {
        return resolveBackPress() != BackResolution.KEEP_ACTIVE_SESSION_PASS_TO_SYSTEM;
    }

    public BackResolution resolveBackPress() {
        if (drawerOpen) {
            drawerOpen = false;
            if (callbacks != null) {
                callbacks.onCloseDrawerRequested();
            }
            emitUiModelChanged();
            return BackResolution.CLOSED_DRAWER;
        }
        if (canvas != null && canvas.closeDetails()) return BackResolution.CLOSED_DETAILS;
        if (showAll || !expandedThreadIds.isEmpty()) {
            showAll = false;
            expandedThreadIds.clear();
            persistCurrentViewState();
            if (callbacks != null && activeSession != null) {
                callbacks.onExpandedThreadsChanged(activeSession.id, Collections.emptySet());
            }
            emitUiModelChanged();
            return BackResolution.COLLAPSED_EXPANDED_THREADS;
        }
        // 不变量：此处严禁清空 activeSession，也严禁抹掉 lastActiveSpaceId
        persistCurrentViewState();
        viewStateStore.flushPendingWritesNow();
        return BackResolution.KEEP_ACTIVE_SESSION_PASS_TO_SYSTEM;
    }

    /**
     * 弹出跨会话 2 秒轻提示条（其他会话完成或需要确认时出现，点一下直接切过去）。
     */
    public void showTransientCrossSessionToast(String spaceId, String label) {
        showTransientCrossSessionToast(spaceId, label, CROSS_SESSION_TOAST_DURATION_MS);
    }

    public void showTransientCrossSessionToast(String spaceId, String label, long durationMs) {
        String cleanSpace = safe(spaceId);
        String cleanLabel = safe(label);
        if (activeSession != null && activeSession.id.equals(cleanSpace)) return;
        if (transientToastVisible && cleanSpace.equals(transientToastSpaceId) && cleanLabel.equals(transientToastLabel)) return;
        if (cleanSpace.isEmpty() || cleanLabel.isEmpty()) {
            dismissTransientCrossSessionToast();
            return;
        }
        this.transientToastVisible = true;
        this.transientToastSpaceId = cleanSpace;
        this.transientToastLabel = cleanLabel;
        emitUiModelChanged();

        scheduleAutoDismissToast(Math.max(400L, durationMs));
    }

    public void dismissTransientCrossSessionToast() {
        if (!transientToastVisible) return;
        clearToastStateInternal();
        emitUiModelChanged();
    }

    public void clickTransientCrossSessionToast() {
        if (!transientToastVisible || transientToastSpaceId.isEmpty()) return;
        String target = transientToastSpaceId;
        clearToastStateInternal();
        emitUiModelChanged();
        if (callbacks != null) {
            callbacks.onJumpToCrossSessionToast(target);
        }
    }

    /**
     * 更新副屏活态按需细进度条：仅在副屏真实执行任务时显示，空闲或离线时完全收起零占位。
     */
    public void updateBgActivityPill(boolean active, String statusText) {
        String cleanStatus = active ? safe(statusText) : "";
        boolean changed = (this.bgActivityRunning != active)
                || !cleanStatus.equals(this.bgActivityStatusText);
        this.bgActivityRunning = active;
        this.bgActivityStatusText = cleanStatus;
        if (changed) {
            emitUiModelChanged();
        }
    }

    /** Embeddable components retained for callers that provide their own layout. */
    public LinearLayout buildMinimalTopBarSkeleton(Context ctx, ThemeManager theme) {
        ThemeManager t = theme != null ? theme : ThemeManager.load(ctx);
        ShellUiModel model = getCurrentUiModel();
        Paint rule = new Paint();
        rule.setColor(ink(t.border));
        LinearLayout bar = new LinearLayout(ctx) {
            @Override protected void dispatchDraw(Canvas canvas) {
                super.dispatchDraw(canvas);
                canvas.drawRect(0, getHeight() - 1, getWidth(), getHeight(), rule);
            }
        };
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setLayoutParams(new LinearLayout.LayoutParams(MATCH, dp(ctx, TOP_BAR_HEIGHT_DP)));
        bar.setBackgroundColor(ink(t.bg));
        bar.addView(iconButton(ctx, MonoIcons.Icon.MENU, "打开会话侧栏", t.textPrimary, v -> setDrawerOpen(!drawerOpen)));
        TextView title = single(label(ctx, model.activeTitle(), 17, t.textPrimary, t));
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setContentDescription(model.activeTitle() + "，" + model.statusLabel + "，查看会话详情");
        clickable(title, v -> {
            if (canvas != null) canvas.toggleDetails(false);
            else setDrawerOpen(true);
        });
        bar.addView(title, weight());
        bar.addView(statusDot(ctx, model.statusDotTone, t));
        bar.addView(iconButton(ctx, MonoIcons.Icon.NEW_CHAT, "新建本地对话", t.accentTextHex(), v -> {
            if (callbacks != null) callbacks.onNewLocalChatRequested();
        }));
        return bar;
    }

    public LinearLayout buildBgActivityStripSkeleton(Context ctx, ThemeManager theme) {
        ThemeManager t = theme != null ? theme : ThemeManager.load(ctx);
        LinearLayout strip = column(ctx);
        strip.setVisibility(bgActivityRunning ? View.VISIBLE : View.GONE);
        strip.setBackgroundColor(ink(t.accentSoftHex()));
        LinearLayout line = row(ctx);
        TextView status = single(label(ctx, bgActivityStatusText.isEmpty() ? "副屏运行中" : bgActivityStatusText,
                13, t.accentTextHex(), t));
        status.setPaddingRelative(dp(ctx, 14), 0, dp(ctx, 4), 0);
        status.setCompoundDrawablesRelative(MonoIcons.createBounds(ctx, MonoIcons.Icon.MONITOR, 17, ink(t.accentTextHex())), null, null, null);
        status.setCompoundDrawablePadding(dp(ctx, 8));
        clickable(status, v -> { if (canvas != null && bgActivityRunning) canvas.toggleDetails(true); });
        line.addView(status, weight());
        TextView stop = label(ctx, "急停", 14, t.redTextHex(), t);
        stop.setContentDescription("立即停止副屏任务");
        stop.setPaddingRelative(dp(ctx, 14), 0, dp(ctx, 14), 0);
        clickable(stop, v -> {
            if (bgActivityRunning && callbacks != null && v.isEnabled()) {
                v.setEnabled(false);
                stop.setText("停止中");
                callbacks.onBackgroundStopRequested();
            }
        });
        line.addView(stop, WRAP, WRAP);
        strip.addView(line);
        ProgressBar indicator = new ProgressBar(ctx, null, android.R.attr.progressBarStyleHorizontal);
        indicator.setIndeterminate(true);
        indicator.setIndeterminateTintList(ColorStateList.valueOf(ink(t.accent)));
        indicator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        strip.addView(indicator, MATCH, dp(ctx, 3));
        return strip;
    }

    public LinearLayout buildTransientToastSkeleton(Context ctx, ThemeManager theme) {
        ThemeManager t = theme != null ? theme : ThemeManager.load(ctx);
        LinearLayout pill = row(ctx);
        pill.setElevation(dp(ctx, 5));
        pill.setBackground(rounded(ctx, t.surface, 22));
        pill.setPaddingRelative(dp(ctx, 14), 0, dp(ctx, 12), 0);
        pill.setVisibility(transientToastVisible ? View.VISIBLE : View.GONE);
        pill.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        pill.addView(icon(ctx, MonoIcons.Icon.BELL, 18, t.accentTextHex()));
        TextView body = single(label(ctx, transientToastLabel, 14, t.textPrimary, t));
        body.setPaddingRelative(dp(ctx, 9), 0, dp(ctx, 6), 0);
        pill.addView(body, weight());
        pill.addView(icon(ctx, MonoIcons.Icon.CHEVRON_RIGHT, 16, t.textSecondary));
        String target = transientToastSpaceId;
        clickable(pill, v -> { if (target.equals(transientToastSpaceId)) clickTransientCrossSessionToast(); });
        return pill;
    }

    /** Supply a host container with system/IME insets already applied. Call on the main thread. */
    public ShellCanvas buildCanvas(Context ctx, ThemeManager theme) {
        if (canvas != null) canvas.dispose();
        canvas = new ShellCanvas(ctx, theme == null ? ThemeManager.load(ctx) : theme);
        canvas.bindSession();
        return canvas;
    }

    public void release() {
        persistCurrentViewState();
        viewStateStore.flushPendingWritesNow();
        clearToastStateInternal();
        if (canvas != null) canvas.dispose();
        canvas = null;
    }

    public final class ShellCanvas extends FrameLayout implements DualSpeedGroupTimelineView.TimelineCallbacks,
            UnifiedSessionDrawerController.DrawerCallbacks {
        private final UnifiedSessionDrawerController drawerController = new UnifiedSessionDrawerController();
        private final LinearLayout screen, header, details, drawer, reference, compose, cards;
        private final ScrollView scroll;
        private final DualSpeedGroupTimelineView timeline;
        private final View scrim;
        private final EditText draft;
        private final ImageView send;
        private final TextView latest;
        private final Runnable savePosition = UnifiedHarnessShellController.this::persistCurrentViewState;

        private ThemeManager palette;
        private UnifiedSessionDrawerController.FilterTab filter = UnifiedSessionDrawerController.FilterTab.ALL;
        private CrossHostDrawerFilter crossHostFilter = CrossHostDrawerFilter.ALL;
        private List<UnifiedSessionItem> spaces = Collections.emptyList();
        private List<DualSpeedMessage> messages = Collections.emptyList();
        private Map<String, ContextualActionCard> actions = Collections.emptyMap();
        private List<InlineApprovalRequest> requests = Collections.emptyList();
        private Map<String, DualSpeedGroupTimelineView.MessageReceipts> receiptLines = Collections.emptyMap();
        private CatchupBrief brief;
        private ShellUiModel rendered;
        private Set<String> expanded = Collections.emptySet();
        private View floating;
        private boolean all, editing, touching, firstFrame = true, showBackground;
        private int layoutRevision;
        private final Context ctx;

        private ShellCanvas(Context c, ThemeManager t) {
            super(c);
            ctx = c;
            palette = t;
            setLayoutParams(new ViewGroup.LayoutParams(MATCH, MATCH));
            screen = column(c);
            addView(screen, MATCH, MATCH);
            header = column(c);
            details = column(c);
            screen.addView(header);
            screen.addView(details);
            FrameLayout conversation = new FrameLayout(c);
            screen.addView(conversation, new LinearLayout.LayoutParams(MATCH, 0, 1f));
            scroll = new ScrollView(c) {
                @Override public boolean dispatchTouchEvent(android.view.MotionEvent event) {
                    int action = event.getActionMasked();
                    if (action == android.view.MotionEvent.ACTION_DOWN) touching = true;
                    if (action == android.view.MotionEvent.ACTION_UP || action == android.view.MotionEvent.ACTION_CANCEL) touching = false;
                    return super.dispatchTouchEvent(event);
                }
            };
            scroll.setDescendantFocusability(FOCUS_AFTER_DESCENDANTS);
            scroll.setVerticalScrollBarEnabled(false);
            LinearLayout history = column(c);
            scroll.addView(history, MATCH, WRAP);
            timeline = new DualSpeedGroupTimelineView(c);
            history.addView(timeline);
            scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
                timeline.clearLocationIfOutside(y, v.getHeight());
                rememberPosition(y);
            });
            cards = column(c);
            history.addView(cards);
            conversation.addView(scroll, MATCH, MATCH);
            latest = label(c, "查看新消息", 13, t.accentTextHex(), t);
            latest.setGravity(Gravity.CENTER);
            latest.setElevation(dp(c, 3));
            latest.setVisibility(GONE);
            latest.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
            latest.setPadding(dp(c, 16), 0, dp(c, 16), 0);
            clickable(latest, v -> { scroll.scrollTo(0, history.getHeight()); latest.setVisibility(GONE); });
            FrameLayout.LayoutParams jump = new FrameLayout.LayoutParams(WRAP, WRAP, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            jump.bottomMargin = dp(c, 8);
            conversation.addView(latest, jump);

            reference = column(c);
            reference.setPaddingRelative(dp(c, 12), 0, dp(c, 12), dp(c, 4));
            screen.addView(reference);
            compose = row(c);
            compose.setPaddingRelative(dp(c, 12), dp(c, 5), dp(c, 10), dp(c, 8));
            draft = new EditText(c);
            draft.setMinLines(1);
            draft.setMaxLines(4);
            draft.setSingleLine(false);
            draft.setInputType(android.text.InputType.TYPE_CLASS_TEXT | android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE);
            draft.setHint("说点什么");
            draft.setMinimumHeight(dp(c, 48));
            draft.setPadding(dp(c, 14), dp(c, 10), dp(c, 14), dp(c, 10));
            draft.setSaveEnabled(false);
            draft.addTextChangedListener(new TextWatcher() {
                public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
                public void onTextChanged(CharSequence s, int start, int before, int count) {}
                public void afterTextChanged(Editable text) {
                    if (editing || activeSession == null) return;
                    currentDraftText = text.toString();
                    persistCurrentViewState();
                    updateSend();
                }
            });
            compose.addView(draft, weight());
            compose.addView(new View(c), dp(c, 8), 1);
            send = iconButton(c, MonoIcons.Icon.SEND_UP, "发送", t.primaryBtnFg,
                    v -> dispatchSendMessage(draft.getText().toString(), replyThreadId));
            compose.addView(send);
            screen.addView(compose);

            scrim = new View(c);
            scrim.setBackgroundColor(0x61000000);
            scrim.setContentDescription("关闭侧栏");
            scrim.setOnClickListener(v -> setDrawerOpen(false));
            addView(scrim, MATCH, MATCH);
            drawer = column(c);
            drawer.setElevation(dp(c, 8));
            drawer.setClickable(true);
            addView(drawer, new FrameLayout.LayoutParams(dp(c, 340), MATCH, Gravity.START));
            setThemeColors();
        }

        private void updateSend() {
            send.setEnabled(callbacks != null && activeSession != null && !currentDraftText.trim().isEmpty());
            send.setAlpha(send.isEnabled() ? 1f : .45f);
        }

        private void setDraft(String value) {
            editing = true;
            if (!draft.getText().toString().equals(value)) {
                draft.setText(value);
                draft.setSelection(value.length());
            }
            editing = false;
            draft.setEnabled(activeSession != null);
            updateSend();
        }

        private void setThemeColors() {
            setBackgroundColor(ink(palette.bg));
            draft.setTextColor(ink(palette.textPrimary));
            draft.setHintTextColor(ink(palette.textSecondary));
            draft.setTextSize(TypedValue.COMPLEX_UNIT_SP, 16 * palette.fontScale);
            draft.setBackground(rounded(ctx, palette.inputBg, 20));
            send.setImageDrawable(MonoIcons.create(ctx, MonoIcons.Icon.SEND_UP, 22, ink(palette.primaryBtnFg)));
            send.setBackground(rounded(ctx, palette.primaryBtnBg, 24));
            latest.setBackground(rounded(ctx, palette.accentSoftHex(), 24));
            latest.setTextColor(ink(palette.accentTextHex()));
            details.setBackgroundColor(ink(palette.surface));
        }

        @Override protected void onSizeChanged(int width, int height, int oldW, int oldH) {
            super.onSizeChanged(width, height, oldW, oldH);
            float density = getResources().getDisplayMetrics().density;
            float fontScale = getResources().getConfiguration().fontScale;
            ScreenLayoutSpec layout = ScreenLayoutSpec.computeFromMetrics(width, height, density, fontScale,
                    draft.getPaint().measureText("汉") * 14f / 16f, ScreenLayoutSpec.PREF_SINGLE);
            int inset = layout.chatMaxWidthDp == 0 ? 0 : Math.max(0, (width - dp(ctx, layout.chatMaxWidthDp)) / 2);
            screen.setPadding(inset, 0, inset, 0);
            ViewGroup.LayoutParams params = drawer.getLayoutParams();
            params.width = Math.max(1, Math.min(dp(ctx, 360), width - dp(ctx, 36)));
            drawer.setLayoutParams(params);
            draft.setMaxLines(height < dp(ctx, 350) ? 2 : 4);
        }

        public void applyTheme(ThemeManager t) {
            palette = t == null ? ThemeManager.load(ctx) : t;
            setThemeColors();
            rendered = null;
            reference.setTag(null);
            closeDetails();
            refresh();
            refreshReply();
            refreshCards();
            renderMessages(false);
        }

        /** Refresh presence without treating the update as a new selection. */
        public void setSessions(List<UnifiedSessionItem> items) {
            spaces = items == null ? Collections.emptyList() : new ArrayList<>(items);
            if (activeSession == null) {
                restoreLastSession(spaces);
            } else {
                for (UnifiedSessionItem item : spaces) {
                    if (item != null && item.id.equals(activeSession.id)) { activeSession = item; break; }
                }
            }
            refresh();
            if (drawerOpen) renderDrawer();
        }

        private void bindSession() {
            layoutRevision++;
            removeCallbacks(savePosition);
            firstFrame = true;
            messages = Collections.emptyList();
            actions = Collections.emptyMap();
            requests = Collections.emptyList();
            receiptLines = Collections.emptyMap();
            brief = null;
            latest.setVisibility(GONE);
            closeDetails();
            cards.removeAllViews();
            timeline.renderTimeline(messages, getExpandedThreadIds(), showAll, palette, this);
            setDraft(currentDraftText);
            refreshReply();
            rendered = null;
            refresh();
        }

        private boolean current(String id) {
            return canvas == this && activeSession != null && activeSession.id.equals(id);
        }

        private void dispose() {
            layoutRevision++;
            removeCallbacks(savePosition);
            if (floating != null) floating.animate().cancel();
        }

        @Override protected void onDetachedFromWindow() {
            if (canvas == this) {
                persistCurrentViewState();
                viewStateStore.flushPendingWritesNow();
                dispose();
            }
            super.onDetachedFromWindow();
        }

        private void refresh() {
            ShellUiModel next = getCurrentUiModel();
            if (rendered == null || !next.activeTitle().equals(rendered.activeTitle())
                    || next.statusDotTone != rendered.statusDotTone || next.bgActivityRunning != rendered.bgActivityRunning
                    || !next.bgActivityStatusText.equals(rendered.bgActivityStatusText)) {
                header.removeAllViews();
                header.addView(buildMinimalTopBarSkeleton(ctx, palette));
                header.addView(buildBgActivityStripSkeleton(ctx, palette));
                if (showBackground) { closeDetails(); if (bgActivityRunning) toggleDetails(true); }
            }
            if (rendered == null || next.drawerOpen != rendered.drawerOpen) {
                drawer.setVisibility(drawerOpen ? VISIBLE : GONE);
                scrim.setVisibility(drawerOpen ? VISIBLE : GONE);
                screen.setImportantForAccessibility(drawerOpen ? IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                        : IMPORTANT_FOR_ACCESSIBILITY_AUTO);
                if (drawerOpen) renderDrawer();
            }
            if (rendered == null || !next.transientToastSpaceId.equals(rendered.transientToastSpaceId)
                    || !next.transientToastLabel.equals(rendered.transientToastLabel)) refreshToast();
            boolean change = all != showAll || !expanded.equals(expandedThreadIds);
            all = showAll;
            expanded = getExpandedThreadIds();
            rendered = next;
            if (change) renderMessages(false);
        }

        private void refreshToast() {
            if (floating != null) {
                View old = floating;
                old.setEnabled(false);
                old.animate().cancel();
                old.animate().alpha(0f).translationY(-dp(ctx, 10)).setDuration(180)
                        .withEndAction(() -> removeView(old)).start();
                floating = null;
            }
            if (!transientToastVisible) return;
            floating = buildTransientToastSkeleton(ctx, palette);
            FrameLayout.LayoutParams params = new FrameLayout.LayoutParams(MATCH, WRAP, Gravity.TOP);
            params.setMargins(dp(ctx, 18), dp(ctx, TOP_BAR_HEIGHT_DP + 6), dp(ctx, 18), 0);
            addView(floating, params);
            floating.setTranslationY(-dp(ctx, 10));
            floating.setAlpha(0f);
            floating.animate().alpha(1f).translationY(0f).setDuration(180).start();
        }

        private boolean closeDetails() {
            boolean open = details.getChildCount() > 0;
            details.removeAllViews();
            showBackground = false;
            return open;
        }

        private void toggleDetails(boolean background) {
            boolean same = showBackground == background;
            if (closeDetails() && same) return;
            showBackground = background;
            LinearLayout line = row(ctx);
            String text = background ? bgActivityStatusText.isEmpty() ? "副屏运行中" : bgActivityStatusText
                    : activeSession == null ? "请选择会话" : new UnifiedSessionDrawerController.SessionRow(activeSession, "").source
                    + " · " + getCurrentUiModel().statusLabel + (activeSession.subtitle.isEmpty() ? "" : "\n" + activeSession.subtitle);
            TextView info = label(ctx, text, 14, palette.textPrimary, palette);
            info.setPaddingRelative(dp(ctx, 14), dp(ctx, 4), 0, dp(ctx, 4));
            info.setMaxLines(4);
            info.setEllipsize(TextUtils.TruncateAt.END);
            line.addView(info, weight());
            line.addView(iconButton(ctx, MonoIcons.Icon.CLOSE, "收起详情", palette.textSecondary, v -> closeDetails()));
            details.addView(line);
            if (!background && activeSession != null) {
                LinearLayout choices = row(ctx);
                choices.addView(button(ctx, showAll ? "收起讨论" : "按时间看全部", palette.accentTextHex(),
                        palette.accentSoftHex(), palette, v -> { closeDetails(); showAllMessages(!showAll); }), weight());
                choices.addView(button(ctx, "消息速览", palette.textPrimary, palette.inputBg, palette, v -> {
                    closeDetails();
                    dispatchRequestCatchup(anchorId);
                }), weight());
                details.addView(choices);
            }
        }

        private void renderDrawer() {
            List<RecentSpacesStore.SpaceEntry> projected = new ArrayList<>(spaces.size());
            List<String> recents = viewStateStore.loadRecentSpaceIds();
            for (UnifiedSessionItem item : spaces) {
                if (item == null || item.id.isEmpty()) continue;
                RecentSpacesStore.SpaceKind kind = RecentSpacesStore.SpaceKind.fromHarnessKind(item.spaceKind);
                boolean pin = item.spaceKind == SpaceKind.DIRECT_LOCAL && recents.indexOf(item.id) == 0;
                projected.add(RecentSpacesStore.SpaceEntry.builder(item.id, kind)
                        .hostId(item.hostId)
                        .sessionId(item.id)
                        .workspaceDir(item.workspaceDir)
                        .title(item.title)
                        .subtitle(item.subtitle)
                        .pinned(pin)
                        .unreadCount(item.unreadCount)
                        .busy(item.liveState == LiveState.WORKING)
                        .needsAttention(item.needsHuman || item.liveState == LiveState.WAITING)
                        .lastActivityMs(item.lastActiveMs)
                        .build());
            }
            drawer.removeAllViews();
            drawer.setOrientation(LinearLayout.VERTICAL);
            drawer.setBackgroundColor(ink(palette.surface));
            drawer.setPadding(dp(ctx, 12), dp(ctx, 8), dp(ctx, 12), dp(ctx, 8));

            LinearLayout head = row(ctx);
            TextView title = label(ctx, "全部会话", 17f, palette.textPrimary, palette);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setPaddingRelative(dp(ctx, 6), 0, 0, 0);
            head.addView(title, weight());
            head.addView(iconButton(ctx, MonoIcons.Icon.NEW_CHAT, "新对话", palette.accentTextHex(),
                    v -> onNewLocalChatRequested()));
            drawer.addView(head);

            ScrollView scroller = new ScrollView(ctx);
            scroller.setVerticalScrollBarEnabled(false);
            LinearLayout listBody = column(ctx);
            scroller.addView(listBody, MATCH, WRAP);
            drawer.addView(scroller, new LinearLayout.LayoutParams(MATCH, 0, 1f));

            renderCrossHostEmbeddedSection(
                    listBody,
                    projected,
                    crossHostFilter,
                    "",
                    activeSession == null ? "" : activeSession.id,
                    palette,
                    new GlobalSessionDrawerCallbacks() {
                        @Override public void onSelectSpace(RecentSpacesStore.SpaceEntry entry) {
                            if (entry == null) return;
                            for (UnifiedSessionItem candidate : spaces) {
                                if (candidate != null && candidate.id.equals(entry.spaceId)) {
                                    onSessionSelected(candidate);
                                    return;
                                }
                            }
                        }
                        @Override public void onFilterChanged(CrossHostDrawerFilter next) {
                            crossHostFilter = next != null ? next : CrossHostDrawerFilter.ALL;
                        }
                    });
        }

        @Override public void onFilterSelected(UnifiedSessionDrawerController.FilterTab tab) { filter = tab; }
        @Override public void onSessionSelected(UnifiedSessionItem item) {
            if (current(item.id)) setDrawerOpen(false); else selectSpace(item);
        }
        @Override public void onNewLocalChatRequested() {
            setDrawerOpen(false);
            if (callbacks != null) callbacks.onNewLocalChatRequested();
        }
        @Override public void onUtilityActionSelected(UnifiedSessionDrawerController.UtilityAction action) {
            setDrawerOpen(false);
            if (callbacks != null) callbacks.onUtilityActionSelected(action);
        }

        /** Apply a full snapshot only to its intended session. Actions are keyed by source message ID. */
        public boolean setTimeline(String spaceId, List<DualSpeedMessage> items, CatchupBrief catchup,
                                   Map<String, ContextualActionCard> byMessage, List<InlineApprovalRequest> pending) {
            return setTimeline(spaceId, items, catchup, byMessage, pending, null);
        }

        /**
         * Bind an authorized, single-room history response in the same update as the feed.
         * Pass its original messages[] (before DualSpeedMessage.fromJson drops targets).
         * Missing arrays clear prior receipts. No lookups, acknowledgements or sends are triggered.
         */
        public boolean setTimeline(String spaceId, List<DualSpeedMessage> items, CatchupBrief catchup,
                                   Map<String, ContextualActionCard> byMessage, List<InlineApprovalRequest> pending,
                                   JSONArray authorizedRoomMessages) {
            if (!current(spaceId)) return false;
            boolean room = activeSession.spaceKind == SpaceKind.PROJECT_ROOM || activeSession.spaceKind == SpaceKind.GLOBAL_ROOM;
            ArrayList<DualSpeedMessage> accepted = new ArrayList<>();
            if (items != null) for (DualSpeedMessage m : items) {
                if (m == null) continue;
                if (room && (m.spaceKind != activeSession.spaceKind
                        || (!m.roomId.isEmpty() && !m.roomId.equals(spaceId)))) return false;
                accepted.add(m);
            }
            if (catchup != null && !catchup.roomId.isEmpty() && !spaceId.equals(catchup.roomId)) return false;
            boolean incoming = !accepted.isEmpty() && (messages.isEmpty()
                    || !DualSpeedGroupTimelineView.sameMessage(accepted.get(accepted.size() - 1), messages.get(messages.size() - 1)));
            receiptLines = DualSpeedGroupTimelineView.receiptIndex(spaceId, activeSession.spaceKind,
                    accepted, authorizedRoomMessages);
            messages = accepted;
            brief = catchup;
            actions = byMessage == null ? Collections.emptyMap() : new HashMap<>(byMessage);
            List<InlineApprovalRequest> next = pending == null ? Collections.emptyList() : new ArrayList<>(pending);
            if (!next.equals(requests)) {
                incoming |= !next.isEmpty();
                requests = next;
                refreshCards();
            }
            renderMessages(incoming);
            refreshReply();
            return true;
        }

        private void rememberPosition(int y) {
            if (firstFrame || canvas != this || activeSession == null) return;
            currentScrollOffsetPx = Math.max(0, y);
            View anchor = timeline.rowAt(y);
            anchorId = anchor == null ? "" : (String) anchor.getTag();
            anchorDelta = anchor == null ? 0 : y - anchor.getTop();
            removeCallbacks(savePosition);
            postDelayed(savePosition, 180L);
            if (!scroll.canScrollVertically(1)) latest.setVisibility(GONE);
        }

        private void renderMessages(boolean incoming) {
            boolean initial = firstFrame;
            int oldY = currentScrollOffsetPx, delta = anchorDelta;
            String saved = anchorId;
            boolean composeActive = draft.hasFocus() || !currentDraftText.isEmpty() || !currentRefMessageId.isEmpty();
            boolean follow = DualSpeedGroupTimelineView.shouldFollow(initial,
                    !saved.isEmpty() || oldY > 0 || brief != null, !scroll.canScrollVertically(1),
                    incoming, composeActive, touching);
            timeline.renderTimeline(messages, getExpandedThreadIds(), showAll, palette, this, brief, actions, receiptLines);
            if (messages.isEmpty() && requests.isEmpty() && brief == null) return;
            if (!follow && incoming && !initial) latest.setVisibility(VISIBLE);
            int revision = ++layoutRevision;
            // Wait for child heights. A newer room, a new gesture or a newly focused editor wins.
            afterLayout(() -> {
                if (revision != layoutRevision || canvas != this) return;
                firstFrame = false;
                if (touching || (!initial && scroll.getScrollY() != oldY)) return;
                View anchor = timeline.findMessage(saved);
                int y = anchor == null ? oldY : anchor.getTop() + delta;
                if (follow && !draft.hasFocus()) y = scroll.getChildAt(0).getHeight();
                scroll.scrollTo(0, Math.max(0, y));
                rememberPosition(scroll.getScrollY());
            });
        }

        private void afterLayout(Runnable work) {
            getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
                @Override public boolean onPreDraw() {
                    getViewTreeObserver().removeOnPreDrawListener(this);
                    work.run();
                    return true;
                }
            });
            invalidate();
        }

        private void refreshReply() {
            DualSpeedMessage source = DualSpeedGroupTimelineView.resolveAnchor(messages,
                    new CatchupBullet("update", "", currentRefMessageId, currentRefVersionId, replyThreadId));
            DualSpeedGroupTimelineView.VersionLockedReplyBanner banner =
                    new DualSpeedGroupTimelineView.VersionLockedReplyBanner(currentRefMessageId, currentRefVersionId,
                            source == null ? "" : source.text);
            String key = currentRefMessageId + "\n" + currentRefVersionId + "\n" + banner.previewSnippet;
            if (key.equals(reference.getTag()) && reference.getVisibility() == (banner.isActive() ? VISIBLE : GONE)) return;
            reference.setTag(key);
            String sendLabel = banner.isActive() ? "发送，" + banner.bannerText : "发送";
            send.setContentDescription(sendLabel);
            send.setTooltipText(sendLabel);
            reference.removeAllViews();
            reference.setVisibility(banner.isActive() ? VISIBLE : GONE);
            if (banner.isActive()) reference.addView(DualSpeedGroupTimelineView.renderVersionLockedReplyBanner(ctx, banner, palette, this));
        }

        @Override public void onToggleThread(String id, boolean expand) { setThreadExpanded(id, expand); }

        @Override public void onInterjectThread(String threadId, String id, String versionId) {
            if (activeSession == null || DualSpeedGroupTimelineView.resolveAnchor(messages,
                    new CatchupBullet("update", "", id, versionId, threadId)) == null) return;
            startReply(threadId, id, versionId);
            draft.requestFocus();
            InputMethodManager ime = ctx.getSystemService(InputMethodManager.class);
            if (ime != null) ime.showSoftInput(draft, InputMethodManager.SHOW_IMPLICIT);
        }

        @Override public void onCancelVersionLockedReply() { cancelReply(); }

        @Override public void onCatchupBulletSelected(CatchupBullet bullet) {
            if (activeSession == null) return;
            timeline.clearLocation();
            if (bullet == null) return;
            if (DualSpeedGroupTimelineView.duplicateId(messages, bullet.targetMessageId)) {
                if (!timeline.announceBriefIssue(bullet))
                    android.widget.Toast.makeText(ctx, "有多条同编号消息，暂时无法确定原话", android.widget.Toast.LENGTH_SHORT).show();
                return;
            }
            DualSpeedMessage target = DualSpeedGroupTimelineView.resolveAnchor(messages, bullet);
            if (target == null) {
                if (!timeline.announceBriefIssue(bullet))
                    android.widget.Toast.makeText(ctx, "当前记录中找不到这条原文或版本", android.widget.Toast.LENGTH_SHORT).show();
                if (callbacks != null) callbacks.onOriginalRequested(activeSession.id, bullet);
                return;
            }
            if (!showAll && target.visibility == MessageVisibility.THREAD) setThreadExpanded(target.threadId, true);
            String room = activeSession.id;
            afterLayout(() -> {
                if (!current(room)) return;
                DualSpeedMessage currentTarget = DualSpeedGroupTimelineView.resolveAnchor(messages, bullet);
                if (!DualSpeedGroupTimelineView.sameMessage(target, currentTarget)
                        || !timeline.jumpTo(scroll, target.id)) {
                    timeline.clearLocation();
                    android.widget.Toast.makeText(ctx, "原文已变化，请重新核对", android.widget.Toast.LENGTH_SHORT).show();
                }
            });
        }

        @Override public void onMemberSelected(DualSpeedMessage m) {
            closeDetails();
            LinearLayout member = row(ctx);
            String cleanMemberName = DualSpeedGroupTimelineView.resolveDisplaySenderName(m);
            TextView name = single(label(ctx, cleanMemberName, 14, palette.textPrimary, palette));
            name.setPaddingRelative(dp(ctx, 12), 0, 0, 0);
            member.addView(name, weight());
            member.addView(button(ctx, "查看对话", palette.accentTextHex(), palette.accentSoftHex(), palette, v -> {
                closeDetails();
                if (callbacks != null && activeSession != null) callbacks.onOpenMemberSession(activeSession.id, m.actor, m.sessionId);
            }), WRAP, WRAP);
            member.addView(iconButton(ctx, MonoIcons.Icon.CLOSE, "关闭成员资料", palette.textSecondary, v -> closeDetails()));
            details.addView(member);
        }

        private void refreshCards() {
            cards.removeAllViews();
            if (activeSession == null || requests.isEmpty()) return;
            DualSpeedGroupTimelineView.ApprovalLedger ledger = approvals.computeIfAbsent(
                    activeSession.id, k -> new DualSpeedGroupTimelineView.ApprovalLedger());
            Set<String> seen = new LinkedHashSet<>();
            for (InlineApprovalRequest request : requests) {
                if (request == null || !seen.add(request.approvalId)) continue;
                cards.addView(DualSpeedGroupTimelineView.renderInlineApprovalCard(ctx, request, palette,
                        callbacks == null ? null : this, ledger));
            }
        }

        /** Pass null only for an explicit rejection of the submission. Timeouts remain pending. */
        public void setApprovalReceipt(String spaceId, String approvalId, ApprovalDecision decision) {
            DualSpeedGroupTimelineView.ApprovalLedger ledger = approvals.computeIfAbsent(
                    spaceId, k -> new DualSpeedGroupTimelineView.ApprovalLedger());
            if (decision == null) ledger.retry(approvalId);
            else ledger.confirm(approvalId, decision);
            if (current(spaceId)) refreshCards();
        }

        @Override public void onInlineApprovalDecided(InlineApprovalRequest request, ApprovalDecision decision) {
            if (requests.contains(request)) dispatchInlineApproval(request.approvalId, decision);
        }
        @Override public void onContextualActionPrimary(ContextualActionCard card) { perform(card, true); }
        @Override public void onContextualActionSecondary(ContextualActionCard card) { perform(card, false); }
        private void perform(ContextualActionCard card, boolean primary) {
            if (activeSession != null && callbacks != null && actions.containsValue(card)) {
                callbacks.onContextualAction(activeSession.id, card, primary);
            }
        }

        @Override public void onAttachmentPreviewRequested(DualSpeedMessage m, RemoteCodexChat.Attachment file) {
            if (activeSession == null) return;
            // Reparsed snapshots can reuse an identical row with a different message instance.
            boolean available = false;
            for (DualSpeedMessage latest : messages) {
                if (DualSpeedGroupTimelineView.sameMessage(m, latest)) { available = true; break; }
            }
            if (!available) return;
            String space = activeSession.id;
            if (file.isImage() && ctx instanceof android.app.Activity) {
                AppExecutors.runIo(() -> {
                    java.io.File image = DualSpeedGroupTimelineView.localMedia(ctx.getFilesDir(), file.localPath);
                    if (image == null && !file.mediaToken.isEmpty()) {
                        image = new RemoteAttachmentStore(ctx).getCachedMediaFile(file.mediaToken);
                    }
                    java.io.File original = image;
                    AppExecutors.postMain(() -> {
                        if (!current(space)) return;
                        if (original != null) ChatAttachmentMedia.showFullImageViewer((android.app.Activity)ctx, original, file.name);
                        else if (callbacks != null) callbacks.onOpenAttachment(space, m, file);
                    });
                });
            } else if (callbacks != null) callbacks.onOpenAttachment(space, m, file);
        }
    }

    private void persistCurrentViewState() {
        if (activeSession == null || activeSession.id.isEmpty()) return;
        viewStateStore.save(new HarnessV2Contracts.LocalViewState(
                activeSession.id,
                currentScrollOffsetPx,
                currentDraftText,
                currentRefMessageId,
                currentRefVersionId,
                new ArrayList<>(expandedThreadIds)
        ), replyThreadId, showAll, anchorId, anchorDelta, roomState);
    }

    private void clearToastStateInternal() {
        cancelScheduledToastDismiss();
        this.transientToastVisible = false;
        this.transientToastSpaceId = "";
        this.transientToastLabel = "";
    }

    private void scheduleAutoDismissToast(long delayMs) {
        cancelScheduledToastDismiss();
        try {
            Looper looper = Looper.getMainLooper();
            if (looper != null) {
                if (mainHandler == null) {
                    mainHandler = new Handler(looper);
                }
                mainHandler.postDelayed(dismissToastRunnable, delayMs);
            }
        } catch (Throwable ignored) {
        }
    }

    private void cancelScheduledToastDismiss() {
        if (mainHandler != null) {
            try {
                mainHandler.removeCallbacks(dismissToastRunnable);
            } catch (Throwable ignored) {
            }
        }
    }

    private void emitUiModelChanged() {
        if (canvas != null) canvas.refresh();
        if (callbacks != null) {
            callbacks.onUiModelChanged(getCurrentUiModel());
        }
    }

    /** Common native building blocks. Text follows system sp and the user's theme font scale. */
    static final class Ui {
        static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT, WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

        static int dp(Context c, int v) { return Math.round(c.getResources().getDisplayMetrics().density * v); }
        static int ink(String color) { return ThemeManager.parseColorSafe(color, Color.DKGRAY); }
        static LinearLayout.LayoutParams weight() { return new LinearLayout.LayoutParams(0, WRAP, 1f); }
        static LinearLayout column(Context c) {
            LinearLayout box = new LinearLayout(c);
            box.setOrientation(LinearLayout.VERTICAL);
            return box;
        }

        static LinearLayout row(Context c) {
            LinearLayout box = new LinearLayout(c);
            box.setOrientation(LinearLayout.HORIZONTAL);
            box.setGravity(Gravity.CENTER_VERTICAL);
            return box;
        }

        static TextView label(Context c, String text, float sp, String fg, ThemeManager t) {
            TextView tv = new TextView(c);
            tv.setText(text);
            tv.setTextColor(ink(fg));
            tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp * t.fontScale);
            tv.setGravity(Gravity.CENTER_VERTICAL);
            return tv;
        }

        static TextView single(TextView tv) {
            tv.setSingleLine(true);
            tv.setEllipsize(TextUtils.TruncateAt.END);
            return tv;
        }

        static GradientDrawable rounded(Context c, String fill, int radius) {
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(ink(fill));
            bg.setCornerRadius(dp(c, radius));
            return bg;
        }

        static void clickable(View v, View.OnClickListener handler) {
            v.setMinimumHeight(dp(v.getContext(), 48));
            v.setFocusable(true);
            v.setOnClickListener(handler);
            v.setForeground(new RippleDrawable(ColorStateList.valueOf(0x263BA387), null,
                    rounded(v.getContext(), "#FFFFFF", 12)));
        }

        static TextView button(Context c, String text, String fg, String bg, ThemeManager t,
                               View.OnClickListener handler) {
            TextView v = label(c, text, 14, fg, t);
            v.setGravity(Gravity.CENTER);
            v.setPadding(dp(c, 10), dp(c, 4), dp(c, 10), dp(c, 4));
            v.setBackground(rounded(c, bg, 12));
            clickable(v, handler);
            return v;
        }

        static ImageView icon(Context c, MonoIcons.Icon glyph, int size, String fg) {
            ImageView view = new ImageView(c);
            view.setImageDrawable(MonoIcons.create(c, glyph, size, ink(fg)));
            view.setScaleType(ImageView.ScaleType.CENTER);
            view.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            return view;
        }

        static ImageView iconButton(Context c, MonoIcons.Icon glyph, String description, String fg,
                                    View.OnClickListener handler) {
            ImageView v = icon(c, glyph, 22, fg);
            v.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_YES);
            v.setContentDescription(description);
            v.setTooltipText(description);
            v.setLayoutParams(new LinearLayout.LayoutParams(dp(c, 48), dp(c, 48)));
            clickable(v, handler);
            return v;
        }

        static View statusDot(Context c, StatusDotTone tone, ThemeManager t) {
            View v = new View(c);
            v.setContentDescription(tone.defaultLabel);
            v.setBackground(rounded(c, tone.resolveColorHex(t), 8));
            int size = dp(c, 9);
            LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(size, size);
            params.setMargins(dp(c, 6), dp(c, 5), dp(c, 6), dp(c, 5));
            v.setLayoutParams(params);
            if (tone == StatusDotTone.WORKING) {
                ObjectAnimator pulse = ObjectAnimator.ofFloat(v, View.ALPHA, 1f, 0.45f, 1f);
                pulse.setDuration(1650);
                pulse.setRepeatCount(ValueAnimator.INFINITE);
                v.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                    public void onViewAttachedToWindow(View view) {
                        if (ValueAnimator.areAnimatorsEnabled()) pulse.start();
                    }
                    public void onViewDetachedFromWindow(View view) { pulse.cancel(); }
                });
            }
            return v;
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
