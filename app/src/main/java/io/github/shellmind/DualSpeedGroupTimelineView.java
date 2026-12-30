package io.github.shellmind;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.view.Window;
import android.view.WindowManager;
import android.widget.ImageView;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.Toast;
import java.io.File;
import java.io.IOException;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.List;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import org.json.JSONArray;
import org.json.JSONObject;

import static io.github.shellmind.HarnessV2Contracts.*;
import static io.github.shellmind.UnifiedHarnessShellController.Ui.*;

/**
 * Harness v2 双速度群聊时间线视图与纯投影器（框架 F4）：
 * - 同一份原始 DualSpeedMessage 记录按需展开，不拆两套历史；
 * - 默认模式：主时间线消息直接渲染，连续同 threadId 的 THREAD 消息原地聚合成可展开摘要条；
 * - 原地展开：在原时间位置展开讨论串头、串内全部消息与行内插话入口；
 * - 全展开模式：按原始时间顺序平铺全部消息；
 * - 配套渲染：CatchupBrief 3 句离屏速览卡、InlineApprovalRequest 行内审批卡、
 *   ContextualActionCard 回复下方按需操作卡，以及版本锁死引用提示条。
 */
public final class DualSpeedGroupTimelineView extends LinearLayout {

    public static final String APPROVAL_ALLOW_ONCE_LABEL = "允许本次";
    public static final String APPROVAL_DENY_LABEL = "拒绝";

    private static final Pattern VERSION_DIGITS_PATTERN = Pattern.compile("[vV]?(\\d+)");
    private static final Pattern HUMAN_SHORT_VERSION_PATTERN = Pattern.compile("^[vV]?(\\d{1,3})$");
    private static final Pattern HEX_PREFIX_PATTERN = Pattern.compile("^\\s*#[0-9A-Fa-f]{6}\\s*[·•\\-|]\\s*");
    private static final Pattern PARTICIPANT_ID_TAIL_PATTERN = Pattern.compile(
            "(?i)(?:\\s*[·•|]\\s*|\\s+-\\s+|\\s*[（(]\\s*)(?:"
                    + "[0-9a-f]{4,16}(?:…|\\.{2,3}|~)[0-9a-f]{3,12}"
                    + "|[a-z0-9][a-z0-9._-]{1,24}(?:…|\\.{2,3}|~)[a-z0-9._-]{1,16}"
                    + "|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
                    + "|[0-9a-f]{16,64}"
                    + "|(?=[0-9a-f]*\\d)(?=[0-9a-f]*[a-f])[0-9a-f]{6,15}"
                    + "|#[0-9a-f]{4,8}"
                    + "|(?:session|sess|room|group|conv|req|msg|delivery|strm|ws|participant|agent|host|pilot|preview|build)[-_:/][a-z0-9._:…-]{2,}"
                    + "|(?:dsh|codex|antigravity|ag|claude|gemini|thread|turn|peer|worker)[-_:/](?:[a-z0-9._:-]*\\d[a-z0-9._:…-]*|[a-z0-9._:-]*(?:…|\\.{2,3})[a-z0-9._:-]+)"
                    + "|(?:SD|T)-\\d{2,}[a-z0-9-]*"
                    + ")\\s*[）)]?$"
    );
    private static final Pattern SYSTEM_CODE_WHOLE_PATTERN = Pattern.compile(
            "(?i)^(?:"
                    + "#[0-9a-f]{4,8}"
                    + "|[0-9a-f]{4,16}(?:…|\\.{2,3}|~)[0-9a-f]{3,12}"
                    + "|[a-z0-9][a-z0-9._-]{1,24}(?:…|\\.{2,3}|~)[a-z0-9._-]{1,16}"
                    + "|[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}"
                    + "|[0-9a-f]{16,64}"
                    + "|(?=[0-9a-f]*\\d)(?=[0-9a-f]*[a-f])[0-9a-f]{8,15}"
                    + "|(?:group|room|session|sess|conv|req|msg|delivery|pilot|preview|ver|build|ticket|task|strm|participant|host|agent)[-_:/][a-z0-9._:…-]{2,}"
                    + "|(?:dsh|codex|antigravity|ag|claude|gemini|thread|turn|peer|worker)[-_:/](?:[a-z0-9._:-]*\\d[a-z0-9._:…-]*|[a-z0-9._:-]*(?:…|\\.{2,3})[a-z0-9._:-]+)"
                    + "|ws:[a-z0-9._:/-]{2,}"
                    + "|(?:SD|T)-\\d{2,}[a-z0-9-]*"
                    + ")$"
    );
    private static final Pattern PROCESS_LOG_PREFIX_PATTERN =
            Pattern.compile("^\\s*(?:\\[系统]|【系统】|\\[自动]|【自动】|\\[流转]|【流转】|\\[状态]|【状态】|系统[:：]\\s*)\\s*");
    private static final Pattern PROCESS_LOG_ZH_PATTERN = Pattern.compile(
            "^(?:(?:[^\\s,，。！？?!:：]{1,16}\\s+)?(?:(?:已|自动)?(?:认领|领取|接手|交还|归还|释放|移交|接管|签收|分派|分配)(?:了)?(?:任务|工单|会话|控制权|锁|本轮|讨论)?"
                    + "(?:\\s*[（(]?[#A-Za-z0-9_.:/-]{1,40}[）)]?)?"
                    + "|(?:自动已读|已自动已读|已读回执|已自动签收|已签收|已送达|已投递|已同步上下文|已同步进度|已加入群聊|已离开群聊|等待唤醒|已唤醒会话|心跳正常|队列排队中)"
                    + "(?:\\s*[（(]?[#A-Za-z0-9_.:/-]{1,40}[）)]?)?))$"
    );
    private static final Pattern PROCESS_LOG_EN_PATTERN = Pattern.compile(
            "(?i)^(?:auto[_-]?read|read[_-]?receipt|ack|acked|claimed|claim|released|release|handoff|heartbeat|queued|delivered|synced|joined|left)"
                    + "(?:\\s+[（(]?[#a-z0-9_.:/-]{1,40}[）)]?)?$"
    );
    private static final Pattern SUBSTANTIVE_HUMAN_SIGNAL_PATTERN = Pattern.compile(
            "(?:结论|决定|拍板|建议|方案|反对|分歧|风险|报错|异常|修复|已完成|通过|失败|请看|请问|需要|确认|修改|截图|附件|对比)"
    );
    private static final Pattern STACK_OR_DIFF_LINE_PATTERN = Pattern.compile(
            "^\\s*(?:at\\s+[A-Za-z0-9_.$]+\\(|File\\s+\"|Caused by:|Traceback|@@\\s+[-+]?\\d+|[-+]{3}\\s+|\\d+\\s*[|:]\\s+)"
    );
    private static final Pattern DISPLAY_DOLLAR_MATH_PATTERN = Pattern.compile("(?s)\\$\\$(.+?)\\$\\$");
    private static final Pattern DISPLAY_BRACKET_MATH_PATTERN = Pattern.compile("(?s)\\\\\\[(.+?)\\\\\\]");
    private static final Pattern NESTED_QUOTE_PREFIX_LINE = Pattern.compile(
            "^\\s*(?:>+\\s*.*|(?:正在)?回复\\s*(?:第\\s*\\d+\\s*版|版本\\s*\\S+|指定消息)\\s*(?:[·•:：].*)?|【?引用[^】\\r\\n]{0,30}】?\\s*[：:].*|引用了较早消息.*)$"
    );

    static final int BODY_COLLAPSE_CHAR_THRESHOLD = 420;
    static final int BODY_COLLAPSE_LINE_THRESHOLD = 9;
    static final int BODY_COLLAPSE_TECH_CHAR_THRESHOLD = 240;
    static final int BODY_PREVIEW_MAX_LINES = 5;
    static final int BODY_PREVIEW_MAX_CHARS = 260;
    public static final String ANONYMOUS_JUMP_BLOCKED_HINT = "当前为匿名讨论，揭盲后可查看原会话";

    /** 时间线渲染块类型。 */
    public enum BlockKind {
        MAIN_MESSAGE,
        COLLAPSED_THREAD,
        EXPANDED_THREAD_HEADER,
        EXPANDED_THREAD_MESSAGE,
        EXPANDED_THREAD_INTERJECT,
        COLLAPSED_PROCESS_LOG
    }

    /** 单个不可变渲染投影块。 */
    public static final class RenderBlock {
        public final BlockKind kind;
        public final String threadId;
        public final HarnessV2Contracts.DualSpeedMessage message;
        public final HarnessV2Contracts.ThreadSummaryLine threadSummary;
        public final List<HarnessV2Contracts.DualSpeedMessage> threadMessages;
        public final String interjectRefMessageId;
        public final String interjectRefVersionId;

        private RenderBlock(
                BlockKind kind,
                String threadId,
                HarnessV2Contracts.DualSpeedMessage message,
                HarnessV2Contracts.ThreadSummaryLine threadSummary,
                List<HarnessV2Contracts.DualSpeedMessage> threadMessages,
                String interjectRefMessageId,
                String interjectRefVersionId
        ) {
            this.kind = kind;
            this.threadId = safe(threadId);
            this.message = message;
            this.threadSummary = threadSummary;
            this.threadMessages = threadMessages == null || threadMessages.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(threadMessages));
            this.interjectRefMessageId = safe(interjectRefMessageId);
            this.interjectRefVersionId = safe(interjectRefVersionId);
        }

        public static RenderBlock mainMessage(HarnessV2Contracts.DualSpeedMessage msg) {
            return new RenderBlock(BlockKind.MAIN_MESSAGE, msg.threadId, msg, null, null, "", "");
        }

        public static RenderBlock collapsedThread(
                String threadId,
                HarnessV2Contracts.ThreadSummaryLine summary,
                List<HarnessV2Contracts.DualSpeedMessage> run
        ) {
            return new RenderBlock(BlockKind.COLLAPSED_THREAD, threadId, null, summary, run, "", "");
        }

        public static RenderBlock expandedThreadHeader(
                String threadId,
                HarnessV2Contracts.ThreadSummaryLine summary,
                List<HarnessV2Contracts.DualSpeedMessage> run
        ) {
            return new RenderBlock(BlockKind.EXPANDED_THREAD_HEADER, threadId, null, summary, run, "", "");
        }

        public static RenderBlock expandedThreadMessage(
                String threadId,
                HarnessV2Contracts.DualSpeedMessage msg
        ) {
            return new RenderBlock(BlockKind.EXPANDED_THREAD_MESSAGE, threadId, msg, null, null, "", "");
        }

        public static RenderBlock expandedThreadInterject(
                String threadId,
                String refMessageId,
                String refVersionId
        ) {
            return new RenderBlock(
                    BlockKind.EXPANDED_THREAD_INTERJECT,
                    threadId,
                    null,
                    null,
                    null,
                    refMessageId,
                    refVersionId
            );
        }

        public static RenderBlock collapsedProcessLog(
                String groupKey,
                HarnessV2Contracts.ThreadSummaryLine summary,
                List<HarnessV2Contracts.DualSpeedMessage> run
        ) {
            return new RenderBlock(
                    BlockKind.COLLAPSED_PROCESS_LOG,
                    groupKey,
                    null,
                    summary,
                    run,
                    "",
                    ""
            );
        }
    }

    /** 长技术报文或带 detail 技术细节消息的首屏展示折算计划（绝不篡改正文内容）。 */
    public static final class BodyCollapsePlan {
        public final boolean shouldCollapse;
        public final String previewText;
        public final String fullText;
        public final String detailText;
        public final String expandLabel;

        BodyCollapsePlan(boolean shouldCollapse, String previewText, String fullText,
                         String detailText, String expandLabel) {
            this.shouldCollapse = shouldCollapse;
            this.previewText = previewText == null ? "" : previewText;
            this.fullText = fullText == null ? "" : fullText;
            this.detailText = detailText == null ? "" : detailText;
            this.expandLabel = expandLabel == null ? "" : expandLabel;
        }
    }

    /** 判断字符串是否为系统生成的编码/哈希/工单号/长版本串（仅用于元数据标签清洗，严禁作用于消息正文）。 */
    public static boolean isSystemGeneratedCode(String raw) {
        String s = safe(raw);
        if (s.isEmpty()) return false;
        return SYSTEM_CODE_WHOLE_PATTERN.matcher(s).matches();
    }

    /** 仅将纯短数字版本号（如 v2 / v3 / 2）转为自然中文“第 2 版”，系统长版本串返回空串不裸露。 */
    public static String formatHumanShortVersion(String rawVersionId) {
        String ver = safe(rawVersionId);
        if (ver.isEmpty()) return "";
        Matcher m = HUMAN_SHORT_VERSION_PATTERN.matcher(ver);
        if (m.matches()) {
            return "第 " + m.group(1) + " 版";
        }
        return "";
    }

    /** 清洗成员展示名中残留的系统短 UUID / 十六进制尾巴 / 电脑指纹前缀（绝不触碰消息正文）。 */
    public static String cleanHumanParticipantName(String rawName) {
        String s = safe(rawName);
        if (s.isEmpty()) return "";
        s = HEX_PREFIX_PATTERN.matcher(s).replaceFirst("").trim();
        for (int i = 0; i < 4; i++) {
            String next = PARTICIPANT_ID_TAIL_PATTERN.matcher(s).replaceFirst("").trim();
            if (next.equals(s)) break;
            s = next;
        }
        if (s.isEmpty() || isSystemGeneratedCode(s)) {
            return "";
        }
        return s;
    }

    /** 计算对外展示作者名：匿名未揭盲时强制返回干净化名，严禁暴露真实模型或宿主名。 */
    public static String resolveDisplaySenderName(DualSpeedMessage m) {
        if (m == null) return "群成员";
        boolean own = "user".equals(m.role) || "human".equals(m.role);
        if (m.isAnonymousProtected()) {
            String alias = cleanHumanParticipantName(m.anonymousAlias);
            if (alias.isEmpty() && !m.anonymousAlias.isEmpty() && !isSystemGeneratedCode(m.anonymousAlias)) {
                alias = m.anonymousAlias.trim();
            }
            if (alias.isEmpty()) {
                return own ? "匿名成员（我）" : "匿名成员";
            }
            return own ? (alias + "（我）") : alias;
        }
        String cleanedActor = cleanHumanParticipantName(m.actor);
        return !cleanedActor.isEmpty() ? cleanedActor
                : (own ? "我" : (!m.actor.isEmpty() && !isSystemGeneratedCode(m.actor) ? m.actor : "群成员"));
    }

    /** 是否允许点击发送者直跳真实原会话：匿名未揭盲态强制禁止，揭盲后自动恢复。 */
    public static boolean canJumpToOriginalSession(DualSpeedMessage m) {
        if (m == null) return false;
        boolean own = "user".equals(m.role) || "human".equals(m.role);
        if (own) return false;
        if (m.isAnonymousProtected()) return false;
        return !m.sessionId.isEmpty();
    }

    /** 将系统原始英文状态词转为平实中文，已有可读中文原样保留，纯机器编号则隐藏。 */
    public static String humanizeStatusText(String rawStatus) {
        String s = safe(rawStatus);
        if (s.isEmpty() || isSystemGeneratedCode(s)) return "";
        String low = s.toLowerCase(Locale.ROOT);
        switch (low) {
            case "delivered":
            case "sent":
                return "已送达";
            case "read":
            case "read_confirmed":
            case "acked":
            case "ack":
                return "已读";
            case "queued":
                return "排队中";
            case "pending":
            case "waiting":
                return "等待确认";
            case "working":
            case "running":
            case "busy":
            case "in_progress":
                return "处理中";
            case "replied":
            case "completed":
            case "done":
                return "已回复";
            case "failed":
            case "error":
                return "发送失败";
            case "timeout":
                return "响应超时";
            case "offline":
                return "离线";
            case "idle":
                return "空闲";
            case "claimed":
                return "已认领";
            case "released":
                return "已交还";
            case "handoff":
                return "已交接";
            case "skipped":
            case "muted":
                return "已静音跳过";
            default:
                return s;
        }
    }

    /**
     * 识别群聊正面应降噪收拢的纯机器过程日志（如纯“认领/交还/自动已读”系统小条）。
     * 人类消息、带附件消息、待确认决策、多行内容以及含结论/方案/分歧/报错的人话汇报绝不会被折叠。
     */
    public static boolean isMachineProcessLog(HarnessV2Contracts.DualSpeedMessage msg) {
        if (msg == null) return false;
        if ("user".equals(msg.role) || "human".equals(msg.role)) return false;
        if (!msg.attachments.isEmpty()) return false;
        if (msg.liveState == HarnessV2Contracts.LiveState.WAITING) return false;
        if (!msg.refMessageId.isEmpty() || !formatHumanShortVersion(msg.refVersionId).isEmpty()) return false;
        String raw = msg.text == null ? "" : msg.text.trim();
        if (raw.isEmpty()) {
            return "system".equalsIgnoreCase(msg.role);
        }
        if (raw.length() > 90 || raw.indexOf('\n') >= 0 || raw.indexOf('\r') >= 0) {
            return false;
        }
        if (SUBSTANTIVE_HUMAN_SIGNAL_PATTERN.matcher(raw).find()) {
            return false;
        }
        String normalized = PROCESS_LOG_PREFIX_PATTERN.matcher(raw).replaceFirst("").trim();
        normalized = normalized.replaceAll("[。.!！~～]+$", "").trim();
        if (normalized.isEmpty()) return true;
        if (PROCESS_LOG_ZH_PATTERN.matcher(normalized).matches()) return true;
        if (PROCESS_LOG_EN_PATTERN.matcher(normalized).matches()) return true;
        return "system".equalsIgnoreCase(msg.role)
                && normalized.length() <= 48
                && !normalized.contains("?")
                && !normalized.contains("？");
    }

    /** 将折叠后的纯机器过程日志格式化为极轻单行提示（隐藏工单号与系统编号）。 */
    public static String formatProcessLogSummary(List<HarnessV2Contracts.DualSpeedMessage> logs) {
        if (logs == null || logs.isEmpty()) return "协作流转提示";
        if (logs.size() == 1) {
            HarnessV2Contracts.DualSpeedMessage only = logs.get(0);
            String actor = cleanHumanParticipantName(only != null ? only.actor : "");
            String action = summarizeSingleProcessLogAction(only != null ? only.text : "");
            if (!actor.isEmpty() && !action.isEmpty()) {
                return actor + " " + action;
            }
            if (!action.isEmpty()) return action;
            return "1 条系统流转提示";
        }
        Set<String> actors = new LinkedHashSet<>();
        for (HarnessV2Contracts.DualSpeedMessage m : logs) {
            if (m == null) continue;
            String a = cleanHumanParticipantName(m.actor);
            if (!a.isEmpty()) actors.add(a);
        }
        String whoPrefix = actors.isEmpty() ? "" : (String.join("、", actors) + " · ");
        return whoPrefix + logs.size() + " 条协作流转提示";
    }

    private static String summarizeSingleProcessLogAction(String rawText) {
        String s = safe(rawText);
        s = PROCESS_LOG_PREFIX_PATTERN.matcher(s).replaceFirst("").trim();
        s = s.replaceAll("[。.!！~～]+$", "").trim();
        String low = s.toLowerCase(Locale.ROOT);
        if (s.contains("自动已读") || low.startsWith("auto_read") || low.startsWith("auto-read") || low.startsWith("read_receipt")) {
            return "自动已读";
        }
        if (s.contains("认领") || s.contains("领取") || s.contains("接手") || low.startsWith("claim")) {
            return "已认领任务";
        }
        if (s.contains("交还") || s.contains("归还") || s.contains("释放") || low.startsWith("release")) {
            return "已交还任务";
        }
        if (s.contains("移交") || s.contains("交接") || low.startsWith("handoff")) {
            return "已交接任务";
        }
        if (s.contains("签收") || low.startsWith("ack")) {
            return "已签收";
        }
        if (s.contains("送达") || s.contains("投递") || low.startsWith("deliver")) {
            return "已送达";
        }
        if (s.contains("同步") || low.startsWith("sync")) {
            return "已同步进度";
        }
        if (s.contains("加入")) return "已加入群聊";
        if (s.contains("离开")) return "已离开群聊";
        if (s.contains("心跳") || low.startsWith("heartbeat")) return "心跳正常";
        if (s.contains("排队") || low.startsWith("queued")) return "排队等待中";
        return "状态更新";
    }

    /**
     * 为超长技术报文或含 detail 字段的消息生成首屏核心摘要与展开计划。
     * 严禁修改、替换或清洗正文中的样品编号、代码、报错堆栈和版本号：展开后 100% 原样呈现。
     */
    public static BodyCollapsePlan planBodyDisplay(String rawText, String rawDetail) {
        String text = rawText == null ? "" : rawText;
        String detail = rawDetail == null ? "" : rawDetail.trim();
        String[] lines = text.isEmpty() ? new String[0] : text.split("\\r?\\n", -1);
        int lineCount = lines.length;
        int charCount = text.codePointCount(0, text.length());
        boolean hasCodeFence = text.contains("```");
        int stackOrDiffLines = 0;
        for (String ln : lines) {
            if (STACK_OR_DIFF_LINE_PATTERN.matcher(ln).find()) stackOrDiffLines++;
        }
        boolean isLongTechBody = charCount > BODY_COLLAPSE_CHAR_THRESHOLD
                || lineCount > BODY_COLLAPSE_LINE_THRESHOLD
                || ((hasCodeFence || stackOrDiffLines >= 4) && charCount > BODY_COLLAPSE_TECH_CHAR_THRESHOLD);

        if (!isLongTechBody) {
            if (!detail.isEmpty()) {
                return new BodyCollapsePlan(true, text, text, detail, "查看技术细节");
            }
            return new BodyCollapsePlan(false, text, text, "", "");
        }

        StringBuilder preview = new StringBuilder();
        int keptLines = 0;
        int keptChars = 0;
        for (int i = 0; i < lines.length && keptLines < BODY_PREVIEW_MAX_LINES; i++) {
            String ln = lines[i];
            if (keptLines == 0 && ln.trim().isEmpty()) continue;
            if (keptLines > 0 && ln.trim().startsWith("```")) break;
            if (preview.length() > 0) preview.append('\n');
            int linePoints = ln.codePointCount(0, ln.length());
            int remaining = BODY_PREVIEW_MAX_CHARS - keptChars;
            if (remaining <= 0) break;
            if (linePoints > remaining) {
                int cutOffset = ln.offsetByCodePoints(0, Math.max(1, remaining - 1));
                preview.append(ln, 0, cutOffset).append("…");
                keptChars = BODY_PREVIEW_MAX_CHARS;
                keptLines++;
                break;
            }
            preview.append(ln);
            keptChars += linePoints;
            keptLines++;
        }
        String previewStr = preview.toString().trim();
        if (previewStr.isEmpty()) {
            previewStr = clipPreservingOriginal(text, BODY_PREVIEW_MAX_CHARS);
        } else if (!previewStr.endsWith("…") && previewStr.length() < text.trim().length()) {
            previewStr = previewStr + "\n…";
        }
        String labelText = detail.isEmpty() ? "展开完整内容" : "展开完整内容与技术细节";
        return new BodyCollapsePlan(true, previewStr, text, detail, labelText);
    }

    private static String clipPreservingOriginal(String raw, int maxCodePoints) {
        if (raw == null || raw.isEmpty()) return "";
        if (raw.codePointCount(0, raw.length()) <= maxCodePoints) return raw;
        return raw.substring(0, raw.offsetByCodePoints(0, Math.max(1, maxCodePoints - 1))) + "…";
    }

    /**
     * 规范化三句速览中的 Markdown/LaTeX 源码（纯 JVM 可单测）：
     * 把摘要压缩导致行内混写的块级公式 `$$...$$` / `\[...\]` 拆为独立公式行，
     * 确保 MarkdownRenderer + LatexMathRenderer 完整渲染而非裸吐源码。
     */
    public static String normalizeCatchupMarkdownForRender(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return "";
        String normalized = rawText.replace("\r\n", "\n").trim();
        Matcher dm = DISPLAY_DOLLAR_MATH_PATTERN.matcher(normalized);
        StringBuffer sb = new StringBuffer();
        while (dm.find()) {
            String inner = dm.group(1) != null ? dm.group(1).trim() : "";
            String replacement = inner.isEmpty() ? "" : ("\n$$\n" + inner + "\n$$\n");
            dm.appendReplacement(sb, Matcher.quoteReplacement(replacement));
        }
        dm.appendTail(sb);
        String step1 = sb.toString();

        Matcher bm = DISPLAY_BRACKET_MATH_PATTERN.matcher(step1);
        StringBuffer sb2 = new StringBuffer();
        while (bm.find()) {
            String inner = bm.group(1) != null ? bm.group(1).trim() : "";
            String replacement = inner.isEmpty() ? "" : ("\n$$\n" + inner + "\n$$\n");
            bm.appendReplacement(sb2, Matcher.quoteReplacement(replacement));
        }
        bm.appendTail(sb2);
        return sb2.toString().replaceAll("\\n{3,}", "\n\n").trim();
    }

    /**
     * 清洁渲染三句速览及引用预览的纯文本公式排版（纯 JVM 可单测）：
     * 彻底消灭原始 `$$N = \frac{...}$$` / `\[...\]` / `$...$` LaTeX 源码直接外露的问题。
     */
    public static String sanitizeCatchupSummaryText(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return "";
        String s = rawText.replace("\r\n", "\n").trim();

        // 先将行内或跨行混写的 $$...$$ 块级公式经 LatexMathRenderer 转为可读公式文本
        Matcher dm = DISPLAY_DOLLAR_MATH_PATTERN.matcher(s);
        StringBuffer sb1 = new StringBuffer();
        while (dm.find()) {
            String inner = dm.group(1) != null ? dm.group(1).trim() : "";
            String readable = inner.isEmpty() ? "" : LatexMathRenderer.toReadablePlainText(inner);
            dm.appendReplacement(sb1, Matcher.quoteReplacement(" " + readable + " "));
        }
        dm.appendTail(sb1);

        // 再处理 \[...\] 块级公式
        Matcher bm = DISPLAY_BRACKET_MATH_PATTERN.matcher(sb1.toString());
        StringBuffer sb2 = new StringBuffer();
        while (bm.find()) {
            String inner = bm.group(1) != null ? bm.group(1).trim() : "";
            String readable = inner.isEmpty() ? "" : LatexMathRenderer.toReadablePlainText(inner);
            bm.appendReplacement(sb2, Matcher.quoteReplacement(" " + readable + " "));
        }
        bm.appendTail(sb2);

        String plain = MarkdownRenderer.toPlainSummary(sb2.toString());
        if (plain.isEmpty()) {
            plain = sb2.toString().replace('\n', ' ').replaceAll("\\s{2,}", " ").trim();
        }
        return plain;
    }

    /**
     * 精简单层引用预览提取器（纯 JVM 可单测）：
     * 自动剥离被引用消息前部嵌套的多层引用行（防止 4 层引用条套娃堆叠），
     * 只保留被引用消息本人的第一层干净正文，并净化其中可能出现的 Markdown/LaTeX 源码。
     */
    public static String extractSingleLayerQuotePreview(String rawQuotedText, int maxChars) {
        if (rawQuotedText == null || rawQuotedText.trim().isEmpty()) return "";
        String normalized = rawQuotedText.replace("\r\n", "\n").trim();
        String[] lines = normalized.split("\n");
        StringBuilder firstBody = new StringBuilder();
        for (String line : lines) {
            String t = line == null ? "" : line.trim();
            if (t.isEmpty()) continue;
            if (NESTED_QUOTE_PREFIX_LINE.matcher(t).matches()) continue;
            if (firstBody.length() > 0) firstBody.append(' ');
            firstBody.append(t);
            if (firstBody.length() >= Math.max(24, maxChars * 2)) break;
        }
        String candidate = firstBody.length() > 0 ? firstBody.toString() : normalized;
        String clean = sanitizeCatchupSummaryText(candidate);
        if (clean.isEmpty()) {
            clean = safe(candidate).replaceFirst("^\\*\\*([^*\\r\\n]+)\\*\\*", "$1");
        }
        return clipText(clean, Math.max(12, maxChars));
    }

    /** 版本锁死引用条模型（显示“正在回复第 X 版”并附带取消动作）。 */
    public static final class VersionLockedReplyBanner {
        public final String refMessageId;
        public final String refVersionId;
        public final String bannerText;
        public final String previewSnippet;

        public VersionLockedReplyBanner(
                String refMessageId,
                String refVersionId,
                String previewSnippet
        ) {
            this.refMessageId = safe(refMessageId);
            this.refVersionId = safe(refVersionId);
            this.bannerText = formatReplyVersionLabel(this.refVersionId, this.refMessageId);
            this.previewSnippet = extractSingleLayerQuotePreview(previewSnippet, 40);
        }

        public boolean isActive() {
            return !bannerText.isEmpty();
        }

        /** 面向人类界面的回复横幅文案：纯数字版号显示「正在回复第 X 版」，系统长版本串自动隐去。 */
        public String humanBannerText() {
            String shortVer = formatHumanShortVersion(refVersionId);
            if (!shortVer.isEmpty()) {
                return "正在回复" + shortVer;
            }
            if (!refMessageId.isEmpty()) {
                return "正在回复指定消息";
            }
            return "";
        }

        public static String formatReplyVersionLabel(String refVersionId, String refMessageId) {
            String ver = safe(refVersionId);
            if (!ver.isEmpty()) {
                Matcher m = VERSION_DIGITS_PATTERN.matcher(ver);
                if (m.matches()) {
                    return "正在回复第 " + m.group(1) + " 版";
                }
                return "正在回复版本 " + ver;
            }
            if (!safe(refMessageId).isEmpty()) {
                return "正在回复指定消息";
            }
            return "";
        }
    }

    /** 双速度时间线交互回调契约。 */
    public interface TimelineCallbacks {
        void onToggleThread(String threadId, boolean expand);

        default void onMemberSelected(DualSpeedMessage message) {}

        default void onAnonymousSenderClicked(DualSpeedMessage message) {}

        default void onOriginalRequested(String id, String versionId) {
            onCatchupBulletSelected(new CatchupBullet("update", "", id, versionId, ""));
        }

        void onInterjectThread(String threadId, String refMessageId, String refVersionId);

        void onCatchupBulletSelected(HarnessV2Contracts.CatchupBullet bullet);

        void onInlineApprovalDecided(
                HarnessV2Contracts.InlineApprovalRequest request,
                HarnessV2Contracts.ApprovalDecision decision
        );

        void onContextualActionPrimary(HarnessV2Contracts.ContextualActionCard card);

        void onContextualActionSecondary(HarnessV2Contracts.ContextualActionCard card);

        void onCancelVersionLockedReply();

        void onAttachmentPreviewRequested(
                HarnessV2Contracts.DualSpeedMessage message,
                RemoteCodexChat.Attachment attachment
        );
    }

    public DualSpeedGroupTimelineView(Context context) {
        super(context);
        setOrientation(VERTICAL);
    }

    public DualSpeedGroupTimelineView(Context context, AttributeSet attrs) {
        super(context, attrs);
        setOrientation(VERTICAL);
    }

    /**
     * 纯静态可单测双速度投影器：
     * - expandAll == true：按原始时间顺序平铺全部消息为 MAIN_MESSAGE；
     * - 默认模式：主时间线消息直接成 MAIN_MESSAGE 块；
     *   连续且相同 threadId、visibility == THREAD 的消息聚合成 COLLAPSED_THREAD
     *   （若 threadId 位于 expandedThreadIds 中，则原地展开出 EXPANDED_THREAD_HEADER +
     *   串内全部 EXPANDED_THREAD_MESSAGE + EXPANDED_THREAD_INTERJECT 行内插话入口）。
     */
    public static List<RenderBlock> buildRenderBlocks(
            List<HarnessV2Contracts.DualSpeedMessage> rawMessages,
            Set<String> expandedThreadIds,
            boolean expandAll
    ) {
        if (rawMessages == null || rawMessages.isEmpty()) {
            return Collections.emptyList();
        }
        List<RenderBlock> blocks = new ArrayList<>();
        if (expandAll) {
            for (HarnessV2Contracts.DualSpeedMessage msg : rawMessages) {
                if (msg != null) {
                    blocks.add(RenderBlock.mainMessage(msg));
                }
            }
            return Collections.unmodifiableList(blocks);
        }

        Set<String> expanded = expandedThreadIds == null ? Collections.emptySet() : expandedThreadIds;
        int n = rawMessages.size();
        int i = 0;
        while (i < n) {
            HarnessV2Contracts.DualSpeedMessage current = rawMessages.get(i);
            if (current == null) {
                i++;
                continue;
            }
            boolean isThreadMsg = collapsible(current);
            if (!isThreadMsg) {
                if (isMachineProcessLog(current)) {
                    List<HarnessV2Contracts.DualSpeedMessage> logRun = new ArrayList<>();
                    int k = i;
                    while (k < n) {
                        HarnessV2Contracts.DualSpeedMessage nextLog = rawMessages.get(k);
                        if (nextLog == null) {
                            k++;
                            continue;
                        }
                        if (collapsible(nextLog) || !isMachineProcessLog(nextLog)
                                || !current.roomId.equals(nextLog.roomId)
                                || current.spaceKind != nextLog.spaceKind) {
                            break;
                        }
                        logRun.add(nextLog);
                        k++;
                    }
                    String procKey = "__proc__:" + current.id;
                    if (expanded.contains(procKey)) {
                        HarnessV2Contracts.ThreadSummaryLine summary = buildProcessLogSummaryLine(procKey, logRun);
                        blocks.add(RenderBlock.collapsedProcessLog(procKey, summary, logRun));
                        for (HarnessV2Contracts.DualSpeedMessage item : logRun) {
                            blocks.add(RenderBlock.mainMessage(item));
                        }
                    } else {
                        HarnessV2Contracts.ThreadSummaryLine summary = buildProcessLogSummaryLine(procKey, logRun);
                        blocks.add(RenderBlock.collapsedProcessLog(procKey, summary, logRun));
                    }
                    i = k;
                    continue;
                }
                blocks.add(RenderBlock.mainMessage(current));
                i++;
                continue;
            }

            String tid = current.threadId;
            List<HarnessV2Contracts.DualSpeedMessage> run = new ArrayList<>();
            int j = i;
            while (j < n) {
                HarnessV2Contracts.DualSpeedMessage next = rawMessages.get(j);
                if (next == null) {
                    j++;
                    continue;
                }
                boolean sameRun = collapsible(next) && tid.equals(next.threadId)
                        && current.roomId.equals(next.roomId) && current.spaceKind == next.spaceKind;
                if (!sameRun) break;
                run.add(next);
                j++;
            }

            HarnessV2Contracts.ThreadSummaryLine summary = buildThreadSummary(tid, run);
            if (expanded.contains(tid)) {
                blocks.add(RenderBlock.expandedThreadHeader(tid, summary, run));
                for (HarnessV2Contracts.DualSpeedMessage item : run) {
                    blocks.add(RenderBlock.expandedThreadMessage(tid, item));
                }
                HarnessV2Contracts.DualSpeedMessage tail = run.get(run.size() - 1);
                blocks.add(RenderBlock.expandedThreadInterject(tid, tail.id, tail.refVersionId));
            } else {
                blocks.add(RenderBlock.collapsedThread(tid, summary, run));
            }
            i = j;
        }
        return Collections.unmodifiableList(blocks);
    }

    /**
     * 讨论串新回复自动显形策略（纯 JVM 可单测）：
     * 当用户刚发出的消息或本会话最近回复/插话过的根消息关联的讨论串收到新回复时，
     * 自动返回应展开的 threadId 集合（尊重用户手动点过收起的 manuallyCollapsedThreads），
     * 防止 AI 刚回的话被无声折叠在摘要条里让人以为没刷出来。
     */
    public static Set<String> collectAutoExpandThreadsForActiveReplies(
            List<DualSpeedMessage> messages,
            Set<String> userParticipatedIds,
            Set<String> previousMessageIds,
            Set<String> manuallyCollapsedThreads
    ) {
        if (messages == null || messages.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> participated = userParticipatedIds == null ? Collections.emptySet() : userParticipatedIds;
        Set<String> prevIds = previousMessageIds == null ? Collections.emptySet() : previousMessageIds;
        Set<String> collapsedByUser = manuallyCollapsedThreads == null ? Collections.emptySet() : manuallyCollapsedThreads;

        Map<String, List<DualSpeedMessage>> byThread = new LinkedHashMap<>();
        for (DualSpeedMessage m : messages) {
            if (m == null || !collapsible(m)) continue;
            byThread.computeIfAbsent(m.threadId, k -> new ArrayList<>()).add(m);
        }
        if (byThread.isEmpty()) return Collections.emptySet();

        Set<String> autoExpand = new LinkedHashSet<>();
        for (Map.Entry<String, List<DualSpeedMessage>> entry : byThread.entrySet()) {
            String tid = entry.getKey();
            if (collapsedByUser.contains(tid)) continue;
            List<DualSpeedMessage> threadMsgs = entry.getValue();
            boolean userTouchedThread = participated.contains(tid);
            boolean hasFreshReply = false;
            boolean hasFreshUserTurn = false;
            for (DualSpeedMessage m : threadMsgs) {
                boolean isUser = "user".equals(m.role) || "human".equals(m.role);
                boolean isFresh = !prevIds.isEmpty() && !m.id.isEmpty() && !prevIds.contains(m.id);
                if (participated.contains(m.id) || (!m.refMessageId.isEmpty() && participated.contains(m.refMessageId))) {
                    userTouchedThread = true;
                }
                if (isUser && isFresh) {
                    userTouchedThread = true;
                    hasFreshUserTurn = true;
                }
                if (!isUser && (isFresh || prevIds.isEmpty())) {
                    hasFreshReply = true;
                }
            }
            if (userTouchedThread && (hasFreshReply || hasFreshUserTurn)) {
                autoExpand.add(tid);
            }
        }
        return autoExpand.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(autoExpand);
    }

    /** 找出刚刚收到新非用户回复的讨论串 ID，供折叠摘要条高亮展示新回复提示。 */
    public static Set<String> findThreadsWithFreshReplies(
            List<DualSpeedMessage> messages,
            Set<String> previousMessageIds
    ) {
        if (messages == null || messages.isEmpty() || previousMessageIds == null || previousMessageIds.isEmpty()) {
            return Collections.emptySet();
        }
        Set<String> fresh = new LinkedHashSet<>();
        for (DualSpeedMessage m : messages) {
            if (m == null || !collapsible(m)) continue;
            boolean isUser = "user".equals(m.role) || "human".equals(m.role);
            if (!isUser && !m.id.isEmpty() && !previousMessageIds.contains(m.id)) {
                fresh.add(m.threadId);
            }
        }
        return fresh.isEmpty() ? Collections.emptySet() : Collections.unmodifiableSet(fresh);
    }

    // Important entries already arrive as MAIN via the shared contract. A pending decision
    // must not disappear inside discussion even when an older sender labels it THREAD.
    private static boolean collapsible(DualSpeedMessage m) {
        return m.visibility == MessageVisibility.THREAD && !m.threadId.isEmpty()
                && m.liveState != LiveState.WAITING;
    }

    private static HarnessV2Contracts.ThreadSummaryLine buildProcessLogSummaryLine(
            String procKey,
            List<HarnessV2Contracts.DualSpeedMessage> run
    ) {
        Set<String> participants = new LinkedHashSet<>();
        for (HarnessV2Contracts.DualSpeedMessage msg : run) {
            if (msg == null) continue;
            String cleaned = cleanHumanParticipantName(msg.actor);
            if (!cleaned.isEmpty()) participants.add(cleaned);
        }
        String summaryText = formatProcessLogSummary(run);
        return new HarnessV2Contracts.ThreadSummaryLine(
                procKey,
                new ArrayList<>(participants),
                summaryText,
                run.size(),
                summaryText,
                false
        );
    }

    private static HarnessV2Contracts.ThreadSummaryLine buildThreadSummary(
            String threadId,
            List<HarnessV2Contracts.DualSpeedMessage> run
    ) {
        Set<String> participants = new LinkedHashSet<>();
        boolean active = false;
        String firstNonEmptyText = "";
        String lastNonEmptyText = "";
        for (HarnessV2Contracts.DualSpeedMessage msg : run) {
            String who = resolveDisplaySenderName(msg);
            if (!who.isEmpty()) {
                participants.add(who);
            }
            if (msg.liveState == HarnessV2Contracts.LiveState.WORKING) {
                active = true;
            }
            String cleanText = safe(msg.text);
            if (!cleanText.isEmpty()) {
                if (firstNonEmptyText.isEmpty()) firstNonEmptyText = cleanText;
                lastNonEmptyText = cleanText;
            }
        }
        String topic = firstNonEmptyText.isEmpty() ? "内部讨论" : clipText(firstNonEmptyText, 24);
        String preview = clipText(lastNonEmptyText, 48);
        return new HarnessV2Contracts.ThreadSummaryLine(
                threadId,
                new ArrayList<>(participants),
                topic,
                run.size(),
                preview,
                active
        );
    }

    /** A target must satisfy every supplied identifier. Never substitute the latest revision. */
    public static DualSpeedMessage resolveAnchor(List<DualSpeedMessage> messages, CatchupBullet target) {
        if (messages == null || target == null || (target.targetMessageId.isEmpty()
                && target.targetVersionId.isEmpty() && target.threadId.isEmpty())) return null;
        DualSpeedMessage found = null;
        for (DualSpeedMessage m : messages) {
            if (m == null || m.id.isEmpty()) continue;
            if (!target.targetMessageId.isEmpty() && !target.targetMessageId.equals(m.id)) continue;
            if (!target.targetVersionId.isEmpty() && !target.targetVersionId.equals(m.refVersionId)) continue;
            if (!target.threadId.isEmpty() && !target.threadId.equals(m.threadId)) continue;
            found = m;
            break;
        }
        // Rendering and scroll restoration address a row by id. Even if one version
        // matches, two rows with that id would let the other row steal the jump.
        if (found == null || duplicateId(messages, found.id)) return null;
        return found;
    }

    static boolean duplicateId(List<DualSpeedMessage> messages, String id) {
        if (messages == null || id == null || id.isEmpty()) return false;
        int count = 0;
        for (DualSpeedMessage m : messages)
            if (m != null && id.equals(m.id) && ++count > 1) return true;
        return false;
    }

    static boolean shouldFollow(boolean firstFrame, boolean hasRestoredPosition, boolean wasAtBottom,
                                boolean incoming, boolean composing, boolean touching) {
        return !touching && !composing && (firstFrame ? !hasRestoredPosition : wasAtBottom && incoming);
    }

    /** The raw room history is a separate source of evidence. Never infer a read from a
     * transport label, reply, delivery ID, the current room membership or a live-state dot. */
    static final class ReceiptTarget {
        final String id, name, status, deliveryId, at, ackSummary, reply;
        final boolean confirmed;

        ReceiptTarget(JSONObject source) {
            id = safe(string(source, "id"));
            name = safe(string(source, "name"));
            status = safe(string(source, "status"));
            deliveryId = safe(string(source, "deliveryId"));
            at = safe(string(source, "at"));
            ackSummary = string(source, "ackSummary");
            reply = string(source, "reply");
            confirmed = Boolean.TRUE.equals(source.opt("readConfirmed"));
        }

        String identity() { return name.isEmpty() ? id : name; }

        @Override public boolean equals(Object other) {
            if (!(other instanceof ReceiptTarget)) return false;
            ReceiptTarget that = (ReceiptTarget) other;
            return id.equals(that.id) && name.equals(that.name) && status.equals(that.status)
                    && deliveryId.equals(that.deliveryId) && at.equals(that.at)
                    && ackSummary.equals(that.ackSummary) && reply.equals(that.reply) && confirmed == that.confirmed;
        }

        @Override public int hashCode() {
            return Objects.hash(id, name, status, deliveryId, at, ackSummary, reply, confirmed);
        }
    }

    private static String string(JSONObject obj, String key) {
        Object value = obj.opt(key);
        return value instanceof String ? (String) value : "";
    }

    static final class MessageReceipts {
        final List<ReceiptTarget> people;
        final int readCount;

        private MessageReceipts(List<ReceiptTarget> people) {
            this.people = Collections.unmodifiableList(people);
            int read = 0;
            for (ReceiptTarget person : people) if (person.confirmed) read++;
            readCount = read;
        }

        String countLabel() { return "已读 " + readCount + "/" + people.size(); }

        private static MessageReceipts from(JSONArray targets) {
            if (targets == null || targets.length() == 0) return null;
            Map<String, ReceiptTarget> distinct = new LinkedHashMap<>();
            for (int i = 0; i < targets.length(); i++) {
                JSONObject raw = targets.optJSONObject(i);
                if (raw == null) continue;
                ReceiptTarget person = new ReceiptTarget(raw);
                if (person.id.isEmpty()) continue;
                ReceiptTarget previous = distinct.put(person.id, person);
                // A contradictory duplicate cannot be reconciled by display order.
                if (previous != null && !previous.equals(person)) return null;
            }
            return distinct.isEmpty() ? null : new MessageReceipts(new ArrayList<>(distinct.values()));
        }
    }

    /** Only join unique rows in the selected group's authorized snapshot. Some older
     * history endpoints put the group ID on the request instead of on each raw row.
     * Those rows must also have matching original text. */
    static Map<String, MessageReceipts> receiptIndex(String spaceId, SpaceKind kind,
                                                     List<DualSpeedMessage> messages, JSONArray originals) {
        if (safe(spaceId).isEmpty() || (kind != SpaceKind.PROJECT_ROOM && kind != SpaceKind.GLOBAL_ROOM)
                || originals == null || messages == null || messages.isEmpty()) return Collections.emptyMap();
        Map<String, DualSpeedMessage> byId = new HashMap<>();
        Set<String> rejected = new LinkedHashSet<>();
        for (DualSpeedMessage m : messages) {
            if (m == null || m.id.isEmpty() || m.spaceKind != kind || !spaceId.equals(m.roomId)) continue;
            if (byId.put(m.id, m) != null) rejected.add(m.id);
        }
        Map<String, MessageReceipts> result = new HashMap<>();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < originals.length(); i++) {
            JSONObject source = originals.optJSONObject(i);
            if (source == null) continue;
            String id = safe(string(source, "id"));
            DualSpeedMessage m = byId.get(id);
            if (m == null || rejected.contains(id)) continue;
            if (source.has("roomId") && !spaceId.equals(string(source, "roomId"))) continue;
            if (source.has("spaceKind") && !kind.wire.equals(string(source, "spaceKind"))) continue;
            if (!seen.add(id)) { result.remove(id); continue; }
            if (!source.has("roomId") && !source.has("text")) continue;
            if (source.has("text") && !m.text.equals(source.opt("text"))) continue;
            if (source.has("refVersionId") && !m.refVersionId.equals(source.opt("refVersionId"))) continue;
            MessageReceipts line = MessageReceipts.from(source.optJSONArray("targets"));
            if (line != null) result.put(id, line);
        }
        return Collections.unmodifiableMap(result);
    }

    private static final class BoundRow {
        final RenderBlock block;
        final View view;
        final ContextualActionCard card;
        final MessageReceipts receipts;
        final String detail;
        final String singleLayerQuote;
        final boolean procExpanded;
        final boolean freshReply;

        BoundRow(RenderBlock block, View view, ContextualActionCard card,
                 MessageReceipts receipts, String detail, String singleLayerQuote,
                 boolean procExpanded, boolean freshReply) {
            this.receipts = receipts;
            this.block = block;
            this.view = view;
            this.card = card;
            this.detail = safe(detail);
            this.singleLayerQuote = safe(singleLayerQuote);
            this.procExpanded = procExpanded;
            this.freshReply = freshReply;
        }

        boolean matches(RenderBlock next, ContextualActionCard nextCard,
                        MessageReceipts nextReceipts, String nextDetail, String nextQuote,
                        boolean nextProcExpanded, boolean nextFreshReply) {
            if (procExpanded != nextProcExpanded || freshReply != nextFreshReply) return false;
            if (!detail.equals(safe(nextDetail))) return false;
            if (!singleLayerQuote.equals(safe(nextQuote))) return false;
            if (receipts != nextReceipts && (nextReceipts == null || receipts == null
                    || !receipts.people.equals(nextReceipts.people))) return false;
            if (!sameCard(card, nextCard) || block.kind != next.kind || !block.threadId.equals(next.threadId)) return false;
            if (block.message != null) return sameMessage(block.message, next.message);
            if (block.kind == BlockKind.EXPANDED_THREAD_INTERJECT) {
                return block.interjectRefMessageId.equals(next.interjectRefMessageId)
                        && block.interjectRefVersionId.equals(next.interjectRefVersionId);
            }
            ThreadSummaryLine a = block.threadSummary, b = next.threadSummary;
            return a.messageCount == b.messageCount && a.active == b.active
                    && a.participants.equals(b.participants) && a.topicLabel.equals(b.topicLabel)
                    && a.latestPreview.equals(b.latestPreview);
        }
    }

    static boolean sameCard(ContextualActionCard a, ContextualActionCard b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.cardId.equals(b.cardId)
                && a.kind.equals(b.kind)
                && a.title.equals(b.title)
                && a.summary.equals(b.summary)
                && a.primaryLabel.equals(b.primaryLabel)
                && a.secondaryLabel.equals(b.secondaryLabel)
                && a.refVersionId.equals(b.refVersionId)
                && a.targetHostId.equals(b.targetHostId)
                && a.targetSessionId.equals(b.targetSessionId);
    }

    static boolean sameMessage(DualSpeedMessage a, DualSpeedMessage b) {
        if (a == b) return true;
        if (a == null || b == null || !a.id.equals(b.id) || !a.roomId.equals(b.roomId)
                || !a.role.equals(b.role) || !a.actor.equals(b.actor) || !a.sessionId.equals(b.sessionId)
                || a.visibility != b.visibility || a.spaceKind != b.spaceKind || a.liveState != b.liveState
                || a.anonymous != b.anonymous || a.revealed != b.revealed
                || !a.anonymousAlias.equals(b.anonymousAlias)
                || !a.createdAt.equals(b.createdAt) || !a.threadId.equals(b.threadId) || !a.text.equals(b.text)
                || !a.refMessageId.equals(b.refMessageId) || !a.refVersionId.equals(b.refVersionId)
                || !a.deliveryChannel.equals(b.deliveryChannel) || a.attachments.size() != b.attachments.size()) return false;
        for (int i = 0; i < a.attachments.size(); i++) {
            RemoteCodexChat.Attachment x = a.attachments.get(i), y = b.attachments.get(i);
            if (x == y) continue;
            if (x == null || y == null || !x.attachmentId.equals(y.attachmentId)
                    || !x.name.equals(y.name) || !x.localPath.equals(y.localPath)
                    || !x.mediaToken.equals(y.mediaToken) || !x.remoteUrl.equals(y.remoteUrl)
                    || !x.sha256.equals(y.sha256) || !x.kind.equals(y.kind)
                    || !x.mimeType.equals(y.mimeType) || x.sizeBytes != y.sizeBytes) return false;
        }
        return true;
    }

    private Map<String, BoundRow> rows = new HashMap<>();
    private final Map<String, View> targets = new HashMap<>();
    // Cleared when a row leaves the authorized snapshot. Keys are scoped to a single room.
    private final Set<String> expandedRecipients = new LinkedHashSet<>();
    private final Set<String> expandedMessageBodies = new LinkedHashSet<>();
    private final Set<String> freshReplyThreadIds = new LinkedHashSet<>();
    private String receiptRoomId = "";

    public void setFreshReplyThreadIds(Set<String> ids) {
        freshReplyThreadIds.clear();
        if (ids != null) {
            freshReplyThreadIds.addAll(ids);
        }
    }
    private SpaceKind receiptRoomKind;
    private ThemeManager boundTheme;
    private TimelineCallbacks boundCallbacks;
    private CatchupBrief boundBrief;
    private View briefView;
    private static final class BriefLabels {
        final Context ctx;
        final ThemeManager theme;
        final TextView kind, speaker, reason, body, extra;
        final LinearLayout richBodyHost;
        final String summary;
        String alternatives = "";
        boolean unverified, expanded, richRendered;
        BriefLabels(Context ctx, ThemeManager theme, TextView kind, TextView speaker, TextView reason,
                    TextView body, LinearLayout richBodyHost, TextView extra, String summary) {
            this.ctx = ctx;
            this.theme = theme;
            this.kind = kind;
            this.speaker = speaker;
            this.reason = reason;
            this.body = body;
            this.richBodyHost = richBodyHost;
            this.extra = extra;
            this.summary = summary;
        }
        void bind(boolean pending, String choices, View rowClickTarget) {
            if (pending != unverified || !alternatives.equals(choices)) expanded = false;
            unverified = pending;
            alternatives = choices;
            if (pending) {
                richBodyHost.setVisibility(GONE);
                body.setVisibility(VISIBLE);
                String text = choices.isEmpty() ? "查看未核实的摘要" : choices;
                if (!text.contentEquals(body.getText())) body.setText(text);
            } else {
                body.setVisibility(GONE);
                richBodyHost.setVisibility(VISIBLE);
                if (!richRendered) {
                    richRendered = true;
                    renderRichBriefBody(ctx, richBodyHost, summary, theme, rowClickTarget);
                }
            }
            refreshExtra();
        }
        void refreshExtra() {
            extra.setVisibility(unverified && expanded ? VISIBLE : GONE);
            if (unverified && alternatives.isEmpty())
                body.setText(expanded ? "收起未核实的摘要" : "查看未核实的摘要");
        }
        boolean open() {
            if (!unverified) return true;
            expanded = !expanded;
            refreshExtra();
            return expanded;
        }
    }
    private final Map<CatchupBullet, BriefLabels> briefLabels = new LinkedHashMap<>();
    private final Map<CatchupBullet, View> briefRowViews = new LinkedHashMap<>();
    private static final Object SENDER_LABEL = new Object();
    private View locatedRow;
    private TextView locatedSender;
    private CharSequence senderText, senderDescription;
    private android.graphics.drawable.Drawable previousForeground;

    public void renderTimeline(List<DualSpeedMessage> messages, Set<String> expanded,
                               boolean all, ThemeManager theme, TimelineCallbacks listener) {
        renderTimeline(messages, expanded, all, theme, listener, null, Collections.emptyMap());
    }

    /** Only changed rows are replaced. Text selection, horizontal code scroll and thumbnails survive live updates. */
    public void renderTimeline(List<DualSpeedMessage> messages, Set<String> expanded, boolean all,
                               ThemeManager theme, TimelineCallbacks listener, CatchupBrief brief,
                               Map<String, ContextualActionCard> actions) {
        renderTimeline(messages, expanded, all, theme, listener, brief, actions, Collections.emptyMap());
    }

    void renderTimeline(List<DualSpeedMessage> messages, Set<String> expanded, boolean all,
                        ThemeManager theme, TimelineCallbacks listener, CatchupBrief brief,
                        Map<String, ContextualActionCard> actions, Map<String, MessageReceipts> receiptLines) {
        renderTimeline(messages, expanded, all, theme, listener, brief, actions, receiptLines, Collections.emptyMap());
    }

    void renderTimeline(List<DualSpeedMessage> messages, Set<String> expanded, boolean all,
                        ThemeManager theme, TimelineCallbacks listener, CatchupBrief brief,
                        Map<String, ContextualActionCard> actions, Map<String, MessageReceipts> receiptLines,
                        Map<String, String> messageDetails) {
        Context c = getContext();
        DualSpeedMessage firstMessage = messages == null || messages.isEmpty() ? null : messages.get(0);
        if (firstMessage == null || !receiptRoomId.equals(firstMessage.roomId)
                || receiptRoomKind != firstMessage.spaceKind) {
            clearLocation();
            expandedRecipients.clear();
            expandedMessageBodies.clear();
            receiptRoomId = firstMessage == null ? "" : firstMessage.roomId;
            receiptRoomKind = firstMessage == null ? null : firstMessage.spaceKind;
        }
        Map<String, MessageReceipts> safeReceipts = receiptLines == null ? Collections.emptyMap() : receiptLines;
        Map<String, String> safeDetails = messageDetails == null ? Collections.emptyMap() : messageDetails;
        Set<String> safeExpanded = expanded == null ? Collections.emptySet() : expanded;
        expandedRecipients.retainAll(safeReceipts.keySet());
        ThemeManager t = theme != null ? theme : ThemeManager.load(c);
        List<RenderBlock> blocks = buildRenderBlocks(messages, safeExpanded, all);
        boolean reuse = t == boundTheme && listener == boundCallbacks;
        Map<String, BoundRow> next = new HashMap<>();
        targets.clear();
        if (!reuse || brief != boundBrief) {
            briefLabels.clear();
            briefRowViews.clear();
            briefView = brief == null ? null : renderCatchupBriefCard(c, brief, t, listener, briefLabels, briefRowViews);
        }
        // The authorized page may arrive later than the brief. Refresh the names in place
        // so a late message neither reopens a collapsed card nor leaves a stale byline.
        for (Map.Entry<CatchupBullet, BriefLabels> entry : briefLabels.entrySet()) {
            CatchupBullet bullet = entry.getKey();
            TextView label = entry.getValue().speaker, kind = entry.getValue().kind;
            DualSpeedMessage source = briefOriginal(receiptRoomId, brief.roomId, messages, bullet);
            String category = briefCategory(source, bullet);
            if (!category.contentEquals(kind.getText())) kind.setText(category);
            TextView reason = entry.getValue().reason;
            String detail = briefCaution(source, messages, bullet);
            if (!detail.contentEquals(reason.getText())) reason.setText(detail);
            reason.setVisibility(detail.isEmpty() ? GONE : VISIBLE);
            entry.getValue().bind(source == null, source == null
                    ? briefAlternatives(receiptRoomId, brief.roomId, messages, bullet) : "",
                    briefRowViews.get(bullet));
            String who = speakerName(source);
            if (!who.contentEquals(label.getText())) label.setText(who);
            label.setVisibility(who.isEmpty() ? GONE : VISIBLE);
        }
        boundTheme = t;
        boundCallbacks = listener;
        boundBrief = brief;

        // 建立本页消息索引，仅投影精简 1 层被引用预览（绝不递归套娃形成 4 层引用堆叠）
        Map<String, DualSpeedMessage> messageById = new HashMap<>();
        if (messages != null) {
            for (DualSpeedMessage m : messages) {
                if (m != null && !m.id.isEmpty()) {
                    messageById.put(m.id, m);
                }
            }
        }

        List<View> ordered = new ArrayList<>();
        int after = 0;
        for (RenderBlock block : blocks) {
            DualSpeedMessage first = block.message != null ? block.message
                    : block.threadMessages.isEmpty() ? null : block.threadMessages.get(0);
            String key = block.kind + "/" + (first == null ? block.interjectRefMessageId : first.id);
            if (next.containsKey(key)) key += "/" + ordered.size();
            ContextualActionCard card = actions == null || block.message == null ? null : actions.get(block.message.id);
            BoundRow prev = rows.get(key);
            MessageReceipts receipts = block.message == null ? null : safeReceipts.get(block.message.id);
            String msgDetail = block.message == null ? "" : safe(safeDetails.get(block.message.id));
            String singleLayerQuote = buildSingleLayerQuoteLine(block.message, messageById);
            boolean procExpanded = block.kind == BlockKind.COLLAPSED_PROCESS_LOG
                    && safeExpanded.contains(block.threadId);
            boolean freshReply = block.kind == BlockKind.COLLAPSED_THREAD
                    && freshReplyThreadIds.contains(block.threadId);
            View v = reuse && prev != null && prev.matches(block, card, receipts, msgDetail, singleLayerQuote, procExpanded, freshReply) ? prev.view
                    : buildRow(c, block, t, listener, card, receipts, msgDetail, singleLayerQuote, procExpanded);
            next.put(key, new BoundRow(block, v, card, receipts, msgDetail, singleLayerQuote, procExpanded, freshReply));
            ordered.add(v);
            if (first != null) {
                v.setTag(first.id);
                targets.put(first.id, v);
                if (brief != null && first.id.equals(brief.sinceMessageId)) after = ordered.size();
            }
            if (block.kind == BlockKind.COLLAPSED_THREAD || block.kind == BlockKind.COLLAPSED_PROCESS_LOG) {
                for (DualSpeedMessage m : block.threadMessages) {
                    targets.put(m.id, v);
                    if (brief != null && m.id.equals(brief.sinceMessageId)) after = ordered.size();
                }
            }
        }
        rows = next;
        if (briefView != null) ordered.add(after, briefView);
        // Detach obsolete rows before insertion, so adding one line never detaches all later rows.
        Set<View> retained = new LinkedHashSet<>(ordered);
        if (locatedRow != null && (!retained.contains(locatedRow)
                || targets.get(locatedRow.getTag()) != locatedRow
                || resolveAnchor(messages, new CatchupBullet("", "", (String) locatedRow.getTag(), "", "")) == null))
            clearLocation();
        for (int i = getChildCount() - 1; i >= 0; i--) {
            if (!retained.contains(getChildAt(i))) removeViewAt(i);
        }
        for (int i = 0; i < ordered.size(); i++) {
            View v = ordered.get(i);
            if (v == getChildAt(i)) continue;
            if (v.getParent() == this) removeView(v);
            addView(v, i);
        }
    }

    View rowAt(int offset) {
        for (int i = 0; i < getChildCount(); i++) {
            View v = getChildAt(i);
            if (v.getBottom() > offset && v.getTag() instanceof String) return v;
        }
        return null;
    }

    View findMessage(String id) { return targets.get(id); }

    /** Avoid queuing another, unscoped toast when the reason is already on
     * this row. Links outside the summary still need their own feedback. */
    boolean announceBriefIssue(CatchupBullet target) {
        BriefLabels labels = briefLabels.get(target);
        if (labels == null || !labels.reason.isShown() || labels.reason.length() == 0) return false;
        labels.reason.announceForAccessibility(labels.reason.getText());
        return true;
    }

    void clearLocation() {
        if (locatedRow == null) return;
        locatedRow.setForeground(previousForeground);
        locatedSender.setText(senderText);
        locatedSender.setContentDescription(senderDescription);
        previousForeground = null;
        senderText = senderDescription = null;
        locatedRow = locatedSender = null;
    }

    void clearLocationIfOutside(int top, int height) {
        if (locatedRow == null || height <= 0) return;
        if (locatedRow.getBottom() + getTop() <= top || locatedRow.getTop() + getTop() >= top + height)
            clearLocation();
    }

    static int originalScrollTop(int current, int height, int top, int bottom, int inset) {
        // When both the summary and its source already fit, keep the other
        // summary rows under the reader's fingers. Otherwise reveal the source.
        if (height > 0 && top >= current && bottom <= current + height) return current;
        return Math.max(0, top - inset);
    }

    boolean jumpTo(ScrollView scroll, String id) {
        clearLocation();
        View target = targets.get(id);
        if (target == null || scroll == null) return false;
        TextView sender = target.findViewWithTag(SENDER_LABEL);
        if (sender == null) return false;
        scroll.scrollTo(0, originalScrollTop(scroll.getScrollY(), scroll.getHeight(),
                target.getTop() + getTop(), target.getBottom() + getTop(), dp(getContext(), 12)));
        // The user may take several seconds to read before comparing with the
        // summary. Preserve the marker until they navigate away, even at scroll end.
        locatedRow = target;
        locatedSender = sender;
        senderText = sender.getText();
        senderDescription = sender.getContentDescription();
        previousForeground = target.getForeground();
        sender.setText("原话  ·  " + senderText);
        sender.setContentDescription("已定位到原话，" + senderDescription);
        android.graphics.drawable.GradientDrawable outline = new android.graphics.drawable.GradientDrawable();
        outline.setCornerRadius(dp(getContext(), boundTheme.cornerRadiusDp));
        outline.setStroke(dp(getContext(), 2), ink(boundTheme.accentTextHex()));
        outline.setColor((ink(boundTheme.accent) & 0x00ffffff) | 0x10000000);
        target.setForeground(outline);
        target.announceForAccessibility("已定位到原话，" + senderText);
        return true;
    }

    /** 仅为单条消息构建精简 1 层被引用预览文案（绝不递归套娃展开被引用消息的上级引用）。 */
    static String buildSingleLayerQuoteLine(DualSpeedMessage m, Map<String, DualSpeedMessage> messageById) {
        if (m == null) return "";
        if (!m.refMessageId.isEmpty() && messageById != null) {
            DualSpeedMessage referenced = messageById.get(m.refMessageId);
            if (referenced != null) {
                String refWho = resolveDisplaySenderName(referenced);
                String preview = extractSingleLayerQuotePreview(referenced.text, 34);
                String shortVer = formatHumanShortVersion(m.refVersionId);
                String prefix = !shortVer.isEmpty() ? ("回复" + shortVer) : ("引用 " + refWho);
                return preview.isEmpty() ? (prefix + " · 查看原话") : (prefix + "：" + preview);
            }
        }
        return humanReferenceCaption(m);
    }

    private View buildRow(Context ctx, RenderBlock block, ThemeManager t,
                          TimelineCallbacks cb, ContextualActionCard card, MessageReceipts receipts,
                          String detail, String singleLayerQuote, boolean procExpanded) {
        switch (block.kind) {
            case MAIN_MESSAGE:
            case EXPANDED_THREAD_MESSAGE:
                LinearLayout message = messageView(
                        ctx, block.message, block.kind == BlockKind.EXPANDED_THREAD_MESSAGE,
                        t, cb, detail, singleLayerQuote, card, expandedMessageBodies);
                if (receipts != null) message.addView(receiptPanel(ctx, block.message.id, receipts, t));
                return message;
            case EXPANDED_THREAD_INTERJECT:
                LinearLayout footer = row(ctx);
                footer.setPaddingRelative(dp(ctx, 30), 0, dp(ctx, 12), dp(ctx, 8));
                footer.addView(button(ctx, "在这里插话", t.accentTextHex(), t.accentSoftHex(), t, v -> {
                    if (cb != null) cb.onInterjectThread(block.threadId, block.interjectRefMessageId, block.interjectRefVersionId);
                }), WRAP, WRAP);
                return footer;
            case COLLAPSED_PROCESS_LOG: {
                ThreadSummaryLine s = block.threadSummary;
                LinearLayout strip = row(ctx);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(MATCH, WRAP);
                slp.setMargins(dp(ctx, 16), dp(ctx, 2), dp(ctx, 16), dp(ctx, 2));
                strip.setLayoutParams(slp);
                strip.setPadding(dp(ctx, 10), dp(ctx, 5), dp(ctx, 10), dp(ctx, 5));
                strip.setBackground(rounded(ctx, t.inputBg, 10));
                String summaryText = s != null && !s.topicLabel.isEmpty()
                        ? s.topicLabel : formatProcessLogSummary(block.threadMessages);
                strip.addView(single(label(ctx, summaryText, 12, t.textSecondary, t)), weight());
                strip.addView(label(ctx, procExpanded ? "收起" : "展开", 12, t.accentTextHex(), t), WRAP, WRAP);
                strip.setContentDescription(summaryText + (procExpanded ? "，收起流转记录" : "，展开流转记录"));
                clickable(strip, v -> { if (cb != null) cb.onToggleThread(block.threadId, !procExpanded); });
                return strip;
            }
            default:
                boolean collapsed = block.kind == BlockKind.COLLAPSED_THREAD;
                ThreadSummaryLine s = block.threadSummary;
                boolean hasFreshReply = collapsed && freshReplyThreadIds.contains(block.threadId);
                LinearLayout line = card(ctx, t, collapsed ? (hasFreshReply ? t.accentSoftHex() : t.inputBg) : t.accentSoftHex());
                LinearLayout meta = row(ctx);
                String names = String.join("、", s.participants);
                meta.addView(single(label(ctx, names, 13, t.accentTextHex(), t)), weight());
                String countBadge = (hasFreshReply ? "新回复 · " : (s.active ? "讨论中 · " : "")) + s.messageCount + " 条";
                meta.addView(label(ctx, countBadge, 12, hasFreshReply ? t.accentTextHex() : t.textSecondary, t), WRAP, WRAP);
                meta.addView(icon(ctx, collapsed ? MonoIcons.Icon.CHEVRON_RIGHT : MonoIcons.Icon.CHEVRON_DOWN, 19, t.textSecondary));
                line.addView(meta);
                String summaryBody = (hasFreshReply && !s.latestPreview.isEmpty()) ? s.latestPreview : s.topicLabel;
                line.addView(single(label(ctx, summaryBody, 14, t.textPrimary, t)));
                line.setContentDescription((collapsed ? "展开" : "收起") + names + "的讨论，" + summaryBody
                        + "，" + s.messageCount + " 条" + (hasFreshReply ? "，有新回复" : (s.active ? "，讨论中" : "")));
                clickable(line, v -> { if (cb != null) cb.onToggleThread(block.threadId, collapsed); });
                return line;
        }
    }

    private static String localTime(String value) {
        if (value.isEmpty()) return "";
        try {
            return OffsetDateTime.parse(value).atZoneSameInstant(ZoneId.systemDefault())
                    .format(DateTimeFormatter.ofPattern("MM-dd HH:mm"));
        } catch (DateTimeParseException ignored) { return value; }
    }

    private LinearLayout receiptPanel(Context c, String id, MessageReceipts receipts, ThemeManager t) {
        LinearLayout panel = column(c);
        LinearLayout head = row(c);
        TextView count = label(c, receipts.countLabel(), 13, t.accentTextHex(), t);
        TextView toggle = label(c, "", 13, t.accentTextHex(), t);
        head.addView(count, weight());
        head.addView(toggle, WRAP, WRAP);
        panel.addView(head);
        LinearLayout details = column(c);
        panel.addView(details);
        Runnable bind = () -> {
            boolean open = expandedRecipients.contains(id);
            toggle.setText(open ? "收起名单" : "查看名单");
            head.setContentDescription(receipts.countLabel() + "，" + toggle.getText());
            details.setVisibility(open ? VISIBLE : GONE);
            if (!open || details.getChildCount() > 0) return;
            details.addView(label(c, "已读只表示确认收到原文，处理结果请看回复。", 12, t.textSecondary, t));
            for (ReceiptTarget target : receipts.people) {
                LinearLayout entry = column(c);
                entry.setPadding(dp(c, 10), dp(c, 9), dp(c, 10), dp(c, 9));
                entry.setBackground(rounded(c, t.surface, 10));
                String marker = target.confirmed ? "已读" : "未确认已读";
                String cleanWho = cleanHumanParticipantName(target.identity());
                if (cleanWho.isEmpty()) cleanWho = "群成员";
                TextView who = label(c, cleanWho + " · " + marker, 14,
                        target.confirmed ? t.accentTextHex() : t.textPrimary, t);
                who.setTypeface(Typeface.DEFAULT_BOLD);
                entry.addView(who);
                String humanStatus = humanizeStatusText(target.status);
                if (!humanStatus.isEmpty()) {
                    entry.addView(label(c, "处理状态  " + humanStatus, 13, t.textSecondary, t));
                }
                String timeText = localTime(target.at);
                if (!timeText.isEmpty()) {
                    entry.addView(label(c, "更新时间  " + timeText, 12, t.textSecondary, t));
                }
                if (!target.ackSummary.isEmpty() && !isSystemGeneratedCode(target.ackSummary)) {
                    entry.addView(label(c, "回执摘要  " + target.ackSummary, 13, t.textSecondary, t));
                }
                if (!target.reply.isEmpty()) {
                    TextView heading = label(c, "原回复", 12, t.accentTextHex(), t);
                    heading.setPadding(0, dp(c, 7), 0, dp(c, 3));
                    entry.addView(heading);
                    TextView original = label(c, target.reply, 15, t.textPrimary, t);
                    original.setTextIsSelectable(true);
                    entry.addView(original);
                }
                LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, WRAP);
                params.topMargin = dp(c, 6);
                details.addView(entry, params);
            }
        };
        clickable(head, view -> {
            if (!expandedRecipients.remove(id)) expandedRecipients.add(id);
            bind.run();
        });
        bind.run();
        return panel;
    }

    static String replyActionLabel(DualSpeedMessage message) {
        return message.refMessageId.isEmpty() && !message.refVersionId.isEmpty() ? "回复此版" : "引用";
    }

    static String referenceCaption(DualSpeedMessage message) {
        if (message.refMessageId.isEmpty()) return "版本 " + message.refVersionId;
        String version = message.refVersionId.isEmpty() ? "" : " " + message.refVersionId + " ·";
        String ref = message.refMessageId;
        if (ref.length() > 20 && (ref.startsWith("room-") || ref.contains("-"))) {
            ref = ref.substring(0, 12) + "…";
        }
        return "回复" + version + " 消息 " + ref;
    }

    /** 面向人类群聊卡片的引用提示文案：隐藏系统生成的 versionId / room-xxxx / pilot-xxxx 编号。 */
    public static String humanReferenceCaption(DualSpeedMessage message) {
        if (message == null) return "";
        String shortVer = formatHumanShortVersion(message.refVersionId);
        if (!message.refMessageId.isEmpty()) {
            return shortVer.isEmpty() ? "引用了较早消息 · 查看原话" : ("回复" + shortVer + " · 查看原话");
        }
        return shortVer;
    }

    private static LinearLayout messageView(Context c, DualSpeedMessage m, boolean nested, ThemeManager t,
                                            TimelineCallbacks cb, String detail, String singleLayerQuote,
                                            ContextualActionCard card, Set<String> expandedBodies) {
        boolean own = "user".equals(m.role) || "human".equals(m.role);
        LinearLayout box = column(c);
        LinearLayout.LayoutParams margin = new LinearLayout.LayoutParams(MATCH, WRAP);
        margin.setMargins(dp(c, own ? 36 : nested ? 28 : 12), dp(c, 4), dp(c, 12), dp(c, 4));
        box.setLayoutParams(margin);
        box.setPaddingRelative(dp(c, 12), 0, dp(c, 10), dp(c, 12));
        if (own || nested) box.setBackground(rounded(c, own ? t.userCard : t.surface, t.cornerRadiusDp));
        String who = resolveDisplaySenderName(m);
        LinearLayout meta = row(c);
        TextView sender = single(label(c, who, 13, t.accentTextHex(), t));
        sender.setTag(SENDER_LABEL);
        sender.setTypeface(Typeface.DEFAULT_BOLD);
        if (m.isAnonymousProtected() && !own) {
            sender.setContentDescription(who + "，" + ANONYMOUS_JUMP_BLOCKED_HINT);
            if (cb != null) clickable(sender, v -> cb.onAnonymousSenderClicked(m));
        } else {
            sender.setContentDescription(who + (canJumpToOriginalSession(m) ? "，查看成员资料" : ""));
            if (canJumpToOriginalSession(m) && cb != null) clickable(sender, v -> cb.onMemberSelected(m));
        }
        meta.addView(sender, weight());
        String state = m.liveState == LiveState.WAITING ? "待确认" : m.liveState == LiveState.WORKING ? "处理中"
                : m.liveState == LiveState.OFFLINE ? "离线" : "";
        String time = localTime(m.createdAt);
        TextView when = single(label(c, state.isEmpty() ? time : state + " · " + time, 12,
                m.liveState == LiveState.WAITING ? t.amberTextHex() : t.textSecondary, t));
        when.setMaxWidth(dp(c, 116));
        when.setContentDescription((state.isEmpty() ? "" : state + " ") + time);
        meta.addView(when, WRAP, WRAP);
        View.OnClickListener replyToThis = v -> {
            if (cb != null) cb.onInterjectThread(m.threadId, m.id, m.refVersionId);
        };
        if (!m.id.isEmpty()) {
            TextView reply = label(c, replyActionLabel(m), 13, t.accentTextHex(), t);
            reply.setGravity(Gravity.CENTER);
            reply.setMinimumWidth(dp(c, 42));
            reply.setPaddingRelative(dp(c, 6), 0, 0, 0);
            String shortVerDesc = formatHumanShortVersion(m.refVersionId);
            reply.setContentDescription(replyActionLabel(m) + "，" + who + (shortVerDesc.isEmpty() ? "" : " " + shortVerDesc));
            clickable(reply, replyToThis);
            meta.addView(reply, WRAP, WRAP);
        }
        // 不再在消息底部平铺易误触的巨型「讨论结论操作」大卡片，改由顶栏极简「···」与长按消息菜单按需触发
        if (card != null) {
            TextView moreActions = label(c, "···", 15, t.textSecondary, t);
            moreActions.setTypeface(Typeface.DEFAULT_BOLD);
            moreActions.setGravity(Gravity.CENTER);
            moreActions.setMinimumWidth(dp(c, 34));
            moreActions.setPaddingRelative(dp(c, 4), 0, 0, 0);
            moreActions.setContentDescription("更多消息操作：转给电脑执行或沉淀为知识卡");
            clickable(moreActions, v -> showMessageQuickActionsDialog(c, m, card, t, cb));
            meta.addView(moreActions, WRAP, WRAP);
        }
        box.addView(meta);
        box.setOnLongClickListener(v -> {
            showMessageQuickActionsDialog(c, m, card, t, cb);
            return true;
        });

        String refCaption = safe(singleLayerQuote).isEmpty() ? humanReferenceCaption(m) : singleLayerQuote;
        if (!refCaption.isEmpty()) {
            TextView link = single(label(c, refCaption, 12.5f, t.accentTextHex(), t));
            link.setBackground(rounded(c, t.inputBg, 8));
            link.setPadding(dp(c, 8), dp(c, 4), dp(c, 8), dp(c, 4));
            LinearLayout.LayoutParams refLp = new LinearLayout.LayoutParams(MATCH, WRAP);
            refLp.bottomMargin = dp(c, 4);
            link.setLayoutParams(refLp);
            if (!m.refMessageId.isEmpty()) {
                link.setContentDescription(refCaption + "，点击查看原话");
                clickable(link, v -> { if (cb != null) cb.onOriginalRequested(m.refMessageId, m.refVersionId); });
            } else if (!m.id.isEmpty()) {
                link.setContentDescription("回复" + refCaption);
                clickable(link, replyToThis);
            }
            box.addView(link);
        }
        String cleanDetail = detail == null ? "" : detail.trim();
        if (!m.text.isEmpty() || !cleanDetail.isEmpty()) {
            BodyCollapsePlan bodyPlan = planBodyDisplay(m.text, cleanDetail);
            LinearLayout bodyContainer = column(c);
            box.addView(bodyContainer);
            float bodySize = nested ? 14f : 16f;
            if (!bodyPlan.shouldCollapse) {
                if (!bodyPlan.fullText.isEmpty()) {
                    MarkdownRenderer.renderInto(c, bodyContainer, bodyPlan.fullText, t, bodySize, t.textPrimary);
                }
            } else {
                TextView toggleBtn = label(c, "", 13, t.accentTextHex(), t);
                toggleBtn.setTypeface(Typeface.DEFAULT_BOLD);
                toggleBtn.setPadding(0, dp(c, 4), 0, dp(c, 2));
                Runnable renderBodyState = () -> {
                    boolean isExpanded = expandedBodies != null && !m.id.isEmpty() && expandedBodies.contains(m.id);
                    bodyContainer.removeAllViews();
                    String toShow = isExpanded ? bodyPlan.fullText : bodyPlan.previewText;
                    if (!toShow.isEmpty()) {
                        LinearLayout mainPart = column(c);
                        MarkdownRenderer.renderInto(c, mainPart, toShow, t, bodySize, t.textPrimary);
                        bodyContainer.addView(mainPart);
                    }
                    if (isExpanded && !bodyPlan.detailText.isEmpty()) {
                        LinearLayout detailBox = column(c);
                        detailBox.setBackground(rounded(c, t.inputBg, 10));
                        detailBox.setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8));
                        LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(MATCH, WRAP);
                        dlp.topMargin = dp(c, 6);
                        detailBox.setLayoutParams(dlp);
                        TextView detailTitle = label(c, "技术细节", 12, t.textSecondary, t);
                        detailTitle.setTypeface(Typeface.DEFAULT_BOLD);
                        detailBox.addView(detailTitle);
                        LinearLayout detailContent = column(c);
                        MarkdownRenderer.renderInto(c, detailContent, bodyPlan.detailText, t, 13.5f, t.textPrimary);
                        detailBox.addView(detailContent);
                        bodyContainer.addView(detailBox);
                    }
                    toggleBtn.setText(isExpanded ? "收起" : bodyPlan.expandLabel);
                    toggleBtn.setContentDescription(isExpanded ? "收起完整内容" : bodyPlan.expandLabel);
                };
                clickable(toggleBtn, v -> {
                    if (expandedBodies != null && !m.id.isEmpty()) {
                        if (!expandedBodies.remove(m.id)) expandedBodies.add(m.id);
                    }
                    renderBodyState.run();
                });
                renderBodyState.run();
                box.addView(toggleBtn, WRAP, WRAP);
            }
        } else if (m.attachments.isEmpty() && state.isEmpty()) {
            box.addView(label(c, "原文暂不可用", 14, t.textSecondary, t));
        }
        for (RemoteCodexChat.Attachment att : m.attachments) {
            if (att != null) box.addView(attachment(c, m, att, t, cb));
        }
        return box;
    }

    static File localMedia(File filesDir, String path) {
        if (filesDir == null || safe(path).isEmpty()) return null;
        try {
            File f = new File(path).getCanonicalFile();
            File parent = f.getParentFile();
            if (new File(filesDir, "remote_media").getCanonicalFile().equals(parent)
                    || new File(filesDir, ChatAttachmentMedia.MEDIA_DIR_NAME).getCanonicalFile().equals(parent)) {
                return f.isFile() ? f : null;
            }
        } catch (IOException | SecurityException ignored) {}
        return null;
    }

    private static View attachment(Context c, DualSpeedMessage m, RemoteCodexChat.Attachment file,
                                   ThemeManager t, TimelineCallbacks cb) {
        String name = file.name.isEmpty() ? file.badgeLabel() : file.name;
        LinearLayout panel = column(c);
        panel.setContentDescription((file.isImage() ? "查看原图 " : "打开附件 ") + name);
        if (file.isImage()) {
            ImageView preview = icon(c, MonoIcons.Icon.IMAGE, 36, t.textSecondary);
            preview.setBackground(rounded(c, t.inputBg, 10));
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            preview.setClipToOutline(true);
            int width = dp(c, 320), height = dp(c, 184);
            panel.addView(preview, MATCH, height);
            AppExecutors.runIo(() -> {
                File source = localMedia(c.getFilesDir(), file.localPath);
                if (source == null) {
                    RemoteAttachmentStore store = new RemoteAttachmentStore(c);
                    if (!file.mediaToken.isEmpty()) {
                        source = store.getCachedMediaFile(file.mediaToken);
                    }
                    if (source == null && !file.attachmentId.isEmpty()) {
                        source = store.getCachedMediaFile("room-att:" + file.attachmentId);
                    }
                    if (source == null && !file.remoteUrl.isEmpty()) {
                        source = store.getCachedMediaFile("room-url:" + file.remoteUrl);
                    }
                    if (source == null && !file.sha256.isEmpty()) {
                        source = store.getCachedMediaFile("room-sha:" + file.sha256);
                    }
                }
                if (source != null) {
                    String path = source.getAbsolutePath();
                    AppExecutors.postMain(() -> ChatAttachmentMedia.loadThumbnailAsync(preview, path, width, height));
                }
            });
        }
        TextView caption = single(label(c, file.badgeLabel() + "   " + name, 13, t.accentTextHex(), t));
        caption.setMinimumHeight(dp(c, 48));
        panel.addView(caption);
        clickable(panel, v -> { if (cb != null) cb.onAttachmentPreviewRequested(m, file); });
        return panel;
    }

    private static LinearLayout card(Context c, ThemeManager t, String bg) {
        LinearLayout box = column(c);
        box.setPadding(dp(c, 12), dp(c, 10), dp(c, 12), dp(c, 10));
        box.setBackground(rounded(c, bg, t.cornerRadiusDp));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.setMargins(dp(c, 12), dp(c, 5), dp(c, 12), dp(c, 5));
        box.setLayoutParams(lp);
        return box;
    }

    static String category(String kind) {
        switch (safe(kind)) {
            case "decision": return "决定";
            case "deliverable": return "成果";
            case "blocker": return "受阻";
            case "reversal": return "纠正";
            case "disagreement": return "分歧";
            default: return "进展";
        }
    }

    /** Only an exact, unique match in the displayed conversation may supply a speaker.
     * A version-only jump or a summary containing a name is insufficient. */
    static DualSpeedMessage briefOriginal(String room, String briefRoom, List<DualSpeedMessage> messages, CatchupBullet target) {
        if (room == null || room.isEmpty() || !room.equals(briefRoom) || messages == null
                || target == null || target.targetMessageId.isEmpty()) return null;
        DualSpeedMessage source = resolveAnchor(messages, target);
        if (source == null || !room.equals(source.roomId)
                || (source.text.trim().isEmpty() && source.attachments.isEmpty())) return null;
        return source;
    }

    static String briefCategory(DualSpeedMessage source, CatchupBullet target) {
        return source == null || target == null ? "待核对" : category(target.kind);
    }

    // Show uncertainty next to the claim. A toast disappears before a reader
    // returning to the conversation can tell why this item was not verified.
    static String briefCaution(DualSpeedMessage source, List<DualSpeedMessage> page, CatchupBullet target) {
        if (source != null) return "";
        if (target != null && duplicateId(page, target.targetMessageId))
            return "有多条原话，暂时无法确认";
        return "当前记录里找不到对应原话，摘要未核实";
    }

    /** Only quote rows already visible to this room. A repeated id must never
     * make a single cached summary look like a decision by either speaker. */
    static String briefAlternatives(String room, String briefRoom, List<DualSpeedMessage> page, CatchupBullet target) {
        if (room == null || room.isEmpty() || !room.equals(briefRoom) || target == null
                || target.targetMessageId.isEmpty() || page == null) return "";
        int count = 0;
        List<String> excerpts = new ArrayList<>();
        for (DualSpeedMessage m : page) {
            if (m == null || !room.equals(m.roomId) || !target.targetMessageId.equals(m.id)
                    || (!target.targetVersionId.isEmpty() && !target.targetVersionId.equals(m.refVersionId))
                    || (!target.threadId.isEmpty() && !target.threadId.equals(m.threadId))
                    || m.text.trim().isEmpty()) continue;
            if (++count > 2) continue;
            String actor = speakerName(m);
            String cleanExcerpt = sanitizeCatchupSummaryText(m.text);
            excerpts.add((actor.isEmpty() ? "群成员" : clipText(actor, 12)) + "　"
                    + clipText(cleanExcerpt.isEmpty() ? m.text : cleanExcerpt, 44));
        }
        if (count < 2) return "";
        if (count > 2) excerpts.add("还有 " + (count - 2) + " 条，请查看群记录");
        return String.join("\n", excerpts);
    }

    static String briefSpeaker(String room, String briefRoom, List<DualSpeedMessage> messages, CatchupBullet target) {
        return speakerName(briefOriginal(room, briefRoom, messages, target));
    }

    private static String speakerName(DualSpeedMessage source) {
        if (source == null) return "";
        if (source.isAnonymousProtected()) {
            return resolveDisplaySenderName(source);
        }
        if (source.actor.isEmpty() || source.actor.equals(source.sessionId) || source.actor.equals(source.id)) {
            return "";
        }
        String cleaned = cleanHumanParticipantName(source.actor);
        String name = clipText(cleaned, 64);
        if (name.isEmpty()
                || name.matches("(?i)(?:[a-f0-9]{8}-[a-f0-9-]{27}|session-[a-f0-9-]{12,})")) return "";
        return name;
    }

    /** 极简消息长按/「···」主题化菜单（零裸 AlertDialog，替代底部易误触大操作卡）。 */
    private static void showMessageQuickActionsDialog(
            Context ctx,
            DualSpeedMessage m,
            ContextualActionCard card,
            ThemeManager t,
            TimelineCallbacks cb
    ) {
        if (ctx == null || m == null) return;
        Dialog dlg = new Dialog(ctx, t.isDark
                ? android.R.style.Theme_DeviceDefault_Dialog
                : android.R.style.Theme_DeviceDefault_Light_Dialog);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout sheet = column(ctx);
        sheet.setPadding(dp(ctx, 16), dp(ctx, 14), dp(ctx, 16), dp(ctx, 14));
        GradientDrawable sheetBg = new GradientDrawable();
        sheetBg.setCornerRadius(dp(ctx, 18));
        sheetBg.setColor(ThemeManager.parseColorSafe(t.surface, Color.WHITE));
        sheetBg.setStroke(Math.max(1, dp(ctx, 1) / 2), ThemeManager.parseColorSafe(t.borderStrong, Color.LTGRAY));
        sheet.setBackground(sheetBg);

        TextView titleView = label(ctx, resolveDisplaySenderName(m) + " · 消息操作", 14.5f, t.textPrimary, t);
        titleView.setTypeface(Typeface.DEFAULT_BOLD);
        titleView.setPadding(dp(ctx, 2), 0, dp(ctx, 2), dp(ctx, 8));
        sheet.addView(titleView);

        if (card != null && cb != null) {
            if (!card.primaryLabel.isEmpty()) {
                sheet.addView(buildQuickMenuRow(ctx, actionIcon(card.kind), card.primaryLabel, true, t, () -> {
                    dlg.dismiss();
                    cb.onContextualActionPrimary(card);
                }));
            }
            if (!card.secondaryLabel.isEmpty()) {
                sheet.addView(buildQuickMenuRow(ctx, MonoIcons.Icon.BOOKMARK, card.secondaryLabel, false, t, () -> {
                    dlg.dismiss();
                    cb.onContextualActionSecondary(card);
                }));
            }
        }
        if (!m.id.isEmpty() && cb != null) {
            sheet.addView(buildQuickMenuRow(ctx, MonoIcons.Icon.CHAT_BUBBLE, "引用回复", false, t, () -> {
                dlg.dismiss();
                cb.onInterjectThread(m.threadId, m.id, m.refVersionId);
            }));
        }
        if (!m.text.trim().isEmpty()) {
            sheet.addView(buildQuickMenuRow(ctx, MonoIcons.Icon.DOC, "复制正文", false, t, () -> {
                dlg.dismiss();
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("ShellMind Group Message", m.text));
                    Toast.makeText(ctx, "已复制到剪贴板", Toast.LENGTH_SHORT).show();
                }
            }));
        }
        TextView closeBtn = label(ctx, "取消", 13.5f, t.textSecondary, t);
        closeBtn.setGravity(Gravity.CENTER);
        closeBtn.setPadding(0, dp(ctx, 10), 0, dp(ctx, 2));
        clickable(closeBtn, v -> dlg.dismiss());
        sheet.addView(closeBtn, MATCH, WRAP);

        dlg.setContentView(sheet);
        dlg.setCanceledOnTouchOutside(true);
        try {
            dlg.show();
            Window win = dlg.getWindow();
            if (win != null) {
                win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                int screenW = ctx.getResources().getDisplayMetrics().widthPixels;
                win.setLayout(Math.min(dp(ctx, 360), Math.round(screenW * 0.86f)), WindowManager.LayoutParams.WRAP_CONTENT);
            }
        } catch (Throwable ignored) {}
    }

    private static LinearLayout buildQuickMenuRow(
            Context ctx,
            MonoIcons.Icon iconKind,
            String labelText,
            boolean accent,
            ThemeManager t,
            Runnable onClick
    ) {
        LinearLayout r = row(ctx);
        r.setPadding(dp(ctx, 12), dp(ctx, 11), dp(ctx, 12), dp(ctx, 11));
        r.setBackground(rounded(ctx, accent ? t.accentSoftHex() : t.inputBg, 12));
        r.addView(icon(ctx, iconKind, 18, accent ? t.accentTextHex() : t.textPrimary));
        TextView tv = label(ctx, labelText, 14, accent ? t.accentTextHex() : t.textPrimary, t);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPaddingRelative(dp(ctx, 10), 0, 0, 0);
        r.addView(tv, weight());
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(MATCH, WRAP);
        lp.topMargin = dp(ctx, 4);
        lp.bottomMargin = dp(ctx, 4);
        r.setLayoutParams(lp);
        clickable(r, v -> onClick.run());
        return r;
    }

    private static void renderRichBriefBody(
            Context c,
            LinearLayout richBodyHost,
            String rawSummary,
            ThemeManager t,
            View rowClickTarget
    ) {
        richBodyHost.removeAllViews();
        String normalized = normalizeCatchupMarkdownForRender(rawSummary);
        if (normalized.isEmpty()) return;
        MarkdownRenderer.renderInto(c, richBodyHost, normalized, t, 14f, t.textPrimary);
        if (rowClickTarget != null) {
            forwardClicksInBriefTree(richBodyHost, rowClickTarget);
        }
    }

    private static void forwardClicksInBriefTree(View v, View rowClickTarget) {
        if (v instanceof TextView) {
            ((TextView) v).setTextIsSelectable(false);
        }
        if (v instanceof android.view.ViewGroup) {
            android.view.ViewGroup vg = (android.view.ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                forwardClicksInBriefTree(vg.getChildAt(i), rowClickTarget);
            }
        }
    }

    public static LinearLayout renderCatchupBriefCard(Context c, CatchupBrief brief, ThemeManager theme, TimelineCallbacks cb) {
        return renderCatchupBriefCard(c, brief, theme, cb, null, null);
    }

    private static LinearLayout renderCatchupBriefCard(Context c, CatchupBrief brief, ThemeManager theme,
                                                         TimelineCallbacks cb, Map<CatchupBullet, BriefLabels> labels,
                                                         Map<CatchupBullet, View> rowViews) {
        ThemeManager t = theme != null ? theme : ThemeManager.load(c);
        LinearLayout box = card(c, t, t.accentSoftHex());
        if (brief == null || brief.bullets.isEmpty()) { box.setVisibility(GONE); return box; }
        LinearLayout head = row(c), body = column(c);
        TextView title = label(c, "离开后发生了什么", 15, t.accentTextHex(), t);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        head.addView(title, weight());
        TextView toggle = label(c, "收起", 13, t.accentTextHex(), t);
        toggle.setMinimumWidth(dp(c, 48));
        toggle.setGravity(Gravity.CENTER);
        clickable(toggle, v -> {
            boolean show = body.getVisibility() != VISIBLE;
            body.setVisibility(show ? VISIBLE : GONE);
            toggle.setText(show ? "收起" : "展开");
        });
        head.addView(toggle, WRAP, WRAP);
        box.addView(head);
        for (CatchupBullet b : brief.bullets) {
            if (body.getChildCount() == 3) break;
            if (b == null || b.text.isEmpty()) continue;
            LinearLayout line = row(c);
            TextView kind = label(c, briefCategory(null, b), 12, t.accentTextHex(), t);
            kind.setTypeface(Typeface.DEFAULT_BOLD);
            LinearLayout byline = column(c);
            byline.setPaddingRelative(0, 0, dp(c, 10), 0);
            byline.addView(kind, WRAP, WRAP);
            LinearLayout content = column(c);
            TextView reason = label(c, briefCaution(null, null, b), 12, t.amberTextHex(), t);
            reason.setTypeface(Typeface.DEFAULT_BOLD);
            content.addView(reason, MATCH, WRAP);

            String cleanBriefText = sanitizeCatchupSummaryText(b.text);
            String displayFallback = cleanBriefText.isEmpty() ? b.text : cleanBriefText;
            TextView text = label(c, displayFallback, 14, t.textPrimary, t);
            LinearLayout richBodyHost = column(c);
            if (labels == null) {
                text.setVisibility(GONE);
                renderRichBriefBody(c, richBodyHost, b.text, t, line);
                content.addView(richBodyHost, MATCH, WRAP);
                content.addView(text, MATCH, WRAP);
            } else {
                richBodyHost.setVisibility(GONE);
                content.addView(richBodyHost, MATCH, WRAP);
                content.addView(text, MATCH, WRAP);
                TextView speaker = single(label(c, "", 12, t.textSecondary, t));
                speaker.setMaxWidth(dp(c, 65));
                speaker.setVisibility(GONE);
                TextView extra = label(c, "未核实的摘要\n" + displayFallback, 13, t.textSecondary, t);
                extra.setVisibility(GONE);
                content.addView(extra, MATCH, WRAP);
                labels.put(b, new BriefLabels(c, t, kind, speaker, reason, text, richBodyHost, extra, b.text));
                if (rowViews != null) rowViews.put(b, line);
                byline.addView(speaker, WRAP, WRAP);
            }
            line.addView(byline, WRAP, WRAP);
            line.addView(content, weight());
            line.addView(icon(c, MonoIcons.Icon.CHEVRON_RIGHT, 16, t.accentTextHex()));
            clickable(line, v -> {
                BriefLabels bound = labels == null ? null : labels.get(b);
                if (bound != null && !bound.open()) return;
                if (cb != null) cb.onCatchupBulletSelected(b);
            });
            body.addView(line);
        }
        box.addView(body);
        if (body.getChildCount() == 0) box.setVisibility(GONE);
        return box;
    }

    /** A tap is pending until the host explicitly acknowledges it. Each space owns one ledger. */
    public static final class ApprovalLedger {
        private final Map<String, ApprovalDecision> submitted = new HashMap<>();
        private final Set<String> confirmed = new LinkedHashSet<>();

        public boolean submit(String id, ApprovalDecision decision) {
            if (safe(id).isEmpty() || decision == null || submitted.containsKey(id)) return false;
            submitted.put(id, decision);
            return true;
        }

        public void confirm(String id, ApprovalDecision decision) {
            if (safe(id).isEmpty() || decision == null || confirmed.contains(id)) return;
            submitted.put(id, decision);
            confirmed.add(id);
        }

        public void retry(String id) {
            if (!confirmed.contains(id)) submitted.remove(id);
        }

        public boolean locked(String id) { return submitted.containsKey(id); }

        public String receipt(String id) {
            if (!locked(id)) return "";
            if (!confirmed.contains(id)) return "等待处理回执";
            return submitted.get(id) == ApprovalDecision.ALLOW_ONCE ? "已允许本次" : "已拒绝";
        }
    }

    public static LinearLayout renderInlineApprovalCard(Context c, InlineApprovalRequest request,
                                                       ThemeManager theme, TimelineCallbacks cb) {
        return renderInlineApprovalCard(c, request, theme, cb, new ApprovalLedger());
    }

    public static LinearLayout renderInlineApprovalCard(Context c, InlineApprovalRequest request, ThemeManager theme,
                                                       TimelineCallbacks cb, ApprovalLedger ledger) {
        ThemeManager t = theme != null ? theme : ThemeManager.load(c);
        LinearLayout box = card(c, t, t.amberSoftHex());
        if (request == null || request.approvalId.isEmpty()) { box.setVisibility(GONE); return box; }
        String id = request.approvalId;
        TextView title = label(c, request.title.isEmpty() ? "需要你确认" : request.title, 16, t.textPrimary, t);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        box.addView(title);
        String impact = approvalImpact(request.actionKind);
        if (!impact.equals(request.title) && !impact.equals(request.summary)) {
            box.addView(label(c, impact, 14, t.amberTextHex(), t));
        }
        if (!request.summary.isEmpty()) box.addView(label(c, request.summary, 14, t.textPrimary, t));
        if (!request.commandPreview.isEmpty()) {
            HorizontalScrollView scroller = new HorizontalScrollView(c);
            TextView code = label(c, request.commandPreview, 14, t.textPrimary, t);
            code.setTypeface(Typeface.MONOSPACE);
            code.setTextIsSelectable(true);
            code.setPadding(dp(c, 10), dp(c, 10), dp(c, 10), dp(c, 10));
            scroller.setBackground(rounded(c, t.surface, 8));
            scroller.addView(code, WRAP, WRAP);
            TextView toggle = label(c, "收起操作原文", 13, t.accentTextHex(), t);
            clickable(toggle, v -> {
                boolean show = scroller.getVisibility() != VISIBLE;
                scroller.setVisibility(show ? VISIBLE : GONE);
                toggle.setText(show ? "收起操作原文" : "展开操作原文");
            });
            box.addView(toggle);
            box.addView(scroller);
        }
        LinearLayout actions = row(c);
        actions.setPadding(0, dp(c, 8), 0, 0);
        TextView receipt = label(c, ledger.receipt(id), 14, t.textSecondary, t);
        receipt.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        receipt.setMinimumHeight(dp(c, 48));
        receipt.setVisibility(ledger.locked(id) ? VISIBLE : GONE);
        actions.setVisibility(ledger.locked(id) ? GONE : VISIBLE);
        for (ApprovalDecision decision : ApprovalDecision.values()) {
            boolean allow = decision == ApprovalDecision.ALLOW_ONCE;
            TextView action = button(c, allow ? APPROVAL_ALLOW_ONCE_LABEL : APPROVAL_DENY_LABEL,
                    allow ? t.primaryBtnFg : t.textPrimary, allow ? t.primaryBtnBg : t.surface, t, v -> {
                        if (cb == null || !ledger.submit(id, decision)) return;
                        actions.setVisibility(GONE);
                        receipt.setText(ledger.receipt(id));
                        receipt.setVisibility(VISIBLE);
                        cb.onInlineApprovalDecided(request, decision);
                    });
            action.setEnabled(cb != null);
            actions.addView(action, weight());
            if (allow) actions.addView(new View(c), dp(c, 8), 1);
        }
        box.addView(actions);
        box.addView(receipt);
        return box;
    }

    /** Explain the effect to the owner. Keep the exact command preview and decision binding separate. */
    static String approvalImpact(String kind) {
        switch (safe(kind)) {
            case "system_settings_write": return "更改可能影响其他应用，请核对设置项和新值。";
            case "app_lifecycle_control": return "应用可能被中断，尚未保存的内容可能丢失。";
            case "destructive_file_op": return "文件可能无法恢复，请先核对文件名和位置。";
            case "system_privilege_op": return "这会影响系统或应用权限，请核对涉及的应用和权限。";
            case "external_control": return "内容可能发到其他应用或设备，请核对接收方和发送内容。";
            case "subshell_command": return "无法确定这项操作的全部影响。看不清用途时请选择拒绝。";
            default: return "请先核对操作内容和影响范围。";
        }
    }

    static MonoIcons.Icon actionIcon(String kind) {
        switch (safe(kind)) {
            case "delegate_desktop": return MonoIcons.Icon.MONITOR;
            case "save_memory": return MonoIcons.Icon.BOOKMARK;
            case "compare_versions": return MonoIcons.Icon.SPLIT_PANE;
            case "restore_snapshot": return MonoIcons.Icon.REFRESH;
            case "open_file": return MonoIcons.Icon.FILE;
            default: return MonoIcons.Icon.TOOLBOX;
        }
    }

    public static LinearLayout renderContextualActionCard(Context c, ContextualActionCard model,
                                                          ThemeManager theme, TimelineCallbacks cb) {
        ThemeManager t = theme != null ? theme : ThemeManager.load(c);
        LinearLayout box = card(c, t, t.surface);
        if (model == null || model.cardId.isEmpty()) { box.setVisibility(GONE); return box; }
        box.setElevation(dp(c, 2));
        LinearLayout header = row(c);
        header.addView(icon(c, actionIcon(model.kind), 20, t.accentTextHex()));
        TextView title = label(c, model.title, 15, t.textPrimary, t);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setPaddingRelative(dp(c, 8), 0, 0, 0);
        header.addView(title, weight());
        box.addView(header);
        if (!model.summary.isEmpty()) box.addView(label(c, model.summary, 14, t.textSecondary, t));
        String shortCardVer = formatHumanShortVersion(model.refVersionId);
        if (!shortCardVer.isEmpty()) box.addView(label(c, shortCardVer, 13, t.accentTextHex(), t));
        LinearLayout actions = row(c);
        if (!model.primaryLabel.isEmpty()) {
            actions.addView(button(c, model.primaryLabel, t.primaryBtnFg, t.primaryBtnBg, t, v -> {
                if (cb != null) cb.onContextualActionPrimary(model);
            }), weight());
        }
        if (!model.secondaryLabel.isEmpty()) {
            if (actions.getChildCount() > 0) actions.addView(new View(c), dp(c, 8), 1);
            actions.addView(button(c, model.secondaryLabel, t.textPrimary, t.inputBg, t, v -> {
                if (cb != null) cb.onContextualActionSecondary(model);
            }), weight());
        }
        if (actions.getChildCount() > 0) {
            actions.setPadding(0, dp(c, 10), 0, 0);
            box.addView(actions);
        }
        return box;
    }

    public static LinearLayout renderVersionLockedReplyBanner(Context c, VersionLockedReplyBanner banner,
                                                             ThemeManager theme, TimelineCallbacks cb) {
        ThemeManager t = theme != null ? theme : ThemeManager.load(c);
        LinearLayout bar = row(c);
        bar.setBackground(rounded(c, t.accentSoftHex(), 12));
        if (banner == null || !banner.isActive()) { bar.setVisibility(GONE); return bar; }
        String humanText = banner.humanBannerText();
        if (humanText.isEmpty()) { bar.setVisibility(GONE); return bar; }
        String caption = humanText + (banner.previewSnippet.isEmpty() ? "" : " · " + banner.previewSnippet);
        TextView anchor = single(label(c, caption, 13, t.accentTextHex(), t));
        anchor.setPaddingRelative(dp(c, 12), 0, 0, 0);
        anchor.setAccessibilityLiveRegion(ACCESSIBILITY_LIVE_REGION_POLITE);
        anchor.setContentDescription(caption + "，查看原文");
        clickable(anchor, v -> { if (cb != null) cb.onOriginalRequested(banner.refMessageId, banner.refVersionId); });
        bar.addView(anchor, weight());
        bar.addView(iconButton(c, MonoIcons.Icon.CLOSE, "取消引用", t.textSecondary,
                v -> { if (cb != null) cb.onCancelVersionLockedReply(); }));
        bar.setAlpha(0f);
        bar.setTranslationY(dp(c, 6));
        bar.animate().alpha(1f).translationY(0f).setDuration(150).start();
        return bar;
    }

    private static String clipText(String raw, int max) {
        String text = safe(raw).replaceAll("\\s+", " ");
        return text.codePointCount(0, text.length()) <= max ? text
                : text.substring(0, text.offsetByCodePoints(0, max - 1)) + "…";
    }

    private static String safe(String s) { return s == null ? "" : s.trim(); }
}
