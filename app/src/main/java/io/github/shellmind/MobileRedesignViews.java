package io.github.shellmind;

import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * ShellMind v4.3.0 旗舰 4-Tab 视觉与页面组装器（暖纸白 × 森林青，与桌面外骨骼 100% 同血脉）：
 * - 负责底部 4-Tab 导航栏（助理 / 群聊 / 百宝箱 / 我的）；
 * - 负责助理首屏「后台隐身副屏状态微卡」与「底栏 4 颗高频快捷胶囊」；
 * - 负责「群聊」三层分层页（全员活跃大群 + 项目小群 + 电脑原会话直聊与回信箱）；
 * - 负责「百宝箱」两区能力页（6 项手机独立独门能力 + 3 项电脑外骨骼加分项）；
 * - 负责「我的」4 卡片系统控制台（全部直通 MainActivity 原有真实弹窗逻辑）。
 */
final class MobileRedesignViews {

    static final String TAB_ASSISTANT = "assistant";
    static final String TAB_ROOMS = "rooms";
    static final String TAB_TOOLBOX = "toolbox";
    static final String TAB_ME = "me";

    static final String[] NAV_TAB_IDS = {
            TAB_ASSISTANT, TAB_ROOMS, TAB_TOOLBOX, TAB_ME
    };
    static final String[] NAV_TAB_LABELS = {
            "助理", "群聊", "百宝箱", "我的"
    };
    static final MonoIcons.Icon[] NAV_TAB_ICONS = {
            MonoIcons.Icon.CHAT_BUBBLE,
            MonoIcons.Icon.USERS_GROUP,
            MonoIcons.Icon.TOOLBOX,
            MonoIcons.Icon.USER_CIRCLE
    };

    static final String ROOMS_SEG_GROUPS = "groups";
    static final String ROOMS_SEG_DIRECT = "direct";
    static final String ROOMS_SEG_GROUPS_LABEL = "大群与项目小群";
    static final String ROOMS_SEG_DIRECT_LABEL = "电脑原会话直聊";
    static final String ROOMS_ALL_GROUP_TITLE = "全员活跃大群";
    static final String ROOMS_OFFLINE_HINT = "连上电脑即可把 Codex / 反重力 / DSH 拉进大群，也可先用本地助理聊";

    static final String[] DIRECT_HOST_IDS = {"codex", "antigravity", "dsh"};
    static final String[] DIRECT_HOST_LABELS = {"Codex", "反重力", "DSH"};
    static final int DEFAULT_DIRECT_TARGETS_COLLAPSED = 12;

    static final String[] ASSISTANT_QUICK_CHIPS = {
            "离线拍照识字",
            "取件码备忘",
            "隐私隐身",
            "照上次的来"
    };

    static final String[] TOOLBOX_PHONE_TITLES = {
            "后台隐身副屏",
            "悬浮随叫胶囊",
            "离线中文识字",
            "隐私隐身护盾",
            "取件码与备忘",
            "习惯与「照上次」"
    };

    static final String[] TOOLBOX_DAILY_TOOL_TITLES = {
            "通知摘要与定时",
            "一键快捷语"
    };

    static final String[] TOOLBOX_PC_BONUS_TITLES = {
            "电脑文件与 PDF 直看",
            "电脑进度汇报与原会话回信",
            "扫码连接电脑 / 远程中转"
    };

    static final String[] ME_CARD_TITLES = {
            "手机独立大脑与模型",
            "后台副屏与无线唤醒",
            "电脑外骨骼连接（加分项）",
            "软件更新、备份与体检"
    };

    static final String ROUTE_LOCAL_ONLY = "local_only";
    static final String ROUTE_AUTO = "auto";
    static final String ROUTE_PREFER_EXO = "prefer_exo";

    static final String[][] ROUTE_MODE_OPTIONS = {
            {ROUTE_LOCAL_ONLY, "仅手机（local_only）"},
            {ROUTE_AUTO, "智能协同·优先手机（auto）"},
            {ROUTE_PREFER_EXO, "优先电脑（prefer_exo）"}
    };

    private static final Pattern BUILD_HASH_SUFFIX_PATTERN = Pattern.compile(
            "(?i)(?:\\+[a-z0-9._-]{4,}|[-.]?(?:sha|git|build|commit)[._-]?[0-9a-f]{6,}|-[0-9a-f]{7,})$");
    private static final Pattern TRAILING_SHORT_HEX_TAG_PATTERN = Pattern.compile(
            "(?i)\\s+#[0-9a-f]{4,8}$");

    /** 面向 4-Tab 页面的电脑名净化：剥离 #XXXXXX 十六进制指纹，多台同名自动附加简洁序号。 */
    static String sanitizePcDisplayName(Context ctx, String rawName, String fallback) {
        ExoHostProfileStore.HostProfile active = ctx != null ? ExoHostProfileStore.getActiveHost(ctx) : null;
        List<ExoHostProfileStore.HostProfile> saved = ctx != null ? ExoHostProfileStore.listHosts(ctx) : Collections.emptyList();
        return sanitizePcDisplayName(rawName, saved, active, fallback);
    }

    static String sanitizePcDisplayName(
            String rawName,
            List<ExoHostProfileStore.HostProfile> savedHosts,
            ExoHostProfileStore.HostProfile activeHost,
            String fallback
    ) {
        String stripped = ExoHostProfileStore.stripHexFingerprintPrefix(rawName);
        if (!stripped.isEmpty()) {
            stripped = DualSpeedGroupTimelineView.cleanHumanParticipantName(stripped);
        }
        if (activeHost != null) {
            String humanActive = activeHost.humanDisplayName(savedHosts);
            if (stripped.isEmpty() || stripped.equalsIgnoreCase(activeHost.displayName())) {
                return humanActive;
            }
        }
        if (!stripped.isEmpty() && !DualSpeedGroupTimelineView.isSystemGeneratedCode(stripped)) {
            return stripped;
        }
        return fallback != null ? fallback : ExoHostProfileStore.DEFAULT_HOST_NAME;
    }

    /** 面向 4-Tab 群聊列表的群名称净化：优先展示可读标题，绝不裸露 group-xxxx / room-xxxx / #xxxxxxxx。 */
    static String sanitizeRoomTitle(ProjectRoomClient.Project project) {
        if (project == null) return "未命名话题群";
        return sanitizeRoomTitle(project.title, project.dir);
    }

    static String sanitizeRoomTitle(String rawTitle, String workspaceDir) {
        String dir = workspaceDir == null ? "" : workspaceDir.trim();
        if ("@all".equals(dir)) return ROOMS_ALL_GROUP_TITLE;
        String cleaned = DualSpeedGroupTimelineView.cleanHumanParticipantName(rawTitle);
        if (!cleaned.isEmpty()) return cleaned;
        String normDir = dir.replace('\\', '/');
        while (normDir.endsWith("/") && normDir.length() > 1) {
            normDir = normDir.substring(0, normDir.length() - 1);
        }
        int slash = normDir.lastIndexOf('/');
        String leaf = slash >= 0 ? normDir.substring(slash + 1) : normDir;
        String cleanedLeaf = DualSpeedGroupTimelineView.cleanHumanParticipantName(leaf);
        return cleanedLeaf.isEmpty() ? "未命名话题群" : cleanedLeaf;
    }

    /** 面向 4-Tab 直聊列表的会话标题净化：剥离短 UUID 与短十六进制 #xxxx 尾缀。 */
    static String sanitizeDirectTargetTitle(RemoteCodexChat.Target target) {
        if (target == null) return "电脑对话";
        String raw = target.title != null ? target.title.trim() : "";
        String cleaned = DualSpeedGroupTimelineView.cleanHumanParticipantName(raw);
        if (!cleaned.isEmpty()) {
            cleaned = TRAILING_SHORT_HEX_TAG_PATTERN.matcher(cleaned).replaceFirst("").trim();
        }
        if (!cleaned.isEmpty() && !DualSpeedGroupTimelineView.isSystemGeneratedCode(cleaned)) {
            return cleaned;
        }
        String host = target.hostName();
        return (host == null || host.trim().isEmpty()) ? "电脑对话" : (host.trim() + " 对话");
    }

    /** 面向 4-Tab 直聊列表的副标题净化：清除可能混入的系统编码与短 UUID 尾巴。 */
    static String sanitizeDirectTargetSubtitle(RemoteCodexChat.Target target) {
        if (target == null) return "";
        return sanitizeInlineMetadataLine(target.subtitle());
    }

    static String sanitizeInlineMetadataLine(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String[] parts = raw.split("\\s*·\\s*");
        StringBuilder out = new StringBuilder();
        for (String part : parts) {
            String p = part == null ? "" : part.trim();
            if (p.isEmpty()) continue;
            if (DualSpeedGroupTimelineView.isSystemGeneratedCode(p)) continue;
            String cleaned = sanitizeVersionLabel(DualSpeedGroupTimelineView.cleanHumanParticipantName(p));
            if (cleaned.isEmpty()) continue;
            if (out.length() > 0) out.append(" · ");
            out.append(cleaned);
        }
        return out.toString();
    }

    /** 清理版本号展示中附带的构建散列（如 4.4.0+g8a7b6c5d -> 4.4.0）。 */
    static String sanitizeVersionLabel(String rawVersion) {
        if (rawVersion == null) return "";
        String s = rawVersion.trim();
        if (s.isEmpty()) return "";
        String cleaned = BUILD_HASH_SUFFIX_PATTERN.matcher(s).replaceFirst("").trim();
        return cleaned.isEmpty() ? s : cleaned;
    }

    private MobileRedesignViews() {}

    static String normalizeRouteModeKey(String raw) {
        if (raw == null) return ROUTE_AUTO;
        String low = raw.trim().toLowerCase(Locale.ROOT);
        if (ROUTE_LOCAL_ONLY.equals(low)) return ROUTE_LOCAL_ONLY;
        if (ROUTE_PREFER_EXO.equals(low) || "desktop_first".equals(low)) return ROUTE_PREFER_EXO;
        return ROUTE_AUTO;
    }

    static String formatRouteModeLabel(String raw) {
        String norm = normalizeRouteModeKey(raw);
        for (String[] opt : ROUTE_MODE_OPTIONS) {
            if (opt[0].equals(norm)) return opt[1];
        }
        return ROUTE_MODE_OPTIONS[1][1];
    }

    static String formatRouteModeShortLabel(String raw) {
        String norm = normalizeRouteModeKey(raw);
        if (ROUTE_LOCAL_ONLY.equals(norm)) return "仅手机";
        if (ROUTE_PREFER_EXO.equals(norm)) return "优先电脑";
        return "智能协同·优先手机";
    }

    static String formatTtsModeLabel(String raw) {
        String norm = raw == null ? ConfigManager.TTS_OFF : raw.trim().toUpperCase(Locale.ROOT);
        if (ConfigManager.TTS_HEADSET_ONLY.equals(norm)) return "仅耳机播报";
        if (ConfigManager.TTS_VOICE_WAKE_ONLY.equals(norm)) return "语音唤醒时";
        if (ConfigManager.TTS_ALWAYS.equals(norm)) return "始终播报";
        return "关闭";
    }

    static boolean isTtsEnabledMode(String raw) {
        String norm = raw == null ? ConfigManager.TTS_OFF : raw.trim().toUpperCase(Locale.ROOT);
        return !ConfigManager.TTS_OFF.equals(norm);
    }

    static String normalizeNavTab(String raw) {
        if (raw == null) return TAB_ASSISTANT;
        String low = raw.trim().toLowerCase(Locale.ROOT);
        if (TAB_ROOMS.equals(low) || "room".equals(low) || "group".equals(low)) return TAB_ROOMS;
        if (TAB_TOOLBOX.equals(low) || "tools".equals(low) || "box".equals(low)) return TAB_TOOLBOX;
        if (TAB_ME.equals(low) || "mine".equals(low) || "profile".equals(low) || "settings".equals(low)) return TAB_ME;
        return TAB_ASSISTANT;
    }

    static String resolveTopBarTitle(String tabId) {
        String norm = normalizeNavTab(tabId);
        if (TAB_ROOMS.equals(norm)) return "群聊与原会话";
        if (TAB_TOOLBOX.equals(norm)) return "随身百宝箱";
        if (TAB_ME.equals(norm)) return "我与设备";
        return "随身助理";
    }

    static boolean shouldShowBgStealthMicroCard(boolean hubAlive, boolean bgDisplayReady, boolean bgTaskActive) {
        return hubAlive || bgDisplayReady || bgTaskActive;
    }

    static String buildBgStealthTitle(boolean bgTaskActive) {
        return bgTaskActive ? "后台隐身副屏执行中（纯 4G · 不抢主屏）" : "后台隐身副屏运行中（纯 4G · 不抢主屏）";
    }

    static String resolveDirectHostLabel(String hostId) {
        if ("antigravity".equals(hostId)) return "反重力";
        if ("dsh".equals(hostId)) return "DSH";
        return "Codex";
    }

    static final class UiStateSnapshot {
        ThemeManager theme;
        ConnectionStateEngine.Snapshot connSnap;
        boolean hubAlive;
        boolean bgTaskActive;
        boolean overlayShowing;
        boolean overlayPermGranted;
        boolean manualStealthActive;
        boolean autoStealthEnabled;
        boolean localModelConfigured;
        String localModelLabel = "手机独立模型";
        boolean pcConnected;
        boolean hasSavedPc;
        String pcDisplayName = "";
        String pcChannelLabel = "";
        int activePocketCount;
        int activeScheduledTaskCount;
        int quickSceneCount;
        int memoryCardCount;
        int auditLogCount;
        String themeModeDesc = "跟随系统";
        String versionName = BuildConfig.VERSION_NAME;
        int versionCode = BuildConfig.VERSION_CODE;
        String activeRoomsSegment = ROOMS_SEG_GROUPS;
        String activeDirectHostId = "codex";
        boolean roomsLoading;
        String roomsError = "";
        List<ProjectRoomClient.Project> roomProjects = Collections.emptyList();
        boolean directTargetsLoading;
        boolean directTargetsExpanded;
        String directTargetsError = "";
        List<RemoteCodexChat.Target> directTargets = Collections.emptyList();
        List<ExoRemoteClient.AgentHostInfo> liveEngineHosts = Collections.emptyList();
        boolean developerModeEnabled;
        PairedUpdate.Manifest availablePairedUpdate;
        String pinnedRemoteLabel = "";
        boolean fullAccessModeEnabled;
        String exoRouteMode = ROUTE_AUTO;
        String ttsMode = ConfigManager.TTS_OFF;
    }

    interface Callbacks {
        void onSelectNavTab(String tabId);
        void onBgStealthTrial();
        void onBgStealthPause();
        void onQuickChipOcr();
        void onQuickChipPocket();
        void onQuickChipPrivacy();
        void onQuickChipRepeatLast();
        void onRoomsSegmentChanged(String segment);
        void onDirectHostSelected(String hostId);
        void onRefreshRoomsData();
        void onOpenAllRoom();
        void onOpenProjectRoom(ProjectRoomClient.Project project);
        void onOpenDirectConversation(String hostId, RemoteCodexChat.Target target);
        default void onToggleExpandDirectTargets() {}
        void onOpenTurnReplyInbox();
        void onToggleFloatingCapsule();
        default void onOpenNotificationHubAndScheduler() {}
        default void onOpenQuickScenes() {}
        void onOpenMemoryManager();
        void onOpenDesktopFiles();
        void onOpenDesktopReports();
        void onOpenPairConnect();
        void onOpenModelAndApi();
        void onOpenHostSwitcher();
        void onOpenAboutAndUpdate();
        default void onOpenDeveloperOptions() {}
        void onCheckPairedUpdateDirect();
        void onTriggerAvailablePairedUpdate(PairedUpdate.Manifest manifest);
        void onOpenBackupManage();
        void onOpenDeviceHealth();
        void onOpenAuditLogs();
        void onOpenSettingsDialog();
        void onOpenExternalWebBookmark();
        void onToggleLightDark();
        default void onToggleAccessMode(boolean enableFullAccess) {}
        default void onSelectExoRouteMode(String routeMode) {}
        default void onSelectTtsMode(String ttsMode) {}
    }

    private static final class CallbackSlot {
        Callbacks current;
    }

    private static final class BottomNavBarHolder {
        final FrameLayout[] iconWraps = new FrameLayout[NAV_TAB_IDS.length];
        final ImageView[] icons = new ImageView[NAV_TAB_IDS.length];
        final TextView[] labels = new TextView[NAV_TAB_IDS.length];
        final CallbackSlot cbSlot = new CallbackSlot();
        String lastActiveTab = "";
        String lastThemeKey = "";
    }

    private static final class BgStealthCardHolder {
        final LinearLayout card;
        final TextView tvTitle;
        final TextView btnTrial;
        final TextView btnPause;
        final CallbackSlot cbSlot = new CallbackSlot();
        boolean lastBgTaskActive;
        String lastThemeKey = "";

        BgStealthCardHolder(LinearLayout card, TextView tvTitle, TextView btnTrial, TextView btnPause) {
            this.card = card;
            this.tvTitle = tvTitle;
            this.btnTrial = btnTrial;
            this.btnPause = btnPause;
        }
    }

    private static final class QuickChipsHolder {
        final LinearLayout chipPocket;
        final ImageView ivPocket;
        final TextView tvPocket;
        final LinearLayout chipStealth;
        final ImageView ivStealth;
        final TextView tvStealth;
        final CallbackSlot cbSlot = new CallbackSlot();
        int lastPocketCount = -1;
        boolean lastStealthActive;
        String lastThemeKey = "";

        QuickChipsHolder(
                LinearLayout chipPocket, ImageView ivPocket, TextView tvPocket,
                LinearLayout chipStealth, ImageView ivStealth, TextView tvStealth
        ) {
            this.chipPocket = chipPocket;
            this.ivPocket = ivPocket;
            this.tvPocket = tvPocket;
            this.chipStealth = chipStealth;
            this.ivStealth = ivStealth;
            this.tvStealth = tvStealth;
        }
    }

    private static final class PageRenderCache {
        final CallbackSlot cbSlot = new CallbackSlot();
        String lastSignature = "";
    }

    private static String themeSignature(ThemeManager t) {
        if (t == null) return "";
        return (t.isDark ? "D|" : "L|") + t.bg + "|" + t.surface + "|" + t.accent + "|" + t.border + "|" + t.fontScale;
    }

    static String computeRoomsPageSignature(UiStateSnapshot st) {
        if (st == null) return "";
        StringBuilder sb = new StringBuilder(160);
        sb.append(themeSignature(st.theme)).append('|')
                .append(st.activeRoomsSegment).append('|')
                .append(st.activeDirectHostId).append('|')
                .append(st.pcConnected).append('|')
                .append(st.hasSavedPc).append('|')
                .append(st.pcDisplayName).append('|')
                .append(st.roomsLoading).append('|')
                .append(st.roomsError).append('|')
                .append(st.directTargetsLoading).append('|')
                .append(st.directTargetsExpanded).append('|')
                .append(st.directTargetsError).append('|');
        if (st.liveEngineHosts != null) {
            sb.append("H").append(st.liveEngineHosts.size()).append(':');
            for (ExoRemoteClient.AgentHostInfo h : st.liveEngineHosts) {
                if (h != null) sb.append(h.hostId).append('=').append(h.hostName).append(',');
            }
        }
        if (st.roomProjects != null) {
            sb.append("|P").append(st.roomProjects.size()).append(':');
            for (ProjectRoomClient.Project p : st.roomProjects) {
                if (p != null) sb.append(p.dir).append('#').append(p.title).append('#').append(p.active).append(',');
            }
        }
        if (st.directTargets != null) {
            sb.append("|T").append(st.directTargets.size()).append(':');
            for (RemoteCodexChat.Target t : st.directTargets) {
                if (t != null) {
                    sb.append(t.hostId).append('/').append(t.session).append('#')
                            .append(t.title).append('#').append(t.isRunning()).append(',');
                }
            }
        }
        return sb.toString();
    }

    static String computeToolboxPageSignature(UiStateSnapshot st) {
        if (st == null) return "";
        boolean bgReady = st.hubAlive || (st.connSnap != null && st.connSnap.bgDisplayReady);
        return themeSignature(st.theme) + "|"
                + bgReady + "|" + st.overlayShowing + "|" + st.overlayPermGranted + "|"
                + st.manualStealthActive + "|" + st.autoStealthEnabled + "|"
                + st.activePocketCount + "|" + st.activeScheduledTaskCount + "|"
                + st.quickSceneCount + "|" + st.memoryCardCount + "|"
                + st.pcConnected + "|" + st.hasSavedPc + "|"
                + st.pcDisplayName + "|" + st.pcChannelLabel;
    }

    static String computeMePageSignature(UiStateSnapshot st) {
        if (st == null) return "";
        boolean bgReady = st.hubAlive || (st.connSnap != null && st.connSnap.bgDisplayReady);
        String updateId = st.availablePairedUpdate != null ? st.availablePairedUpdate.identity() : "";
        return themeSignature(st.theme) + "|"
                + st.versionName + "|" + st.versionCode + "|"
                + st.localModelConfigured + "|" + st.localModelLabel + "|"
                + normalizeRouteModeKey(st.exoRouteMode) + "|" + formatTtsModeLabel(st.ttsMode) + "|"
                + bgReady + "|" + st.manualStealthActive + "|" + st.fullAccessModeEnabled + "|"
                + st.pcConnected + "|" + st.hasSavedPc + "|" + st.pcDisplayName + "|" + st.pcChannelLabel + "|"
                + st.developerModeEnabled + "|" + updateId + "|"
                + st.auditLogCount + "|" + st.themeModeDesc;
    }

    // ==================== 1. 底部固定 4-Tab 导航栏 ====================

    static void renderBottomNavBar(
            Context ctx,
            LinearLayout bar,
            ThemeManager theme,
            String activeTab,
            Callbacks cb
    ) {
        if (ctx == null || bar == null || theme == null) return;
        String normActive = normalizeNavTab(activeTab);
        String themeKey = themeSignature(theme);
        int activeColor = c(theme.accent);
        int activePillBg = c(theme.accentSoftHex());
        int inactiveColor = c(theme.textSecondary);

        Object existingTag = bar.getTag();
        if (existingTag instanceof BottomNavBarHolder && bar.getChildCount() == NAV_TAB_IDS.length) {
            BottomNavBarHolder holder = (BottomNavBarHolder) existingTag;
            holder.cbSlot.current = cb;
            if (normActive.equals(holder.lastActiveTab) && themeKey.equals(holder.lastThemeKey)) {
                return;
            }
            bar.setBackgroundColor(c(theme.surface));
            for (int i = 0; i < NAV_TAB_IDS.length; i++) {
                boolean selected = NAV_TAB_IDS[i].equals(normActive);
                if (selected) {
                    GradientDrawable pill = new GradientDrawable();
                    pill.setColor(activePillBg);
                    pill.setCornerRadius(dp(ctx, 99));
                    holder.iconWraps[i].setBackground(pill);
                } else {
                    holder.iconWraps[i].setBackground(null);
                }
                holder.icons[i].setImageDrawable(
                        MonoIcons.create(ctx, NAV_TAB_ICONS[i], 19, selected ? activeColor : inactiveColor));
                holder.labels[i].setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
                holder.labels[i].setTextColor(selected ? activeColor : inactiveColor);
            }
            holder.lastActiveTab = normActive;
            holder.lastThemeKey = themeKey;
            return;
        }

        BottomNavBarHolder holder = new BottomNavBarHolder();
        holder.cbSlot.current = cb;
        bar.removeAllViews();
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setBaselineAligned(false);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(c(theme.surface));
        bar.setMinimumHeight(dp(ctx, 56));
        bar.setPadding(dp(ctx, 8), dp(ctx, 5), dp(ctx, 8), dp(ctx, 6));

        for (int i = 0; i < NAV_TAB_IDS.length; i++) {
            final String tabId = NAV_TAB_IDS[i];
            boolean selected = tabId.equals(normActive);

            LinearLayout item = new LinearLayout(ctx);
            item.setOrientation(LinearLayout.VERTICAL);
            item.setGravity(Gravity.CENTER);
            item.setClickable(true);
            item.setFocusable(true);
            item.setPadding(dp(ctx, 4), dp(ctx, 3), dp(ctx, 4), dp(ctx, 2));
            item.setContentDescription(NAV_TAB_LABELS[i]);

            FrameLayout iconWrap = new FrameLayout(ctx);
            iconWrap.setPadding(dp(ctx, 14), dp(ctx, 4), dp(ctx, 14), dp(ctx, 4));
            if (selected) {
                GradientDrawable pill = new GradientDrawable();
                pill.setColor(activePillBg);
                pill.setCornerRadius(dp(ctx, 99));
                iconWrap.setBackground(pill);
            }
            ImageView iv = new ImageView(ctx);
            iv.setImageDrawable(MonoIcons.create(ctx, NAV_TAB_ICONS[i], 19, selected ? activeColor : inactiveColor));
            iconWrap.addView(iv, new FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
            item.addView(iconWrap, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            TextView tv = new TextView(ctx);
            tv.setText(NAV_TAB_LABELS[i]);
            tv.setTextSize(11f);
            tv.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
            tv.setTextColor(selected ? activeColor : inactiveColor);
            tv.setSingleLine(true);
            tv.setIncludeFontPadding(false);
            tv.setPadding(0, dp(ctx, 3), 0, 0);
            item.addView(tv, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));

            item.setOnClickListener(v -> {
                Callbacks cur = holder.cbSlot.current;
                if (cur != null) cur.onSelectNavTab(tabId);
            });
            holder.iconWraps[i] = iconWrap;
            holder.icons[i] = iv;
            holder.labels[i] = tv;
            bar.addView(item, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        }
        holder.lastActiveTab = normActive;
        holder.lastThemeKey = themeKey;
        bar.setTag(holder);
    }

    // ==================== 2. 助理首屏：云端新版升级微卡 + 后台隐身副屏微卡 + 底栏高频快捷胶囊 ====================

    static boolean shouldShowPairedUpdateBanner(boolean developerModeEnabled, PairedUpdate.Manifest update) {
        return developerModeEnabled && update != null && update.newer();
    }

    static String buildPairedUpdateBannerTitle(PairedUpdate.Manifest update) {
        if (update == null) return "";
        return "电脑已发布开发版 v" + update.name + " · 点此热推静默升级";
    }

    static LinearLayout buildPairedUpdateBannerCard(
            Context ctx,
            ThemeManager t,
            PairedUpdate.Manifest update,
            Callbacks cb
    ) {
        LinearLayout card = makeCardBox(ctx, t, t.accentSoftHex(), t.accent, 14);
        card.setPadding(dp(ctx, 13), dp(ctx, 11), dp(ctx, 12), dp(ctx, 11));
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(v -> {
            if (cb != null) cb.onTriggerAvailablePairedUpdate(update);
        });

        LinearLayout row = hRow(ctx);
        View dot = new View(ctx);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(c(ThemeManager.SEMANTIC_GREEN));
        dot.setBackground(dotBg);
        int dotPx = dp(ctx, 8);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotPx, dotPx);
        dotLp.setMarginEnd(dp(ctx, 8));
        row.addView(dot, dotLp);

        LinearLayout col = vCol(ctx);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView tvTitle = text(ctx, buildPairedUpdateBannerTitle(update), 13.2f, true, t.accentTextHex());
        tvTitle.setMaxLines(2);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tvTitle);

        String sub = sanitizeInlineMetadataLine(update.summary()) + " · 加密直下，保留全部数据";
        TextView tvSub = text(ctx, sub, 11.4f, false, t.textSecondary);
        tvSub.setPadding(0, dp(ctx, 2), 0, 0);
        tvSub.setSingleLine(true);
        tvSub.setEllipsize(TextUtils.TruncateAt.END);
        col.addView(tvSub);
        row.addView(col);

        TextView btnGo = makeMiniPill(ctx, "立即升级", t.primaryBtnBg, t.primaryBtnFg, null);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bLp.setMarginStart(dp(ctx, 8));
        btnGo.setOnClickListener(v -> {
            if (cb != null) cb.onTriggerAvailablePairedUpdate(update);
        });
        row.addView(btnGo, bLp);
        card.addView(row);
        return card;
    }

    static void renderPairedUpdateBanner(
            Context ctx,
            LinearLayout host,
            UiStateSnapshot st,
            Callbacks cb
    ) {
        if (ctx == null || host == null || st == null || st.theme == null) return;
        if (!shouldShowPairedUpdateBanner(st.developerModeEnabled, st.availablePairedUpdate)) {
            if (host.getVisibility() != View.GONE || host.getChildCount() > 0) {
                host.removeAllViews();
                host.setVisibility(View.GONE);
                host.setTag(null);
            }
            return;
        }
        String sig = themeSignature(st.theme) + "|" + st.availablePairedUpdate.identity();
        if (sig.equals(host.getTag()) && host.getVisibility() == View.VISIBLE && host.getChildCount() > 0) {
            return;
        }
        host.removeAllViews();
        host.setVisibility(View.VISIBLE);
        LinearLayout card = buildPairedUpdateBannerCard(ctx, st.theme, st.availablePairedUpdate, cb);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 2);
        card.setLayoutParams(lp);
        host.addView(card);
        host.setTag(sig);
    }

    static void renderBgStealthMicroCard(
            Context ctx,
            LinearLayout host,
            UiStateSnapshot st,
            Callbacks cb
    ) {
        if (ctx == null || host == null || st == null || st.theme == null) return;
        boolean ready = st.connSnap != null && st.connSnap.bgDisplayReady;
        if (!shouldShowBgStealthMicroCard(st.hubAlive, ready, st.bgTaskActive)) {
            if (host.getVisibility() != View.GONE) {
                host.setVisibility(View.GONE);
            }
            return;
        }
        ThemeManager t = st.theme;
        String themeKey = themeSignature(t);
        Object existing = host.getTag();
        if (existing instanceof BgStealthCardHolder && host.getChildCount() > 0) {
            BgStealthCardHolder holder = (BgStealthCardHolder) existing;
            holder.cbSlot.current = cb;
            if (host.getVisibility() != View.VISIBLE) {
                host.setVisibility(View.VISIBLE);
            }
            if (holder.lastBgTaskActive != st.bgTaskActive) {
                holder.tvTitle.setText(buildBgStealthTitle(st.bgTaskActive));
                holder.lastBgTaskActive = st.bgTaskActive;
            }
            if (!themeKey.equals(holder.lastThemeKey)) {
                holder.card.setBackground(roundBox(ctx, t.accentSoftHex(), t.border, 14));
                holder.tvTitle.setTextColor(c(t.accentTextHex()));
                holder.btnTrial.setBackground(roundBox(ctx, t.primaryBtnBg, null, 99));
                holder.btnTrial.setTextColor(c(t.primaryBtnFg));
                holder.btnPause.setBackground(roundBox(ctx, t.surface, t.border, 99));
                holder.btnPause.setTextColor(c(t.textPrimary));
                holder.lastThemeKey = themeKey;
            }
            return;
        }

        host.removeAllViews();
        host.setVisibility(View.VISIBLE);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setBaselineAligned(false);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(dp(ctx, 12), dp(ctx, 9), dp(ctx, 10), dp(ctx, 9));
        card.setBackground(roundBox(ctx, t.accentSoftHex(), t.border, 14));

        View dot = new View(ctx);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(c(ThemeManager.SEMANTIC_GREEN));
        dot.setBackground(dotBg);
        int dotPx = dp(ctx, 7);
        LinearLayout.LayoutParams dotLp = new LinearLayout.LayoutParams(dotPx, dotPx);
        dotLp.setMarginEnd(dp(ctx, 8));
        card.addView(dot, dotLp);

        LinearLayout textCol = new LinearLayout(ctx);
        textCol.setOrientation(LinearLayout.VERTICAL);
        textCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        TextView tvTitle = new TextView(ctx);
        tvTitle.setText(buildBgStealthTitle(st.bgTaskActive));
        tvTitle.setTextColor(c(t.accentTextHex()));
        tvTitle.setTextSize(12.2f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(tvTitle);
        card.addView(textCol);

        TextView btnTrial = makeMiniPill(ctx, "试跑", t.primaryBtnBg, t.primaryBtnFg, null);
        LinearLayout.LayoutParams b1Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        b1Lp.setMarginStart(dp(ctx, 8));
        card.addView(btnTrial, b1Lp);

        TextView btnPause = makeMiniPill(ctx, "暂停", t.surface, t.textPrimary, t.border);
        LinearLayout.LayoutParams b2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        b2Lp.setMarginStart(dp(ctx, 6));
        card.addView(btnPause, b2Lp);

        BgStealthCardHolder holder = new BgStealthCardHolder(card, tvTitle, btnTrial, btnPause);
        holder.cbSlot.current = cb;
        holder.lastBgTaskActive = st.bgTaskActive;
        holder.lastThemeKey = themeKey;
        btnTrial.setOnClickListener(v -> {
            Callbacks cur = holder.cbSlot.current;
            if (cur != null) cur.onBgStealthTrial();
        });
        btnPause.setOnClickListener(v -> {
            Callbacks cur = holder.cbSlot.current;
            if (cur != null) cur.onBgStealthPause();
        });

        host.addView(card, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        host.setTag(holder);
    }

    static void renderQuickActionChipsBar(
            Context ctx,
            LinearLayout host,
            UiStateSnapshot st,
            Callbacks cb
    ) {
        if (ctx == null || host == null || st == null || st.theme == null) return;
        ThemeManager t = st.theme;
        String themeKey = themeSignature(t);
        String pocketLabel = st.activePocketCount > 0
                ? ("取件码备忘 · " + st.activePocketCount)
                : ASSISTANT_QUICK_CHIPS[1];
        String stealthLabel = st.manualStealthActive ? "已隐身 · 恢复" : ASSISTANT_QUICK_CHIPS[2];

        Object existing = host.getTag();
        if (existing instanceof QuickChipsHolder && host.getChildCount() > 0 && themeKey.equals(((QuickChipsHolder) existing).lastThemeKey)) {
            QuickChipsHolder holder = (QuickChipsHolder) existing;
            holder.cbSlot.current = cb;
            if (host.getVisibility() != View.VISIBLE) {
                host.setVisibility(View.VISIBLE);
            }
            if (holder.lastPocketCount != st.activePocketCount) {
                applyQuickChipVisual(ctx, t, holder.chipPocket, holder.ivPocket, holder.tvPocket,
                        MonoIcons.Icon.BOOKMARK, pocketLabel, st.activePocketCount > 0, false);
                holder.lastPocketCount = st.activePocketCount;
            }
            if (holder.lastStealthActive != st.manualStealthActive) {
                applyQuickChipVisual(ctx, t, holder.chipStealth, holder.ivStealth, holder.tvStealth,
                        MonoIcons.Icon.SHIELD, stealthLabel, false, st.manualStealthActive);
                holder.lastStealthActive = st.manualStealthActive;
            }
            return;
        }

        host.removeAllViews();
        host.setVisibility(View.VISIBLE);

        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setOverScrollMode(View.OVER_SCROLL_NEVER);

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setBaselineAligned(false);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(ctx, 12), dp(ctx, 6), dp(ctx, 12), dp(ctx, 4));

        final CallbackSlot cbSlot = new CallbackSlot();
        cbSlot.current = cb;

        LinearLayout chipOcr = makeQuickActionChip(ctx, t, MonoIcons.Icon.CAMERA, ASSISTANT_QUICK_CHIPS[0], false, false,
                v -> { if (cbSlot.current != null) cbSlot.current.onQuickChipOcr(); });
        LinearLayout chipPocket = makeQuickActionChip(ctx, t, MonoIcons.Icon.BOOKMARK, pocketLabel, st.activePocketCount > 0, false,
                v -> { if (cbSlot.current != null) cbSlot.current.onQuickChipPocket(); });
        LinearLayout chipStealth = makeQuickActionChip(ctx, t, MonoIcons.Icon.SHIELD, stealthLabel, false, st.manualStealthActive,
                v -> { if (cbSlot.current != null) cbSlot.current.onQuickChipPrivacy(); });
        LinearLayout chipRepeat = makeQuickActionChip(ctx, t, MonoIcons.Icon.SPARK, ASSISTANT_QUICK_CHIPS[3], false, false,
                v -> { if (cbSlot.current != null) cbSlot.current.onQuickChipRepeatLast(); });

        row.addView(chipOcr);
        row.addView(chipPocket);
        row.addView(chipStealth);
        row.addView(chipRepeat);

        hsv.addView(row, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        host.addView(hsv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        QuickChipsHolder holder = new QuickChipsHolder(
                chipPocket,
                (ImageView) chipPocket.getChildAt(0),
                (TextView) chipPocket.getChildAt(1),
                chipStealth,
                (ImageView) chipStealth.getChildAt(0),
                (TextView) chipStealth.getChildAt(1)
        );
        holder.cbSlot.current = cb;
        holder.lastPocketCount = st.activePocketCount;
        holder.lastStealthActive = st.manualStealthActive;
        holder.lastThemeKey = themeKey;
        // 同步让 4 颗胶囊全部读 holder.cbSlot，后续复用时绝不指向旧回调对象
        chipOcr.setOnClickListener(v -> { if (holder.cbSlot.current != null) holder.cbSlot.current.onQuickChipOcr(); });
        chipPocket.setOnClickListener(v -> { if (holder.cbSlot.current != null) holder.cbSlot.current.onQuickChipPocket(); });
        chipStealth.setOnClickListener(v -> { if (holder.cbSlot.current != null) holder.cbSlot.current.onQuickChipPrivacy(); });
        chipRepeat.setOnClickListener(v -> { if (holder.cbSlot.current != null) holder.cbSlot.current.onQuickChipRepeatLast(); });
        host.setTag(holder);
    }

    private static void applyQuickChipVisual(
            Context ctx,
            ThemeManager t,
            LinearLayout chip,
            ImageView iv,
            TextView tv,
            MonoIcons.Icon icon,
            String label,
            boolean softAccent,
            boolean softAmber
    ) {
        String fillHex = softAmber ? t.amberSoftHex() : (softAccent ? t.accentSoftHex() : t.surface);
        String fgHex = softAmber ? t.amberTextHex() : (softAccent ? t.accentTextHex() : t.textPrimary);
        String strokeHex = (softAmber || softAccent) ? null : t.border;
        chip.setBackground(roundBox(ctx, fillHex, strokeHex, 99));
        iv.setImageDrawable(MonoIcons.create(ctx, icon, 14, c(fgHex)));
        tv.setText(label);
        tv.setTextColor(c(fgHex));
    }

    private static LinearLayout makeQuickActionChip(
            Context ctx,
            ThemeManager t,
            MonoIcons.Icon icon,
            String label,
            boolean softAccent,
            boolean softAmber,
            View.OnClickListener onClick
    ) {
        LinearLayout chip = new LinearLayout(ctx);
        chip.setOrientation(LinearLayout.HORIZONTAL);
        chip.setBaselineAligned(false);
        chip.setGravity(Gravity.CENTER_VERTICAL);
        chip.setClickable(true);
        chip.setFocusable(true);
        chip.setMinimumHeight(dp(ctx, 32));
        chip.setPadding(dp(ctx, 11), dp(ctx, 6), dp(ctx, 12), dp(ctx, 6));

        String fillHex = softAmber ? t.amberSoftHex() : (softAccent ? t.accentSoftHex() : t.surface);
        String fgHex = softAmber ? t.amberTextHex() : (softAccent ? t.accentTextHex() : t.textPrimary);
        String strokeHex = (softAmber || softAccent) ? null : t.border;
        chip.setBackground(roundBox(ctx, fillHex, strokeHex, 99));

        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(MonoIcons.create(ctx, icon, 14, c(fgHex)));
        LinearLayout.LayoutParams ivLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ivLp.setMarginEnd(dp(ctx, 5));
        chip.addView(iv, ivLp);

        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(c(fgHex));
        tv.setTextSize(12f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setSingleLine(true);
        tv.setIncludeFontPadding(false);
        chip.addView(tv);

        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.setMarginEnd(dp(ctx, 7));
        chip.setLayoutParams(lp);
        chip.setOnClickListener(onClick);
        return chip;
    }

    // ==================== 3. Tab 2: 群聊（大群 + 项目小群 + 电脑原会话直聊） ====================

    static void renderRoomsPage(
            Context ctx,
            LinearLayout container,
            UiStateSnapshot st,
            Callbacks cb
    ) {
        if (ctx == null || container == null || st == null || st.theme == null) return;
        String sig = computeRoomsPageSignature(st);
        PageRenderCache cache = container.getTag() instanceof PageRenderCache
                ? (PageRenderCache) container.getTag()
                : new PageRenderCache();
        cache.cbSlot.current = cb;
        if (sig.equals(cache.lastSignature) && container.getChildCount() > 0) {
            return;
        }
        cache.lastSignature = sig;
        container.setTag(cache);
        ThemeManager t = st.theme;
        container.removeAllViews();
        container.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 22));

        // 顶部分段胶囊切换：大群与项目小群 | 电脑原会话直聊
        boolean isGroups = !ROOMS_SEG_DIRECT.equals(st.activeRoomsSegment);
        LinearLayout segBar = new LinearLayout(ctx);
        segBar.setOrientation(LinearLayout.HORIZONTAL);
        segBar.setBaselineAligned(false);
        segBar.setPadding(dp(ctx, 4), dp(ctx, 4), dp(ctx, 4), dp(ctx, 4));
        segBar.setBackground(roundBox(ctx, t.inputBg, t.border, 14));
        LinearLayout.LayoutParams segLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        segLp.bottomMargin = dp(ctx, 14);
        segBar.setLayoutParams(segLp);

        segBar.addView(makeSegmentTab(ctx, t, ROOMS_SEG_GROUPS_LABEL, isGroups,
                v -> { if (cb != null) cb.onRoomsSegmentChanged(ROOMS_SEG_GROUPS); }));
        segBar.addView(makeSegmentTab(ctx, t, ROOMS_SEG_DIRECT_LABEL, !isGroups,
                v -> { if (cb != null) cb.onRoomsSegmentChanged(ROOMS_SEG_DIRECT); }));
        container.addView(segBar);

        if (isGroups) {
            renderRoomsGroupsSection(ctx, container, st, cb);
        } else {
            renderRoomsDirectSection(ctx, container, st, cb);
        }
    }

    private static void renderRoomsGroupsSection(
            Context ctx,
            LinearLayout container,
            UiStateSnapshot st,
            Callbacks cb
    ) {
        ThemeManager t = st.theme;

        // 置顶大卡：全员活跃大群
        LinearLayout hero = makeCardBox(ctx, t, t.surface, t.border, 16);
        hero.setPadding(dp(ctx, 16), dp(ctx, 15), dp(ctx, 16), dp(ctx, 15));
        hero.setClickable(true);
        hero.setFocusable(true);
        hero.setOnClickListener(v -> {
            if (cb != null) {
                if (st.pcConnected) cb.onOpenAllRoom();
                else cb.onOpenPairConnect();
            }
        });

        LinearLayout heroTop = hRow(ctx);
        FrameLayout badge = makeIconBadge(ctx, t.accentSoftHex(), MonoIcons.Icon.USERS_GROUP, t.accentTextHex(), 18, 38);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.setMarginEnd(dp(ctx, 11));
        heroTop.addView(badge, badgeLp);

        LinearLayout titleCol = vCol(ctx);
        titleCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        TextView tvHeroTitle = text(ctx, ROOMS_ALL_GROUP_TITLE, 15.5f, true, t.textPrimary);
        titleCol.addView(tvHeroTitle);
        String heroSub = st.pcConnected
                ? ("已连电脑 " + sanitizePcDisplayName(ctx, st.pcDisplayName, "已配对电脑") + " · 随时把多助手拉进同一房间协作")
                : "连接电脑后一键汇集电脑端在线 AI 成员，查看真实已读回执与群聊记录";
        TextView tvHeroSub = text(ctx, heroSub, 12f, false, t.textSecondary);
        tvHeroSub.setPadding(0, dp(ctx, 3), 0, 0);
        titleCol.addView(tvHeroSub);
        heroTop.addView(titleCol);

        TextView statusTag = makeMiniPill(
                ctx,
                st.pcConnected ? "在线" : "待连接",
                st.pcConnected ? t.accentSoftHex() : t.inputBg,
                st.pcConnected ? t.accentTextHex() : t.textSecondary,
                null);
        heroTop.addView(statusTag);
        hero.addView(heroTop);

        // 成员头像徽章条
        LinearLayout avatarRow = hRow(ctx);
        avatarRow.setPadding(0, dp(ctx, 12), 0, dp(ctx, 2));
        String[] memberLabels = resolveAvatarBadges(st);
        for (int i = 0; i < memberLabels.length; i++) {
            TextView av = new TextView(ctx);
            av.setText(memberLabels[i]);
            av.setTextColor(c(t.accentTextHex()));
            av.setTextSize(11f);
            av.setTypeface(null, Typeface.BOLD);
            av.setGravity(Gravity.CENTER);
            av.setMinWidth(dp(ctx, 26));
            av.setMinHeight(dp(ctx, 26));
            av.setPadding(dp(ctx, 7), dp(ctx, 4), dp(ctx, 7), dp(ctx, 4));
            av.setBackground(roundBox(ctx, t.accentSoftHex(), null, 99));
            LinearLayout.LayoutParams avLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            avLp.setMarginEnd(dp(ctx, 6));
            avatarRow.addView(av, avLp);
        }
        View spacer = new View(ctx);
        avatarRow.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        TextView tvGoAll = text(ctx, st.pcConnected ? "进入大群 ›" : (st.hasSavedPc ? "连接电脑 ›" : "去配对电脑 ›"), 12.5f, true, t.accent);
        avatarRow.addView(tvGoAll);
        hero.addView(avatarRow);
        container.addView(hero);

        // 项目小群小节头
        LinearLayout secRow = hRow(ctx);
        secRow.setPadding(dp(ctx, 2), dp(ctx, 12), dp(ctx, 2), dp(ctx, 8));
        TextView tvSec = text(ctx, "项目与话题小群", 13f, true, t.textSecondary);
        tvSec.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        secRow.addView(tvSec);
        if (st.pcConnected || st.hasSavedPc) {
            TextView tvRefresh = text(ctx, st.roomsLoading ? "同步中…" : "刷新小群", 12.2f, true, t.accent);
            tvRefresh.setPadding(dp(ctx, 8), dp(ctx, 4), dp(ctx, 2), dp(ctx, 4));
            tvRefresh.setOnClickListener(v -> {
                if (cb != null) cb.onRefreshRoomsData();
            });
            secRow.addView(tvRefresh);
        }
        container.addView(secRow);

        if (!st.pcConnected && !st.hasSavedPc) {
            renderRoomsOfflineNoticeCard(ctx, container, st, cb);
            return;
        }

        if (st.roomsLoading && (st.roomProjects == null || st.roomProjects.isEmpty())) {
            LinearLayout loadingCard = makeCardBox(ctx, t, t.surface, t.border, 14);
            loadingCard.addView(text(ctx, "正在从电脑读取项目与话题小群…", 13f, false, t.textSecondary));
            container.addView(loadingCard);
            return;
        }

        int shownProjects = 0;
        if (st.roomProjects != null) {
            for (ProjectRoomClient.Project p : st.roomProjects) {
                if (p == null || "@all".equals(p.dir)) continue;
                shownProjects++;
                LinearLayout rowCard = makeCardBox(ctx, t, t.surface, t.border, 14);
                rowCard.setClickable(true);
                rowCard.setFocusable(true);
                rowCard.setOnClickListener(v -> {
                    if (cb != null) cb.onOpenProjectRoom(p);
                });

                LinearLayout top = hRow(ctx);
                TextView tvName = text(ctx, sanitizeRoomTitle(p), 14.5f, true, t.textPrimary);
                tvName.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                top.addView(tvName);

                if (p.active) {
                    top.addView(makeMiniPill(ctx, "当前项目", t.accentSoftHex(), t.accentTextHex(), null));
                }
                rowCard.addView(top);

                LinearLayout metaRow = hRow(ctx);
                metaRow.setPadding(0, dp(ctx, 5), 0, 0);
                TextView tvMeta = text(ctx, "点击进入项目小群 · 支持 @ 收件人、已读芯片与拉人进群", 11.8f, false, t.textSecondary);
                tvMeta.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                metaRow.addView(tvMeta);
                metaRow.addView(text(ctx, "进入 ›", 12.2f, true, t.accent));
                rowCard.addView(metaRow);

                container.addView(rowCard);
            }
        }

        if (shownProjects == 0) {
            LinearLayout emptyCard = makeCardBox(ctx, t, t.surface, t.border, 14);
            String msg = !st.roomsError.isEmpty()
                    ? st.roomsError
                    : (!st.pcConnected
                            ? ROOMS_OFFLINE_HINT
                            : "当前电脑还没有额外项目小群，可直接点上方「全员活跃大群」开始群聊。");
            emptyCard.addView(text(ctx, msg, 12.8f, false, t.textSecondary));

            LinearLayout actRow = hRow(ctx);
            actRow.setPadding(0, dp(ctx, 10), 0, 0);
            if (!st.pcConnected) {
                Button btnConn = makePillButton(ctx, t, "去连接电脑", true);
                btnConn.setOnClickListener(v -> { if (cb != null) cb.onOpenPairConnect(); });
                actRow.addView(btnConn);
                Button btnLocal = makePillButton(ctx, t, "先用本地助理", false);
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                lLp.setMarginStart(dp(ctx, 8));
                btnLocal.setOnClickListener(v -> { if (cb != null) cb.onSelectNavTab(TAB_ASSISTANT); });
                actRow.addView(btnLocal, lLp);
            } else {
                Button btnRetry = makePillButton(ctx, t, "重新同步小群", false);
                btnRetry.setOnClickListener(v -> { if (cb != null) cb.onRefreshRoomsData(); });
                actRow.addView(btnRetry);
            }
            emptyCard.addView(actRow);
            container.addView(emptyCard);
        }
    }

    private static void renderRoomsOfflineNoticeCard(
            Context ctx,
            LinearLayout container,
            UiStateSnapshot st,
            Callbacks cb
    ) {
        ThemeManager t = st.theme;
        LinearLayout card = makeCardBox(ctx, t, t.surface, t.border, 15);
        card.setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14));

        TextView tvNotice = text(ctx, ROOMS_OFFLINE_HINT, 13.2f, false, t.textPrimary);
        tvNotice.setLineSpacing(dp(ctx, 3), 1.0f);
        card.addView(tvNotice);

        LinearLayout btnRow = hRow(ctx);
        btnRow.setPadding(0, dp(ctx, 12), 0, 0);
        Button btnConnect = makePillButton(ctx, t, "去连接电脑", true);
        btnConnect.setOnClickListener(v -> { if (cb != null) cb.onOpenPairConnect(); });
        btnRow.addView(btnConnect);

        Button btnAssistant = makePillButton(ctx, t, "回到本地助理", false);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        aLp.setMarginStart(dp(ctx, 8));
        btnAssistant.setOnClickListener(v -> { if (cb != null) cb.onSelectNavTab(TAB_ASSISTANT); });
        btnRow.addView(btnAssistant, aLp);
        card.addView(btnRow);
        container.addView(card);
    }

    private static void renderRoomsDirectSection(
            Context ctx,
            LinearLayout container,
            UiStateSnapshot st,
            Callbacks cb
    ) {
        ThemeManager t = st.theme;

        // 1. 原会话回信箱入口卡
        LinearLayout inboxCard = makeCardBox(ctx, t, t.surface, t.border, 14);
        inboxCard.setClickable(true);
        inboxCard.setFocusable(true);
        inboxCard.setOnClickListener(v -> {
            if (cb != null) cb.onOpenTurnReplyInbox();
        });
        LinearLayout inboxRow = hRow(ctx);
        FrameLayout inboxIcon = makeIconBadge(ctx, t.accentSoftHex(), MonoIcons.Icon.BELL, t.accentTextHex(), 16, 36);
        LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        iLp.setMarginEnd(dp(ctx, 10));
        inboxRow.addView(inboxIcon, iLp);

        LinearLayout inboxText = vCol(ctx);
        inboxText.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        inboxText.addView(text(ctx, "原会话回信箱", 14.2f, true, t.textPrimary));
        TextView tvInboxSub = text(ctx, "离开聊天页后按原编号自动查收近 48 小时正式回复", 11.8f, false, t.textSecondary);
        tvInboxSub.setPadding(0, dp(ctx, 2), 0, 0);
        inboxText.addView(tvInboxSub);
        inboxRow.addView(inboxText);
        inboxRow.addView(text(ctx, "查收 ›", 12.5f, true, t.accent));
        inboxCard.addView(inboxRow);
        container.addView(inboxCard);

        // 2. 按软件分段（Codex / 反重力 / DSH）
        LinearLayout hostTabs = hRow(ctx);
        hostTabs.setPadding(0, dp(ctx, 8), 0, dp(ctx, 10));
        String curHostId = st.activeDirectHostId != null ? st.activeDirectHostId : "codex";
        for (int i = 0; i < DIRECT_HOST_IDS.length; i++) {
            final String hId = DIRECT_HOST_IDS[i];
            boolean sel = hId.equals(curHostId);
            TextView pill = new TextView(ctx);
            pill.setText(DIRECT_HOST_LABELS[i]);
            pill.setTextSize(13f);
            pill.setTypeface(null, Typeface.BOLD);
            pill.setGravity(Gravity.CENTER);
            pill.setMinHeight(dp(ctx, 36));
            pill.setPadding(dp(ctx, 12), dp(ctx, 7), dp(ctx, 12), dp(ctx, 7));
            pill.setTextColor(c(sel ? t.primaryBtnFg : t.textPrimary));
            pill.setBackground(roundBox(ctx, sel ? t.primaryBtnBg : t.surface, sel ? null : t.border, 12));
            pill.setOnClickListener(v -> {
                if (cb != null) cb.onDirectHostSelected(hId);
            });
            LinearLayout.LayoutParams hp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) hp.setMarginStart(dp(ctx, 8));
            hostTabs.addView(pill, hp);
        }
        container.addView(hostTabs);

        if (!st.pcConnected && !st.hasSavedPc) {
            renderRoomsOfflineNoticeCard(ctx, container, st, cb);
            return;
        }

        List<RemoteCodexChat.Target> orderedTargets = RemoteCodexChat.sortTargets(st.directTargets);
        int runningTotal = 0;
        for (RemoteCodexChat.Target item : orderedTargets) {
            if (item != null && item.isRunning()) runningTotal++;
        }

        // 操作栏：打开所选软件原会话全屏窗 + 刷新
        LinearLayout directHead = hRow(ctx);
        directHead.setPadding(dp(ctx, 2), 0, dp(ctx, 2), dp(ctx, 8));
        String countText = orderedTargets.isEmpty()
                ? (resolveDirectHostLabel(curHostId) + " 原会话列表")
                : (resolveDirectHostLabel(curHostId) + " 原会话（共 " + orderedTargets.size() + " 个"
                        + (runningTotal > 0 ? (" · " + runningTotal + " 个运行中") : "") + "）");
        TextView tvHostTitle = text(ctx, countText, 13f, true, t.textSecondary);
        tvHostTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        directHead.addView(tvHostTitle);

        TextView tvFullOpen = text(ctx, "全屏打开 ›", 12.2f, true, t.accent);
        tvFullOpen.setPadding(dp(ctx, 8), dp(ctx, 4), dp(ctx, 2), dp(ctx, 4));
        tvFullOpen.setOnClickListener(v -> {
            if (cb != null) cb.onOpenDirectConversation(curHostId, null);
        });
        directHead.addView(tvFullOpen);
        container.addView(directHead);

        if (st.directTargetsLoading && orderedTargets.isEmpty()) {
            LinearLayout loading = makeCardBox(ctx, t, t.surface, t.border, 14);
            loading.addView(text(ctx, "正在从电脑读取 " + resolveDirectHostLabel(curHostId) + " 原会话…", 13f, false, t.textSecondary));
            container.addView(loading);
            return;
        }

        if (!orderedTargets.isEmpty()) {
            int maxShow = st.directTargetsExpanded
                    ? orderedTargets.size()
                    : Math.min(orderedTargets.size(), DEFAULT_DIRECT_TARGETS_COLLAPSED);
            for (int i = 0; i < maxShow; i++) {
                final RemoteCodexChat.Target target = orderedTargets.get(i);
                if (target == null) continue;
                LinearLayout row = makeCardBox(ctx, t, t.surface, target.isRunning() ? t.accent : t.border, 14);
                row.setClickable(true);
                row.setFocusable(true);
                row.setOnClickListener(v -> {
                    if (cb != null) cb.onOpenDirectConversation(curHostId, target);
                });

                LinearLayout titleRow = hRow(ctx);
                if (target.isRunning()) {
                    View dot = new View(ctx);
                    GradientDrawable dotBg = new GradientDrawable();
                    dotBg.setShape(GradientDrawable.OVAL);
                    dotBg.setColor(c(ThemeManager.SEMANTIC_GREEN));
                    dot.setBackground(dotBg);
                    int dotPx = dp(ctx, 8);
                    LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dotPx, dotPx);
                    dLp.setMarginEnd(dp(ctx, 7));
                    titleRow.addView(dot, dLp);
                }
                TextView tvT = text(ctx, sanitizeDirectTargetTitle(target), 14f, true, t.textPrimary);
                tvT.setMaxLines(2);
                tvT.setEllipsize(TextUtils.TruncateAt.END);
                tvT.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                titleRow.addView(tvT);
                if (target.isRunning()) {
                    TextView runBadge = makeMiniPill(ctx, "运行中", t.accentSoftHex(), t.accentTextHex(), null);
                    LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                    rLp.setMarginStart(dp(ctx, 6));
                    titleRow.addView(runBadge, rLp);
                }
                row.addView(titleRow);

                LinearLayout subRow = hRow(ctx);
                subRow.setPadding(0, dp(ctx, 5), 0, 0);
                TextView tvMeta = text(ctx, sanitizeDirectTargetSubtitle(target), 11.8f, false, t.textSecondary);
                tvMeta.setSingleLine(true);
                tvMeta.setEllipsize(TextUtils.TruncateAt.END);
                tvMeta.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
                subRow.addView(tvMeta);
                subRow.addView(text(ctx, "直聊 ›", 12f, true, t.accent));
                row.addView(subRow);
                container.addView(row);
            }

            if (orderedTargets.size() > DEFAULT_DIRECT_TARGETS_COLLAPSED) {
                LinearLayout moreRow = hRow(ctx);
                moreRow.setPadding(0, dp(ctx, 2), 0, dp(ctx, 6));
                Button btnExpand = makePillButton(
                        ctx, t,
                        st.directTargetsExpanded
                                ? ("收起对话列表（共 " + orderedTargets.size() + " 个）")
                                : ("查看全部 " + orderedTargets.size() + " 个对话"),
                        !st.directTargetsExpanded);
                btnExpand.setOnClickListener(v -> {
                    if (cb != null) cb.onToggleExpandDirectTargets();
                });
                moreRow.addView(btnExpand, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

                Button btnSearchAll = makePillButton(ctx, t, "搜索 / 全屏", false);
                LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
                sLp.setMarginStart(dp(ctx, 8));
                btnSearchAll.setOnClickListener(v -> {
                    if (cb != null) cb.onOpenDirectConversation(curHostId, null);
                });
                moreRow.addView(btnSearchAll, sLp);
                container.addView(moreRow);
            }
        } else {
            LinearLayout empty = makeCardBox(ctx, t, t.surface, t.border, 14);
            String errMsg = !st.directTargetsError.isEmpty()
                    ? st.directTargetsError
                    : ("暂未读到 " + resolveDirectHostLabel(curHostId) + " 近期原会话，可点下方直接打开全屏会话窗或刷新。");
            empty.addView(text(ctx, errMsg, 12.6f, false, t.textSecondary));

            LinearLayout btns = hRow(ctx);
            btns.setPadding(0, dp(ctx, 10), 0, 0);
            Button btnOpen = makePillButton(ctx, t, "打开 " + resolveDirectHostLabel(curHostId) + " 原会话", true);
            btnOpen.setOnClickListener(v -> {
                if (cb != null) cb.onOpenDirectConversation(curHostId, null);
            });
            btns.addView(btnOpen);
            Button btnRefresh = makePillButton(ctx, t, "刷新列表", false);
            LinearLayout.LayoutParams rLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rLp.setMarginStart(dp(ctx, 8));
            btnRefresh.setOnClickListener(v -> {
                if (cb != null) cb.onRefreshRoomsData();
            });
            btns.addView(btnRefresh, rLp);
            empty.addView(btns);
            container.addView(empty);
        }
    }

    // ==================== 4. Tab 3: 百宝箱（6 项手机独立能力 + 3 项电脑加分项） ====================

    static void renderToolboxPage(
            Context ctx,
            LinearLayout container,
            UiStateSnapshot st,
            Callbacks cb
    ) {
        if (ctx == null || container == null || st == null || st.theme == null) return;
        String sig = computeToolboxPageSignature(st);
        PageRenderCache cache = container.getTag() instanceof PageRenderCache
                ? (PageRenderCache) container.getTag()
                : new PageRenderCache();
        cache.cbSlot.current = cb;
        if (sig.equals(cache.lastSignature) && container.getChildCount() > 0) {
            return;
        }
        cache.lastSignature = sig;
        container.setTag(cache);
        ThemeManager t = st.theme;
        container.removeAllViews();
        container.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 22));

        // 上区标题
        LinearLayout topHead = hRow(ctx);
        topHead.setPadding(dp(ctx, 2), 0, dp(ctx, 2), dp(ctx, 10));
        TextView tvTopSec = text(ctx, "手机随身独门能力", 14f, true, t.textPrimary);
        tvTopSec.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topHead.addView(tvTopSec);
        topHead.addView(makeMiniPill(ctx, "免 Root · 独立可用", t.accentSoftHex(), t.accentTextHex(), null));
        container.addView(topHead);

        boolean bgReady = st.hubAlive || (st.connSnap != null && st.connSnap.bgDisplayReady);
        String bgBadge = bgReady ? "运行中 · 纯 4G" : "去开启";
        String bgDot = bgReady ? ThemeManager.SEMANTIC_GREEN : t.textMuted;

        String capsuleBadge = st.overlayShowing
                ? "已开启 · 悬浮球与隐身"
                : (st.overlayPermGranted ? "已关闭 · 悬浮球与隐身" : "去开启悬浮球与隐身");
        String capsuleDot = st.overlayShowing ? ThemeManager.SEMANTIC_GREEN : t.textMuted;

        String stealthBadge = st.manualStealthActive
                ? "已一键隐身"
                : (st.autoStealthEnabled ? "自动隐身已开" : "保护银行与游戏");
        String stealthDot = st.manualStealthActive
                ? ThemeManager.SEMANTIC_AMBER
                : (st.autoStealthEnabled ? ThemeManager.SEMANTIC_GREEN : t.textMuted);

        String pocketBadge = st.activePocketCount > 0 ? (st.activePocketCount + " 条待办") : "点击查看或新增";
        String memBadge = st.memoryCardCount > 0 ? ("已记住 " + st.memoryCardCount + " 条偏好") : "查看长期习惯";
        String notifSchedBadge = st.activeScheduledTaskCount > 0
                ? (st.activeScheduledTaskCount + " 项定时 · 通知摘要")
                : "通知摘要 / 自然语言定时";
        String quickSceneBadge = st.quickSceneCount > 0
                ? (st.quickSceneCount + " 条高频指令 · 点此即跑")
                : "自定义高频指令模板";

        // 3 行 × 2 列精排手机独立能力卡
        container.addView(makeTwoColGridRow(ctx,
                makeToolboxGridCard(ctx, t, MonoIcons.Icon.PHONE, TOOLBOX_PHONE_TITLES[0], bgBadge, bgDot,
                        bgReady, v -> { if (cb != null) cb.onBgStealthTrial(); }),
                makeToolboxGridCard(ctx, t, MonoIcons.Icon.CAPSULE, TOOLBOX_PHONE_TITLES[1], capsuleBadge, capsuleDot,
                        st.overlayShowing, v -> { if (cb != null) cb.onToggleFloatingCapsule(); })));

        container.addView(makeTwoColGridRow(ctx,
                makeToolboxGridCard(ctx, t, MonoIcons.Icon.CAMERA, TOOLBOX_PHONE_TITLES[2], "断网免费拍照提字", ThemeManager.SEMANTIC_GREEN,
                        false, v -> { if (cb != null) cb.onQuickChipOcr(); }),
                makeToolboxGridCard(ctx, t, MonoIcons.Icon.SHIELD, TOOLBOX_PHONE_TITLES[3], stealthBadge, stealthDot,
                        st.manualStealthActive, v -> { if (cb != null) cb.onQuickChipPrivacy(); })));

        container.addView(makeTwoColGridRow(ctx,
                makeToolboxGridCard(ctx, t, MonoIcons.Icon.BOOKMARK, TOOLBOX_PHONE_TITLES[4], pocketBadge,
                        st.activePocketCount > 0 ? ThemeManager.SEMANTIC_GREEN : t.textMuted,
                        false, v -> { if (cb != null) cb.onQuickChipPocket(); }),
                makeToolboxGridCard(ctx, t, MonoIcons.Icon.SPARK, TOOLBOX_PHONE_TITLES[5], memBadge,
                        st.memoryCardCount > 0 ? ThemeManager.SEMANTIC_GREEN : t.textMuted,
                        false, v -> { if (cb != null) cb.onOpenMemoryManager(); })));

        // 第 4 行：日常随身数据本与快捷工具单一归口（通知摘要与定时 / 一键快捷语，绝不混入系统设置）
        container.addView(makeTwoColGridRow(ctx,
                makeToolboxGridCard(ctx, t, MonoIcons.Icon.BELL, TOOLBOX_DAILY_TOOL_TITLES[0], notifSchedBadge,
                        st.activeScheduledTaskCount > 0 ? ThemeManager.SEMANTIC_GREEN : t.textMuted,
                        st.activeScheduledTaskCount > 0,
                        v -> { if (cb != null) cb.onOpenNotificationHubAndScheduler(); }),
                makeToolboxGridCard(ctx, t, MonoIcons.Icon.LIST, TOOLBOX_DAILY_TOOL_TITLES[1], quickSceneBadge,
                        st.quickSceneCount > 0 ? ThemeManager.SEMANTIC_GREEN : t.textMuted,
                        false,
                        v -> { if (cb != null) cb.onOpenQuickScenes(); })));

        // 下区清晰分隔：电脑外骨骼联动（可选超级加分项）
        LinearLayout bonusHead = hRow(ctx);
        bonusHead.setPadding(dp(ctx, 2), dp(ctx, 16), dp(ctx, 2), dp(ctx, 10));
        TextView tvBonusSec = text(ctx, "电脑外骨骼联动（可选超级加分项）", 13.5f, true, t.textSecondary);
        tvBonusSec.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        bonusHead.addView(tvBonusSec);
        bonusHead.addView(makeMiniPill(ctx,
                st.pcConnected ? "已连电脑" : "可选扩展",
                st.pcConnected ? t.accentSoftHex() : t.inputBg,
                st.pcConnected ? t.accentTextHex() : t.textSecondary,
                null));
        container.addView(bonusHead);

        // 1. 电脑文件与文档直看
        container.addView(makeBonusActionCard(ctx, t, MonoIcons.Icon.FILE,
                TOOLBOX_PC_BONUS_TITLES[0],
                st.pcConnected
                        ? "加密直取电脑图片、PDF 与各类文档，保留最近 15 份离线缓存"
                        : (st.hasSavedPc ? "查看已缓存的最近 15 份电脑文件，连上电脑可同步最新文件" : "连上电脑后可直看图片、PDF 与各类文档"),
                "打开 ›",
                v -> { if (cb != null) cb.onOpenDesktopFiles(); }));

        // 2. 电脑进度汇报与原会话回信（双快捷按钮）
        LinearLayout reportCard = makeCardBox(ctx, t, t.surface, t.border, 14);
        LinearLayout repHead = hRow(ctx);
        FrameLayout repBadge = makeIconBadge(ctx, t.accentSoftHex(), MonoIcons.Icon.BELL, t.accentTextHex(), 16, 36);
        LinearLayout.LayoutParams rblp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rblp.setMarginEnd(dp(ctx, 10));
        repHead.addView(repBadge, rblp);
        LinearLayout repCol = vCol(ctx);
        repCol.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        repCol.addView(text(ctx, TOOLBOX_PC_BONUS_TITLES[1], 14f, true, t.textPrimary));
        TextView repSub = text(ctx, "集中查看电脑汇报进展，或按原编号查收近 48 小时正式回信", 11.8f, false, t.textSecondary);
        repSub.setPadding(0, dp(ctx, 2), 0, 0);
        repCol.addView(repSub);
        repHead.addView(repCol);
        reportCard.addView(repHead);

        LinearLayout repBtns = hRow(ctx);
        repBtns.setPadding(0, dp(ctx, 10), 0, 0);
        Button btnReports = makePillButton(ctx, t, "电脑汇报", true);
        btnReports.setOnClickListener(v -> { if (cb != null) cb.onOpenDesktopReports(); });
        repBtns.addView(btnReports);
        Button btnReplies = makePillButton(ctx, t, "原会话回信", false);
        LinearLayout.LayoutParams r2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r2Lp.setMarginStart(dp(ctx, 8));
        btnReplies.setOnClickListener(v -> { if (cb != null) cb.onOpenTurnReplyInbox(); });
        repBtns.addView(btnReplies, r2Lp);
        reportCard.addView(repBtns);
        container.addView(reportCard);

        // 3. 扫码连接电脑 / 远程中转
        String cleanPcToolbox = sanitizePcDisplayName(ctx, st.pcDisplayName, "我的电脑");
        String pcStateLine = st.pcConnected
                ? ("已连上 · " + cleanPcToolbox + (st.pcChannelLabel.isEmpty() ? "" : ("（" + st.pcChannelLabel + "）")))
                : (st.hasSavedPc
                        ? ("已保存电脑 " + sanitizePcDisplayName(ctx, st.pcDisplayName, "已配对电脑") + " · 点此重连或切换")
                        : "支持同 Wi-Fi、热点、数据线与出门 4G 加密直连");
        container.addView(makeBonusActionCard(ctx, t, MonoIcons.Icon.LINK,
                TOOLBOX_PC_BONUS_TITLES[2],
                pcStateLine,
                st.pcConnected ? "管理 ›" : "去配对 ›",
                v -> { if (cb != null) cb.onOpenPairConnect(); }));
    }

    // ==================== 5. Tab 4: 我的（4 卡片系统级控制台） ====================

    static void renderMePage(
            Context ctx,
            LinearLayout container,
            UiStateSnapshot st,
            Callbacks cb
    ) {
        if (ctx == null || container == null || st == null || st.theme == null) return;
        String sig = computeMePageSignature(st);
        PageRenderCache cache = container.getTag() instanceof PageRenderCache
                ? (PageRenderCache) container.getTag()
                : new PageRenderCache();
        cache.cbSlot.current = cb;
        if (sig.equals(cache.lastSignature) && container.getChildCount() > 0) {
            return;
        }
        cache.lastSignature = sig;
        container.setTag(cache);
        ThemeManager t = st.theme;
        container.removeAllViews();
        container.setPadding(dp(ctx, 14), dp(ctx, 12), dp(ctx, 14), dp(ctx, 24));

        // 顶部身份与明暗主题切换条
        LinearLayout profileCard = makeCardBox(ctx, t, t.surface, t.border, 16);
        profileCard.setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 14), dp(ctx, 14));
        LinearLayout pRow = hRow(ctx);
        FrameLayout brandBadge = makeIconBadge(ctx, t.accentSoftHex(), MonoIcons.Icon.EMBLEM, t.accentTextHex(), 20, 42);
        LinearLayout.LayoutParams bbLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bbLp.setMarginEnd(dp(ctx, 12));
        pRow.addView(brandBadge, bbLp);

        LinearLayout pInfo = vCol(ctx);
        pInfo.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        LinearLayout titleLine = hRow(ctx);
        titleLine.addView(text(ctx, "ShellMind", 16f, true, t.textPrimary));
        String cleanVer = sanitizeVersionLabel(st.versionName);
        TextView verPill = makeMiniPill(ctx, "v" + cleanVer, t.accentSoftHex(), t.accentTextHex(), null);
        LinearLayout.LayoutParams vLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        vLp.setMarginStart(dp(ctx, 8));
        titleLine.addView(verPill, vLp);
        pInfo.addView(titleLine);

        TextView tvSub = text(ctx, "免 Root 独立随身大脑 · 外骨骼生态伴侣", 12f, false, t.textSecondary);
        tvSub.setPadding(0, dp(ctx, 3), 0, 0);
        pInfo.addView(tvSub);
        pRow.addView(pInfo);

        LinearLayout themeToggle = hRow(ctx);
        themeToggle.setPadding(dp(ctx, 10), dp(ctx, 6), dp(ctx, 10), dp(ctx, 6));
        themeToggle.setBackground(roundBox(ctx, t.bg, t.border, 99));
        themeToggle.setClickable(true);
        themeToggle.setFocusable(true);
        ImageView ivMode = new ImageView(ctx);
        ivMode.setImageDrawable(MonoIcons.create(ctx, t.isDark ? MonoIcons.Icon.SUN : MonoIcons.Icon.MOON, 15, c(t.textPrimary)));
        LinearLayout.LayoutParams mLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mLp.setMarginEnd(dp(ctx, 5));
        themeToggle.addView(ivMode, mLp);
        themeToggle.addView(text(ctx, t.isDark ? "亮色" : "暗色", 11.8f, true, t.textPrimary));
        themeToggle.setOnClickListener(v -> { if (cb != null) cb.onToggleLightDark(); });
        pRow.addView(themeToggle);
        profileCard.addView(pRow);
        container.addView(profileCard);

        // 仅开启开发者模式且发现电脑开发版时，顶部浮出电脑开发包热推升级卡片
        if (shouldShowPairedUpdateBanner(st.developerModeEnabled, st.availablePairedUpdate)) {
            container.addView(buildPairedUpdateBannerCard(ctx, t, st.availablePairedUpdate, cb));
        }

        // 卡片 1：手机独立大脑与模型
        LinearLayout card1 = makeCardBox(ctx, t, t.surface, t.border, 15);
        LinearLayout c1Head = hRow(ctx);
        c1Head.addView(text(ctx, ME_CARD_TITLES[0], 14.5f, true, t.textPrimary),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        c1Head.addView(makeMiniPill(ctx, "独立运行", t.accentSoftHex(), t.accentTextHex(), null));
        card1.addView(c1Head);
        TextView c1Desc = text(ctx,
                st.localModelConfigured
                        ? ("当前独立模型：" + st.localModelLabel + "（密钥仅加密存在本机，无需电脑也能满血运行）")
                        : "尚未填入独立模型密钥，支持 DeepSeek / Gemini / 豆包 / 通义千问等主流服务",
                12.2f, false, t.textSecondary);
        c1Desc.setPadding(0, dp(ctx, 5), 0, dp(ctx, 10));
        card1.addView(c1Desc);
        LinearLayout c1Btns = hRow(ctx);
        Button btnModel = makePillButton(ctx, t, st.localModelConfigured ? "换模型 / 改密钥" : "配置独立模型与密钥", true);
        btnModel.setOnClickListener(v -> { if (cb != null) cb.onOpenModelAndApi(); });
        c1Btns.addView(btnModel);
        Button btnSwitch = makePillButton(ctx, t, "切换助手", false);
        LinearLayout.LayoutParams sLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        sLp.setMarginStart(dp(ctx, 8));
        btnSwitch.setOnClickListener(v -> { if (cb != null) cb.onOpenHostSwitcher(); });
        c1Btns.addView(btnSwitch, sLp);
        card1.addView(c1Btns);

        // 回答优先路线（三档路由严格 1:1 对齐：仅手机 / 智能协同·优先手机 / 优先电脑）
        View routeDiv = new View(ctx);
        routeDiv.setBackgroundColor(c(t.border));
        LinearLayout.LayoutParams rDivLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        rDivLp.topMargin = dp(ctx, 12);
        rDivLp.bottomMargin = dp(ctx, 10);
        card1.addView(routeDiv, rDivLp);

        String curRoute = normalizeRouteModeKey(st.exoRouteMode);
        LinearLayout routeHead = hRow(ctx);
        routeHead.addView(text(ctx, "回答优先路线", 13.5f, true, t.textPrimary),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        routeHead.addView(makeMiniPill(ctx, formatRouteModeShortLabel(curRoute),
                t.accentSoftHex(), t.accentTextHex(), null));
        card1.addView(routeHead);

        String routeHint;
        if (ROUTE_LOCAL_ONLY.equals(curRoute)) {
            routeHint = "当前：仅手机（local_only），所有对话固定在手机本地处理，不发往电脑。";
        } else if (ROUTE_PREFER_EXO.equals(curRoute)) {
            routeHint = "当前：优先电脑（prefer_exo），电脑在线时优先由电脑端 AI 处理。";
        } else {
            routeHint = "当前：智能协同·优先手机（auto），优先使用手机本地模型，需要协同或无本机密钥时自动转电脑。";
        }
        TextView tvRouteDesc = text(ctx, routeHint, 11.6f, false, t.textSecondary);
        tvRouteDesc.setPadding(0, dp(ctx, 4), 0, dp(ctx, 8));
        card1.addView(tvRouteDesc);

        LinearLayout routeCol = vCol(ctx);
        for (int i = 0; i < ROUTE_MODE_OPTIONS.length; i++) {
            final String modeKey = ROUTE_MODE_OPTIONS[i][0];
            final String modeLabel = ROUTE_MODE_OPTIONS[i][1];
            boolean selected = modeKey.equals(curRoute);
            Button btnMode = makePillButton(ctx, t, modeLabel, selected);
            btnMode.setTextSize(11.8f);
            btnMode.setOnClickListener(v -> {
                if (cb != null) cb.onSelectExoRouteMode(modeKey);
            });
            LinearLayout.LayoutParams mBtnLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            if (i > 0) mBtnLp.topMargin = dp(ctx, 6);
            routeCol.addView(btnMode, mBtnLp);
        }
        card1.addView(routeCol);

        // 语音播报（TTS）开关与档位
        View ttsDiv = new View(ctx);
        ttsDiv.setBackgroundColor(c(t.border));
        LinearLayout.LayoutParams tDivLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        tDivLp.topMargin = dp(ctx, 12);
        tDivLp.bottomMargin = dp(ctx, 10);
        card1.addView(ttsDiv, tDivLp);

        String curTts = st.ttsMode != null ? st.ttsMode.trim().toUpperCase(Locale.ROOT) : ConfigManager.TTS_OFF;
        boolean ttsOn = isTtsEnabledMode(curTts);
        LinearLayout ttsHead = hRow(ctx);
        ttsHead.addView(text(ctx, "语音播报（TTS）", 13.5f, true, t.textPrimary),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        ttsHead.addView(makeMiniPill(ctx, formatTtsModeLabel(curTts),
                ttsOn ? t.accentSoftHex() : t.inputBg,
                ttsOn ? t.accentTextHex() : t.textSecondary,
                null));
        card1.addView(ttsHead);

        TextView tvTtsDesc = text(ctx,
                ttsOn ? "收到回复后按所选场景自动朗读，可随时切回静默关闭。"
                        : "当前为静默关闭，点下方可开启仅耳机或始终语音播报。",
                11.6f, false, t.textSecondary);
        tvTtsDesc.setPadding(0, dp(ctx, 4), 0, dp(ctx, 8));
        card1.addView(tvTtsDesc);

        String[][] ttsChoices = {
                {ConfigManager.TTS_OFF, "关闭"},
                {ConfigManager.TTS_HEADSET_ONLY, "仅耳机"},
                {ConfigManager.TTS_VOICE_WAKE_ONLY, "语音唤醒时"},
                {ConfigManager.TTS_ALWAYS, "始终播报"}
        };
        LinearLayout ttsRow = hRow(ctx);
        for (int i = 0; i < ttsChoices.length; i++) {
            final String ttsKey = ttsChoices[i][0];
            boolean sel = ttsKey.equals(curTts);
            Button btnTts = makePillButton(ctx, t, ttsChoices[i][1], sel);
            btnTts.setTextSize(11.2f);
            btnTts.setPadding(dp(ctx, 6), dp(ctx, 6), dp(ctx, 6), dp(ctx, 6));
            btnTts.setOnClickListener(v -> {
                if (cb != null) cb.onSelectTtsMode(ttsKey);
            });
            LinearLayout.LayoutParams tl = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
            if (i > 0) tl.setMarginStart(dp(ctx, 5));
            ttsRow.addView(btnTts, tl);
        }
        card1.addView(ttsRow);
        container.addView(card1);

        // 卡片 2：后台副屏与无线唤醒
        boolean bgReady = st.hubAlive || (st.connSnap != null && st.connSnap.bgDisplayReady);
        LinearLayout card2 = makeCardBox(ctx, t, t.surface, t.border, 15);
        LinearLayout c2Head = hRow(ctx);
        c2Head.addView(text(ctx, ME_CARD_TITLES[1], 14.5f, true, t.textPrimary),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        c2Head.addView(makeMiniPill(ctx,
                bgReady ? "运行中 · 纯 4G 可用" : "尚未启动",
                bgReady ? t.accentSoftHex() : t.amberSoftHex(),
                bgReady ? t.accentTextHex() : t.amberTextHex(),
                null));
        card2.addView(c2Head);
        TextView c2Desc = text(ctx,
                bgReady
                        ? "后台隐身副屏已就绪，拔掉数据线或切 4G/5G 照常自主翻软件查信息，不打断主屏。"
                        : "免 Root 启动后台副屏后，可在不抢主屏的情况下自主查软件；遇到登录付款自动停手。",
                12.2f, false, t.textSecondary);
        c2Desc.setPadding(0, dp(ctx, 5), 0, dp(ctx, 10));
        card2.addView(c2Desc);
        LinearLayout c2Btns = hRow(ctx);
        Button btnBg = makePillButton(ctx, t, "试跑 / 设置", true);
        btnBg.setOnClickListener(v -> { if (cb != null) cb.onBgStealthTrial(); });
        c2Btns.addView(btnBg);
        Button btnPrivacy = makePillButton(ctx, t, st.manualStealthActive ? "已隐身 · 恢复" : "隐私隐身", false);
        LinearLayout.LayoutParams p2Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        p2Lp.setMarginStart(dp(ctx, 8));
        btnPrivacy.setOnClickListener(v -> { if (cb != null) cb.onQuickChipPrivacy(); });
        c2Btns.addView(btnPrivacy, p2Lp);
        card2.addView(c2Btns);

        // 操作确认模式两档切换（大白话，绝不暴露内部英文枚举）
        View accessDiv = new View(ctx);
        accessDiv.setBackgroundColor(c(t.border));
        LinearLayout.LayoutParams divLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1);
        divLp.topMargin = dp(ctx, 12);
        divLp.bottomMargin = dp(ctx, 10);
        card2.addView(accessDiv, divLp);

        LinearLayout accessHead = hRow(ctx);
        accessHead.addView(text(ctx, "操作确认模式", 13.5f, true, t.textPrimary),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        accessHead.addView(makeMiniPill(ctx,
                st.fullAccessModeEnabled ? "完全访问" : "标准模式",
                st.fullAccessModeEnabled ? t.amberSoftHex() : t.accentSoftHex(),
                st.fullAccessModeEnabled ? t.amberTextHex() : t.accentTextHex(),
                null));
        card2.addView(accessHead);

        TextView accessDesc = text(ctx,
                st.fullAccessModeEnabled
                        ? "当前为「完全访问（免逐条确认）」：本机操作直接放行不弹窗；若要求仅本机处理仍严守隐私红线。"
                        : "当前为「标准模式（高危先问我）」：常规操作直通，改系统设置或删除等高危操作在消息内确认后执行。",
                11.8f, false, t.textSecondary);
        accessDesc.setPadding(0, dp(ctx, 4), 0, dp(ctx, 8));
        card2.addView(accessDesc);

        LinearLayout modeRow = hRow(ctx);
        Button btnStd = makePillButton(ctx, t, MainActivity.ACCESS_MODE_LABEL_STANDARD, !st.fullAccessModeEnabled);
        btnStd.setTextSize(11.6f);
        btnStd.setOnClickListener(v -> { if (cb != null) cb.onToggleAccessMode(false); });
        LinearLayout.LayoutParams stdLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        stdLp.setMarginEnd(dp(ctx, 6));
        modeRow.addView(btnStd, stdLp);

        Button btnFull = makePillButton(ctx, t, MainActivity.ACCESS_MODE_LABEL_FULL, st.fullAccessModeEnabled);
        btnFull.setTextSize(11.6f);
        btnFull.setOnClickListener(v -> { if (cb != null) cb.onToggleAccessMode(true); });
        modeRow.addView(btnFull, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        card2.addView(modeRow);

        container.addView(card2);

        // 卡片 3：电脑外骨骼连接（加分项）
        LinearLayout card3 = makeCardBox(ctx, t, t.surface, t.border, 15);
        LinearLayout c3Head = hRow(ctx);
        c3Head.addView(text(ctx, ME_CARD_TITLES[2], 14.5f, true, t.textPrimary),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        c3Head.addView(makeMiniPill(ctx,
                st.pcConnected ? "已连上" : (st.hasSavedPc ? "已配对" : "可选加分项"),
                st.pcConnected ? t.accentSoftHex() : t.inputBg,
                st.pcConnected ? t.accentTextHex() : t.textSecondary,
                null));
        card3.addView(c3Head);
        String cleanPcMe = sanitizePcDisplayName(ctx, st.pcDisplayName, "我的电脑");
        String pcDetail = st.pcConnected
                ? ("当前在线电脑：" + cleanPcMe + (st.pcChannelLabel.isEmpty() ? "" : (" · " + st.pcChannelLabel)))
                : (st.hasSavedPc
                        ? ("已记住电脑：" + sanitizePcDisplayName(ctx, st.pcDisplayName, "已配对电脑") + "（暂未在线，点下方随时重连或切换）")
                        : "无需电脑即可完整使用手机助理；连上电脑后额外解锁多 AI 大群、电脑文件与加密推送自更新。");
        TextView c3Desc = text(ctx, pcDetail, 12.2f, false, t.textSecondary);
        c3Desc.setPadding(0, dp(ctx, 5), 0, dp(ctx, 10));
        card3.addView(c3Desc);
        LinearLayout c3Btns = hRow(ctx);
        Button btnPc = makePillButton(ctx, t, st.pcConnected ? "管理 / 换电脑" : "配对连接电脑", true);
        btnPc.setOnClickListener(v -> { if (cb != null) cb.onOpenPairConnect(); });
        c3Btns.addView(btnPc);
        Button btnWeb = makePillButton(ctx, t, "外部网页书签", false);
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        wLp.setMarginStart(dp(ctx, 8));
        btnWeb.setOnClickListener(v -> { if (cb != null) cb.onOpenExternalWebBookmark(); });
        c3Btns.addView(btnWeb, wLp);
        card3.addView(c3Btns);
        container.addView(card3);

        // 卡片 4：软件更新、备份与体检
        LinearLayout card4 = makeCardBox(ctx, t, t.surface, t.border, 15);
        LinearLayout c4Head = hRow(ctx);
        c4Head.addView(text(ctx, ME_CARD_TITLES[3], 14.5f, true, t.textPrimary),
                new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        c4Head.addView(makeMiniPill(ctx, "v" + cleanVer, t.accentSoftHex(), t.accentTextHex(), null));
        card4.addView(c4Head);

        TextView c4Desc = text(ctx,
                st.developerModeEnabled
                        ? "检查官方正式版更新，或使用开发者专属通道从配对电脑热推测试包。"
                        : "随时检查官方正式版更新，也可备份聊天与习惯记忆、一键体检设备权限。",
                12f, false, t.textSecondary);
        c4Desc.setPadding(0, dp(ctx, 5), 0, dp(ctx, 10));
        card4.addView(c4Desc);

        Button btnCheckUpdateMain = makePillButton(ctx, t, "检查更新", true);
        btnCheckUpdateMain.setMinHeight(dp(ctx, 42));
        btnCheckUpdateMain.setMinimumHeight(dp(ctx, 42));
        LinearLayout.LayoutParams upBtnLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        upBtnLp.bottomMargin = dp(ctx, 6);
        btnCheckUpdateMain.setLayoutParams(upBtnLp);
        btnCheckUpdateMain.setOnClickListener(v -> {
            if (cb != null) cb.onOpenAboutAndUpdate();
        });
        card4.addView(btnCheckUpdateMain);

        if (st.developerModeEnabled) {
            boolean hasDevBuild = st.availablePairedUpdate != null && st.availablePairedUpdate.newer();
            String devBtnLabel = hasDevBuild
                    ? ("从配对电脑热推开发版（开发者 · v" + st.availablePairedUpdate.name + "）")
                    : "从配对电脑热推开发版（开发者）";
            Button btnDevPairedPush = makePillButton(ctx, t, devBtnLabel, false);
            btnDevPairedPush.setMinHeight(dp(ctx, 40));
            btnDevPairedPush.setMinimumHeight(dp(ctx, 40));
            LinearLayout.LayoutParams devLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            devLp.bottomMargin = dp(ctx, 6);
            btnDevPairedPush.setLayoutParams(devLp);
            btnDevPairedPush.setOnClickListener(v -> {
                if (cb != null) {
                    if (hasDevBuild) {
                        cb.onTriggerAvailablePairedUpdate(st.availablePairedUpdate);
                    } else {
                        cb.onCheckPairedUpdateDirect();
                    }
                }
            });
            card4.addView(btnDevPairedPush);
        }

        LinearLayout rowsBox = vCol(ctx);
        rowsBox.setPadding(0, dp(ctx, 4), 0, 0);
        addMeActionRow(ctx, t, rowsBox, "关于与更新", "v" + cleanVer, false,
                v -> { if (cb != null) cb.onOpenAboutAndUpdate(); });
        addMeActionRow(ctx, t, rowsBox, "换机与记忆备份", "导出 / 恢复", true,
                v -> { if (cb != null) cb.onOpenBackupManage(); });
        addMeActionRow(ctx, t, rowsBox, "设备状态体检", "权限准备度一键查", true,
                v -> { if (cb != null) cb.onOpenDeviceHealth(); });
        addMeActionRow(ctx, t, rowsBox, "运行诊断日志", st.auditLogCount + " 条记录", true,
                v -> { if (cb != null) cb.onOpenAuditLogs(); });
        addMeActionRow(ctx, t, rowsBox, "更多设置", st.themeModeDesc, true,
                v -> { if (cb != null) cb.onOpenSettingsDialog(); });
        addMeActionRow(ctx, t, rowsBox, "开发者选项", st.developerModeEnabled ? "已开启" : "已关闭", true,
                v -> { if (cb != null) cb.onOpenDeveloperOptions(); });
        card4.addView(rowsBox);
        container.addView(card4);
    }

    // ==================== 内部精排组件工具 ====================

    private static String[] resolveAvatarBadges(UiStateSnapshot st) {
        if (st != null && st.liveEngineHosts != null && !st.liveEngineHosts.isEmpty()) {
            int n = Math.min(st.liveEngineHosts.size(), 4);
            String[] out = new String[n];
            for (int i = 0; i < n; i++) {
                ExoRemoteClient.AgentHostInfo h = st.liveEngineHosts.get(i);
                String hid = h != null && h.hostId != null ? h.hostId.trim().toLowerCase(java.util.Locale.ROOT) : "";
                String name = h != null && h.hostName != null ? h.hostName.trim() : "";
                String lower = name.toLowerCase(java.util.Locale.ROOT);
                if ("antigravity".equals(hid) || lower.contains("antigravity") || name.contains("反重力")) {
                    out[i] = "反重力";
                } else if ("codex".equals(hid) || lower.contains("codex")) {
                    out[i] = "Codex";
                } else if ("dsh".equals(hid) || lower.contains("dsh") || lower.contains("deepseek")) {
                    out[i] = "DSH";
                } else if ("claude".equals(hid) || "claude-code".equals(hid) || lower.contains("claude")) {
                    out[i] = "Claude";
                } else if ("web-ai".equals(hid) || lower.contains("网页")) {
                    out[i] = "网页 AI";
                } else {
                    String cleanBadge = DualSpeedGroupTimelineView.cleanHumanParticipantName(name);
                    if (!cleanBadge.isEmpty()) {
                        out[i] = cleanBadge.length() > 6 ? cleanBadge.substring(0, 6) : cleanBadge;
                    } else {
                        out[i] = "AI";
                    }
                }
            }
            return out;
        }
        return new String[]{"Codex", "反重力", "DSH"};
    }

    private static TextView makeSegmentTab(
            Context ctx,
            ThemeManager t,
            String label,
            boolean active,
            View.OnClickListener onClick
    ) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextSize(13f);
        tv.setTypeface(null, active ? Typeface.BOLD : Typeface.NORMAL);
        tv.setGravity(Gravity.CENTER);
        tv.setMinHeight(dp(ctx, 36));
        tv.setPadding(dp(ctx, 10), dp(ctx, 7), dp(ctx, 10), dp(ctx, 7));
        tv.setTextColor(c(active ? t.accent : t.textSecondary));
        if (active) {
            tv.setBackground(roundBox(ctx, t.surface, t.border, 11));
        }
        tv.setClickable(true);
        tv.setFocusable(true);
        tv.setOnClickListener(onClick);
        tv.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        return tv;
    }

    private static LinearLayout makeTwoColGridRow(Context ctx, View left, View right) {
        LinearLayout row = hRow(ctx);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rlp.bottomMargin = dp(ctx, 10);
        row.setLayoutParams(rlp);

        LinearLayout.LayoutParams llp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        llp.setMarginEnd(dp(ctx, 5));
        row.addView(left, llp);

        LinearLayout.LayoutParams rlpCard = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
        rlpCard.setMarginStart(dp(ctx, 5));
        row.addView(right, rlpCard);
        return row;
    }

    private static LinearLayout makeToolboxGridCard(
            Context ctx,
            ThemeManager t,
            MonoIcons.Icon icon,
            String title,
            String statusText,
            String dotHex,
            boolean highlightBorder,
            View.OnClickListener onClick
    ) {
        LinearLayout card = vCol(ctx);
        card.setPadding(dp(ctx, 13), dp(ctx, 13), dp(ctx, 12), dp(ctx, 13));
        card.setBackground(roundBox(ctx, t.surface, highlightBorder ? t.accent : t.border, 15));
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(onClick);

        LinearLayout top = hRow(ctx);
        top.addView(makeIconBadge(ctx, t.accentSoftHex(), icon, t.accentTextHex(), 16, 34));
        View sp = new View(ctx);
        top.addView(sp, new LinearLayout.LayoutParams(0, 1, 1f));
        View dot = new View(ctx);
        GradientDrawable dBg = new GradientDrawable();
        dBg.setShape(GradientDrawable.OVAL);
        dBg.setColor(c(dotHex));
        dot.setBackground(dBg);
        int dotPx = dp(ctx, 7);
        top.addView(dot, new LinearLayout.LayoutParams(dotPx, dotPx));
        card.addView(top);

        TextView tvTitle = text(ctx, title, 13.8f, true, t.textPrimary);
        tvTitle.setPadding(0, dp(ctx, 10), 0, dp(ctx, 3));
        card.addView(tvTitle);

        TextView tvSub = text(ctx, statusText, 11.4f, false, t.textSecondary);
        tvSub.setMaxLines(2);
        tvSub.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(tvSub);
        return card;
    }

    private static LinearLayout makeBonusActionCard(
            Context ctx,
            ThemeManager t,
            MonoIcons.Icon icon,
            String title,
            String subtitle,
            String trailingText,
            View.OnClickListener onClick
    ) {
        LinearLayout card = makeCardBox(ctx, t, t.surface, t.border, 14);
        card.setClickable(true);
        card.setFocusable(true);
        card.setOnClickListener(onClick);

        LinearLayout row = hRow(ctx);
        FrameLayout badge = makeIconBadge(ctx, t.inputBg, icon, t.textPrimary, 16, 36);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        blp.setMarginEnd(dp(ctx, 10));
        row.addView(badge, blp);

        LinearLayout col = vCol(ctx);
        col.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        col.addView(text(ctx, title, 14f, true, t.textPrimary));
        TextView tvSub = text(ctx, subtitle, 11.8f, false, t.textSecondary);
        tvSub.setPadding(0, dp(ctx, 2), 0, 0);
        col.addView(tvSub);
        row.addView(col);

        TextView tvGo = text(ctx, trailingText, 12.2f, true, t.accent);
        tvGo.setPadding(dp(ctx, 8), 0, 0, 0);
        row.addView(tvGo);
        card.addView(row);
        return card;
    }

    private static void addMeActionRow(
            Context ctx,
            ThemeManager t,
            LinearLayout parent,
            String title,
            String value,
            boolean withTopDivider,
            View.OnClickListener onClick
    ) {
        if (withTopDivider) {
            View div = new View(ctx);
            div.setBackgroundColor(c(t.border));
            parent.addView(div, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 1));
        }
        LinearLayout row = hRow(ctx);
        row.setMinimumHeight(dp(ctx, 42));
        row.setPadding(dp(ctx, 2), dp(ctx, 9), dp(ctx, 2), dp(ctx, 9));
        row.setClickable(true);
        row.setFocusable(true);
        row.setOnClickListener(onClick);

        TextView tvT = text(ctx, title, 13.4f, false, t.textPrimary);
        tvT.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        row.addView(tvT);

        TextView tvV = text(ctx, value + "  ›", 12f, false, t.textSecondary);
        row.addView(tvV);
        parent.addView(row);
    }

    private static FrameLayout makeIconBadge(
            Context ctx,
            String bgHex,
            MonoIcons.Icon icon,
            String fgHex,
            int iconDp,
            int boxDp
    ) {
        FrameLayout box = new FrameLayout(ctx);
        int px = dp(ctx, boxDp);
        box.setMinimumWidth(px);
        box.setMinimumHeight(px);
        box.setPadding(dp(ctx, 8), dp(ctx, 8), dp(ctx, 8), dp(ctx, 8));
        box.setBackground(roundBox(ctx, bgHex, null, 11));
        ImageView iv = new ImageView(ctx);
        iv.setImageDrawable(MonoIcons.create(ctx, icon, iconDp, c(fgHex)));
        box.addView(iv, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        return box;
    }

    private static LinearLayout makeCardBox(
            Context ctx,
            ThemeManager t,
            String fillHex,
            String strokeHex,
            int radiusDp
    ) {
        LinearLayout box = vCol(ctx);
        box.setPadding(dp(ctx, 14), dp(ctx, 13), dp(ctx, 14), dp(ctx, 13));
        box.setBackground(roundBox(ctx, fillHex, strokeHex, radiusDp));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 10);
        box.setLayoutParams(lp);
        return box;
    }

    private static TextView makeMiniPill(
            Context ctx,
            String label,
            String bgHex,
            String fgHex,
            String strokeHex
    ) {
        TextView tv = new TextView(ctx);
        tv.setText(label);
        tv.setTextColor(c(fgHex));
        tv.setTextSize(11.2f);
        tv.setTypeface(null, Typeface.BOLD);
        tv.setSingleLine(true);
        tv.setIncludeFontPadding(false);
        tv.setPadding(dp(ctx, 9), dp(ctx, 5), dp(ctx, 9), dp(ctx, 5));
        tv.setBackground(roundBox(ctx, bgHex, strokeHex, 99));
        return tv;
    }

    private static Button makePillButton(Context ctx, ThemeManager t, String label, boolean primary) {
        Button b = new Button(ctx);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(12.5f);
        b.setTypeface(null, Typeface.BOLD);
        b.setMinHeight(dp(ctx, 36));
        b.setMinimumHeight(dp(ctx, 36));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        b.setIncludeFontPadding(false);
        b.setPadding(dp(ctx, 14), dp(ctx, 7), dp(ctx, 14), dp(ctx, 7));
        b.setTextColor(c(primary ? t.primaryBtnFg : t.textPrimary));
        b.setBackground(roundBox(ctx, primary ? t.primaryBtnBg : t.bg, primary ? null : t.border, 12));
        return b;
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

    private static LinearLayout hRow(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setBaselineAligned(false);
        l.setGravity(Gravity.CENTER_VERTICAL);
        return l;
    }

    private static LinearLayout vCol(Context ctx) {
        LinearLayout l = new LinearLayout(ctx);
        l.setOrientation(LinearLayout.VERTICAL);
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

    private static int c(String hex) {
        return ThemeManager.parseColorSafe(hex, Color.GRAY);
    }

    private static int dp(Context ctx, int value) {
        if (ctx == null || ctx.getResources() == null || ctx.getResources().getDisplayMetrics() == null) {
            return value;
        }
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }
}
