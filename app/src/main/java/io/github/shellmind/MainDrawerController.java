package io.github.shellmind;

import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 左侧边栏历史会话、临时备忘、记忆卡与功能搜索抽屉控制器：
 * 从 {@link MainActivity} 拆出，兼顾手机左滑抽屉与平板常驻左栏。
 */
final class MainDrawerController {

    private final MainActivity host;

    MainDrawerController(MainActivity host) {
        this.host = host;
    }

    void buildDrawerContent() {
        ThemeManager theme = host.currentTheme();
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int inputBgColor = ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        host.drawerContentRoot = new LinearLayout(host);
        host.drawerContentRoot.setOrientation(LinearLayout.VERTICAL);
        host.drawerContentRoot.setBackgroundColor(surfaceColor);

        // 顶部标题与搜索框
        LinearLayout topWrap = new LinearLayout(host);
        topWrap.setOrientation(LinearLayout.VERTICAL);
        topWrap.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(10));

        LinearLayout headRow = new LinearLayout(host);
        headRow.setOrientation(LinearLayout.HORIZONTAL);
        headRow.setBaselineAligned(false);
        headRow.setGravity(Gravity.CENTER_VERTICAL);

        ImageView ivBrand = new ImageView(host);
        ivBrand.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.EMBLEM, 17, textPrimary));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.setMarginEnd(host.dp(7));
        headRow.addView(ivBrand, blp);

        TextView tvHead = new TextView(host);
        tvHead.setText("随身助理");
        tvHead.setTextColor(textPrimary);
        tvHead.setTextSize(14.5f);
        tvHead.setTypeface(null, Typeface.BOLD);
        tvHead.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        headRow.addView(tvHead);

        ImageView btnDrawerNew = new ImageView(host);
        btnDrawerNew.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.NEW_CHAT, 17, textSub));
        btnDrawerNew.setPadding(host.dp(8), host.dp(8), host.dp(8), host.dp(8));
        btnDrawerNew.setOnClickListener(v -> {
            closeMobileDrawer();
            host.createAndSwitchNewSession();
        });
        headRow.addView(btnDrawerNew, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        topWrap.addView(headRow);

        LinearLayout searchWrap = new LinearLayout(host);
        searchWrap.setOrientation(LinearLayout.HORIZONTAL);
        searchWrap.setBaselineAligned(false);
        searchWrap.setGravity(Gravity.CENTER_VERTICAL);
        searchWrap.setPadding(host.dp(10), host.dp(4), host.dp(10), host.dp(4));
        searchWrap.setMinimumHeight(host.dp(36));
        GradientDrawable sbg = new GradientDrawable();
        sbg.setColor(inputBgColor);
        sbg.setCornerRadius(host.dp(10));
        searchWrap.setBackground(sbg);
        LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        swlp.topMargin = host.dp(10);
        searchWrap.setLayoutParams(swlp);

        ImageView ivSearch = new ImageView(host);
        ivSearch.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.SEARCH, 15, textSub));
        LinearLayout.LayoutParams islp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        islp.setMarginEnd(host.dp(8));
        searchWrap.addView(ivSearch, islp);

        host.etDrawerSearch = new EditText(host);
        host.etDrawerSearch.setText(host.drawerSearchQuery);
        host.etDrawerSearch.setHint("搜聊天、备忘或任意功能");
        host.etDrawerSearch.setTextColor(textPrimary);
        host.etDrawerSearch.setHintTextColor(textMuted);
        host.etDrawerSearch.setTextSize(13f);
        host.etDrawerSearch.setSingleLine(true);
        host.etDrawerSearch.setBackground(null);
        host.etDrawerSearch.setPadding(0, host.dp(4), 0, host.dp(4));
        host.etDrawerSearch.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        host.etDrawerSearch.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) {}
            @Override
            public void afterTextChanged(Editable s) {
                host.drawerSearchQuery = s != null ? s.toString().trim() : "";
                refreshDrawerData();
            }
        });
        searchWrap.addView(host.etDrawerSearch);
        topWrap.addView(searchWrap);

        // 左侧抽屉快捷直达（备用网页入口）
        host.drawerRemoteShortcutRow = new LinearLayout(host);
        host.drawerRemoteShortcutRow.setOrientation(LinearLayout.HORIZONTAL);
        host.drawerRemoteShortcutRow.setBaselineAligned(false);
        host.drawerRemoteShortcutRow.setGravity(Gravity.CENTER_VERTICAL);
        host.drawerRemoteShortcutRow.setPadding(host.dp(11), host.dp(8), host.dp(11), host.dp(8));
        GradientDrawable drBg = new GradientDrawable();
        drBg.setColor(bgColor);
        drBg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
        drBg.setCornerRadius(host.dp(10));
        host.drawerRemoteShortcutRow.setBackground(drBg);
        LinearLayout.LayoutParams drlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        drlp.topMargin = host.dp(8);
        host.drawerRemoteShortcutRow.setLayoutParams(drlp);

        host.tvDrawerRemoteLabel = new TextView(host);
        host.tvDrawerRemoteLabel.setText("打开备用远程网页");
        host.tvDrawerRemoteLabel.setTextColor(textPrimary);
        host.tvDrawerRemoteLabel.setTextSize(12.8f);
        host.tvDrawerRemoteLabel.setTypeface(null, Typeface.BOLD);
        host.tvDrawerRemoteLabel.setSingleLine(true);
        host.tvDrawerRemoteLabel.setEllipsize(TextUtils.TruncateAt.END);
        host.tvDrawerRemoteLabel.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        host.drawerRemoteShortcutRow.addView(host.tvDrawerRemoteLabel);

        ImageView ivRemoteArrow = new ImageView(host);
        ivRemoteArrow.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.CHEVRON_RIGHT, 14, textSub));
        host.drawerRemoteShortcutRow.addView(ivRemoteArrow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        host.drawerRemoteShortcutRow.setOnClickListener(v -> {
            closeMobileDrawer();
            RemoteWebChannelManager.Config rc = RemoteWebChannelManager.loadConfig(host);
            if (rc.hasValidUrl()) {
                boolean ok = RemoteWebChannelManager.openInCustomTab(
                        host, rc.url, host.currentTheme().isDark, rc.preferredBrowserPackage);
                if (!ok) {
                    host.toastLong("未能拉起本机浏览器，请检查系统浏览器设置");
                }
            } else {
                host.openPairConnectDialog();
            }
        });
        host.drawerRemoteShortcutRow.setVisibility(View.GONE);
        topWrap.addView(host.drawerRemoteShortcutRow);

        host.drawerContentRoot.addView(topWrap);

        // 中部可滚三段（临时备忘 / 我记住的事 / 以前聊过）
        ScrollView drawerScroll = new ScrollView(host);
        drawerScroll.setVerticalScrollBarEnabled(false);
        drawerScroll.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));
        LinearLayout body = new LinearLayout(host);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPadding(host.dp(14), host.dp(4), host.dp(14), host.dp(14));
        drawerScroll.addView(body);

        // 段 0：功能直达
        host.drawerActionSearchSection = new LinearLayout(host);
        host.drawerActionSearchSection.setOrientation(LinearLayout.VERTICAL);
        host.drawerActionSearchSection.setVisibility(View.GONE);
        addDrawerSectionHeader(host.drawerActionSearchSection, "直达功能", "点一下打开", false);
        host.drawerActionSearchList = new LinearLayout(host);
        host.drawerActionSearchList.setOrientation(LinearLayout.VERTICAL);
        host.drawerActionSearchSection.addView(host.drawerActionSearchList);
        body.addView(host.drawerActionSearchSection);

        // 段 0.5：F4 统一会话侧栏（手机本地对话 + 电脑会话 + 群聊统一收口，3 态圆点与轻筛选）
        host.unifiedDrawerSessionHost = new LinearLayout(host);
        host.unifiedDrawerSessionHost.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams udlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        udlp.bottomMargin = host.dp(8);
        body.addView(host.unifiedDrawerSessionHost, udlp);

        // 段 1：临时备忘
        host.drawerTempCount = addDrawerSectionHeader(body, "临时备忘", "暂无", false);
        host.drawerTempList = new LinearLayout(host);
        host.drawerTempList.setOrientation(LinearLayout.VERTICAL);
        body.addView(host.drawerTempList);

        // 段 2：我记住的事
        host.drawerMemSyncLabel = addDrawerSectionHeader(body, "我记住的事",
                host.memorySyncedWithDesktop ? "与电脑同步" : "本机保存", true);
        host.drawerMemList = new LinearLayout(host);
        host.drawerMemList.setOrientation(LinearLayout.VERTICAL);
        body.addView(host.drawerMemList);

        // 段 3：以前聊过
        addDrawerSectionHeader(body, "以前聊过", "按时间", true);
        host.drawerHistoryList = new LinearLayout(host);
        host.drawerHistoryList.setOrientation(LinearLayout.VERTICAL);
        body.addView(host.drawerHistoryList);

        host.drawerContentRoot.addView(drawerScroll);

        // 底部固定栏：设置 + 亮暗一键切
        View footDiv = new View(host);
        footDiv.setBackgroundColor(borderColor);
        host.drawerContentRoot.addView(footDiv, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));

        LinearLayout footer = new LinearLayout(host);
        footer.setOrientation(LinearLayout.HORIZONTAL);
        footer.setBaselineAligned(false);
        footer.setGravity(Gravity.CENTER_VERTICAL);
        footer.setPadding(host.dp(12), host.dp(8), host.dp(12), host.dp(10));

        LinearLayout btnSettingsRow = new LinearLayout(host);
        btnSettingsRow.setOrientation(LinearLayout.HORIZONTAL);
        btnSettingsRow.setBaselineAligned(false);
        btnSettingsRow.setGravity(Gravity.CENTER_VERTICAL);
        btnSettingsRow.setMinimumHeight(host.dp(38));
        btnSettingsRow.setPadding(host.dp(8), host.dp(6), host.dp(8), host.dp(6));
        btnSettingsRow.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ImageView ivGear = new ImageView(host);
        ivGear.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.SETTINGS, 16, textPrimary));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        glp.setMarginEnd(host.dp(8));
        btnSettingsRow.addView(ivGear, glp);
        TextView tvSet = new TextView(host);
        tvSet.setText("设置");
        tvSet.setTextColor(textPrimary);
        tvSet.setTextSize(13.5f);
        tvSet.setTypeface(null, Typeface.BOLD);
        btnSettingsRow.addView(tvSet);
        btnSettingsRow.setOnClickListener(v -> host.openSettingsDialogBridge());
        footer.addView(btnSettingsRow);

        host.drawerThemeBtn = new ImageView(host);
        host.drawerThemeBtn.setImageDrawable(MonoIcons.create(host,
                theme.isDark ? MonoIcons.Icon.SUN : MonoIcons.Icon.MOON, 17, textSub));
        host.drawerThemeBtn.setPadding(host.dp(9), host.dp(9), host.dp(9), host.dp(9));
        host.drawerThemeBtn.setContentDescription("切换明暗主题");
        host.drawerThemeBtn.setOnClickListener(v -> {
            ThemeManager.toggleLightDark(host);
            host.applyTheme();
            host.toast(host.currentTheme().isDark ? "已切换为暗色" : "已切换为亮色");
        });
        footer.addView(host.drawerThemeBtn, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        host.drawerContentRoot.addView(footer);
    }

    private TextView addDrawerSectionHeader(LinearLayout parent, String title, String meta, boolean withTopGap) {
        ThemeManager theme = host.currentTheme();
        LinearLayout row = new LinearLayout(host);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(host.dp(2), withTopGap ? host.dp(14) : host.dp(2), host.dp(2), host.dp(7));

        TextView tvT = new TextView(host);
        tvT.setText(title);
        tvT.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvT.setTextSize(11.5f);
        tvT.setTypeface(null, Typeface.BOLD);
        tvT.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tvT);

        TextView tvM = new TextView(host);
        tvM.setText(meta);
        tvM.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
        tvM.setTextSize(11f);
        row.addView(tvM);
        parent.addView(row);
        return tvM;
    }

    void refreshDrawerData() {
        ThemeManager theme = host.currentTheme();
        if (host.drawerTempList == null || host.drawerMemList == null || host.drawerHistoryList == null || theme == null) return;
        String q = host.drawerSearchQuery != null ? host.drawerSearchQuery.toLowerCase(Locale.ROOT) : "";
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int borderStrong = ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        if (host.drawerRemoteShortcutRow != null) {
            host.drawerRemoteShortcutRow.setVisibility(View.GONE);
        }

        // 0.25 F4 统一侧栏：本地对话 + 电脑会话 + 群聊统一收口（无搜索词时展示）
        if (host.unifiedDrawerSessionHost != null) {
            if (q.isEmpty()) {
                host.unifiedDrawerSessionHost.setVisibility(View.VISIBLE);
                List<HarnessV2Contracts.UnifiedSessionItem> unifiedSessions =
                        host.buildUnifiedSessionItemsSnapshot();
                host.unifiedSessionDrawerController.renderDrawerInto(
                        host.unifiedDrawerSessionHost,
                        unifiedSessions,
                        host.activeUnifiedDrawerFilter,
                        host.getUnifiedRecentSpaceIds(),
                        host.getActiveUnifiedSpaceId(),
                        theme,
                        new UnifiedSessionDrawerController.DrawerCallbacks() {
                            @Override
                            public void onFilterSelected(UnifiedSessionDrawerController.FilterTab filter) {
                                host.activeUnifiedDrawerFilter = filter;
                            }

                            @Override
                            public void onSessionSelected(HarnessV2Contracts.UnifiedSessionItem item) {
                                closeMobileDrawer();
                                host.onUnifiedDrawerSessionSelected(item);
                            }

                            @Override
                            public void onNewLocalChatRequested() {
                                closeMobileDrawer();
                                host.createAndSwitchNewSession();
                            }

                            @Override
                            public void onUtilityActionSelected(UnifiedSessionDrawerController.UtilityAction action) {
                                closeMobileDrawer();
                                host.onUnifiedUtilityActionSelected(action);
                            }
                        }
                );
            } else {
                host.unifiedDrawerSessionHost.setVisibility(View.GONE);
            }
        }

        // 0.5 抽屉统一搜索：匹配任意高频/低频功能入口
        if (host.drawerActionSearchSection != null && host.drawerActionSearchList != null) {
            host.drawerActionSearchList.removeAllViews();
            List<FeatureActionCatalog.ActionEntry> matchedActions =
                    !q.isEmpty() ? FeatureActionCatalog.searchForDrawer(q, 4) : Collections.emptyList();
            if (matchedActions.isEmpty()) {
                host.drawerActionSearchSection.setVisibility(View.GONE);
            } else {
                host.drawerActionSearchSection.setVisibility(View.VISIBLE);
                for (final FeatureActionCatalog.ActionEntry act : matchedActions) {
                    LinearLayout row = new LinearLayout(host);
                    row.setOrientation(LinearLayout.HORIZONTAL);
                    row.setBaselineAligned(false);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    row.setPadding(host.dp(11), host.dp(9), host.dp(11), host.dp(9));
                    GradientDrawable rbg = new GradientDrawable();
                    rbg.setColor(bgColor);
                    rbg.setStroke(Math.max(1, host.dp(1) / 2), borderStrong);
                    rbg.setCornerRadius(host.dp(12));
                    row.setBackground(rbg);
                    LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    rlp.bottomMargin = host.dp(6);
                    row.setLayoutParams(rlp);

                    LinearLayout col = new LinearLayout(host);
                    col.setOrientation(LinearLayout.VERTICAL);
                    col.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    TextView tvT = new TextView(host);
                    tvT.setText(act.title);
                    tvT.setTextColor(textPrimary);
                    tvT.setTextSize(13f);
                    tvT.setTypeface(null, Typeface.BOLD);
                    col.addView(tvT);

                    TextView tvS = new TextView(host);
                    tvS.setText(act.subtitle);
                    tvS.setTextColor(textSub);
                    tvS.setTextSize(11f);
                    tvS.setSingleLine(true);
                    tvS.setEllipsize(TextUtils.TruncateAt.END);
                    col.addView(tvS);
                    row.addView(col);

                    ImageView ivGo = new ImageView(host);
                    ivGo.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.CHEVRON_RIGHT, 13, textMuted));
                    row.addView(ivGo, new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

                    row.setOnClickListener(v -> {
                        closeMobileDrawer();
                        host.executeFeatureActionById(act.id);
                    });
                    host.drawerActionSearchList.addView(row);
                }
            }
        }

        // 1. 临时备忘
        host.drawerTempList.removeAllViews();
        JSONArray pocket = DualMemoryVault.loadPocketItems(host, false);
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

            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            row.setGravity(Gravity.CENTER_VERTICAL);
            row.setPadding(host.dp(11), host.dp(9), host.dp(11), host.dp(9));
            GradientDrawable rbg = new GradientDrawable();
            rbg.setColor(bgColor);
            rbg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
            rbg.setCornerRadius(host.dp(12));
            row.setBackground(rbg);
            row.setAlpha(done ? 0.52f : 1f);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.bottomMargin = host.dp(6);
            row.setLayoutParams(rlp);

            FrameLayout checkCircle = new FrameLayout(host);
            int circlePx = host.dp(18);
            GradientDrawable cbg = new GradientDrawable();
            cbg.setShape(GradientDrawable.OVAL);
            if (done) {
                cbg.setColor(ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN));
            } else {
                cbg.setColor(Color.TRANSPARENT);
                cbg.setStroke(Math.max(2, host.dp(1)), borderStrong);
            }
            checkCircle.setBackground(cbg);
            if (done) {
                ImageView ivChk = new ImageView(host);
                ivChk.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.CHECK, 11, Color.WHITE));
                checkCircle.addView(ivChk, new FrameLayout.LayoutParams(host.dp(11), host.dp(11), Gravity.CENTER));
            }
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(circlePx, circlePx);
            clp.setMarginEnd(host.dp(10));
            row.addView(checkCircle, clp);

            LinearLayout info = new LinearLayout(host);
            info.setOrientation(LinearLayout.VERTICAL);
            info.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            TextView tvMain = new TextView(host);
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

            TextView tvSub = new TextView(host);
            tvSub.setText(!note.isEmpty() ? note : (done ? "已完成" : "点一下标完成"));
            tvSub.setTextColor(textSub);
            tvSub.setTextSize(11f);
            tvSub.setSingleLine(true);
            tvSub.setEllipsize(TextUtils.TruncateAt.END);
            info.addView(tvSub);
            row.addView(info);

            row.setOnClickListener(v -> {
                if (!done) {
                    DualMemoryVault.markPocketDone(host, !idStr.isEmpty() ? idStr : topic);
                    refreshDrawerData();
                    host.toast("已标为完成");
                }
            });
            host.drawerTempList.addView(row);
        }
        if (host.drawerTempCount != null) {
            if (activePocketCount > 0) {
                host.drawerTempCount.setText(activePocketCount + " 项待办");
            } else if (shownPocket > 0) {
                host.drawerTempCount.setText("已全部完成");
            } else {
                host.drawerTempCount.setText("暂无");
            }
        }
        if (shownPocket == 0) {
            TextView tvEmpty = new TextView(host);
            tvEmpty.setText(q.isEmpty() ? "记下的取件码或临时待办会出现在这里" : "没有找到匹配的暂存");
            tvEmpty.setTextColor(textMuted);
            tvEmpty.setTextSize(12f);
            tvEmpty.setPadding(host.dp(4), host.dp(4), host.dp(4), host.dp(4));
            host.drawerTempList.addView(tvEmpty);
        }

        // 2. 我记住的事
        host.drawerMemList.removeAllViews();
        if (host.drawerMemSyncLabel != null) {
            host.drawerMemSyncLabel.setText(host.memorySyncedWithDesktop ? "与电脑同步" : "本机保存");
        }
        List<DualMemoryVault.MemoryCard> cards = host.getEffectiveMemoryCardsSnapshot();
        int shownMem = 0;
        for (DualMemoryVault.MemoryCard card : cards) {
            if (shownMem >= 6) break;
            if (!q.isEmpty() && !(card.text + " " + card.category).toLowerCase(Locale.ROOT).contains(q)) continue;
            shownMem++;

            LinearLayout mc = new LinearLayout(host);
            mc.setOrientation(LinearLayout.VERTICAL);
            mc.setPadding(host.dp(11), host.dp(9), host.dp(11), host.dp(9));
            GradientDrawable mbg = new GradientDrawable();
            mbg.setColor(bgColor);
            mbg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
            mbg.setCornerRadius(host.dp(12));
            mc.setBackground(mbg);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            mlp.bottomMargin = host.dp(6);
            mc.setLayoutParams(mlp);

            TextView tvText = new TextView(host);
            tvText.setText(card.text);
            tvText.setTextColor(card.stale ? textSub : textPrimary);
            tvText.setTextSize(12.5f);
            tvText.setLineSpacing(host.dp(2), 1.0f);
            tvText.setMaxLines(3);
            tvText.setEllipsize(TextUtils.TruncateAt.END);
            if (card.stale) {
                tvText.setPaintFlags(tvText.getPaintFlags() | android.graphics.Paint.STRIKE_THRU_TEXT_FLAG);
            }
            mc.addView(tvText);

            LinearLayout foot = new LinearLayout(host);
            foot.setOrientation(LinearLayout.HORIZONTAL);
            foot.setBaselineAligned(false);
            foot.setGravity(Gravity.CENTER_VERTICAL);
            foot.setPadding(0, host.dp(4), 0, 0);

            TextView tvCat = new TextView(host);
            String catLabel = DualMemoryVault.localizeCategoryLabel(card.category, "", "个人习惯");
            tvCat.setText(card.stale ? (catLabel + " · 已过时") : catLabel);
            tvCat.setTextColor(card.stale ? textSub : textMuted);
            tvCat.setTextSize(11f);
            tvCat.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            foot.addView(tvCat);

            TextView tvStale = new TextView(host);
            tvStale.setText(card.stale ? "恢复" : "标过时");
            tvStale.setTextColor(card.stale ? textPrimary : textSub);
            tvStale.setTextSize(11f);
            tvStale.setPadding(host.dp(6), host.dp(2), host.dp(2), host.dp(2));
            tvStale.setOnClickListener(v -> host.confirmAndMarkMemoryCardStale(card, !card.stale));
            foot.addView(tvStale);
            mc.addView(foot);
            host.drawerMemList.addView(mc);
        }
        if (shownMem == 0) {
            TextView tvEmpty = new TextView(host);
            tvEmpty.setText(q.isEmpty() ? "聊得多了，我会把你常说的习惯记在这里" : "没有找到匹配的记忆");
            tvEmpty.setTextColor(textMuted);
            tvEmpty.setTextSize(12f);
            tvEmpty.setPadding(host.dp(4), host.dp(4), host.dp(4), host.dp(4));
            host.drawerMemList.addView(tvEmpty);
        }

        // 3. 以前聊过
        host.drawerHistoryList.removeAllViews();
        HarnessSessionStore.SessionMeta active = HarnessSessionStore.ensureActiveSession(host);
        List<HarnessSessionStore.SessionMeta> sessions = HarnessSessionStore.listSessions(host);
        long nowMs = System.currentTimeMillis();
        String lastGroup = "";
        int shownSessions = 0;
        for (HarnessSessionStore.SessionMeta s : sessions) {
            if (s == null) continue;
            String title = (s.title != null && !s.title.trim().isEmpty())
                    ? s.title.trim()
                    : HarnessSessionStore.DEFAULT_SESSION_TITLE;
            if (!q.isEmpty() && !HarnessSessionStore.matchesQuery(host, s, q)) continue;
            shownSessions++;
            String grp = formatSessionDateGroup(s.updatedAt > 0 ? s.updatedAt : s.createdAt, nowMs);
            if (!grp.equals(lastGroup)) {
                lastGroup = grp;
                TextView tvGrp = new TextView(host);
                tvGrp.setText(grp);
                tvGrp.setTextColor(textMuted);
                tvGrp.setTextSize(11f);
                tvGrp.setPadding(host.dp(6), host.dp(6), host.dp(4), host.dp(2));
                host.drawerHistoryList.addView(tvGrp);
            }
            boolean isActive = active != null && s.id.equals(active.id);
            TextView tvItem = new TextView(host);
            tvItem.setText(title);
            tvItem.setTextColor(isActive ? textPrimary : textSub);
            tvItem.setTextSize(13f);
            tvItem.setTypeface(null, isActive ? Typeface.BOLD : Typeface.NORMAL);
            tvItem.setSingleLine(true);
            tvItem.setEllipsize(TextUtils.TruncateAt.END);
            tvItem.setPadding(host.dp(10), host.dp(8), host.dp(10), host.dp(8));
            if (isActive) {
                GradientDrawable abg = new GradientDrawable();
                abg.setColor(bgColor);
                abg.setStroke(Math.max(1, host.dp(1) / 2), borderColor);
                abg.setCornerRadius(host.dp(10));
                tvItem.setBackground(abg);
            }
            tvItem.setOnClickListener(v -> {
                if (CommandCoordinator.isAgentLoopRunning()) {
                    host.toast("当前有任务执行中，请稍候");
                    return;
                }
                HarnessSessionStore.switchSession(host, s.id);
                CommandCoordinator.reloadActiveSessionIntoMemory(host);
                host.rightPreviewOpen = false;
                host.activeTab = "chat";
                closeMobileDrawer();
                host.applySplitPaneLayout(false);
                host.renderActiveHarnessTimeline();
                refreshDrawerData();
            });
            tvItem.setOnLongClickListener(v -> {
                host.openSessionManagerDialog();
                return true;
            });
            host.drawerHistoryList.addView(tvItem);
        }
        if (shownSessions == 0 && !q.isEmpty()) {
            TextView tvAskAi = new TextView(host);
            tvAskAi.setText("没翻到？点这里让助理帮你找「" + host.drawerSearchQuery + "」");
            tvAskAi.setTextColor(textPrimary);
            tvAskAi.setTextSize(12.5f);
            tvAskAi.setPadding(host.dp(8), host.dp(8), host.dp(8), host.dp(8));
            tvAskAi.setOnClickListener(v -> {
                String term = host.drawerSearchQuery;
                closeMobileDrawer();
                CommandCoordinator.dispatchAsync(host, "帮我从记忆和历史记录里找一下关于：" + term, false);
            });
            host.drawerHistoryList.addView(tvAskAi);
        }
    }

    static String formatSessionDateGroup(long tsMs, long nowMs) {
        if (tsMs <= 0L) return "今天";
        long dayMs = 24L * 3600_000L;
        long todayStart = nowMs - (nowMs % dayMs);
        if (tsMs >= todayStart) return "今天";
        if (tsMs >= todayStart - dayMs) return "昨天";
        return "更早";
    }

    void toggleMobileDrawer() {
        if (host.isDualPaneActive()) return;
        if (host.mobileDrawerOpen) closeMobileDrawer();
        else openMobileDrawer();
    }

    void openMobileDrawer() {
        if (host.isDualPaneActive() || host.mobileDrawerHost == null || host.drawerScrim == null) return;
        host.mountDrawerIntoHost(host.mobileDrawerHost);
        refreshDrawerData();
        host.syncRemoteMemoryCardsAsync();
        host.mobileDrawerOpen = true;
        host.syncDrawerOpenToHarnessShell(true);
        host.drawerScrim.setVisibility(View.VISIBLE);
        host.drawerScrim.setAlpha(0f);
        host.drawerScrim.animate().alpha(1f).setDuration(200).start();

        host.mobileDrawerHost.setVisibility(View.VISIBLE);
        int width = host.dp(308);
        host.mobileDrawerHost.setTranslationX(-width);
        host.mobileDrawerHost.animate().translationX(0f).setDuration(220).start();
    }

    void closeMobileDrawer() {
        if (!host.mobileDrawerOpen) return;
        host.mobileDrawerOpen = false;
        host.syncDrawerOpenToHarnessShell(false);
        if (host.drawerScrim != null) {
            host.drawerScrim.animate().alpha(0f).setDuration(180)
                    .withEndAction(() -> {
                        if (!host.mobileDrawerOpen && host.drawerScrim != null) {
                            host.drawerScrim.setVisibility(View.GONE);
                        }
                    }).start();
        }
        if (host.mobileDrawerHost != null) {
            int width = host.mobileDrawerHost.getWidth() > 0 ? host.mobileDrawerHost.getWidth() : host.dp(308);
            host.mobileDrawerHost.animate().translationX(-width).setDuration(190)
                    .withEndAction(() -> {
                        if (!host.mobileDrawerOpen && host.mobileDrawerHost != null) {
                            host.mobileDrawerHost.setVisibility(View.GONE);
                        }
                    }).start();
        }
    }
}
