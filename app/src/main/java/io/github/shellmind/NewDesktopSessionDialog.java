package io.github.shellmind;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.InputType;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 手机端直接新建电脑 AI 对话弹窗：
 * - 统一采用 ThemeManager 暖纸白 / 墨绿深色双态主题与低饱和圆角胶囊，零彩色 Emoji；
 * - 实时读取电脑在线宿主、支持状态、可选项目与可选模型，绝不隐藏真实限制或写假绿逻辑；
 * - 渐进披露：自定义标题默认收起、模型仅在当前宿主支持选择时出现；失败时保留用户输入与选择。
 */
final class NewDesktopSessionDialog {

    interface Callback {
        void onCreated(RemoteCodexChat.CreatedDesktopSession created, String initialPrompt);
    }

    private NewDesktopSessionDialog() {}

    static void show(
            Activity activity,
            ThemeManager theme,
            ExoHostProfileStore.HostProfile host,
            String preferredHostId,
            String preferredWorkspaceDir,
            Callback callback
    ) {
        showAndReturn(activity, theme, host, preferredHostId, preferredWorkspaceDir, callback);
    }

    static Dialog showAndReturn(
            Activity activity,
            ThemeManager theme,
            ExoHostProfileStore.HostProfile host,
            String preferredHostId,
            String preferredWorkspaceDir,
            Callback callback
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || host == null) {
            return null;
        }
        final ThemeManager t = theme != null ? theme : ThemeManager.load(activity);
        final Dialog dlg = new Dialog(activity, t.isDark
                ? android.R.style.Theme_DeviceDefault_Dialog
                : android.R.style.Theme_DeviceDefault_Light_Dialog);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        final RemoteCodexChat client = new RemoteCodexChat(activity, host);
        final AtomicInteger loadSeq = new AtomicInteger(0);

        final StateHolder holder = new StateHolder(preferredHostId, preferredWorkspaceDir);

        // 外层圆角卡片
        LinearLayout card = col(activity);
        card.setBackground(cardFill(activity, t.surface, t.borderStrong, 18));
        card.setPadding(dp(activity, 18), dp(activity, 16), dp(activity, 18), dp(activity, 14));

        // 顶栏：图标 + 标题 + 刷新
        LinearLayout headerRow = row(activity);
        ImageView ivIcon = new ImageView(activity);
        ivIcon.setImageDrawable(MonoIcons.create(activity, MonoIcons.Icon.MONITOR, 18, color(t.accentTextHex())));
        LinearLayout.LayoutParams iconLp = new LinearLayout.LayoutParams(dp(activity, 18), dp(activity, 18));
        iconLp.setMarginEnd(dp(activity, 8));
        headerRow.addView(ivIcon, iconLp);

        TextView tvTitle = label(activity, "新建电脑 AI 对话", 16.5f, t.textPrimary, true);
        headerRow.addView(tvTitle, flex());

        TextView btnRefresh = label(activity, "刷新", 13f, t.accentTextHex(), true);
        btnRefresh.setGravity(Gravity.CENTER);
        btnRefresh.setMinWidth(dp(activity, 48));
        btnRefresh.setMinHeight(dp(activity, 48));
        btnRefresh.setPadding(dp(activity, 10), dp(activity, 6), dp(activity, 4), dp(activity, 6));
        btnRefresh.setClickable(true);
        btnRefresh.setFocusable(true);
        headerRow.addView(btnRefresh);
        card.addView(headerRow);

        // 可滚动主体（兼容小屏和软键盘弹起）
        ScrollView bodyScroll = new ScrollView(activity);
        bodyScroll.setVerticalScrollBarEnabled(false);
        bodyScroll.setFillViewport(false);
        LinearLayout body = col(activity);
        bodyScroll.addView(body, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        LinearLayout.LayoutParams scrollLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        scrollLp.topMargin = dp(activity, 4);
        scrollLp.bottomMargin = dp(activity, 10);
        card.addView(bodyScroll, scrollLp);

        // 状态提示条（加载中 / 旧版电脑 / 目录错误 / 暂无可用宿主）
        TextView tvStatusBanner = label(activity, "正在读取电脑在线 AI 与项目…", 12.4f, t.textSecondary, false);
        tvStatusBanner.setPadding(dp(activity, 12), dp(activity, 9), dp(activity, 12), dp(activity, 9));
        tvStatusBanner.setBackground(cardFill(activity, t.inputBg, t.border, 12));
        tvStatusBanner.setLineSpacing(dp(activity, 2), 1.0f);
        LinearLayout.LayoutParams bannerLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        bannerLp.bottomMargin = dp(activity, 10);
        body.addView(tvStatusBanner, bannerLp);

        // 区块 1：选择电脑 AI
        body.addView(sectionTitle(activity, "选择电脑 AI", t));
        HorizontalScrollView hostScroll = new HorizontalScrollView(activity);
        hostScroll.setHorizontalScrollBarEnabled(false);
        hostScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout hostChipRow = row(activity);
        hostChipRow.setPadding(0, dp(activity, 4), 0, dp(activity, 4));
        hostScroll.addView(hostChipRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(hostScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 不可用宿主的温和原因说明
        TextView tvHostHint = label(activity, "", 12f, t.amberTextHex(), false);
        tvHostHint.setPadding(dp(activity, 10), dp(activity, 7), dp(activity, 10), dp(activity, 7));
        tvHostHint.setBackground(cardFill(activity, t.amberSoftHex(), null, 10));
        tvHostHint.setLineSpacing(dp(activity, 2), 1.0f);
        tvHostHint.setVisibility(View.GONE);
        LinearLayout.LayoutParams hhLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        hhLp.topMargin = dp(activity, 4);
        body.addView(tvHostHint, hhLp);

        // 区块 2：所属项目（可选）
        TextView tvWorkspaceHead = sectionTitle(activity, "所属项目（可选）", t);
        LinearLayout.LayoutParams whLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        whLp.topMargin = dp(activity, 10);
        body.addView(tvWorkspaceHead, whLp);

        HorizontalScrollView wsScroll = new HorizontalScrollView(activity);
        wsScroll.setHorizontalScrollBarEnabled(false);
        wsScroll.setOverScrollMode(View.OVER_SCROLL_NEVER);
        LinearLayout wsChipRow = row(activity);
        wsChipRow.setPadding(0, dp(activity, 4), 0, dp(activity, 4));
        wsScroll.addView(wsChipRow, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        body.addView(wsScroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 区块 3：模型（可选，仅在选中宿主带 models 时出现）
        LinearLayout modelRow = row(activity);
        modelRow.setMinimumHeight(dp(activity, 48));
        modelRow.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        modelRow.setBackground(cardFill(activity, t.bg, t.border, 12));
        modelRow.setClickable(true);
        modelRow.setFocusable(true);
        modelRow.setVisibility(View.GONE);

        TextView tvModelText = label(activity, "模型：跟随电脑默认 ▾", 13.2f, t.textPrimary, false);
        tvModelText.setSingleLine(true);
        tvModelText.setEllipsize(TextUtils.TruncateAt.END);
        modelRow.addView(tvModelText, flex());

        LinearLayout.LayoutParams mrLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        mrLp.topMargin = dp(activity, 10);
        body.addView(modelRow, mrLp);

        // 区块 4：第一句话
        TextView tvPromptHead = sectionTitle(activity, "第一句话", t);
        LinearLayout.LayoutParams phLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        phLp.topMargin = dp(activity, 12);
        body.addView(tvPromptHead, phLp);

        EditText etPrompt = new EditText(activity);
        etPrompt.setHint("输入第一句话，电脑端会直接开启新对话并回复…");
        etPrompt.setTextSize(14.5f);
        etPrompt.setTextColor(color(t.textPrimary));
        etPrompt.setHintTextColor(color(t.textMuted));
        etPrompt.setBackground(cardFill(activity, t.inputBg, t.border, 14));
        etPrompt.setPadding(dp(activity, 13), dp(activity, 10), dp(activity, 13), dp(activity, 10));
        etPrompt.setGravity(Gravity.TOP | Gravity.START);
        etPrompt.setMinLines(3);
        etPrompt.setMaxLines(6);
        etPrompt.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_FLAG_MULTI_LINE
                | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        LinearLayout.LayoutParams prLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prLp.topMargin = dp(activity, 6);
        body.addView(etPrompt, prLp);

        // 渐进披露：自定义会话标题（默认收起）
        TextView tvTitleToggle = label(activity, "自定义会话标题（可选）", 12.6f, t.accentTextHex(), false);
        tvTitleToggle.setGravity(Gravity.CENTER_VERTICAL);
        tvTitleToggle.setMinHeight(dp(activity, 44));
        tvTitleToggle.setPadding(dp(activity, 2), dp(activity, 6), dp(activity, 8), dp(activity, 4));
        tvTitleToggle.setClickable(true);
        tvTitleToggle.setFocusable(true);
        LinearLayout.LayoutParams ttLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        ttLp.topMargin = dp(activity, 4);
        body.addView(tvTitleToggle, ttLp);

        EditText etTitle = new EditText(activity);
        etTitle.setHint("留空则根据第一句话自动命名");
        etTitle.setTextSize(14f);
        etTitle.setTextColor(color(t.textPrimary));
        etTitle.setHintTextColor(color(t.textMuted));
        etTitle.setBackground(cardFill(activity, t.inputBg, t.border, 12));
        etTitle.setPadding(dp(activity, 12), dp(activity, 10), dp(activity, 12), dp(activity, 10));
        etTitle.setSingleLine(true);
        etTitle.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_SENTENCES);
        etTitle.setVisibility(View.GONE);
        LinearLayout.LayoutParams etTitleLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        etTitleLp.bottomMargin = dp(activity, 4);
        body.addView(etTitle, etTitleLp);

        tvTitleToggle.setOnClickListener(v -> {
            if (holder.submitting) return;
            holder.customTitleExpanded = !holder.customTitleExpanded;
            etTitle.setVisibility(holder.customTitleExpanded ? View.VISIBLE : View.GONE);
            tvTitleToggle.setText(holder.customTitleExpanded
                    ? "收起自定义标题"
                    : "自定义会话标题（可选）");
            if (holder.customTitleExpanded) {
                etTitle.requestFocus();
            }
        });

        // 提交失败红底轻提示区
        TextView tvError = label(activity, "", 12.4f, t.redTextHex(), false);
        tvError.setPadding(dp(activity, 12), dp(activity, 9), dp(activity, 12), dp(activity, 9));
        tvError.setBackground(cardFill(activity, t.redSoftHex(), null, 12));
        tvError.setLineSpacing(dp(activity, 2), 1.0f);
        tvError.setVisibility(View.GONE);
        LinearLayout.LayoutParams errLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        errLp.topMargin = dp(activity, 8);
        body.addView(tvError, errLp);

        // 底部操作行：取消 + 开启电脑新对话
        LinearLayout footerRow = row(activity);
        footerRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);

        Button btnCancel = makeButton(activity, "取消", false, t);
        btnCancel.setOnClickListener(v -> {
            if (!holder.submitting) {
                dlg.dismiss();
            }
        });
        footerRow.addView(btnCancel, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 48)));

        Button btnCreate = makeButton(activity, "开启电脑新对话", true, t);
        LinearLayout.LayoutParams createLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 48));
        createLp.setMarginStart(dp(activity, 10));
        footerRow.addView(btnCreate, createLp);
        card.addView(footerRow);

        final Runnable[] renderAll = new Runnable[1];
        renderAll[0] = () -> {
            // 1. 顶部状态提示条
            if (holder.loadingCatalog) {
                tvStatusBanner.setVisibility(View.VISIBLE);
                tvStatusBanner.setText("正在读取电脑在线 AI 与项目…");
                tvStatusBanner.setTextColor(color(t.textSecondary));
                tvStatusBanner.setBackground(cardFill(activity, t.inputBg, t.border, 12));
            } else if (!holder.catalogError.isEmpty()) {
                tvStatusBanner.setVisibility(View.VISIBLE);
                tvStatusBanner.setText(holder.catalogError);
                tvStatusBanner.setTextColor(color(t.redTextHex()));
                tvStatusBanner.setBackground(cardFill(activity, t.redSoftHex(), null, 12));
            } else if (holder.catalog != null && holder.catalog.legacyServer) {
                tvStatusBanner.setVisibility(View.VISIBLE);
                tvStatusBanner.setText("电脑端暂未升级到支持手机新建会话的版本，请先更新电脑版外骨骼。");
                tvStatusBanner.setTextColor(color(t.amberTextHex()));
                tvStatusBanner.setBackground(cardFill(activity, t.amberSoftHex(), null, 12));
            } else if (holder.catalog != null && holder.catalog.hosts.isEmpty()) {
                tvStatusBanner.setVisibility(View.VISIBLE);
                tvStatusBanner.setText("当前电脑端还没有检测到可新建的在线 AI，请先在电脑上打开对应软件后点右上角「刷新」。");
                tvStatusBanner.setTextColor(color(t.amberTextHex()));
                tvStatusBanner.setBackground(cardFill(activity, t.amberSoftHex(), null, 12));
            } else if (holder.catalog != null && !holder.catalog.hasAnyCreatableHost()) {
                String summaryReason = firstUnavailableHostReason(holder.catalog.hosts);
                tvStatusBanner.setVisibility(View.VISIBLE);
                tvStatusBanner.setText(!summaryReason.isEmpty()
                        ? ("当前电脑 AI 均暂不支持远程新建：" + summaryReason)
                        : "当前电脑 AI 均暂不支持在手机端直接新建对话，请先在电脑端检查软件状态。");
                tvStatusBanner.setTextColor(color(t.amberTextHex()));
                tvStatusBanner.setBackground(cardFill(activity, t.amberSoftHex(), null, 12));
            } else {
                tvStatusBanner.setVisibility(View.GONE);
            }

            // 2. 宿主胶囊列表
            hostChipRow.removeAllViews();
            List<RemoteCodexChat.CreatableHost> hosts = holder.catalog != null
                    ? holder.catalog.hosts
                    : Collections.emptyList();
            if (hosts.isEmpty()) {
                TextView emptyHost = label(activity,
                        holder.loadingCatalog ? "读取中…" : "暂无可选项", 12.6f, t.textMuted, false);
                emptyHost.setPadding(dp(activity, 4), dp(activity, 8), dp(activity, 4), dp(activity, 8));
                hostChipRow.addView(emptyHost);
            } else {
                for (int i = 0; i < hosts.size(); i++) {
                    final RemoteCodexChat.CreatableHost h = hosts.get(i);
                    boolean selected = holder.selectedHost != null
                            && holder.selectedHost.hostId.equalsIgnoreCase(h.hostId)
                            && h.supportsCreateLive;
                    TextView pill = buildSelectableChip(activity, t, h.displayName(), selected, h.supportsCreateLive);
                    pill.setOnClickListener(v -> {
                        if (holder.submitting) return;
                        tvError.setVisibility(View.GONE);
                        if (!h.supportsCreateLive) {
                            String reason = !h.createUnavailableReason.isEmpty()
                                    ? h.createUnavailableReason
                                    : "当前暂不支持在手机端直接新建对话";
                            holder.unavailableHint = h.displayName() + "：" + reason;
                            renderAll[0].run();
                            return;
                        }
                        holder.unavailableHint = "";
                        boolean hostChanged = holder.selectedHost == null
                                || !holder.selectedHost.hostId.equalsIgnoreCase(h.hostId);
                        holder.selectedHost = h;
                        if (hostChanged) {
                            holder.selectedModel = null;
                        }
                        renderAll[0].run();
                    });
                    LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 42));
                    if (i > 0) plp.setMarginStart(dp(activity, 8));
                    hostChipRow.addView(pill, plp);
                }
            }

            if (!holder.unavailableHint.isEmpty()) {
                tvHostHint.setText(holder.unavailableHint);
                tvHostHint.setVisibility(View.VISIBLE);
            } else {
                tvHostHint.setVisibility(View.GONE);
            }

            // 3. 所属项目胶囊（只显示人类 name，绝不展示原始路径）
            wsChipRow.removeAllViews();
            boolean defaultWsSelected = holder.selectedWorkspaceDir.isEmpty();
            TextView defaultWsChip = buildSelectableChip(activity, t, "不限 / 默认", defaultWsSelected, true);
            defaultWsChip.setOnClickListener(v -> {
                if (holder.submitting) return;
                holder.selectedWorkspaceDir = "";
                renderAll[0].run();
            });
            wsChipRow.addView(defaultWsChip, new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 42)));

            List<RemoteCodexChat.WorkspaceOption> workspaces = holder.catalog != null
                    ? holder.catalog.workspaces
                    : Collections.emptyList();
            for (int i = 0; i < workspaces.size(); i++) {
                final RemoteCodexChat.WorkspaceOption w = workspaces.get(i);
                boolean selected = !holder.selectedWorkspaceDir.isEmpty()
                        && ProjectRoomClient.sameWorkspaceDir(holder.selectedWorkspaceDir, w.workspaceDir);
                String safeLabel = safeWorkspaceChipLabel(w);
                TextView chip = buildSelectableChip(activity, t, safeLabel, selected, true);
                chip.setOnClickListener(v -> {
                    if (holder.submitting) return;
                    holder.selectedWorkspaceDir = w.workspaceDir;
                    renderAll[0].run();
                });
                LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 42));
                wlp.setMarginStart(dp(activity, 8));
                wsChipRow.addView(chip, wlp);
            }

            // 4. 模型选择条（仅在当前选中宿主提供 models 时显示）
            if (holder.selectedHost != null && !holder.selectedHost.models.isEmpty()) {
                modelRow.setVisibility(View.VISIBLE);
                String modelLabel = holder.selectedModel != null
                        ? holder.selectedModel.label
                        : "跟随电脑默认";
                tvModelText.setText("模型：" + modelLabel + " ▾");
            } else {
                modelRow.setVisibility(View.GONE);
            }

            // 5. 刷新与提交按钮状态
            btnRefresh.setText(holder.loadingCatalog ? "刷新中…" : "刷新");
            btnRefresh.setEnabled(!holder.loadingCatalog && !holder.submitting);
            btnRefresh.setAlpha(btnRefresh.isEnabled() ? 1f : 0.48f);

            boolean canSubmit = !holder.loadingCatalog
                    && !holder.submitting
                    && holder.selectedHost != null
                    && holder.selectedHost.supportsCreateLive
                    && (holder.catalog == null || !holder.catalog.legacyServer);
            btnCreate.setEnabled(canSubmit);
            btnCreate.setAlpha(canSubmit ? 1f : 0.48f);
            btnCreate.setText(holder.submitting ? "正在电脑端开启…" : "开启电脑新对话");
            btnCancel.setEnabled(!holder.submitting);
            btnCancel.setAlpha(holder.submitting ? 0.5f : 1f);
            etPrompt.setEnabled(!holder.submitting);
            etTitle.setEnabled(!holder.submitting);
            dlg.setCancelable(!holder.submitting);
        };

        // 点击模型选择条弹出简洁单选弹窗
        modelRow.setOnClickListener(v -> {
            if (holder.submitting || holder.selectedHost == null || holder.selectedHost.models.isEmpty()) return;
            showModelPickerDialog(activity, t, holder.selectedHost.models, holder.selectedModel, picked -> {
                holder.selectedModel = picked;
                renderAll[0].run();
            });
        });

        // 异步读取电脑在线 AI、项目与模型
        final Runnable fetchCatalog = () -> {
            final int seq = loadSeq.incrementAndGet();
            holder.loadingCatalog = true;
            holder.catalogError = "";
            holder.unavailableHint = "";
            renderAll[0].run();
            AppExecutors.runIo(() -> {
                try {
                    RemoteCodexChat.DesktopCatalogSnapshot snap = client.fetchCreateCatalog();
                    AppExecutors.postMain(() -> {
                        if (activity.isFinishing() || activity.isDestroyed() || !dlg.isShowing() || seq != loadSeq.get()) {
                            return;
                        }
                        holder.loadingCatalog = false;
                        holder.catalog = snap;
                        String prevHostId = holder.selectedHost != null
                                ? holder.selectedHost.hostId
                                : holder.preferredHostId;
                        RemoteCodexChat.CreatableHost nextHost = selectDefaultHost(snap.hosts, prevHostId);
                        boolean hostChanged = holder.selectedHost == null || nextHost == null
                                || !holder.selectedHost.hostId.equalsIgnoreCase(nextHost.hostId);
                        holder.selectedHost = nextHost;
                        if (hostChanged) {
                            holder.selectedModel = null;
                        }
                        if (!holder.workspaceInitialized) {
                            holder.selectedWorkspaceDir = resolveInitialWorkspaceDir(
                                    snap.workspaces, holder.preferredWorkspaceDir);
                            holder.workspaceInitialized = true;
                        }
                        renderAll[0].run();
                    });
                } catch (Exception e) {
                    final String msg = extractFriendlyError(e, "暂时无法读取电脑在线 AI，请确认电脑已连接后点「刷新」。");
                    AppExecutors.postMain(() -> {
                        if (activity.isFinishing() || activity.isDestroyed() || !dlg.isShowing() || seq != loadSeq.get()) {
                            return;
                        }
                        holder.loadingCatalog = false;
                        holder.catalogError = msg;
                        renderAll[0].run();
                    });
                }
            });
        };

        btnRefresh.setOnClickListener(v -> {
            if (!holder.loadingCatalog && !holder.submitting) {
                fetchCatalog.run();
            }
        });

        // 提交新建请求
        btnCreate.setOnClickListener(v -> {
            if (holder.submitting || holder.loadingCatalog) return;
            if (holder.selectedHost == null || !holder.selectedHost.supportsCreateLive) {
                tvError.setText("请先选择一个支持远程新建的电脑 AI。");
                tvError.setVisibility(View.VISIBLE);
                return;
            }
            String promptText = etPrompt.getText() != null ? etPrompt.getText().toString().trim() : "";
            if (promptText.isEmpty()) {
                tvError.setText("请先输入第一句话，电脑端将以此开启新对话。");
                tvError.setVisibility(View.VISIBLE);
                etPrompt.requestFocus();
                return;
            }
            String customTitle = holder.customTitleExpanded && etTitle.getText() != null
                    ? etTitle.getText().toString().trim()
                    : "";
            final String targetHostId = holder.selectedHost.hostId;
            final String targetWorkspaceDir = holder.selectedWorkspaceDir;
            final String targetModelId = holder.selectedModel != null ? holder.selectedModel.id : "";
            final String targetProvider = holder.selectedModel != null ? holder.selectedModel.provider : "";
            final String submitSig = targetHostId + "\n" + targetWorkspaceDir + "\n"
                    + targetModelId + "\n" + targetProvider + "\n" + customTitle + "\n" + promptText;
            if (!submitSig.equals(holder.lastSubmitSignature) || holder.pendingRequestId.isEmpty()) {
                holder.lastSubmitSignature = submitSig;
                holder.pendingRequestId = UUID.randomUUID().toString();
            }
            final String reqId = holder.pendingRequestId;

            tvError.setVisibility(View.GONE);
            holder.submitting = true;
            renderAll[0].run();

            AppExecutors.runIo(() -> {
                try {
                    RemoteCodexChat.CreatedDesktopSession created = client.createDesktopSession(
                            targetHostId,
                            promptText,
                            customTitle,
                            targetWorkspaceDir,
                            targetModelId,
                            targetProvider,
                            reqId);
                    AppExecutors.postMain(() -> {
                        if (activity.isFinishing() || activity.isDestroyed()) return;
                        holder.submitting = false;
                        if (dlg.isShowing()) {
                            dlg.dismiss();
                        }
                        if (callback != null) {
                            callback.onCreated(created, promptText);
                        }
                    });
                } catch (Exception e) {
                    final String msg = extractFriendlyError(e, "开启电脑新对话失败，请检查电脑连接后重试。");
                    AppExecutors.postMain(() -> {
                        if (activity.isFinishing() || activity.isDestroyed() || !dlg.isShowing()) return;
                        holder.submitting = false;
                        tvError.setText(msg);
                        tvError.setVisibility(View.VISIBLE);
                        renderAll[0].run();
                    });
                }
            });
        });

        dlg.setContentView(card);
        dlg.show();
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int maxW = Math.min(dp(activity, 440), Math.round(screenW * 0.92f));
            win.setLayout(maxW, WindowManager.LayoutParams.WRAP_CONTENT);
            win.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }

        fetchCatalog.run();
        return dlg;
    }

    // ==================== 纯静态选择与展示辅助（JVM 可单测） ====================

    static RemoteCodexChat.CreatableHost selectDefaultHost(
            List<RemoteCodexChat.CreatableHost> hosts,
            String preferredHostId
    ) {
        if (hosts == null || hosts.isEmpty()) return null;
        String pref = RemoteCodexChat.cleanText(preferredHostId);
        if (!pref.isEmpty()) {
            for (RemoteCodexChat.CreatableHost h : hosts) {
                if (h != null && h.supportsCreateLive && h.hostId.equalsIgnoreCase(pref)) {
                    return h;
                }
            }
        }
        for (RemoteCodexChat.CreatableHost h : hosts) {
            if (h != null && h.supportsCreateLive) {
                return h;
            }
        }
        return null;
    }

    static String resolveInitialWorkspaceDir(
            List<RemoteCodexChat.WorkspaceOption> workspaces,
            String preferredWorkspaceDir
    ) {
        String pref = RemoteCodexChat.cleanText(preferredWorkspaceDir);
        if (pref.isEmpty() || workspaces == null || workspaces.isEmpty()) return "";
        for (RemoteCodexChat.WorkspaceOption w : workspaces) {
            if (w != null && !w.workspaceDir.isEmpty()
                    && ProjectRoomClient.sameWorkspaceDir(pref, w.workspaceDir)) {
                return w.workspaceDir;
            }
        }
        return "";
    }

    static String safeWorkspaceChipLabel(RemoteCodexChat.WorkspaceOption option) {
        if (option == null) return "未命名项目";
        String rawName = RemoteCodexChat.cleanText(option.name);
        if (!rawName.isEmpty() && !MobileRedesignViews.isBareAbsoluteDiskPath(rawName)) {
            return rawName;
        }
        String leaf = RemoteCodexChat.resolveScopeName("", option.workspaceDir);
        return !leaf.isEmpty() && !MobileRedesignViews.isBareAbsoluteDiskPath(leaf) ? leaf : "未命名项目";
    }

    private static String firstUnavailableHostReason(List<RemoteCodexChat.CreatableHost> hosts) {
        if (hosts == null) return "";
        for (RemoteCodexChat.CreatableHost h : hosts) {
            if (h != null && !h.supportsCreateLive && !h.createUnavailableReason.isEmpty()) {
                return h.createUnavailableReason;
            }
        }
        return "";
    }

    private static String extractFriendlyError(Exception e, String fallback) {
        if (e != null && e.getMessage() != null && !e.getMessage().trim().isEmpty()) {
            return e.getMessage().trim();
        }
        return fallback;
    }

    // ==================== 模型选择子弹窗 ====================

    private interface ModelPickCallback {
        void onPicked(RemoteCodexChat.ModelOption picked);
    }

    private static void showModelPickerDialog(
            Activity activity,
            ThemeManager t,
            List<RemoteCodexChat.ModelOption> models,
            RemoteCodexChat.ModelOption current,
            ModelPickCallback onPick
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        Dialog picker = new Dialog(activity, t.isDark
                ? android.R.style.Theme_DeviceDefault_Dialog
                : android.R.style.Theme_DeviceDefault_Light_Dialog);
        picker.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = col(activity);
        card.setBackground(cardFill(activity, t.surface, t.borderStrong, 18));
        card.setPadding(dp(activity, 16), dp(activity, 16), dp(activity, 16), dp(activity, 12));

        TextView head = label(activity, "选择模型", 15.5f, t.textPrimary, true);
        head.setPadding(dp(activity, 2), 0, dp(activity, 2), dp(activity, 10));
        card.addView(head);

        ScrollView sv = new ScrollView(activity);
        sv.setVerticalScrollBarEnabled(false);
        LinearLayout list = col(activity);
        sv.addView(list, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        card.addView(sv, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // 第一项：跟随电脑默认
        list.addView(buildModelPickerRow(activity, t, "跟随电脑默认", "", current == null, () -> {
            picker.dismiss();
            if (onPick != null) onPick.onPicked(null);
        }));

        for (final RemoteCodexChat.ModelOption m : models) {
            if (m == null) continue;
            boolean selected = current != null
                    && current.id.equals(m.id)
                    && current.provider.equals(m.provider);
            list.addView(buildModelPickerRow(activity, t, m.label, m.provider, selected, () -> {
                picker.dismiss();
                if (onPick != null) onPick.onPicked(m);
            }));
        }

        LinearLayout foot = row(activity);
        foot.setGravity(Gravity.END);
        foot.setPadding(0, dp(activity, 8), 0, 0);
        Button close = makeButton(activity, "关闭", false, t);
        close.setOnClickListener(v -> picker.dismiss());
        foot.addView(close, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, dp(activity, 44)));
        card.addView(foot);

        picker.setContentView(card);
        picker.show();
        Window win = picker.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = activity.getResources().getDisplayMetrics().widthPixels;
            int maxW = Math.min(dp(activity, 380), Math.round(screenW * 0.86f));
            win.setLayout(maxW, WindowManager.LayoutParams.WRAP_CONTENT);
        }
    }

    private static View buildModelPickerRow(
            Context ctx,
            ThemeManager t,
            String mainText,
            String subText,
            boolean selected,
            Runnable onClick
    ) {
        LinearLayout item = row(ctx);
        item.setMinimumHeight(dp(ctx, 48));
        item.setPadding(dp(ctx, 12), dp(ctx, 10), dp(ctx, 12), dp(ctx, 10));
        item.setBackground(cardFill(ctx,
                selected ? t.accentSoftHex() : t.bg,
                selected ? t.accent : t.border,
                12));
        item.setClickable(true);
        item.setFocusable(true);

        LinearLayout textCol = col(ctx);
        TextView tvMain = label(ctx, mainText, 14f, selected ? t.accentTextHex() : t.textPrimary, selected);
        tvMain.setSingleLine(true);
        tvMain.setEllipsize(TextUtils.TruncateAt.END);
        textCol.addView(tvMain);
        if (subText != null && !subText.isEmpty()) {
            TextView tvSub = label(ctx, subText, 11.4f, t.textMuted, false);
            tvSub.setSingleLine(true);
            tvSub.setEllipsize(TextUtils.TruncateAt.END);
            textCol.addView(tvSub);
        }
        item.addView(textCol, flex());

        if (selected) {
            ImageView ivCheck = new ImageView(ctx);
            ivCheck.setImageDrawable(MonoIcons.create(ctx, MonoIcons.Icon.CHECK, 16, color(t.accentTextHex())));
            item.addView(ivCheck, new LinearLayout.LayoutParams(dp(ctx, 16), dp(ctx, 16)));
        }

        item.setOnClickListener(v -> {
            if (onClick != null) onClick.run();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.bottomMargin = dp(ctx, 6);
        item.setLayoutParams(lp);
        return item;
    }

    // ==================== 内部状态与轻量 UI 构建工具 ====================

    private static final class StateHolder {
        final String preferredHostId;
        final String preferredWorkspaceDir;
        boolean loadingCatalog = true;
        boolean submitting = false;
        boolean customTitleExpanded = false;
        boolean workspaceInitialized = false;
        String catalogError = "";
        String unavailableHint = "";
        RemoteCodexChat.DesktopCatalogSnapshot catalog;
        RemoteCodexChat.CreatableHost selectedHost;
        String selectedWorkspaceDir = "";
        RemoteCodexChat.ModelOption selectedModel;
        String lastSubmitSignature = "";
        String pendingRequestId = "";

        StateHolder(String preferredHostId, String preferredWorkspaceDir) {
            this.preferredHostId = RemoteCodexChat.cleanText(preferredHostId);
            this.preferredWorkspaceDir = RemoteCodexChat.cleanText(preferredWorkspaceDir);
        }
    }

    private static TextView buildSelectableChip(
            Context ctx,
            ThemeManager t,
            String text,
            boolean selected,
            boolean enabledLook
    ) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(13f);
        tv.setSingleLine(true);
        tv.setGravity(Gravity.CENTER);
        tv.setMinHeight(dp(ctx, 42));
        tv.setPadding(dp(ctx, 14), dp(ctx, 8), dp(ctx, 14), dp(ctx, 8));
        tv.setClickable(true);
        tv.setFocusable(true);
        if (selected && enabledLook) {
            tv.setTypeface(null, Typeface.BOLD);
            tv.setTextColor(color(t.accentTextHex()));
            tv.setBackground(cardFill(ctx, t.accentSoftHex(), t.accent, 99));
            tv.setAlpha(1f);
        } else if (enabledLook) {
            tv.setTypeface(null, Typeface.NORMAL);
            tv.setTextColor(color(t.textPrimary));
            tv.setBackground(cardFill(ctx, t.bg, t.border, 99));
            tv.setAlpha(1f);
        } else {
            tv.setTypeface(null, Typeface.NORMAL);
            tv.setTextColor(color(t.textMuted));
            tv.setBackground(cardFill(ctx, t.bg, t.border, 99));
            tv.setAlpha(0.50f);
        }
        return tv;
    }

    private static TextView sectionTitle(Context ctx, String text, ThemeManager t) {
        TextView tv = label(ctx, text, 12.2f, t.textSecondary, true);
        tv.setPadding(dp(ctx, 2), dp(ctx, 2), dp(ctx, 2), dp(ctx, 2));
        return tv;
    }

    private static TextView label(Context ctx, String text, float sp, String colorHex, boolean bold) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextSize(sp);
        tv.setTextColor(color(colorHex));
        if (bold) tv.setTypeface(null, Typeface.BOLD);
        return tv;
    }

    private static Button makeButton(Context ctx, String text, boolean primary, ThemeManager t) {
        Button b = new Button(ctx);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13.8f);
        b.setTypeface(null, Typeface.BOLD);
        b.setMinHeight(dp(ctx, 48));
        b.setMinimumHeight(dp(ctx, 48));
        b.setMinWidth(dp(ctx, 64));
        b.setMinimumWidth(dp(ctx, 64));
        b.setPadding(dp(ctx, 16), dp(ctx, 8), dp(ctx, 16), dp(ctx, 8));
        b.setTextColor(color(primary ? t.primaryBtnFg : t.textPrimary));
        b.setBackground(cardFill(ctx, primary ? t.primaryBtnBg : t.bg, primary ? null : t.border, 12));
        return b;
    }

    private static LinearLayout col(Context ctx) {
        LinearLayout x = new LinearLayout(ctx);
        x.setOrientation(LinearLayout.VERTICAL);
        return x;
    }

    private static LinearLayout row(Context ctx) {
        LinearLayout x = new LinearLayout(ctx);
        x.setOrientation(LinearLayout.HORIZONTAL);
        x.setGravity(Gravity.CENTER_VERTICAL);
        x.setBaselineAligned(false);
        return x;
    }

    private static LinearLayout.LayoutParams flex() {
        return new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
    }

    private static GradientDrawable cardFill(Context ctx, String fillHex, String strokeHex, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(ctx, radiusDp));
        d.setColor(color(fillHex));
        if (strokeHex != null && !strokeHex.isEmpty()) {
            d.setStroke(Math.max(1, dp(ctx, 1) / 2), color(strokeHex));
        }
        return d;
    }

    private static int dp(Context ctx, int n) {
        return Math.round(n * ctx.getResources().getDisplayMetrics().density);
    }

    private static int color(String hex) {
        return ThemeManager.parseColorSafe(hex, Color.GRAY);
    }
}
