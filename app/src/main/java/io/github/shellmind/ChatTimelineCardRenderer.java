package io.github.shellmind;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Outline;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * 主对话时间轴消息气泡与各类交互卡片渲染器：
 * 从 {@link MainActivity} 拆出，统一管理用户/助手气泡、多图与文档附件视图、流式助手气泡、
 * 实时思考指示卡、失败恢复卡、检查点/思考过程/工具审计卡与跨通道交接卡的构建与刷新。
 */
final class ChatTimelineCardRenderer {

    private final MainActivity host;

    private volatile String activeStreamingRequestId = "";
    private LinearLayout activeStreamingCard = null;
    private LinearLayout activeStreamingMdBox = null;
    private LinearLayout activeStreamingFooterRow = null;
    private TextView activeStreamingTitleView = null;
    private TextView activeStreamingStageView = null;
    private String activeStreamingText = "";

    private LinearLayout activeThinkingCard;
    private TextView activeThinkingTextView;
    private ObjectAnimator activeThinkingDotAnim;

    ChatTimelineCardRenderer(MainActivity host) {
        this.host = host;
    }

    boolean hasActiveThinkingOrStreamingCard() {
        return activeThinkingCard != null || activeStreamingCard != null;
    }

    void updateActiveThinkingTextIfVisible(String text) {
        if (activeThinkingCard != null && activeThinkingTextView != null && text != null) {
            activeThinkingTextView.setText(text);
        }
    }

    void addInlineGentlePillAction(String label, View.OnClickListener listener) {
        ThemeManager theme = host.currentTheme();
        if (host.layoutMessages == null || theme == null) return;
        LinearLayout wrap = new LinearLayout(host);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wlp.setMargins(host.dp(2), 0, host.dp(2), host.dp(10));
        wrap.setLayoutParams(wlp);

        LinearLayout pill = new LinearLayout(host);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setBaselineAligned(false);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setPadding(host.dp(12), host.dp(7), host.dp(12), host.dp(7));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY));
        bg.setStroke(Math.max(1, host.dp(1)), ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY));
        bg.setCornerRadius(host.dp(99));
        pill.setBackground(bg);

        TextView tv = new TextView(host);
        tv.setText(label);
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tv.setTextSize(12.2f);
        tv.setTypeface(null, Typeface.BOLD);
        pill.addView(tv);

        ImageView iv = new ImageView(host);
        iv.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.CHEVRON_RIGHT, 13,
                ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY)));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.setMarginStart(host.dp(4));
        pill.addView(iv, ilp);

        pill.setOnClickListener(listener);
        wrap.addView(pill, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        host.layoutMessages.addView(wrap);
        host.scrollToBottom();
    }

    void addNeedAiSetupCard(String shortMsg) {
        ThemeManager theme = host.currentTheme();
        if (host.layoutMessages == null || theme == null) return;
        LinearLayout card = host.makeCard(theme.surface, theme.border, 16);
        card.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));

        AiBootstrapCoordinator.PendingWish wish = AiBootstrapCoordinator.peekPendingWish(host);
        String cleanMsg = MonoIcons.stripColorEmoji(shortMsg != null && !shortMsg.trim().isEmpty()
                ? shortMsg.trim()
                : "这件事需要接上一位 AI 助手才能继续，我会先替你记着刚才那句话，接通后直接问你是否继续：");
        if (wish != null && wish.isValid() && !cleanMsg.contains("记着")) {
            cleanMsg = cleanMsg + "\n（已暂存刚才的任务，接通后无需重说）";
        }
        TextView tvBody = new TextView(host);
        tvBody.setText(cleanMsg);
        tvBody.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvBody.setTextSize(13.2f * theme.fontScale);
        tvBody.setLineSpacing(host.dp(2), 1.0f);
        tvBody.setPadding(0, 0, 0, host.dp(10));
        card.addView(tvBody);

        LinearLayout btnRow = new LinearLayout(host);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setBaselineAligned(false);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        host.addFlexBtnHelper(btnRow, "在手机上接入 AI", theme.primaryBtnBg, theme.primaryBtnFg,
                v -> host.showSimpleAiBootstrapDialog());
        host.addFlexBtnHelper(btnRow, "连接电脑上的助手", theme.bg, theme.textPrimary,
                v -> host.openPairConnectDialog());
        card.addView(btnRow);

        host.layoutMessages.addView(card);
        host.scrollToBottom();
    }

    void renderOrUpdateStreamingAssistantBubble(
            String requestId,
            String actorLabel,
            String accumulatedText,
            String stageNote,
            JSONObject artifact
    ) {
        ThemeManager theme = host.currentTheme();
        if (host.layoutMessages == null || theme == null) return;
        host.removeWelcomeCardIfPresent();
        removeActiveThinkingCard();
        String reqKey = requestId != null ? requestId.trim() : "";
        String rawActor = MonoIcons.stripColorEmoji(actorLabel != null ? actorLabel : "").trim();
        String cleanActor = rawActor.isEmpty() ? "电脑助手" : rawActor;
        String cleanStage = MonoIcons.stripColorEmoji(stageNote != null ? stageNote : "").trim();
        String cleanText = MonoIcons.stripColorEmoji(accumulatedText != null ? accumulatedText : "");
        if (artifact != null) {
            String artTitle = MonoIcons.stripColorEmoji(artifact.optString("title", "")).trim();
            String artSummary = MonoIcons.stripColorEmoji(
                    artifact.optString("summary", artifact.optString("content", ""))).trim();
            if (!artTitle.isEmpty() || !artSummary.isEmpty()) {
                String cardBlock = "\n\n**" + (!artTitle.isEmpty() ? artTitle : "产物卡片") + "**"
                        + (!artSummary.isEmpty() ? ("\n" + artSummary) : "");
                if (!cleanText.contains(artTitle.isEmpty() ? artSummary : artTitle)) {
                    cleanText = cleanText + cardBlock;
                }
            }
        }

        if (!cleanStage.isEmpty()) {
            host.showCompactProgressBar(cleanStage, rawActor.isEmpty() ? "正在回复" : ("正在回复 · " + rawActor));
        }

        boolean needNewCard = activeStreamingCard == null
                || activeStreamingCard.getParent() != host.layoutMessages
                || (!reqKey.isEmpty() && !reqKey.equals(activeStreamingRequestId));
        if (needNewCard) {
            int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
            int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

            LinearLayout card = host.makeCard(theme.surface, theme.border, 16);
            card.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));

            LinearLayout headRow = new LinearLayout(host);
            headRow.setOrientation(LinearLayout.HORIZONTAL);
            headRow.setBaselineAligned(false);
            headRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvTitle = new TextView(host);
            tvTitle.setText(cleanActor);
            tvTitle.setTextColor(textPrimary);
            tvTitle.setTextSize(13.2f * theme.fontScale);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            headRow.addView(tvTitle);

            TextView tvStage = new TextView(host);
            tvStage.setText(!cleanStage.isEmpty() ? cleanStage : "实时回传中");
            tvStage.setTextColor(textMuted);
            tvStage.setTextSize(11.3f);
            tvStage.setSingleLine(true);
            tvStage.setEllipsize(TextUtils.TruncateAt.END);
            headRow.addView(tvStage);
            card.addView(headRow);

            LinearLayout mdBox = new LinearLayout(host);
            mdBox.setOrientation(LinearLayout.VERTICAL);
            mdBox.setPadding(0, host.dp(7), 0, host.dp(4));
            card.addView(mdBox);

            LinearLayout footRow = new LinearLayout(host);
            footRow.setOrientation(LinearLayout.HORIZONTAL);
            footRow.setBaselineAligned(false);
            footRow.setGravity(Gravity.CENTER_VERTICAL);
            footRow.setPadding(0, host.dp(4), 0, 0);
            footRow.setVisibility(View.GONE);
            card.addView(footRow);

            host.layoutMessages.addView(card);
            activeStreamingRequestId = reqKey;
            activeStreamingCard = card;
            activeStreamingTitleView = tvTitle;
            activeStreamingStageView = tvStage;
            activeStreamingMdBox = mdBox;
            activeStreamingFooterRow = footRow;
            activeStreamingText = "";
        }

        if (activeStreamingTitleView != null && !cleanActor.isEmpty()) {
            activeStreamingTitleView.setText(cleanActor);
        }
        if (activeStreamingStageView != null && !cleanStage.isEmpty()) {
            activeStreamingStageView.setText(cleanStage);
        }
        if (activeStreamingMdBox != null && !cleanText.isEmpty() && !cleanText.equals(activeStreamingText)) {
            activeStreamingText = cleanText;
            activeStreamingMdBox.removeAllViews();
            MarkdownRenderer.renderInto(host, activeStreamingMdBox, cleanText, theme, 13.4f, theme.textPrimary);
        }
        host.scrollToBottom();
    }

    void finalizeStreamingAssistantBubble(
            String requestId,
            String actorLabel,
            String finalText,
            boolean ok,
            String error
    ) {
        ThemeManager theme = host.currentTheme();
        String reqKey = requestId != null ? requestId.trim() : "";
        boolean matchesActive = activeStreamingCard != null
                && activeStreamingCard.getParent() == host.layoutMessages
                && (reqKey.isEmpty() || activeStreamingRequestId.isEmpty() || reqKey.equals(activeStreamingRequestId));
        if (!matchesActive) return;

        String cleanActor = MonoIcons.stripColorEmoji(actorLabel != null ? actorLabel : "").trim();
        if (cleanActor.isEmpty()) cleanActor = "电脑助手";
        String cleanFinal = MonoIcons.stripColorEmoji(finalText != null ? finalText : "").trim();
        if (cleanFinal.isEmpty()) cleanFinal = activeStreamingText.trim();

        if (activeStreamingStageView != null) {
            if (!ok || !"已发送".contentEquals(activeStreamingStageView.getText())) {
                activeStreamingStageView.setText(ok ? "已回复" : "已中断");
            }
        }
        if (activeStreamingMdBox != null && !cleanFinal.isEmpty()) {
            activeStreamingMdBox.removeAllViews();
            JSONArray webSources = CommandCoordinator.consumeLatestWebSources(
                    HarnessSessionStore.getActiveSessionId(host));
            MarkdownRenderer.renderInto(host, activeStreamingMdBox, cleanFinal, webSources, theme, 13.4f, theme.textPrimary);
        }
        if (activeStreamingFooterRow != null && !cleanFinal.isEmpty()) {
            activeStreamingFooterRow.removeAllViews();
            populateResultCardActions(activeStreamingFooterRow, cleanActor, cleanFinal);
            activeStreamingFooterRow.setVisibility(View.VISIBLE);
        }
        activeStreamingRequestId = "";
        activeStreamingCard = null;
        activeStreamingTitleView = null;
        activeStreamingStageView = null;
        activeStreamingMdBox = null;
        activeStreamingFooterRow = null;
        activeStreamingText = "";
        host.syncSessionBarFromDiskQuietly();
        host.scrollToBottom();
    }

    static String resolveFriendlyAppLabel(Context ctx, String rawPkg) {
        if (rawPkg == null) return "";
        String pkg = rawPkg.trim();
        if (pkg.isEmpty()) return "";
        if (ctx != null) {
            try {
                android.content.pm.PackageManager pm = ctx.getPackageManager();
                if (pm != null) {
                    android.content.pm.ApplicationInfo info = pm.getApplicationInfo(pkg, 0);
                    CharSequence label = pm.getApplicationLabel(info);
                    if (label != null) {
                        String s = label.toString().trim();
                        if (!s.isEmpty() && !s.equals(pkg) && !s.matches("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")) {
                            return s;
                        }
                    }
                }
            } catch (Throwable ignored) {}
        }
        String low = pkg.toLowerCase(java.util.Locale.ROOT);
        if ("com.sankuai.meituan".equals(low)) return "美团";
        if ("com.tencent.mm".equals(low)) return "微信";
        if ("com.eg.android.alipaygphone".equals(low)) return "支付宝";
        if ("com.taobao.taobao".equals(low)) return "淘宝";
        if ("com.jingdong.app.mall".equals(low)) return "京东";
        if ("com.ss.android.ugc.aweme".equals(low)) return "抖音";
        if ("com.xingin.xhs".equals(low)) return "小红书";
        if ("com.sdu.didi.psnger".equals(low)) return "滴滴出行";
        if ("com.xunmeng.pinduoduo".equals(low)) return "拼多多";
        if ("com.autonavi.minimap".equals(low)) return "高德地图";
        if ("com.mobileticket".equals(low)) return "铁路 12306";
        if ("ctrip.android.view".equals(low)) return "携程";
        if ("tv.danmaku.bili".equals(low)) return "哔哩哔哩";
        if (pkg.matches("^[A-Za-z0-9_]+(\\.[A-Za-z0-9_]+)+$")) {
            return "";
        }
        return pkg;
    }

    void addCheckpointCard(JSONObject cp, boolean scroll) {
        ThemeManager theme = host.currentTheme();
        String pkg = cp != null ? cp.optString("pkg", "").trim() : "";
        String friendlyApp = resolveFriendlyAppLabel(host, pkg);
        String reason = cp != null ? cp.optString("reason", "").trim() : "";
        if (reason.isEmpty()) reason = "遇到登录、验证或最终确认界面，请顺手处理后点下方按钮继续";
        String resumePrompt = cp != null ? cp.optString("resumePrompt", "").trim() : "";
        if (resumePrompt.isEmpty()) resumePrompt = "我已在小窗处理完登录/验证，请继续刚才的后台任务";

        LinearLayout card = host.makeCard(theme.surface, ThemeManager.SEMANTIC_AMBER, theme.cornerRadiusDp);
        TextView header = new TextView(host);
        header.setText("需要你顺手操作一下" + (!friendlyApp.isEmpty() ? " · " + friendlyApp : ""));
        header.setTextColor(ThemeManager.parseColorSafe(theme.amberTextHex(), Color.DKGRAY));
        header.setTextSize(12.5f);
        header.setTypeface(null, Typeface.BOLD);
        card.addView(header);

        TextView body = new TextView(host);
        body.setText(reason);
        body.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        body.setTextSize(12.5f);
        body.setPadding(0, host.dp(5), 0, host.dp(8));
        card.addView(body);

        final String finalPrompt = resumePrompt;
        Button btnResume = host.makeActionBtn("我处理完了，继续执行", theme.primaryBtnBg, theme.primaryBtnFg);
        host.applyBtnHeightSpec(btnResume, 38, 10, 7);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        btnResume.setLayoutParams(lp);
        btnResume.setOnClickListener(v -> host.runCommandWithCurrentContext(finalPrompt));
        card.addView(btnResume);

        host.layoutMessages.addView(card);
        if (scroll) host.scrollToBottom();
    }

    void renderFailureRecoveryCard(HarnessSessionStore.FailureMeta meta, boolean scroll) {
        ThemeManager theme = host.currentTheme();
        if (host.layoutMessages == null) return;
        final HarnessSessionStore.FailureMeta safe = meta != null ? meta : new HarnessSessionStore.FailureMeta();
        final String rawHandoffPkg = safe.handoffPackage != null ? safe.handoffPackage.trim() : "";
        final String approvalId = safe.approvalId != null ? safe.approvalId.trim() : "";
        final String resolvedHandoffPkg = ExoRemoteClient.resolveHandoffPackageString(host, rawHandoffPkg);
        final String kind = CommandCoordinator.normalizeFailureKind(safe.failureKind, approvalId, resolvedHandoffPkg);
        final String stepReached = safe.stepReached != null ? safe.stepReached.trim() : "";
        final String reason = (safe.humanReason != null && !safe.humanReason.trim().isEmpty())
                ? safe.humanReason.trim()
                : "电脑端本次未能完整走完";
        final String effectivePrompt = (safe.originalPrompt != null && !safe.originalPrompt.trim().isEmpty())
                ? safe.originalPrompt.trim()
                : host.lastTrackedUserPrompt;

        boolean isApprovalKind = CommandCoordinator.FAILURE_APPROVAL_REQUIRED.equals(kind) || !approvalId.isEmpty();
        boolean isHandoffKind = CommandCoordinator.FAILURE_HANDOFF_REQUIRED.equals(kind) || !resolvedHandoffPkg.isEmpty();
        boolean isModelOrTimeoutKind = CommandCoordinator.FAILURE_MODEL_RATE_LIMIT.equals(kind)
                || CommandCoordinator.FAILURE_TOOL_TIMEOUT.equals(kind)
                || CommandCoordinator.FAILURE_EMPTY_REPLY.equals(kind)
                || CommandCoordinator.FAILURE_INTERRUPTED.equals(kind);
        boolean isActionPause = isApprovalKind || isHandoffKind;

        String warnColor = theme.isDark ? ThemeManager.SEMANTIC_AMBER_TEXT_DARK : ThemeManager.SEMANTIC_AMBER_TEXT_LIGHT;
        String dangerColor = theme.isDark ? ThemeManager.SEMANTIC_RED_TEXT_DARK : ThemeManager.SEMANTIC_RED_TEXT_LIGHT;
        String greenColor = theme.isDark ? ThemeManager.SEMANTIC_GREEN_TEXT_DARK : ThemeManager.SEMANTIC_GREEN_TEXT_LIGHT;

        LinearLayout card = host.makeCard(
                theme.surface,
                isActionPause ? ThemeManager.SEMANTIC_AMBER : ThemeManager.SEMANTIC_RED,
                theme.cornerRadiusDp);

        TextView header = new TextView(host);
        String headerText;
        if (isApprovalKind) {
            headerText = "电脑端请求确认";
        } else if (isHandoffKind) {
            headerText = "需要你顺手登录或验证";
        } else if (CommandCoordinator.FAILURE_PHONE_OFFLINE.equals(kind)) {
            headerText = "手机连接暂未就绪";
        } else if (CommandCoordinator.FAILURE_MODEL_RATE_LIMIT.equals(kind)) {
            headerText = "电脑主模型限流繁忙";
        } else if (CommandCoordinator.FAILURE_TOOL_TIMEOUT.equals(kind)) {
            headerText = "电脑执行超时未返回";
        } else if (CommandCoordinator.FAILURE_INTERRUPTED.equals(kind)) {
            headerText = "任务已被中断";
        } else if (CommandCoordinator.FAILURE_EMPTY_REPLY.equals(kind)) {
            headerText = "电脑模型未返回正文";
        } else {
            headerText = "电脑端本次未走完";
        }
        header.setText(headerText);
        header.setTextColor(ThemeManager.parseColorSafe(
                isActionPause ? warnColor : dangerColor, isActionPause ? Color.DKGRAY : Color.RED));
        header.setTextSize(13f);
        header.setTypeface(null, Typeface.BOLD);
        card.addView(header);

        if (!stepReached.isEmpty()) {
            TextView tvStep = new TextView(host);
            tvStep.setText("已执行到：" + stepReached);
            tvStep.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
            tvStep.setTextSize(12f);
            tvStep.setPadding(0, host.dp(4), 0, 0);
            card.addView(tvStep);
        }

        TextView tvReason = new TextView(host);
        tvReason.setText("原因：" + reason);
        tvReason.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvReason.setTextSize(12.5f);
        tvReason.setPadding(0, host.dp(4), 0, host.dp(8));
        card.addView(tvReason);

        Button b1Local = host.makeActionBtn(
                "改由手机本机后台查",
                CommandCoordinator.FAILURE_PHONE_OFFLINE.equals(kind)
                        || CommandCoordinator.FAILURE_TOOL_FAILED.equals(kind) ? theme.primaryBtnBg : theme.inputBg,
                CommandCoordinator.FAILURE_PHONE_OFFLINE.equals(kind)
                        || CommandCoordinator.FAILURE_TOOL_FAILED.equals(kind) ? theme.primaryBtnFg : theme.textPrimary);
        b1Local.setOnClickListener(v -> {
            if (!"chat".equals(host.activeTab)) host.switchTab("chat");
            CommandCoordinator.dispatchLocalOnlyOverrideAsync(host, effectivePrompt);
        });

        final Button b2Approve = host.makeActionBtn(
                "允许电脑本次执行",
                isApprovalKind ? theme.primaryBtnBg : theme.inputBg,
                isApprovalKind ? theme.primaryBtnFg : greenColor);
        final Button b2Reject = host.makeActionBtn("拒绝并拦截", theme.inputBg, dangerColor);
        b2Approve.setOnClickListener(v -> {
            if (!approvalId.isEmpty()) {
                b2Approve.setEnabled(false);
                b2Reject.setEnabled(false);
                b2Approve.setText("批准中…");
                ExoRemoteClient.approveRemoteActionAsync(host, approvalId, true, (resp, expired) ->
                        host.runOnUiThread(() -> {
                            if (expired) {
                                host.addSystemNote("原审批已超时，正在自动携带一次性授权重新提交任务…");
                                CommandCoordinator.dispatchRecoveryToExoAsync(
                                        host, effectivePrompt, "审批超时自动续跑",
                                        false, false, true, false);
                            } else if (resp != null && resp.optBoolean("ok", false)) {
                                b2Approve.setText("已批准执行");
                                host.addSystemNote("已发送授权批准，电脑端继续执行中…");
                            } else {
                                b2Approve.setEnabled(true);
                                b2Reject.setEnabled(true);
                                b2Approve.setText("允许电脑本次执行");
                                String err = resp != null ? resp.optString("error", "请求未送达") : "请求未送达";
                                Toast.makeText(host.getApplicationContext(), "审批发送失败：" + err, Toast.LENGTH_LONG).show();
                            }
                        }));
            } else {
                CommandCoordinator.dispatchRecoveryToExoAsync(
                        host, effectivePrompt, "允许电脑本次执行",
                        false, false, true, false);
            }
        });
        b2Reject.setOnClickListener(v -> {
            if (approvalId.isEmpty()) return;
            b2Approve.setEnabled(false);
            b2Reject.setEnabled(false);
            b2Reject.setText("拦截中…");
            ExoRemoteClient.approveRemoteActionAsync(host, approvalId, false, (resp, expired) ->
                    host.runOnUiThread(() -> {
                        b2Reject.setText("已拒绝拦截");
                        host.addSystemNote(expired ? "该审批已超时，已自动清理。" : "已拒绝并拦截电脑本次操作。");
                    }));
        });

        Button b3Handoff = host.makeActionBtn(
                "切前台我来登录/验证",
                isHandoffKind ? theme.primaryBtnBg : theme.inputBg,
                isHandoffKind ? theme.primaryBtnFg : warnColor);
        b3Handoff.setOnClickListener(v -> {
            host.pendingHandoffResumePrompt = effectivePrompt;
            if (host.handoffResumeBanner != null) {
                host.handoffResumeBanner.setVisibility(View.VISIBLE);
            }
            boolean launched = false;
            String targetPkg = ExoRemoteClient.resolveHandoffPackageString(host, rawHandoffPkg);
            if (!targetPkg.isEmpty()) {
                try {
                    Intent launch = host.getPackageManager().getLaunchIntentForPackage(targetPkg);
                    if (launch != null) {
                        launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        host.startActivity(launch);
                        launched = true;
                    }
                } catch (Throwable ignored) {}
            }
            Toast.makeText(
                    host.getApplicationContext(),
                    launched
                            ? "已为你打开应用，完成后点顶部「我已弄好，让电脑继续」"
                            : "请切到目标应用完成登录/验证，回来后点顶部「我已弄好，让电脑继续」",
                    Toast.LENGTH_LONG).show();
        });

        Button b4Flash = host.makeActionBtn(
                "换备用轻量模型重跑",
                isModelOrTimeoutKind ? theme.primaryBtnBg : theme.inputBg,
                isModelOrTimeoutKind ? theme.primaryBtnFg : theme.textPrimary);
        b4Flash.setOnClickListener(v ->
                CommandCoordinator.dispatchRecoveryToExoAsync(
                        host, effectivePrompt, "换备用轻量模型重跑",
                        true, false, false, false));

        Button b5SkipApp = host.makeActionBtn(
                "跳过翻 App 直接推荐", theme.inputBg, theme.textPrimary);
        b5SkipApp.setOnClickListener(v ->
                CommandCoordinator.dispatchRecoveryToExoAsync(
                        host, effectivePrompt, "跳过翻 App 直接推荐",
                        false, true, false, false));

        List<String> rankedKeys = CommandCoordinator.rankRecoveryActionsForFailure(kind, approvalId, resolvedHandoffPkg);
        List<Button> ordered = new ArrayList<>();
        for (String key : rankedKeys) {
            if ("approve".equals(key)) ordered.add(b2Approve);
            else if ("reject".equals(key)) ordered.add(b2Reject);
            else if ("handoff".equals(key)) ordered.add(b3Handoff);
            else if ("flash".equals(key)) ordered.add(b4Flash);
            else if ("local".equals(key)) ordered.add(b1Local);
            else if ("skip_app".equals(key)) ordered.add(b5SkipApp);
        }

        for (int i = 0; i < ordered.size(); i += 2) {
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            row.setGravity(Gravity.CENTER_VERTICAL);
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.setMargins(0, host.dp(3), 0, host.dp(3));
            row.setLayoutParams(rlp);

            Button left = ordered.get(i);
            left.setTextSize(11.5f);
            host.applyBtnHeightSpec(left, 38, 8, 6);
            if (i + 1 < ordered.size()) {
                LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f);
                lLp.setMarginEnd(host.dp(6));
                left.setLayoutParams(lLp);
                row.addView(left);

                Button right = ordered.get(i + 1);
                right.setTextSize(11.5f);
                host.applyBtnHeightSpec(right, 38, 8, 6);
                right.setLayoutParams(new LinearLayout.LayoutParams(
                        0, ViewGroup.LayoutParams.MATCH_PARENT, 1f));
                row.addView(right);
            } else {
                left.setLayoutParams(new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
                row.addView(left);
            }
            card.addView(row);
        }

        host.layoutMessages.addView(card);
        if (scroll) host.scrollToBottom();
    }

    void addThoughtCard(String thought, boolean scroll) {
        ThemeManager theme = host.currentTheme();
        LinearLayout card = host.makeCard(theme.surface, theme.border, 13);
        TextView header = new TextView(host);
        header.setText("思考过程（点击展开）");
        header.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        header.setTextSize(12f);
        header.setTypeface(null, Typeface.BOLD);

        LinearLayout bodyBox = new LinearLayout(host);
        bodyBox.setOrientation(LinearLayout.VERTICAL);
        bodyBox.setPadding(0, host.dp(6), 0, 0);
        bodyBox.setVisibility(View.GONE);
        MarkdownRenderer.renderInto(host, bodyBox, thought, theme, 12f, theme.textSecondary);

        View.OnClickListener toggle = v -> {
            boolean open = bodyBox.getVisibility() != View.VISIBLE;
            bodyBox.setVisibility(open ? View.VISIBLE : View.GONE);
            header.setText(open ? "思考过程（点击收起）" : "思考过程（点击展开）");
        };
        header.setOnClickListener(toggle);
        card.setOnClickListener(toggle);
        card.addView(header);
        card.addView(bodyBox);
        host.layoutMessages.addView(card);
        if (scroll) host.scrollToBottom();
    }

    void addCmdResultCard(boolean approved, String cmd, String output, boolean scroll) {
        ThemeManager theme = host.currentTheme();
        String cleanCmd = MonoIcons.stripColorEmoji(cmd != null ? cmd : "");
        LinearLayout card = host.makeCard(theme.surface, theme.border, 13);
        TextView header = new TextView(host);
        boolean securityBlocked = !approved && MainActivity.isSecurityBlockedAudit(cleanCmd, output);
        String prefix = approved ? "已完成 · " : (securityBlocked ? "已拦截 · " : "未完成 · ");
        String colorHex = approved
                ? theme.greenTextHex()
                : (securityBlocked ? theme.redTextHex() : ThemeManager.SEMANTIC_AMBER);
        header.setText(prefix + cleanCmd);
        header.setTextColor(ThemeManager.parseColorSafe(colorHex, Color.GRAY));
        header.setTextSize(12f);
        header.setTypeface(null, Typeface.BOLD);

        TextView body = new TextView(host);
        String safeOut = output != null ? output : "";
        body.setText(safeOut.length() > 1600 ? safeOut.substring(0, 1600) + "\n...(已截断)" : safeOut);
        body.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        body.setTextSize(11.5f);
        body.setTypeface(Typeface.MONOSPACE);
        body.setPadding(0, host.dp(6), 0, 0);
        body.setTextIsSelectable(true);
        body.setVisibility(View.GONE);

        header.setOnClickListener(v -> body.setVisibility(body.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        card.setOnClickListener(v -> body.setVisibility(body.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE));
        card.addView(header);
        card.addView(body);
        host.layoutMessages.addView(card);
        if (scroll) host.scrollToBottom();
    }

    void addBubble(
            String text,
            boolean isUser,
            boolean scroll,
            final List<ExoRemoteClient.MemoryRef> memoryRefs,
            final List<HarnessSessionStore.Attachment> attachments,
            final String cleanSender,
            final String resultMetaLabel
    ) {
        ThemeManager theme = host.currentTheme();
        final String associatedUserPrompt = host.lastTrackedUserPrompt;
        final String rawText = text != null ? text : "";
        final String safeText = isUser ? rawText : MonoIcons.stripColorEmoji(rawText);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);

        if (isUser) {
            List<HarnessSessionStore.Attachment> safeAtts = attachments != null
                    ? attachments : Collections.emptyList();
            LinearLayout wrap = new LinearLayout(host);
            wrap.setOrientation(LinearLayout.VERTICAL);
            wrap.setGravity(Gravity.END);
            LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            wlp.setMargins(host.dp(36), host.dp(6), 0, host.dp(6));
            wrap.setLayoutParams(wlp);

            LinearLayout bubble = new LinearLayout(host);
            bubble.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable gd = new GradientDrawable();
            gd.setColor(ThemeManager.parseColorSafe(theme.userCard, Color.LTGRAY));
            gd.setStroke(Math.max(1, host.dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
            float r = host.dp(16);
            float rSm = host.dp(4);
            gd.setCornerRadii(new float[]{r, r, r, r, rSm, rSm, r, r});
            bubble.setBackground(gd);
            boolean hasText = !safeText.trim().isEmpty();
            boolean onlyMedia = !hasText && !safeAtts.isEmpty();
            bubble.setPadding(host.dp(onlyMedia ? 8 : 13), host.dp(onlyMedia ? 8 : 10),
                    host.dp(onlyMedia ? 8 : 13), host.dp(onlyMedia ? 8 : 10));
            bubble.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

            if (!safeAtts.isEmpty()) {
                renderUserBubbleAttachments(bubble, safeAtts, hasText);
            }

            if (hasText) {
                TextView tvMsg = new TextView(host);
                tvMsg.setText(safeText);
                tvMsg.setTextColor(textPrimary);
                tvMsg.setTextSize(13.8f * theme.fontScale);
                tvMsg.setLineSpacing(host.dp(2), 1.0f);
                tvMsg.setTextIsSelectable(true);
                bubble.addView(tvMsg);
            } else if (safeAtts.isEmpty()) {
                TextView tvMsg = new TextView(host);
                tvMsg.setText("");
                tvMsg.setTextColor(textPrimary);
                bubble.addView(tvMsg);
            }

            wrap.addView(bubble);

            if (hasText) {
                LinearLayout userFoot = new LinearLayout(host);
                userFoot.setOrientation(LinearLayout.HORIZONTAL);
                userFoot.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
                userFoot.setPadding(0, host.dp(2), host.dp(2), 0);

                TextView tvUserCopy = host.makeSubtleTextLink("复制");
                tvUserCopy.setTextSize(11.2f);
                tvUserCopy.setTextColor(textMuted);
                tvUserCopy.setOnClickListener(v -> host.copyPlainTextToClipboard("ShellMind", safeText, "已复制消息"));
                userFoot.addView(tvUserCopy);
                wrap.addView(userFoot);
            }

            host.layoutMessages.addView(wrap);
            if (scroll) host.scrollToBottomForce();
            return;
        }

        // 助手消息或成果卡片（严格区分本机独立模型 vs 电脑外骨骼/远程引擎来源）
        boolean fromRemoteDesktop = MainActivity.isRemoteDesktopMessageSource(cleanSender);
        boolean isResultCard = fromRemoteDesktop
                || safeText.contains("已更新")
                || safeText.contains("原稿已留好备份")
                || safeText.contains("已同步");

        if (isResultCard) {
            LinearLayout resultCard = host.makeCard(theme.surface, theme.border, 16);
            resultCard.setPadding(host.dp(14), host.dp(13), host.dp(14), host.dp(13));

            LinearLayout headRow = new LinearLayout(host);
            headRow.setOrientation(LinearLayout.HORIZONTAL);
            headRow.setBaselineAligned(false);
            headRow.setGravity(Gravity.CENTER_VERTICAL);
            ImageView ivDoc = new ImageView(host);
            ivDoc.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.DOC, 15, textPrimary));
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            dlp.setMarginEnd(host.dp(7));
            headRow.addView(ivDoc, dlp);

            TextView tvTitle = new TextView(host);
            String cardTitle = !cleanSender.isEmpty()
                    ? cleanSender
                    : (fromRemoteDesktop ? "电脑处理完成" : "本机处理完成");
            tvTitle.setText(cardTitle);
            tvTitle.setTextColor(textPrimary);
            tvTitle.setTextSize(13.5f * theme.fontScale);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            headRow.addView(tvTitle);

            TextView tvMeta = new TextView(host);
            tvMeta.setText(resultMetaLabel);
            tvMeta.setTextColor(textMuted);
            tvMeta.setTextSize(11.5f);
            headRow.addView(tvMeta);
            resultCard.addView(headRow);

            LinearLayout mdBox = new LinearLayout(host);
            mdBox.setOrientation(LinearLayout.VERTICAL);
            mdBox.setPadding(0, host.dp(7), 0, host.dp(10));
            JSONArray webSources = CommandCoordinator.consumeLatestWebSources(
                    HarnessSessionStore.getActiveSessionId(host));
            MarkdownRenderer.renderInto(host, mdBox, safeText, webSources, theme, 13.2f, theme.textSecondary);
            resultCard.addView(mdBox);

            final LinearLayout actionsRow = new LinearLayout(host);
            actionsRow.setOrientation(LinearLayout.HORIZONTAL);
            actionsRow.setBaselineAligned(false);
            actionsRow.setGravity(Gravity.CENTER_VERTICAL);
            actionsRow.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            populateResultCardActions(actionsRow, cardTitle, safeText);
            if (memoryRefs != null && !memoryRefs.isEmpty()) {
                TextView tvMemRef = host.makeSubtleTextLink(MainActivity.formatMemoryRefsFootprintLabel(memoryRefs.size()));
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                mlp.setMarginStart(host.dp(10));
                tvMemRef.setLayoutParams(mlp);
                tvMemRef.setOnClickListener(v -> host.showMemoryRefsSheetDialog(memoryRefs, host.offlineDemoController.isActive()));
                actionsRow.addView(tvMemRef);
            }
            resultCard.addView(actionsRow);

            host.layoutMessages.addView(resultCard);
        } else {
            LinearLayout aiBlock = new LinearLayout(host);
            aiBlock.setOrientation(LinearLayout.VERTICAL);
            aiBlock.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(10));
            GradientDrawable aiBg = new GradientDrawable();
            aiBg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.WHITE));
            aiBg.setStroke(Math.max(1, host.dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
            aiBg.setCornerRadius(host.dp(15));
            aiBlock.setBackground(aiBg);
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            blp.setMargins(host.dp(2), host.dp(5), host.dp(10), host.dp(7));
            aiBlock.setLayoutParams(blp);

            LinearLayout mdBox = new LinearLayout(host);
            mdBox.setOrientation(LinearLayout.VERTICAL);
            JSONArray webSources = CommandCoordinator.consumeLatestWebSources(
                    HarnessSessionStore.getActiveSessionId(host));
            MarkdownRenderer.renderInto(host, mdBox, safeText, webSources, theme, 13.8f, theme.textPrimary);
            aiBlock.addView(mdBox);

            // 右下角极轻操作行（只保留真实可用操作，不展示未经模型实证的伪记忆引用脚印）
            LinearLayout footRow = new LinearLayout(host);
            footRow.setOrientation(LinearLayout.HORIZONTAL);
            footRow.setBaselineAligned(false);
            footRow.setGravity(Gravity.CENTER_VERTICAL);
            footRow.setPadding(0, host.dp(6), 0, 0);

            TextView tvCopy = host.makeSubtleTextLink("复制");
            tvCopy.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("ShellMind", safeText));
                }
                host.toast("已复制回复");
            });
            footRow.addView(tvCopy);

            if (safeText.length() > 80) {
                TextView tvPrev = host.makeSubtleTextLink("看详情");
                LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                plp.setMarginStart(host.dp(10));
                tvPrev.setLayoutParams(plp);
                tvPrev.setOnClickListener(v -> host.openResultPreviewPane(
                        cleanSender.isEmpty() ? "内容详情" : cleanSender, safeText));
                footRow.addView(tvPrev);
            }

            if (memoryRefs != null && !memoryRefs.isEmpty()) {
                TextView tvMemRef = host.makeSubtleTextLink(MainActivity.formatMemoryRefsFootprintLabel(memoryRefs.size()));
                LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                mlp.setMarginStart(host.dp(10));
                tvMemRef.setLayoutParams(mlp);
                tvMemRef.setOnClickListener(v -> host.showMemoryRefsSheetDialog(memoryRefs, host.offlineDemoController.isActive()));
                footRow.addView(tvMemRef);
            }

            if (!fromRemoteDesktop && ConfigManager.isPartEnabled(host, "exo-remote") && host.desktopConnectedCached) {
                TextView tvDeep = host.makeSubtleTextLink("电脑深思");
                LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                dlp.setMarginStart(host.dp(10));
                tvDeep.setLayoutParams(dlp);
                tvDeep.setOnClickListener(v -> CommandCoordinator.dispatchEscalatedToMainBrainAsync(
                        host, associatedUserPrompt, safeText));
                footRow.addView(tvDeep);
            }

            aiBlock.addView(footRow);
            host.layoutMessages.addView(aiBlock);
            if (scroll) {
                boolean pinToTop = SelfExplainGuide.WELCOME_NOVICE_PROMPT.equals(associatedUserPrompt)
                        || SelfExplainGuide.CONNECT_PC_HELP_PROMPT.equals(associatedUserPrompt)
                        || SelfExplainGuide.isSoftwareGuideQuestion(associatedUserPrompt);
                if (pinToTop) {
                    host.scrollToViewTop(aiBlock);
                } else {
                    host.scrollToBottom();
                }
            }
            return;
        }

        if (scroll) host.scrollToBottom();
    }

    private void renderUserBubbleAttachments(
            LinearLayout bubble,
            List<HarnessSessionStore.Attachment> attachments,
            boolean hasTextBelow
    ) {
        List<HarnessSessionStore.Attachment> images = new ArrayList<>();
        List<HarnessSessionStore.Attachment> others = new ArrayList<>();
        for (HarnessSessionStore.Attachment att : attachments) {
            if (att == null) continue;
            if (HarnessSessionStore.Attachment.KIND_IMAGE.equals(att.kind)) {
                images.add(att);
            } else {
                others.add(att);
            }
        }

        if (!images.isEmpty()) {
            if (images.size() == 1) {
                View imgView = buildSingleBubbleImageView(images.get(0));
                LinearLayout.LayoutParams lp = (LinearLayout.LayoutParams) imgView.getLayoutParams();
                if (hasTextBelow || !others.isEmpty()) lp.bottomMargin = host.dp(8);
                bubble.addView(imgView, lp);
            } else {
                LinearLayout grid = buildMultiBubbleImageGrid(images);
                LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                if (hasTextBelow || !others.isEmpty()) glp.bottomMargin = host.dp(8);
                bubble.addView(grid, glp);
            }
        }

        for (int i = 0; i < others.size(); i++) {
            HarnessSessionStore.Attachment att = others.get(i);
            View card = buildNonImageAttachmentCard(att);
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (hasTextBelow || i < others.size() - 1) clp.bottomMargin = host.dp(7);
            bubble.addView(card, clp);
        }
    }

    private View buildSingleBubbleImageView(final HarnessSessionStore.Attachment att) {
        ThemeManager theme = host.currentTheme();
        final File file = !att.localPath.isEmpty() ? new File(att.localPath) : null;
        if (file == null || !file.isFile()) {
            return buildMissingImagePlaceholderCard(att);
        }
        int maxW = host.dp(220);
        int maxH = host.dp(256);
        int minSide = host.dp(96);
        int targetW = maxW;
        int targetH = host.dp(165);
        int[] dims = ChatAttachmentMedia.readImageDimensions(file);
        if (dims != null && dims[0] > 0 && dims[1] > 0) {
            float ratio = (float) dims[1] / dims[0];
            if (dims[0] >= dims[1]) {
                targetW = maxW;
                targetH = Math.max(minSide, Math.min(maxH, Math.round(targetW * ratio)));
            } else {
                targetH = Math.min(maxH, host.dp(220));
                targetW = Math.max(minSide, Math.min(maxW, Math.round(targetH / ratio)));
            }
        }

        final int radiusPx = host.dp(12);
        ImageView iv = new ImageView(host);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackgroundColor(ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY));
        iv.setClipToOutline(true);
        iv.setOutlineProvider(new ViewOutlineProvider() {
            @Override
            public void getOutline(View view, Outline outline) {
                outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
            }
        });
        iv.setLayoutParams(new LinearLayout.LayoutParams(targetW, targetH));
        iv.setClickable(true);
        iv.setFocusable(true);
        iv.setContentDescription(!att.displayName.isEmpty() ? att.displayName : "查看图片");
        iv.setOnClickListener(v -> ChatAttachmentMedia.showFullImageViewer(
                host, file, !att.displayName.isEmpty() ? att.displayName : file.getName()));
        ChatAttachmentMedia.loadThumbnailAsync(iv, att.localPath, targetW * 2, targetH * 2);
        return iv;
    }

    private LinearLayout buildMultiBubbleImageGrid(List<HarnessSessionStore.Attachment> images) {
        ThemeManager theme = host.currentTheme();
        LinearLayout grid = new LinearLayout(host);
        grid.setOrientation(LinearLayout.VERTICAL);
        int cols = images.size() == 2 || images.size() == 4 ? 2 : 3;
        int cellPx = cols == 2 ? host.dp(104) : host.dp(72);
        int gapPx = host.dp(6);
        final int radiusPx = host.dp(10);

        for (int i = 0; i < images.size(); i += cols) {
            LinearLayout row = new LinearLayout(host);
            row.setOrientation(LinearLayout.HORIZONTAL);
            if (i > 0) {
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                rlp.topMargin = gapPx;
                row.setLayoutParams(rlp);
            }
            for (int c = 0; c < cols && (i + c) < images.size(); c++) {
                final HarnessSessionStore.Attachment att = images.get(i + c);
                final File file = !att.localPath.isEmpty() ? new File(att.localPath) : null;
                ImageView cell = new ImageView(host);
                cell.setScaleType(ImageView.ScaleType.CENTER_CROP);
                cell.setBackgroundColor(ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY));
                cell.setClipToOutline(true);
                cell.setOutlineProvider(new ViewOutlineProvider() {
                    @Override
                    public void getOutline(View view, Outline outline) {
                        outline.setRoundRect(0, 0, view.getWidth(), view.getHeight(), radiusPx);
                    }
                });
                LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(cellPx, cellPx);
                if (c > 0) clp.setMarginStart(gapPx);
                cell.setLayoutParams(clp);
                cell.setClickable(true);
                cell.setFocusable(true);
                if (file != null && file.isFile()) {
                    ChatAttachmentMedia.loadThumbnailAsync(cell, att.localPath, cellPx * 2, cellPx * 2);
                    cell.setOnClickListener(v -> ChatAttachmentMedia.showFullImageViewer(
                            host, file, !att.displayName.isEmpty() ? att.displayName : file.getName()));
                } else {
                    cell.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.IMAGE, 24,
                            ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY)));
                    cell.setScaleType(ImageView.ScaleType.CENTER);
                }
                row.addView(cell);
            }
            grid.addView(row);
        }
        return grid;
    }

    private View buildMissingImagePlaceholderCard(HarnessSessionStore.Attachment att) {
        ThemeManager theme = host.currentTheme();
        LinearLayout box = new LinearLayout(host);
        box.setOrientation(LinearLayout.HORIZONTAL);
        box.setBaselineAligned(false);
        box.setGravity(Gravity.CENTER_VERTICAL);
        box.setPadding(host.dp(10), host.dp(8), host.dp(12), host.dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.WHITE));
        bg.setStroke(Math.max(1, host.dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
        bg.setCornerRadius(host.dp(10));
        box.setBackground(bg);

        ImageView iv = new ImageView(host);
        iv.setImageDrawable(MonoIcons.create(host, MonoIcons.Icon.IMAGE, 18,
                ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY)));
        LinearLayout.LayoutParams ilp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        ilp.setMarginEnd(host.dp(8));
        box.addView(iv, ilp);

        TextView tv = new TextView(host);
        String name = !att.displayName.isEmpty() ? att.displayName : "图片";
        tv.setText(name + "（已移除本地缓存）");
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tv.setTextSize(12f);
        box.addView(tv);
        box.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return box;
    }

    private View buildNonImageAttachmentCard(final HarnessSessionStore.Attachment att) {
        ThemeManager theme = host.currentTheme();
        boolean isAudio = HarnessSessionStore.Attachment.KIND_AUDIO.equals(att.kind);
        boolean isPdf = HarnessSessionStore.Attachment.KIND_PDF.equals(att.kind);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int accentColor = ThemeManager.parseColorSafe(theme.accentTextHex(), Color.DKGRAY);

        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setBaselineAligned(false);
        card.setGravity(Gravity.CENTER_VERTICAL);
        card.setPadding(host.dp(10), host.dp(8), host.dp(12), host.dp(8));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.WHITE));
        bg.setStroke(Math.max(1, host.dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
        bg.setCornerRadius(host.dp(11));
        card.setBackground(bg);

        FrameLayout badge = new FrameLayout(host);
        int badgePx = host.dp(32);
        badge.setLayoutParams(new LinearLayout.LayoutParams(badgePx, badgePx));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(ThemeManager.parseColorSafe(theme.accentSoftHex(), Color.LTGRAY));
        badgeBg.setCornerRadius(host.dp(8));
        badge.setBackground(badgeBg);
        ImageView iv = new ImageView(host);
        MonoIcons.Icon icon = isAudio
                ? MonoIcons.Icon.MIC
                : (isPdf ? MonoIcons.Icon.DOC : MonoIcons.Icon.FILE);
        iv.setImageDrawable(MonoIcons.create(host, icon, 16, accentColor));
        badge.addView(iv, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER));
        card.addView(badge);

        LinearLayout info = new LinearLayout(host);
        info.setOrientation(LinearLayout.VERTICAL);
        info.setPadding(host.dp(9), 0, host.dp(4), 0);

        TextView tvTitle = new TextView(host);
        String title = isAudio
                ? "语音消息"
                : (!att.displayName.isEmpty() ? att.displayName : (isPdf ? "PDF 文档" : "文件附件"));
        tvTitle.setText(title);
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(12.6f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setMaxWidth(host.dp(170));
        tvTitle.setMaxLines(2);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        info.addView(tvTitle);

        String sizeText = HarnessSessionStore.Attachment.formatSize(att.sizeBytes);
        String subLine = isAudio
                ? (!sizeText.isEmpty() ? ("语音输入 · " + sizeText) : "语音输入")
                : (!sizeText.isEmpty() ? (sizeText + " · 点击打开") : "点击查看");
        TextView tvSub = new TextView(host);
        tvSub.setText(subLine);
        tvSub.setTextColor(textSub);
        tvSub.setTextSize(11.2f);
        tvSub.setPadding(0, host.dp(2), 0, 0);
        info.addView(tvSub);
        card.addView(info);

        if (!isAudio && !att.localPath.isEmpty()) {
            card.setClickable(true);
            card.setFocusable(true);
            card.setOnClickListener(v -> ChatAttachmentMedia.openAttachmentFile(host, att));
        }
        return card;
    }

    void showActiveThinkingCard(String statusText) {
        ThemeManager theme = host.currentTheme();
        if (host.layoutMessages == null || theme == null) return;
        String cleanLabel = (statusText != null && !statusText.trim().isEmpty())
                ? MonoIcons.stripColorEmoji(statusText).trim()
                : "正在思考中…";
        if (activeThinkingCard != null && activeThinkingCard.getParent() == host.layoutMessages) {
            if (activeThinkingTextView != null) {
                activeThinkingTextView.setText(cleanLabel);
            }
            if (host.layoutMessages.indexOfChild(activeThinkingCard) != host.layoutMessages.getChildCount() - 1) {
                host.layoutMessages.removeView(activeThinkingCard);
                host.layoutMessages.addView(activeThinkingCard);
            }
            return;
        }
        removeActiveThinkingCard();

        LinearLayout card = new LinearLayout(host);
        card.setOrientation(LinearLayout.HORIZONTAL);
        card.setBaselineAligned(false);
        card.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.WHITE));
        bg.setStroke(Math.max(1, host.dp(1) / 2), ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
        bg.setCornerRadius(host.dp(14));
        card.setBackground(bg);
        card.setPadding(host.dp(13), host.dp(10), host.dp(14), host.dp(10));
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(host.dp(2), host.dp(4), host.dp(24), host.dp(8));
        card.setLayoutParams(clp);

        View dot = new View(host);
        GradientDrawable dotBg = new GradientDrawable();
        dotBg.setShape(GradientDrawable.OVAL);
        dotBg.setColor(ThemeManager.parseColorSafe(theme.accent, Color.DKGRAY));
        dot.setBackground(dotBg);
        int dotPx = host.dp(8);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(dotPx, dotPx);
        dLp.setMarginEnd(host.dp(9));
        card.addView(dot, dLp);

        TextView tv = new TextView(host);
        tv.setText(cleanLabel);
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tv.setTextSize(12.6f);
        tv.setTypeface(null, Typeface.BOLD);
        card.addView(tv);

        ObjectAnimator pulse = ObjectAnimator.ofFloat(dot, View.ALPHA, 1.0f, 0.25f);
        pulse.setDuration(760L);
        pulse.setRepeatMode(ValueAnimator.REVERSE);
        pulse.setRepeatCount(ValueAnimator.INFINITE);
        pulse.start();

        activeThinkingCard = card;
        activeThinkingTextView = tv;
        activeThinkingDotAnim = pulse;
        host.layoutMessages.addView(card);
        host.scrollToBottom();
    }

    void removeActiveThinkingCard() {
        if (activeThinkingDotAnim != null) {
            try {
                activeThinkingDotAnim.cancel();
            } catch (Throwable ignored) {}
            activeThinkingDotAnim = null;
        }
        if (activeThinkingCard != null) {
            ViewGroup parent = (ViewGroup) activeThinkingCard.getParent();
            if (parent != null) {
                parent.removeView(activeThinkingCard);
            }
            activeThinkingCard = null;
        }
        activeThinkingTextView = null;
    }

    private void populateResultCardActions(LinearLayout actionsRow, String title, String content) {
        ThemeManager theme = host.currentTheme();
        actionsRow.removeAllViews();
        final String safeContent = content != null ? content : "";

        Button btnCopy = host.makeActionBtn("复制全文", theme.primaryBtnBg, theme.primaryBtnFg);
        btnCopy.setTextSize(12f);
        host.applyBtnHeightSpec(btnCopy, 32, 13, 5);
        LinearLayout.LayoutParams lp1 = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp1.setMarginEnd(host.dp(8));
        btnCopy.setLayoutParams(lp1);
        btnCopy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) host.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ShellMind", safeContent));
            }
            host.toast("已复制全文");
        });

        Button btnDetail = host.makeActionBtn("看详情", theme.bg, theme.textPrimary);
        btnDetail.setTextSize(12f);
        host.applyBtnHeightSpec(btnDetail, 32, 11, 5);
        GradientDrawable detBg = new GradientDrawable();
        detBg.setColor(ThemeManager.parseColorSafe(theme.bg, Color.WHITE));
        detBg.setStroke(Math.max(1, host.dp(1) / 2), ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY));
        detBg.setCornerRadius(host.dp(9));
        btnDetail.setBackground(detBg);
        btnDetail.setOnClickListener(v -> host.openResultPreviewPane(title, safeContent));

        actionsRow.addView(btnCopy);
        actionsRow.addView(btnDetail);
    }

    void addRemoteChannelHandoffBubble(
            String message, final String url, String channelLabel, final String userPrompt) {
        ThemeManager theme = host.currentTheme();
        if (host.layoutMessages == null || theme == null) return;
        LinearLayout block = new LinearLayout(host);
        block.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        blp.setMargins(host.dp(2), host.dp(6), host.dp(2), host.dp(8));
        block.setLayoutParams(blp);

        LinearLayout card = host.makeCard(theme.surface, theme.border, 16);
        card.setPadding(host.dp(14), host.dp(12), host.dp(14), host.dp(12));

        TextView tvTitle = new TextView(host);
        String cleanLabel = (channelLabel != null && !channelLabel.trim().isEmpty())
                ? channelLabel.trim()
                : RemoteWebChannelManager.DEFAULT_LABEL;
        tvTitle.setText("远程网页 · " + cleanLabel);
        tvTitle.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvTitle.setTextSize(13.2f * theme.fontScale);
        tvTitle.setTypeface(null, Typeface.BOLD);
        card.addView(tvTitle);

        TextView tvBody = new TextView(host);
        tvBody.setText(MonoIcons.stripColorEmoji(message != null ? message : ""));
        tvBody.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvBody.setTextSize(13f * theme.fontScale);
        tvBody.setLineSpacing(host.dp(2), 1.0f);
        tvBody.setPadding(0, host.dp(6), 0, host.dp(10));
        card.addView(tvBody);

        LinearLayout actionRow = new LinearLayout(host);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setBaselineAligned(false);
        actionRow.setGravity(Gravity.CENTER_VERTICAL);

        Button btnOpen = host.makeActionBtn("打开备用远程网页（本机免密）", theme.primaryBtnBg, theme.primaryBtnFg);
        host.applyBtnHeightSpec(btnOpen, 38, 14, 7);
        btnOpen.setOnClickListener(v -> {
            if (userPrompt != null && !userPrompt.trim().isEmpty()) {
                host.copyPlainTextToClipboard("ShellMind 远程指令", userPrompt.trim(), null);
            }
            RemoteWebChannelManager.Config latest = RemoteWebChannelManager.loadConfig(host);
            String targetUrl = RemoteWebChannelManager.isValidUrl(url) ? url : latest.url;
            boolean ok = RemoteWebChannelManager.openInCustomTab(
                    host, targetUrl, theme.isDark, latest.preferredBrowserPackage);
            if (!ok) {
                host.toastLong("未能打开远程网页，请检查网址是否以 https:// 开头");
            }
        });
        actionRow.addView(btnOpen, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        if (userPrompt != null && !userPrompt.trim().isEmpty()) {
            TextView tvReCopy = host.makeSubtleTextLink("再复制一遍");
            LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            rlp.setMarginStart(host.dp(12));
            tvReCopy.setLayoutParams(rlp);
            tvReCopy.setOnClickListener(v -> host.copyPlainTextToClipboard(
                    "ShellMind 远程指令", userPrompt.trim(), "已重新复制刚才的话"));
            actionRow.addView(tvReCopy);
        }

        card.addView(actionRow);
        block.addView(card);
        host.layoutMessages.addView(block);
        host.scrollToBottom();
    }

}
