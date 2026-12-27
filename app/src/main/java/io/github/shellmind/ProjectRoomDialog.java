package io.github.shellmind;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.function.Consumer;
import static io.github.shellmind.ProjectRoomClient.*;

/** Foreground room. Drafts and reading positions belong to the selected pairing and room. */
final class ProjectRoomDialog {
    private final Activity app;
    private final boolean projectOnly;
    private final String initialProjectDir;
    private final UnifiedHarnessShellController shellController;
    private final LinkedHashSet<String> expanded = new LinkedHashSet<>();
    private final LinkedHashSet<String> expandedThreads = new LinkedHashSet<>();
    private final LinkedHashSet<String> expandedBodies=new LinkedHashSet<>();
    private final ThemeManager theme;
    private final ProjectRoomClient client;
    private final ExoHostProfileStore.HostProfile roomHost;
    // The owning Activity receives the system picker result and owns this state.
    private final RemoteConversationState activityChats;
    private boolean viewingConversation;
    private final Dialog dialog;
    private final LinearLayout root, timeline, versionQuoteHost, inlineApprovalHost;
    private final DualSpeedGroupTimelineView dualTimeline;
    private final DualSpeedGroupTimelineView.ApprovalLedger approvalLedger =
            new DualSpeedGroupTimelineView.ApprovalLedger();
    private final List<HarnessV2Contracts.InlineApprovalRequest> pendingApprovals = new ArrayList<>();
    private final ScrollView scroll;
    private final Button title, refresh, older, send, address, invite, catchupBtn, expandAllBtn;
    private final TextView status, quote;
    private final EditText editor;
    private final LinkedHashSet<String> destinations = new LinkedHashSet<>();
    private Feed feed = new Feed();
    private List<HarnessV2Contracts.DualSpeedMessage> renderedDualMessages = new ArrayList<>();
    private HarnessV2Contracts.CatchupBrief activeCatchupBrief;
    private boolean expandAllThreads = false;
    private Project project;
    private String replyTo = "";
    private String replyVersionId = "";
    private String replyThreadId = "";
    private JSONObject pendingSend;
    private HarnessV2Contracts.UnifiedSessionItem roomItem;
    private boolean binding, positionReady, followLatest = true;
    private int readingY, anchorDelta;
    private String anchorId = "";
    private final Runnable saveAfterScroll = this::rememberRoom;
    private boolean loading, sending;
    private String review="";
    private final java.util.Map<String,String> invitations=new java.util.HashMap<>();
    private int epoch;

    ProjectRoomDialog(Activity activity, ExoHostProfileStore.HostProfile host, boolean projectOnly,
            RemoteConversationState activityChats) {
        this(activity, host, projectOnly, "", activityChats, null);
    }

    ProjectRoomDialog(Activity activity, ExoHostProfileStore.HostProfile host, boolean projectOnly,
            String initialProjectDir, RemoteConversationState activityChats) {
        this(activity, host, projectOnly, initialProjectDir, activityChats, null);
    }

    ProjectRoomDialog(Activity activity, ExoHostProfileStore.HostProfile host, boolean projectOnly,
            String initialProjectDir, RemoteConversationState activityChats,
            UnifiedHarnessShellController shellController) {
        this.activityChats = activityChats;
        this.projectOnly = projectOnly;
        this.initialProjectDir = initialProjectDir != null ? initialProjectDir.trim() : "";
        this.shellController = shellController != null ? shellController : new UnifiedHarnessShellController(
                new UnifiedHarnessShellController.LocalViewStateStore(activity), null);
        app = activity;
        theme = ThemeManager.load(activity);
        client = new ProjectRoomClient(app, host);
        roomHost = host;
        dialog = new Dialog(activity, theme.isDark ? android.R.style.Theme_DeviceDefault_NoActionBar
                : android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        root = column();
        root.setBackgroundColor(color(theme.bg));
        root.setOnApplyWindowInsetsListener((v, i) -> {
            v.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(),
                    i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            return i;
        });
        LinearLayout head = row();
        head.setBackgroundColor(color(theme.surface));
        head.setPadding(dp(10), dp(8), dp(10), dp(8));
        Button close = button("返回", false);
        close.setOnClickListener(v -> {
            if (shellController != null && shellController.handleBackPress()) {
                syncExpandedThreadsFromShell();
                renderDualSpeedTimeline();
                return;
            }
            dialog.dismiss();
        });
        head.addView(close);
        title = button("选择群聊", true);
        LinearLayout.LayoutParams titleLp = weighted();
        titleLp.setMargins(dp(8), 0, dp(8), 0);
        title.setOnClickListener(v -> chooseProject(false));
        head.addView(title, titleLp);
        refresh = button("刷新", false);
        refresh.setOnClickListener(v -> {
            if (project == null) chooseProject(true);
            else load(false, true);
        });
        head.addView(refresh);
        root.addView(head);
        View headDiv = new View(app);
        headDiv.setBackgroundColor(color(theme.border));
        root.addView(headDiv, new LinearLayout.LayoutParams(-1, 1));
        LinearLayout tools = row();
        tools.setBackgroundColor(color(theme.bg));
        tools.setPadding(dp(12), dp(6), dp(12), dp(6));
        status = label("正在核对已配对的电脑…", false, 12f);
        tools.addView(status, weighted());
        catchupBtn = chipButton("三句速览", true);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(-2, -2);
        cbLp.setMarginEnd(dp(6));
        catchupBtn.setOnClickListener(v -> requestRoomCatchupBrief());
        tools.addView(catchupBtn, cbLp);
        expandAllBtn = chipButton("看全部", false);
        LinearLayout.LayoutParams ebLp = new LinearLayout.LayoutParams(-2, -2);
        ebLp.setMarginEnd(dp(6));
        expandAllBtn.setOnClickListener(v -> {
            expandAllThreads = !expandAllThreads;
            if (shellController != null) shellController.showAllMessages(expandAllThreads);
            expandAllBtn.setText(expandAllThreads ? "收起讨论" : "看全部");
            renderDualSpeedTimeline();
        });
        tools.addView(expandAllBtn, ebLp);
        invite = chipButton("邀请会话", false);
        invite.setOnClickListener(v -> inviteDialog());
        tools.addView(invite);
        root.addView(tools);
        scroll = new ScrollView(app);
        scroll.setBackgroundColor(color(theme.bg));
        LinearLayout container = column();
        container.setPadding(dp(6), dp(4), dp(6), dp(12));
        scroll.addView(container);
        older = chipButton("加载更早消息", false);
        older.setOnClickListener(v -> load(true, true));
        LinearLayout.LayoutParams olderLp = new LinearLayout.LayoutParams(-2, -2);
        olderLp.gravity = Gravity.CENTER_HORIZONTAL;
        olderLp.setMargins(0, dp(4), 0, dp(6));
        container.addView(older, olderLp);
        dualTimeline = new DualSpeedGroupTimelineView(app);
        container.addView(dualTimeline, new LinearLayout.LayoutParams(-1, -2));
        inlineApprovalHost = column();
        container.addView(inlineApprovalHost, new LinearLayout.LayoutParams(-1, -2));
        timeline = column();
        timeline.setVisibility(View.GONE);
        container.addView(timeline);
        root.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1f));
        View footDiv = new View(app);
        footDiv.setBackgroundColor(color(theme.border));
        root.addView(footDiv, new LinearLayout.LayoutParams(-1, 1));
        versionQuoteHost = column();
        versionQuoteHost.setBackgroundColor(color(theme.surface));
        versionQuoteHost.setPadding(dp(10), dp(4), dp(10), dp(2));
        versionQuoteHost.setVisibility(View.GONE);
        root.addView(versionQuoteHost);
        quote = label("", false, 12f);
        quote.setBackgroundColor(color(theme.accentSoftHex()));
        quote.setTextColor(color(theme.accentTextHex()));
        quote.setPadding(dp(14), dp(7), dp(14), dp(7));
        quote.setMaxLines(2);
        quote.setOnClickListener(v -> clearReplyReference());
        root.addView(quote);
        LinearLayout recipientRow = row();
        recipientRow.setBackgroundColor(color(theme.surface));
        recipientRow.setPadding(dp(10), dp(6), dp(10), dp(2));
        address = chipButton("选择收件人", true);
        address.setOnClickListener(v -> pickTargets());
        LinearLayout.LayoutParams addrLp = weighted();
        addrLp.setMarginEnd(dp(8));
        recipientRow.addView(address, addrLp);
        Button latest = chipButton("回到最新", false);
        latest.setOnClickListener(v -> scroll.post(() -> scroll.scrollTo(0, dualTimeline.getHeight() + dp(128))));
        recipientRow.addView(latest);
        root.addView(recipientRow);
        LinearLayout composer = row();
        composer.setBackgroundColor(color(theme.surface));
        composer.setPadding(dp(10), dp(4), dp(10), dp(10));
        editor = input("提醒群内所有会话");
        editor.setMaxLines(4);
        editor.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) {
                rememberRoom();
            }
        });
        LinearLayout.LayoutParams edLp = weighted();
        edLp.setMarginEnd(dp(8));
        composer.addView(editor, edLp);
        send = button("发送", true);
        send.setOnClickListener(v -> confirmMessage());
        composer.addView(send);
        root.addView(composer);
        scroll.setOnScrollChangeListener((v, x, y, oldX, oldY) -> {
            dualTimeline.clearLocationIfOutside(y, v.getHeight());
            if (binding || !positionReady || !dialog.isShowing()) return;
            rememberPosition();
            root.removeCallbacks(saveAfterScroll);
            root.postDelayed(saveAfterScroll, 180);
        });
    }

    private void rememberPosition() {
        readingY = Math.max(0, scroll.getScrollY());
        followLatest = !scroll.canScrollVertically(1);
        View row = dualTimeline.rowAt(readingY - dualTimeline.getTop());
        anchorId = row == null ? "" : (String) row.getTag();
        anchorDelta = row == null ? 0 : readingY - dualTimeline.getTop() - row.getTop();
    }

    private void rememberRoom() {
        if (binding || roomItem == null || shellController.getActiveSession() != roomItem) return;
        root.removeCallbacks(saveAfterScroll);
        JSONObject state = new JSONObject();
        try {
            state.put("selected", new JSONArray(destinations));
            state.put("pending", pendingSend);
            state.put("followLatest", followLatest);
        } catch (JSONException badState) {
            tell("未能保存本群草稿和收件人。");
            return;
        }
        shellController.rememberRoom(roomItem, readingY, anchorId, anchorDelta,
                editor.getText().toString(), replyTo, replyVersionId, replyThreadId, state);
    }

    private void restorePosition(Project chosen) {
        // post() can run before Android measures the first batch of message rows.
        scroll.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                if (project != chosen || !dialog.isShowing()) return true;
                View row = anchorId.isEmpty() ? null : dualTimeline.findMessage(anchorId);
                int y = row == null ? readingY : dualTimeline.getTop() + row.getTop() + anchorDelta;
                scroll.scrollTo(0, followLatest ? scroll.getChildAt(0).getHeight() : y);
                positionReady = true;
                rememberPosition();
                rememberRoom();
                return true;
            }
        });
    }

    boolean isShowing() {
        return dialog != null && dialog.isShowing();
    }

    void dismiss() {
        if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    void show() {
        dialog.setContentView(root, new ViewGroup.LayoutParams(-1, -1));
        dialog.setOnKeyListener((d, keyCode, event) -> {
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK
                    && event != null && event.getAction() == android.view.KeyEvent.ACTION_UP) {
                if (shellController != null && shellController.handleBackPress()) {
                    syncExpandedThreadsFromShell();
                    renderDualSpeedTimeline();
                    return true;
                }
            }
            return false;
        });
        dialog.setOnDismissListener(d -> {
            epoch++;
            root.removeCallbacks(poll);
            rememberRoom();
            root.removeCallbacks(saveAfterScroll);
            roomItem = null;
            project = null;
            if (app instanceof MainActivity) {
                ((MainActivity) app).onProjectRoomDialogDismissed(this);
            }
            editor.setText("");
            pendingSend = null;
            activeCatchupBrief = null;
            invitations.clear();
            feed = new Feed();
        });
        dialog.show();
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(-1, -1);
            dialog.getWindow().setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
        }
        root.requestApplyInsets();
        sync();
        chooseProject(true);
    }

    private int dp(int n) { return Math.round(n * app.getResources().getDisplayMetrics().density); }
    private int color(String hex) { return ThemeManager.parseColorSafe(hex, Color.GRAY); }
    private LinearLayout.LayoutParams weighted() { return new LinearLayout.LayoutParams(0, -2, 1f); }
    private LinearLayout column() {
        LinearLayout l = new LinearLayout(app);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }
    private LinearLayout row() {
        LinearLayout l = new LinearLayout(app);
        l.setOrientation(LinearLayout.HORIZONTAL);
        l.setGravity(Gravity.CENTER_VERTICAL);
        l.setBaselineAligned(false);
        l.setPadding(dp(8), dp(3), dp(8), dp(3));
        return l;
    }
    private GradientDrawable bg(String hex) {
        return cardBg(hex, null, 14);
    }
    private GradientDrawable cardBg(String fillHex, String strokeHex, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setCornerRadius(dp(radiusDp));
        d.setColor(color(fillHex));
        if (strokeHex != null && !strokeHex.isEmpty()) {
            d.setStroke(Math.max(1, dp(1) / 2), color(strokeHex));
        }
        return d;
    }
    private TextView label(String value, boolean strong, float size) {
        TextView t = new TextView(app);
        t.setText(value);
        t.setTextColor(color(strong ? theme.textPrimary : theme.textSecondary));
        t.setTextSize(size);
        t.setPadding(dp(5), dp(4), dp(5), dp(4));
        if (strong) t.setTypeface(null, Typeface.BOLD);
        return t;
    }
    private Button button(String value, boolean primary) {
        Button b = new Button(app);
        b.setText(value);
        b.setTextSize(13f);
        b.setAllCaps(false);
        b.setTypeface(null, Typeface.BOLD);
        b.setMinWidth(dp(54));
        b.setMinimumWidth(dp(54));
        b.setMinHeight(dp(38));
        b.setMinimumHeight(dp(38));
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        b.setTextColor(color(primary ? theme.primaryBtnFg : theme.textPrimary));
        b.setBackground(cardBg(primary ? theme.primaryBtnBg : theme.surface,
                primary ? null : theme.border, 12));
        return b;
    }
    private Button chipButton(String value, boolean accentSoft) {
        Button b = new Button(app);
        b.setText(value);
        b.setTextSize(12.2f);
        b.setAllCaps(false);
        b.setTypeface(null, Typeface.BOLD);
        b.setMinWidth(dp(48));
        b.setMinimumWidth(dp(48));
        b.setMinHeight(dp(34));
        b.setMinimumHeight(dp(34));
        b.setPadding(dp(11), dp(5), dp(11), dp(5));
        b.setTextColor(color(accentSoft ? theme.accentTextHex() : theme.textPrimary));
        b.setBackground(cardBg(accentSoft ? theme.accentSoftHex() : theme.surface,
                accentSoft ? null : theme.border, 99));
        return b;
    }
    private EditText input(String hint) {
        EditText t = new EditText(app);
        t.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        t.setHint(hint);
        t.setTextColor(color(theme.textPrimary));
        t.setHintTextColor(color(theme.textSecondary));
        t.setTextSize(14f);
        t.setMinHeight(dp(42));
        t.setPadding(dp(14), dp(9), dp(14), dp(9));
        t.setBackground(cardBg(theme.inputBg, theme.border, 18));
        t.setSaveEnabled(false);
        t.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        t.setImeOptions(android.view.inputmethod.EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING);
        return t;
    }

    private final Runnable poll = new Runnable() {
        @Override public void run() {
            if (!dialog.isShowing()) return;
            if (!loading && !sending && project != null && root.hasWindowFocus()) load(false, false);
            else schedule();
        }
    };
    private void schedule() {
        root.removeCallbacks(poll);
        if (dialog.isShowing() && project != null && !viewingConversation) root.postDelayed(poll, 8000);
    }
    private <T> void async(Callable<T> work, Consumer<T> success, boolean write) {
        final int version = epoch;
        if (write) sending = true; else loading = true;
        sync();
        new Thread(() -> {
            T output = null;
            String failure = "";
            boolean stale=false;
            try { output = work.call(); }
            catch (Exception e) {
                stale=e instanceof RosterChanged;
                failure = e instanceof IllegalStateException && e.getMessage() != null ? e.getMessage() : "暂时无法连接这台电脑。";
            }
            final T value = output;
            final String problem = failure;
            final boolean changed=stale;
            app.runOnUiThread(() -> {
                if (version != epoch || !dialog.isShowing() || app.isFinishing() || app.isDestroyed()) return;
                if (write) sending = false; else loading = false;
                if (problem.isEmpty()) success.accept(value);
                else {
                    if(changed)review=problem;
                    status.setText(problem + (write && !changed ? " 请先刷新核对，未重发。" : ""));
                    if (write) Toast.makeText(app, status.getText(), Toast.LENGTH_LONG).show();
                }
                sync();
                schedule();
            });
        }, "sm-project-room").start();
    }

    private void clearReplyReference() {
        replyTo = "";
        replyVersionId = "";
        replyThreadId = "";
        rememberRoom();
        sync();
    }

    private void syncExpandedThreadsFromShell() {
        if (shellController == null) return;
        expandedThreads.clear();
        expandedThreads.addAll(shellController.getExpandedThreadIds());
        expandAllThreads = shellController.isShowingAll();
        if (expandAllBtn != null) {
            expandAllBtn.setText(expandAllThreads ? "收起讨论" : "看全部");
        }
    }

    private HarnessV2Contracts.SpaceKind currentSpaceKind() {
        return project != null && "@all".equals(project.dir)
                ? HarnessV2Contracts.SpaceKind.GLOBAL_ROOM
                : HarnessV2Contracts.SpaceKind.PROJECT_ROOM;
    }

    private String currentRoomSpaceId() {
        return project == null ? "" : project.dir;
    }

    void addInlineApprovalCard(HarnessV2Contracts.InlineApprovalRequest request) {
        if (request == null || request.approvalId.isEmpty()) return;
        for (HarnessV2Contracts.InlineApprovalRequest existing : pendingApprovals) {
            if (request.approvalId.equals(existing.approvalId)) return;
        }
        pendingApprovals.add(request);
        renderInlineApprovals();
    }

    void setApprovalReceipt(String approvalId, HarnessV2Contracts.ApprovalDecision decision) {
        if (decision == null) approvalLedger.retry(approvalId);
        else approvalLedger.confirm(approvalId, decision);
        renderInlineApprovals();
    }

    private void renderInlineApprovals() {
        inlineApprovalHost.removeAllViews();
        if (pendingApprovals.isEmpty()) return;
        for (HarnessV2Contracts.InlineApprovalRequest req : pendingApprovals) {
            inlineApprovalHost.addView(DualSpeedGroupTimelineView.renderInlineApprovalCard(
                    app, req, theme, dualTimelineCallbacks, approvalLedger));
        }
    }

    private void requestRoomCatchupBrief() {
        if (project == null) return;
        final Project chosen = project;
        final String roomId = chosen.dir;
        final String sinceId = CommandCoordinator.getSharedUtilityState().cursor(roomId);
        status.setText("正在生成群聊三句速览…");
        async(() -> {
            LocalUtilityToolPack.DesktopTransportPort port = null;
            try {
                if (PairedUpdate.hasEncryptedUpdateChannel(roomHost)
                        && !ConfigManager.isCleanShieldStealthActive(app)) {
                    port = LocalUtilityToolPack.pairedDesktop(app, roomHost, Collections.emptyList());
                }
            } catch (Throwable ignored) {}
            return LocalUtilityToolPack.fetchReturnCatchup(
                    roomId, sinceId, port, CommandCoordinator.getSharedUtilityState());
        }, brief -> {
            if (project != chosen) return;
            activeCatchupBrief = brief;
            if (brief == null || brief.bullets.isEmpty()) {
                status.setText("当前没有新的未读进展可汇总。");
            } else {
                status.setText("已生成 " + brief.bullets.size() + " 条离屏速览，点任意一条可定位原话。");
            }
            renderDualSpeedTimeline();
            if (brief != null && !brief.bullets.isEmpty()) {
                followLatest = false;
                scroll.post(() -> {
                    if (dialog.isShowing() && project == chosen) scroll.scrollTo(0, 0);
                });
            }
        }, false);
    }

    private final DualSpeedGroupTimelineView.TimelineCallbacks dualTimelineCallbacks =
            new DualSpeedGroupTimelineView.TimelineCallbacks() {
                @Override
                public void onToggleThread(String threadId, boolean expand) {
                    if (expand) expandedThreads.add(threadId);
                    else expandedThreads.remove(threadId);
                    if (shellController != null) shellController.setThreadExpanded(threadId, expand);
                    renderDualSpeedTimeline();
                }

                @Override
                public void onMemberSelected(HarnessV2Contracts.DualSpeedMessage message) {
                    if (message == null || message.sessionId.isEmpty()) return;
                    Message raw = feed.messages.get(message.id);
                    if (raw != null) openMember(raw, message.sessionId);
                }

                @Override
                public void onOriginalRequested(String id, String versionId) {
                    if (id == null || id.isEmpty()) return;
                    HarnessV2Contracts.DualSpeedMessage local = DualSpeedGroupTimelineView.resolveAnchor(
                            renderedDualMessages,
                            new HarnessV2Contracts.CatchupBullet("update", "", id, versionId, ""));
                    if (local != null) {
                        if (!expandAllThreads && local.visibility == HarnessV2Contracts.MessageVisibility.THREAD
                                && !local.threadId.isEmpty()) {
                            expandedThreads.add(local.threadId);
                            renderDualSpeedTimeline();
                        }
                        scroll.post(() -> dualTimeline.jumpTo(scroll, local.id));
                    } else {
                        openOriginal(id);
                    }
                }

                @Override
                public void onInterjectThread(String threadId, String refMessageId, String refVersionId) {
                    replyThreadId = threadId == null ? "" : threadId;
                    replyTo = refMessageId == null ? "" : refMessageId;
                    replyVersionId = refVersionId == null ? "" : refVersionId;
                    rememberRoom();
                    sync();
                    editor.requestFocus();
                }

                @Override
                public void onCatchupBulletSelected(HarnessV2Contracts.CatchupBullet bullet) {
                    if (bullet == null) return;
                    dualTimeline.clearLocation();
                    if (DualSpeedGroupTimelineView.duplicateId(renderedDualMessages, bullet.targetMessageId)) {
                        if (!dualTimeline.announceBriefIssue(bullet)) {
                            tell("有多条同编号消息，暂时无法确定原话。");
                        }
                        return;
                    }
                    HarnessV2Contracts.DualSpeedMessage target =
                            DualSpeedGroupTimelineView.resolveAnchor(renderedDualMessages, bullet);
                    if (target == null) {
                        if (!dualTimeline.announceBriefIssue(bullet)) {
                            tell("当前记录中找不到这条原文或版本，正在核对本群原件…");
                        }
                        if (!bullet.targetMessageId.isEmpty()) openOriginal(bullet.targetMessageId);
                        return;
                    }
                    if (!expandAllThreads && target.visibility == HarnessV2Contracts.MessageVisibility.THREAD
                            && !target.threadId.isEmpty()) {
                        expandedThreads.add(target.threadId);
                        renderDualSpeedTimeline();
                    }
                    scroll.post(() -> {
                        if (!dualTimeline.jumpTo(scroll, target.id)) {
                            tell("原文位置已变化，请重新核对。");
                        }
                    });
                }

                @Override
                public void onInlineApprovalDecided(
                        HarnessV2Contracts.InlineApprovalRequest request,
                        HarnessV2Contracts.ApprovalDecision decision
                ) {
                    if (request == null || decision == null) return;
                    boolean recorded = AccessPolicyManager.recordInlineDecision(request.approvalId, decision);
                    if (recorded || AccessPolicyManager.getRecordedDecision(request.approvalId) == decision) {
                        setApprovalReceipt(request.approvalId, decision);
                        if (shellController != null) {
                            shellController.dispatchInlineApproval(request.approvalId, decision);
                        }
                    } else {
                        setApprovalReceipt(request.approvalId, null);
                    }
                }

                @Override
                public void onContextualActionPrimary(HarnessV2Contracts.ContextualActionCard card) {
                    if (card != null && !card.summary.isEmpty()) tell(card.summary);
                }

                @Override
                public void onContextualActionSecondary(HarnessV2Contracts.ContextualActionCard card) {}

                @Override
                public void onCancelVersionLockedReply() {
                    clearReplyReference();
                }

                @Override
                public void onAttachmentPreviewRequested(
                        HarnessV2Contracts.DualSpeedMessage message,
                        RemoteCodexChat.Attachment attachment
                ) {
                    if (message != null && !message.id.isEmpty()) openOriginal(message.id);
                }
            };

    private void renderDualSpeedTimeline() {
        String roomId = currentRoomSpaceId();
        HarnessV2Contracts.SpaceKind kind = currentSpaceKind();
        renderedDualMessages = feed.toDualSpeedMessages(roomId, kind);
        if (!roomId.isEmpty() && !renderedDualMessages.isEmpty()) {
            try {
                CommandCoordinator.getSharedUtilityState().setTimeline(roomId, renderedDualMessages);
            } catch (Throwable ignored) {}
        }
        java.util.Map<String, DualSpeedGroupTimelineView.MessageReceipts> receipts =
                DualSpeedGroupTimelineView.receiptIndex(
                        roomId, kind, renderedDualMessages, feed.toAuthorizedRoomMessagesJson());
        dualTimeline.renderTimeline(
                renderedDualMessages,
                expandedThreads,
                expandAllThreads,
                theme,
                dualTimelineCallbacks,
                activeCatchupBrief,
                java.util.Collections.emptyMap(),
                receipts
        );
        if (renderedDualMessages.isEmpty()) {
            timeline.setVisibility(View.VISIBLE);
            timeline.removeAllViews();
            timeline.addView(label("当前群里还没有消息。可以发起群讨论，或邀请已有会话加入。", false, 14f));
        } else {
            timeline.setVisibility(View.GONE);
            timeline.removeAllViews();
        }
        renderInlineApprovals();
    }

    private boolean missingRecipient() {
        for (String id : destinations) {
            Person member = feed.people.get(id);
            if (member == null || !member.canSend) return true;
        }
        return false;
    }

    private void sync() {
        title.setEnabled(!sending && !loading);
        refresh.setEnabled(!sending && !loading);
        catchupBtn.setEnabled(project != null && !sending && !loading);
        expandAllBtn.setEnabled(project != null && !sending && !loading);
        invite.setEnabled(project != null && !sending && !loading && review.isEmpty());
        invite.setText(feed.pending.isEmpty()?"邀请会话":"邀请 · "+feed.pending.size()+" 待确认");
        older.setVisibility(feed.cursor.isEmpty() ? View.GONE : View.VISIBLE);
        older.setEnabled(!loading && !sending);
        editor.setEnabled(project != null && !sending);
        boolean stale = feed.loaded && missingRecipient();
        boolean missingQuote = feed.loaded && !replyTo.isEmpty() && !feed.messages.containsKey(replyTo);
        boolean canSendNow = project != null && !sending && !loading && !feed.people.isEmpty()
                && review.isEmpty() && !stale && !missingQuote;
        send.setEnabled(canSendNow);
        send.setAlpha(canSendNow ? 1.0f : 0.48f);
        address.setEnabled(project != null && !sending && !loading && review.isEmpty());
        send.setText(sending ? "发送中" : !review.isEmpty() ? "请刷新" : stale ? "待选人"
                : missingQuote ? "待核对" : destinations.isEmpty() ? "发到全群" : "定向发");
        String names = destinations.size() == 1 ? feed.person(destinations.iterator().next(), "已选 1 个会话")
                : "已选 " + destinations.size() + " 个会话";
        address.setText(stale ? "原收件人已变化 · 重新选择" : destinations.isEmpty()
                ? "@ 全群 " + feed.people.size() + " 人 · 选择收件人" : "@ " + names + " · 修改");
        editor.setHint(destinations.isEmpty() ? "消息将提醒群内所有会话" : "插入所选会话，会使用额度");
        Message source = feed.messages.get(replyTo);
        DualSpeedGroupTimelineView.VersionLockedReplyBanner banner =
                new DualSpeedGroupTimelineView.VersionLockedReplyBanner(
                        replyTo, replyVersionId, source == null ? "" : source.text);
        versionQuoteHost.removeAllViews();
        if (banner.isActive()) {
            versionQuoteHost.setVisibility(View.VISIBLE);
            versionQuoteHost.addView(DualSpeedGroupTimelineView.renderVersionLockedReplyBanner(
                    app, banner, theme, dualTimelineCallbacks));
            quote.setVisibility(View.GONE);
        } else {
            versionQuoteHost.setVisibility(View.GONE);
            quote.setVisibility(replyTo.isEmpty() ? View.GONE : View.VISIBLE);
            if (!replyTo.isEmpty()) quote.setText("取消引用  ×   " + (source == null
                    ? "引用原话暂未加载" : source.from + "　" + source.text));
        }
    }

    private void chooseProject(boolean initial) {
        if (loading || sending) return;
        async(client::loadProjects, projects -> {
            if (projects.isEmpty()) { status.setText("电脑当前没有可打开的群聊。"); return; }
            if (initial && !initialProjectDir.isEmpty()) {
                for (Project p : projects) {
                    if (initialProjectDir.equals(p.dir)) {
                        open(p);
                        return;
                    }
                }
            }
            if (initial && projectOnly) {
                Project current = null;
                for (Project p : projects) if (!"@all".equals(p.dir) && (p.active || current == null)) current = p;
                if (current == null) { status.setText("电脑没有可打开的项目群，请点上方切换总群。"); return; }
                open(current);
                return;
            }
            if (initial) {
                Project all = projects.get(0);
                for (Project p : projects) if ("@all".equals(p.dir)) all = p;
                open(all);
                return;
            }
            String[] labels = new String[projects.size()];
            for (int i = 0; i < labels.length; i++) {
                Project p = projects.get(i);
                labels[i] = p.title + (p.active ? " · 当前项目" : "");
            }
            new AlertDialog.Builder(app).setTitle("选择总群或项目")
                    .setItems(labels, (d, i) -> {
                        Project next = projects.get(i);
                        if (project != null && project.dir.equals(next.dir)) return;
                        open(next);
                    }).setNegativeButton("取消", null).show();
        }, false);
    }
    private void open(Project next) {
        rememberRoom();
        binding = true;
        positionReady = false;
        epoch++;
        project = next;
        review="";
        activeCatchupBrief = null;
        expanded.clear();
        expandedThreads.clear();
        expandedBodies.clear();
        title.setText(next.title + "  ▾");
        title.setContentDescription("切换群聊，当前为" + next.title);
        feed = new Feed();
        destinations.clear();
        roomItem = new HarnessV2Contracts.UnifiedSessionItem(
                next.dir, currentSpaceKind(), roomHost != null ? roomHost.hostId : "", next.title, next.dir, next.dir,
                HarnessV2Contracts.LiveState.REPLIED, false, 0, System.currentTimeMillis());
        Runnable syncSpace = () -> shellController.selectPairedRoom(roomItem, roomHost);
        if (app instanceof MainActivity) {
            ((MainActivity) app).runInsideRoomDialogSpaceSync(syncSpace);
        } else {
            syncSpace.run();
        }
        JSONObject state = shellController.roomSnapshot(roomItem);
        JSONObject room = state.optJSONObject("room");
        if (room == null) room = new JSONObject();
        JSONArray selected = room.optJSONArray("selected");
        for (int i = 0; selected != null && i < selected.length(); i++) destinations.add(selected.optString(i));
        pendingSend = room.optJSONObject("pending");
        anchorId = state.optString("anchorId");
        anchorDelta = state.optInt("anchorDelta");
        readingY = state.optInt("scrollOffsetPx");
        followLatest = room.optBoolean("followLatest", true);
        syncExpandedThreadsFromShell();
        replyTo = state.optString("replyRefMessageId");
        replyVersionId = state.optString("replyRefVersionId");
        replyThreadId = shellController.getReplyThreadId();
        editor.setText(state.optString("draftText"));
        editor.setSelection(editor.length());
        timeline.removeAllViews();
        dualTimeline.removeAllViews();
        binding = false;
        status.setText("正在加载群消息…");
        load(false, true);
    }
    private void load(boolean olderPage, boolean manual) {
        if (project == null || loading || sending) return;
        final Project chosen = project;
        final String cursor = olderPage ? feed.cursor : "";
        if (manual) status.setText(olderPage ? "正在加载更早消息…" : "正在刷新群聊…");
        async(() -> client.history(chosen, cursor), page -> {
            boolean initial = feed.messages.isEmpty();
            boolean atBottom = scroll.getScrollY() + scroll.getHeight() >= dualTimeline.getHeight() + older.getHeight() - dp(48);
            int previous = dualTimeline.getHeight();
            int y = scroll.getScrollY();
            String delta=olderPage?"":feed.rosterDelta(page);
            if(!olderPage && manual)review="";
            else if(!delta.isEmpty())review=delta+"。请刷新并重新确认名单。";
            boolean changed = feed.merge(page, olderPage);
            int active = 0;
            for (Person p : feed.people.values()) if (p.active) active++;
            String normal=feed.people.size()+" 个会话 · "+active+" 个活跃  ·  "
                    +java.time.LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss"))+" 已更新";
            status.setText(!review.isEmpty() ? review : !delta.isEmpty() ? delta + "。请重新核对收件人。"
                    : pendingSend != null ? "上次发送未确认，请先核对群记录。" : normal);
            if (initial || changed || manual) {
                renderDualSpeedTimeline();
                if (!positionReady && !feed.messages.isEmpty()) {
                    restorePosition(chosen);
                    return;
                }
                scroll.post(() -> {
                    if (!dialog.isShowing() || project != chosen) return;
                    if (olderPage) scroll.scrollTo(0, y + Math.max(0, dualTimeline.getHeight() - previous));
                    else if (initial || atBottom) scroll.scrollTo(0, dualTimeline.getHeight() + dp(128));
                });
            }
        }, false);
    }
    private String time(String iso) {
        try { return Instant.parse(iso).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm")); }
        catch (Exception e) { return ""; }
    }
    // The renderer replaces everything inside its target. Keep the header, receipts
    // and each previous reply as siblings of that target.
    private void appendBody(LinearLayout card,String content,float size) {
        LinearLayout body=column();
        card.addView(body);
        MarkdownRenderer.renderInto(app,body,content,theme,size,theme.textPrimary);
    }
    private void openOriginal(String id) {
        Project chosen=project;
        if(chosen==null || sending || loading)return;
        status.setText("正在核对本群原件…");
        async(()->client.original(chosen,id),entry->{
            if(project!=chosen)return;
            ScrollView scrollback=new ScrollView(app);
            LinearLayout content=column();
            content.setPadding(dp(16),dp(6),dp(16),dp(10));
            content.addView(label(chosen.title+" · "+time(entry.at),false,13));
            if(!entry.recordLabel().isEmpty())content.addView(label(entry.recordLabel(),true,14));
            if(!entry.ticketId.isEmpty())content.addView(label(entry.ticketId,false,13));
            TextView full=label(entry.text.isEmpty()?"本群目前只有消息标题。":entry.text,false,16);
            full.setTextIsSelectable(true);
            full.setLineSpacing(dp(3),1f);
            content.addView(full);
            for(Recipient target:entry.targets) {
                content.addView(label(feed.person(target.id,target.name)+" · "+target.status,true,14));
                if(!target.reply.isEmpty()) {
                    TextView response=label(target.reply,false,15);
                    response.setTextIsSelectable(true);
                    content.addView(response);
                }
            }
            scrollback.addView(content);
            status.setText("已核对本群消息 · "+time(entry.at));
            new AlertDialog.Builder(app).setTitle(entry.title.isEmpty()?"群消息详情":entry.title)
                    .setView(scrollback).setNegativeButton("返回群聊",null).show();
        },false);
    }
    private void bindMember(TextView text, Message message, String id, String label) {
        if (!RoomConversationLink.validMember(id) || !feed.people.containsKey(id)) return;
        text.setText(text.getText() + "　›");
        text.setContentDescription("查看 " + label + " 的原会话");
        text.setPaintFlags(text.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        text.setMinHeight(dp(42));
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setOnClickListener(v -> openMember(message, id));
    }
    private boolean currentMember(Project from, String id) {
        return !viewingConversation && !activityChats.disposed() && dialog.isShowing()
                && !app.isFinishing() && !app.isDestroyed() && from == project
                && feed.people.containsKey(id) && roomHost != null
                && roomHost.samePair(ExoHostProfileStore.getActiveHost(app));
    }
    private void openMember(Message message, String id) {
        Project from = project;
        if (from == null || loading || sending) { tell("正在同步，请稍后点选会话。"); return; }
        if (!currentMember(from, id)) { tell("请先刷新核对当前群和电脑。"); return; }
        CharSequence summary = status.getText();
        status.setText("正在核对这位成员的原会话…");
        async(() -> client.conversation(from, id, message.id), link -> {
            status.setText(summary);
            if (!root.hasWindowFocus() || !currentMember(from, id)) return;
            RemoteCodexChat.Target t = link.target;
            Runnable open = () -> {
                if (!currentMember(from, id)) { tell("原群或电脑已变化，请重新选择。"); return; }
                int savedY = scroll.getScrollY();
                viewingConversation = true;
                root.removeCallbacks(poll);
                new RemoteConversationPane(app, roomHost, activityChats, destination -> {
                    viewingConversation = false;
                    if (!dialog.isShowing() || project != from || app.isFinishing() || app.isDestroyed()) return;
                    // Keep the very same dialog, feed, quote, address selection and draft.
                    scroll.post(() -> {
                        if (dialog.isShowing() && project == from && !viewingConversation)
                            scroll.scrollTo(0, savedY);
                    });
                    if (activityChats.disposed() || !roomHost.samePair(ExoHostProfileStore.getActiveHost(app))) {
                        status.setText("电脑已变化，请回到对应电脑重新打开群聊。");
                        return;
                    }
                    boolean global = "@all".equals(from.dir);
                    if (!destination.isEmpty() && global != "all".equals(destination)) chooseProject(false);
                    else schedule();
                }).open(t.hostId, t);
            };
            if (link.differentWorkspace || link.projectOnly) {
                String note = (link.differentWorkspace ? "\n原会话的工作区和当前群不同。" : "")
                        + (link.projectOnly ? "\n仅确认本项目有该成员的往来，尚未确认当前在线。" : "");
                new AlertDialog.Builder(app).setTitle("查看原会话")
                        .setMessage(t.hostName() + " · " + t.title + "\n" + t.workspace + note
                                + "\n\n打开只读取记录。发给这里的消息不会发布到群里。")
                        .setNegativeButton("留在群里", null)
                        .setPositiveButton("打开会话", (d,w) -> open.run()).show();
            } else open.run();
        }, false);
    }

    private void drawMessage(Message m) {
        String sender = m.self ? "我" : feed.person(m.fromId, m.from);
        LinearLayout card = column();
        card.setBackground(cardBg(m.self ? theme.userCard : theme.surface, theme.border, 15));
        card.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.setMargins(dp(m.self ? 40 : 8), dp(6), dp(m.self ? 8 : 40), dp(6));
        timeline.addView(card, lp);
        LinearLayout head = row();
        head.setPadding(0, 0, 0, 0);
        TextView name = label(sender, true, 14f);
        if (m.self) {
            name.setGravity(Gravity.END);
            head.addView(label(time(m.at), false, 11f));
        }
        if (!m.self) bindMember(name, m, m.fromId, sender);
        head.addView(name, weighted());
        if (!m.self) head.addView(label(time(m.at), false, 11f));
        card.addView(head);
        String mode=m.mode();
        card.addView(label(mode + (m.ticketId.isEmpty() ? "" : " · " + m.ticketId), false, 12f));
        if (!m.replyTo.isEmpty()) {
            Message source = feed.messages.get(m.replyTo);
            TextView quoted = label(source == null ? "引用较早消息 · " + m.replyTo
                    : "回复 " + source.from + "　" + preview(source.text), false, 12f);
            quoted.setMaxLines(3);
            quoted.setOnClickListener(v->openOriginal(m.replyTo));
            quoted.setBackground(bg(theme.inputBg));
            card.addView(quoted);
        }
        if (!m.title.isEmpty() && !m.title.equals(m.text.trim())) card.addView(label(m.title, true, 14f));
        if(!m.recordLabel().isEmpty())card.addView(label(m.recordLabel(),true,13));
        if(!m.text.trim().isEmpty()) {
            if(m.needsDetail()) {
                String shortBody=preview(m.text);
                TextView original=label(expandedBodies.contains(m.id)?m.text:shortBody,false,14.5f);
                original.setTextIsSelectable(true);
                card.addView(original);
                if(!shortBody.equals(m.text)) {
                    Button expand=button(expandedBodies.contains(m.id)?"收起正文":"展开全文",false);
                    expand.setOnClickListener(v->{
                        if(!expandedBodies.remove(m.id))expandedBodies.add(m.id);
                        boolean full=expandedBodies.contains(m.id);
                        original.setText(full?m.text:shortBody);
                        expand.setText(full?"收起正文":"展开全文");
                    });
                    card.addView(expand);
                }
            } else appendBody(card,m.text,14.5f);
        }
        if(!m.recordLabel().isEmpty()) {
            String nameOfAction="summary".equals(m.origin)?"查看历史摘要":"excerpt".equals(m.origin)?"查看原文节选":
                    "查看原件";
            Button more=button(nameOfAction,false);
            more.setOnClickListener(v->openOriginal(m.id));
            card.addView(more);
        }
        LinearLayout recipients = column();
        if (!m.targets.isEmpty()) {
            int read = m.readCount();
            int failed = 0;
            for (Recipient r : m.targets) if (r.status.contains("失败") || r.status.contains("未投递")) failed++;
            String counts = "已读 " + read + "/" + m.targets.size() + "  ·  未确认 " + (m.targets.size() - read)
                    + (failed == 0 ? "" : "  ·  失败 " + failed);
            Button details = chipButton("", read > 0);
            Runnable setExpanded = () -> {
                boolean open = expanded.contains(m.id);
                details.setText(counts + (open ? "  ▴ 收起" : "  ▾ 名单"));
                recipients.setVisibility(open ? View.VISIBLE : View.GONE);
            };
            details.setOnClickListener(v -> {
                if (!expanded.remove(m.id)) expanded.add(m.id);
                setExpanded.run();
            });
            setExpanded.run();
            LinearLayout.LayoutParams detLp = new LinearLayout.LayoutParams(-2, -2);
            detLp.topMargin = dp(6);
            card.addView(details, detLp);
            card.addView(recipients);
        }
        for (Recipient r : m.targets) {
            LinearLayout receipt = column();
            receipt.setBackground(cardBg(r.readConfirmed ? theme.accentSoftHex() : theme.inputBg, theme.border, 10));
            receipt.setPadding(dp(8), dp(5), dp(8), dp(5));
            String identity = feed.person(r.id, r.name);
            TextView recipient = label(identity + (r.readConfirmed ? " · 已读" : " · 未确认已读") + " · " + r.status, true, 13f);
            bindMember(recipient, m, r.id, identity);
            receipt.addView(recipient);
            if (!r.at.isEmpty() || !r.deliveryId.isEmpty()) {
                receipt.addView(label(time(r.at) + (r.deliveryId.isEmpty() ? "" : "  " + r.deliveryId), false, 11f));
            }
            if (!r.reply.isEmpty()) {
                card.addView(label(identity + " 的回复", true, 13f));
                appendBody(card,r.reply,14f);
            }
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-1, -2);
            rl.topMargin = dp(5);
            recipients.addView(receipt, rl);
        }
        TextView reply = label("引用回复", false, 13f);
        reply.setGravity(Gravity.END);
        reply.setMinHeight(dp(32));
        reply.setOnClickListener(v -> dualTimelineCallbacks.onInterjectThread(m.threadId, m.id, m.refVersionId));
        card.addView(reply);
    }


    private void tell(String message) { Toast.makeText(app, message, Toast.LENGTH_LONG).show(); }

    private void pickTargets() {
        if (project == null || sending) return;
        ArrayList<Person> choices = new ArrayList<>();
        for (Person participant : feed.people.values()) if (participant.canSend) choices.add(participant);
        if (choices.isEmpty()) {
            tell("目前没有可以定向选择的会话，可先邀请会话加入。");
            return;
        }
        String[] labels = new String[choices.size()];
        boolean[] selected = new boolean[labels.length];
        for (int i = 0; i < labels.length; i++) {
            Person person = choices.get(i);
            labels[i] = person.label + (person.active ? " · 活跃" : " · 闲置");
            selected[i] = destinations.contains(person.id);
        }
        new AlertDialog.Builder(app).setTitle("定向发给哪些会话？")
                .setMultiChoiceItems(labels, selected, (d, i, checked) -> selected[i] = checked)
                .setPositiveButton("确定", (d, w) -> {
                    LinkedHashSet<String> next = new LinkedHashSet<>();
                    for (int i = 0; i < selected.length; i++) if (selected[i]) next.add(choices.get(i).id);
                    if (next.isEmpty()) {
                        tell("请选择会话。如需群发，请点“发到全群”。");
                        return;
                    }
                    destinations.clear();
                    destinations.addAll(next);
                    rememberRoom();
                    sync();
                }).setNeutralButton("发到全群", (d, w) -> { destinations.clear(); rememberRoom(); sync(); })
                .setNegativeButton("取消", null).show();
    }

    private void confirmMessage() {
        if(project==null || sending || loading || !review.isEmpty())return;
        final Draft candidate;
        try {
            candidate = new Draft(project, editor.getText().toString(), replyTo, replyVersionId,
                    new ArrayList<>(destinations), feed, pendingSend);
        } catch (IllegalStateException e) { tell(e.getMessage()); return; }
        StringBuilder names = new StringBuilder();
        for (String id : candidate.targets) names.append("\n• ").append(feed.person(id, ""));
        String detail = (candidate.broadcast ? "群发将逐一提醒本群全部 " : "这条消息将发给选中的 ")
                + candidate.targets.size() + " 个会话，尝试插入原对话，可能使用相应额度。对方可以不回复。" + names;
        if (candidate.reusingRequest) detail += "\n上次回包未确认。这次只会复用原请求号，请先核对群记录。";
        else if (pendingSend != null) detail += "\n上次发送未确认。内容或收件人已变化，这次会另发一条。";
        new AlertDialog.Builder(app).setTitle("发到「" + project.title + "」？")
                .setMessage(detail + "\n\n" + candidate.text)
                .setPositiveButton("确认发送", (d, w) -> publish(candidate)).setNegativeButton("取消", null).show();
    }

    private void publish(Draft draft) {
        if(sending || loading || !review.isEmpty() || !project.dir.equals(draft.dir))return;
        try { draft.checkRecipients(feed); } catch (IllegalStateException e) { tell(e.getMessage()); return; }
        try { pendingSend = draft.body(); }
        catch (Exception error) { tell("无法准备消息，未发送。"); return; }
        rememberRoom();
        root.removeCallbacks(poll);
        status.setText("正在发送…");
        async(() -> { client.send(draft); return true; }, accepted -> {
            binding = true;
            pendingSend = null;
            editor.setText("");
            destinations.clear();
            binding = false;
            clearReplyReference();
            tell("已提交，点消息下方的已读人数可查每个会话的回执。");
            load(false, true);
        }, true);
    }

    private void inviteDialog() {
        if (project == null || sending) return;
        if(feed.candidates.isEmpty() && feed.pending.isEmpty()) {tell("暂时没有其他可邀请会话，请刷新群聊。");return;}
        final Project room = project;
        LinearLayout box = column();
        box.setPadding(dp(14), dp(8), dp(14), dp(8));
        EditText query = input("搜名称、项目或对话短号");
        query.setSingleLine(true);
        box.addView(query);
        ScrollView pane = new ScrollView(app);
        LinearLayout list = column();
        pane.addView(list);
        box.addView(pane, new LinearLayout.LayoutParams(-1, dp(300)));
        AlertDialog select = new AlertDialog.Builder(app).setTitle("邀请会话 · 含闲置会话")
                .setView(box).setNegativeButton("取消", null).create();
        Runnable redraw = () -> {
            String needle = query.getText().toString().trim().toLowerCase(Locale.ROOT);
            list.removeAllViews();
            for(Person person:feed.pending.values()) {
                if(!person.label.toLowerCase(Locale.ROOT).contains(needle))continue;
                TextView pending=label(person.label+" · 邀请待确认，查看原件  ›",true,14);
                pending.setOnClickListener(v->{select.dismiss();openOriginal(person.invitationId);});
                list.addView(pending);
            }
            for (Person person : feed.candidates.values()) {
                String value = person.label + (person.projectName.isEmpty() ? "" : "\n" + person.projectName)
                        + (person.active ? " · 活跃" : " · 闲置");
                if (!value.toLowerCase(Locale.ROOT).contains(needle)) continue;
                TextView line = label(value, true, 14f);
                line.setPadding(dp(10), dp(12), dp(10), dp(12));
                line.setOnClickListener(v -> {
                    select.dismiss();
                    new AlertDialog.Builder(app).setTitle("邀请到「" + room.title + "」？")
                            .setMessage(person.label + "\n\n对方原会话将被触发并获得本群上下文，可能使用相应额度。")
                            .setPositiveButton("确认邀请", (d, w) -> {
                                if (sending || room != project || !feed.candidates.containsKey(person.id)) {
                                    tell("可邀请名单已变化，请刷新核对。");
                                    return;
                                }
                                String inviteKey=room.dir+"\n"+person.id;
                                final String requestId=invitations.computeIfAbsent(inviteKey,k->UUID.randomUUID().toString());
                                root.removeCallbacks(poll);
                                status.setText("正在提交邀请…");
                                async(() -> client.invite(room, person.id, requestId, feed), message -> {
                                    invitations.remove(inviteKey);
                                    tell(message.isEmpty() ? "邀请已提交，请在群里核对对方回执。" : message);
                                    load(false, true);
                                }, true);
                            }).setNegativeButton("取消", null).show();
                });
                list.addView(line);
            }
            if (list.getChildCount() == 0) list.addView(label("没有匹配的会话。", false, 13f));
        };
        query.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) { redraw.run(); }
        });
        redraw.run();
        select.show();
    }
}
