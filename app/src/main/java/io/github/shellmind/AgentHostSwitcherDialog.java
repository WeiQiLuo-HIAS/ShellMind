package io.github.shellmind;

import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONObject;

import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * 顶部 AI 宿主/模型/会话快速切换面板、电脑快捷控制与外部网页书签弹窗控制器：
 * 从 {@link MainActivity} 拆出，遵循动态宿主开放原则，绝不硬编码特定宿主名。
 */
final class AgentHostSwitcherDialog {

    private final MainActivity host;

    AgentHostSwitcherDialog(MainActivity host) {
        this.host = host;
    }

    static String formatPlainHostSubtitle(ExoRemoteClient.AgentHostInfo item, boolean isAutoRow) {
        if (isAutoRow) {
            return "自动挑选电脑上当前在线的助手来回答";
        }
        String raw = ExoRemoteClient.formatHostSubtitle(item);
        if (raw == null || raw.isEmpty()) return "";
        String s = raw
                .replace("conversation_service · 直连发起反重力任务", "直接对话 · 在电脑上协作处理任务")
                .replace("直连发起反重力任务", "在电脑上协作处理任务")
                .replace("conversation_service", "直接对话")
                .replace("hook_only", "支持留言")
                .replace("command · ", "直接对话 · ")
                .replace("rpc · ", "工具直连 · ")
                .replace("mcp · ", "插件直连 · ");
        if ("command".equalsIgnoreCase(s)) s = "直接对话";
        else if ("rpc".equalsIgnoreCase(s)) s = "工具直连";
        else if ("mcp".equalsIgnoreCase(s)) s = "插件直连";
        return s;
    }

    static String formatFriendlyWorkspaceLabel(String rawPath) {
        if (rawPath == null) return "";
        String p = rawPath.trim().replace('\\', '/');
        while (p.endsWith("/")) p = p.substring(0, p.length() - 1);
        if (p.isEmpty()) return "";
        String low = p.toLowerCase(Locale.ROOT);
        if (low.contains("/brain/") || low.matches(".*[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}.*")) {
            return "当前会话工作区";
        }
        int slash = p.lastIndexOf('/');
        String leaf = slash >= 0 ? p.substring(slash + 1) : p;
        if (leaf.length() > 28) {
            leaf = leaf.substring(0, 26) + "…";
        }
        return leaf;
    }

    static String formatPlainRunState(String rawState) {
        if (rawState == null) return "";
        String s = rawState.trim().toUpperCase(Locale.ROOT);
        if (s.contains("RUNNING") || s.contains("BUSY")) return "处理中";
        if (s.contains("WAITING") || s.contains("PENDING")) return "等你确认";
        if (s.contains("IDLE")) return "空闲";
        if (s.contains("ERROR") || s.contains("FAIL")) return "已暂停";
        return rawState.trim();
    }

    static String formatPlainHostShortName(String rawHostId) {
        if (rawHostId == null || rawHostId.trim().isEmpty()) return "电脑对话";
        String id = rawHostId.trim().toLowerCase(Locale.ROOT);
        if ("antigravity".equals(id)) return "Antigravity";
        if ("dsh".equals(id)) return "DeepSeek Harness";
        if ("codex".equals(id)) return "Codex";
        return rawHostId.trim();
    }

    void showAgentHostSwitcherDialog() {
        final ThemeManager theme = host.currentTheme();
        final ExoHostProfileStore.HostProfile initialHost = ExoHostProfileStore.getActiveHost(host);
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.GRAY);
        int borderStrong = ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        int greenColor = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_GREEN, Color.GREEN);
        int amberColor = ThemeManager.parseColorSafe(ThemeManager.SEMANTIC_AMBER, Color.GRAY);

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(16), host.dp(18), host.dp(10));
        scroll.addView(box);

        TextView tvTitle = new TextView(host);
        tvTitle.setText("切换助手");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(16.5f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        box.addView(tvTitle);

        TextView tvSub = new TextView(host);
        tvSub.setText("选择当前聊天的助手：手机自带可离线使用，连电脑后可切换电脑助手");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, host.dp(4), 0, host.dp(12));
        box.addView(tvSub);

        final LinearLayout listContainer = new LinearLayout(host);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        box.addView(listContainer);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        final Runnable[] renderRef = new Runnable[1];
        final boolean[] sessionsExpandedRef = {false};

        final java.util.function.Consumer<Boolean> refreshHostsFromEngine = showFeedbackToast -> {
            ExoHostProfileStore.HostProfile targetHost = ExoHostProfileStore.getActiveHost(host);
            if (targetHost == null) {
                if (showFeedbackToast) host.toast("尚未配对电脑，可点下方「连接电脑」添加");
                return;
            }
            AppExecutors.runIo(() -> {
                ExoRemoteClient.EngineHostsResult hr =
                        ExoRemoteClient.fetchEngineHosts(host.getApplicationContext(), targetHost);
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    if (hr.ok) {
                        host.cachedEngineHosts = hr.hosts;
                        host.syncSelectedAgentHostDisplayNameFromLiveHosts(targetHost, hr.hosts);
                        host.notifyEngineChannelSuccess(hr.channelUsed);
                        if (showFeedbackToast) {
                            host.toast(hr.hosts.isEmpty()
                                    ? "电脑已连上，当前暂无额外在线软件"
                                    : ("已刷新 " + hr.hosts.size() + " 个电脑软件"));
                        }
                    } else if (showFeedbackToast) {
                        host.toast("当前暂未连上电脑，可以直接用手机自带 AI");
                    }
                    if (dlgRef[0] != null && dlgRef[0].isShowing() && renderRef[0] != null) {
                        renderRef[0].run();
                    }
                });
            });
        };

        renderRef[0] = () -> {
            listContainer.removeAllViews();
            ExoHostProfileStore.HostProfile curHost = ExoHostProfileStore.getActiveHost(host);
            String curAgentId = curHost != null ? curHost.selectedAgentHostId : ExoHostProfileStore.DEFAULT_AGENT_HOST_ID;
            ConnectionStateEngine.Snapshot liveSnap = host.captureCurrentConnectionSnapshot();
            boolean connectedNow = liveSnap.isEngineConnected();
            boolean hasLocalKey = liveSnap.localModelConfigured;
            boolean usingPhoneLocal = "local_only".equals(ConfigManager.getExoRouteMode(host))
                    || (!connectedNow && hasLocalKey);

            // ===== 第一区块：手机自带 AI（永远置顶，电脑关机完全不受影响） =====
            TextView tvPhoneSec = new TextView(host);
            tvPhoneSec.setText("手机自带（不连电脑也能用）");
            tvPhoneSec.setTextColor(textSub);
            tvPhoneSec.setTextSize(12f);
            tvPhoneSec.setTypeface(null, Typeface.BOLD);
            tvPhoneSec.setPadding(host.dp(2), 0, 0, host.dp(6));
            listContainer.addView(tvPhoneSec);

            String localModelName = host.resolveLocalModelShortLabel();

            LinearLayout phoneCard = new LinearLayout(host);
            phoneCard.setOrientation(LinearLayout.VERTICAL);
            phoneCard.setPadding(host.dp(13), host.dp(11), host.dp(13), host.dp(11));
            GradientDrawable pBg = new GradientDrawable();
            pBg.setColor(usingPhoneLocal ? bgColor : surfaceColor);
            pBg.setStroke(usingPhoneLocal ? Math.max(2, host.dp(1)) : Math.max(1, host.dp(1) / 2),
                    usingPhoneLocal ? borderStrong : borderColor);
            pBg.setCornerRadius(host.dp(12));
            phoneCard.setBackground(pBg);
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            pLp.bottomMargin = host.dp(12);
            phoneCard.setLayoutParams(pLp);

            LinearLayout pTop = new LinearLayout(host);
            pTop.setOrientation(LinearLayout.HORIZONTAL);
            pTop.setBaselineAligned(false);
            pTop.setGravity(Gravity.CENTER_VERTICAL);

            CapabilityEvidenceStore.ModelEvidence localEv =
                    hasLocalKey ? CapabilityEvidenceStore.getPrimaryModelEvidence(host) : null;
            boolean localBroken = localEv != null && localEv.isKnownBroken();
            int pDotColor = !hasLocalKey
                    ? amberColor
                    : (localBroken
                            ? (CapabilityEvidenceStore.CRED_INVALID_401.equals(localEv.credentialState)
                                    ? ThemeManager.parseColorSafe(theme.redTextHex(), Color.RED)
                                    : amberColor)
                            : greenColor);

            View pDot = new View(host);
            int pDotPx = host.dp(7);
            GradientDrawable pDotBg = new GradientDrawable();
            pDotBg.setShape(GradientDrawable.OVAL);
            pDotBg.setColor(pDotColor);
            pDot.setBackground(pDotBg);
            LinearLayout.LayoutParams pdLp = new LinearLayout.LayoutParams(pDotPx, pDotPx);
            pdLp.setMarginEnd(host.dp(8));
            pTop.addView(pDot, pdLp);

            TextView tvPhoneTitle = new TextView(host);
            tvPhoneTitle.setText(hasLocalKey ? localModelName : "手机自带 AI（支持多种官方服务）");
            tvPhoneTitle.setTextColor(textPrimary);
            tvPhoneTitle.setTextSize(14.2f);
            tvPhoneTitle.setTypeface(null, Typeface.BOLD);
            tvPhoneTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            pTop.addView(tvPhoneTitle);

            String phoneStateLabel;
            if (!hasLocalKey) {
                phoneStateLabel = "去接入";
            } else if (localBroken) {
                phoneStateLabel = localEv.badgeLabel();
            } else {
                phoneStateLabel = usingPhoneLocal ? "当前使用" : "切换";
            }
            TextView tvPhoneState = new TextView(host);
            tvPhoneState.setText(phoneStateLabel);
            tvPhoneState.setTextColor(localBroken
                    ? ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY)
                    : (usingPhoneLocal ? textPrimary : textMuted));
            tvPhoneState.setTextSize(11.5f);
            tvPhoneState.setTypeface(null, (usingPhoneLocal || localBroken) ? Typeface.BOLD : Typeface.NORMAL);
            pTop.addView(tvPhoneState);
            phoneCard.addView(pTop);

            String phoneSubText;
            if (!hasLocalKey) {
                phoneSubText = "接入后不依赖电脑连接，离线电脑也能独立对话";
            } else if (CapabilityEvidenceStore.CRED_INSUFFICIENT_402.equals(localEv.credentialState)) {
                phoneSubText = "这份 API 额度目前不够，可前往官方平台查看余额或换其他助手";
            } else if (CapabilityEvidenceStore.CRED_INVALID_401.equals(localEv.credentialState)) {
                phoneSubText = "平台未接受当前密钥，请点下方重新粘贴或更换服务";
            } else {
                phoneSubText = "直接在手机上独立聊天和帮忙操作，不依赖电脑连接";
            }
            TextView tvPhoneSub = new TextView(host);
            tvPhoneSub.setText(phoneSubText);
            tvPhoneSub.setTextColor(textSub);
            tvPhoneSub.setTextSize(11.8f);
            tvPhoneSub.setPadding(host.dp(15), host.dp(4), 0, 0);
            phoneCard.addView(tvPhoneSub);

            LinearLayout phoneActions = new LinearLayout(host);
            phoneActions.setOrientation(LinearLayout.HORIZONTAL);
            phoneActions.setBaselineAligned(false);
            phoneActions.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams paLp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            paLp.topMargin = host.dp(8);
            phoneActions.setLayoutParams(paLp);

            Button btnConfigLocal = host.makeActionBtn(
                    hasLocalKey ? "换模型 / 改密钥" : "填入 DeepSeek 等密钥",
                    hasLocalKey ? theme.surface : theme.primaryBtnBg,
                    hasLocalKey ? theme.textPrimary : theme.primaryBtnFg);
            btnConfigLocal.setTextSize(11.8f);
            host.applyBtnHeightSpec(btnConfigLocal, 34, 12, 5);
            btnConfigLocal.setOnClickListener(v -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                host.openModelAndApiDialog();
            });
            phoneActions.addView(btnConfigLocal, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            phoneCard.addView(phoneActions);

            phoneCard.setOnClickListener(v -> {
                if (!hasLocalKey) {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    host.openModelAndApiDialog();
                    return;
                }
                ConfigManager.setExoRouteMode(host, "local_only");
                host.updateTopConnectionPill();
                host.toast("已切到手机自带 " + localModelName);
                if (dlgRef[0] != null) dlgRef[0].dismiss();
            });
            listContainer.addView(phoneCard);

            // ===== 第二区块：我的电脑（开机在线时一键切过去，关机时安静不打扰） =====
            LinearLayout pcHeader = new LinearLayout(host);
            pcHeader.setOrientation(LinearLayout.HORIZONTAL);
            pcHeader.setBaselineAligned(false);
            pcHeader.setGravity(Gravity.CENTER_VERTICAL);
            pcHeader.setPadding(host.dp(2), host.dp(2), host.dp(2), host.dp(6));

            TextView tvPcSec = new TextView(host);
            String pcTitle = curHost != null && !curHost.hostName.isEmpty()
                    ? ("我的电脑 · " + curHost.identityLabel())
                    : "我的电脑（可选）";
            tvPcSec.setText(pcTitle);
            tvPcSec.setTextColor(textSub);
            tvPcSec.setTextSize(12f);
            tvPcSec.setTypeface(null, Typeface.BOLD);
            tvPcSec.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            pcHeader.addView(tvPcSec);

            TextView tvManagePc = new TextView(host);
            tvManagePc.setText(curHost != null ? "配对 / 换电脑" : "去连接电脑");
            tvManagePc.setTextColor(textPrimary);
            tvManagePc.setTextSize(11.8f);
            tvManagePc.setPadding(host.dp(8), host.dp(2), host.dp(2), host.dp(2));
            tvManagePc.setOnClickListener(v -> {
                if (dlgRef[0] != null) dlgRef[0].dismiss();
                host.openPairConnectDialog();
            });
            pcHeader.addView(tvManagePc);
            listContainer.addView(pcHeader);

            List<ExoRemoteClient.AgentHostInfo> items = (curHost != null && connectedNow)
                    ? MainActivity.buildDynamicHostSwitcherItems(true, host.cachedEngineHosts)
                    : Collections.emptyList();

            for (final ExoRemoteClient.AgentHostInfo item : items) {
                boolean selected = !usingPhoneLocal && item.hostId.equalsIgnoreCase(curAgentId);
                boolean isAutoRow = ExoHostProfileStore.DEFAULT_AGENT_HOST_ID.equalsIgnoreCase(item.hostId);
                LinearLayout row = new LinearLayout(host);
                row.setOrientation(LinearLayout.VERTICAL);
                row.setPadding(host.dp(13), host.dp(11), host.dp(13), host.dp(11));
                GradientDrawable rbg = new GradientDrawable();
                rbg.setColor(selected ? bgColor : surfaceColor);
                rbg.setStroke(selected ? Math.max(2, host.dp(1)) : Math.max(1, host.dp(1) / 2),
                        selected ? borderStrong : borderColor);
                rbg.setCornerRadius(host.dp(12));
                row.setBackground(rbg);
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rlp.bottomMargin = host.dp(8);
                row.setLayoutParams(rlp);

                LinearLayout top = new LinearLayout(host);
                top.setOrientation(LinearLayout.HORIZONTAL);
                top.setBaselineAligned(false);
                top.setGravity(Gravity.CENTER_VERTICAL);

                // 严格按实时真值着色：在线且可直连亮绿点；在线但仅留信/自动分派亮琥珀点；真正离线灰点
                View dot = new View(host);
                int dotPx = host.dp(7);
                GradientDrawable dotBg = new GradientDrawable();
                dotBg.setShape(GradientDrawable.OVAL);
                boolean softOnline = !item.callable && item.status != null && item.status.contains("在线");
                int dotColor = item.callable
                        ? greenColor
                        : ((isAutoRow || softOnline) ? amberColor : textMuted);
                dotBg.setColor(dotColor);
                dot.setBackground(dotBg);
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(dotPx, dotPx);
                dlp.setMarginEnd(host.dp(8));
                top.addView(dot, dlp);

                TextView tvName = new TextView(host);
                tvName.setText(isAutoRow ? "电脑自动选择" : item.hostName);
                tvName.setTextColor(textPrimary);
                tvName.setTextSize(14f);
                tvName.setTypeface(null, Typeface.BOLD);
                tvName.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                top.addView(tvName);

                TextView tvState = new TextView(host);
                String stText;
                if (selected) {
                    stText = "当前使用";
                } else {
                    stText = !item.status.isEmpty() ? item.status : (item.callable ? "在线" : "离线");
                }
                tvState.setText(stText);
                tvState.setTextColor(selected ? textPrimary : textMuted);
                tvState.setTextSize(11.5f);
                tvState.setTypeface(null, selected ? Typeface.BOLD : Typeface.NORMAL);
                top.addView(tvState);
                row.addView(top);

                String subMeta = formatPlainHostSubtitle(item, isAutoRow);
                if (!subMeta.isEmpty()) {
                    TextView tvMeta = new TextView(host);
                    tvMeta.setText(subMeta);
                    tvMeta.setTextColor(textSub);
                    tvMeta.setTextSize(11.8f);
                    tvMeta.setPadding(host.dp(15), host.dp(4), 0, 0);
                    row.addView(tvMeta);
                }

                row.setOnClickListener(v -> {
                    if (curHost == null) return;
                    if (RemoteCodexChat.supported(item.hostId)) {
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        host.showDesktopPane(curHost, item.hostId, null);
                        return;
                    }
                    ConfigManager.setExoRouteMode(host, "auto");
                    String chosenName = ExoHostProfileStore.resolvePreferredAgentHostDisplayName(
                            item.hostId, item.hostName, host.cachedEngineHosts);
                    ExoHostProfileStore.updateSelectedAgentHost(
                            host, curHost.hostId, item.hostId, chosenName);
                    ExoStreamHub.clearExplicitTargetSession();
                    if (ExoStreamHub.isStreamConnected()) {
                        ExoStreamHub.attachDesktopSession(item.hostId, "", "", 40);
                    }
                    host.updateTopConnectionPill();
                    host.toast("已切到电脑 · " + (isAutoRow ? "自动选择" : chosenName));
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                });
                listContainer.addView(row);
            }

            if (curHost == null || !connectedNow) {
                LinearLayout pcOffBox = new LinearLayout(host);
                pcOffBox.setOrientation(LinearLayout.VERTICAL);
                pcOffBox.setPadding(host.dp(13), host.dp(11), host.dp(13), host.dp(11));
                pcOffBox.setBackground(host.makeDashedCardBg(surfaceColor, borderColor, 12));
                LinearLayout.LayoutParams eLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                eLp.bottomMargin = host.dp(6);
                pcOffBox.setLayoutParams(eLp);

                TextView tvPcOff = new TextView(host);
                tvPcOff.setText(curHost == null
                        ? "暂未连接电脑。连上电脑后，这里会自动列出电脑上可用的助手；平时直接用上方的手机自带助手即可。"
                        : "当前暂未连上电脑，不影响直接用上方的手机自带助手。");
                tvPcOff.setTextColor(textSub);
                tvPcOff.setTextSize(12f);
                tvPcOff.setLineSpacing(host.dp(2), 1.0f);
                pcOffBox.addView(tvPcOff);

                LinearLayout pcOffBtns = new LinearLayout(host);
                pcOffBtns.setOrientation(LinearLayout.HORIZONTAL);
                pcOffBtns.setBaselineAligned(false);
                LinearLayout.LayoutParams obLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                obLp.topMargin = host.dp(8);
                pcOffBtns.setLayoutParams(obLp);

                Button btnLinkPc = host.makeActionBtn(curHost == null ? "连接电脑" : "重连 / 管理电脑",
                        theme.bg, theme.textPrimary);
                btnLinkPc.setTextSize(11.8f);
                host.applyBtnHeightSpec(btnLinkPc, 34, 12, 5);
                btnLinkPc.setOnClickListener(v -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    host.openPairConnectDialog();
                });
                pcOffBtns.addView(btnLinkPc, new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

                if (curHost != null) {
                    Button btnRetryPc = host.makeActionBtn("刷新电脑助手", theme.bg, textSub != 0 ? theme.textSecondary : theme.textPrimary);
                    btnRetryPc.setTextSize(11.8f);
                    host.applyBtnHeightSpec(btnRetryPc, 34, 12, 5);
                    LinearLayout.LayoutParams rtLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    rtLp.setMarginStart(host.dp(8));
                    btnRetryPc.setOnClickListener(v -> {
                        host.toast("正在检测电脑…");
                        refreshHostsFromEngine.accept(true);
                    });
                    pcOffBtns.addView(btnRetryPc, rtLp);
                }
                pcOffBox.addView(pcOffBtns);
                listContainer.addView(pcOffBox);
            }

            // 若电脑端实时同步了进行中的对话，方便手机点一下接着聊（运行中置顶 + 默认展示 12 条 + 可一键查看全部）
            ExoStreamHub.MirrorSnapshot mirrorSnap = curHost != null && ExoStreamHub.connectedToComputer(curHost.hostId)
                    ? ExoStreamHub.getLatestMirror() : null;
            if (connectedNow && mirrorSnap != null && !mirrorSnap.sessions.isEmpty()) {
                List<ExoStreamHub.SessionSummary> orderedSessions = ExoStreamHub.sortSessions(mirrorSnap.sessions);
                int totalSessions = orderedSessions.size();
                int runningSessions = 0;
                for (ExoStreamHub.SessionSummary ss : orderedSessions) {
                    if (ss != null && ss.isRunning()) runningSessions++;
                }
                TextView tvSessHead = new TextView(host);
                tvSessHead.setText("继续电脑上的对话（共 " + totalSessions + " 个"
                        + (runningSessions > 0 ? (" · " + runningSessions + " 个运行中") : "") + "，点一下接着聊）");
                tvSessHead.setTextColor(textSub);
                tvSessHead.setTextSize(12f);
                tvSessHead.setTypeface(null, Typeface.BOLD);
                tvSessHead.setPadding(host.dp(2), host.dp(8), 0, host.dp(6));
                listContainer.addView(tvSessHead);

                final int defaultSessionLimit = 12;
                int maxSess = sessionsExpandedRef[0] ? totalSessions : Math.min(defaultSessionLimit, totalSessions);
                for (int si = 0; si < maxSess; si++) {
                    final ExoStreamHub.SessionSummary sItem = orderedSessions.get(si);
                    if (sItem == null) continue;
                    ExoStreamHub.ExplicitTarget selected = ExoStreamHub.explicitTarget();
                    boolean isCurSess = selected != null && selected.matches(curHost.hostId, sItem.hostId)
                            && selected.sessionId.equals(sItem.sessionId) && selected.workspaceDir.equals(sItem.workspaceDir);
                    boolean isRunning = sItem.isRunning();
                    LinearLayout sRow = new LinearLayout(host);
                    sRow.setOrientation(LinearLayout.VERTICAL);
                    sRow.setPadding(host.dp(12), host.dp(9), host.dp(12), host.dp(9));
                    GradientDrawable sBg = new GradientDrawable();
                    sBg.setColor(isCurSess ? bgColor : surfaceColor);
                    sBg.setStroke(isCurSess || isRunning ? Math.max(2, host.dp(1)) : Math.max(1, host.dp(1) / 2),
                            isCurSess ? borderStrong : (isRunning ? greenColor : borderColor));
                    sBg.setCornerRadius(host.dp(10));
                    sRow.setBackground(sBg);
                    LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    slp.bottomMargin = host.dp(6);
                    sRow.setLayoutParams(slp);

                    LinearLayout titleLine = new LinearLayout(host);
                    titleLine.setOrientation(LinearLayout.HORIZONTAL);
                    titleLine.setBaselineAligned(false);
                    titleLine.setGravity(Gravity.CENTER_VERTICAL);
                    if (isRunning) {
                        View rDot = new View(host);
                        GradientDrawable rDotBg = new GradientDrawable();
                        rDotBg.setShape(GradientDrawable.OVAL);
                        rDotBg.setColor(greenColor);
                        rDot.setBackground(rDotBg);
                        int rDotPx = host.dp(7);
                        LinearLayout.LayoutParams rdlp = new LinearLayout.LayoutParams(rDotPx, rDotPx);
                        rdlp.setMarginEnd(host.dp(6));
                        titleLine.addView(rDot, rdlp);
                    }
                    TextView tvSTitle = new TextView(host);
                    tvSTitle.setText((isCurSess ? "[当前] " : "") + sItem.displayTitle());
                    tvSTitle.setTextColor(textPrimary);
                    tvSTitle.setTextSize(13.2f);
                    tvSTitle.setMaxLines(2);
                    tvSTitle.setEllipsize(TextUtils.TruncateAt.END);
                    tvSTitle.setTypeface(null, (isCurSess || isRunning) ? Typeface.BOLD : Typeface.NORMAL);
                    tvSTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    titleLine.addView(tvSTitle);
                    if (isRunning) {
                        TextView tvRunTag = new TextView(host);
                        tvRunTag.setText("运行中");
                        tvRunTag.setTextColor(ThemeManager.parseColorSafe(theme.accentTextHex(), greenColor));
                        tvRunTag.setTextSize(10.8f);
                        tvRunTag.setTypeface(null, Typeface.BOLD);
                        tvRunTag.setSingleLine(true);
                        tvRunTag.setPadding(host.dp(7), host.dp(2), host.dp(7), host.dp(2));
                        GradientDrawable runTagBg = new GradientDrawable();
                        runTagBg.setColor(ThemeManager.parseColorSafe(theme.accentSoftHex(), bgColor));
                        runTagBg.setCornerRadius(host.dp(99));
                        tvRunTag.setBackground(runTagBg);
                        LinearLayout.LayoutParams rtLp = new LinearLayout.LayoutParams(
                                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                        rtLp.setMarginStart(host.dp(6));
                        titleLine.addView(tvRunTag, rtLp);
                    }
                    sRow.addView(titleLine);

                    String plainHost = sItem.toTarget().hostName();
                    if (plainHost.isEmpty()) plainHost = formatPlainHostShortName(sItem.hostId);
                    String metaLine = ConnectionStateEngine.formatDedupedPill(plainHost, sItem.displaySubtitle());
                    if (!metaLine.isEmpty()) {
                        TextView tvSMeta = new TextView(host);
                        tvSMeta.setText(metaLine);
                        tvSMeta.setTextColor(textMuted);
                        tvSMeta.setTextSize(11.4f);
                        tvSMeta.setSingleLine(true);
                        tvSMeta.setEllipsize(TextUtils.TruncateAt.END);
                        tvSMeta.setPadding(0, host.dp(3), 0, 0);
                        sRow.addView(tvSMeta);
                    }
                    sRow.setOnClickListener(v -> {
                        if (curHost == null || !connectedNow) {
                            host.toast("电脑当前未连上，暂时无法切换该对话");
                            if (dlgRef[0] != null) dlgRef[0].dismiss();
                            return;
                        }
                        if (sItem.sessionId.isEmpty() || sItem.hostId.isEmpty()) {
                            host.toastLong("这条对话缺少会话信息，请刷新后再选择。");
                            return;
                        }
                        final String project = sItem.workspaceDir != null ? sItem.workspaceDir.trim() : "";
                        ExoHostProfileStore.HostProfile active = ExoHostProfileStore.getActiveHost(host.getApplicationContext());
                        if (active == null || !active.hostId.equals(curHost.hostId)) {
                            host.toastLong("当前电脑已切换，请重新选择对话。");
                            return;
                        }
                        String chosenName = ExoHostProfileStore.resolvePreferredAgentHostDisplayName(
                                sItem.hostId, formatPlainHostShortName(sItem.hostId), host.cachedEngineHosts);
                        ExoHostProfileStore.updateSelectedAgentHost(host, curHost.hostId, sItem.hostId, chosenName);
                        ConfigManager.setExoRouteMode(host, "auto");
                        ExoStreamHub.setExplicitTargetSession(curHost.hostId, sItem.hostId, sItem.sessionId, sItem.displayTitle(), project);
                        if (ExoStreamHub.connectedToComputer(curHost.hostId)) {
                            ExoStreamHub.attachDesktopSession(sItem.hostId, sItem.sessionId, project, 40);
                        } else {
                            ExoStreamHub.ensureSyncedWithHostState(host.getApplicationContext());
                        }
                        host.updateTopConnectionPill();
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                        host.showDesktopPane(active, sItem.hostId, sItem.toTarget());
                    });
                    listContainer.addView(sRow);
                }

                if (totalSessions > defaultSessionLimit) {
                    Button btnToggleSessions = host.makeActionBtn(
                            sessionsExpandedRef[0]
                                    ? ("收起对话列表（共 " + totalSessions + " 个）")
                                    : ("查看全部 " + totalSessions + " 个对话"),
                            theme.bg, theme.textPrimary);
                    host.applyBtnHeightSpec(btnToggleSessions, 38, 12, 6);
                    btnToggleSessions.setTextSize(12.4f);
                    LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    tLp.topMargin = host.dp(2);
                    tLp.bottomMargin = host.dp(6);
                    btnToggleSessions.setOnClickListener(v -> {
                        sessionsExpandedRef[0] = !sessionsExpandedRef[0];
                        if (renderRef[0] != null) renderRef[0].run();
                    });
                    listContainer.addView(btnToggleSessions, tLp);
                }
            }

            if (connectedNow && mirrorSnap != null && !mirrorSnap.workspaces.isEmpty()) {
                TextView tvWsHead = new TextView(host);
                tvWsHead.setText("切换电脑上的当前项目");
                tvWsHead.setTextColor(textSub);
                tvWsHead.setTextSize(12f);
                tvWsHead.setTypeface(null, Typeface.BOLD);
                tvWsHead.setPadding(host.dp(2), host.dp(8), 0, host.dp(6));
                listContainer.addView(tvWsHead);

                int maxWs = Math.min(8, mirrorSnap.workspaces.size());
                for (int wi = 0; wi < maxWs; wi++) {
                    final ExoStreamHub.WorkspaceSummary wsItem = mirrorSnap.workspaces.get(wi);
                    LinearLayout wRow = new LinearLayout(host);
                    wRow.setOrientation(LinearLayout.HORIZONTAL);
                    wRow.setGravity(Gravity.CENTER_VERTICAL);
                    wRow.setPadding(host.dp(12), host.dp(9), host.dp(12), host.dp(9));
                    GradientDrawable wBg = new GradientDrawable();
                    wBg.setColor(wsItem.active ? bgColor : surfaceColor);
                    wBg.setStroke(wsItem.active ? Math.max(2, host.dp(1)) : Math.max(1, host.dp(1) / 2),
                            wsItem.active ? borderStrong : borderColor);
                    wBg.setCornerRadius(host.dp(10));
                    wRow.setBackground(wBg);
                    LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                    wlp.bottomMargin = host.dp(6);
                    wRow.setLayoutParams(wlp);

                    TextView tvWName = new TextView(host);
                    tvWName.setText(wsItem.name + (wsItem.blueprintDraftCount > 0 ? (" · 待定想法 " + wsItem.blueprintDraftCount) : ""));
                    tvWName.setTextColor(textPrimary);
                    tvWName.setTextSize(13f);
                    tvWName.setTypeface(null, wsItem.active ? Typeface.BOLD : Typeface.NORMAL);
                    tvWName.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
                    wRow.addView(tvWName);

                    TextView tvWState = new TextView(host);
                    tvWState.setText(wsItem.active ? "当前项目" : "切换");
                    tvWState.setTextColor(wsItem.active ? textPrimary : textMuted);
                    tvWState.setTextSize(11.5f);
                    wRow.addView(tvWState);

                    wRow.setOnClickListener(v -> {
                        ExoStreamHub.clearExplicitTargetSession();
                        JSONObject payload = new JSONObject();
                        try {
                            payload.put("workspaceDir", wsItem.workspaceDir);
                        } catch (Throwable err) {
                            ExoRemoteClient.logWarn("HostSwitcher", "switchWorkspacePayload", err);
                        }
                        dispatchDesktopControlActionAsync(ExoStreamHub.ACTION_SWITCH_WORKSPACE, payload, "正在切换电脑工作区…");
                        if (dlgRef[0] != null) dlgRef[0].dismiss();
                    });
                    listContainer.addView(wRow);
                }
            }

            // 电脑已连上但暂未拉到软件列表时，提供轻量刷新
            if (curHost != null && connectedNow && items.size() <= 1) {
                Button btnRefreshHosts = host.makeActionBtn("刷新电脑上的在线软件", theme.bg, theme.textPrimary);
                btnRefreshHosts.setTextSize(12f);
                host.applyBtnHeightSpec(btnRefreshHosts, 34, 12, 5);
                LinearLayout.LayoutParams rfLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rfLp.topMargin = host.dp(4);
                btnRefreshHosts.setLayoutParams(rfLp);
                btnRefreshHosts.setOnClickListener(v -> {
                    host.toast("正在刷新电脑软件列表…");
                    refreshHostsFromEngine.accept(true);
                });
                listContainer.addView(btnRefreshHosts);
            }

            if (curHost != null) {
                LinearLayout roomEntryWrap = new LinearLayout(host);
                roomEntryWrap.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams rwLp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rwLp.topMargin = host.dp(8);
                roomEntryWrap.setLayoutParams(rwLp);

                Button btnRoom = host.projectRoomButton(curHost);
                btnRoom.setOnClickListener(v -> {
                    if (dlgRef[0] != null) dlgRef[0].dismiss();
                    host.openProjectRoomDirect(curHost, "@all", false);
                });
                roomEntryWrap.addView(btnRoom);

                TextView tvRoomTip = new TextView(host);
                tvRoomTip.setText("多助手群聊与电脑原会话直聊也可直接从底部「群聊」进入");
                tvRoomTip.setTextColor(textMuted);
                tvRoomTip.setTextSize(11.4f);
                tvRoomTip.setPadding(host.dp(2), host.dp(5), 0, 0);
                roomEntryWrap.addView(tvRoomTip);
                listContainer.addView(roomEntryWrap);
            }
        };

        renderRef[0].run();
        if (initialHost != null) {
            refreshHostsFromEngine.accept(false);
        }

        dlgRef[0] = host.showThemedDialog(host.createThemedDialogBuilder()
                .setView(scroll)
                .setNegativeButton("关闭", null));
    }

    void showDesktopQuickControlDialog() {
        ThemeManager theme = host.currentTheme();
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        ScrollView scroll = new ScrollView(host);
        scroll.setBackgroundColor(Color.TRANSPARENT);
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(16), host.dp(18), host.dp(10));
        scroll.addView(box);

        TextView tvTitle = new TextView(host);
        tvTitle.setText("电脑实时控制");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(16f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        box.addView(tvTitle);

        ExoStreamHub.MirrorSnapshot mirror = host.latestStreamMirror != null
                ? host.latestStreamMirror : ExoStreamHub.getLatestMirror();
        boolean wsLive = ExoStreamHub.isStreamConnected();
        String wsNiceName = mirror != null ? formatFriendlyWorkspaceLabel(mirror.workspaceDir) : "";
        String statusLine = wsLive
                ? ("已与电脑实时连线" + (!wsNiceName.isEmpty() ? (" · " + wsNiceName) : ""))
                : "正在恢复与电脑的实时连线，稍等片刻即可操作";
        TextView tvSub = new TextView(host);
        tvSub.setText(statusLine);
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, host.dp(4), 0, host.dp(12));
        box.addView(tvSub);

        final AlertDialog[] dlgRef = new AlertDialog[1];

        // 1. 一键急停 / 恢复
        LinearLayout stopRow = new LinearLayout(host);
        stopRow.setOrientation(LinearLayout.HORIZONTAL);
        stopRow.setBaselineAligned(false);
        host.addFlexBtnHelper(stopRow, "一键急停电脑", theme.redTextHex(), "#FFFFFF", v -> {
            JSONObject p = new JSONObject();
            try {
                p.put("reason", "手机端手动触发急停");
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("DesktopControl", "emergencyStopPayload", err);
            }
            dispatchDesktopControlActionAsync(ExoStreamHub.ACTION_EMERGENCY_STOP, p, "正在向电脑发出急停指令…");
            if (dlgRef[0] != null) dlgRef[0].dismiss();
        });
        host.addFlexBtnHelper(stopRow, "恢复电脑执行", theme.bg, theme.textPrimary, v -> {
            dispatchDesktopControlActionAsync(ExoStreamHub.ACTION_EMERGENCY_RESUME, new JSONObject(), "正在恢复电脑执行状态…");
            if (dlgRef[0] != null) dlgRef[0].dismiss();
        });
        box.addView(stopRow);

        // 2. 蓝图待定草稿（仅在真有待确认草稿 > 0 时按需显示）
        int draftCount = mirror != null ? mirror.blueprintDraftCount : 0;
        final String curWsDir = mirror != null ? mirror.workspaceDir : "";
        if (draftCount > 0) {
            LinearLayout bpCard = host.makeCard(theme.surface, theme.border, 12);
            bpCard.setPadding(host.dp(12), host.dp(10), host.dp(12), host.dp(10));
            LinearLayout.LayoutParams bplp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            bplp.topMargin = host.dp(10);
            bpCard.setLayoutParams(bplp);

            TextView tvBpHead = new TextView(host);
            tvBpHead.setText("待确认方案草稿：" + draftCount + " 份");
            tvBpHead.setTextColor(textPrimary);
            tvBpHead.setTextSize(13f);
            tvBpHead.setTypeface(null, Typeface.BOLD);
            tvBpHead.setPadding(0, 0, 0, host.dp(8));
            bpCard.addView(tvBpHead);

            LinearLayout bpRow = new LinearLayout(host);
            bpRow.setOrientation(LinearLayout.HORIZONTAL);
            bpRow.setBaselineAligned(false);
            host.addFlexBtnHelper(bpRow, "采纳最新草稿", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
                JSONObject p = new JSONObject();
                try {
                    if (!curWsDir.isEmpty()) p.put("workspaceDir", curWsDir);
                } catch (Throwable err) {
                    ExoRemoteClient.logWarn("DesktopControl", "blueprintAdoptPayload", err);
                }
                dispatchDesktopControlActionAsync(ExoStreamHub.ACTION_BLUEPRINT_ADOPT, p, "正在采纳草稿…");
                if (dlgRef[0] != null) dlgRef[0].dismiss();
            });
            host.addFlexBtnHelper(bpRow, "放弃草稿", theme.bg, theme.textPrimary, v -> {
                JSONObject p = new JSONObject();
                try {
                    if (!curWsDir.isEmpty()) p.put("workspaceDir", curWsDir);
                } catch (Throwable err) {
                    ExoRemoteClient.logWarn("DesktopControl", "blueprintDiscardPayload", err);
                }
                dispatchDesktopControlActionAsync(ExoStreamHub.ACTION_BLUEPRINT_DISCARD, p, "正在放弃草稿…");
                if (dlgRef[0] != null) dlgRef[0].dismiss();
            });
            bpCard.addView(bpRow);
            box.addView(bpCard);
        }

        // 3. 撤回上一步改动 & 同步电脑最近对话
        LinearLayout utilRow = new LinearLayout(host);
        utilRow.setOrientation(LinearLayout.HORIZONTAL);
        utilRow.setBaselineAligned(false);
        LinearLayout.LayoutParams ulp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ulp.topMargin = host.dp(10);
        utilRow.setLayoutParams(ulp);
        host.addFlexBtnHelper(utilRow, "撤回电脑改动", theme.bg, theme.textPrimary, v -> {
            JSONObject p = new JSONObject();
            try {
                if (!curWsDir.isEmpty()) p.put("workspaceDir", curWsDir);
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("DesktopControl", "undoSnapshotPayload", err);
            }
            dispatchDesktopControlActionAsync(ExoStreamHub.ACTION_UNDO_SNAPSHOT, p, "正在撤回电脑上一步改动…");
            if (dlgRef[0] != null) dlgRef[0].dismiss();
        });
        host.addFlexBtnHelper(utilRow, "同步电脑对话", theme.bg, theme.textPrimary, v -> {
            if (mirror != null && !mirror.messages.isEmpty()) {
                host.appendMirrorMessagesTailToUi(mirror);
                host.toast("已同步 " + Math.min(6, mirror.messages.size()) + " 条电脑近期对话");
            } else if (ExoStreamHub.attachDesktopSession("auto", "", "", 40)) {
                host.toast("已请求同步电脑上的最近对话");
            } else {
                host.toast("当前尚未与电脑建立实时连线");
            }
            if (dlgRef[0] != null) dlgRef[0].dismiss();
        });
        box.addView(utilRow);

        dlgRef[0] = host.showThemedDialog(host.createThemedDialogBuilder()
                .setView(scroll)
                .setNeutralButton("切换助手 / 项目", (d, w) -> showAgentHostSwitcherDialog())
                .setNegativeButton("关闭", null));
    }

    void dispatchDesktopControlActionAsync(
            final String action, final JSONObject payload, final String pendingToast) {
        if (!ExoStreamHub.isStreamConnected()) {
            host.toastLong("电脑实时连线暂未就绪，请稍后再试");
            ExoStreamHub.ensureSyncedWithHostState(host.getApplicationContext());
            return;
        }
        if (pendingToast != null && !pendingToast.isEmpty()) {
            host.toast(pendingToast);
        }
        AppExecutors.runIo(() -> {
            ExoStreamHub.ControlActionResult res = ExoStreamHub.sendControlActionSync(
                    action, payload != null ? payload : new JSONObject(), ExoStreamHub.DEFAULT_CONTROL_TIMEOUT_MS);
            if (!res.sentOverStream) {
                host.runOnUiThread(() -> {
                    if (host.isFinishing() || host.isDestroyed()) return;
                    host.toastLong("指令未能发出，连接可能刚中断，请稍后重试");
                });
            }
        });
    }

    void showExternalWebBookmarkDialog() {
        ThemeManager theme = host.currentTheme();
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(host.dp(18), host.dp(16), host.dp(18), host.dp(8));

        TextView tvHead = new TextView(host);
        tvHead.setText("外部网页书签");
        tvHead.setTextColor(textPrimary);
        tvHead.setTextSize(15.5f);
        tvHead.setTypeface(null, Typeface.BOLD);
        box.addView(tvHead);

        TextView tvSub = new TextView(host);
        tvSub.setText("仅用于保存备用网页入口；日常连接电脑请在「连接我的电脑」使用原生加密引擎。");
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(12f);
        tvSub.setPadding(0, host.dp(4), 0, host.dp(10));
        box.addView(tvSub);

        RemoteWebChannelManager.Config cur = RemoteWebChannelManager.loadConfig(host);
        final EditText etUrl = host.makeStyledEdit(cur.url, "https://...", false);
        box.addView(etUrl);

        final EditText etLabel = host.makeStyledEdit(
                RemoteWebChannelManager.DEFAULT_LABEL.equals(cur.label) ? "" : cur.label,
                "书签名称（选填）", false);
        LinearLayout.LayoutParams lpLbl = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lpLbl.topMargin = host.dp(8);
        box.addView(etLabel, lpLbl);

        final AlertDialog[] dlgRef = new AlertDialog[1];
        LinearLayout btnRow = new LinearLayout(host);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setBaselineAligned(false);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams brLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        brLp.topMargin = host.dp(10);
        btnRow.setLayoutParams(brLp);

        host.addFlexBtnHelper(btnRow, "保存书签", theme.surface, theme.textPrimary, v -> {
            String valid = RemoteWebChannelManager.sanitizeAndValidateUrl(etUrl.getText().toString().trim());
            if (valid.isEmpty()) {
                host.toast("请输入以 https:// 开头的有效网址");
                return;
            }
            RemoteWebChannelManager.saveConfig(host, valid, MainActivity.resolveRemoteChannelLabel(etLabel.getText().toString()), false, cur.preferredBrowserPackage);
            host.toast("已保存网页书签");
            if (dlgRef[0] != null) dlgRef[0].dismiss();
        });
        host.addFlexBtnHelper(btnRow, "浏览器打开", theme.primaryBtnBg, theme.primaryBtnFg, v -> {
            String valid = RemoteWebChannelManager.sanitizeAndValidateUrl(etUrl.getText().toString().trim());
            if (valid.isEmpty()) {
                host.toast("请先填写有效网址");
                return;
            }
            RemoteWebChannelManager.saveConfig(host, valid, MainActivity.resolveRemoteChannelLabel(etLabel.getText().toString()), false, cur.preferredBrowserPackage);
            if (dlgRef[0] != null) dlgRef[0].dismiss();
            if (!RemoteWebChannelManager.openInCustomTab(host, valid, theme.isDark, cur.preferredBrowserPackage)) {
                host.toastLong("未能拉起本机浏览器");
            }
        });
        box.addView(btnRow);

        dlgRef[0] = host.showThemedDialog(host.createThemedDialogBuilder()
                .setView(box)
                .setNeutralButton("清空", (d, w) -> {
                    RemoteWebChannelManager.clearConfig(host);
                    host.toast("已清空外部网页书签");
                })
                .setNegativeButton("关闭", null));
    }
}
