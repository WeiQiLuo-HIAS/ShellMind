package io.github.shellmind;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 方案 B 聊天内 1 步跨会话/群统一快速切换 BottomSheet：
 * - 在随身助理、电脑原会话（反重力 / Codex / DSH）与项目群/大群内点击顶栏标题即刻弹出；
 * - 统一展示「置顶」与「最近活跃」全部 4 类平等空间，支持搜索与 5 项轻筛选胶囊；
 * - 1 步直切任意会话或群聊，无需先退回首页列表。
 */
final class QuickSpaceSwitcherSheet {

    static final String FILTER_ALL = "all";
    static final String FILTER_ROOMS = "rooms";
    static final String FILTER_ANTIGRAVITY = "antigravity";
    static final String FILTER_CODEX = "codex";
    static final String FILTER_DSH = "dsh";
    static final String FILTER_LOCAL = "local";

    static final String[] FILTER_KEYS = {
            FILTER_ALL, FILTER_ROOMS, FILTER_ANTIGRAVITY, FILTER_CODEX, FILTER_LOCAL
    };
    static final String[] FILTER_LABELS = {
            "全部", "群聊", "反重力", "Codex", "随身"
    };

    /** 按当前列表动态生成筛选胶囊选项：始终展示基础 5 项，只要存在 DSH 会话则同步补齐 DSH 胶囊。 */
    static List<String[]> buildFilterOptions(List<RecentSpacesStore.SpaceEntry> spaces) {
        boolean hasDsh = false;
        if (spaces != null) {
            for (RecentSpacesStore.SpaceEntry e : spaces) {
                if (e != null && e.spaceKind == RecentSpacesStore.SpaceKind.DIRECT_HOST
                        && FILTER_DSH.equalsIgnoreCase(e.hostId)) {
                    hasDsh = true;
                    break;
                }
            }
        }
        List<String[]> out = new ArrayList<>(FILTER_KEYS.length + (hasDsh ? 1 : 0));
        out.add(new String[]{FILTER_ALL, "全部"});
        out.add(new String[]{FILTER_ROOMS, "群聊"});
        out.add(new String[]{FILTER_ANTIGRAVITY, "反重力"});
        out.add(new String[]{FILTER_CODEX, "Codex"});
        if (hasDsh) {
            out.add(new String[]{FILTER_DSH, "DSH"});
        }
        out.add(new String[]{FILTER_LOCAL, "随身"});
        return out;
    }

    /** 独立兜底合并空间快照（与 MainActivity.buildUnifiedMessagesEntriesSnapshot 保持同源：置顶/最近 + 群聊缓存 + 全部分桶电脑原会话）。 */
    static List<RecentSpacesStore.SpaceEntry> buildMergedSpacesForSwitcher(
            RecentSpacesStore store,
            String pairKey
    ) {
        if (store == null) return Collections.emptyList();
        String pk = pairKey != null ? pairKey.trim() : "";
        java.util.LinkedHashMap<String, RecentSpacesStore.SpaceEntry> byId = new java.util.LinkedHashMap<>();
        for (RecentSpacesStore.SpaceEntry e : store.listOrderedSpacesForPair(pk)) {
            if (e != null && !e.spaceId.isEmpty()) {
                byId.put(e.spaceId, e);
            }
        }
        if (!pk.isEmpty()) {
            for (ProjectRoomClient.Project p : store.loadRoomProjects(pk)) {
                if (p == null || p.dir.isEmpty()) continue;
                boolean isGlobal = "@all".equals(p.dir);
                String sid = isGlobal
                        ? RecentSpacesStore.globalRoomSpaceId(pk)
                        : RecentSpacesStore.roomSpaceId(pk, p.dir);
                if (!byId.containsKey(sid)) {
                    byId.put(sid, RecentSpacesStore.SpaceEntry.builder(
                                    sid, isGlobal ? RecentSpacesStore.SpaceKind.GLOBAL_ROOM : RecentSpacesStore.SpaceKind.PROJECT_ROOM)
                            .pairKey(pk)
                            .workspaceDir(p.dir)
                            .title(MobileRedesignViews.sanitizeRoomTitle(p))
                            .subtitle(!p.lastPreview.isEmpty()
                                    ? MarkdownRenderer.toPlainSummary(p.lastPreview)
                                    : (p.memberCount > 0 ? p.memberCount + " 位成员 · 群聊" : "点击进入群聊"))
                            .unreadCount(p.unreadCount)
                            .lastActivityMs(p.lastAtMs)
                            .build());
                }
            }
            for (String hid : MobileRedesignViews.DIRECT_HOST_IDS) {
                for (RemoteCodexChat.Target t : store.loadHostTargets(pk, hid)) {
                    if (t == null || t.session.isEmpty()) continue;
                    String sid = RecentSpacesStore.directSpaceId(pk, t.hostId, t.session);
                    if (!byId.containsKey(sid)) {
                        byId.put(sid, RecentSpacesStore.SpaceEntry.builder(sid, RecentSpacesStore.SpaceKind.DIRECT_HOST)
                                .pairKey(pk)
                                .hostId(t.hostId)
                                .sessionId(t.session)
                                .workspaceDir(t.workspace)
                                .title(MobileRedesignViews.sanitizeDirectTargetTitle(t))
                                .subtitle(MobileRedesignViews.sanitizeDirectTargetSubtitle(t))
                                .busy(t.isRunning())
                                .needsAttention(t.isWaiting())
                                .lastActivityMs(t.updatedAtMs)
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
                long actA = Math.max(a.lastActivityMs, a.lastVisitedMs);
                long actB = Math.max(b.lastActivityMs, b.lastVisitedMs);
                if (actA != actB) return Long.compare(actB, actA);
                if (a.spaceKind == RecentSpacesStore.SpaceKind.LOCAL && b.spaceKind != RecentSpacesStore.SpaceKind.LOCAL) return -1;
                if (b.spaceKind == RecentSpacesStore.SpaceKind.LOCAL && a.spaceKind != RecentSpacesStore.SpaceKind.LOCAL) return 1;
            } else {
                if (a.lastVisitedMs != b.lastVisitedMs) return Long.compare(b.lastVisitedMs, a.lastVisitedMs);
                if (a.lastActivityMs != b.lastActivityMs) return Long.compare(b.lastActivityMs, a.lastActivityMs);
            }
            return a.spaceId.compareTo(b.spaceId);
        });
        return out;
    }

    private static final DateTimeFormatter FMT_HM = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT);
    private static final DateTimeFormatter FMT_MD = DateTimeFormatter.ofPattern("MM-dd", Locale.ROOT);

    interface Callback {
        void onSwitchSpace(RecentSpacesStore.SpaceEntry entry);
        default void onLongPressSpace(RecentSpacesStore.SpaceEntry entry) {}
        default void onReturnToInbox() {}
        default void onNewLocalChat() {}
        default void onManageLocalSessions() {}
        default void onCreateTopicRoom() {}
        default void onOpenHostModelSwitcher() {}
        default void onDismissed() {}
    }

    private QuickSpaceSwitcherSheet() {}

    static String badgeLabelFor(RecentSpacesStore.SpaceEntry entry) {
        if (entry == null) return "对话";
        switch (entry.spaceKind) {
            case LOCAL:
                return "随身";
            case GLOBAL_ROOM:
            case PROJECT_ROOM:
                return "群聊";
            case DIRECT_HOST:
            default: {
                String hid = entry.hostId != null ? entry.hostId.trim().toLowerCase(Locale.ROOT) : "";
                if ("antigravity".equals(hid)) return "反重力";
                if ("codex".equals(hid)) return "Codex";
                if ("dsh".equals(hid)) return "DSH";
                return "电脑";
            }
        }
    }

    static String cleanTitleFor(RecentSpacesStore.SpaceEntry entry) {
        if (entry == null) return "未命名对话";
        if (entry.spaceKind == RecentSpacesStore.SpaceKind.LOCAL) {
            String t = entry.title != null ? entry.title.trim() : "";
            return t.isEmpty() ? "随身助理" : t;
        }
        if (entry.spaceKind == RecentSpacesStore.SpaceKind.GLOBAL_ROOM) {
            return MobileRedesignViews.ROOMS_ALL_GROUP_TITLE;
        }
        if (entry.spaceKind == RecentSpacesStore.SpaceKind.PROJECT_ROOM) {
            return MobileRedesignViews.sanitizeRoomTitle(entry.title, entry.workspaceDir);
        }
        String raw = entry.title != null ? entry.title.trim() : "";
        String cleaned = DualSpeedGroupTimelineView.cleanHumanParticipantName(raw);
        if (!cleaned.isEmpty() && !DualSpeedGroupTimelineView.isSystemGeneratedCode(cleaned)) {
            return cleaned;
        }
        return badgeLabelFor(entry) + " 对话";
    }

    static boolean matchesFilter(RecentSpacesStore.SpaceEntry entry, String filterKey) {
        if (entry == null) return false;
        String fk = filterKey == null ? FILTER_ALL : filterKey.trim().toLowerCase(Locale.ROOT);
        if (fk.isEmpty() || FILTER_ALL.equals(fk)) return true;
        if (FILTER_LOCAL.equals(fk)) return entry.spaceKind == RecentSpacesStore.SpaceKind.LOCAL;
        if (FILTER_ROOMS.equals(fk)) {
            return entry.spaceKind == RecentSpacesStore.SpaceKind.GLOBAL_ROOM
                    || entry.spaceKind == RecentSpacesStore.SpaceKind.PROJECT_ROOM;
        }
        if (FILTER_ANTIGRAVITY.equals(fk)) {
            return entry.spaceKind == RecentSpacesStore.SpaceKind.DIRECT_HOST
                    && "antigravity".equalsIgnoreCase(entry.hostId);
        }
        if (FILTER_CODEX.equals(fk)) {
            return entry.spaceKind == RecentSpacesStore.SpaceKind.DIRECT_HOST
                    && "codex".equalsIgnoreCase(entry.hostId);
        }
        if ("dsh".equals(fk)) {
            return entry.spaceKind == RecentSpacesStore.SpaceKind.DIRECT_HOST
                    && "dsh".equalsIgnoreCase(entry.hostId);
        }
        return true;
    }

    static boolean matchesQuery(RecentSpacesStore.SpaceEntry entry, String rawQuery) {
        String q = rawQuery == null ? "" : rawQuery.trim().toLowerCase(Locale.ROOT);
        if (q.isEmpty()) return true;
        if (entry == null) return false;
        String haystack = (cleanTitleFor(entry) + " " + badgeLabelFor(entry) + " "
                + entry.subtitle + " " + entry.draftPreview + " " + entry.workspaceDir)
                .toLowerCase(Locale.ROOT);
        return haystack.contains(q);
    }

    static List<RecentSpacesStore.SpaceEntry> filterSpaces(
            List<RecentSpacesStore.SpaceEntry> all,
            String filterKey,
            String query
    ) {
        if (all == null || all.isEmpty()) return Collections.emptyList();
        List<RecentSpacesStore.SpaceEntry> out = new ArrayList<>();
        for (RecentSpacesStore.SpaceEntry e : all) {
            if (matchesFilter(e, filterKey) && matchesQuery(e, query)) {
                out.add(e);
            }
        }
        return out;
    }

    static String formatRelativeTimeMs(long tsMs, long nowMs) {
        if (tsMs <= 0L) return "";
        long diff = nowMs - tsMs;
        if (diff < 60_000L && diff > -300_000L) return "刚刚";
        if (diff >= 60_000L && diff < 3_600_000L) return (diff / 60_000L) + "分钟前";
        ZoneId zone = ZoneId.systemDefault();
        ZonedDateTime thenDt = Instant.ofEpochMilli(tsMs).atZone(zone);
        ZonedDateTime nowDt = Instant.ofEpochMilli(nowMs).atZone(zone);
        LocalDate thenDate = thenDt.toLocalDate();
        LocalDate today = nowDt.toLocalDate();
        if (thenDate.equals(today)) return FMT_HM.format(thenDt);
        if (thenDate.equals(today.minusDays(1))) return "昨天";
        long days = ChronoUnit.DAYS.between(thenDate, today);
        if (days > 1 && days < 7) return days + "天前";
        return FMT_MD.format(thenDt);
    }

    static Dialog show(
            Activity activity,
            ThemeManager theme,
            String currentSpaceId,
            List<RecentSpacesStore.SpaceEntry> entries,
            boolean showModelSwitcherAction,
            boolean canCreateTopic,
            Callback cb
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return null;
        ThemeManager t = theme != null ? theme : ThemeManager.load(activity);
        Dialog dlg = new Dialog(activity, t.isDark
                ? android.R.style.Theme_DeviceDefault_Dialog
                : android.R.style.Theme_DeviceDefault_Light_Dialog);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout sheet = new LinearLayout(activity);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setPadding(dp(activity, 14), dp(activity, 10), dp(activity, 14), dp(activity, 14));
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setColor(c(t.surface));
        float r = dp(activity, 20);
        sheetBg.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        sheet.setBackground(sheetBg);

        // 顶部握把条
        View handle = new View(activity);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(c(t.borderStrong));
        handleBg.setCornerRadius(dp(activity, 99));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams hlp = new LinearLayout.LayoutParams(dp(activity, 36), dp(activity, 4));
        hlp.gravity = Gravity.CENTER_HORIZONTAL;
        hlp.bottomMargin = dp(activity, 10);
        sheet.addView(handle, hlp);

        // 标题行
        LinearLayout titleRow = hRow(activity);
        TextView tvTitle = text(activity, "快速切换对话与群聊", 15.5f, true, t.textPrimary);
        titleRow.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnInbox = makePill(activity, "消息列表", t.bg, t.accentTextHex(), t.border);
        btnInbox.setOnClickListener(v -> {
            dlg.dismiss();
            if (cb != null) cb.onReturnToInbox();
        });
        titleRow.addView(btnInbox);
        sheet.addView(titleRow);

        // 搜索框
        EditText searchInput = new EditText(activity);
        searchInput.setHint("搜索对话、项目群或电脑会话");
        searchInput.setSingleLine(true);
        searchInput.setTextSize(13.5f);
        searchInput.setTextColor(c(t.textPrimary));
        searchInput.setHintTextColor(c(t.textMuted));
        searchInput.setBackground(roundBox(activity, t.inputBg, t.border, 12));
        searchInput.setPadding(dp(activity, 12), dp(activity, 8), dp(activity, 12), dp(activity, 8));
        searchInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        slp.topMargin = dp(activity, 10);
        slp.bottomMargin = dp(activity, 8);
        sheet.addView(searchInput, slp);

        // 单行筛选胶囊
        HorizontalScrollView filterScroll = new HorizontalScrollView(activity);
        filterScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout filterRow = hRow(activity);
        filterScroll.addView(filterRow);
        LinearLayout.LayoutParams flp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        flp.bottomMargin = dp(activity, 8);
        sheet.addView(filterScroll, flp);

        // 列表容器
        ScrollView listScroll = new ScrollView(activity);
        LinearLayout listBox = new LinearLayout(activity);
        listBox.setOrientation(LinearLayout.VERTICAL);
        listScroll.addView(listBox);
        int maxListH = Math.min(dp(activity, 360),
                Math.round(activity.getResources().getDisplayMetrics().heightPixels * 0.48f));
        sheet.addView(listScroll, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, maxListH));

        // 底部快捷动作行
        View div = new View(activity);
        div.setBackgroundColor(c(t.border));
        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        dlp.topMargin = dp(activity, 8);
        dlp.bottomMargin = dp(activity, 10);
        sheet.addView(div, dlp);

        HorizontalScrollView footerScroll = new HorizontalScrollView(activity);
        footerScroll.setHorizontalScrollBarEnabled(false);
        LinearLayout footer = hRow(activity);
        TextView btnNewLocal = makeActionChip(activity, t, "新建随身对话", true);
        btnNewLocal.setOnClickListener(v -> {
            dlg.dismiss();
            if (cb != null) cb.onNewLocalChat();
        });
        footer.addView(btnNewLocal);

        TextView btnManageLocal = makeActionChip(activity, t, "管理本机对话", false);
        LinearLayout.LayoutParams lpManage = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpManage.setMarginStart(dp(activity, 8));
        btnManageLocal.setOnClickListener(v -> {
            dlg.dismiss();
            if (cb != null) cb.onManageLocalSessions();
        });
        footer.addView(btnManageLocal, lpManage);

        if (canCreateTopic) {
            TextView btnNewRoom = makeActionChip(activity, t, "新建话题群", false);
            LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp2.setMarginStart(dp(activity, 8));
            btnNewRoom.setOnClickListener(v -> {
                dlg.dismiss();
                if (cb != null) cb.onCreateTopicRoom();
            });
            footer.addView(btnNewRoom, lp2);
        }
        if (showModelSwitcherAction) {
            TextView btnModel = makeActionChip(activity, t, "切换助手 / 模型", false);
            LinearLayout.LayoutParams lp3 = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            lp3.setMarginStart(dp(activity, 8));
            btnModel.setOnClickListener(v -> {
                dlg.dismiss();
                if (cb != null) cb.onOpenHostModelSwitcher();
            });
            footer.addView(btnModel, lp3);
        }
        footerScroll.addView(footer);
        sheet.addView(footerScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        final String[] activeFilter = {FILTER_ALL};
        final List<RecentSpacesStore.SpaceEntry> source = entries != null ? entries : Collections.emptyList();
        final List<String[]> filterOptions = buildFilterOptions(source);

        final Runnable[] renderAll = new Runnable[1];
        renderAll[0] = () -> {
            filterRow.removeAllViews();
            for (int i = 0; i < filterOptions.size(); i++) {
                final String key = filterOptions.get(i)[0];
                final String label = filterOptions.get(i)[1];
                boolean sel = key.equals(activeFilter[0]);
                TextView pill = makePill(activity, label,
                        sel ? t.primaryBtnBg : t.bg,
                        sel ? t.primaryBtnFg : t.textSecondary,
                        sel ? null : t.border);
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                if (i > 0) plp.setMarginStart(dp(activity, 6));
                pill.setOnClickListener(v -> {
                    activeFilter[0] = key;
                    renderAll[0].run();
                });
                filterRow.addView(pill, plp);
            }

            listBox.removeAllViews();
            String q = searchInput.getText() != null ? searchInput.getText().toString() : "";
            List<RecentSpacesStore.SpaceEntry> filtered = filterSpaces(source, activeFilter[0], q);
            if (filtered.isEmpty()) {
                TextView empty = text(activity, "没有匹配的对话或群聊", 13f, false, t.textMuted);
                empty.setGravity(Gravity.CENTER);
                empty.setPadding(dp(activity, 12), dp(activity, 28), dp(activity, 12), dp(activity, 28));
                listBox.addView(empty);
                return;
            }
            long nowMs = System.currentTimeMillis();
            boolean pinnedHeaderShown = false;
            boolean recentHeaderShown = false;
            for (RecentSpacesStore.SpaceEntry entry : filtered) {
                if (entry.pinned && !pinnedHeaderShown) {
                    pinnedHeaderShown = true;
                    listBox.addView(makeSectionHeader(activity, t, "置顶"));
                } else if (!entry.pinned && !recentHeaderShown) {
                    recentHeaderShown = true;
                    if (pinnedHeaderShown) {
                        listBox.addView(makeSectionHeader(activity, t, "最近活跃"));
                    }
                }
                boolean isCurrent = currentSpaceId != null && currentSpaceId.equals(entry.spaceId);
                View row = buildSwitcherRow(activity, t, entry, isCurrent, nowMs, () -> {
                    dlg.dismiss();
                    if (cb != null) cb.onSwitchSpace(entry);
                }, () -> {
                    dlg.dismiss();
                    if (cb != null) cb.onLongPressSpace(entry);
                });
                listBox.addView(row);
            }
        };

        searchInput.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override public void afterTextChanged(Editable s) { renderAll[0].run(); }
        });
        renderAll[0].run();

        dlg.setContentView(sheet);
        dlg.setOnDismissListener(d -> {
            if (cb != null) cb.onDismissed();
        });
        dlg.show();
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            win.setGravity(Gravity.BOTTOM);
            win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
        }
        return dlg;
    }

    private static View buildSwitcherRow(
            Context ctx,
            ThemeManager t,
            RecentSpacesStore.SpaceEntry entry,
            boolean isCurrent,
            long nowMs,
            Runnable onClick,
            Runnable onLongClick
    ) {
        LinearLayout card = hRow(ctx);
        card.setPadding(dp(ctx, 10), dp(ctx, 9), dp(ctx, 10), dp(ctx, 9));
        card.setBackground(roundBox(ctx, isCurrent ? t.accentSoftHex() : t.bg,
                isCurrent ? t.accent : t.border, 12));
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> onClick.run());
        card.setOnLongClickListener(v -> {
            if (onLongClick != null) {
                onLongClick.run();
                return true;
            }
            return false;
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 6);
        card.setLayoutParams(lp);

        TextView badge = makeTypeBadge(ctx, t, entry);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMarginEnd(dp(ctx, 9));
        card.addView(badge, blp);

        LinearLayout mid = new LinearLayout(ctx);
        mid.setOrientation(LinearLayout.VERTICAL);
        mid.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        LinearLayout top = hRow(ctx);
        String titleText = (isCurrent ? "[当前] " : "") + cleanTitleFor(entry);
        TextView tvTitle = text(ctx, titleText, 13.8f, true, isCurrent ? t.accentTextHex() : t.textPrimary);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        top.addView(tvTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        String timeText = formatRelativeTimeMs(Math.max(entry.lastActivityMs, entry.lastVisitedMs), nowMs);
        if (!timeText.isEmpty()) {
            TextView tvTime = text(ctx, timeText, 11f, false, t.textMuted);
            tvTime.setPadding(dp(ctx, 6), 0, 0, 0);
            top.addView(tvTime);
        }
        mid.addView(top);

        String subText;
        String subColor;
        if (entry.hasDraft && !entry.draftPreview.isEmpty()) {
            subText = "[草稿] " + entry.draftPreview;
            subColor = t.amberTextHex();
        } else if (!entry.subtitle.isEmpty()) {
            subText = entry.subtitle;
            subColor = t.textSecondary;
        } else {
            subText = entry.spaceKind == RecentSpacesStore.SpaceKind.LOCAL
                    ? "手机本地随身对话"
                    : (entry.spaceKind == RecentSpacesStore.SpaceKind.DIRECT_HOST ? "点击直达原会话" : "点击进入群聊");
            subColor = t.textMuted;
        }
        TextView tvSub = text(ctx, subText, 11.6f, entry.hasDraft, subColor);
        tvSub.setSingleLine(true);
        tvSub.setEllipsize(TextUtils.TruncateAt.END);
        tvSub.setPadding(0, dp(ctx, 2), 0, 0);
        mid.addView(tvSub);
        card.addView(mid);

        if (entry.busy || entry.needsAttention || entry.unreadCount > 0) {
            LinearLayout right = hRow(ctx);
            right.setPadding(dp(ctx, 6), 0, 0, 0);
            if (entry.busy) {
                right.addView(makeStatusDot(ctx, ThemeManager.SEMANTIC_GREEN));
            } else if (entry.needsAttention) {
                right.addView(makeStatusDot(ctx, ThemeManager.SEMANTIC_AMBER));
            }
            if (entry.unreadCount > 0) {
                TextView unread = makePill(ctx,
                        entry.unreadCount > 99 ? "99+" : String.valueOf(entry.unreadCount),
                        t.primaryBtnBg, t.primaryBtnFg, null);
                LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                ulp.setMarginStart(dp(ctx, 4));
                right.addView(unread, ulp);
            }
            card.addView(right);
        }
        return card;
    }

    static TextView makeTypeBadge(Context ctx, ThemeManager t, RecentSpacesStore.SpaceEntry entry) {
        String label = badgeLabelFor(entry);
        String bgHex;
        String fgHex;
        if (entry != null && entry.spaceKind == RecentSpacesStore.SpaceKind.LOCAL) {
            bgHex = t.accentSoftHex();
            fgHex = t.accentTextHex();
        } else if (entry != null && (entry.spaceKind == RecentSpacesStore.SpaceKind.GLOBAL_ROOM
                || entry.spaceKind == RecentSpacesStore.SpaceKind.PROJECT_ROOM)) {
            bgHex = t.amberSoftHex();
            fgHex = t.amberTextHex();
        } else {
            bgHex = t.inputBg;
            fgHex = t.textPrimary;
        }
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(10.8f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(c(fgHex));
        tv.setGravity(Gravity.CENTER);
        tv.setSingleLine(true);
        tv.setMinWidth(dp(ctx, 44));
        tv.setPadding(dp(ctx, 7), dp(ctx, 5), dp(ctx, 7), dp(ctx, 5));
        tv.setBackground(roundBox(ctx, bgHex, null, 9));
        return tv;
    }

    private static View makeStatusDot(Context ctx, String hex) {
        View dot = new View(ctx);
        GradientDrawable d = new GradientDrawable();
        d.setShape(GradientDrawable.OVAL);
        d.setColor(c(hex));
        dot.setBackground(d);
        int sz = dp(ctx, 8);
        dot.setLayoutParams(new LinearLayout.LayoutParams(sz, sz));
        return dot;
    }

    private static TextView makeSectionHeader(Context ctx, ThemeManager t, String label) {
        TextView tv = text(ctx, label, 11.5f, true, t.textMuted);
        tv.setPadding(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
        return tv;
    }

    private static TextView makeActionChip(Context ctx, ThemeManager t, String label, boolean primary) {
        return makePill(ctx, label,
                primary ? t.primaryBtnBg : t.bg,
                primary ? t.primaryBtnFg : t.textPrimary,
                primary ? null : t.border);
    }

    private static TextView makePill(Context ctx, String label, String bgHex, String fgHex, String strokeHex) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setTextColor(c(fgHex));
        tv.setSingleLine(true);
        tv.setIncludeFontPadding(false);
        tv.setPadding(dp(ctx, 11), dp(ctx, 6), dp(ctx, 11), dp(ctx, 6));
        tv.setBackground(roundBox(ctx, bgHex, strokeHex, 99));
        tv.setClickable(true);
        tv.setFocusable(true);
        return tv;
    }

    private static LinearLayout hRow(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setBaselineAligned(false);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private static TextView text(Context ctx, String value, float sp, boolean bold, String colorHex) {
        TextView tv = new TextView(ctx);
        tv.setText(value != null ? value : "");
        tv.setTextSize(sp);
        tv.setTextColor(c(colorHex));
        if (bold) tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private static GradientDrawable roundBox(Context ctx, String fillHex, String strokeHex, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(c(fillHex));
        if (strokeHex != null && !strokeHex.isEmpty()) {
            d.setStroke(Math.max(1, dp(ctx, 1) / 2), c(strokeHex));
        }
        d.setCornerRadius(dp(ctx, radiusDp));
        return d;
    }

    private static int c(String hex) {
        return ThemeManager.parseColorSafe(hex, Color.GRAY);
    }

    private static int dp(Context ctx, int v) {
        if (ctx == null || ctx.getResources() == null || ctx.getResources().getDisplayMetrics() == null) {
            return v;
        }
        return Math.round(v * ctx.getResources().getDisplayMetrics().density);
    }
}
