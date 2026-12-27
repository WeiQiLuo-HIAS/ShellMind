package io.github.shellmind;

import android.app.Activity;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Bundle;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 全系统划词润色与快处底部面板（响应 {@link Intent#ACTION_PROCESS_TEXT}）：
 * 1. 透明底部圆角面板，零切换打断，展示当前选中文本预览与 6 颗高频极速按钮；
 * 2. 直接经 {@link AiRouterClient} 走无工具轻量生成链路，兼容 Gemini 与 OpenAI 双协议与容灾降级；
 * 3. 当 {@link Intent#EXTRA_PROCESS_TEXT_READONLY} 为 false 时，提供「一键原地替换」通过
 *    {@link #setResult(int, Intent)} 将改写结果写回原输入框，并始终支持「复制结果」与「转入完整对话」。
 */
public final class ProcessTextActivity extends Activity {

    public static final String ACTION_CONTINUE_IN_CHAT = "io.github.shellmind.ACTION_CONTINUE_FROM_PROCESS_TEXT";
    public static final String EXTRA_PREFILL_PROMPT = "prefill_prompt";
    public static final String EXTRA_SOURCE_TEXT = "process_source_text";
    public static final String EXTRA_RESULT_TEXT = "process_result_text";
    public static final String EXTRA_ACTION_ID = "process_action_id";

    public static final int MAX_SELECTED_TEXT_CHARS = 6000;
    public static final int DEFAULT_PREVIEW_CHARS = 180;

    public enum QuickAction {
        POLISH(
                "polish",
                "润色更自然",
                "请把下面这段文字润色得更自然、通顺、得体，保留原意、事实与人称。直接输出修改后的正文，不要加任何开场白、说明或引号。",
                false
        ),
        TRANSLATE_ZH(
                "translate_zh",
                "译成中文",
                "请把下面这段文字准确、自然地翻译成简体中文，符合日常流畅表达。直接输出译文，不要加多余解释。",
                false
        ),
        TRANSLATE_EN(
                "translate_en",
                "译成英文",
                "Please translate the following text into natural, idiomatic English. Output only the translation without extra commentary.",
                false
        ),
        SUMMARIZE(
                "summarize",
                "提炼要点",
                "请把下面这段文字的核心信息提炼成 3 到 5 条简明要点，先给结论再列关键事实，语言平实简洁。",
                false
        ),
        DRAFT_REPLY(
                "draft_reply",
                "帮写回复",
                "对方发来了下面这段话，请帮我拟一段得体、自然、可以直接发送的回复。直接给出回复正文，不要加多余说明。",
                false
        ),
        ASK_FREE(
                "ask_free",
                "随便问",
                "请结合下面选中的这段文字，直接回答我的问题，回答尽量简洁明了。",
                true
        );

        public final String id;
        public final String label;
        public final String instruction;
        public final boolean requiresCustomQuestion;

        QuickAction(String id, String label, String instruction, boolean requiresCustomQuestion) {
            this.id = id;
            this.label = label;
            this.instruction = instruction;
            this.requiresCustomQuestion = requiresCustomQuestion;
        }
    }

    private static final List<QuickAction> ALL_ACTIONS =
            Collections.unmodifiableList(Arrays.asList(QuickAction.values()));

    private ThemeManager theme;
    private String selectedText = "";
    private boolean readOnly = true;
    private QuickAction activeAction;
    private String latestCustomQuestion = "";
    private String latestResult = "";

    private final AtomicInteger requestSeq = new AtomicInteger(0);
    private LinearLayout customAskRow;
    private EditText customAskInput;
    private LinearLayout resultSection;
    private TextView statusLabel;
    private TextView resultTextView;
    private LinearLayout resultActionsRow;
    private Button replaceButton;
    private Button copyButton;
    private Button continueButton;
    private final Button[] quickButtons = new Button[QuickAction.values().length];

    // ==================== 纯逻辑方法（可直接在 JVM 单元测试） ====================

    public static List<QuickAction> getQuickActions() {
        return ALL_ACTIONS;
    }

    public static QuickAction findActionById(String id) {
        if (id == null) return null;
        String clean = id.trim().toLowerCase(Locale.ROOT);
        for (QuickAction action : QuickAction.values()) {
            if (action.id.equals(clean)) {
                return action;
            }
        }
        return null;
    }

    public static String normalizeSelectedText(CharSequence raw) {
        if (raw == null) return "";
        String cleaned = raw.toString().replace("\r\n", "\n").trim();
        if (cleaned.length() > MAX_SELECTED_TEXT_CHARS) {
            return cleaned.substring(0, MAX_SELECTED_TEXT_CHARS).trim();
        }
        return cleaned;
    }

    public static String buildPreviewText(String text, int maxChars) {
        String clean = normalizeSelectedText(text).replaceAll("\\s+", " ");
        int limit = Math.max(24, maxChars);
        if (clean.length() <= limit) return clean;
        return clean.substring(0, limit - 1).trim() + "…";
    }

    public static boolean resolveReadOnlyFlag(boolean hasReadOnlyExtra, boolean readOnlyExtraValue) {
        return !hasReadOnlyExtra || readOnlyExtraValue;
    }

    public static boolean isReadOnlyIntent(Intent intent) {
        if (intent == null) return true;
        return resolveReadOnlyFlag(
                intent.hasExtra(Intent.EXTRA_PROCESS_TEXT_READONLY),
                intent.getBooleanExtra(Intent.EXTRA_PROCESS_TEXT_READONLY, true)
        );
    }

    public static boolean canReplaceInPlace(boolean isReadOnly, String generatedResult) {
        return !isReadOnly && generatedResult != null && !generatedResult.trim().isEmpty();
    }

    public static String buildActionPrompt(QuickAction action, String selectedText, String customQuestion) {
        QuickAction safeAction = action != null ? action : QuickAction.POLISH;
        String safeSelected = normalizeSelectedText(selectedText);
        String safeQuestion = customQuestion != null ? customQuestion.trim() : "";

        StringBuilder sb = new StringBuilder();
        sb.append(safeAction.instruction);
        if (safeAction == QuickAction.ASK_FREE) {
            String q = safeQuestion.isEmpty()
                    ? "请帮我解释这段文字的重点，并告诉我接下来可以怎么处理。"
                    : safeQuestion;
            sb.append("\n\n我的问题：").append(q);
        }
        sb.append("\n\n选中的文本：\n").append(safeSelected);
        return sb.toString();
    }

    public static Intent buildReplaceResultIntent(String replacementText) {
        Intent out = new Intent();
        out.putExtra(Intent.EXTRA_PROCESS_TEXT, replacementText != null ? replacementText.trim() : "");
        return out;
    }

    public static String buildContinueInChatText(
            QuickAction action,
            String selectedText,
            String resultText,
            String customQuestion
    ) {
        String safeSelected = normalizeSelectedText(selectedText);
        String safeResult = resultText != null ? resultText.trim() : "";
        String safeQuestion = customQuestion != null ? customQuestion.trim() : "";
        String actionLabel = action != null ? action.label : "划词处理";

        StringBuilder sb = new StringBuilder();
        sb.append("刚用「").append(actionLabel).append("」处理了这段文字：\n")
                .append(safeSelected);
        if (!safeQuestion.isEmpty()) {
            sb.append("\n\n我的补充问题：").append(safeQuestion);
        }
        if (!safeResult.isEmpty()) {
            sb.append("\n\n初步结果：\n").append(safeResult)
                    .append("\n\n请基于以上内容继续帮我调整或深入处理。");
        } else {
            sb.append("\n\n请继续帮我处理这段内容。");
        }
        return sb.toString();
    }

    // ==================== Activity 生命周期与透明底部面板 ====================

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        configureTranslucentWindow();

        theme = ThemeManager.load(this);
        Intent incoming = getIntent();
        CharSequence rawText = incoming != null ? incoming.getCharSequenceExtra(Intent.EXTRA_PROCESS_TEXT) : null;
        selectedText = normalizeSelectedText(rawText);
        readOnly = isReadOnlyIntent(incoming);

        if (selectedText.isEmpty()) {
            Toast.makeText(getApplicationContext(), "未读取到选中的文字", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }

        setContentView(buildBottomSheetUi());
    }

    @Override
    protected void onDestroy() {
        requestSeq.incrementAndGet();
        super.onDestroy();
    }

    private void configureTranslucentWindow() {
        Window window = getWindow();
        if (window == null) return;
        window.setBackgroundDrawableResource(android.R.color.transparent);
        window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE);
    }

    private View buildBottomSheetUi() {
        int bgColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.WHITE);
        int textPrimary = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(theme.textSecondary, Color.DKGRAY);
        int textMuted = ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY);
        int accentText = ThemeManager.parseColorSafe(theme.accentTextHex(), Color.DKGRAY);
        int scrimColor = ThemeManager.parseColorSafe(theme.scrimHex(), 0x55000000);

        FrameLayout overlay = new FrameLayout(this);
        overlay.setBackgroundColor(scrimColor);
        overlay.setOnClickListener(v -> finish());

        LinearLayout sheet = new LinearLayout(this);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(buildTopRoundedSheetBg(bgColor, ThemeManager.parseColorSafe(theme.border, Color.LTGRAY)));
        sheet.setPadding(dp(18), dp(10), dp(18), dp(20));
        sheet.setClickable(true);
        FrameLayout.LayoutParams sheetLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                Gravity.BOTTOM
        );
        overlay.addView(sheet, sheetLp);

        // 顶部拖拽指示条
        View handle = new View(this);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setColor(ThemeManager.parseColorSafe(theme.borderStrong, Color.LTGRAY));
        handleBg.setCornerRadius(dp(99));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleLp = new LinearLayout.LayoutParams(dp(38), dp(4));
        handleLp.gravity = Gravity.CENTER_HORIZONTAL;
        handleLp.bottomMargin = dp(10);
        sheet.addView(handle, handleLp);

        // 标题行
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);

        TextView tvTitle = new TextView(this);
        tvTitle.setText("ShellMind 划词快处");
        tvTitle.setTextColor(textPrimary);
        tvTitle.setTextSize(16f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        header.addView(tvTitle);

        TextView tvModeBadge = new TextView(this);
        tvModeBadge.setText(readOnly ? "只读预览" : "可原地替换");
        tvModeBadge.setTextColor(readOnly ? textSub : accentText);
        tvModeBadge.setTextSize(11f);
        tvModeBadge.setPadding(dp(8), dp(3), dp(8), dp(3));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setColor(ThemeManager.parseColorSafe(readOnly ? theme.inputBg : theme.accentSoftHex(), Color.LTGRAY));
        badgeBg.setCornerRadius(dp(99));
        tvModeBadge.setBackground(badgeBg);
        LinearLayout.LayoutParams badgeLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        badgeLp.setMarginStart(dp(8));
        header.addView(tvModeBadge, badgeLp);

        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));

        ImageView btnClose = new ImageView(this);
        btnClose.setImageDrawable(MonoIcons.create(this, MonoIcons.Icon.CLOSE, 18, textSub));
        btnClose.setPadding(dp(8), dp(8), dp(8), dp(8));
        btnClose.setContentDescription("关闭面板");
        btnClose.setOnClickListener(v -> finish());
        header.addView(btnClose, new LinearLayout.LayoutParams(dp(34), dp(34)));
        sheet.addView(header);

        // 选中文本预览卡
        LinearLayout previewCard = new LinearLayout(this);
        previewCard.setOrientation(LinearLayout.VERTICAL);
        previewCard.setBackground(cardBg(surfaceColor, ThemeManager.parseColorSafe(theme.border, Color.LTGRAY), 12));
        previewCard.setPadding(dp(12), dp(10), dp(12), dp(10));
        LinearLayout.LayoutParams prevLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        prevLp.topMargin = dp(10);
        previewCard.setLayoutParams(prevLp);

        TextView tvPreviewMeta = new TextView(this);
        tvPreviewMeta.setText("已选中文本 · " + selectedText.length() + " 字");
        tvPreviewMeta.setTextColor(textMuted);
        tvPreviewMeta.setTextSize(11.2f);
        previewCard.addView(tvPreviewMeta);

        TextView tvPreviewBody = new TextView(this);
        tvPreviewBody.setText(buildPreviewText(selectedText, DEFAULT_PREVIEW_CHARS));
        tvPreviewBody.setTextColor(textPrimary);
        tvPreviewBody.setTextSize(13.2f);
        tvPreviewBody.setMaxLines(3);
        tvPreviewBody.setEllipsize(TextUtils.TruncateAt.END);
        tvPreviewBody.setLineSpacing(dp(2), 1.0f);
        tvPreviewBody.setPadding(0, dp(4), 0, 0);
        previewCard.addView(tvPreviewBody);
        sheet.addView(previewCard);

        // 6 颗极速按钮（2 行 × 3 列）
        QuickAction[] actions = QuickAction.values();
        for (int rowIdx = 0; rowIdx < 2; rowIdx++) {
            LinearLayout row = new LinearLayout(this);
            row.setOrientation(LinearLayout.HORIZONTAL);
            row.setBaselineAligned(false);
            LinearLayout.LayoutParams rowLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            rowLp.topMargin = dp(rowIdx == 0 ? 12 : 8);
            row.setLayoutParams(rowLp);

            for (int colIdx = 0; colIdx < 3; colIdx++) {
                int idx = rowIdx * 3 + colIdx;
                if (idx >= actions.length) break;
                final QuickAction qa = actions[idx];
                Button btn = makeQuickButton(qa.label, false);
                LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
                if (colIdx > 0) blp.setMarginStart(dp(8));
                btn.setLayoutParams(blp);
                btn.setOnClickListener(v -> onQuickActionClicked(qa));
                quickButtons[idx] = btn;
                row.addView(btn);
            }
            sheet.addView(row);
        }

        // 「随便问」输入框（默认折叠）
        customAskRow = new LinearLayout(this);
        customAskRow.setOrientation(LinearLayout.HORIZONTAL);
        customAskRow.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout.LayoutParams askRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        askRowLp.topMargin = dp(10);
        customAskRow.setLayoutParams(askRowLp);
        customAskRow.setVisibility(View.GONE);

        customAskInput = new EditText(this);
        customAskInput.setHint("输入你想问这段话什么…");
        customAskInput.setHintTextColor(textMuted);
        customAskInput.setTextColor(textPrimary);
        customAskInput.setTextSize(13.5f);
        customAskInput.setSingleLine(true);
        customAskInput.setPadding(dp(12), dp(9), dp(12), dp(9));
        customAskInput.setBackground(cardBg(
                ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY),
                ThemeManager.parseColorSafe(theme.border, Color.LTGRAY),
                12));
        LinearLayout.LayoutParams inpLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        inpLp.setMarginEnd(dp(8));
        customAskRow.addView(customAskInput, inpLp);

        Button btnAskSend = makeActionButton("提问", true);
        btnAskSend.setOnClickListener(v -> {
            latestCustomQuestion = customAskInput.getText() != null ? customAskInput.getText().toString().trim() : "";
            executeQuickAction(QuickAction.ASK_FREE, latestCustomQuestion);
        });
        customAskRow.addView(btnAskSend);
        sheet.addView(customAskRow);

        // 结果展示区（执行动作后显示）
        resultSection = new LinearLayout(this);
        resultSection.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams resSecLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resSecLp.topMargin = dp(12);
        resultSection.setLayoutParams(resSecLp);
        resultSection.setVisibility(View.GONE);

        statusLabel = new TextView(this);
        statusLabel.setTextColor(textSub);
        statusLabel.setTextSize(12f);
        statusLabel.setPadding(0, 0, 0, dp(6));
        resultSection.addView(statusLabel);

        ScrollView resultScroll = new ScrollView(this);
        resultScroll.setBackground(cardBg(surfaceColor, ThemeManager.parseColorSafe(theme.border, Color.LTGRAY), 12));
        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        resultScroll.setLayoutParams(scLp);

        resultTextView = new TextView(this);
        resultTextView.setTextColor(textPrimary);
        resultTextView.setTextSize(14f);
        resultTextView.setLineSpacing(dp(3), 1.0f);
        resultTextView.setTextIsSelectable(true);
        resultTextView.setMaxHeight(dp(210));
        resultTextView.setPadding(dp(12), dp(10), dp(12), dp(10));
        resultScroll.addView(resultTextView);
        resultSection.addView(resultScroll);

        // 结果操作行：一键原地替换（可编辑时显示） / 复制结果 / 转入完整对话
        resultActionsRow = new LinearLayout(this);
        resultActionsRow.setOrientation(LinearLayout.HORIZONTAL);
        resultActionsRow.setBaselineAligned(false);
        LinearLayout.LayoutParams actRowLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        actRowLp.topMargin = dp(10);
        resultActionsRow.setLayoutParams(actRowLp);

        replaceButton = makeActionButton("一键原地替换", true);
        replaceButton.setOnClickListener(v -> applyInPlaceReplacement());
        replaceButton.setVisibility(View.GONE);
        LinearLayout.LayoutParams repLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.15f);
        repLp.setMarginEnd(dp(8));
        resultActionsRow.addView(replaceButton, repLp);

        copyButton = makeActionButton("复制结果", false);
        copyButton.setOnClickListener(v -> copyResultToClipboard());
        LinearLayout.LayoutParams cpyLp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        cpyLp.setMarginEnd(dp(8));
        resultActionsRow.addView(copyButton, cpyLp);

        continueButton = makeActionButton("转入完整对话", false);
        continueButton.setOnClickListener(v -> openInFullConversation());
        resultActionsRow.addView(continueButton, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        resultSection.addView(resultActionsRow);
        sheet.addView(resultSection);

        return overlay;
    }

    private void onQuickActionClicked(QuickAction action) {
        activeAction = action;
        updateQuickButtonsHighlight(action);
        if (action.requiresCustomQuestion) {
            customAskRow.setVisibility(View.VISIBLE);
            customAskInput.requestFocus();
            String existing = customAskInput.getText() != null ? customAskInput.getText().toString().trim() : "";
            if (!existing.isEmpty()) {
                latestCustomQuestion = existing;
                executeQuickAction(action, existing);
            }
            return;
        }
        customAskRow.setVisibility(View.GONE);
        executeQuickAction(action, "");
    }

    private void updateQuickButtonsHighlight(QuickAction selected) {
        QuickAction[] actions = QuickAction.values();
        for (int i = 0; i < actions.length; i++) {
            Button btn = quickButtons[i];
            if (btn == null) continue;
            boolean active = actions[i] == selected;
            styleQuickButton(btn, active);
        }
    }

    private void executeQuickAction(final QuickAction action, final String customQuestion) {
        final int seq = requestSeq.incrementAndGet();
        latestResult = "";
        resultSection.setVisibility(View.VISIBLE);
        statusLabel.setText("正在「" + action.label + "」…");
        resultTextView.setText("请稍候，正在生成结果…");
        updateResultActionButtons(false);

        final Context app = getApplicationContext();
        final String prompt = buildActionPrompt(action, selectedText, customQuestion);

        AppExecutors.runIo(() -> {
            String output = "";
            String statusMsg = "";
            boolean ok = false;

            if (ExecutionGuard.isExplicitOfflineModeEnabled()) {
                if (action == QuickAction.SUMMARIZE) {
                    output = FastNluEngine.organizeTextOffline(selectedText);
                    statusMsg = "当前处于纯离线模式，已用本机离线整理提炼要点";
                    ok = output != null && !output.trim().isEmpty();
                } else {
                    output = "当前已开启纯离线模式，已阻止发往云端模型。你可以关闭离线模式后再试，或点「转入完整对话」继续。";
                    statusMsg = "已留在手机本地";
                }
            } else {
                ModelProfileManager.syncPrimaryFromPrefs(app);
                JSONObject primary = ModelProfileManager.getSlot(app, "primary");
                String baseUrl = primary.optString("baseUrl", "").trim();
                String preferredModel = primary.optString("model", ModelProfileManager.DEFAULT_GEMINI_MODEL).trim();
                String apiKey = ModelProfileManager.getApiKeyForSlot(app, "primary");

                if (apiKey == null || apiKey.trim().isEmpty() || baseUrl.isEmpty()) {
                    if (action == QuickAction.SUMMARIZE) {
                        output = FastNluEngine.organizeTextOffline(selectedText);
                        statusMsg = "尚未配置模型密钥，已用本机离线提炼要点";
                        ok = output != null && !output.trim().isEmpty();
                    } else {
                        output = "尚未配置手机模型密钥。请到「我的 → 手机独立模型与密钥」填入后即可秒出结果，或点「转入完整对话」使用已连电脑。";
                        statusMsg = "未配置模型密钥";
                    }
                } else {
                    ExecutionGuard.ExecutionContext turn = ExecutionGuard.beginTurn(false);
                    ExecutionGuard.bindThreadTurn(turn);
                    try {
                        JSONArray history = new JSONArray().put(new JSONObject()
                                .put("role", "user")
                                .put("parts", new JSONArray().put(new JSONObject().put("text", prompt))));
                        AiRouterClient.RouteResponse resp = AiRouterClient.generateSummaryWithoutTools(
                                app,
                                baseUrl,
                                apiKey,
                                preferredModel,
                                "process_text_quick",
                                "",
                                history,
                                false,
                                prompt
                        );
                        String reply = AiRouterClient.extractPlainTextReply(
                                resp != null ? resp.normalizedGeminiResponse : null);
                        if (reply != null && !reply.trim().isEmpty()) {
                            output = reply.trim();
                            ok = true;
                            statusMsg = "已完成「" + action.label + "」";
                        } else {
                            output = "模型本次没有返回有效文本，请重试或转入完整对话。";
                            statusMsg = "未收到有效结果";
                        }
                    } catch (ExecutionGuard.LocalOnlyBlockedException blocked) {
                        output = blocked.getMessage();
                        statusMsg = "已留在手机本地";
                    } catch (Throwable err) {
                        output = AiRouterClient.humanizeApiError(err);
                        statusMsg = "请求未完成";
                    } finally {
                        ExecutionGuard.unbindThreadTurn();
                        ExecutionGuard.clearTurnIfMatches(turn);
                    }
                }
            }

            final String finalOutput = output != null ? output : "";
            final String finalStatus = statusMsg;
            final boolean finalOk = ok;
            runOnUiThread(() -> {
                if (isFinishing() || isDestroyed() || seq != requestSeq.get()) return;
                statusLabel.setText(finalStatus);
                resultTextView.setText(finalOutput);
                latestResult = finalOk ? finalOutput : "";
                updateResultActionButtons(finalOk);
            });
        });
    }

    private void updateResultActionButtons(boolean hasValidResult) {
        boolean allowReplace = canReplaceInPlace(readOnly, latestResult);
        replaceButton.setVisibility(allowReplace ? View.VISIBLE : View.GONE);
        replaceButton.setEnabled(allowReplace);
        copyButton.setEnabled(hasValidResult);
        copyButton.setAlpha(hasValidResult ? 1.0f : 0.45f);
        continueButton.setEnabled(true);
    }

    private void applyInPlaceReplacement() {
        if (!canReplaceInPlace(readOnly, latestResult)) {
            Toast.makeText(getApplicationContext(), "当前来源为只读文本，已支持复制到剪贴板", Toast.LENGTH_SHORT).show();
            return;
        }
        setResult(Activity.RESULT_OK, buildReplaceResultIntent(latestResult));
        Toast.makeText(getApplicationContext(), "已替换到原输入框", Toast.LENGTH_SHORT).show();
        finish();
    }

    private void copyResultToClipboard() {
        if (latestResult == null || latestResult.trim().isEmpty()) return;
        ClipboardManager cm = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        if (cm != null) {
            cm.setPrimaryClip(ClipData.newPlainText("ShellMind 划词结果", latestResult));
            Toast.makeText(getApplicationContext(), "已复制结果", Toast.LENGTH_SHORT).show();
        }
    }

    private void openInFullConversation() {
        Intent intent = new Intent(this, MainActivity.class);
        intent.setAction(ACTION_CONTINUE_IN_CHAT);
        intent.putExtra("tab", "assistant");
        intent.putExtra(EXTRA_SOURCE_TEXT, selectedText);
        intent.putExtra(EXTRA_RESULT_TEXT, latestResult);
        intent.putExtra(EXTRA_ACTION_ID, activeAction != null ? activeAction.id : "");
        intent.putExtra(EXTRA_PREFILL_PROMPT,
                buildContinueInChatText(activeAction, selectedText, latestResult, latestCustomQuestion));
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        startActivity(intent);
        finish();
    }

    // ==================== 样式绘制辅助 ====================

    private Button makeQuickButton(String label, boolean active) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(12.8f);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinHeight(dp(40));
        b.setMinimumHeight(dp(40));
        b.setPadding(dp(8), dp(6), dp(8), dp(6));
        styleQuickButton(b, active);
        return b;
    }

    private void styleQuickButton(Button b, boolean active) {
        if (active) {
            b.setTypeface(null, Typeface.BOLD);
            b.setTextColor(ThemeManager.parseColorSafe(theme.primaryBtnFg, Color.WHITE));
            b.setBackground(cardBg(
                    ThemeManager.parseColorSafe(theme.primaryBtnBg, 0xFF1F6F5B),
                    ThemeManager.parseColorSafe(theme.primaryBtnBg, 0xFF1F6F5B),
                    12));
        } else {
            b.setTypeface(null, Typeface.NORMAL);
            b.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            b.setBackground(cardBg(
                    ThemeManager.parseColorSafe(theme.surface, Color.WHITE),
                    ThemeManager.parseColorSafe(theme.border, Color.LTGRAY),
                    12));
        }
    }

    private Button makeActionButton(String label, boolean primary) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(13f);
        b.setTypeface(null, primary ? Typeface.BOLD : Typeface.NORMAL);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setMinHeight(dp(40));
        b.setMinimumHeight(dp(40));
        b.setPadding(dp(10), dp(6), dp(10), dp(6));
        b.setTextColor(ThemeManager.parseColorSafe(primary ? theme.primaryBtnFg : theme.textPrimary, Color.BLACK));
        b.setBackground(cardBg(
                ThemeManager.parseColorSafe(primary ? theme.primaryBtnBg : theme.surface, Color.WHITE),
                ThemeManager.parseColorSafe(primary ? theme.primaryBtnBg : theme.border, Color.LTGRAY),
                12));
        return b;
    }

    private GradientDrawable cardBg(int fillColor, int strokeColor, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setStroke(Math.max(1, dp(1)), strokeColor);
        d.setCornerRadius(dp(radiusDp));
        return d;
    }

    private GradientDrawable buildTopRoundedSheetBg(int fillColor, int strokeColor) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(fillColor);
        d.setStroke(Math.max(1, dp(1)), strokeColor);
        float r = dp(20);
        d.setCornerRadii(new float[]{r, r, r, r, 0f, 0f, 0f, 0f});
        return d;
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
