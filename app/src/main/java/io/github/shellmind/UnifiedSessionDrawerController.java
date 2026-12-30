package io.github.shellmind;

import android.content.Context;
import android.graphics.Typeface;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.io.File;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static io.github.shellmind.UnifiedHarnessShellController.Ui.*;

/**
 * Harness v2 统一侧栏数据分组与轻筛选引擎（框架 F4）：
 * - 彻底取代旧 4 Tab + 6 药丸套娃结构，所有会话统一收口在一个抽屉内，不跳二级页面；
 * - 顶部固定「关注与最近」区（<= pinnedLimit，默认 4 条，不限来源）：
 *   优先 needsHuman == true，其次有未读或 WORKING，再补最近切过的会话；
 * - 下方按 FilterTab 原地轻筛选剩余会话；
 * - 底部仅保留 3 个极简免 Token 手动入口：电脑文件、设备与权限、更多设置。
 */
public final class UnifiedSessionDrawerController {

    public static final int DEFAULT_PINNED_LIMIT = 4;

    public static final String SECTION_PINNED_TITLE = "关注与最近";
    public static final String SECTION_REMAINING_TITLE = "会话列表";

    /** 底部 3 个极简免 Token 手动入口常量。 */
    public static final String ENTRY_DESKTOP_FILES = "电脑文件";
    public static final String ENTRY_DEVICE_PERMISSIONS = "设备与权限";
    public static final String ENTRY_MORE_SETTINGS = "更多设置";

    public static final List<String> MANUAL_UTILITY_LABELS = Collections.unmodifiableList(Arrays.asList(
            ENTRY_DESKTOP_FILES,
            ENTRY_DEVICE_PERMISSIONS,
            ENTRY_MORE_SETTINGS
    ));

    /** 统一侧栏 4 档原地轻筛选枚举。 */
    public enum FilterTab {
        ALL("全部"),
        LOCAL("手机本地"),
        DESKTOP_AI("电脑 AI"),
        ROOMS("群聊");

        public final String label;

        FilterTab(String label) {
            this.label = label;
        }

        public boolean matches(HarnessV2Contracts.SpaceKind kind) {
            HarnessV2Contracts.SpaceKind k = kind == null ? HarnessV2Contracts.SpaceKind.DIRECT_LOCAL : kind;
            switch (this) {
                case LOCAL:
                    return k == HarnessV2Contracts.SpaceKind.DIRECT_LOCAL;
                case DESKTOP_AI:
                    return k == HarnessV2Contracts.SpaceKind.DIRECT_HOST;
                case ROOMS:
                    return k == HarnessV2Contracts.SpaceKind.PROJECT_ROOM
                            || k == HarnessV2Contracts.SpaceKind.GLOBAL_ROOM;
                case ALL:
                default:
                    return true;
            }
        }
    }

    /** 底部免 Token 手动入口语义枚举。 */
    public enum UtilityAction {
        DESKTOP_FILES(ENTRY_DESKTOP_FILES),
        DEVICE_PERMISSIONS(ENTRY_DEVICE_PERMISSIONS),
        MORE_SETTINGS(ENTRY_MORE_SETTINGS);

        public final String label;

        UtilityAction(String label) {
            this.label = label;
        }
    }

    /** 分组与筛选后的不可变侧栏投影结果。 */
    public static final class DrawerPartition {
        public final List<HarnessV2Contracts.UnifiedSessionItem> pinnedAndRecent;
        public final List<HarnessV2Contracts.UnifiedSessionItem> filteredRemaining;
        public final FilterTab activeFilter;
        public final int totalInputCount;

        public DrawerPartition(
                List<HarnessV2Contracts.UnifiedSessionItem> pinnedAndRecent,
                List<HarnessV2Contracts.UnifiedSessionItem> filteredRemaining,
                FilterTab activeFilter,
                int totalInputCount
        ) {
            this.pinnedAndRecent = pinnedAndRecent == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(pinnedAndRecent));
            this.filteredRemaining = filteredRemaining == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(filteredRemaining));
            this.activeFilter = activeFilter == null ? FilterTab.ALL : activeFilter;
            this.totalInputCount = Math.max(0, totalInputCount);
        }
    }

    /** 侧栏交互回调接口。 */
    public interface DrawerCallbacks {
        void onFilterSelected(FilterTab filter);

        void onSessionSelected(HarnessV2Contracts.UnifiedSessionItem item);

        default void onSessionLongClicked(HarnessV2Contracts.UnifiedSessionItem item) {}

        void onNewLocalChatRequested();

        void onUtilityActionSelected(UtilityAction action);
    }

    /** 侧栏渲染选项：独立模式保留完整顶/底栏，嵌入模式交由外层抽屉统一管理顶栏与底栏以消除重复。 */
    public static final class RenderOptions {
        public final boolean showHeader;
        public final boolean showUtilities;
        public final boolean nestedInParentScroll;

        public RenderOptions(boolean showHeader, boolean showUtilities, boolean nestedInParentScroll) {
            this.showHeader = showHeader;
            this.showUtilities = showUtilities;
            this.nestedInParentScroll = nestedInParentScroll;
        }

        public static RenderOptions standalone() {
            return new RenderOptions(true, true, false);
        }

        public static RenderOptions embeddedInMainDrawer() {
            return new RenderOptions(false, false, true);
        }
    }

    /** 按搜索词过滤统一会话列表，同时按 ID 去重。 */
    public static List<HarnessV2Contracts.UnifiedSessionItem> filterSessionsByQuery(
            List<HarnessV2Contracts.UnifiedSessionItem> all,
            String rawQuery
    ) {
        return filterSessionsByQuery((File) null, all, rawQuery);
    }

    /**
     * 按搜索词过滤统一会话列表，同时对本地对话调用 {@link HarnessSessionStore#matchesQuery}
     * 检索被标题截断的长正文与历史消息内容，确保按关键词可精准定位旧聊天。
     */
    public static List<HarnessV2Contracts.UnifiedSessionItem> filterSessionsByQuery(
            Context ctx,
            List<HarnessV2Contracts.UnifiedSessionItem> all,
            String rawQuery
    ) {
        File localRoot = ctx != null ? HarnessSessionStore.getDefaultRootDir(ctx) : null;
        return filterSessionsByQuery(localRoot, all, rawQuery);
    }

    /** 纯目录可单测的统一会话检索（标题/摘要匹配 + 本地会话长正文匹配 + 按 ID 去重）。 */
    public static List<HarnessV2Contracts.UnifiedSessionItem> filterSessionsByQuery(
            File localSessionRootDir,
            List<HarnessV2Contracts.UnifiedSessionItem> all,
            String rawQuery
    ) {
        if (all == null || all.isEmpty()) {
            return Collections.emptyList();
        }
        String q = rawQuery == null ? "" : rawQuery.trim().toLowerCase(java.util.Locale.ROOT);
        List<HarnessV2Contracts.UnifiedSessionItem> out = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (HarnessV2Contracts.UnifiedSessionItem item : all) {
            if (item == null || item.id.isEmpty() || !seenIds.add(item.id)) continue;
            if (q.isEmpty()) {
                out.add(item);
                continue;
            }
            String haystack = (item.title + " " + item.subtitle + " " + item.hostId + " " + item.workspaceDir)
                    .toLowerCase(java.util.Locale.ROOT);
            if (haystack.contains(q)) {
                out.add(item);
                continue;
            }
            if (localSessionRootDir != null
                    && item.spaceKind == HarnessV2Contracts.SpaceKind.DIRECT_LOCAL) {
                HarnessSessionStore.SessionMeta meta =
                        HarnessSessionStore.getSessionMeta(localSessionRootDir, item.id);
                if (meta != null && HarnessSessionStore.matchesQuery(localSessionRootDir, meta, q)) {
                    out.add(item);
                }
            }
        }
        return out;
    }

    public UnifiedSessionDrawerController() {}

    public static DrawerPartition partitionSessions(
            List<HarnessV2Contracts.UnifiedSessionItem> all,
            FilterTab filter,
            List<String> recentIds
    ) {
        return partitionSessions(all, filter, recentIds, DEFAULT_PINNED_LIMIT);
    }

    /**
     * 纯静态可单测排序分组器：
     * 1) 按 id 去重清洗输入列表；
     * 2) 顶部「关注与最近」区不限来源（不受 FilterTab 限制），最多取 pinnedLimit 条：
     *    - 第 1 优先级：needsHuman == true（同层按 lastActiveMs 降序）；
     *    - 第 2 优先级：unreadCount > 0 || liveState == WORKING（同层按 lastActiveMs 降序，再按 unreadCount 降序）；
     *    - 第 3 优先级：出现在 recentIds 中的最近切过会话（同层按 recentIds 靠前顺序升序）；
     * 3) 剩余会话剔除已置顶项后，按当前 FilterTab 过滤，并按 lastActiveMs 降序稳定输出。
     */
    public static DrawerPartition partitionSessions(
            List<HarnessV2Contracts.UnifiedSessionItem> all,
            FilterTab filter,
            List<String> recentIds,
            int pinnedLimit
    ) {
        FilterTab safeFilter = filter == null ? FilterTab.ALL : filter;
        int limit = Math.max(0, pinnedLimit);
        if (all == null || all.isEmpty()) {
            return new DrawerPartition(Collections.emptyList(), Collections.emptyList(), safeFilter, 0);
        }

        // 1. 去重并保留非空 ID 项
        List<HarnessV2Contracts.UnifiedSessionItem> unique = new ArrayList<>();
        Set<String> seenIds = new HashSet<>();
        for (HarnessV2Contracts.UnifiedSessionItem item : all) {
            if (item == null || item.id.isEmpty()) continue;
            if (seenIds.add(item.id)) {
                unique.add(item);
            }
        }

        // 2. 构建 recentIds 顺序表
        Map<String, Integer> recentRank = new HashMap<>();
        if (recentIds != null) {
            int idx = 0;
            for (String rawId : recentIds) {
                String clean = rawId == null ? "" : rawId.trim();
                if (!clean.isEmpty() && !recentRank.containsKey(clean)) {
                    recentRank.put(clean, idx++);
                }
            }
        }

        // 3. 筛选顶部「关注与最近」候选并排序
        List<HarnessV2Contracts.UnifiedSessionItem> pinnedCandidates = new ArrayList<>();
        for (HarnessV2Contracts.UnifiedSessionItem item : unique) {
            if (computePinnedTier(item, recentRank) < 3) {
                pinnedCandidates.add(item);
            }
        }
        pinnedCandidates.sort(new Comparator<HarnessV2Contracts.UnifiedSessionItem>() {
            @Override
            public int compare(
                    HarnessV2Contracts.UnifiedSessionItem a,
                    HarnessV2Contracts.UnifiedSessionItem b
            ) {
                int tierA = computePinnedTier(a, recentRank);
                int tierB = computePinnedTier(b, recentRank);
                if (tierA != tierB) {
                    return Integer.compare(tierA, tierB);
                }
                if (tierA == 2) {
                    int rankA = recentRank.getOrDefault(a.id, Integer.MAX_VALUE);
                    int rankB = recentRank.getOrDefault(b.id, Integer.MAX_VALUE);
                    if (rankA != rankB) {
                        return Integer.compare(rankA, rankB);
                    }
                }
                int timeCmp = Long.compare(b.lastActiveMs, a.lastActiveMs);
                if (timeCmp != 0) return timeCmp;
                int unreadCmp = Integer.compare(b.unreadCount, a.unreadCount);
                if (unreadCmp != 0) return unreadCmp;
                return a.title.compareTo(b.title);
            }
        });

        List<HarnessV2Contracts.UnifiedSessionItem> pinned = limit == 0
                ? Collections.emptyList()
                : new ArrayList<>(pinnedCandidates.subList(0, Math.min(limit, pinnedCandidates.size())));
        Set<String> pinnedIds = new HashSet<>();
        for (HarnessV2Contracts.UnifiedSessionItem p : pinned) {
            pinnedIds.add(p.id);
        }

        // 4. 过滤下方剩余会话
        List<HarnessV2Contracts.UnifiedSessionItem> remaining = new ArrayList<>();
        for (HarnessV2Contracts.UnifiedSessionItem item : unique) {
            if (pinnedIds.contains(item.id)) continue;
            if (safeFilter.matches(item.spaceKind)) {
                remaining.add(item);
            }
        }
        remaining.sort((a, b) -> {
            int timeCmp = Long.compare(b.lastActiveMs, a.lastActiveMs);
            if (timeCmp != 0) return timeCmp;
            return a.title.compareTo(b.title);
        });

        return new DrawerPartition(pinned, remaining, safeFilter, unique.size());
    }

    private static int computePinnedTier(
            HarnessV2Contracts.UnifiedSessionItem item,
            Map<String, Integer> recentRank
    ) {
        if (item.needsHuman || item.liveState == HarnessV2Contracts.LiveState.WAITING) {
            return 0;
        }
        if (item.unreadCount > 0 || item.liveState == HarnessV2Contracts.LiveState.WORKING) {
            return 1;
        }
        if (recentRank.containsKey(item.id)) {
            return 2;
        }
        return 3;
    }

    /** Accessible labels and badges are derived from the same projection as each visible row. */
    static final class SessionRow {
        final String title, source, badge, description, details;
        final MonoIcons.Icon icon;
        final UnifiedHarnessShellController.StatusDotTone tone;
        final boolean selected;

        SessionRow(HarnessV2Contracts.UnifiedSessionItem item, String activeSpaceId) {
            title = item.title.isEmpty() ? "未命名会话" : item.title;
            selected = item.id.equals(activeSpaceId);
            switch (item.spaceKind) {
                case DIRECT_HOST:
                    icon = MonoIcons.Icon.MONITOR;
                    source = item.hostId.isEmpty() ? "电脑会话" : hostLabel(item.hostId);
                    break;
                case PROJECT_ROOM:
                    icon = MonoIcons.Icon.USERS_GROUP;
                    source = "项目群";
                    break;
                case GLOBAL_ROOM:
                    icon = MonoIcons.Icon.GLOBE;
                    source = "大群";
                    break;
                default:
                    icon = MonoIcons.Icon.PHONE;
                    source = "手机本地";
            }
            tone = UnifiedHarnessShellController.StatusDotTone.fromSession(item);
            badge = item.unreadCount > 99 ? "99+" : item.unreadCount > 0 ? String.valueOf(item.unreadCount) : "";
            boolean offline = tone == UnifiedHarnessShellController.StatusDotTone.OFFLINE;
            // An upstream status such as "电脑离线，未连接" already names the source and state.
            // Never trim a normal conversation preview just because it mentions being offline.
            String subtitle = item.subtitle;
            String prefix = source + "离线";
            if (offline && (subtitle.equals(prefix) || subtitle.startsWith(prefix + "，")
                    || subtitle.startsWith(prefix + " · "))) {
                details = subtitle;
            } else if (offline && (subtitle.isEmpty() || subtitle.equals("离线"))) {
                details = prefix;
            } else {
                details = (offline ? "离线 · " : "") + source + (subtitle.isEmpty() ? "" : " · " + subtitle);
            }
            description = (selected ? "当前会话，" : "") + title + "，" + details
                    + (offline ? "" : "，" + tone.defaultLabel)
                    + (item.unreadCount > 0 ? "，" + item.unreadCount + " 条未读" : "");
        }

        private static String hostLabel(String id) {
            switch (id) {
                case "desktop": return "电脑";
                case "codex": return "Codex";
                case "antigravity": return "反重力";
                case "dsh": return "DSH";
                default: return "电脑会话";
            }
        }
    }

    public void renderDrawerInto(
            LinearLayout container,
            List<HarnessV2Contracts.UnifiedSessionItem> allSessions,
            FilterTab activeFilter,
            List<String> recentIds,
            String activeSpaceId,
            ThemeManager theme,
            DrawerCallbacks callbacks
    ) {
        renderDrawerInto(
                container, allSessions, activeFilter, recentIds, activeSpaceId,
                theme, callbacks, RenderOptions.standalone()
        );
    }

    public void renderDrawerInto(
            LinearLayout container,
            List<HarnessV2Contracts.UnifiedSessionItem> allSessions,
            FilterTab activeFilter,
            List<String> recentIds,
            String activeSpaceId,
            ThemeManager theme,
            DrawerCallbacks callbacks,
            RenderOptions options
    ) {
        if (container == null) return;
        RenderOptions opt = options != null ? options : RenderOptions.standalone();
        Context ctx = container.getContext();
        ThemeManager t = theme != null ? theme : ThemeManager.load(ctx);
        DrawerPartition partition = partitionSessions(allSessions, activeFilter, recentIds);
        int oldOffset = (!opt.nestedInParentScroll && container.getChildAt(1) instanceof ScrollView)
                ? container.getChildAt(1).getScrollY() : 0;
        container.removeAllViews();
        container.setOrientation(LinearLayout.VERTICAL);
        container.setBackgroundColor(ink(t.surface));
        if (opt.nestedInParentScroll) {
            container.setPadding(0, 0, 0, dp(ctx, 2));
        } else {
            container.setPadding(dp(ctx, 12), dp(ctx, 4), dp(ctx, 12), dp(ctx, 4));
        }

        if (opt.showHeader) {
            LinearLayout head = row(ctx);
            TextView title = label(ctx, "会话", 19, t.textPrimary, t);
            title.setTypeface(Typeface.DEFAULT_BOLD);
            title.setPaddingRelative(dp(ctx, 8), 0, 0, 0);
            head.addView(title, weight());
            head.addView(iconButton(ctx, MonoIcons.Icon.NEW_CHAT, "新建本地对话", t.accentTextHex(),
                    v -> { if (callbacks != null) callbacks.onNewLocalChatRequested(); }));
            container.addView(head);
        }

        ScrollView scroller = null;
        LinearLayout list = column(ctx);
        if (opt.nestedInParentScroll) {
            container.addView(list, new LinearLayout.LayoutParams(MATCH, WRAP));
        } else {
            scroller = new ScrollView(ctx);
            scroller.setVerticalScrollBarEnabled(false);
            scroller.setClipToPadding(false);
            scroller.addView(list, MATCH, WRAP);
            container.addView(scroller, new LinearLayout.LayoutParams(MATCH, 0, 1f));
        }
        if (!partition.pinnedAndRecent.isEmpty()) {
            list.addView(section(ctx, SECTION_PINNED_TITLE, t));
            for (HarnessV2Contracts.UnifiedSessionItem item : partition.pinnedAndRecent) {
                list.addView(sessionRow(ctx, item, activeSpaceId, t, callbacks));
            }
        }

        list.addView(section(ctx, SECTION_REMAINING_TITLE, t));
        HorizontalScrollView choices = new HorizontalScrollView(ctx);
        choices.setHorizontalScrollBarEnabled(false);
        LinearLayout filters = row(ctx);
        LinearLayout remaining = column(ctx);
        choices.addView(filters, WRAP, WRAP);
        list.addView(choices);
        list.addView(remaining);
        for (FilterTab tab : FilterTab.values()) {
            TextView filter = label(ctx, tab.label, 13, t.textSecondary, t);
            filter.setPadding(dp(ctx, 9), 0, dp(ctx, 9), 0);
            filter.setGravity(Gravity.CENTER);
            filter.setMinimumWidth(dp(ctx, 48));
            filter.setSingleLine();
            clickable(filter, v -> {
                if (v.isSelected()) return;
                // Repaint only the remaining section. Keep the focused tab and both scroll axes.
                applyFilter(filters, remaining, partitionSessions(allSessions, tab, recentIds),
                        activeSpaceId, t, callbacks);
                if (callbacks != null) callbacks.onFilterSelected(tab);
            });
            filters.addView(filter, WRAP, WRAP);
        }
        applyFilter(filters, remaining, partition, activeSpaceId, t, callbacks);
        if (scroller != null && oldOffset > 0) {
            final ScrollView targetScroller = scroller;
            targetScroller.post(() -> targetScroller.scrollTo(0, oldOffset));
        }
        View activeTab = filters.getChildAt(partition.activeFilter.ordinal());
        choices.post(() -> choices.scrollTo(Math.max(0, activeTab.getRight() - choices.getWidth()), 0));

        if (!opt.showUtilities) {
            return;
        }

        View rule = new View(ctx);
        rule.setBackgroundColor(ink(t.border));
        container.addView(rule, MATCH, 1);
        // Use one compact strip if available height cannot fit three rows and the list.
        LinearLayout utilities = column(ctx);
        container.addView(utilities);
        for (UtilityAction action : UtilityAction.values()) {
            MonoIcons.Icon glyph = action == UtilityAction.DESKTOP_FILES ? MonoIcons.Icon.FILE
                    : action == UtilityAction.DEVICE_PERMISSIONS ? MonoIcons.Icon.SHIELD : MonoIcons.Icon.SETTINGS;
            TextView entry = label(ctx, action.label, 14, t.textPrimary, t);
            entry.setContentDescription(action.label + "，手动操作，不消耗模型用量");
            entry.setPaddingRelative(dp(ctx, 10), 0, dp(ctx, 10), 0);
            entry.setCompoundDrawablesRelative(MonoIcons.createBounds(ctx, glyph, 20, ink(t.textSecondary)), null, null, null);
            entry.setCompoundDrawablePadding(dp(ctx, 12));
            clickable(entry, v -> { if (callbacks != null) callbacks.onUtilityActionSelected(action); });
            utilities.addView(entry, MATCH, WRAP);
        }
        container.addOnLayoutChangeListener(new View.OnLayoutChangeListener() {
            @Override public void onLayoutChange(View v, int l, int top, int r, int b, int ol, int ot, int or, int ob) {
                if (utilities.getParent() != v) {
                    v.removeOnLayoutChangeListener(this);
                    return;
                }
                boolean compact = b - top < dp(ctx, 344);
                if (compact == (utilities.getOrientation() == LinearLayout.HORIZONTAL)) return;
                utilities.setOrientation(compact ? LinearLayout.HORIZONTAL : LinearLayout.VERTICAL);
                for (int i = 0; i < utilities.getChildCount(); i++) {
                    TextView entry = (TextView) utilities.getChildAt(i);
                    entry.setText(compact ? "" : MANUAL_UTILITY_LABELS.get(i));
                    entry.setTooltipText(MANUAL_UTILITY_LABELS.get(i));
                    entry.setGravity(compact ? Gravity.CENTER : Gravity.CENTER_VERTICAL);
                    int pad = compact ? Math.max(0, (r - l - dp(ctx, 24)) / 6 - dp(ctx, 10)) : dp(ctx, 10);
                    entry.setPaddingRelative(pad, 0, 0, 0);
                    entry.setLayoutParams(compact ? weight() : new LinearLayout.LayoutParams(MATCH, WRAP));
                }
            }
        });
    }

    private static void applyFilter(LinearLayout filters, LinearLayout list, DrawerPartition partition,
                                    String activeSpaceId, ThemeManager t, DrawerCallbacks callbacks) {
        Context ctx = filters.getContext();
        for (int i = 0; i < filters.getChildCount(); i++) {
            TextView chip = (TextView) filters.getChildAt(i);
            boolean selected = i == partition.activeFilter.ordinal();
            chip.setSelected(selected);
            chip.setTextColor(ink(selected ? t.accentTextHex() : t.textSecondary));
            chip.setTypeface(selected ? Typeface.DEFAULT_BOLD : Typeface.DEFAULT);
            chip.setBackground(selected ? rounded(ctx, t.accentSoftHex(), 12) : null);
        }
        list.removeAllViews();
        if (partition.filteredRemaining.isEmpty()) {
            list.addView(section(ctx, partition.totalInputCount == 0 ? "还没有会话" : "当前分类下暂无更多会话", t));
        }
        for (HarnessV2Contracts.UnifiedSessionItem item : partition.filteredRemaining) {
            list.addView(sessionRow(ctx, item, activeSpaceId, t, callbacks));
        }
    }

    private static TextView section(Context ctx, String value, ThemeManager t) {
        TextView heading = label(ctx, value, 12, t.textSecondary, t);
        heading.setPaddingRelative(dp(ctx, 8), dp(ctx, 12), 0, dp(ctx, 4));
        return heading;
    }

    private static LinearLayout sessionRow(Context ctx, HarnessV2Contracts.UnifiedSessionItem item,
                                            String activeSpaceId, ThemeManager t, DrawerCallbacks callbacks) {
        SessionRow model = new SessionRow(item, activeSpaceId);
        LinearLayout line = row(ctx);
        line.setPadding(dp(ctx, 8), dp(ctx, 9), dp(ctx, 8), dp(ctx, 9));
        line.setSelected(model.selected);
        line.setContentDescription(model.description);
        if (model.selected) line.setBackground(rounded(ctx, t.accentSoftHex(), t.cornerRadiusDp));
        String titleColor = model.selected ? t.accentTextHex() : t.textPrimary;
        line.addView(icon(ctx, model.icon, 21, model.selected ? t.accentTextHex() : t.textSecondary));
        LinearLayout body = column(ctx);
        body.setPaddingRelative(dp(ctx, 10), 0, dp(ctx, 6), 0);
        TextView title = single(label(ctx, model.title, 15, titleColor, t));
        if (model.selected) title.setTypeface(Typeface.DEFAULT_BOLD);
        body.addView(title);
        body.addView(single(label(ctx, model.details, 12, t.textSecondary, t)));
        line.addView(body, weight());
        LinearLayout marks = column(ctx);
        marks.setGravity(Gravity.END);
        if (model.tone == UnifiedHarnessShellController.StatusDotTone.WAITING) {
            marks.addView(badge(ctx, "待确认", t.amberTextHex(), t.amberSoftHex(), t), WRAP, WRAP);
        } else if (model.tone == UnifiedHarnessShellController.StatusDotTone.WORKING) {
            marks.addView(statusDot(ctx, model.tone, t));
        }
        if (!model.badge.isEmpty()) {
            LinearLayout.LayoutParams badgeParams = new LinearLayout.LayoutParams(WRAP, WRAP);
            if (marks.getChildCount() > 0) badgeParams.topMargin = dp(ctx, 3);
            marks.addView(badge(ctx, model.badge, t.primaryBtnFg, t.primaryBtnBg, t), badgeParams);
        }
        line.addView(marks, WRAP, WRAP);
        clickable(line, v -> { if (callbacks != null) callbacks.onSessionSelected(item); });
        line.setOnLongClickListener(v -> {
            if (callbacks != null) {
                callbacks.onSessionLongClicked(item);
                return true;
            }
            return false;
        });
        return line;
    }

    private static TextView badge(Context ctx, String text, String fg, String bg, ThemeManager t) {
        TextView badge = label(ctx, text, 12, fg, t);
        badge.setPadding(dp(ctx, 7), dp(ctx, 2), dp(ctx, 7), dp(ctx, 2));
        badge.setGravity(Gravity.CENTER);
        badge.setBackground(rounded(ctx, bg, 16));
        return badge;
    }
}
