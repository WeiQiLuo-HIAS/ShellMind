package io.github.shellmind;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Environment;
import android.provider.MediaStore;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * ShellMind（随身外骨骼）统一指令协调中枢 (CommandCoordinator)：
 * 同时服务 L0/L1 无抢焦悬浮窗与 L2 全景外骨骼台面：
 * 1. 第 0 层：<1ms 端侧 AC 自动机快反射直连拦截（0 云端耗时、自动快照支持 [↩ 撤回]）；
 * 2. 第 1 层：云端/外骨骼多步 Agent 循环（支持 10+ 模块化工具、敏感界面物理收束、中途 [✋ 插话纠偏] <sync-pulse> 注入、
 *    以及悬浮窗 [⏹ 急停] / 物理音量下键硬件急停断路器）。
 */
public class CommandCoordinator {

    public static final String FAILURE_APPROVAL_REQUIRED = "approval_required";
    public static final String FAILURE_HANDOFF_REQUIRED = "handoff_required";
    public static final String FAILURE_MODEL_RATE_LIMIT = "model_rate_limit";
    public static final String FAILURE_TOOL_TIMEOUT = "tool_timeout";
    public static final String FAILURE_PHONE_OFFLINE = "phone_offline";
    public static final String FAILURE_TOOL_FAILED = "tool_failed";
    public static final String FAILURE_INTERRUPTED = "interrupted";
    public static final String FAILURE_EMPTY_REPLY = "empty_reply";

    private static final ConcurrentHashMap<String, JSONArray> LATEST_WEB_SOURCES =
            new ConcurrentHashMap<>();

    static void recordLatestWebSources(String sessionId, JSONArray sources) {
        if (sources == null || sources.length() == 0) return;
        String key = (sessionId != null && !sessionId.trim().isEmpty()) ? sessionId.trim() : "_default";
        LATEST_WEB_SOURCES.put(key, sources);
        LATEST_WEB_SOURCES.put("_latest", sources);
    }

    public static JSONArray consumeLatestWebSources(String sessionId) {
        String key = (sessionId != null && !sessionId.trim().isEmpty()) ? sessionId.trim() : "_default";
        JSONArray res = LATEST_WEB_SOURCES.remove(key);
        if (res != null) {
            LATEST_WEB_SOURCES.remove("_latest");
            return res;
        }
        return LATEST_WEB_SOURCES.remove("_latest");
    }

    /**
     * 真死循环/停滞检测守卫 (StepLoopGuard)：
     * - 放宽硬上限至可配置大步数（默认 64 步），不腰斩 DeepSeek 等多步深度排查模型；
     * - 对每步工具调用（工具名 + 参数 + 输出前 160 字）生成稳定签名；
     * - 连续 3 步完全重复触发温和纠偏提醒，连续 5 步仍原地打转则熔断并转优雅收口，防烧钱且不误伤正常推进任务。
     */
    public static final class StepLoopGuard {
        public static final int DEFAULT_MAX_STEPS = ConfigManager.DEFAULT_AGENT_MAX_STEPS;
        public static final int STAGNATION_WARN_STREAK = 3;
        public static final int STAGNATION_STOP_STREAK = 5;
        public static final int OUTPUT_HEAD_LIMIT = 160;

        public static final String STAGNATION_WARN_PROMPT =
                "已检测到连续 3 步重复相同操作且无新进展，请更换排查方向，或直接向用户说明当前已确认的事实与卡点。";
        public static final String STAGNATION_STOP_SUMMARY_PROMPT =
                "连续多次重复相同操作仍无新进展，已暂停继续调用工具。请立即用大白话汇总目前查到的进展、已确认事实与卡点，方便用户决定下一步。";
        public static final String MAX_STEPS_SUMMARY_PROMPT =
                "已连续执行多步，请先停止调用工具，用大白话汇总目前查到的进展和结论，由用户决定是否继续。";

        public enum Decision {
            CONTINUE,
            WARN_AND_CONTINUE,
            STOP_STAGNANT,
            STOP_MAX_STEPS
        }

        public static final class ToolCallOutcome {
            public final String toolName;
            public final String argsJson;
            public final String outputText;

            public ToolCallOutcome(String toolName, String argsJson, String outputText) {
                this.toolName = toolName != null ? toolName.trim() : "";
                this.argsJson = argsJson != null ? argsJson.trim() : "";
                this.outputText = outputText != null ? outputText.trim() : "";
            }
        }

        private final int maxSteps;
        private int totalSteps = 0;
        private String lastStepSignature = "";
        private int consecutiveSameStreak = 0;

        public StepLoopGuard(int maxSteps) {
            this.maxSteps = Math.max(ConfigManager.MIN_AGENT_MAX_STEPS,
                    Math.min(ConfigManager.MAX_AGENT_MAX_STEPS, maxSteps > 0 ? maxSteps : DEFAULT_MAX_STEPS));
        }

        public int getMaxSteps() {
            return maxSteps;
        }

        public int getTotalSteps() {
            return totalSteps;
        }

        public int getConsecutiveSameStreak() {
            return consecutiveSameStreak;
        }

        public static String computeStepSignature(List<ToolCallOutcome> outcomes) {
            if (outcomes == null || outcomes.isEmpty()) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < outcomes.size(); i++) {
                ToolCallOutcome o = outcomes.get(i);
                if (o == null) continue;
                if (sb.length() > 0) sb.append("||");
                String normArgs = o.argsJson.replaceAll("\\s+", " ").trim();
                String normOut = o.outputText.replaceAll("\\s+", " ").trim();
                if (normOut.length() > OUTPUT_HEAD_LIMIT) {
                    int tailLen = Math.min(80, normOut.length() - OUTPUT_HEAD_LIMIT);
                    String head = normOut.substring(0, OUTPUT_HEAD_LIMIT);
                    String tail = tailLen > 0 ? normOut.substring(normOut.length() - tailLen) : "";
                    normOut = head + "#len=" + normOut.length() + "#tail=" + tail;
                }
                sb.append(o.toolName).append('#').append(normArgs).append('#').append(normOut);
            }
            return sb.toString();
        }

        public Decision recordStep(List<ToolCallOutcome> outcomes) {
            return recordStepSignature(computeStepSignature(outcomes));
        }

        public Decision recordStepSignature(String stepSignature) {
            totalSteps++;
            String sig = stepSignature != null ? stepSignature.trim() : "";
            if (!sig.isEmpty() && sig.equals(lastStepSignature)) {
                consecutiveSameStreak++;
            } else {
                lastStepSignature = sig;
                consecutiveSameStreak = sig.isEmpty() ? 0 : 1;
            }
            if (consecutiveSameStreak >= STAGNATION_STOP_STREAK) {
                return Decision.STOP_STAGNANT;
            }
            if (totalSteps >= maxSteps) {
                return Decision.STOP_MAX_STEPS;
            }
            if (consecutiveSameStreak == STAGNATION_WARN_STREAK) {
                return Decision.WARN_AND_CONTINUE;
            }
            return Decision.CONTINUE;
        }
    }

    public static class RealtimeApprovalRequest {
        public final String approvalId;
        public final String summary;
        public final String humanReason;
        public final String riskLevel;
        public final String stepReached;
        public final String requestId;
        public final String mobileSessionId;
        public final String originalPrompt;

        public RealtimeApprovalRequest(
                String approvalId,
                String summary,
                String humanReason,
                String riskLevel,
                String stepReached,
                String requestId,
                String mobileSessionId,
                String originalPrompt
        ) {
            this.approvalId = approvalId != null ? approvalId.trim() : "";
            this.summary = summary != null ? summary.trim() : "";
            this.humanReason = humanReason != null ? humanReason.trim() : "";
            this.riskLevel = riskLevel != null ? riskLevel.trim() : "";
            this.stepReached = stepReached != null ? stepReached.trim() : "";
            this.requestId = requestId != null ? requestId.trim() : "";
            this.mobileSessionId = mobileSessionId != null ? mobileSessionId.trim() : "";
            this.originalPrompt = originalPrompt != null ? originalPrompt.trim() : "";
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("approvalId", approvalId);
                obj.put("approvalSummary", summary);
                obj.put("summary", summary);
                obj.put("humanReason", humanReason);
                obj.put("riskLevel", riskLevel);
                obj.put("stepReached", stepReached);
                obj.put("requestId", requestId);
                obj.put("mobileSessionId", mobileSessionId);
                obj.put("originalPrompt", originalPrompt);
            } catch (Throwable ignored) {}
            return obj;
        }
    }

    public static String normalizeFailureKind(String rawKind, String approvalId, String handoffPackage) {
        String cleanApproval = approvalId != null ? approvalId.trim() : "";
        String cleanHandoff = handoffPackage != null ? handoffPackage.trim() : "";
        String k = rawKind != null ? rawKind.trim().toLowerCase(java.util.Locale.ROOT) : "";
        switch (k) {
            case FAILURE_APPROVAL_REQUIRED:
            case "permission_or_approval":
            case "approval":
            case "needs_approval":
                return FAILURE_APPROVAL_REQUIRED;
            case FAILURE_HANDOFF_REQUIRED:
            case "handoff_human":
            case "handoff":
            case "captcha_or_login":
            case "login_required":
                return FAILURE_HANDOFF_REQUIRED;
            case FAILURE_MODEL_RATE_LIMIT:
            case "rate_limit":
            case "quota_exceeded":
            case "429":
            case "model_error":
                return FAILURE_MODEL_RATE_LIMIT;
            case FAILURE_TOOL_TIMEOUT:
            case "timeout":
            case "timed_out":
            case "gateway_timeout":
                return FAILURE_TOOL_TIMEOUT;
            case FAILURE_PHONE_OFFLINE:
            case "offline":
            case "phone_disconnected":
            case "mobile_offline":
                return FAILURE_PHONE_OFFLINE;
            case FAILURE_TOOL_FAILED:
            case "desktop_error":
            case "desktop_dispatch_failed":
            case "exec_failed":
            case "error":
                return FAILURE_TOOL_FAILED;
            case FAILURE_INTERRUPTED:
            case "cancelled":
            case "canceled":
            case "aborted":
            case "stopped":
                return FAILURE_INTERRUPTED;
            case FAILURE_EMPTY_REPLY:
            case "empty":
            case "no_reply":
            case "blank_reply":
                return FAILURE_EMPTY_REPLY;
            default:
                if (!cleanApproval.isEmpty()) return FAILURE_APPROVAL_REQUIRED;
                if (!cleanHandoff.isEmpty()) return FAILURE_HANDOFF_REQUIRED;
                return FAILURE_TOOL_FAILED;
        }
    }

    public static boolean isWaitingHumanFailureKind(String failureKind, String approvalId) {
        String cleanApproval = approvalId != null ? approvalId.trim() : "";
        if (!cleanApproval.isEmpty()) return true;
        String norm = normalizeFailureKind(failureKind, cleanApproval, "");
        return FAILURE_HANDOFF_REQUIRED.equals(norm) || FAILURE_APPROVAL_REQUIRED.equals(norm);
    }

    public static List<String> rankRecoveryActionsForFailure(
            String failureKind, String approvalId, String handoffPackage) {
        String cleanApproval = approvalId != null ? approvalId.trim() : "";
        String cleanHandoff = handoffPackage != null ? handoffPackage.trim() : "";
        String norm = normalizeFailureKind(failureKind, cleanApproval, cleanHandoff);
        List<String> order = new ArrayList<>();
        if (FAILURE_APPROVAL_REQUIRED.equals(norm) || !cleanApproval.isEmpty()) {
            order.add("approve");
            if (!cleanApproval.isEmpty()) order.add("reject");
            order.add("local");
            order.add("handoff");
            order.add("flash");
            order.add("skip_app");
        } else if (FAILURE_HANDOFF_REQUIRED.equals(norm) || !cleanHandoff.isEmpty()) {
            order.add("handoff");
            order.add("local");
            order.add("approve");
            order.add("flash");
            order.add("skip_app");
        } else if (FAILURE_MODEL_RATE_LIMIT.equals(norm)
                || FAILURE_TOOL_TIMEOUT.equals(norm)
                || FAILURE_EMPTY_REPLY.equals(norm)
                || FAILURE_INTERRUPTED.equals(norm)) {
            order.add("flash");
            order.add("local");
            order.add("skip_app");
            order.add("approve");
            order.add("handoff");
        } else {
            // phone_offline | tool_failed
            order.add("local");
            order.add("skip_app");
            order.add("flash");
            order.add("approve");
            order.add("handoff");
        }
        return order;
    }

    public interface UiSink {
        void onUserTurn(String text);
        default void onUserTurn(String text, List<HarnessSessionStore.Attachment> attachments) {
            onUserTurn(text);
        }
        void onFastReflexHit(FastNluEngine.FastResult result);
        void onSystemNote(String note);
        void onThought(String thought);
        void onAssistantMessage(String markdown, String modelTag);
        void onToolAudit(boolean approved, String title, String detail);
        void onThemeUpdated();
        void onConfigUpdated();
        boolean requestHighRiskApproval(String purpose, String cmd, String expectedChange);
        void onBusyStateChanged(boolean busy);
        default void onCheckpoint(String pkg, String reason, String resumePrompt) {}
        default void onSessionTimelineReplaced() {}
        default void onContinuousVoiceNextTurnRequested() {}
        default void onDesktopProgressUpdate(String requestId, String stepText, boolean backgroundAppActive, String appName) {}
        default void onRealtimeApprovalRequest(RealtimeApprovalRequest req) {}
        default void onRealtimeApprovalResolved(String approvalId, boolean approved) {}
        default void onIncomingDesktopPairRequest(MobileCompanionServer.IncomingPairRequest req) {}
        default void onStructuredFailureCard(HarnessSessionStore.FailureMeta meta) {}
        default void onNeedAiSetupPrompt(String userText, String shortMsg) {
            onSystemNote(shortMsg);
        }
        default void onRemoteChannelHandoff(String message, String url, String channelLabel, String userPrompt) {}
        default void onEngineProgressState(boolean active, String actorLabel, String summary, String detail) {}
        default void onEngineQuestionsReceived(List<ExoRemoteClient.EngineQuestion> questions) {}
        default void onEngineChannelUsed(String channelUsed, boolean encrypted) {}
        default void onDesktopConnectionLost(String reason) {}
        default void onStreamStateChanged(String transportMode, String channelUsed, boolean fullDuplex) {}
        default void onStreamMirrorUpdated(ExoStreamHub.MirrorSnapshot mirror) {}
        default void onStreamAssistantDelta(
                String requestId, String actorLabel, String accumulatedText, String stageNote, JSONObject artifact) {}
        default void onStreamAssistantDone(
                String requestId, String actorLabel, String finalText, boolean ok, String error) {}
        default void onStreamDecisionRevoked(List<String> resolvedIds) {}
        default void onStreamControlAck(String action, boolean ok, String message, JSONObject raw) {}
        default boolean isDesktopOnlineCachedForRouting() { return false; }
        default void onAssistantMessageWithMemoryRefs(
                String markdown, String modelTag, List<ExoRemoteClient.MemoryRef> memoryRefs) {
            onAssistantMessage(markdown, modelTag);
        }
        default void onSurfaceAssembled(List<String> addedIds, List<String> dismissedIds, String reason) {}
        default void onOpenOrganDeckRequested() {}
        default void onOpenDeviceHealthRequested() {}
        default void onWorkspaceLayoutUpdated(WorkspaceLayoutConfig cfg, String highlightModuleId, String actionNote) {}
        default ScreenLayoutSpec getCurrentScreenLayoutSpec() { return null; }
        default String requestCredentialCard(String slot, String title, String presetProvider, String reason) {
            return "当前无交互界面，请打开 ShellMind 主台面进行安全配置。";
        }
        default android.app.Activity getHostActivity() {
            return UiLayoutInspector.getForegroundActivity();
        }
        default void onVaultDataUpdated(String scope) {}
        default HarnessV2Contracts.ApprovalDecision requestInlinePolicyApproval(
                HarnessV2Contracts.InlineApprovalRequest request,
                String purpose,
                String expectedChange
        ) {
            if (request == null) return HarnessV2Contracts.ApprovalDecision.DENY;
            boolean ok = requestHighRiskApproval(
                    purpose != null && !purpose.isEmpty() ? purpose : request.title,
                    request.commandPreview,
                    expectedChange != null && !expectedChange.isEmpty() ? expectedChange : request.summary);
            return ok ? HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE
                    : HarnessV2Contracts.ApprovalDecision.DENY;
        }
        default void onNaturalIntentCandidates(NaturalIntentBridge.IntentAnalysis analysis, String originalText) {}
        default void onMultiBrainTopicReady(LocalUtilityToolPack.MultiBrainTopicResult result) {}
    }

    /** 统一会话快照与本地实用工具缓存（供 F3 NaturalIntentBridge 与离线三句速览共用）。 */
    private static volatile List<HarnessV2Contracts.UnifiedSessionItem> unifiedSessionsSnapshot =
            Collections.emptyList();
    private static volatile HarnessV2Contracts.LocalViewState activeViewStateSnapshot = null;
    private static final LocalUtilityToolPack.UtilityState SHARED_UTILITY_STATE =
            new LocalUtilityToolPack.UtilityState();

    public static void updateUnifiedSessionsSnapshot(
            List<HarnessV2Contracts.UnifiedSessionItem> sessions,
            HarnessV2Contracts.LocalViewState activeViewState
    ) {
        unifiedSessionsSnapshot = sessions == null || sessions.isEmpty()
                ? Collections.emptyList()
                : Collections.unmodifiableList(new ArrayList<>(sessions));
        activeViewStateSnapshot = activeViewState;
    }

    public static List<HarnessV2Contracts.UnifiedSessionItem> getUnifiedSessionsSnapshot() {
        return unifiedSessionsSnapshot;
    }

    public static HarnessV2Contracts.LocalViewState getActiveViewStateSnapshot() {
        return activeViewStateSnapshot;
    }

    public static LocalUtilityToolPack.UtilityState getSharedUtilityState() {
        return SHARED_UTILITY_STATE;
    }

    /** F2 本地动作权限决策结果（封装标准档行内单次审批消费与完全访问直通）。 */
    static final class LocalActionPolicyGate {
        final boolean allowed;
        final AccessPolicyManager.PolicyVerdict verdict;
        final String approvalId;
        final String message;
        final boolean mainScreenOn;
        final boolean consumedApproval;

        LocalActionPolicyGate(
                boolean allowed,
                AccessPolicyManager.PolicyVerdict verdict,
                String approvalId,
                String message,
                boolean mainScreenOn,
                boolean consumedApproval
        ) {
            this.allowed = allowed;
            this.verdict = verdict == null ? AccessPolicyManager.PolicyVerdict.NEEDS_INLINE_APPROVAL : verdict;
            this.approvalId = approvalId == null ? "" : approvalId;
            this.message = message == null ? "" : message;
            this.mainScreenOn = mainScreenOn;
            this.consumedApproval = consumedApproval;
        }
    }

    /**
     * F2 正式接线入口：在本地高风险动作 / run_shell 执行前统一经由 {@link AccessPolicyManager} 评估。
     * - 完全访问模式开启且未触发纯本地隐私阻断时，直接放行不再弹窗；
     * - 标准模式高危操作生成行内审批单，待用户点选「允许本次 / 拒绝」后记录决策并按原工具/目标/限制一次性消费。
     */
    static LocalActionPolicyGate evaluateAndAuthorizeLocalAction(
            Context app,
            UiSink sink,
            String toolName,
            String commandOrTarget,
            boolean explicitLocalOnly,
            String purpose,
            String expectedChange
    ) {
        AccessPolicyManager.DecisionResult decision =
                AccessPolicyManager.evaluateLocalAction(app, toolName, commandOrTarget, explicitLocalOnly);
        if (decision.isBlockedPrivacy()) {
            return new LocalActionPolicyGate(false, decision.verdict, "", decision.reason,
                    decision.mainScreenOn, false);
        }
        if (decision.isAllowed()) {
            return new LocalActionPolicyGate(true, decision.verdict, "", decision.reason,
                    decision.mainScreenOn, false);
        }
        HarnessV2Contracts.InlineApprovalRequest req = decision.request;
        if (req == null || req.approvalId.isEmpty()) {
            return new LocalActionPolicyGate(false, AccessPolicyManager.PolicyVerdict.NEEDS_INLINE_APPROVAL,
                    "", "未能生成有效审批请求，已停止执行。", decision.mainScreenOn, false);
        }
        if (sink == null) {
            AccessPolicyManager.recordInlineDecision(req.approvalId, HarnessV2Contracts.ApprovalDecision.DENY);
            return new LocalActionPolicyGate(false, AccessPolicyManager.PolicyVerdict.NEEDS_INLINE_APPROVAL,
                    req.approvalId,
                    "高危命令已被拦截（需机主在界面当面确认；当前无前台确认界面）。",
                    decision.mainScreenOn, false);
        }
        HarnessV2Contracts.ApprovalDecision userChoice =
                sink.requestInlinePolicyApproval(req, purpose, expectedChange);
        if (userChoice == null) {
            userChoice = HarnessV2Contracts.ApprovalDecision.DENY;
        }
        if (AccessPolicyManager.getRecordedDecision(req.approvalId) == null) {
            AccessPolicyManager.recordInlineDecision(req.approvalId, userChoice);
        }
        if (userChoice != HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE) {
            return new LocalActionPolicyGate(false, AccessPolicyManager.PolicyVerdict.NEEDS_INLINE_APPROVAL,
                    req.approvalId, "高危命令已被拦截（机主已拒绝本次执行）。", decision.mainScreenOn, false);
        }
        boolean consumed = AccessPolicyManager.consumeApprovedOnce(
                req.approvalId, toolName, commandOrTarget, explicitLocalOnly);
        if (!consumed) {
            return new LocalActionPolicyGate(false, AccessPolicyManager.PolicyVerdict.NEEDS_INLINE_APPROVAL,
                    req.approvalId, "本次单次审批已失效、过期或参数不一致，已拦截执行。",
                    decision.mainScreenOn, false);
        }
        return new LocalActionPolicyGate(true, AccessPolicyManager.PolicyVerdict.NEEDS_INLINE_APPROVAL,
                req.approvalId, "已通过本次单次审批核验。", decision.mainScreenOn, true);
    }

    /** F3 自然语言意图分析正式入口（零斜杠、零强制 @ 语法）。 */
    static NaturalIntentBridge.IntentAnalysis analyzeNaturalIntentForTurn(
            Context app,
            String utterance,
            boolean desktopOnline,
            List<HarnessV2Contracts.UnifiedSessionItem> sessions,
            HarnessV2Contracts.LocalViewState previousViewState
    ) {
        return NaturalIntentBridge.analyzeUserUtterance(
                utterance,
                desktopOnline,
                sessions,
                AccessPolicyManager.getAccessMode(app),
                previousViewState
        );
    }

    static boolean hasAmbiguousIntentCandidates(NaturalIntentBridge.IntentAnalysis analysis) {
        if (analysis == null) return false;
        if (analysis.requiresRoomSelection && !analysis.candidateRooms.isEmpty()) {
            return true;
        }
        return analysis.requiresTargetSelection && !analysis.candidateSummaries.isEmpty();
    }

    static String formatCatchupBriefMarkdown(HarnessV2Contracts.CatchupBrief brief) {
        if (brief == null || brief.bullets.isEmpty()) {
            return "当前群聊没有新的未读进展可整理。";
        }
        StringBuilder sb = new StringBuilder();
        boolean offline = brief.source.startsWith("offline");
        sb.append(offline ? "按本机已缓存记录整理的群聊三句速览：\n\n" : "群聊三句速览：\n\n");
        for (int i = 0; i < brief.bullets.size(); i++) {
            HarnessV2Contracts.CatchupBullet b = brief.bullets.get(i);
            if (b == null || b.text.isEmpty()) continue;
            String kind = DualSpeedGroupTimelineView.category(b.kind);
            sb.append(i + 1).append(". 【").append(kind).append("】").append(b.text).append('\n');
        }
        return sb.toString().trim();
    }

    static String formatMultiBrainTopicReplyMarkdown(LocalUtilityToolPack.MultiBrainTopicResult res) {
        if (res == null) {
            return "暂时未能发起多脑讨论，请稍后重试。";
        }
        StringBuilder sb = new StringBuilder();
        if (res.ok) {
            sb.append(res.message).append('\n');
            if (!res.title.isEmpty()) {
                sb.append("议题名称：").append(res.title).append('\n');
            }
            if (!res.roomId.isEmpty()) {
                sb.append("议题编号：").append(res.roomId).append('\n');
            } else if (!res.topicId.isEmpty()) {
                sb.append("议题编号：").append(res.topicId).append('\n');
            }
            if (!res.openEntry.isEmpty()) {
                sb.append("查看入口：").append(res.openEntry).append('\n');
            }
            if (!res.openUrl.isEmpty() && !res.openEntry.contains(res.openUrl)) {
                sb.append("议题地址：").append(res.openUrl).append('\n');
            }
            if (!res.nextStepHint.isEmpty()) {
                sb.append(res.nextStepHint);
            }
            return sb.toString().trim();
        }
        sb.append(res.message.isEmpty() ? "当前仅手机单脑在线，暂无法拉起多台电脑助手参与讨论。" : res.message);
        if (!res.nextStepHint.isEmpty()) {
            sb.append('\n').append(res.nextStepHint);
        }
        return sb.toString().trim();
    }

    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final long CONTINUOUS_ECHO_GUARD_MS = 350L;
    private static final int MAX_DELIVERED_REQUEST_IDS = 200;
    private static volatile Runnable pendingContinuousTurnRunnable;
    private static volatile UiSink activeSink;
    private static final int TURN_MODE_NONE = 0;
    private static final int TURN_MODE_LOCAL = 1;
    private static final int TURN_MODE_DESKTOP = 2;

    private static final AtomicBoolean agentLoopRunning = new AtomicBoolean(false);
    private static volatile String activeRunningSessionId = null;
    private static volatile int activeTurnMode = TURN_MODE_NONE;
    private static volatile Thread activeTurnThread = null;
    private static volatile String activeDesktopHostId = "";
    private static volatile String activeDesktopAgentId = "";
    private static volatile String activeDesktopSessionId = "";
    private static volatile String activeDesktopWorkspaceDir = "";
    private static volatile boolean emergencyStopRequested = false;
    private static final JSONArray SESSION_HISTORY = new JSONArray();
    private static volatile String loadedSessionId = null;
    private static volatile boolean sessionLoadedFromDisk = false;

    public interface DesktopReplyListener {
        void onDesktopReply(
                String requestId,
                String mobileSessionId,
                boolean ok,
                String replyMarkdown,
                String modelTag
        );
    }

    private static final class PendingDesktopTurn {
        final String requestId;
        final String sessionId;
        final String userPrompt;
        final String modelTag;
        final boolean fromVoiceWake;
        final boolean fromFailover;
        final String failoverReason;
        final boolean escalateToMainBrain;
        final boolean appendAudioNoteIfNeeded;

        PendingDesktopTurn(
                String requestId,
                String sessionId,
                String userPrompt,
                String modelTag,
                boolean fromVoiceWake,
                boolean fromFailover,
                String failoverReason,
                boolean escalateToMainBrain,
                boolean appendAudioNoteIfNeeded
        ) {
            this.requestId = requestId;
            this.sessionId = sessionId;
            this.userPrompt = userPrompt;
            this.modelTag = modelTag;
            this.fromVoiceWake = fromVoiceWake;
            this.fromFailover = fromFailover;
            this.failoverReason = failoverReason;
            this.escalateToMainBrain = escalateToMainBrain;
            this.appendAudioNoteIfNeeded = appendAudioNoteIfNeeded;
        }
    }

    private static final ConcurrentHashMap<String, PendingDesktopTurn> PENDING_DESKTOP_TURNS =
            new ConcurrentHashMap<>();
    private static final Set<String> DELIVERED_REQUEST_IDS =
            Collections.synchronizedSet(new LinkedHashSet<>());
    private static final ConcurrentHashMap<String, DesktopReplyListener> DESKTOP_REPLY_LISTENERS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, RealtimeApprovalRequest> ACTIVE_APPROVAL_REQUESTS =
            new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<String, ExoRemoteClient.EngineQuestion> PENDING_REMOTE_QUESTIONS =
            new ConcurrentHashMap<>();
    private static final String PREF_PENDING_REMOTE_DECISIONS = "exo_pending_remote_decisions_v1";

    public static final class NotificationPostResult {
        public final boolean posted;
        public final String reason;

        public NotificationPostResult(boolean posted, String reason) {
            this.posted = posted;
            this.reason = reason != null ? reason.trim() : "";
        }
    }

    public static final class DecisionPushReport {
        public final boolean persistedInInbox;
        public final boolean notificationPosted;
        public final String notificationReason;
        public final boolean openedByUser;
        public final boolean resolved;
        public final int questionCount;
        public final int resolvedRevokedCount;
        public final List<String> questionIds;
        public final boolean uiVisible;

        public DecisionPushReport(
                boolean persistedInInbox,
                boolean notificationPosted,
                String notificationReason,
                boolean openedByUser,
                boolean resolved,
                int questionCount,
                int resolvedRevokedCount,
                List<String> questionIds,
                boolean uiVisible
        ) {
            this.persistedInInbox = persistedInInbox;
            this.notificationPosted = notificationPosted;
            this.notificationReason = notificationReason != null ? notificationReason.trim() : "";
            this.openedByUser = openedByUser;
            this.resolved = resolved;
            this.questionCount = Math.max(0, questionCount);
            this.resolvedRevokedCount = Math.max(0, resolvedRevokedCount);
            this.questionIds = questionIds != null
                    ? Collections.unmodifiableList(new ArrayList<>(questionIds))
                    : Collections.emptyList();
            this.uiVisible = uiVisible;
        }

        public JSONObject toResultJson() {
            JSONObject out = new JSONObject();
            try {
                out.put("persistedInInbox", persistedInInbox);
                out.put("notificationPosted", notificationPosted);
                if (!notificationReason.isEmpty()) {
                    out.put("notificationReason", notificationReason);
                }
                out.put("openedByUser", openedByUser);
                out.put("resolved", resolved);
                out.put("questionCount", questionCount);
                out.put("resolvedRevokedCount", resolvedRevokedCount);
                JSONArray arr = new JSONArray();
                for (String qid : questionIds) arr.put(qid);
                out.put("questionIds", arr);
                out.put("uiVisible", uiVisible);
            } catch (Throwable ignored) {}
            return out;
        }
    }

    public static List<ExoRemoteClient.EngineQuestion> getPendingRemoteQuestions() {
        return getPendingRemoteQuestions(null);
    }

    public static List<ExoRemoteClient.EngineQuestion> getPendingRemoteQuestions(Context ctx) {
        if (ctx != null && PENDING_REMOTE_QUESTIONS.isEmpty()) {
            loadPendingRemoteQuestionsFromDisk(ctx);
        }
        return new ArrayList<>(PENDING_REMOTE_QUESTIONS.values());
    }

    public static void removePendingRemoteQuestion(String questionId) {
        removePendingRemoteQuestion(null, questionId);
    }

    public static void removePendingRemoteQuestion(Context ctx, String questionId) {
        if (questionId == null || questionId.trim().isEmpty()) return;
        PENDING_REMOTE_QUESTIONS.remove(questionId.trim());
        if (ctx != null) {
            persistPendingRemoteQuestionsToDisk(ctx);
        }
    }

    static void clearPendingRemoteQuestionsForTest(Context ctx) {
        PENDING_REMOTE_QUESTIONS.clear();
        if (ctx != null) {
            persistPendingRemoteQuestionsToDisk(ctx);
        }
    }

    private static void persistPendingRemoteQuestionsToDisk(Context ctx) {
        if (ctx == null) return;
        try {
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            android.content.SharedPreferences sp = ConfigManager.prefs(app);
            if (sp == null) return;
            JSONArray arr = new JSONArray();
            for (ExoRemoteClient.EngineQuestion q : PENDING_REMOTE_QUESTIONS.values()) {
                if (q == null || q.questionId.isEmpty()) continue;
                JSONObject o = new JSONObject();
                o.put("questionId", q.questionId);
                o.put("title", q.title);
                o.put("detail", q.detail);
                o.put("hostName", q.hostName);
                o.put("workspaceDir", q.workspaceDir);
                o.put("sourceHostId", q.sourceHostId);
                o.put("artifactVersion", q.artifactVersion);
                JSONArray opts = new JSONArray();
                for (String opt : q.options) opts.put(opt);
                o.put("options", opts);
                arr.put(o);
            }
            sp.edit().putString(PREF_PENDING_REMOTE_DECISIONS, arr.toString()).apply();
        } catch (Throwable ignored) {}
    }

    private static void loadPendingRemoteQuestionsFromDisk(Context ctx) {
        if (ctx == null) return;
        try {
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            android.content.SharedPreferences sp = ConfigManager.prefs(app);
            if (sp == null) return;
            String raw = sp.getString(PREF_PENDING_REMOTE_DECISIONS, "").trim();
            if (raw.isEmpty()) return;
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String qid = o.optString("questionId", "").trim();
                if (qid.isEmpty()) continue;
                List<String> opts = new ArrayList<>();
                JSONArray oa = o.optJSONArray("options");
                if (oa != null) {
                    for (int j = 0; j < oa.length(); j++) {
                        String s = oa.optString(j, "").trim();
                        if (!s.isEmpty()) opts.add(s);
                    }
                }
                if (opts.isEmpty()) {
                    opts.add("同意继续");
                    opts.add("暂不执行");
                }
                PENDING_REMOTE_QUESTIONS.putIfAbsent(qid, new ExoRemoteClient.EngineQuestion(
                        qid, o.optString("title", ""), o.optString("detail", ""),
                        o.optString("hostName", "电脑端"), opts, o.optString("artifactVersion", ""),
                        o.optString("sourceHostId", ""), o.optString("workspaceDir", "")));
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 兼容旧签名的远程待拍板推送入口。
     */
    public static boolean notifyRemoteDecisionPush(
            Context ctx,
            List<ExoRemoteClient.EngineQuestion> questions,
            List<String> resolvedIds
    ) {
        DecisionPushReport r = notifyRemoteDecisionPushDetailed(ctx, questions, resolvedIds);
        return r.persistedInInbox || r.resolvedRevokedCount > 0;
    }

    /**
     * A5 诚实区分入库、通知展示与用户查看/拍板状态的远程待拍板推送入口：
     * - persistedInInbox: 仅当至少有 1 条有效待办写入待办库并落盘才为 true（空列表/仅撤销 ID 诚实报 false）；
     * - notificationPosted: 仅当 NotificationManager 真实成功发出通知才为 true（无权限/通知关闭/空/仅撤销诚实报 false + notificationReason）；
     * - openedByUser / resolved: 推送当下固定诚实为 false，绝不虚报用户已读或已解决。
     */
    public static DecisionPushReport notifyRemoteDecisionPushDetailed(
            Context ctx,
            List<ExoRemoteClient.EngineQuestion> questions,
            List<String> resolvedIds
    ) {
        Context app = ctx != null
                ? (ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx)
                : null;
        int revokedCount = 0;
        if (resolvedIds != null && !resolvedIds.isEmpty()) {
            for (String rid : resolvedIds) {
                String clean = rid != null ? rid.trim() : "";
                if (clean.isEmpty()) continue;
                revokedCount++;
                PENDING_REMOTE_QUESTIONS.remove(clean);
                if (app != null) {
                    ExoNotificationSync.cancelApprovalNotification(app, clean);
                    dismissApprovalAlert(app, clean, true);
                }
            }
        }
        List<ExoRemoteClient.EngineQuestion> validList = new ArrayList<>();
        List<String> validIds = new ArrayList<>();
        boolean anyPosted = false;
        String lastNotifReason = "";
        int newInsertedCount = 0;
        if (questions != null) {
            for (ExoRemoteClient.EngineQuestion q : questions) {
                if (q == null || q.questionId.isEmpty()) continue;
                boolean isNew = PENDING_REMOTE_QUESTIONS.put(q.questionId, q) == null;
                validList.add(q);
                validIds.add(q.questionId);
                if (isNew) {
                    newInsertedCount++;
                    String title = !q.hostName.isEmpty()
                            ? ("电脑待拍板 · " + q.hostName)
                            : "电脑端任务待你拍板";
                    String detail = !q.title.isEmpty()
                            ? q.title
                            : (!q.detail.isEmpty() ? q.detail : "点此打开 ShellMind 快速放行");
                    NotificationPostResult npr = postUrgentDesktopNotificationDetailed(app, q.questionId, title, detail);
                    if (npr.posted) {
                        anyPosted = true;
                    } else if (lastNotifReason.isEmpty() && !npr.reason.isEmpty()) {
                        lastNotifReason = npr.reason;
                    }
                }
            }
        }
        if (app != null && (!validList.isEmpty() || revokedCount > 0)) {
            persistPendingRemoteQuestionsToDisk(app);
        }
        UiSink sink = activeSink;
        if (sink != null && !validList.isEmpty()) {
            sink.onEngineQuestionsReceived(validList);
        }

        boolean persistedInInbox = !validList.isEmpty();
        boolean notifPosted = persistedInInbox && anyPosted;
        String notifReason = "";
        if (!notifPosted) {
            if (validList.isEmpty()) {
                notifReason = revokedCount > 0 ? "resolve_only" : "empty_questions";
            } else if (newInsertedCount == 0) {
                notifReason = "duplicate_already_in_inbox";
            } else if (!lastNotifReason.isEmpty()) {
                notifReason = lastNotifReason;
            } else {
                notifReason = "notification_not_posted";
            }
        }
        return new DecisionPushReport(
                persistedInInbox,
                notifPosted,
                notifReason,
                false,
                false,
                validList.size(),
                revokedCount,
                validIds,
                MainActivity.isActivityVisible()
        );
    }

    public static List<RealtimeApprovalRequest> getActiveApprovalRequests() {
        return new ArrayList<>(ACTIVE_APPROVAL_REQUESTS.values());
    }

    public static RealtimeApprovalRequest getActiveApprovalRequest(String approvalId) {
        if (approvalId == null || approvalId.trim().isEmpty()) return null;
        return ACTIVE_APPROVAL_REQUESTS.get(approvalId.trim());
    }

    public static void dismissApprovalAlert(Context ctx, String approvalId, boolean approved) {
        String cleanId = approvalId != null ? approvalId.trim() : "";
        if (cleanId.isEmpty()) return;
        ACTIVE_APPROVAL_REQUESTS.remove(cleanId);
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            cancelUrgentApprovalNotification(app, cleanId);
            OverlayHudManager.clearExoApproval(app, cleanId);
        }
        UiSink sink = activeSink;
        if (sink != null) {
            sink.onRealtimeApprovalResolved(cleanId, approved);
        }
    }

    public static boolean isDesktopRequestDelivered(String requestId) {
        if (requestId == null || requestId.trim().isEmpty()) return false;
        synchronized (DELIVERED_REQUEST_IDS) {
            return DELIVERED_REQUEST_IDS.contains(requestId.trim());
        }
    }

    /**
     * 原子抢占同一 requestId 的最终回复渲染权（同步 HTTP 直出 / /companion/reply 推送 / /remote/replies 轮询共用），
     * 确保同一 requestId 在对话时间线中仅允许渲染一条最终回复气泡。
     */
    public static boolean tryClaimDesktopRequestDelivery(String requestId) {
        if (requestId == null || requestId.trim().isEmpty()) return true;
        String cleanReqId = requestId.trim();
        synchronized (DELIVERED_REQUEST_IDS) {
            if (!DELIVERED_REQUEST_IDS.add(cleanReqId)) {
                return false;
            }
            while (DELIVERED_REQUEST_IDS.size() > MAX_DELIVERED_REQUEST_IDS) {
                Iterator<String> it = DELIVERED_REQUEST_IDS.iterator();
                if (it.hasNext()) {
                    it.next();
                    it.remove();
                } else {
                    break;
                }
            }
            return true;
        }
    }

    static void resetDeliveredRequestIdsForTest() {
        synchronized (DELIVERED_REQUEST_IDS) {
            DELIVERED_REQUEST_IDS.clear();
        }
        PENDING_DESKTOP_TURNS.clear();
        DESKTOP_REPLY_LISTENERS.clear();
    }

    public static void registerDesktopReplyListener(String requestId, DesktopReplyListener listener) {
        if (requestId == null || requestId.trim().isEmpty()) return;
        String key = requestId.trim();
        if (listener == null) {
            DESKTOP_REPLY_LISTENERS.remove(key);
        } else {
            DESKTOP_REPLY_LISTENERS.put(key, listener);
        }
    }

    public static void unregisterDesktopReplyListener(String requestId) {
        if (requestId == null || requestId.trim().isEmpty()) return;
        DESKTOP_REPLY_LISTENERS.remove(requestId.trim());
    }

    public static void attachSink(UiSink sink) {
        activeSink = sink;
    }

    public static void detachSink(UiSink sink) {
        if (activeSink == sink) activeSink = null;
    }

    public static void notifyConfigUpdated() {
        UiSink s = activeSink;
        if (s != null) s.onConfigUpdated();
    }

    public static void notifyStreamStateChanged(String transportMode, String channelUsed, boolean fullDuplex) {
        UiSink s = activeSink;
        if (s != null) s.onStreamStateChanged(transportMode, channelUsed, fullDuplex);
    }

    public static void notifyStreamMirrorUpdated(ExoStreamHub.MirrorSnapshot mirror) {
        UiSink s = activeSink;
        if (s != null && mirror != null) s.onStreamMirrorUpdated(mirror);
    }

    public static void notifyStreamAssistantDelta(
            String requestId, String actorLabel, String accumulatedText, String stageNote, JSONObject artifact) {
        UiSink s = activeSink;
        if (s != null) s.onStreamAssistantDelta(requestId, actorLabel, accumulatedText, stageNote, artifact);
    }

    public static void notifyStreamAssistantDone(
            String requestId, String actorLabel, String finalText, boolean ok, String error) {
        UiSink s = activeSink;
        if (s != null) s.onStreamAssistantDone(requestId, actorLabel, finalText, ok, error);
    }

    public static void notifyStreamDecisionRevoked(List<String> resolvedIds) {
        UiSink s = activeSink;
        if (s != null && resolvedIds != null && !resolvedIds.isEmpty()) {
            s.onStreamDecisionRevoked(resolvedIds);
        }
    }

    public static void notifyStreamControlAck(String action, boolean ok, String message, JSONObject raw) {
        UiSink s = activeSink;
        if (s != null) s.onStreamControlAck(action, ok, message, raw);
    }

    // ==================== 异步排队回复闭环（QueuedReplyTracker）与迟到补帧兜底 ====================

    static final long QUEUED_TRACK_MAX_WINDOW_MS = 300_000L;
    static final long QUEUED_TRACK_FAST_POLL_MS = 3_000L;
    static final long QUEUED_TRACK_SLOW_POLL_MS = 6_000L;
    static final long QUEUED_TRACK_PUSH_BACKED_POLL_MS = 15_000L;
    private static final long QUEUED_TRACK_FAST_PHASE_MS = 30_000L;

    static final class QueuedReplyPollResult {
        final boolean completed;
        final boolean failed;
        final String reply;
        final String error;
        final String state;

        QueuedReplyPollResult(boolean completed, boolean failed, String reply, String error, String state) {
            this.completed = completed;
            this.failed = failed;
            this.reply = reply == null ? "" : reply.trim();
            this.error = error == null ? "" : error.trim();
            this.state = state == null ? "" : state.trim();
        }

        static QueuedReplyPollResult pending(String state) {
            return new QueuedReplyPollResult(false, false, "", "", state);
        }

        static QueuedReplyPollResult completed(String reply, String state) {
            return new QueuedReplyPollResult(true, false, reply, "", state);
        }

        static QueuedReplyPollResult failed(String error, String state) {
            return new QueuedReplyPollResult(false, true, "", error, state);
        }
    }

    interface QueuedReceiptFetcher {
        QueuedReplyPollResult fetch(
                String targetHostId,
                String targetSessionId,
                String workspaceDir,
                String requestId,
                String deliveryId
        );
    }

    interface QueuedReplyCallback {
        void onReplyArrived(String replyText, String state);
        void onFailed(String errorText);
        default void onExpired() {}
    }

    interface SessionPushRegistrar {
        void register(ExoStreamHub.SessionUpdateListener listener);
        void unregister(ExoStreamHub.SessionUpdateListener listener);
        boolean isPushActive();
    }

    private static final ExecutorService QUEUED_TRACKER_POOL = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "sm-queued-reply-tracker");
        t.setDaemon(true);
        return t;
    });

    private static final ConcurrentHashMap<String, QueuedReplyTracker> ACTIVE_QUEUED_TRACKERS =
            new ConcurrentHashMap<>();
    private static final Set<String> DELIVERED_ASYNC_REPLY_KEYS = ConcurrentHashMap.newKeySet();

    static boolean markAsyncReplyDelivered(String key) {
        String clean = key == null ? "" : key.trim();
        if (clean.isEmpty()) return true;
        if (DELIVERED_ASYNC_REPLY_KEYS.size() > 256) {
            DELIVERED_ASYNC_REPLY_KEYS.clear();
        }
        return DELIVERED_ASYNC_REPLY_KEYS.add(clean);
    }

    static QueuedReplyPollResult parseQueuedReceiptResponse(
            JSONObject data,
            String expectedRequestId,
            String expectedDeliveryId
    ) {
        if (data == null || !data.optBoolean("ok", false)) {
            return QueuedReplyPollResult.pending("unavailable");
        }
        String expReq = expectedRequestId == null ? "" : expectedRequestId.trim();
        String expDel = expectedDeliveryId == null ? "" : expectedDeliveryId.trim();
        String respReq = data.optString("requestId", "").trim();
        String respDel = data.optString("deliveryId", "").trim();
        if (!expReq.isEmpty() && !respReq.isEmpty() && !expReq.equals(respReq)) {
            return QueuedReplyPollResult.pending("mismatch_request");
        }
        if (!expDel.isEmpty() && !respDel.isEmpty() && !expDel.equals(respDel)) {
            return QueuedReplyPollResult.pending("mismatch_delivery");
        }
        String state = data.optString("state", data.optString("deliveryStatus", "")).trim().toLowerCase(Locale.ROOT);
        boolean partial = data.optBoolean("partial", false);
        String reply = data.optString("reply", "").trim();
        if ("failed".equals(state) || "rejected".equals(state)) {
            String err = data.optString("error", "").trim();
            return QueuedReplyPollResult.failed(err.isEmpty() ? "电脑未能完成排队请求" : err, state);
        }
        boolean completed = !partial && !reply.isEmpty()
                && ("replied".equals(state) || data.optBoolean("completed", false));
        if (completed) {
            return QueuedReplyPollResult.completed(reply, !state.isEmpty() ? state : "replied");
        }
        return QueuedReplyPollResult.pending(state);
    }

    /**
     * 主台面异步 queued 回复有界跟踪器：
     * - 监听 ExoStreamHub.SessionUpdateListener 实时推送信号，收到匹配更新即刻唤醒核对；
     * - 无推送时按有界短轮询兜底（前 30s 每 3s，之后每 6s；推送活跃时放慢至 15s），上限 5 分钟；
     * - 收到正式回复后幂等回调并自动注销监听器，杜绝线程与监听器泄漏。
     */
    static final class QueuedReplyTracker {
        final String trackingKey;
        final String targetHostId;
        final String targetSessionId;
        final String workspaceDir;
        final String requestId;
        final String deliveryId;

        private final long maxTrackWindowMs;
        private final long fastPollMs;
        private final long slowPollMs;
        private final long pushBackedPollMs;
        private final SessionPushRegistrar pushRegistrar;
        private final QueuedReceiptFetcher fetcher;
        private final QueuedReplyCallback callback;
        private final ExecutorService executor;

        private final Object wakeLock = new Object();
        private final AtomicBoolean started = new AtomicBoolean(false);
        private final AtomicBoolean finished = new AtomicBoolean(false);
        private volatile boolean wakePending = false;
        private volatile String directArrivedReply = "";
        private volatile boolean directFailed = false;
        private volatile String directError = "";
        private volatile ExoStreamHub.SessionUpdateListener registeredListener;

        QueuedReplyTracker(
                String targetHostId,
                String targetSessionId,
                String workspaceDir,
                String requestId,
                String deliveryId,
                long maxTrackWindowMs,
                long fastPollMs,
                long slowPollMs,
                long pushBackedPollMs,
                SessionPushRegistrar pushRegistrar,
                QueuedReceiptFetcher fetcher,
                QueuedReplyCallback callback,
                ExecutorService executor
        ) {
            this.targetHostId = targetHostId == null ? "" : targetHostId.trim();
            this.targetSessionId = targetSessionId == null ? "" : targetSessionId.trim();
            this.workspaceDir = workspaceDir == null ? "" : workspaceDir.trim();
            this.requestId = requestId == null ? "" : requestId.trim();
            this.deliveryId = deliveryId == null ? "" : deliveryId.trim();
            this.trackingKey = !this.deliveryId.isEmpty()
                    ? ("del:" + this.deliveryId)
                    : (!this.requestId.isEmpty() ? ("req:" + this.requestId) : ("sess:" + this.targetHostId + ":" + this.targetSessionId));
            this.maxTrackWindowMs = Math.max(200L, maxTrackWindowMs);
            this.fastPollMs = Math.max(50L, fastPollMs);
            this.slowPollMs = Math.max(this.fastPollMs, slowPollMs);
            this.pushBackedPollMs = Math.max(this.slowPollMs, pushBackedPollMs);
            this.pushRegistrar = pushRegistrar;
            this.fetcher = fetcher;
            this.callback = callback;
            this.executor = executor != null ? executor : QUEUED_TRACKER_POOL;
        }

        boolean matchesUpdate(String hId, String sId, String delId, String reqId) {
            String cDel = delId == null ? "" : delId.trim();
            String cReq = reqId == null ? "" : reqId.trim();
            if (!cDel.isEmpty() && !deliveryId.isEmpty()) {
                return deliveryId.equals(cDel);
            }
            if (!cReq.isEmpty() && !requestId.isEmpty()) {
                return requestId.equals(cReq);
            }
            String cSid = sId == null ? "" : sId.trim();
            String cHost = hId == null ? "" : hId.trim();
            if (!cSid.isEmpty() && !targetSessionId.isEmpty() && targetSessionId.equals(cSid)) {
                return cHost.isEmpty() || targetHostId.isEmpty() || targetHostId.equals(cHost);
            }
            return false;
        }

        void start() {
            if (!started.compareAndSet(false, true)) return;
            ExoStreamHub.SessionUpdateListener listener = (hId, sId, delId, reqId, state) -> {
                if (finished.get()) return;
                if (matchesUpdate(hId, sId, delId, reqId)) {
                    nudgeNow();
                }
            };
            registeredListener = listener;
            if (pushRegistrar != null) {
                try { pushRegistrar.register(listener); } catch (Throwable ignored) {}
            }
            executor.execute(this::runLoop);
        }

        void nudgeNow() {
            synchronized (wakeLock) {
                wakePending = true;
                wakeLock.notifyAll();
            }
        }

        void deliverDirectOutcome(boolean ok, String reply, String error) {
            if (finished.get()) return;
            if (ok && reply != null && !reply.trim().isEmpty()) {
                directArrivedReply = reply.trim();
                nudgeNow();
            } else if (!ok) {
                directFailed = true;
                directError = error == null ? "" : error.trim();
                nudgeNow();
            }
        }

        void cancel() {
            if (finished.compareAndSet(false, true)) {
                cleanup();
                synchronized (wakeLock) {
                    wakeLock.notifyAll();
                }
            }
        }

        boolean isFinished() {
            return finished.get();
        }

        private void cleanup() {
            ExoStreamHub.SessionUpdateListener l = registeredListener;
            registeredListener = null;
            if (l != null && pushRegistrar != null) {
                try { pushRegistrar.unregister(l); } catch (Throwable ignored) {}
            }
            ACTIVE_QUEUED_TRACKERS.remove(trackingKey, this);
        }

        private void runLoop() {
            final long startedAt = System.currentTimeMillis();
            final long deadline = startedAt + maxTrackWindowMs;
            try {
                // 首次稍作等待或被推送立刻唤醒后再拉回执，避免刚 queued 0ms 就立刻空轮询一次
                waitForNextTick(Math.min(fastPollMs, maxTrackWindowMs));
                while (!finished.get() && !emergencyStopRequested) {
                    if (!directArrivedReply.isEmpty()) {
                        if (finished.compareAndSet(false, true)) {
                            cleanup();
                            if (callback != null) callback.onReplyArrived(directArrivedReply, "replied");
                        }
                        return;
                    }
                    if (directFailed) {
                        if (finished.compareAndSet(false, true)) {
                            cleanup();
                            if (callback != null) {
                                callback.onFailed(directError.isEmpty() ? "电脑未能完成排队请求" : directError);
                            }
                        }
                        return;
                    }
                    if (fetcher != null) {
                        QueuedReplyPollResult res = null;
                        try {
                            res = fetcher.fetch(targetHostId, targetSessionId, workspaceDir, requestId, deliveryId);
                        } catch (Throwable ignored) {}
                        if (res != null && res.completed && !res.reply.isEmpty()) {
                            if (finished.compareAndSet(false, true)) {
                                cleanup();
                                if (callback != null) callback.onReplyArrived(res.reply, res.state);
                            }
                            return;
                        }
                        if (res != null && res.failed) {
                            if (finished.compareAndSet(false, true)) {
                                cleanup();
                                if (callback != null) {
                                    callback.onFailed(res.error.isEmpty() ? "电脑未能完成排队请求" : res.error);
                                }
                            }
                            return;
                        }
                    }
                    long now = System.currentTimeMillis();
                    long remaining = deadline - now;
                    if (remaining <= 0L) break;
                    long elapsed = now - startedAt;
                    boolean pushActive = pushRegistrar != null && pushRegistrar.isPushActive();
                    long interval = pushActive
                            ? pushBackedPollMs
                            : (elapsed < QUEUED_TRACK_FAST_PHASE_MS ? fastPollMs : slowPollMs);
                    waitForNextTick(Math.min(interval, remaining));
                }
                if (finished.compareAndSet(false, true)) {
                    cleanup();
                    if (callback != null) callback.onExpired();
                }
            } finally {
                cleanup();
            }
        }

        private void waitForNextTick(long waitMs) {
            if (waitMs <= 0L) return;
            synchronized (wakeLock) {
                if (wakePending || finished.get()) {
                    wakePending = false;
                    return;
                }
                try {
                    wakeLock.wait(waitMs);
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    finished.set(true);
                }
                wakePending = false;
            }
        }
    }

    private static final SessionPushRegistrar GLOBAL_SESSION_PUSH_REGISTRAR = new SessionPushRegistrar() {
        @Override
        public void register(ExoStreamHub.SessionUpdateListener listener) {
            ExoStreamHub.addSessionUpdateListener(listener);
        }

        @Override
        public void unregister(ExoStreamHub.SessionUpdateListener listener) {
            ExoStreamHub.removeSessionUpdateListener(listener);
        }

        @Override
        public boolean isPushActive() {
            return ExoStreamHub.hasActiveSessionPush();
        }
    };

    private static void startQueuedReplyTracking(
            Context app,
            ExoHostProfileStore.HostProfile hostProfile,
            String localSessionId,
            String targetHostId,
            String targetSessionId,
            String workspaceDir,
            String requestId,
            String deliveryId,
            String actorTag,
            String originalPrompt
    ) {
        String cleanDel = deliveryId == null ? "" : deliveryId.trim();
        String cleanReq = requestId == null ? "" : requestId.trim();
        if (hostProfile == null || (cleanDel.isEmpty() && cleanReq.isEmpty())) return;
        String cleanTargetHost = targetHostId == null ? "" : targetHostId.trim();
        String cleanTargetSid = targetSessionId == null ? "" : targetSessionId.trim();
        String cleanWs = workspaceDir == null ? "" : workspaceDir.trim();
        String finalActor = (actorTag != null && !actorTag.trim().isEmpty()) ? actorTag.trim() : "电脑外骨骼";

        QueuedReceiptFetcher fetcher = (hId, sId, ws, reqId, delId) -> {
            if (app != null && (AutoStealthGuard.isTrueStealthActive(app)
                    || ConfigManager.isCleanShieldStealthActive(app))) {
                return QueuedReplyPollResult.pending("stealth");
            }
            JSONObject body = new JSONObject();
            try {
                body.put("action", "receipt");
                if (!hId.isEmpty()) body.put("targetHostId", hId);
                if (!sId.isEmpty()) body.put("sessionId", sId);
                if (!ws.isEmpty()) body.put("workspaceDir", ws);
                if (!reqId.isEmpty()) body.put("requestId", reqId);
                if (!delId.isEmpty()) body.put("deliveryId", delId);
                if (app != null && !hId.isEmpty() && !"codex".equals(hId) && !sId.isEmpty()) {
                    try {
                        RemoteTurnStore store = new RemoteTurnStore(
                                app.getSharedPreferences("remote_codex_receipts", Context.MODE_PRIVATE), hostProfile);
                        String scope = store.existingScope();
                        if (!scope.isEmpty()) body.put("receiptScope", scope);
                    } catch (Throwable ignored) {}
                }
            } catch (Throwable ignored) {
                return QueuedReplyPollResult.pending("build_error");
            }
            ExoRemoteClient.EngineJsonResponse resp = ExoRemoteClient.requestEngineJson(
                    app, hostProfile, "POST", "/api/exoskeleton/mobile/chat", body);
            if (resp == null || !resp.ok || resp.data == null) {
                return QueuedReplyPollResult.pending("network_wait");
            }
            return parseQueuedReceiptResponse(resp.data, reqId, delId);
        };

        String dedupeKey = !cleanDel.isEmpty() ? ("del:" + cleanDel) : ("req:" + cleanReq);
        QueuedReplyCallback callback = new QueuedReplyCallback() {
            @Override
            public void onReplyArrived(String replyText, String state) {
                if (replyText == null || replyText.trim().isEmpty()) return;
                if (!markAsyncReplyDelivered(dedupeKey)) return;
                String finalReply = replyText.trim();
                appendTextPairToHistory(originalPrompt != null ? originalPrompt : "", finalReply);
                if (app != null) {
                    HarnessSessionStore.saveLlmHistory(app, localSessionId, snapshotHistory());
                    ExoNotificationSync.completeTaskProgress(
                            app,
                            "engine_chat",
                            !MainActivity.isChatForegroundVisible(),
                            finalActor + " 已回复",
                            finalReply);
                    OverlayHudManager.updateStatus(app, finalActor,
                            finalReply.length() > 100 ? finalReply.substring(0, 100) + "…" : finalReply);
                }
                emitAssistantMessage(app, localSessionId, finalReply, finalActor);
            }

            @Override
            public void onFailed(String errorText) {
                if (!markAsyncReplyDelivered(dedupeKey + ":fail")) return;
                String msg = (errorText != null && !errorText.trim().isEmpty())
                        ? ("排队任务未能完成：" + errorText.trim())
                        : "排队任务未能完成，请核对电脑端状态。";
                emitSystemNote(app, localSessionId, msg);
            }
        };

        QueuedReplyTracker tracker = new QueuedReplyTracker(
                cleanTargetHost, cleanTargetSid, cleanWs, cleanReq, cleanDel,
                QUEUED_TRACK_MAX_WINDOW_MS, QUEUED_TRACK_FAST_POLL_MS,
                QUEUED_TRACK_SLOW_POLL_MS, QUEUED_TRACK_PUSH_BACKED_POLL_MS,
                GLOBAL_SESSION_PUSH_REGISTRAR, fetcher, callback, QUEUED_TRACKER_POOL);
        QueuedReplyTracker prev = ACTIVE_QUEUED_TRACKERS.put(tracker.trackingKey, tracker);
        if (prev != null) prev.cancel();
        tracker.start();
    }

    static void cancelAllQueuedReplyTrackers() {
        for (QueuedReplyTracker t : ACTIVE_QUEUED_TRACKERS.values()) {
            if (t != null) t.cancel();
        }
        ACTIVE_QUEUED_TRACKERS.clear();
    }

    /**
     * 兜底接收 ExoStreamHub 超出宽限后迟到的 session.send_ack 补帧：
     * 若命中排队跟踪器则立刻驱动收敛；否则若带有效回复则幂等落盘主会话并刷新 UI，绝不静默丢失。
     */
    public static void notifyStreamOrphanSendAck(
            Context app,
            String requestId,
            String hostId,
            String sessionId,
            String deliveryId,
            boolean ok,
            String reply,
            String error
    ) {
        String cleanReq = requestId == null ? "" : requestId.trim();
        String cleanDel = deliveryId == null ? "" : deliveryId.trim();
        String cleanReply = reply == null ? "" : reply.trim();

        for (QueuedReplyTracker tracker : ACTIVE_QUEUED_TRACKERS.values()) {
            if (tracker != null && tracker.matchesUpdate(hostId, sessionId, cleanDel, cleanReq)) {
                tracker.deliverDirectOutcome(ok, cleanReply, error);
                return;
            }
        }
        if (ok && !cleanReply.isEmpty()) {
            String dedupeKey = !cleanDel.isEmpty() ? ("del:" + cleanDel)
                    : (!cleanReq.isEmpty() ? ("req:" + cleanReq) : ("orphan:" + cleanReply.hashCode()));
            if (!markAsyncReplyDelivered(dedupeKey)) return;
            String targetLocalSession = activeRunningSessionId;
            if ((targetLocalSession == null || targetLocalSession.trim().isEmpty()) && app != null) {
                try {
                    targetLocalSession = HarnessSessionStore.getActiveSessionId(app);
                } catch (Throwable ignored) {}
            }
            if (targetLocalSession == null || targetLocalSession.trim().isEmpty()) {
                targetLocalSession = "default";
            }
            String actor = (hostId != null && !hostId.trim().isEmpty())
                    ? ExoHostProfileStore.resolveDefaultAgentLabel(hostId.trim())
                    : "电脑外骨骼";
            emitAssistantMessage(app, targetLocalSession, cleanReply, actor);
        }
    }

    public static boolean isAgentLoopRunning() {
        return agentLoopRunning.get();
    }

    public static boolean isTurnInFlight() {
        return agentLoopRunning.get();
    }

    public static boolean isSessionRunning(String sessionId) {
        if (!agentLoopRunning.get()) return false;
        String activeId = activeRunningSessionId;
        if (sessionId == null || sessionId.trim().isEmpty()) return true;
        return activeId == null || activeId.isEmpty() || sessionId.trim().equals(activeId);
    }

    static void setAgentLoopRunningForTest(boolean running, String sessionId) {
        activeRunningSessionId = running ? sessionId : null;
        agentLoopRunning.set(running);
    }

    public static synchronized void reloadActiveSessionIntoMemory(Context ctx) {
        if (ctx == null) return;
        if (agentLoopRunning.get()) {
            SelfDiagnostics.log("SESSION_GUARD",
                    "Blocked reloadActiveSessionIntoMemory during active turn (session=" + activeRunningSessionId + ")");
            return;
        }
        Context app = ctx.getApplicationContext();
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(app);
        while (SESSION_HISTORY.length() > 0) {
            SESSION_HISTORY.remove(SESSION_HISTORY.length() - 1);
        }
        JSONArray saved = HarnessSessionStore.loadLlmHistory(app, meta.id);
        for (int i = 0; i < saved.length(); i++) {
            Object item = saved.opt(i);
            if (item != null) SESSION_HISTORY.put(item);
        }
        DeviceAssetCard.resetFrozenSessionCache();
        DualMemoryVault.resetFrozenSessionCache();
        loadedSessionId = meta.id;
        sessionLoadedFromDisk = true;
    }

    private static synchronized String ensureSessionLoaded(Context ctx) {
        Context app = ctx.getApplicationContext();
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(app);
        if (!sessionLoadedFromDisk || !meta.id.equals(loadedSessionId)) {
            reloadActiveSessionIntoMemory(app);
        }
        return meta.id;
    }

    public static synchronized void clearSessionHistory() {
        while (SESSION_HISTORY.length() > 0) {
            SESSION_HISTORY.remove(SESSION_HISTORY.length() - 1);
        }
        DeviceAssetCard.resetFrozenSessionCache();
        DualMemoryVault.resetFrozenSessionCache();
    }

    public static synchronized void clearSessionHistory(Context ctx) {
        clearSessionHistory();
        if (ctx != null) {
            Context app = ctx.getApplicationContext();
            HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(app);
            HarnessSessionStore.clearSessionMessages(app, meta.id);
            loadedSessionId = meta.id;
            sessionLoadedFromDisk = true;
        }
    }

    static synchronized JSONArray snapshotHistory() {
        JSONArray copy = new JSONArray();
        for (int i = 0; i < SESSION_HISTORY.length(); i++) {
            Object item = SESSION_HISTORY.opt(i);
            if (item != null) copy.put(item);
        }
        return copy;
    }

    static synchronized void rollbackSessionHistoryTo(int baseLen) {
        if (baseLen < 0) return;
        while (SESSION_HISTORY.length() > baseLen) {
            SESSION_HISTORY.remove(SESSION_HISTORY.length() - 1);
        }
    }

    static synchronized void appendRawTurnToHistoryForTest(JSONObject turn) {
        if (turn != null) {
            SESSION_HISTORY.put(turn);
        }
    }

    private static synchronized void appendTextPairToHistory(String userText, String modelText) {
        try {
            if (userText != null && !userText.trim().isEmpty()) {
                SESSION_HISTORY.put(new JSONObject()
                        .put("role", "user")
                        .put("parts", new JSONArray().put(new JSONObject().put("text", userText.trim()))));
            }
            if (modelText != null && !modelText.trim().isEmpty()) {
                SESSION_HISTORY.put(new JSONObject()
                        .put("role", "model")
                        .put("parts", new JSONArray().put(new JSONObject().put("text", modelText.trim()))));
            }
        } catch (Throwable ignored) {}
    }

    private static synchronized void appendSingleTurnToHistory(String role, String text) {
        try {
            if (text != null && !text.trim().isEmpty()) {
                SESSION_HISTORY.put(new JSONObject()
                        .put("role", role)
                        .put("parts", new JSONArray().put(new JSONObject().put("text", text.trim()))));
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 首次连上 AI 后将顾问开场问候写入当前会话时间轴与上下文历史（保持 user->model 合法交替供下轮模型续聊）。
     */
    public static synchronized void appendConsultantGreetingToActiveSession(
            Context ctx, String greetingText, String modelTag) {
        if (ctx == null || greetingText == null || greetingText.trim().isEmpty()) return;
        if (agentLoopRunning.get()) return;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        String cleanGreeting = MonoIcons.stripColorEmoji(greetingText).trim();
        if (cleanGreeting.isEmpty()) return;
        String cleanTag = (modelTag != null && !modelTag.trim().isEmpty())
                ? MonoIcons.stripColorEmoji(modelTag).trim()
                : "随身助理";
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(app);
        String sessionId = meta != null ? meta.id : "";
        if (SESSION_HISTORY.length() == 0) {
            appendTextPairToHistory("我已经连通，请简短问候我并了解我平时最常用什么、最烦哪类琐事。", cleanGreeting);
        } else {
            appendSingleTurnToHistory("model", cleanGreeting);
        }
        if (!sessionId.isEmpty()) {
            HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
            emitAssistantMessage(app, sessionId, cleanGreeting, cleanTag);
        }
    }

    private static void emitUserTurn(Context app, String sessionId, String text) {
        emitUserTurn(app, sessionId, text, null);
    }

    private static void emitUserTurn(
            Context app,
            String sessionId,
            String text,
            List<HarnessSessionStore.Attachment> attachments
    ) {
        List<HarnessSessionStore.Attachment> safeAtts = attachments != null
                ? attachments : Collections.emptyList();
        HarnessSessionStore.appendTimelineEvent(
                app, sessionId, HarnessSessionStore.TYPE_USER, "你", text, true, null, null, safeAtts);
        UiSink sink = activeSink;
        if (sink != null) sink.onUserTurn(text, safeAtts);
    }

    private static void emitFastReflexHit(Context app, String sessionId, FastNluEngine.FastResult result) {
        String badge = result.badge != null ? result.badge.trim() : "";
        String summary = result.summary != null ? result.summary.trim() : "";
        String body = (!badge.isEmpty() && !summary.startsWith(badge))
                ? ("**" + badge + "**\n" + summary)
                : summary;
        HarnessSessionStore.appendTimelineEvent(app, sessionId, HarnessSessionStore.TYPE_FAST_REFLEX, "本地秒执行", body, true, null);
        UiSink sink = activeSink;
        if (sink != null) {
            if (result.openSurfaceDeck) {
                sink.onOpenOrganDeckRequested();
            } else if (result.hasSurfaceChange()) {
                sink.onSurfaceAssembled(result.surfaceAddedIds, result.surfaceDismissedIds, result.surfaceReason);
            }
            sink.onFastReflexHit(result);
        }
    }

    public static final String ROUTE_MODE_AUTO = "auto";
    public static final String ROUTE_MODE_LOCAL_ONLY = "local_only";
    public static final String ROUTE_MODE_PREFER_EXO = "prefer_exo";
    static final String CHECKPOINT_RESUME_PROMPT_PREFIX =
            "[系统事实：机主已完成人工接管/登录验证。继续执行前请先重新读取当前页面或后台副屏真实状态，不要沿用暂停前的旧页面假设。]\n";

    /**
     * 单一路由模式规范化真值源（同步兼容旧别名 desktop_first -> prefer_exo）。
     */
    public static String normalizeRouteMode(String rawMode) {
        if (rawMode == null) return ROUTE_MODE_AUTO;
        String m = rawMode.trim().toLowerCase(Locale.ROOT);
        if (ROUTE_MODE_PREFER_EXO.equals(m) || "desktop_first".equals(m)) {
            return ROUTE_MODE_PREFER_EXO;
        }
        if (ROUTE_MODE_LOCAL_ONLY.equals(m)) {
            return ROUTE_MODE_LOCAL_ONLY;
        }
        return ROUTE_MODE_AUTO;
    }

    /**
     * 与实际路由逻辑 1:1 对齐的界面文案真值源。
     */
    public static String describeRouteModeLabel(String rawMode) {
        String mode = normalizeRouteMode(rawMode);
        if (ROUTE_MODE_PREFER_EXO.equals(mode)) return "优先电脑（离线回落手机）";
        if (ROUTE_MODE_LOCAL_ONLY.equals(mode)) return "仅手机（不发电脑）";
        return "优先手机（失败转电脑）";
    }

    public static final class TurnRouteDecision {
        public final String normalizedMode;
        public final boolean routeToDesktop;
        public final String reason;

        public TurnRouteDecision(String normalizedMode, boolean routeToDesktop, String reason) {
            this.normalizedMode = normalizedMode;
            this.routeToDesktop = routeToDesktop;
            this.reason = reason != null ? reason : "";
        }
    }

    /**
     * 单一回合路由决策真值源：
     * - local_only：仅本机模型，绝不发电脑（除非用户显式升维）
     * - auto：本机有密钥时默认优先本机（彻底对齐界面「优先手机」文案），仅当用户显式升维 / 钉选电脑会话 / 无本机密钥时走电脑
     * - prefer_exo（兼容 desktop_first）：优先连电脑，电脑不可达且有本地 Key 时温和回落手机本机
     * - 处于本地 Checkpoint/人工接管待续跑时，强制走本地恢复，绝不被路由发去电脑
     */
    public static TurnRouteDecision resolveTurnRoute(
            boolean bypassExoForThisTurn,
            boolean stealthActive,
            boolean exoEnabled,
            boolean hasConfiguredDesktop,
            String routeMode,
            boolean forceEscalateMainBrain,
            boolean hasLocalApiKey,
            boolean hasPinnedDesktopSession,
            boolean forceLocalCheckpointResume
    ) {
        String mode = normalizeRouteMode(routeMode);
        if (forceLocalCheckpointResume) {
            return new TurnRouteDecision(mode, false, "checkpoint_local_resume");
        }
        if (bypassExoForThisTurn) {
            return new TurnRouteDecision(mode, false, "bypass_exo_turn");
        }
        if (stealthActive) {
            return new TurnRouteDecision(mode, false, "stealth_active");
        }
        if (!exoEnabled || !hasConfiguredDesktop) {
            return new TurnRouteDecision(mode, false, "desktop_not_configured");
        }
        if (forceEscalateMainBrain) {
            return new TurnRouteDecision(mode, true, "explicit_escalate_desktop");
        }
        if (hasPinnedDesktopSession) {
            if (ROUTE_MODE_LOCAL_ONLY.equals(mode)) {
                return new TurnRouteDecision(mode, false, "local_only_blocks_pinned");
            }
            return new TurnRouteDecision(mode, true, "pinned_desktop_session");
        }
        if (ROUTE_MODE_LOCAL_ONLY.equals(mode)) {
            return new TurnRouteDecision(mode, false, "local_only");
        }
        if (ROUTE_MODE_PREFER_EXO.equals(mode)) {
            return new TurnRouteDecision(mode, true, "prefer_exo");
        }
        // auto 模式：有本机密钥默认优先本机；仅无本机密钥时走电脑
        if (!hasLocalApiKey) {
            return new TurnRouteDecision(mode, true, "auto_no_local_key");
        }
        return new TurnRouteDecision(mode, false, "auto_prefer_phone_local");
    }

    static boolean shouldTryDesktopRoute(
            boolean bypassExoForThisTurn,
            boolean stealthActive,
            boolean exoEnabled,
            boolean hasConfiguredDesktop,
            String routeMode,
            boolean forceEscalateMainBrain,
            boolean hasLocalApiKey,
            boolean hasActiveDesktopSignal,
            boolean confirmedDesktopOffline
    ) {
        return resolveTurnRoute(
                bypassExoForThisTurn,
                stealthActive,
                exoEnabled,
                hasConfiguredDesktop,
                routeMode,
                forceEscalateMainBrain,
                hasLocalApiKey,
                false,
                false
        ).routeToDesktop;
    }

    /**
     * 判定用户输入是否为人工接管 / Checkpoint 断点后的恢复续跑口令（取消 16 字短阈值截断）。
     */
    static boolean isCheckpointOrTakeoverResumeCommand(String userText, boolean awaitingLocalResume) {
        if (!awaitingLocalResume || userText == null) return false;
        String clean = userText.trim();
        if (clean.isEmpty() || clean.length() > 80) return false;
        String lower = clean.toLowerCase(Locale.ROOT);
        if (lower.contains("别继续") || lower.contains("不要继续") || lower.contains("不用继续")
                || lower.contains("取消") || lower.contains("算了") || lower.contains("不用了")
                || lower.contains("停止") || lower.contains("停下")) {
            return false;
        }
        if (ExecutionGuard.isResumeAfterTakeoverCommand(clean)) {
            return true;
        }
        String[] resumeSignals = {
                "继续", "接着", "恢复执行", "处理完了", "处理好了", "处理完",
                "搞定了", "弄好了", "好了", "完成了", "已完成", "验证完了",
                "验证好了", "登录完了", "登录好了", "已登录", "已验证",
                "continue", "resume"
        };
        for (String sig : resumeSignals) {
            if (lower.contains(sig)) {
                return true;
            }
        }
        return false;
    }

    static boolean isSessionWaitingHumanCheckpoint(Context app, String sessionId) {
        if (app == null || sessionId == null || sessionId.trim().isEmpty()) return false;
        try {
            HarnessSessionStore.SessionMeta meta = HarnessSessionStore.getSessionMeta(app, sessionId);
            if (meta == null) return false;
            return HarnessSessionStore.STATUS_WAITING_HUMAN.equals(meta.status) || meta.checkpoint != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    static synchronized void trimTrailingOrphanUserTurnIfNeeded(int floorLen) {
        int safeFloor = Math.max(0, floorLen);
        while (SESSION_HISTORY.length() > safeFloor) {
            JSONObject tail = SESSION_HISTORY.optJSONObject(SESSION_HISTORY.length() - 1);
            if (tail != null && "user".equals(tail.optString("role", ""))) {
                SESSION_HISTORY.remove(SESSION_HISTORY.length() - 1);
            } else {
                break;
            }
        }
    }

    static String buildMalformedToolArgsErrorJson(String toolName, String parseError, String rawArgs) {
        try {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", "malformed_tool_arguments")
                    .put("tool", toolName != null ? toolName : "")
                    .put("message", "工具参数 JSON 格式非法，未执行该工具；请修正为合法的 JSON 对象后重新调用。")
                    .put("parseError", parseError != null ? parseError : "")
                    .put("rawArguments", rawArgs != null ? rawArgs : "")
                    .toString();
        } catch (Throwable ignored) {
            return "{\"ok\":false,\"error\":\"malformed_tool_arguments\",\"message\":\"工具参数 JSON 格式非法，未执行该工具。\"}";
        }
    }

    static String formatDesktopEngineActorTag(String rawHostName, String fallbackAgentName, boolean encrypted) {
        String base = rawHostName != null ? MonoIcons.stripColorEmoji(rawHostName).trim() : "";
        if (base.isEmpty()) {
            base = fallbackAgentName != null ? MonoIcons.stripColorEmoji(fallbackAgentName).trim() : "";
        }
        if (base.isEmpty()) {
            base = "外骨骼引擎";
        }
        String tagged = (base.contains("电脑") || base.contains("桌面") || base.contains("外骨骼引擎"))
                ? base
                : ("电脑 · " + base);
        if (encrypted && !tagged.contains("加密直连")) {
            tagged = tagged + " · 加密直连";
        }
        return tagged;
    }

    private static void notifyDesktopConnectionLost(
            Context app, ExoHostProfileStore.HostProfile host, String reason) {
        ExoRemoteClient.clearUsbDirectCache();
        ExoRemoteClient.markDesktopOffline();
        if (app != null && host != null && !host.hostId.isEmpty()) {
            ExoHostProfileStore.updateLastChannelStatus(
                    app, host.hostId, ExoHostProfileStore.CHANNEL_OFFLINE, 0L);
        }
        UiSink sink = activeSink;
        if (sink != null) {
            sink.onDesktopConnectionLost(reason != null ? reason : "desktop_unreachable");
        }
    }

    private static void emitSystemNote(Context app, String sessionId, String note) {
        HarnessSessionStore.appendTimelineEvent(app, sessionId, HarnessSessionStore.TYPE_SYSTEM, "系统提示", note, true, null);
        UiSink sink = activeSink;
        if (sink != null) sink.onSystemNote(note);
    }

    private static void emitNeedAiSetupPrompt(Context app, String sessionId, String userText, String shortMsg) {
        HarnessSessionStore.appendTimelineEvent(app, sessionId, HarnessSessionStore.TYPE_SYSTEM, "需要连接电脑或模型", shortMsg, true, null);
        UiSink sink = activeSink;
        if (sink != null) sink.onNeedAiSetupPrompt(userText, shortMsg);
    }

    private static void emitThought(Context app, String sessionId, String thought) {
        HarnessSessionStore.appendTimelineEvent(app, sessionId, HarnessSessionStore.TYPE_THOUGHT, "思考过程", thought, true, null);
        UiSink sink = activeSink;
        if (sink != null) sink.onThought(thought);
    }

    private static void emitAssistantMessage(Context app, String sessionId, String markdown, String modelTag) {
        emitAssistantMessageWithMemoryRefs(app, sessionId, markdown, modelTag, Collections.emptyList());
    }

    private static void emitAssistantMessageWithMemoryRefs(
            Context app,
            String sessionId,
            String markdown,
            String modelTag,
            List<ExoRemoteClient.MemoryRef> memoryRefs
    ) {
        HarnessSessionStore.appendTimelineEvent(app, sessionId, HarnessSessionStore.TYPE_ASSISTANT, "ShellMind · " + modelTag, markdown, true, null);
        UiSink sink = activeSink;
        if (sink != null) {
            if (memoryRefs != null && !memoryRefs.isEmpty()) {
                sink.onAssistantMessageWithMemoryRefs(markdown, modelTag, memoryRefs);
            } else {
                sink.onAssistantMessage(markdown, modelTag);
            }
        }
    }

    private static void emitToolAudit(Context app, String sessionId, boolean approved, String title, String detail) {
        HarnessSessionStore.appendTimelineEvent(app, sessionId, HarnessSessionStore.TYPE_TOOL, title, detail, approved, null);
        UiSink sink = activeSink;
        if (sink != null) sink.onToolAudit(approved, title, detail);
    }

    private static void emitCheckpoint(Context app, String sessionId, String pkg, String reason, String resumePrompt, JSONObject cp) {
        HarnessSessionStore.appendTimelineEvent(app, sessionId, HarnessSessionStore.TYPE_CHECKPOINT, "待人工接手", reason, true, cp);
        HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_WAITING_HUMAN, cp);
        UiSink sink = activeSink;
        if (sink != null) sink.onCheckpoint(pkg, reason, resumePrompt);
    }

    private static void emitFailureCard(Context app, String sessionId, HarnessSessionStore.FailureMeta meta) {
        if (app == null || meta == null) return;
        HarnessSessionStore.appendFailureCardEvent(app, sessionId, meta);
        boolean waitingHuman = isWaitingHumanFailureKind(meta.failureKind, meta.approvalId);
        HarnessSessionStore.updateStatus(
                app,
                sessionId,
                waitingHuman ? HarnessSessionStore.STATUS_WAITING_HUMAN : HarnessSessionStore.STATUS_IDLE,
                null
        );
        String activeSid = HarnessSessionStore.getActiveSessionId(app);
        UiSink sink = activeSink;
        if (sink != null && (sessionId == null || sessionId.equals(activeSid))) {
            sink.onStructuredFailureCard(meta);
        }
    }

    private static void copyTextToClipboardQuietly(final Context app, final String label, final String text) {
        if (app == null || text == null || text.trim().isEmpty()) return;
        MAIN.post(() -> {
            try {
                ClipboardManager cm = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText(label != null ? label : "ShellMind", text));
                }
            } catch (Throwable ignored) {}
        });
    }

    private static void emitRemoteChannelHandoff(
            Context app, String sessionId, String message, String url, String channelLabel, String userPrompt) {
        String cleanMsg = message != null ? message.trim() : "";
        String tag = (channelLabel != null && !channelLabel.trim().isEmpty())
                ? ("远程通道 · " + channelLabel.trim())
                : "远程通道";
        HarnessSessionStore.appendTimelineEvent(app, sessionId, HarnessSessionStore.TYPE_ASSISTANT,
                "ShellMind · " + tag, cleanMsg, true, null);
        HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
        OverlayHudManager.updateStatus(app, tag, cleanMsg);
        UiSink sink = activeSink;
        if (sink != null) {
            sink.onRemoteChannelHandoff(cleanMsg, url, channelLabel, userPrompt);
        }
    }

    private static boolean tryRouteViaRemoteWebChannel(
            Context app, String sessionId, String userText, boolean fromVoiceWake) {
        if (app == null || ConfigManager.isCleanShieldStealthActive(app)) return false;
        RemoteWebChannelManager.Config remoteCfg = RemoteWebChannelManager.loadConfig(app);
        if (remoteCfg == null || !remoteCfg.hasValidUrl()) return false;

        boolean useBgRelay = remoteCfg.relayEnabled && BgBrowserRelayController.isBgDisplayReady(app);
        if (useBgRelay) {
            emitSystemNote(app, sessionId, "当前未连家里局域网，正在通过后台小屏远程通道转达…");
            BgBrowserRelayController.RelayResult res =
                    BgBrowserRelayController.sendAndCollectViaBgBrowser(app, remoteCfg, userText, "");
            if (res.status == BgBrowserRelayController.Status.OK && !res.replyText.isEmpty()) {
                appendTextPairToHistory(userText, res.replyText);
                HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                String modelTag = "远程中继 · " + remoteCfg.effectiveLabel();
                OverlayHudManager.updateStatus(app, modelTag,
                        res.replyText.length() > 100 ? res.replyText.substring(0, 100) + "…" : res.replyText);
                emitAssistantMessage(app, sessionId, res.replyText, modelTag);
                HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
                maybeSpeakAndScheduleContinuousTurn(app, res.replyText, fromVoiceWake, false);
                return true;
            }
            copyTextToClipboardQuietly(app, "ShellMind 远程指令", userText);
            String tip = !res.userMessage.isEmpty()
                    ? res.userMessage
                    : "当前未连家里局域网，已为你复制好这句话，点下方按钮直接进远程页粘贴发送。";
            emitRemoteChannelHandoff(app, sessionId, tip, remoteCfg.url, remoteCfg.effectiveLabel(), userText);
            return true;
        }

        copyTextToClipboardQuietly(app, "ShellMind 远程指令", userText);
        String tip = "当前未连家里局域网，已为你复制好这句话，点下方按钮直接进远程页粘贴发送。";
        emitRemoteChannelHandoff(app, sessionId, tip, remoteCfg.url, remoteCfg.effectiveLabel(), userText);
        return true;
    }

    public static void injectUserSteer(Context ctx, String steerText) {
        if (steerText == null || steerText.trim().isEmpty()) return;
        Context app = ctx.getApplicationContext();
        String sid = ensureSessionLoaded(app);
        String cleanSteer = steerText.trim();
        DualMemoryVault.enqueuePulse("机主中途插话纠偏：" + cleanSteer);
        FeedbackController.pulseListen(app);
        if (activeTurnMode == TURN_MODE_DESKTOP) {
            final String desktopHostId = activeDesktopHostId;
            final String desktopAgentId = activeDesktopAgentId;
            final String desktopSessionId = activeDesktopSessionId;
            final String desktopWs = activeDesktopWorkspaceDir;
            OverlayHudManager.updateStatus(app, "已向电脑插话", cleanSteer);
            if (!desktopHostId.isEmpty() && ExoStreamHub.connectedToComputer(desktopHostId)) {
                emitSystemNote(app, sid, "已实时向当前电脑任务追加插话：" + cleanSteer);
                new Thread(() -> {
                    try {
                        ExoStreamHub.sendToComputer(
                                desktopHostId,
                                !desktopAgentId.isEmpty() ? desktopAgentId : ExoHostProfileStore.DEFAULT_AGENT_HOST_ID,
                                desktopSessionId,
                                desktopWs,
                                "[中途插话补充] " + cleanSteer,
                                "text",
                                null,
                                "电脑任务插话",
                                12_000L);
                    } catch (Throwable ignored) {}
                }, "sm_desktop_steer").start();
            } else {
                emitSystemNote(app, sid, "已记下你的插话，将在当前电脑步骤返回后或下一轮继续带入：" + cleanSteer);
            }
            return;
        }
        OverlayHudManager.updateStatus(app, "已注入插话", cleanSteer);
        emitSystemNote(app, sid, "已向下一轮推理尾部注入插话纠偏：" + cleanSteer);
    }

    public static void cancelPendingContinuousVoiceTurn() {
        Runnable r = pendingContinuousTurnRunnable;
        pendingContinuousTurnRunnable = null;
        if (r != null) MAIN.removeCallbacks(r);
        FeedbackController.stopSpeaking();
    }

    private static void maybeSpeakAndScheduleContinuousTurn(
            Context app,
            String conciseReply,
            boolean fromVoiceWake,
            boolean waitingHumanCheckpoint
    ) {
        if (app == null || conciseReply == null || conciseReply.trim().isEmpty()) return;
        if (fromVoiceWake && ConfigManager.isContinuousVoiceMode(app)
                && !emergencyStopRequested && !waitingHumanCheckpoint) {
            FeedbackController.speakAndThen(app, conciseReply, true, () -> {
                if (emergencyStopRequested || !ConfigManager.isContinuousVoiceMode(app)) return;
                Runnable next = () -> {
                    pendingContinuousTurnRunnable = null;
                    if (emergencyStopRequested || !ConfigManager.isContinuousVoiceMode(app)) return;
                    if (OverlayHudManager.isShowingL1()) {
                        OverlayHudManager.resumeContinuousVoiceIfPodActive(app);
                    } else {
                        UiSink s = activeSink;
                        if (s != null) s.onContinuousVoiceNextTurnRequested();
                    }
                };
                cancelPendingContinuousVoiceTurn();
                pendingContinuousTurnRunnable = next;
                MAIN.postDelayed(next, CONTINUOUS_ECHO_GUARD_MS);
            });
        } else {
            FeedbackController.speakIfAllowed(app, conciseReply, fromVoiceWake);
        }
    }

    private static void interruptActiveDesktopOrLocalTurn(Context app, boolean notifyDesktopEmergencyStop) {
        Thread runningThread = activeTurnThread;
        boolean wasDesktopTurn = (activeTurnMode == TURN_MODE_DESKTOP) || !PENDING_DESKTOP_TURNS.isEmpty();
        if (runningThread != null && runningThread != Thread.currentThread()) {
            try {
                runningThread.interrupt();
            } catch (Throwable ignored) {}
        }
        PENDING_DESKTOP_TURNS.clear();
        ExoNotificationSync.cancelTaskProgress(app, "local_agent");
        ExoNotificationSync.cancelTaskProgress(app, "engine_chat");
        UiSink sink = activeSink;
        if (sink != null) {
            sink.onEngineProgressState(false, "", "", "");
            if (wasDesktopTurn) {
                sink.onBusyStateChanged(false);
            }
        }
        if (notifyDesktopEmergencyStop && wasDesktopTurn && ExoStreamHub.isStreamConnected()) {
            new Thread(() -> {
                try {
                    ExoStreamHub.sendControlActionSync(
                            ExoStreamHub.ACTION_EMERGENCY_STOP,
                            new JSONObject().put("source", "shellmind_mobile"),
                            4_000L);
                } catch (Throwable ignored) {}
            }, "sm_desktop_estop").start();
        }
    }

    public static void requestEmergencyStop(Context ctx, String reason) {
        emergencyStopRequested = true;
        ExecutionGuard.cancelActiveTurn(reason != null ? reason : "人工中止", false);
        cancelPendingContinuousVoiceTurn();
        Context app = ctx.getApplicationContext();
        String sid = ensureSessionLoaded(app);
        interruptActiveDesktopOrLocalTurn(app, true);
        // 仅收回本轮由 ShellMind 脉冲临时开启的无障碍，绝不因普通急停/暂停误杀用户手动开启的无障碍服务
        PrivilegeSeedManager.disableOwnAccessibilityIfPulsedOnly(app);
        FeedbackController.pulseWarn(app);
        String msg = "已紧急制动：" + (reason != null ? reason : "人工中止");
        OverlayHudManager.updateStatus(app, "已急停", msg);
        emitSystemNote(app, sid, msg);
    }

    public static void requestHumanTakeover(Context ctx, String triggerText) {
        emergencyStopRequested = true;
        ExecutionGuard.cancelActiveTurn("human_takeover", true);
        cancelPendingContinuousVoiceTurn();
        Context app = ctx.getApplicationContext();
        String sid = ensureSessionLoaded(app);
        interruptActiveDesktopOrLocalTurn(app, true);
        PrivilegeSeedManager.disableOwnAccessibilityIfPulsedOnly(app);
        FeedbackController.pulseListen(app);
        String msg = "已停手交给你。你操作完后直接说「继续」，我会先重新看一眼当前页面状态再接着处理。";
        OverlayHudManager.updateStatus(app, "已交由你操作", "完成后说「继续」");
        emitSystemNote(app, sid, msg);
    }

    public static void dispatchAsync(Context ctx, String rawInput, boolean fromVoiceWake) {
        dispatchMultimodalAsync(ctx, rawInput, null, null, fromVoiceWake, false);
    }

    private static synchronized String extractLastRoleTextFromHistory(String targetRole) {
        for (int i = SESSION_HISTORY.length() - 1; i >= 0; i--) {
            JSONObject turn = SESSION_HISTORY.optJSONObject(i);
            if (turn == null || !targetRole.equals(turn.optString("role"))) continue;
            JSONArray parts = turn.optJSONArray("parts");
            if (parts == null) continue;
            StringBuilder sb = new StringBuilder();
            for (int p = 0; p < parts.length(); p++) {
                JSONObject part = parts.optJSONObject(p);
                if (part != null && part.has("text") && !part.optBoolean("thought", false)) {
                    String t = part.optString("text", "").trim();
                    if (!t.isEmpty()) {
                        if (sb.length() > 0) sb.append('\n');
                        sb.append(t);
                    }
                }
            }
            if (sb.length() > 0) return sb.toString();
        }
        return "";
    }

    public static boolean handleUserCommand(Context ctx, String rawInput) {
        if (ctx == null || rawInput == null) return false;
        String trimmed = rawInput.trim();
        if (trimmed.startsWith("\uFF0F")) {
            trimmed = "/" + trimmed.substring(1);
        }
        if (!trimmed.startsWith("/")) return false;
        String lower = trimmed.toLowerCase(java.util.Locale.ROOT);
        String cmd = lower;
        String arg = "";
        int spIdx = trimmed.indexOf(' ');
        if (spIdx > 0) {
            cmd = lower.substring(0, spIdx);
            arg = trimmed.substring(spIdx + 1).trim();
        }
        if (!"/compact".equals(cmd) && !"/new".equals(cmd) && !"/export".equals(cmd)
                && !"/clear".equals(cmd) && !"/doctor".equals(cmd)) {
            return false;
        }

        Context app = ctx.getApplicationContext();
        String sessionId = ensureSessionLoaded(app);

        if ("/doctor".equals(cmd)) {
            UiSink sink = activeSink;
            if (sink != null) {
                sink.onOpenDeviceHealthRequested();
                OverlayHudManager.updateStatus(app, "设备状态体检", "已打开设备状态体检弹窗");
            } else {
                ShellMindDoctor.DoctorReport rep = ShellMindDoctor.runAll(app);
                String summary = rep.toMarkdown();
                emitSystemNote(app, sessionId, summary);
                OverlayHudManager.updateStatus(app, "设备状态体检 " + rep.passCount + "/6", summary);
                try {
                    Intent openDoctor = new Intent(app, MainActivity.class);
                    openDoctor.setAction("io.github.shellmind.ACTION_OPEN_TAB");
                    openDoctor.putExtra("tab", "doctor");
                    openDoctor.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_SINGLE_TOP);
                    app.startActivity(openDoctor);
                } catch (Throwable ignored) {}
            }
            return true;
        }

        if ("/export".equals(cmd)) {
            String summary = exportAndShareActiveSession(app, sessionId, true);
            emitSystemNote(app, sessionId, summary);
            return true;
        }

        if (agentLoopRunning.get()) {
            emitSystemNote(app, sessionId, "任务执行中，请等待完成或先停止后再执行 `" + cmd + "`。");
            return true;
        }

        if ("/compact".equals(cmd)) {
            int keep = 8;
            if (!arg.isEmpty()) {
                try {
                    keep = Math.max(0, Math.min(40, Integer.parseInt(arg)));
                } catch (Throwable ignored) {}
            }
            int removed = HarnessSessionStore.compactLlmHistory(app, sessionId, keep);
            reloadActiveSessionIntoMemory(app);
            String msg = removed > 0
                    ? "上下文压缩完成：已归档 " + removed + " 条早期消息。"
                    : "当前上下文已足够精简，无需压缩。";
            if (removed == 0) {
                emitSystemNote(app, sessionId, msg);
            } else {
                UiSink sink = activeSink;
                if (sink != null) sink.onSessionTimelineReplaced();
            }
            OverlayHudManager.updateStatus(app, "上下文压缩", msg);
            return true;
        }

        if ("/new".equals(cmd)) {
            List<String> clearedSurface = DynamicSurfaceAssembler.clearEphemeralOnNewSession(app);
            HarnessSessionStore.SessionMeta created = HarnessSessionStore.createNewSession(app, arg.isEmpty() ? null : arg);
            reloadActiveSessionIntoMemory(app);
            String msg = "已新建并切换至独立会话：" + created.title;
            emitSystemNote(app, created.id, msg);
            UiSink sink = activeSink;
            if (sink != null) {
                if (!clearedSurface.isEmpty()) {
                    sink.onSurfaceAssembled(Collections.emptyList(), clearedSurface, "新建对话自动收起临时模块");
                }
                sink.onSessionTimelineReplaced();
            }
            OverlayHudManager.updateStatus(app, "新建会话", created.title);
            return true;
        }

        // /clear
        clearSessionHistory(app);
        String msg = "已清空当前会话对话记录与模型上下文。";
        emitSystemNote(app, sessionId, msg);
        UiSink sink = activeSink;
        if (sink != null) sink.onSessionTimelineReplaced();
        OverlayHudManager.updateStatus(app, "已清空会话", msg);
        return true;
    }

    public static String exportAndShareActiveSession(Context ctx, String sessionId, boolean launchChooser) {
        if (ctx == null) return "未找到有效上下文";
        Context app = ctx.getApplicationContext();
        String sid = (sessionId != null && !sessionId.trim().isEmpty())
                ? sessionId.trim()
                : ensureSessionLoaded(app);
        String md = HarnessSessionStore.exportSessionMarkdown(app, sid);
        if (md == null) md = "";

        boolean copied = false;
        try {
            ClipboardManager cm = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ShellMind 会话导出", md));
                copied = true;
            }
        } catch (Throwable ignored) {}

        String fileName = "ShellMind_" + sid + "_" + System.currentTimeMillis() + ".md";
        Uri downloadUri = null;
        String savedLabel = "";

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, fileName);
                cv.put(MediaStore.Downloads.MIME_TYPE, "text/markdown");
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/ShellMind-Exports");
                cv.put(MediaStore.Downloads.IS_PENDING, 1);
                Uri inserted = app.getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                if (inserted != null) {
                    try (java.io.OutputStream os = app.getContentResolver().openOutputStream(inserted)) {
                        if (os != null) {
                            os.write(md.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                            os.flush();
                        }
                    }
                    ContentValues doneVals = new ContentValues();
                    doneVals.put(MediaStore.Downloads.IS_PENDING, 0);
                    app.getContentResolver().update(inserted, doneVals, null, null);
                    downloadUri = inserted;
                    savedLabel = "Download/ShellMind-Exports/" + fileName;
                }
            } catch (Throwable ignored) {}
        }

        if (savedLabel.isEmpty()) {
            try {
                java.io.File baseDir = app.getExternalFilesDir(Environment.DIRECTORY_DOCUMENTS);
                if (baseDir == null) {
                    baseDir = new java.io.File(app.getFilesDir(), "exports");
                }
                java.io.File exportDir = new java.io.File(baseDir, "ShellMind-Exports");
                if (!exportDir.exists()) exportDir.mkdirs();
                java.io.File outFile = new java.io.File(exportDir, fileName);
                try (java.io.FileOutputStream fos = new java.io.FileOutputStream(outFile)) {
                    fos.write(md.getBytes(java.nio.charset.StandardCharsets.UTF_8));
                }
                savedLabel = outFile.getAbsolutePath();
            } catch (Throwable ignored) {}
        }

        if (launchChooser) {
            try {
                Intent send = new Intent(Intent.ACTION_SEND);
                send.putExtra(Intent.EXTRA_SUBJECT, "ShellMind 对话导出");
                send.putExtra(Intent.EXTRA_TEXT, md);
                if (downloadUri != null) {
                    send.setType("text/markdown");
                    send.putExtra(Intent.EXTRA_STREAM, downloadUri);
                    send.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
                } else {
                    send.setType("text/plain");
                }
                Intent chooser = Intent.createChooser(send, "分享对话记录");
                chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                app.startActivity(chooser);
            } catch (Throwable ignored) {}
        }

        StringBuilder summary = new StringBuilder("会话导出完成");
        if (copied) summary.append("，已复制到剪贴板");
        if (!savedLabel.isEmpty()) summary.append("，并保存至：").append(savedLabel);
        String preview = md.length() > 1200 ? md.substring(0, 1200) + "\n\n…(完整内容已保存并复制)" : md;
        OverlayHudManager.updateStatus(app, "已导出对话", savedLabel.isEmpty() ? "已复制到剪贴板" : savedLabel);
        return summary.toString() + "\n\n" + preview;
    }

    static boolean isBoilerplateDraft(String draft) {
        if (draft == null) return true;
        String clean = draft.trim();
        if (clean.isEmpty()) return true;
        String[] boilerplateMarkers = {
                "桌面外骨骼已接收",
                "电脑工作台已接收",
                "已把你的话转达",
                "暂时受阻",
                "未完成",
                "网络连接超时",
                "正在思考",
                "电脑端正在",
                "⏳",
                "❌",
                "⚠"
        };
        for (String marker : boilerplateMarkers) {
            if (clean.contains(marker)) {
                return true;
            }
        }
        return false;
    }

    static String buildEscalatedPrompt(String originalUserPrompt, String previousDraft) {
        String userText = (originalUserPrompt != null && !originalUserPrompt.trim().isEmpty())
                ? originalUserPrompt.trim()
                : "";
        if (userText.isEmpty()) {
            userText = "请接管当前上下文并给出最优解决路径";
        }
        String draftText = (previousDraft != null) ? previousDraft.trim() : "";
        if (isBoilerplateDraft(draftText)) {
            return userText;
        }
        String clipped = draftText.length() > 800 ? draftText.substring(0, 800) + "…" : draftText;
        return "[机主原话]\n" + userText + "\n\n[前序参考草稿（供电脑端核对参考）]\n" + clipped;
    }

    public static void dispatchEscalatedToMainBrainAsync(Context ctx, String rawInput) {
        dispatchEscalatedToMainBrainAsync(ctx, rawInput, null);
    }

    public static void dispatchEscalatedToMainBrainAsync(Context ctx, String rawInput, String draftReplyMarkdown) {
        String userText = (rawInput != null && !rawInput.trim().isEmpty())
                ? rawInput.trim()
                : extractLastRoleTextFromHistory("user");
        if (userText.isEmpty()) {
            userText = "请接管当前上下文并给出最优解决路径";
        }
        String draftText = (draftReplyMarkdown != null && !draftReplyMarkdown.trim().isEmpty())
                ? draftReplyMarkdown.trim()
                : extractLastRoleTextFromHistory("model");
        String escalatedPrompt = buildEscalatedPrompt(userText, draftText);
        dispatchMultimodalAsync(ctx, escalatedPrompt, null, null, false, true);
    }

    public static void dispatchLocalOnlyOverrideAsync(Context ctx, String originalPrompt) {
        if (ctx == null) return;
        String clean = (originalPrompt != null && !originalPrompt.trim().isEmpty())
                ? originalPrompt.trim()
                : extractLastRoleTextFromHistory("user");
        if (clean.isEmpty()) {
            clean = "请用手机本机后台继续完成刚才的查询";
        }
        dispatchMultimodalInternal(
                ctx, clean, null, null, false, false, true, "[改由手机本机后台查] " + clean);
    }

    /**
     * 用于从「电脑联动」未连上引导页发起的新手提问：跳过已离线的电脑路由，
     * 有手机本地密钥时直接由本机在线 AI 回答，未填密钥时立刻触发离线分步引导。
     */
    public static void dispatchLocalNoviceHelpAsync(Context ctx, String question) {
        if (ctx == null || question == null || question.trim().isEmpty()) return;
        String clean = question.trim();
        dispatchMultimodalInternal(ctx, clean, null, null, false, false, true, clean);
    }

    public static void dispatchRecoveryToExoAsync(
            Context ctx,
            String originalPrompt,
            String modeTag,
            boolean preferFallbackFlash,
            boolean skipMobileTools,
            boolean userApprovedOnce,
            boolean resumeAfterHandoff
    ) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        final String cleanPrompt = (originalPrompt != null && !originalPrompt.trim().isEmpty())
                ? originalPrompt.trim()
                : extractLastRoleTextFromHistory("user");
        final String promptToSend = !cleanPrompt.isEmpty() ? cleanPrompt : "请继续处理刚才未完成的任务";
        final String tag = (modeTag != null && !modeTag.trim().isEmpty()) ? modeTag.trim() : "恢复执行";
        final String sessionId = ensureSessionLoaded(app);

        emitUserTurn(app, sessionId, tag + "：" + promptToSend);

        new Thread(() -> {
            boolean handedOffPending = false;
            HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_RUNNING, null);
            UiSink sStart = activeSink;
            if (sStart != null) sStart.onBusyStateChanged(true);
            OverlayHudManager.updateStatus(app, tag, promptToSend);

            try {
                ExoRemoteClient.DelegateOptions opts = new ExoRemoteClient.DelegateOptions(
                        false, sessionId, resolveSessionTitleForDesktop(app, sessionId, promptToSend));
                opts.preferFallbackFlash = preferFallbackFlash;
                opts.skipMobileTools = skipMobileTools;
                opts.userApprovedOnce = userApprovedOnce;
                opts.resumeAfterHandoff = resumeAfterHandoff;

                ExoRemoteClient.DelegateResult dr = ExoRemoteClient.delegatePromptWithOptions(app, promptToSend, opts);
                if (dr.accepted) {
                    String modelTag = formatExoModelTag(
                            dr.tierUsed, false, dr.desktopModel, dr.desktopSessionScope);
                    String cleanDrReqId = dr.requestId != null ? dr.requestId.trim() : "";
                    if (dr.pending) {
                        String reqId = !cleanDrReqId.isEmpty()
                                ? cleanDrReqId
                                : ("pending_" + UUID.randomUUID().toString());
                        if (isDesktopRequestDelivered(reqId)) {
                            return;
                        }
                        PENDING_DESKTOP_TURNS.put(reqId, new PendingDesktopTurn(
                                reqId, sessionId, promptToSend, modelTag, false,
                                false, "", false, false));
                        handedOffPending = true;
                        OverlayHudManager.updateStatus(app, "电脑端重新处理中…", promptToSend);
                        emitSystemNote(app, sessionId, tag + "：电脑端已接单处理，完成后会自动送回本对话…");
                        ExoRemoteClient.watchPendingReplyAsync(app, reqId);
                        return;
                    }
                    if (!cleanDrReqId.isEmpty() && !tryClaimDesktopRequestDelivery(cleanDrReqId)) {
                        return;
                    }
                    appendTextPairToHistory(promptToSend, dr.replyMarkdown);
                    HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                    OverlayHudManager.updateStatus(app, modelTag,
                            dr.replyMarkdown.length() > 100 ? dr.replyMarkdown.substring(0, 100) + "…" : dr.replyMarkdown);
                    emitAssistantMessage(app, sessionId, dr.replyMarkdown, modelTag);
                    return;
                }

                String reason = firstNonEmptyStr(
                        dr.humanReason,
                        simplifyFailoverReason(dr.replyMarkdown != null ? dr.replyMarkdown : ""),
                        "电脑端暂未受理恢复请求");
                String kind = normalizeFailureKind(dr.failureKind, dr.approvalId, dr.handoffPackage);
                HarnessSessionStore.FailureMeta meta = new HarnessSessionStore.FailureMeta(
                        kind,
                        dr.stepReached,
                        reason,
                        promptToSend,
                        dr.handoffPackage,
                        dr.approvalId,
                        dr.requestId
                );
                emitFailureCard(app, sessionId, meta);
                OverlayHudManager.updateStatus(app, "恢复未完成", reason);
            } catch (Throwable t) {
                String reason = t.getMessage() != null ? t.getMessage() : t.getClass().getSimpleName();
                HarnessSessionStore.FailureMeta meta = new HarnessSessionStore.FailureMeta(
                        FAILURE_TOOL_FAILED, "", reason, promptToSend, "", "", "");
                emitFailureCard(app, sessionId, meta);
                OverlayHudManager.updateStatus(app, "恢复未完成", reason);
            } finally {
                if (!handedOffPending) {
                    HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
                    UiSink sEnd = activeSink;
                    if (sEnd != null) sEnd.onBusyStateChanged(false);
                }
            }
        }, "sm_exo_recovery").start();
    }

    public static void dispatchMultimodalAsync(
            Context ctx,
            String rawInput,
            String imageJpegB64,
            byte[] audioWavBytes,
            boolean fromVoiceWake
    ) {
        dispatchMultimodalAsync(ctx, rawInput, imageJpegB64, audioWavBytes, fromVoiceWake, false, null);
    }

    public static void dispatchMultimodalAsync(
            Context ctx,
            String rawInput,
            String imageJpegB64,
            byte[] audioWavBytes,
            boolean fromVoiceWake,
            boolean forceEscalateMainBrain
    ) {
        dispatchMultimodalAsync(ctx, rawInput, imageJpegB64, audioWavBytes, fromVoiceWake, forceEscalateMainBrain, null);
    }

    public static void dispatchMultimodalAsync(
            Context ctx,
            String rawInput,
            String imageJpegB64,
            byte[] audioWavBytes,
            boolean fromVoiceWake,
            boolean forceEscalateMainBrain,
            List<HarnessSessionStore.Attachment> preSavedAttachments
    ) {
        dispatchMultimodalInternal(
                ctx, rawInput, imageJpegB64, audioWavBytes, fromVoiceWake, forceEscalateMainBrain, false, null, preSavedAttachments);
    }

    static String resolveUserDisplayTurn(
            String rawInput,
            boolean hasImage,
            boolean hasAudio,
            boolean forceEscalateMainBrain,
            String userDisplayOverride
    ) {
        if (userDisplayOverride != null && !userDisplayOverride.trim().isEmpty()) {
            return userDisplayOverride.trim();
        }
        String trimmed = rawInput != null ? rawInput.trim() : "";
        if (hasAudio && (trimmed.isEmpty()
                || trimmed.startsWith("请结合本机资产卡听取这段语音指令")
                || "请听取并执行语音指令".equals(trimmed))) {
            return "";
        }
        if (trimmed.isEmpty()) {
            return "";
        }
        if (forceEscalateMainBrain) {
            return "[请电脑仔细想一想] " + trimmed;
        }
        return trimmed;
    }

    private static void dispatchMultimodalInternal(
            Context ctx,
            String rawInput,
            String imageJpegB64,
            byte[] audioWavBytes,
            boolean fromVoiceWake,
            boolean forceEscalateMainBrain,
            boolean bypassExoForThisTurn,
            String userDisplayOverride
    ) {
        dispatchMultimodalInternal(
                ctx, rawInput, imageJpegB64, audioWavBytes, fromVoiceWake, forceEscalateMainBrain, bypassExoForThisTurn, userDisplayOverride, null);
    }

    private static void dispatchMultimodalInternal(
            Context ctx,
            String rawInput,
            String imageJpegB64,
            byte[] audioWavBytes,
            boolean fromVoiceWake,
            boolean forceEscalateMainBrain,
            boolean bypassExoForThisTurn,
            String userDisplayOverride,
            List<HarnessSessionStore.Attachment> preSavedAttachments
    ) {
        boolean hasImage = imageJpegB64 != null && !imageJpegB64.isEmpty();
        boolean hasAudio = audioWavBytes != null && audioWavBytes.length > 0;
        boolean hasPreSaved = preSavedAttachments != null && !preSavedAttachments.isEmpty();
        if (ctx == null || (!hasImage && !hasAudio && !hasPreSaved && (rawInput == null || rawInput.trim().isEmpty()))) return;

        final Context app = ctx.getApplicationContext();
        final String text = (rawInput != null && !rawInput.trim().isEmpty())
                ? rawInput.trim()
                : (hasImage ? "请帮我查看并处理这张图片里的内容" : "请听取并执行语音指令");
        final ExoStreamHub.ExplicitTarget pinned = ExoStreamHub.explicitTarget();
        if (pinned == null && !hasImage && !hasAudio && !hasPreSaved && !forceEscalateMainBrain && handleUserCommand(app, text)) {
            return;
        }
        final String sessionId = ensureSessionLoaded(app);

        if (!hasImage && !hasAudio && !hasPreSaved && ExecutionGuard.isHumanTakeoverCommand(text)) {
            emitUserTurn(app, sessionId, text);
            requestHumanTakeover(app, text);
            return;
        }

        // 将并发保护锁前置到整个回合（覆盖 Stage 0 / Stage 1 电脑路由 / Stage 2 本地循环），
        // 防止电脑任务运行期间连发两句并发覆写流式气泡或裸写非线程安全 SESSION_HISTORY
        if (!agentLoopRunning.compareAndSet(false, true)) {
            if (!hasImage && !hasAudio && !hasPreSaved) {
                injectUserSteer(app, text);
            } else {
                String msg = "上一轮任务还在执行中，请等几秒完成或先停止后再发送图片或语音。";
                emitSystemNote(app, sessionId, msg);
                OverlayHudManager.updateStatus(app, "任务执行中", msg);
            }
            return;
        }
        activeRunningSessionId = sessionId;
        activeTurnMode = TURN_MODE_LOCAL;
        activeDesktopHostId = "";
        activeDesktopAgentId = "";
        activeDesktopSessionId = "";
        activeDesktopWorkspaceDir = "";
        emergencyStopRequested = false;

        final boolean awaitingLocalResume = !hasImage && !hasAudio && !hasPreSaved
                && (ExecutionGuard.isAwaitingResumeAfterTakeover()
                || isSessionWaitingHumanCheckpoint(app, sessionId));
        final boolean forceLocalCheckpointResume =
                isCheckpointOrTakeoverResumeCommand(text, awaitingLocalResume);
        String resolvedResumePrefix = "";
        if (forceLocalCheckpointResume) {
            resolvedResumePrefix = ExecutionGuard.consumeResumePromptPrefix();
            if (resolvedResumePrefix == null || resolvedResumePrefix.isEmpty()) {
                resolvedResumePrefix = CHECKPOINT_RESUME_PROMPT_PREFIX;
            }
        }
        final String resumePrefix = resolvedResumePrefix;
        final String effectiveText = resumePrefix.isEmpty() ? text : (resumePrefix + text);
        final boolean localOnlyConstraint = ExecutionGuard.shouldEnforceLocalOnly(
                ExecutionGuard.isExplicitOfflineModeEnabled(), text);

        List<HarnessSessionStore.Attachment> turnAttachments = new ArrayList<>();
        if (hasPreSaved) {
            for (HarnessSessionStore.Attachment att : preSavedAttachments) {
                if (att != null) turnAttachments.add(att);
            }
        } else {
            if (hasImage) {
                HarnessSessionStore.Attachment imgAtt =
                        ChatAttachmentMedia.saveJpegBase64AsAttachment(app, imageJpegB64, "图片.jpg");
                if (imgAtt != null) turnAttachments.add(imgAtt);
            }
            if (hasAudio) {
                HarnessSessionStore.Attachment audAtt =
                        ChatAttachmentMedia.saveAudioAttachment(app, audioWavBytes, "语音消息.wav");
                if (audAtt != null) {
                    turnAttachments.add(audAtt);
                } else {
                    turnAttachments.add(new HarnessSessionStore.Attachment(
                            HarnessSessionStore.Attachment.KIND_AUDIO, "", "语音消息", audioWavBytes.length));
                }
            }
        }

        String displayTurn = resolveUserDisplayTurn(
                rawInput, hasImage || hasPreSaved, hasAudio, forceEscalateMainBrain, userDisplayOverride);

        emitUserTurn(app, sessionId, displayTurn, turnAttachments);

        Thread turnThread = new Thread(() -> {
            activeTurnThread = Thread.currentThread();
            final ExecutionGuard.ExecutionContext turnCtx = ExecutionGuard.beginTurn(localOnlyConstraint);
            ExecutionGuard.bindThreadTurn(turnCtx);
            boolean waitingHumanCheckpoint = false;
            boolean handedOffPendingToDesktop = false;
            boolean engineProgressActive = false;
            boolean desktopProgressNotifStarted = false;
            boolean desktopCompletedNotifSent = false;
            HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_RUNNING, null);
            UiSink sTurnStart = activeSink;
            if (sTurnStart != null) sTurnStart.onBusyStateChanged(true);
            try {
            // Stage 0: <1ms 本地快匹配拦截（仅纯文本直达，强制升维或本地 Checkpoint 续跑时不拦截）
            if ((pinned == null || localOnlyConstraint) && !forceLocalCheckpointResume
                    && !hasImage && !hasAudio && !forceEscalateMainBrain) {
                FastNluEngine.FastResult fast = FastNluEngine.tryExecuteLocal(app, text);
                if (fast.matched) {
                    String suffix = localOnlyConstraint ? "\n（已按要求仅在手机本地完成，未上传任何内容）" : "";
                    String histNote = (fast.summary != null && fast.badge != null && fast.summary.startsWith(fast.badge))
                            ? (fast.summary + suffix)
                            : ("[本地秒执行] " + fast.badge + "：" + fast.summary + suffix);
                    appendTextPairToHistory(text, histNote);
                    HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                    OverlayHudManager.updateStatus(app, fast.badge, fast.summary);
                    emitFastReflexHit(app, sessionId, fast);
                    if (localOnlyConstraint) {
                        emitSystemNote(app, sessionId, "已按要求仅在手机本地完成，未上传任何内容。");
                    }
                    maybeSpeakAndScheduleContinuousTurn(app, fast.summary, fromVoiceWake, false);
                    return;
                }
            }

            // Stage 0.25: F3 NaturalIntentBridge 自然语言意图桥（零 / 命令、零 @ 语法，存在候选歧义时绝不盲猜乱发）
            if (pinned == null && !forceLocalCheckpointResume && !hasImage && !hasAudio && !forceEscalateMainBrain) {
                UiSink intentSink = activeSink;
                boolean desktopOnlineForIntent = !ConfigManager.isCleanShieldStealthActive(app) && (
                        ExoStreamHub.isStreamConnected()
                                || ExoRemoteClient.isUsbDirectDetected()
                                || (intentSink != null && intentSink.isDesktopOnlineCachedForRouting()));
                NaturalIntentBridge.IntentAnalysis intent = analyzeNaturalIntentForTurn(
                        app, text, desktopOnlineForIntent, unifiedSessionsSnapshot, activeViewStateSnapshot);
                if (hasAmbiguousIntentCandidates(intent)) {
                    String note = !intent.humanFallbackNote.isEmpty()
                            ? intent.humanFallbackNote
                            : "检测到多个可能目标，请先点选确认后再继续。";
                    emitSystemNote(app, sessionId, note);
                    if (intentSink != null) {
                        intentSink.onNaturalIntentCandidates(intent, text);
                    }
                    return;
                }
                if (LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP.equals(intent.suggestedToolName)
                        && !intent.requiresRoomSelection
                        && !intent.suggestedRoomId.isEmpty()
                        && (intent.useCachedMessagesOnly || localOnlyConstraint)) {
                    HarnessV2Contracts.CatchupBrief brief =
                            LocalUtilityToolPack.fetchSuggestedCatchup(intent, null, SHARED_UTILITY_STATE);
                    String briefMd = formatCatchupBriefMarkdown(brief);
                    emitAssistantMessage(app, sessionId, briefMd, "群聊三句速览（本机缓存）");
                    return;
                }
                if (!localOnlyConstraint
                        && LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC.equals(intent.suggestedToolName)) {
                    LocalUtilityToolPack.MultiBrainTopicRequest topicReq =
                            new LocalUtilityToolPack.MultiBrainTopicRequest(
                                    text,
                                    NaturalIntentBridge.isAnonymousDiscussionHint(text),
                                    NaturalIntentBridge.extractPreferredModelHints(text),
                                    "",
                                    "",
                                    LocalUtilityToolPack.DEFAULT_DELEGATE_TIMEOUT_MS,
                                    "",
                                    NaturalIntentBridge.isBlindFirstRoundHint(text));
                    LocalUtilityToolPack.DesktopTransportPort pairedPort =
                            desktopOnlineForIntent ? tryBuildPairedDesktopPort(app, Collections.emptyList()) : null;
                    if (pairedPort != null) {
                        LocalUtilityToolPack.MultiBrainTopicResult topicRes =
                                LocalUtilityToolPack.startMultiBrainTopic(topicReq, pairedPort);
                        if (topicRes.ok) {
                            String replyMd = formatMultiBrainTopicReplyMarkdown(topicRes);
                            appendTextPairToHistory(text, replyMd);
                            HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                            emitToolAudit(app, sessionId, true, "发起多脑自由议题", topicRes.toJson().toString());
                            emitAssistantMessage(app, sessionId, replyMd, "多脑自由议题");
                            if (intentSink != null) {
                                intentSink.onMultiBrainTopicReady(topicRes);
                            }
                            return;
                        }
                        if (!topicRes.offline) {
                            String failMd = formatMultiBrainTopicReplyMarkdown(topicRes);
                            appendTextPairToHistory(text, failMd);
                            HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                            emitToolAudit(app, sessionId, false, "发起多脑自由议题", topicRes.toJson().toString());
                            emitAssistantMessage(app, sessionId, failMd, "多脑自由议题");
                            return;
                        }
                    }
                    ModelProfileManager.syncPrimaryFromPrefs(app);
                    String localKeyNow = ModelProfileManager.getApiKeyForSlot(app, "primary");
                    if (localKeyNow.isEmpty()) {
                        LocalUtilityToolPack.MultiBrainTopicResult offlineRes =
                                LocalUtilityToolPack.startMultiBrainTopic(topicReq, null);
                        String offlineMd = formatMultiBrainTopicReplyMarkdown(offlineRes);
                        appendTextPairToHistory(text, offlineMd);
                        HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                        emitAssistantMessage(app, sessionId, offlineMd, "单脑离线说明");
                        if (intentSink != null) {
                            intentSink.onMultiBrainTopicReady(offlineRes);
                        }
                        return;
                    }
                    emitSystemNote(app, sessionId,
                            "当前电脑未连接，仅手机单脑在线，暂无法拉起多台电脑模型一起讨论。先由手机单脑整理一版初稿，也可记为本机待讨论议题，连上电脑后再一键拉群。");
                }
            }

            // Stage 0.5: 路由层隐私硬锁（localOnly == true 时物理阻断一切云端模型与电脑远端发送）
            if (localOnlyConstraint) {
                if (hasImage) {
                    emitSystemNote(app, sessionId, "已按要求留在本机处理：正在离线识别图片文字，原图不会上传。");
                    LocalOcrEngine.OcrResult ocr = LocalOcrEngine.recognizeJpegBase64Sync(
                            app, imageJpegB64, 0, 0, LocalOcrEngine.COLD_START_TIMEOUT_MS);
                    String ocrReply = (ocr != null && ocr.hasReadableText())
                            ? ("离线识别结果（原图仅留在本机，未上传）：\n\n" + ocr.compactText)
                            : "已在手机本地完成识别，但图片中没有检出清晰文字（原图未上传）。";
                    emitAssistantMessage(app, sessionId, ocrReply, "本机离线识字");
                    return;
                }
                String localBoundaryMsg = "已按你的要求阻止上传，本次内容没有发往任何云端模型或远端电脑。\n"
                        + "当前在手机完全离线、零上传的前提下可直接完成：离线提取图片文字、记录/查看本地备忘、打开已缓存文件。\n"
                        + "如果这条内容允许交由已选助手在线处理，去掉「别传到网上 / 仅本机」限制再发一次即可。";
                emitSystemNote(app, sessionId, localBoundaryMsg);
                return;
            }

            // Stage 1: 单一路由决策真值源（auto 有本地密钥时优先本机；prefer_exo/desktop_first 优先电脑；local_only 仅本机；Checkpoint 续跑强制本机）
            ModelProfileManager.syncPrimaryFromPrefs(app);
            final String apiKey = ModelProfileManager.getApiKeyForSlot(app, "primary");
            final String routeMode = normalizeRouteMode(ConfigManager.getExoRouteMode(app));
            final boolean exoEnabled = ConfigManager.isPartEnabled(app, "exo-remote");
            final boolean stealthActive = ConfigManager.isCleanShieldStealthActive(app);
            final ExoHostProfileStore.HostProfile activeEngineHost = !stealthActive
                    ? ExoHostProfileStore.getActiveHost(app) : null;
            final boolean hasEngineHost = activeEngineHost != null && activeEngineHost.hasAnyEndpoint();
            final boolean hasExoPair = !stealthActive && !ConfigManager.getHubToken(app).isEmpty();
            final boolean hasConfiguredDesktop = hasEngineHost || hasExoPair;
            if (!forceLocalCheckpointResume && pinned != null && (!hasEngineHost
                    || !pinned.matches(activeEngineHost.hostId, activeEngineHost.selectedAgentHostId)
                    || !exoEnabled || bypassExoForThisTurn || forceEscalateMainBrain || ROUTE_MODE_LOCAL_ONLY.equals(routeMode))) {
                emitSystemNote(app, sessionId, "当前无法按所选电脑对话发送，未转给其他助手。请从顶部重新选择目标。");
                return;
            }
            final TurnRouteDecision routeDecision = resolveTurnRoute(
                    bypassExoForThisTurn,
                    stealthActive,
                    exoEnabled,
                    hasConfiguredDesktop,
                    routeMode,
                    forceEscalateMainBrain,
                    !apiKey.isEmpty(),
                    pinned != null,
                    forceLocalCheckpointResume);
            final boolean shouldRouteExo = routeDecision.routeToDesktop;
            String exoFailDetail = "";
            ExoRemoteClient.DelegateResult failedDr = null;

            if (shouldRouteExo && exoEnabled && hasConfiguredDesktop) {
                activeTurnMode = TURN_MODE_DESKTOP;
                activeDesktopHostId = activeEngineHost != null ? activeEngineHost.hostId : "";
                activeDesktopAgentId = pinned != null
                        ? pinned.hostId
                        : (activeEngineHost != null ? activeEngineHost.selectedAgentHostId : "");
                activeDesktopSessionId = pinned != null ? pinned.sessionId : "";
                activeDesktopWorkspaceDir = pinned != null ? pinned.workspaceDir : "";

                String cachedHttpExoPrompt = null;
                String sessionTitle = resolveSessionTitleForDesktop(app, sessionId, text);
                boolean skipLegacyStage1B = false;

                // Stage 1A-Stream: 优先走阶段二全双工 E2EE 实时流（session.send -> session.delta 实时流式气泡 -> session.send_ack）
                if (hasEngineHost && !forceEscalateMainBrain && ExoStreamHub.connectedToComputer(activeEngineHost.hostId)) {
                    String targetAgentId = pinned != null ? pinned.hostId : activeEngineHost.selectedAgentHostId;
                    String targetAgentName = activeEngineHost.selectedAgentHostName;
                    String streamActorTag = formatDesktopEngineActorTag(
                            activeEngineHost.hostName, targetAgentName, true);
                    UiSink sStreamProg = activeSink;
                    if (sStreamProg != null) {
                        engineProgressActive = true;
                        sStreamProg.onEngineProgressState(true, targetAgentName,
                                "正在经全双工实时流发往 " + targetAgentName,
                                "目标主机：" + activeEngineHost.hostName + " · 端到端加密实时流");
                    }
                    desktopProgressNotifStarted = true;
                    ExoNotificationSync.showTaskProgress(
                            app,
                            "engine_chat",
                            "正在由 " + targetAgentName + " 实时处理",
                            "目标主机：" + activeEngineHost.hostName,
                            0,
                            0,
                            true);
                    JSONArray streamAttachments = hasImage
                            ? ExoStreamHub.buildImageAttachmentsJson(imageJpegB64)
                            : null;
                    String streamText = effectiveText;
                    if (hasAudio) {
                        cachedHttpExoPrompt = buildExoPromptWithAttachments(app, effectiveText, null, audioWavBytes);
                        streamText = cachedHttpExoPrompt;
                    }
                    String inputMode = (fromVoiceWake || hasAudio) ? "voice" : "text";
                    String targetSid = pinned != null ? pinned.sessionId : "";
                    String targetWs = pinned != null ? pinned.workspaceDir : "";
                    ExoStreamHub.StreamSendResult sr = ExoStreamHub.sendToComputer(
                            activeEngineHost.hostId,
                            targetAgentId,
                            targetSid,
                            targetWs,
                            streamText,
                            inputMode,
                            streamAttachments,
                            streamActorTag,
                            ExoStreamHub.DEFAULT_SEND_TIMEOUT_MS);
                    if (emergencyStopRequested || turnCtx.isCancelled()) {
                        return;
                    }
                    if (sr.sentOverStream) {
                        UiSink sDoneStream = activeSink;
                        if (sDoneStream != null) {
                            sDoneStream.onEngineProgressState(false, "", "", "");
                            engineProgressActive = false;
                        }
                        if (sr.ok) {
                            String ch = ExoStreamHub.getActiveChannel();
                            if (sDoneStream != null && !ch.isEmpty()) {
                                sDoneStream.onEngineChannelUsed(ch, true);
                            }
                            if (sr.receipt != null && sr.receipt.queued) {
                                ExoNotificationSync.cancelTaskProgress(app, "engine_chat");
                                desktopProgressNotifStarted = false;
                                HarnessSessionStore.appendTimelineEvent(app, sessionId, HarnessSessionStore.TYPE_SYSTEM,
                                        "投递回执", sr.reply, true, null);
                                startQueuedReplyTracking(
                                        app,
                                        activeEngineHost,
                                        sessionId,
                                        !sr.hostId.isEmpty() ? sr.hostId : targetAgentId,
                                        !sr.sessionId.isEmpty() ? sr.sessionId : targetSid,
                                        targetWs,
                                        sr.requestId,
                                        sr.receipt.deliveryId,
                                        streamActorTag,
                                        streamText);
                                return;
                            }
                            String replyText = !sr.reply.isEmpty() ? sr.reply : "已收到电脑端实时响应。";
                            desktopCompletedNotifSent = true;
                            ExoNotificationSync.completeTaskProgress(
                                    app,
                                    "engine_chat",
                                    !MainActivity.isChatForegroundVisible(),
                                    streamActorTag + " 已完成",
                                    replyText);
                            appendTextPairToHistory(streamText, replyText);
                            HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                            OverlayHudManager.updateStatus(app, streamActorTag,
                                    replyText.length() > 100 ? replyText.substring(0, 100) + "…" : replyText);
                            if (!sr.streamedAnyDelta) {
                                emitAssistantMessage(app, sessionId, replyText, streamActorTag);
                            } else {
                                HarnessSessionStore.appendTimelineEvent(
                                        app, sessionId, HarnessSessionStore.TYPE_ASSISTANT,
                                        streamActorTag, replyText, true, null);
                            }
                            maybeSpeakAndScheduleContinuousTurn(app, replyText, fromVoiceWake, false);
                            return;
                        }
                        if (sr.outcomeUnknown) {
                            String unknownNotice = !sr.reply.isEmpty()
                                    ? "连接在中途短暂波动，已保留上方实时收到的内容；为避免重复执行未自动重发，请稍候或核对电脑端状态。"
                                    : "指令已通过实时流发往电脑，但等待结束回执超时；为避免重复执行已停止自动重发，请核对电脑端状态。";
                            if (!sr.reply.isEmpty()) {
                                appendTextPairToHistory(streamText, sr.reply);
                                HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                                HarnessSessionStore.appendTimelineEvent(
                                        app, sessionId, HarnessSessionStore.TYPE_ASSISTANT,
                                        streamActorTag, sr.reply, true, null);
                            }
                            OverlayHudManager.updateStatus(app, "实时流等待超时", "未自动重发以防重复执行");
                            emitSystemNote(app, sessionId, unknownNotice);
                            return;
                        }
                        String streamErrMsg = !sr.error.isEmpty()
                                ? ("电脑实时流返回异常：" + sr.error)
                                : "电脑实时流处理未完成，请稍后重试。";
                        OverlayHudManager.updateStatus(app, "电脑实时流未完成", streamErrMsg);
                        emitSystemNote(app, sessionId, streamErrMsg);
                        return;
                    }
                    // 若发送前 WS 刚好断开（sentOverStream == false），无缝跌落到下方 HTTP 通道，且完整保留原图附件
                }

                // Stage 1A: 引擎级原生多宿主接口 POST /api/exoskeleton/mobile/chat（USB/LAN/REMOTE E2EE 全自动，含原图安全透传）
                if (hasEngineHost && !forceEscalateMainBrain) {
                    if (emergencyStopRequested || turnCtx.isCancelled()) {
                        return;
                    }
                    String targetAgentId = pinned != null ? pinned.hostId : activeEngineHost.selectedAgentHostId;
                    String targetAgentName = activeEngineHost.selectedAgentHostName;
                    UiSink sProg = activeSink;
                    if (sProg != null) {
                        engineProgressActive = true;
                        sProg.onEngineProgressState(true, targetAgentName,
                                "正在由 " + targetAgentName + " 处理",
                                "目标主机：" + activeEngineHost.hostName + " · 原生竖屏直连");
                    }
                    desktopProgressNotifStarted = true;
                    ExoNotificationSync.showTaskProgress(
                            app,
                            "engine_chat",
                            "正在由 " + targetAgentName + " 处理",
                            "目标主机：" + activeEngineHost.hostName,
                            0,
                            0,
                            true);
                    ExoRemoteClient.EngineChatResult ecr = null;
                    String httpPromptUsed = effectiveText;
                    String reqId = UUID.randomUUID().toString();
                    boolean canUploadPinnedImage = hasImage
                            && pinned != null
                            && pinned.sessionId != null && !pinned.sessionId.trim().isEmpty()
                            && targetAgentId != null && !targetAgentId.trim().isEmpty()
                            && !"auto".equalsIgnoreCase(targetAgentId.trim());
                    if (canUploadPinnedImage) {
                        ecr = sendPinnedImageChatOverHttp(
                                app, activeEngineHost, targetAgentId, pinned.sessionId,
                                pinned.workspaceDir, effectiveText, imageJpegB64, reqId);
                    }
                    if (ecr == null) {
                        if (cachedHttpExoPrompt == null) {
                            cachedHttpExoPrompt = buildExoPromptWithAttachments(app, effectiveText, imageJpegB64, audioWavBytes);
                        }
                        httpPromptUsed = cachedHttpExoPrompt;
                        ecr = ExoRemoteClient.sendEngineChat(
                                app, activeEngineHost, targetAgentId, pinned != null ? pinned.sessionId : "",
                                pinned != null ? pinned.workspaceDir : "", httpPromptUsed, reqId);
                    }
                    if (emergencyStopRequested || turnCtx.isCancelled()) {
                        return;
                    }
                    if (ecr.ok) {
                        UiSink sCh = activeSink;
                        if (sCh != null) {
                            sCh.onEngineChannelUsed(ecr.channelUsed, ecr.encrypted);
                        }
                        String actorTag = formatDesktopEngineActorTag(ecr.hostName, targetAgentName, ecr.encrypted);
                        if (!ecr.questions.isEmpty()) {
                            UiSink sQ = activeSink;
                            if (sQ != null) sQ.onEngineQuestionsReceived(ecr.questions);
                        }
                        if (ecr.queued) {
                            if (sCh != null) {
                                sCh.onEngineProgressState(false, "", "", "");
                                engineProgressActive = false;
                            }
                            ExoNotificationSync.cancelTaskProgress(app, "engine_chat");
                            desktopProgressNotifStarted = false;
                            emitSystemNote(app, sessionId, ecr.reply.trim().isEmpty() ? "已排队，等待电脑签收。" : ecr.reply);
                            String queuedDeliveryId = (ecr.receipt != null && !ecr.receipt.deliveryId.isEmpty())
                                    ? ecr.receipt.deliveryId : ecr.taskId;
                            startQueuedReplyTracking(
                                    app,
                                    activeEngineHost,
                                    sessionId,
                                    !ecr.hostId.isEmpty() ? ecr.hostId : targetAgentId,
                                    pinned != null ? pinned.sessionId : "",
                                    pinned != null ? pinned.workspaceDir : "",
                                    reqId,
                                    queuedDeliveryId,
                                    actorTag,
                                    httpPromptUsed);
                            return;
                        }
                        UiSink sDone = activeSink;
                        if (sDone != null) {
                            sDone.onEngineProgressState(false, "", "", "");
                            engineProgressActive = false;
                        }
                        String replyText = !ecr.reply.trim().isEmpty() ? ecr.reply.trim() : "已收到引擎响应。";
                        desktopCompletedNotifSent = true;
                        ExoNotificationSync.completeTaskProgress(
                                app,
                                "engine_chat",
                                !MainActivity.isChatForegroundVisible(),
                                actorTag + " 已完成",
                                replyText);
                        appendTextPairToHistory(httpPromptUsed, replyText);
                        HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                        OverlayHudManager.updateStatus(app, actorTag,
                                replyText.length() > 100 ? replyText.substring(0, 100) + "…" : replyText);
                        emitAssistantMessageWithMemoryRefs(app, sessionId, replyText, actorTag, ecr.memoryRefs);
                        maybeSpeakAndScheduleContinuousTurn(app, replyText, fromVoiceWake, false);
                        return;
                    }
                    UiSink sEnd = activeSink;
                    if (sEnd != null) {
                        sEnd.onEngineProgressState(false, "", "", "");
                        engineProgressActive = false;
                    }
                    if (ecr.outcomeUnknown) {
                        String unknownNotice = "指令已发往电脑，但等待回复超时；为避免重复执行已停止自动重发，请先查看电脑端当前状态。";
                        OverlayHudManager.updateStatus(app, "等待回复超时", "未自动重发以防重复执行");
                        emitSystemNote(app, sessionId, unknownNotice);
                        return;
                    }
                    if (pinned != null) {
                        String detail = ecr.error != null && !ecr.error.trim().isEmpty() ? ecr.error.trim() : "电脑没有确认投递";
                        emitSystemNote(app, sessionId, "所选对话未确认收到。未新建对话，也未转交其他助手。" + detail);
                        return;
                    }
                    if (ecr.status != 404) {
                        boolean isAuthErr = (ecr.status == 401 || ecr.status == 403);
                        if (!isAuthErr) {
                            notifyDesktopConnectionLost(app, activeEngineHost,
                                    ecr.error != null && !ecr.error.trim().isEmpty() ? ecr.error.trim() : "engine_unreachable");
                        }
                        if (!isAuthErr && !apiKey.isEmpty()) {
                            skipLegacyStage1B = true;
                            emitSystemNote(app, sessionId, "电脑当前未连上，已自动改用手机本机模型处理。");
                        } else {
                            String detailErr = (ecr.error != null && !ecr.error.trim().isEmpty())
                                    ? "（" + ecr.error.trim() + "）" : "";
                            exoFailDetail = isAuthErr
                                    ? "电脑引擎拒绝了当前令牌，请在连接电脑弹窗里重新粘贴配对链接"
                                    : "暂未连上电脑外骨骼引擎，请检查电脑是否开机或切换网络通道" + detailErr;
                            OverlayHudManager.updateStatus(app, "暂未连上电脑引擎", exoFailDetail);
                            emitSystemNote(app, sessionId, exoFailDetail);
                            return;
                        }
                    }
                }

                // Stage 1B: 兼容旧版桌面工作台 (/api/workbench-v2)
                if (!skipLegacyStage1B && hasExoPair) {
                    if (emergencyStopRequested || turnCtx.isCancelled()) {
                        return;
                    }
                    if (cachedHttpExoPrompt == null) {
                        cachedHttpExoPrompt = buildExoPromptWithAttachments(app, effectiveText, imageJpegB64, audioWavBytes);
                    }
                    String exoPrompt = cachedHttpExoPrompt;
                    UiSink sOldProg = activeSink;
                    if (sOldProg != null) {
                        engineProgressActive = true;
                        String pcName = ConfigManager.getDesktopName(app);
                        sOldProg.onEngineProgressState(true,
                                !pcName.isEmpty() ? pcName : "电脑工作台",
                                "正在由 " + (!pcName.isEmpty() ? pcName : "电脑") + " 处理",
                                "连接模式：" + routeMode);
                    }
                    ExoRemoteClient.DelegateResult dr = ExoRemoteClient.delegatePromptToExo(
                            app, exoPrompt, forceEscalateMainBrain, sessionId, sessionTitle);
                    if (sOldProg != null && (!dr.accepted || !dr.pending)) {
                        sOldProg.onEngineProgressState(false, "", "", "");
                        engineProgressActive = false;
                    }
                    if (emergencyStopRequested || turnCtx.isCancelled()) {
                        return;
                    }
                    if (dr.accepted) {
                        String modelTag = formatExoModelTag(
                                dr.tierUsed, forceEscalateMainBrain, dr.desktopModel, dr.desktopSessionScope);
                        String cleanDrReqId = dr.requestId != null ? dr.requestId.trim() : "";
                        if (dr.pending) {
                            String reqId = !cleanDrReqId.isEmpty()
                                    ? cleanDrReqId
                                    : ("pending_" + UUID.randomUUID().toString());
                            if (isDesktopRequestDelivered(reqId)) {
                                return;
                            }
                            PENDING_DESKTOP_TURNS.put(reqId, new PendingDesktopTurn(
                                    reqId, sessionId, exoPrompt, modelTag, fromVoiceWake,
                                    false, "", forceEscalateMainBrain, false));
                            handedOffPendingToDesktop = true;
                            OverlayHudManager.updateStatus(app, "电脑端思考中…", text);
                            emitSystemNote(app, sessionId, "电脑端 AI 正在思考，完成后会自动把完整回答送回本对话…");
                            ExoRemoteClient.watchPendingReplyAsync(app, reqId);
                            return;
                        }
                        if (!cleanDrReqId.isEmpty() && !tryClaimDesktopRequestDelivery(cleanDrReqId)) {
                            return;
                        }
                        appendTextPairToHistory(exoPrompt, dr.replyMarkdown);
                        HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                        OverlayHudManager.updateStatus(app, modelTag,
                                dr.replyMarkdown.length() > 100 ? dr.replyMarkdown.substring(0, 100) + "…" : dr.replyMarkdown);
                        emitAssistantMessage(app, sessionId, dr.replyMarkdown, modelTag);
                        maybeSpeakAndScheduleContinuousTurn(app, dr.replyMarkdown, fromVoiceWake, false);
                        return;
                    }
                    failedDr = dr;
                    exoFailDetail = dr.replyMarkdown != null ? dr.replyMarkdown : "";
                    boolean hasStructuredBlocker = !dr.failureKind.isEmpty() || !dr.approvalId.isEmpty();
                    boolean canSoftFallbackToLocalAi = !apiKey.isEmpty()
                            && !forceEscalateMainBrain
                            && (dr.approvalId == null || dr.approvalId.isEmpty())
                            && (dr.handoffPackage == null || dr.handoffPackage.isEmpty())
                            && (!hasStructuredBlocker
                                    || "desktop_unreachable".equalsIgnoreCase(dr.failureKind)
                                    || "network_error".equalsIgnoreCase(dr.failureKind)
                                    || "offline".equalsIgnoreCase(dr.failureKind)
                                    || "timeout".equalsIgnoreCase(dr.failureKind));
                    if (canSoftFallbackToLocalAi) {
                        notifyDesktopConnectionLost(app, activeEngineHost,
                                !dr.failureKind.isEmpty() ? dr.failureKind : "desktop_unreachable");
                        emitSystemNote(app, sessionId, "电脑当前未连上，已自动改用手机本机模型处理。");
                    } else if (hasStructuredBlocker || ROUTE_MODE_PREFER_EXO.equals(routeMode) || forceEscalateMainBrain) {
                        if ("desktop_unreachable".equalsIgnoreCase(dr.failureKind)
                                || "network_error".equalsIgnoreCase(dr.failureKind)
                                || "offline".equalsIgnoreCase(dr.failureKind)
                                || "timeout".equalsIgnoreCase(dr.failureKind)) {
                            notifyDesktopConnectionLost(app, activeEngineHost, dr.failureKind);
                        }
                        if (apiKey.isEmpty() && !hasImage && !hasAudio
                                && (dr.approvalId == null || dr.approvalId.isEmpty())) {
                            String offlineGuide = SelfExplainGuide.tryBuildOfflineGuideReply(text);
                            if (offlineGuide != null && !offlineGuide.isEmpty()) {
                                appendTextPairToHistory(text, offlineGuide);
                                HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                                OverlayHudManager.updateStatus(app, "随身新手引导", "已为你整理好上手步骤");
                                emitAssistantMessage(app, sessionId, offlineGuide, "随身新手引导");
                                return;
                            }
                        }
                        String humanReason = firstNonEmptyStr(
                                dr.humanReason,
                                simplifyFailoverReason(exoFailDetail),
                                "电脑端本次未能完成");
                        String kind = normalizeFailureKind(dr.failureKind, dr.approvalId, dr.handoffPackage);
                        HarnessSessionStore.FailureMeta meta = new HarnessSessionStore.FailureMeta(
                                kind, dr.stepReached, humanReason, text,
                                dr.handoffPackage, dr.approvalId, dr.requestId);
                        emitFailureCard(app, sessionId, meta);
                        OverlayHudManager.updateStatus(app, "电脑端未走完", humanReason);
                        return;
                    } else if (!apiKey.isEmpty()) {
                        notifyDesktopConnectionLost(app, activeEngineHost, "desktop_unreachable");
                        emitSystemNote(app, sessionId, "电脑当前未连上，已自动改用手机本机模型处理。");
                    }
                }
                // 回落手机本机模型执行
                activeTurnMode = TURN_MODE_LOCAL;
                activeDesktopHostId = "";
                activeDesktopAgentId = "";
                activeDesktopSessionId = "";
                activeDesktopWorkspaceDir = "";
            } else if (!forceLocalCheckpointResume && !apiKey.isEmpty()
                    && ROUTE_MODE_PREFER_EXO.equals(routeMode) && (!exoEnabled || !hasConfiguredDesktop)) {
                emitSystemNote(app, sessionId, !exoEnabled
                        ? "连接电脑开关当前已关闭，已改用本机模型执行。"
                        : "电脑端尚未完成配对，已改用本机模型执行。");
            }

            if (apiKey.isEmpty()) {
                if (!hasImage && !hasAudio
                        && (failedDr == null || failedDr.approvalId == null || failedDr.approvalId.isEmpty())) {
                    String offlineGuide = SelfExplainGuide.tryBuildOfflineGuideReply(text);
                    if (offlineGuide != null && !offlineGuide.isEmpty()) {
                        appendTextPairToHistory(text, offlineGuide);
                        HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                        OverlayHudManager.updateStatus(app, "随身新手引导", "已为你整理好上手步骤");
                        emitAssistantMessage(app, sessionId, offlineGuide, "随身新手引导");
                        return;
                    }
                }
                if (failedDr != null || !exoFailDetail.isEmpty()) {
                    String humanReason = firstNonEmptyStr(
                            failedDr != null ? failedDr.humanReason : "",
                            simplifyFailoverReason(exoFailDetail),
                            "电脑端暂时没有回应，且手机还没填写独立模型密钥");
                    String kind = normalizeFailureKind(
                            failedDr != null ? failedDr.failureKind : "",
                            failedDr != null ? failedDr.approvalId : "",
                            failedDr != null ? failedDr.handoffPackage : "");
                    HarnessSessionStore.FailureMeta meta = new HarnessSessionStore.FailureMeta(
                            kind,
                            failedDr != null ? failedDr.stepReached : "",
                            humanReason,
                            text,
                            failedDr != null ? failedDr.handoffPackage : "",
                            failedDr != null ? failedDr.approvalId : "",
                            failedDr != null ? failedDr.requestId : "");
                    emitFailureCard(app, sessionId, meta);
                    OverlayHudManager.updateStatus(app, "电脑端未走完", humanReason);
                    return;
                }
                String warn = buildUnconfiguredFallbackWarn(routeMode);
                OverlayHudManager.updateStatus(app, "需要连接电脑或模型", warn);
                emitNeedAiSetupPrompt(app, sessionId, text, warn);
                return;
            }

            activeTurnMode = TURN_MODE_LOCAL;
            OverlayHudManager.updateStatus(app, hasAudio ? "正在听声规划..." : "思考规划中...",
                    hasImage ? "正在分析图片并调度工具..." : text);

            int turnBaseHistoryLen = -1;
            boolean emittedAssistantReply = false;
            try {
                // 每轮新对话开始时重置过期敏感屏幕标志，防止旧标志黏滞误限后续普通对话
                ShellMindAccessibilityService.resetLastScreenSensitiveOnNewTurn();
                org.json.JSONObject primarySlot = ModelProfileManager.getSlot(app, "primary");
                String baseUrl = primarySlot.optString("baseUrl",
                        ConfigManager.prefs(app).getString("base_url", "https://generativelanguage.googleapis.com/v1beta"));
                String preferredModel = ModelProfileManager.normalizeRealModelOrDefault(
                        primarySlot.optString("model", ConfigManager.getPreferredModel(app)));
                String[] levels = {"LOW", "HIGH", "XHIGH"};
                int thinkIdx = forceEscalateMainBrain ? 2 : Math.max(0, Math.min(2, ConfigManager.prefs(app).getInt("think_idx", 1)));
                String thinkLevel = levels[thinkIdx];
                String modeDesc = PrivilegeSeedManager.describeInternalPrivilegeTag(app);

                String pulseTail = DualMemoryVault.drainTailPulseBlock();
                JSONArray userParts = new JSONArray();
                if (hasImage) {
                    android.app.Activity fg = activeSink != null ? activeSink.getHostActivity() : UiLayoutInspector.getForegroundActivity();
                    VisionGateway.VisionPartsResult vr = VisionGateway.buildMultimodalUserParts(app, fg, effectiveText + pulseTail, imageJpegB64);
                    userParts = vr.parts;
                } else if (hasAudio) {
                    userParts.put(new JSONObject().put("text", effectiveText + pulseTail));
                    userParts.put(new JSONObject().put("inlineData", new JSONObject()
                            .put("mimeType", "audio/wav")
                            .put("data", android.util.Base64.encodeToString(audioWavBytes, android.util.Base64.NO_WRAP))));
                } else {
                    userParts.put(new JSONObject().put("text", effectiveText + pulseTail));
                }

                synchronized (CommandCoordinator.class) {
                    // 必须在追加本轮 user 之前记录基线长度，否则回滚会偏置 1 位并留下孤立 user 轮导致下轮 HTTP 400
                    turnBaseHistoryLen = SESSION_HISTORY.length();
                    SESSION_HISTORY.put(new JSONObject()
                            .put("role", "user")
                            .put("parts", userParts));
                }

                int stepGuard = 0;
                int maxSteps = ConfigManager.getAgentMaxSteps(app);
                StepLoopGuard loopGuard = new StepLoopGuard(maxSteps);
                StepLoopGuard.Decision loopStopReason = StepLoopGuard.Decision.CONTINUE;
                boolean emittedFinalTextAfterLastTool = false;
                String lastAssistantReply = "";
                String lastTurnImageB64 = hasImage ? imageJpegB64 : null;
                while (!emergencyStopRequested && !turnCtx.isCancelled() && stepGuard++ < maxSteps) {
                    ExecutionGuard.assertActionPermitted(turnCtx, "agent_step_" + stepGuard);
                    boolean sensitive = ShellMindAccessibilityService.isLastScreenSensitive();
                    String themeJson = ThemeManager.load(app).toJson().toString();

                    AiRouterClient.RouteResponse routeResp;
                    try {
                        routeResp = AiRouterClient.generateWithFailover(
                                app, baseUrl, apiKey, preferredModel, thinkLevel, modeDesc,
                                themeJson, SESSION_HISTORY, sensitive, effectiveText, stepGuard);
                    } catch (AiRouterClient.UnsupportedModalityException ume) {
                        if ("image".equals(ume.modality) && lastTurnImageB64 != null && !lastTurnImageB64.isEmpty()) {
                            android.app.Activity fg = activeSink != null ? activeSink.getHostActivity() : UiLayoutInspector.getForegroundActivity();
                            VisionGateway.VisionPartsResult fallbackVr = VisionGateway.buildMultimodalUserParts(
                                    app, fg, text + pulseTail, lastTurnImageB64);
                            synchronized (CommandCoordinator.class) {
                                int lastIdx = SESSION_HISTORY.length() - 1;
                                if (lastIdx >= 0) {
                                    JSONObject prevTurn = SESSION_HISTORY.optJSONObject(lastIdx);
                                    JSONArray prevParts = prevTurn != null ? prevTurn.optJSONArray("parts") : null;
                                    JSONArray rebuilt = new JSONArray();
                                    if (prevParts != null) {
                                        for (int pi = 0; pi < prevParts.length(); pi++) {
                                            JSONObject pp = prevParts.optJSONObject(pi);
                                            if (pp != null && !pp.has("inlineData")) {
                                                rebuilt.put(pp);
                                            }
                                        }
                                    }
                                    for (int fi = 0; fi < fallbackVr.parts.length(); fi++) {
                                        rebuilt.put(fallbackVr.parts.opt(fi));
                                    }
                                    SESSION_HISTORY.put(lastIdx, new JSONObject()
                                            .put("role", "user").put("parts", rebuilt));
                                }
                            }
                            emitSystemNote(app, sessionId, "已自动探测到当前主模型不支持直传图片，已无感降级为 `" + fallbackVr.tierNote + "` 重试。");
                            routeResp = AiRouterClient.generateWithFailover(
                                    app, baseUrl, apiKey, preferredModel, thinkLevel, modeDesc,
                                    themeJson, SESSION_HISTORY, sensitive, text, stepGuard);
                        } else if ("audio".equals(ume.modality) && hasAudio) {
                            String transcribed = UniversalVoiceEngine.transcribeWavBytesBestEffort(app, audioWavBytes);
                            if (transcribed != null && !transcribed.trim().isEmpty()) {
                                String cleanVoice = transcribed.trim();
                                synchronized (CommandCoordinator.class) {
                                    int lastIdx = SESSION_HISTORY.length() - 1;
                                    if (lastIdx >= 0) {
                                        SESSION_HISTORY.put(lastIdx, new JSONObject().put("role", "user")
                                                .put("parts", new JSONArray().put(new JSONObject().put("text", cleanVoice))));
                                    }
                                }
                                FastNluEngine.FastResult voiceFast = FastNluEngine.tryExecuteLocal(app, cleanVoice);
                                if (voiceFast.matched) {
                                    appendSingleTurnToHistory("model", "[本地秒执行] " + voiceFast.badge + "：" + voiceFast.summary);
                                    OverlayHudManager.updateStatus(app, voiceFast.badge, voiceFast.summary);
                                    emitFastReflexHit(app, sessionId, voiceFast);
                                    maybeSpeakAndScheduleContinuousTurn(app, voiceFast.summary, fromVoiceWake, false);
                                    break;
                                }
                                routeResp = AiRouterClient.generateWithFailover(
                                        app, baseUrl, apiKey, preferredModel, thinkLevel, modeDesc,
                                        themeJson, SESSION_HISTORY, sensitive, cleanVoice, stepGuard);
                            } else {
                                emitSystemNote(app, sessionId, "当前模型不支持直接听语音，且未配置语音转写模型。亮屏请用输入法语音键，或在" + ProductTruthRegistry.PATH_MODEL_KEY + "切换支持语音的模型。");
                                break;
                            }
                        } else {
                            throw ume;
                        }
                    }

                    if (emergencyStopRequested || turnCtx.isCancelled()) break;

                    if (routeResp.degraded) {
                        emitSystemNote(app, sessionId, "主模型超时或繁忙，已自动切换至备用模型 `" + routeResp.actualModelUsed + "`");
                    }

                    JSONArray cands = routeResp.normalizedGeminiResponse.optJSONArray("candidates");
                    if (cands == null || cands.length() == 0) break;

                    JSONObject content = cands.getJSONObject(0).getJSONObject("content");
                    synchronized (CommandCoordinator.class) {
                        SESSION_HISTORY.put(content);
                    }

                    JSONArray parts = content.optJSONArray("parts");
                    List<JSONObject> calls = new ArrayList<>();
                    StringBuilder thoughts = new StringBuilder();
                    StringBuilder answers = new StringBuilder();

                    if (parts != null) {
                        for (int i = 0; i < parts.length(); i++) {
                            JSONObject p = parts.getJSONObject(i);
                            if (p.has("text")) {
                                if (p.optBoolean("thought", false)) thoughts.append(p.getString("text")).append("\n");
                                else answers.append(p.getString("text")).append("\n");
                            }
                            if (p.has("functionCall")) calls.add(p.getJSONObject("functionCall"));
                        }
                    }

                    String th = thoughts.toString().trim();
                    String an = answers.toString().trim();
                    if (!th.isEmpty()) emitThought(app, sessionId, th);
                    if (!an.isEmpty()) {
                        emittedAssistantReply = true;
                        lastAssistantReply = an;
                        emitAssistantMessage(app, sessionId, an, routeResp.actualModelUsed);
                        String plainPreview = an.replaceAll("[#*`]", "").trim();
                        OverlayHudManager.updateStatus(app, routeResp.actualModelUsed,
                                plainPreview.length() > 110 ? plainPreview.substring(0, 110) + "…" : plainPreview);
                        if (calls.isEmpty()) {
                            maybeSpeakAndScheduleContinuousTurn(app, plainPreview, fromVoiceWake, waitingHumanCheckpoint);
                        } else {
                            FeedbackController.speakIfAllowed(app, plainPreview, fromVoiceWake);
                        }
                    }

                    if (calls.isEmpty()) {
                        emittedFinalTextAfterLastTool = !an.isEmpty();
                        FeedbackController.pulseSuccessInteractiveOnly(app);
                        break;
                    }
                    emittedFinalTextAfterLastTool = false;

                    JSONArray replyParts = new JSONArray();
                    List<String> toolVisuals = new ArrayList<>();
                    List<StepLoopGuard.ToolCallOutcome> stepOutcomes = new ArrayList<>(calls.size());
                    for (int cIdx = 0; cIdx < calls.size(); cIdx++) {
                        if (emergencyStopRequested || turnCtx.isCancelled()) break;
                        ExecutionGuard.assertActionPermitted(turnCtx, "tool_call_" + cIdx);
                        JSONObject fc = calls.get(cIdx);
                        String callId = fc.optString("id", "call_" + cIdx);
                        String name = fc.getString("name");
                        String argsParseErr = fc.optString("argsParseError", "").trim();
                        JSONObject args = fc.optJSONObject("args");
                        if (args == null) args = new JSONObject();

                        String toolOut;
                        if (!argsParseErr.isEmpty()) {
                            toolOut = buildMalformedToolArgsErrorJson(
                                    name, argsParseErr, fc.optString("rawArguments", ""));
                            emitToolAudit(app, sessionId, false, "工具参数格式错误 (" + name + ")", toolOut);
                        } else {
                            String plainStep = describeToolInPlainChinese(name, args);
                            OverlayHudManager.updateStatus(app, plainStep, "第 " + stepGuard + " 步执行中");
                            ExoNotificationSync.showTaskProgress(
                                    app,
                                    "local_agent",
                                    "正在执行任务（第 " + stepGuard + " 步）",
                                    plainStep,
                                    maxSteps,
                                    Math.min(stepGuard, maxSteps),
                                    false);
                            toolOut = executeSingleTool(app, sessionId, name, args, toolVisuals);
                            if (detectAndEmitCheckpointIfNeeded(app, sessionId, name, args, toolOut)) {
                                waitingHumanCheckpoint = true;
                            }
                        }
                        stepOutcomes.add(new StepLoopGuard.ToolCallOutcome(name, args.toString(), toolOut));

                        JSONObject fr = new JSONObject()
                                .put("id", callId)
                                .put("name", name)
                                .put("response", new JSONObject().put("output",
                                        toolOut.length() > 6000 ? toolOut.substring(0, 6000) + "\n...(截断)" : toolOut));
                        replyParts.put(new JSONObject().put("functionResponse", fr));
                    }

                    if (!toolVisuals.isEmpty()) {
                        String visualB64 = toolVisuals.get(0);
                        lastTurnImageB64 = visualB64;
                        android.app.Activity fg = activeSink != null ? activeSink.getHostActivity() : UiLayoutInspector.getForegroundActivity();
                        VisionGateway.VisionPartsResult vrTool = VisionGateway.buildMultimodalUserParts(
                                app,
                                fg,
                                "以上为分享视频链接自动抽取的 2×2 关键帧故事板/封面图，请结合 videoCaptions、isVideoNote 与摘要一并解读。",
                                visualB64);
                        for (int vi = 0; vi < vrTool.parts.length(); vi++) {
                            replyParts.put(vrTool.parts.opt(vi));
                        }
                    } else {
                        lastTurnImageB64 = null;
                    }

                    String midPulse = DualMemoryVault.drainTailPulseBlock();
                    if (!midPulse.isEmpty()) {
                        replyParts.put(new JSONObject().put("text", midPulse));
                    }

                    StepLoopGuard.Decision loopDecision = loopGuard.recordStep(stepOutcomes);
                    if (loopDecision == StepLoopGuard.Decision.WARN_AND_CONTINUE) {
                        replyParts.put(new JSONObject().put("text", StepLoopGuard.STAGNATION_WARN_PROMPT));
                    }
                    synchronized (CommandCoordinator.class) {
                        SESSION_HISTORY.put(new JSONObject().put("role", "user").put("parts", replyParts));
                    }
                    if (loopDecision == StepLoopGuard.Decision.STOP_STAGNANT
                            || loopDecision == StepLoopGuard.Decision.STOP_MAX_STEPS) {
                        loopStopReason = loopDecision;
                        break;
                    }
                }
                if (!emergencyStopRequested && (loopStopReason == StepLoopGuard.Decision.STOP_STAGNANT
                        || loopStopReason == StepLoopGuard.Decision.STOP_MAX_STEPS
                        || !emittedAssistantReply
                        || !emittedFinalTextAfterLastTool)) {
                    boolean needGracefulSummary = (loopStopReason == StepLoopGuard.Decision.STOP_STAGNANT
                            || loopStopReason == StepLoopGuard.Decision.STOP_MAX_STEPS
                            || !emittedAssistantReply);
                    if (needGracefulSummary) {
                        int summaryBaseLen = -1;
                        boolean summarySucceeded = false;
                        try {
                            String summaryPrompt = (loopStopReason == StepLoopGuard.Decision.STOP_STAGNANT)
                                    ? StepLoopGuard.STAGNATION_STOP_SUMMARY_PROMPT
                                    : StepLoopGuard.MAX_STEPS_SUMMARY_PROMPT;
                            synchronized (CommandCoordinator.class) {
                                summaryBaseLen = SESSION_HISTORY.length();
                                SESSION_HISTORY.put(new JSONObject()
                                        .put("role", "user")
                                        .put("parts", new JSONArray().put(new JSONObject().put("text", summaryPrompt))));
                            }
                            boolean sensitiveNow = ShellMindAccessibilityService.isLastScreenSensitive();
                            String themeJsonNow = ThemeManager.load(app).toJson().toString();
                            AiRouterClient.RouteResponse summaryResp = AiRouterClient.generateSummaryWithoutTools(
                                    app, baseUrl, apiKey, preferredModel, modeDesc,
                                    themeJsonNow, SESSION_HISTORY, sensitiveNow, text);
                            String summaryText = summaryResp != null
                                    ? AiRouterClient.extractPlainTextReply(summaryResp.normalizedGeminiResponse)
                                    : "";
                            if (!summaryText.isEmpty()) {
                                emittedAssistantReply = true;
                                summarySucceeded = true;
                                appendSingleTurnToHistory("model", summaryText);
                                String modelUsed = summaryResp.actualModelUsed != null && !summaryResp.actualModelUsed.isEmpty()
                                        ? summaryResp.actualModelUsed : preferredModel;
                                emitAssistantMessage(app, sessionId, summaryText, modelUsed);
                                OverlayHudManager.updateStatus(app, modelUsed,
                                        summaryText.length() > 110 ? summaryText.substring(0, 110) + "…" : summaryText);
                                maybeSpeakAndScheduleContinuousTurn(app, summaryText, fromVoiceWake, waitingHumanCheckpoint);
                            }
                        } catch (Throwable ignored) {
                        } finally {
                            // 优雅总结失败或返回空时必须回滚刚才追加的 summaryPrompt，绝不留孤立 user 轮导致下轮 400
                            if (!summarySucceeded && summaryBaseLen >= 0) {
                                rollbackSessionHistoryTo(summaryBaseLen);
                            }
                        }
                    }
                    if (!emittedAssistantReply) {
                        OverlayHudManager.updateStatus(app, "已暂停本轮排查", "请继续追问或切换方向");
                        emitSystemNote(app, sessionId, "已先暂停本轮连续排查，上方已保留刚才查到的全部工具记录，你可以直接追问继续。");
                    }
                }
            } catch (ExecutionGuard.TurnCancelledException cancelledEx) {
                // 人类接管或急停属于主动停止，不弹报错卡片，也不触发电脑端接力
                if (!emittedAssistantReply && turnBaseHistoryLen >= 0) {
                    rollbackSessionHistoryTo(turnBaseHistoryLen);
                }
            } catch (ExecutionGuard.LocalOnlyBlockedException localBlockedEx) {
                if (!emittedAssistantReply && turnBaseHistoryLen >= 0) {
                    rollbackSessionHistoryTo(turnBaseHistoryLen);
                }
                emitSystemNote(app, sessionId, localBlockedEx.getMessage());
            } catch (Throwable e) {
                if (!emittedAssistantReply && turnBaseHistoryLen >= 0) {
                    rollbackSessionHistoryTo(turnBaseHistoryLen);
                }
                boolean canFailoverToExo = !bypassExoForThisTurn
                        && !localOnlyConstraint
                        && !emergencyStopRequested
                        && !turnCtx.isCancelled()
                        && exoEnabled
                        && !"local_only".equals(routeMode)
                        && ConfigManager.isExoPaired(app)
                        && isRetriableByDesktopFailover(e)
                        && isDesktopReachableForFailover(app);
                String exoFailNote = "";
                if (canFailoverToExo) {
                    try {
                        OverlayHudManager.updateStatus(app, "正在切由电脑端接力...", text);
                        String exoPrompt = buildExoPromptWithAttachments(app, text, imageJpegB64, audioWavBytes, true);
                        String sessionTitle = resolveSessionTitleForDesktop(app, sessionId, text);
                        ExoRemoteClient.DelegateResult dr = ExoRemoteClient.delegatePromptToExo(
                                app, exoPrompt, forceEscalateMainBrain, sessionId, sessionTitle);
                        if (dr.accepted) {
                            String conciseReason = summarizeHumanErrorForFailover(e);
                            boolean hasAudioInput = audioWavBytes != null && audioWavBytes.length > 0;
                            boolean hasTranscriptOrArtifact = exoPrompt.contains("[由手机本地语音转写提供]")
                                    || exoPrompt.contains("artifactPath:")
                                    || exoPrompt.contains("previewUrl:")
                                    || exoPrompt.contains("artifactId:");
                            boolean appendAudioHint = hasAudioInput && !hasTranscriptOrArtifact;
                            String modelTag = formatExoModelTag(
                                    dr.tierUsed, forceEscalateMainBrain, dr.desktopModel, dr.desktopSessionScope);
                            String cleanDrReqId = dr.requestId != null ? dr.requestId.trim() : "";
                            if (dr.pending) {
                                String reqId = !cleanDrReqId.isEmpty()
                                        ? cleanDrReqId
                                        : ("pending_" + UUID.randomUUID().toString());
                                if (isDesktopRequestDelivered(reqId)) {
                                    return;
                                }
                                PENDING_DESKTOP_TURNS.put(reqId, new PendingDesktopTurn(
                                        reqId, sessionId, exoPrompt, modelTag, fromVoiceWake,
                                        true, conciseReason, forceEscalateMainBrain, appendAudioHint));
                                handedOffPendingToDesktop = true;
                                HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_RUNNING, null);
                                OverlayHudManager.updateStatus(app, "电脑端接力思考中…", text);
                                emitSystemNote(app, sessionId,
                                        "手机直连模型暂时受阻（" + conciseReason + "），电脑端 AI 正在思考，完成后会自动把完整回答送回本对话…");
                                ExoRemoteClient.watchPendingReplyAsync(app, reqId);
                                return;
                            }
                            if (!cleanDrReqId.isEmpty() && !tryClaimDesktopRequestDelivery(cleanDrReqId)) {
                                return;
                            }
                            String failoverReply = "手机直连模型暂时受阻（" + conciseReason + "），已自动交由已连接的电脑端接力处理：\n\n"
                                    + (dr.replyMarkdown != null ? dr.replyMarkdown : "已完成");
                            if (appendAudioHint) {
                                failoverReply = failoverReply
                                        + "\n\n（本次录音未能先转为文字，如需语音操控电脑，建议点输入框用手机键盘自带的语音键直接转文字）";
                            }
                            scrubBinaryInlineDataFromHistory();
                            appendSingleTurnToHistory("model", failoverReply);
                            OverlayHudManager.updateStatus(app, modelTag,
                                    failoverReply.length() > 100 ? failoverReply.substring(0, 100) + "…" : failoverReply);
                            emitAssistantMessage(app, sessionId, failoverReply, modelTag);
                            maybeSpeakAndScheduleContinuousTurn(app, failoverReply, fromVoiceWake, false);
                            return;
                        }
                        String rawReason = dr.replyMarkdown != null ? dr.replyMarkdown : "电脑端暂未受理";
                        SelfDiagnostics.log("EXO_FAILOVER", "accepted=false reason=" + rawReason);
                        exoFailNote = "\n\n同时尝试切由电脑端接力未成功：" + simplifyFailoverReason(rawReason);
                    } catch (Throwable exoErr) {
                        String rawReason = exoErr.getMessage() != null ? exoErr.getMessage() : exoErr.getClass().getSimpleName();
                        SelfDiagnostics.log("EXO_FAILOVER", "exception=" + rawReason);
                        exoFailNote = "\n\n同时尝试切由电脑端接力未成功：" + simplifyFailoverReason(rawReason);
                    }
                }
                String humanMsg = AiRouterClient.humanizeApiError(e);
                String offlineGuide = SelfExplainGuide.tryBuildOfflineGuideReply(text);
                String finalNotice = buildErrorNoticeWithOfflineGuide(humanMsg, exoFailNote, offlineGuide);
                OverlayHudManager.updateStatus(app, "请求受阻", humanMsg);
                emitSystemNote(app, sessionId, finalNotice);
            } finally {
                scrubBinaryInlineDataFromHistory();
                HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
            }
            } finally {
                ExoNotificationSync.cancelTaskProgress(app, "local_agent");
                if (desktopProgressNotifStarted && !desktopCompletedNotifSent && !handedOffPendingToDesktop) {
                    ExoNotificationSync.cancelTaskProgress(app, "engine_chat");
                }
                if (!waitingHumanCheckpoint && !handedOffPendingToDesktop) {
                    HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
                }
                activeTurnThread = null;
                activeTurnMode = TURN_MODE_NONE;
                activeDesktopHostId = "";
                activeDesktopAgentId = "";
                activeDesktopSessionId = "";
                activeDesktopWorkspaceDir = "";
                activeRunningSessionId = null;
                agentLoopRunning.set(false);
                // 仅恢复关闭本轮由 ShellMind 脉冲开启的无障碍，绝不误杀用户在系统设置里手动开启的无障碍
                PrivilegeSeedManager.disableOwnAccessibilityIfPulsedOnly(app);
                if (!handedOffPendingToDesktop) {
                    UiSink s = activeSink;
                    if (s != null) {
                        if (engineProgressActive) {
                            s.onEngineProgressState(false, "", "", "");
                        }
                        s.onBusyStateChanged(false);
                    }
                }
                AccessPolicyManager.clearTransientApprovals();
                ExecutionGuard.unbindThreadTurn();
                ExecutionGuard.clearTurnIfMatches(turnCtx);
            }
        }, "sm_turn_exec");
        try {
            turnThread.start();
        } catch (Throwable startErr) {
            activeRunningSessionId = null;
            activeTurnMode = TURN_MODE_NONE;
            activeTurnThread = null;
            agentLoopRunning.set(false);
            UiSink sErr = activeSink;
            if (sErr != null) {
                sErr.onEngineProgressState(false, "", "", "");
                sErr.onBusyStateChanged(false);
            }
        }
    }

    private static void scrubBinaryInlineDataFromHistory() {
        synchronized (CommandCoordinator.class) {
            for (int i = 0; i < SESSION_HISTORY.length(); i++) {
                JSONObject turn = SESSION_HISTORY.optJSONObject(i);
                if (turn == null) continue;
                JSONArray parts = turn.optJSONArray("parts");
                if (parts == null) continue;
                for (int p = 0; p < parts.length(); p++) {
                    JSONObject part = parts.optJSONObject(p);
                    if (part != null && part.has("inlineData")) {
                        try {
                            JSONObject inline = part.optJSONObject("inlineData");
                            String mime = inline != null ? inline.optString("mimeType", "media") : "media";
                            parts.put(p, new JSONObject().put("text", "[已处理的媒体附件: " + mime + "]"));
                        } catch (Throwable ignored) {}
                    }
                }
            }
        }
    }

    static String buildUnconfiguredFallbackWarn(String routeMode) {
        if (ROUTE_MODE_LOCAL_ONLY.equals(normalizeRouteMode(routeMode))) {
            return "当前已设为只用手机回答，但还没填手机模型密钥。点下面按钮就能填好密钥，或改连电脑使用。";
        }
        return "这件事需要连上电脑或配一个手机模型才能帮你查。点下面按钮就能连，手机本身不用买密钥也能借电脑的 AI。";
    }

    private static String describeToolInPlainChinese(String name, JSONObject args) {
        if ("inspect_self_diagnostics".equals(name)) {
            return "正在查看自身运行状态...";
        } else if ("inspect_ui_layout".equals(name)) {
            return "正在零流量自检界面排版与裁切...";
        } else if ("probe_model_capabilities".equals(name)) {
            return "正在实测模型接口与多模态能力...";
        } else if ("request_credential_card".equals(name)) {
            return "正在为您弹出本地安全配置卡...";
        } else if ("launch_companion_ai".equals(name)) {
            return "正在拉起第三方协同 AI 应用...";
        } else if ("install_apk_update".equals(name)) {
            return "正在校验证书并准备无损覆盖安装...";
        } else if ("record_asset_route".equals(name)) {
            return "正在把学到的捷径写回本机资产卡...";
        } else if ("manage_pocket_ledger".equals(name) || "manage_memory_vault".equals(name)) {
            return "正在整理本地记忆与待办...";
        } else if ("notif_quick_reply".equals(name)) {
            return "正在处理通知快捷消息...";
        } else if ("update_config".equals(name) || "update_theme".equals(name)) {
            return "正在调整设置...";
        } else if ("assemble_surface".equals(name)) {
            return "正在为你打开功能卡片...";
        } else if ("configure_workspace".equals(name)) {
            return "正在调整界面功能卡片...";
        } else if ("query_ui_tree".equals(name) || "ui_action_batch".equals(name)) {
            return "正在按步骤协助操作屏幕...";
        } else if ("read_share_link".equals(name)) {
            return "正在读取分享链接内容...";
        } else if ("bg_scroll_collect".equals(name)) {
            return "正在后台翻页采集信息...";
        } else if ("bg_app_session".equals(name)) {
            String op = args != null ? args.optString("op", "") : "";
            if ("scroll_collect".equalsIgnoreCase(op) || "bg_scroll_collect".equalsIgnoreCase(op)) {
                return "正在后台翻页采集信息...";
            }
            return "正在后台查看应用信息...";
        } else if ("run_shell".equals(name)) {
            String cmd = args != null ? args.optString("command", "") : "";
            if (cmd.contains("dumpsys") || cmd.contains("getprop")) {
                return "正在读取系统真实状态...";
            }
            return "正在调用系统命令...";
        } else if ("delegate_stock_assistant".equals(name) || "invoke_oem_capability".equals(name)) {
            return "正在调用手机自带助手处理...";
        } else if ("launch_app_freeform".equals(name)) {
            return "正在用小窗打开目标应用...";
        } else if ("manage_shizuku_hub".equals(name)) {
            return "正在管理后台权限共享...";
        } else if ("exo_remote".equals(name)) {
            return "正在连接电脑工作台执行...";
        } else if ("shellmind_control".equals(name)) {
            String act = args != null ? args.optString("action", "") : "";
            if ("discover_engines".equals(act)) return "正在局域网与热点中扫描电脑引擎...";
            if ("connect_host".equals(act)) return "正在连接目标电脑主机...";
            if ("switch_agent_host".equals(act)) return "正在切换电脑执行宿主...";
            if ("revive_bg_display".equals(act)) return "正在检查并准备后台副屏...";
            return "正在读取本机实时状态与能力...";
        } else if (LocalUtilityToolPack.TOOL_WEB_SEARCH_AND_DIGEST.equals(name)) {
            return "正在联网直查公开网页...";
        } else if (LocalUtilityToolPack.TOOL_READ_LOCAL_DOCUMENT.equals(name)) {
            return "正在手机本地读取文档内容...";
        } else if (LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP.equals(name) || "request_room_catchup".equals(name)) {
            return "正在整理群聊三句速览...";
        } else if (LocalUtilityToolPack.TOOL_DELEGATE_TO_DESKTOP_SESSION.equals(name)) {
            return "正在转交电脑原会话并核对回执...";
        } else if (LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC.equals(name)) {
            return "正在发起多脑自由议题并落盘讨论区...";
        }
        return "正在处理...";
    }

    private static String executeSingleTool(Context app, String sessionId, String name, JSONObject args) {
        return executeSingleTool(app, sessionId, name, args, null);
    }

    private static String executeSingleTool(
            Context app, String sessionId, String name, JSONObject args, List<String> toolVisualsOut) {
        UiSink sink = activeSink;
        try {
            if ("inspect_self_diagnostics".equals(name)) {
                if (args.optBoolean("refresh_assets", false)) {
                    DeviceAssetCard.rescanAndPersist(app);
                    DeviceAssetCard.resetFrozenSessionCache();
                }
                String out = SelfDiagnostics.runFullSelfInspection(app).toString(2);
                emitToolAudit(app, sessionId, true, "自检当前权限与运行日志", out);
                return out;
            }

            if ("inspect_ui_layout".equals(name)) {
                android.app.Activity fg = sink != null ? sink.getHostActivity() : UiLayoutInspector.getForegroundActivity();
                String out = UiLayoutInspector.inspectCurrentActivityJson(fg).toString(2);
                emitToolAudit(app, sessionId, true, "界面排版自检", out);
                return out;
            }

            if ("probe_model_capabilities".equals(name)) {
                String slot = args.optString("slot", "primary");
                boolean fetchModels = args.optBoolean("fetch_models", false);
                JSONObject res = "status".equalsIgnoreCase(slot)
                        ? ModelProfileManager.buildPublicSummaryJson(app)
                        : ModelProfileManager.probeCapabilities(app, slot);
                if (fetchModels) {
                    String targetSlot = "helper".equals(slot) ? "helper" : "primary";
                    JSONObject sObj = ModelProfileManager.getSlot(app, targetSlot);
                    String bUrl = sObj.optString("baseUrl", "");
                    String proto = sObj.optString("wireProtocol", ModelProfileManager.PROTO_OPENAI);
                    String k = ModelProfileManager.getApiKeyForSlot(app, targetSlot);
                    try {
                        List<String> remote = ModelProfileManager.fetchRemoteModels(app, bUrl, k, proto);
                        JSONArray arr = new JSONArray();
                        for (int i = 0; i < Math.min(30, remote.size()); i++) arr.put(remote.get(i));
                        res.put("remoteModels", arr);
                    } catch (Throwable fe) {
                        res.put("fetchModelsError", fe.getMessage());
                    }
                }
                String out = res.toString(2);
                emitToolAudit(app, sessionId, true, "模型能力实测 [" + slot + "]", out);
                return out;
            }

            if ("request_credential_card".equals(name)) {
                String slot = args.optString("slot", "primary");
                String title = args.optString("title", "配置模型凭证");
                String preset = args.optString("preset_provider", "doubao");
                String reason = args.optString("reason", "本地安全填写 API 信息");
                String out = sink != null
                        ? sink.requestCredentialCard(slot, title, preset, reason)
                        : "当前无交互界面，请打开 ShellMind 主台面进行本地配置。";
                emitToolAudit(app, sessionId, true, "本地安全配置卡 [" + slot + "]", out);
                return out;
            }

            if ("launch_companion_ai".equals(name)) {
                String appOrPkg = args.optString("app_or_pkg", "");
                String kw = args.optString("feature_keyword", "");
                boolean ff = args.optBoolean("freeform", false);
                String out = OemPrivilegeDiscovery.launchCompanionAi(app, appOrPkg, kw, ff);
                boolean okLaunch = out.startsWith("✅") || (out.startsWith("已") && !out.contains("失败"));
                emitToolAudit(app, sessionId, okLaunch, "协同 AI [" + appOrPkg + "]", out);
                return out;
            }

            if ("install_apk_update".equals(name)) {
                String apkPath = args.optString("apk_path", "").trim();
                java.io.File apkFile = new java.io.File(apkPath);
                if (apkPath.isEmpty() || !apkFile.exists()) {
                    return "更新失败：APK 文件不存在 (" + apkPath + ")";
                }
                String canonical = apkFile.getCanonicalPath();
                if (!canonical.toLowerCase(java.util.Locale.ROOT).endsWith(".apk")
                        || canonical.indexOf('\n') >= 0 || canonical.indexOf('\r') >= 0 || canonical.indexOf('\0') >= 0) {
                    return "安全拦截：非法的 APK 文件路径";
                }
                String sigCheck = verifySameSignature(app, canonical);
                if (sigCheck != null) {
                    emitToolAudit(app, sessionId, false, "签名校验拦截", sigCheck);
                    return sigCheck;
                }
                String cmd = "pm install -r " + PrivilegeExecutor.shQuote(canonical);
                LocalActionPolicyGate gate = evaluateAndAuthorizeLocalAction(
                        app,
                        sink,
                        "run_shell",
                        cmd,
                        false,
                        "同签名覆盖更新 ShellMind（保留全部配置、记忆与系统授权）",
                        "覆盖安装 " + apkFile.getName());
                String out = gate.allowed
                        ? PrivilegeExecutor.execute(PrivilegeExecutor.detectBestMode(), cmd)
                        : (!gate.message.isEmpty() ? gate.message : "已取消覆盖更新。");
                emitToolAudit(app, sessionId, gate.allowed, "APK 覆盖更新", out);
                return out;
            }

            if ("update_theme".equals(name)) {
                ThemeManager updated = ThemeManager.applyPatchAndSave(app, args);
                // 先写盘并投递单条审计，再触发主题全量重绘（applyTheme -> renderActiveHarnessTimeline），
                // 确保 UI 队列中重绘排在后面并严格仅呈现 1 条新主题配色的审计卡。
                emitToolAudit(app, sessionId, true, "热换肤 [" + updated.name + "]", updated.toJsonString());
                if (sink != null) sink.onThemeUpdated();
                return "主题已实时生效: " + updated.toJson().toString();
            }

            if ("assemble_surface".equals(name)) {
                JSONObject res = executeAssembleSurface(app, args, sink);
                String out = res.toString();
                emitToolAudit(app, sessionId, res.optBoolean("ok", false),
                        "显示功能卡片", out);
                return out;
            }

            if ("configure_workspace".equals(name)) {
                JSONObject res = executeConfigureWorkspace(app, args, sink);
                String out = res.toString();
                emitToolAudit(app, sessionId, res.optBoolean("ok", false),
                        "调整界面功能 [" + res.optString("action", "get") + "]", out);
                return out;
            }

            if ("shellmind_control".equals(name)) {
                JSONObject res = executeShellmindControl(app, args, sink);
                String out = res.toString();
                emitToolAudit(app, sessionId, res.optBoolean("ok", false),
                        ProductTruthRegistry.humanizeControlAction(args.optString("action", "")), out);
                return out;
            }

            if ("read_share_link".equals(name)) {
                String textOrUrl = args.optString("text_or_url", args.optString("url", ""));
                JSONObject res = ShareLinkResolver.resolveAndSummarize(textOrUrl);
                String storyboardB64 = res.optString("storyboardJpegB64", "").trim();
                String coverB64 = res.optString("coverJpegB64", "").trim();
                String visualB64 = !storyboardB64.isEmpty() ? storyboardB64 : coverB64;
                String visualKind = !storyboardB64.isEmpty() ? "storyboard" : (!coverB64.isEmpty() ? "cover" : "");
                res.remove("storyboardJpegB64");
                res.remove("coverJpegB64");
                if (!storyboardB64.isEmpty()) res.put("hasStoryboard", true);
                if (!coverB64.isEmpty()) res.put("hasCover", true);
                if (!visualKind.isEmpty()) res.put("visualKind", visualKind);
                if (!visualB64.isEmpty()) {
                    if (toolVisualsOut != null) {
                        toolVisualsOut.add(visualB64);
                    }
                    if (ConfigManager.isExoPaired(app)) {
                        String titleNote = res.optString("title", "分享视频关键帧");
                        JSONObject art = ExoRemoteClient.uploadMobileArtifact(
                                app,
                                visualB64,
                                "image/jpeg",
                                "share_" + visualKind + "_" + System.currentTimeMillis() + ".jpg",
                                titleNote);
                        if (art != null) res.put("exoArtifact", art);
                    }
                }
                String out = res.toString();
                emitToolAudit(app, sessionId, true, "解析分享链接", out);
                return out;
            }

            if ("update_config".equals(name)) {
                JSONObject patch = mergeConfigPatchArgs(args);
                String out = ConfigManager.applyConfigPatch(app, patch);
                if (sink != null) sink.onConfigUpdated();
                emitToolAudit(app, sessionId, true, "热修改配置", out);
                return "配置已实时生效: " + out;
            }

            if ("bg_scroll_collect".equals(name)) {
                JSONObject bgArgs = mergeBgSessionArgs(args);
                JSONObject bgRes = BgVirtualDisplayManager.executeMobileOp(app, "bg_scroll_collect", bgArgs);
                BgToolAuditSummary audit = summarizeBgToolAudit("bg_scroll_collect", bgRes);
                emitToolAudit(app, sessionId, audit.ok, audit.title, audit.detail);
                return audit.rawJson;
            }

            if ("bg_app_session".equals(name)) {
                String op = args.optString("op", "bg_snapshot");
                JSONObject bgArgs = mergeBgSessionArgs(args);
                JSONObject bgRes = BgVirtualDisplayManager.executeMobileOp(app, op, bgArgs);
                BgToolAuditSummary audit = summarizeBgToolAudit(op, bgRes);
                emitToolAudit(app, sessionId, audit.ok, audit.title, audit.detail);
                return audit.rawJson;
            }

            if ("query_ui_tree".equals(name)) {
                int maxNodes = args.optInt("max_nodes", 50);
                boolean forceOcr = args.optBoolean("force_ocr", false);
                UnifiedScreenEngine.ScreenSnapshot snap =
                        UnifiedScreenEngine.readScreen(app, 0, "", maxNodes, forceOcr);
                String out = snap.toJson().toString();
                String title = snap.ocrFallbackUsed
                        ? ("视觉读屏 [OCR " + snap.getOcrLineCount() + "行] (" + snap.packageName + ")")
                        : ("临时读屏 (" + snap.packageName + ")");
                emitToolAudit(app, sessionId, !snap.sensitive, title, out);
                return out;
            }

            if ("ui_action_batch".equals(name)) {
                JSONArray steps = resolveForegroundUiSteps(args);
                String out = executeForegroundUiActionBatch(app, args);
                emitToolAudit(app, sessionId, true, "批量 UI 步进 (" + steps.length() + "步)", out);
                return out;
            }

            if ("invoke_oem_capability".equals(name)) {
                String role = args.optString("role", OemPrivilegeDiscovery.ROLE_AGENT_GUI);
                String payload = args.optString("payload_text", "");
                String out = OemPrivilegeDiscovery.invokeByRole(app, role, payload);
                boolean okOem = StockAssistantScaffold.isOemInvokeSuccess(out)
                        || isUnifiedOcrJsonSuccess(out);
                emitToolAudit(app, sessionId, okOem, "OEM 特权调度 [" + role + "]", out);
                return out;
            }

            if ("launch_app_freeform".equals(name)) {
                String rawTarget = args.optString("package_or_component", "").trim();
                String resolvedTarget = rawTarget;
                if (!rawTarget.isEmpty() && !rawTarget.contains("/")) {
                    String resolvedPkg = BgVirtualDisplayManager.resolvePackageOrAppName(app, rawTarget);
                    if (resolvedPkg != null && !resolvedPkg.trim().isEmpty()) {
                        resolvedTarget = resolvedPkg.trim();
                    }
                }
                String preset = args.optString("bounds_preset", "center");
                String out = ParallelWindowRunner.launchFreeform(app, resolvedTarget, preset);
                boolean okFf = out != null
                        && (out.startsWith("✅")
                        || ((out.startsWith("已") || out.startsWith("管家已"))
                                && !out.contains("失败")
                                && !out.contains("未找到")
                                && !out.contains("未在本机找到")));
                emitToolAudit(app, sessionId, okFf, "并行小窗 [" + rawTarget + "]", out);
                return out;
            }

            if ("manage_shizuku_hub".equals(name)) {
                String act = args.optString("action", "status");
                String targetPkg = args.optString("target_pkg", "").trim();
                String out;
                if ("boot_cmd".equalsIgnoreCase(act)) {
                    out = ShizukuCompatHub.buildAppProcessBootCommand(app);
                } else if ("allow_client".equalsIgnoreCase(act) && !targetPkg.isEmpty()) {
                    ShizukuCompatHub.setClientAllowed(app, targetPkg, true);
                    out = "已将 `" + targetPkg + "` 加入内置权限共享白名单。";
                } else if ("revoke_client".equalsIgnoreCase(act) && !targetPkg.isEmpty()) {
                    ShizukuCompatHub.setClientAllowed(app, targetPkg, false);
                    out = "已撤销 `" + targetPkg + "` 的内置权限共享白名单。";
                } else {
                    boolean alive = ShizukuCompatHub.isHubAlive();
                    java.util.List<ShizukuCompatHub.ClientAppInfo> clients = ShizukuCompatHub.scanShizukuClientApps(app);
                    StringBuilder sb = new StringBuilder();
                    sb.append("hub_alive=").append(alive)
                            .append(", mode=").append(PrivilegeExecutor.detectBestMode().name())
                            .append(", runtime_requires_wifi=false, runtime_requires_usb=false")
                            .append(", clients=").append(clients.size()).append("\n")
                            .append("runtime_truth=")
                            .append(alive ? ProductTruthRegistry.BG_RUNTIME_TRUTH_READY
                                    : ProductTruthRegistry.BG_RUNTIME_TRUTH_NOT_READY)
                            .append("\n");
                    for (ShizukuCompatHub.ClientAppInfo c : clients) {
                        sb.append("- ").append(c.label).append(" (").append(c.packageName)
                                .append("): allowed=").append(c.allowed).append('\n');
                    }
                    out = sb.toString();
                }
                emitToolAudit(app, sessionId, true, ProductTruthRegistry.humanizeHubAction(act), out);
                return out;
            }

            if ("delegate_stock_assistant".equals(name)) {
                String atomic = args.optString("atomic_command", "");
                String out = StockAssistantScaffold.delegateAndSupervise(app, atomic);
                emitToolAudit(app, sessionId, true, "委派原厂助手: " + atomic, out);
                return out;
            }

            if ("record_asset_route".equals(name)) {
                String k = args.optString("intent_key");
                String spec = args.optString("action_spec");
                String note = args.optString("note");
                DeviceAssetCard.writebackVerifiedRoute(app, k, spec, note);
                emitToolAudit(app, sessionId, true, "写回本机资产卡: " + k, spec);
                return "已持久化写回本机资产卡: " + k + " -> " + spec;
            }

            if ("manage_pocket_ledger".equals(name)) {
                String act = args.optString("action", "list");
                String out;
                boolean mutated = false;
                if ("add".equalsIgnoreCase(act)) {
                    JSONObject item = DualMemoryVault.addPocketItem(app, "errand",
                            args.optString("topic", "临时事项"),
                            args.optString("note", ""),
                            args.optInt("ttl_hours", 24));
                    out = "已记入临时备忘: " + item.toString();
                    mutated = true;
                } else if ("done".equalsIgnoreCase(act)) {
                    boolean ok = DualMemoryVault.markPocketDone(app, args.optString("topic"));
                    out = ok ? "已划掉完成事项" : "未找到匹配的活跃待办事项";
                    mutated = ok;
                } else {
                    out = DualMemoryVault.loadPocketItems(app, true).toString(2);
                }
                if (mutated && sink != null) {
                    sink.onVaultDataUpdated("pocket");
                }
                emitToolAudit(app, sessionId, true, "临时备忘 [" + act + "]", out);
                return out;
            }

            if ("manage_memory_vault".equals(name)) {
                String act = args.optString("action", "search");
                String qt = args.optString("query_or_title", "");
                String out;
                boolean mutated = false;
                if ("remember".equalsIgnoreCase(act)) {
                    String body = args.optString("body", qt);
                    out = DualMemoryVault.appendDreamingMemory(app, "correction", qt,
                            body, args.optBoolean("pin_to_user_md", true));
                    mutated = out != null && !out.contains("已跳过");
                    if (ExoRemoteClient.canSyncDesktopMemory(app)) {
                        String domain = args.optString("domain", "mobile-preferences");
                        ExoRemoteClient.proposeMemoryCardToDesktopAsync(app, domain, qt, body);
                    }
                } else {
                    out = DualMemoryVault.searchMemoryFts(app, qt, 8).toString(2);
                }
                if (mutated && sink != null) {
                    sink.onVaultDataUpdated("memory");
                }
                emitToolAudit(app, sessionId, true, "长期记忆库 [" + act + "]", out);
                return out;
            }

            if ("notif_quick_reply".equals(name)) {
                String act = args.optString("action", "list");
                boolean notifAllowed = ShellMindNotificationService.isNotificationAccessEnabled(app);
                String out;
                if (!notifAllowed) {
                    out = ShellMindNotificationService.NOTIF_ACCESS_MISSING_HINT;
                } else if ("reply".equalsIgnoreCase(act)) {
                    out = ShellMindNotificationService.replyDirect(app, args.optString("target"), args.optString("message"));
                } else if ("brief".equalsIgnoreCase(act)) {
                    out = ShellMindNotificationService.getNotificationBriefText(app, 24L * 3600L * 1000L);
                } else if ("summary".equalsIgnoreCase(act) || "hub".equalsIgnoreCase(act)) {
                    out = ShellMindNotificationService.getNotificationHubSummaryJson(app).toString(2);
                } else if ("smart_replies".equalsIgnoreCase(act)) {
                    JSONArray arr = new JSONArray();
                    for (String s : ShellMindNotificationService.getSmartRepliesForTarget(args.optString("target"))) {
                        arr.put(s);
                    }
                    out = arr.toString();
                } else {
                    out = ShellMindNotificationService.getRecentNotificationsJson().toString(2);
                }
                boolean okNotif = notifAllowed
                        && !out.contains("失败")
                        && !out.contains("未找到")
                        && !out.contains("没有可直接回复");
                emitToolAudit(app, sessionId, okNotif, "通知快回 [" + act + "]", out);
                return out;
            }

            if ("exo_remote".equals(name)) {
                String act = args.optString("action", "state");
                String out;
                Boolean explicitOk = null;
                if ("decide".equalsIgnoreCase(act)) {
                    out = ExoRemoteClient.decideQuestion(app,
                            args.optString("question_id"), args.optInt("option_index", 1));
                } else if ("command".equalsIgnoreCase(act)) {
                    out = ExoRemoteClient.sendRemoteCommand(
                            app,
                            args.optString("command"),
                            args.optString("context_mode", "life"),
                            args.optString("tier", "auto"),
                            null);
                } else if ("dialogue_send".equalsIgnoreCase(act)) {
                    String msg = args.optString("message", args.optString("command", ""));
                    JSONObject res = ExoRemoteClient.sendRoleDialogue(
                            app,
                            args.optString("target", ""),
                            msg,
                            args.optString("ticket_id", ""),
                            args.optBoolean("urgent", false)
                    );
                    explicitOk = res != null && res.optBoolean("ok", false);
                    out = res != null ? res.toString(2) : "{\"ok\":false,\"error\":\"empty_response\"}";
                } else if ("dialogue_list".equalsIgnoreCase(act)) {
                    JSONObject res = ExoRemoteClient.fetchRoleDialogue(
                            app,
                            args.optString("target", ""),
                            args.optString("ticket_id", ""),
                            args.optInt("limit", 30)
                    );
                    explicitOk = res != null && res.optBoolean("ok", false);
                    out = res != null ? res.toString(2) : "{\"ok\":false,\"error\":\"empty_response\"}";
                } else if ("artifact_upload".equalsIgnoreCase(act)) {
                    String b64 = args.optString("image_b64", "").trim();
                    if (b64.isEmpty()) {
                        int activeDid = PrivilegeExecutor.getActiveBgDisplayId();
                        if (activeDid > 0) {
                            PrivilegeExecutor.ensureBgDisplay(720, 1600, 320);
                            b64 = PrivilegeExecutor.captureBgDisplayJpegBase64(1080, 78);
                        }
                    }
                    if (b64 == null || b64.trim().isEmpty()) {
                        explicitOk = false;
                        out = new JSONObject()
                                .put("ok", false)
                                .put("error", "no_image_or_active_bg_display")
                                .put("message", "未提供 image_b64 且当前没有活跃后台副屏画面，请先启动后台副屏或传入图片")
                                .toString(2);
                    } else {
                        String label = args.optString("label", "");
                        String ticketId = args.optString("ticket_id", args.optString("ticketId", ""));
                        String note = args.optString("note", "");
                        JSONObject res = ExoRemoteClient.uploadMobileArtifact(
                                app, b64, label, ticketId, note, null);
                        explicitOk = res != null && res.optBoolean("ok", false);
                        out = res != null ? res.toString(2) : "{\"ok\":false,\"error\":\"empty_response\"}";
                    }
                } else {
                    ExoRemoteClient.ProbeStatus ps = ExoRemoteClient.probeAndFetchState(app, false);
                    explicitOk = ps != null && ps.reachable && ps.authorized;
                    out = ps != null
                            ? (ps.message + (ps.statePayload != null ? ("\n" + ps.statePayload.toString()) : ""))
                            : "尚未配对桌面端";
                }
                boolean exoOk = isExoRemoteAuditSuccess(act, explicitOk, out);
                emitToolAudit(app, sessionId, exoOk, "连接电脑 [" + act + "]", out);
                return out;
            }

            if (LocalUtilityToolPack.TOOL_WEB_SEARCH_AND_DIGEST.equals(name)
                    || LocalUtilityToolPack.TOOL_READ_LOCAL_DOCUMENT.equals(name)
                    || LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP.equals(name)
                    || "request_room_catchup".equals(name)
                    || LocalUtilityToolPack.TOOL_DELEGATE_TO_DESKTOP_SESSION.equals(name)
                    || LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC.equals(name)) {
                return executeLocalUtilityTool(app, sessionId, name, args, null, null);
            }

            if ("run_shell".equals(name)) {
                String purpose = args.optString("purpose", "执行命令");
                String cmd = args.optString("command", "");
                String change = args.optString("expected_change", "无写入改动");
                boolean mainScreenOn = UnifiedScreenEngine.isMainScreenInteractive(app);
                if (isRedundantWakeupKeyeventWhenScreenOn(mainScreenOn, cmd)) {
                    String blocked = "{\"ok\":false,\"mainScreenOn\":true,\"error\":\"主屏当前本就处于亮屏使用状态，已跳过重复发送唤醒键 (KEYCODE_WAKEUP)。\"}";
                    emitToolAudit(app, sessionId, false, "跳过亮屏重复唤醒", blocked);
                    return blocked;
                }
                LocalActionPolicyGate gate = evaluateAndAuthorizeLocalAction(
                        app, sink, "run_shell", cmd, false, purpose, change);
                String out = gate.allowed
                        ? PrivilegeExecutor.execute(PrivilegeExecutor.detectBestMode(), cmd)
                        : gate.message;
                emitToolAudit(app, sessionId, gate.allowed, cmd, out);
                return out;
            }

            String errJson = buildUnknownToolJson(name);
            emitToolAudit(app, sessionId, false, "未知工具 [" + name + "]", errJson);
            return errJson;
        } catch (Throwable t) {
            return "工具执行错误 (" + name + "): " + t.getMessage();
        }
    }

    /**
     * F3 4 类实用工具正式执行分发（兼容纯 JVM 测试注入 HttpPort / DesktopTransportPort）：
     * 1. web_search_and_digest（联网直查）
     * 2. read_local_document（本机文档/PDF/扫描件读取，保留原文并如实透传 ocrWarning / ocrReview）
     * 3. fetch_return_catchup / request_room_catchup（群聊三句速览）
     * 4. delegate_to_desktop_session（跨端会话委派与回执查收）
     */
    static String executeLocalUtilityTool(
            Context app,
            String sessionId,
            String name,
            JSONObject args,
            LocalUtilityToolPack.HttpPort httpOverride,
            LocalUtilityToolPack.DesktopTransportPort desktopOverride
    ) throws Exception {
        JSONObject safeArgs = args != null ? args : new JSONObject();

        if (LocalUtilityToolPack.TOOL_WEB_SEARCH_AND_DIGEST.equals(name)) {
            String query = safeArgs.optString("query", "").trim();
            int maxResults = safeArgs.optInt("max_results", LocalUtilityToolPack.DEFAULT_MAX_WEB_RESULTS);
            AccessPolicyManager.DecisionResult policy = AccessPolicyManager.evaluateLocalAction(
                    app, LocalUtilityToolPack.TOOL_WEB_SEARCH_AND_DIGEST, query, false);
            if (policy.isBlockedPrivacy()) {
                JSONObject blocked = new JSONObject()
                        .put("ok", false)
                        .put("blockedPrivacy", true)
                        .put("failureReason", policy.reason);
                emitToolAudit(app, sessionId, false, "联网直查（隐私拦截）", blocked.toString());
                return blocked.toString();
            }
            LocalUtilityToolPack.WebDigestResult res = httpOverride != null
                    ? LocalUtilityToolPack.webSearchAndDigest(query, maxResults, httpOverride)
                    : LocalUtilityToolPack.webSearchAndDigest(query, maxResults);
            if (res != null && res.ok) {
                recordLatestWebSources(sessionId, res.toSourcesJsonArray());
            }
            String out = res.toJson().toString();
            emitToolAudit(app, sessionId, res.ok, "联网直查", out);
            return out;
        }

        if (LocalUtilityToolPack.TOOL_READ_LOCAL_DOCUMENT.equals(name)) {
            String filePath = safeArgs.optString("file_path", safeArgs.optString("path", "")).trim();
            int maxChars = safeArgs.optInt("max_chars", LocalUtilityToolPack.DEFAULT_DOC_MAX_CHARS);
            java.io.File targetFile = filePath.isEmpty() ? null : new java.io.File(filePath);
            LocalUtilityToolPack.DocumentReadResult res =
                    LocalUtilityToolPack.readLocalDocument(app, targetFile, maxChars);
            String out = res.toJson().toString();
            if (res.reviewRequired && !res.ocrWarning.isEmpty() && app != null && sessionId != null) {
                emitSystemNote(app, sessionId, "扫描件识别核对提示：" + res.ocrWarning);
            }
            emitToolAudit(app, sessionId, res.ok, "读取本机文档", out);
            return out;
        }

        if (LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP.equals(name) || "request_room_catchup".equals(name)) {
            String roomId = safeArgs.optString("room_id", safeArgs.optString("roomId", "")).trim();
            String sinceId = safeArgs.optString("since_message_id", safeArgs.optString("sinceMessageId", "")).trim();
            AccessPolicyManager.DecisionResult policy = AccessPolicyManager.evaluateLocalAction(
                    app, LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP, roomId, false);
            LocalUtilityToolPack.DesktopTransportPort transport = null;
            if (!policy.isBlockedPrivacy()) {
                transport = desktopOverride != null
                        ? desktopOverride
                        : tryBuildPairedDesktopPort(app, Collections.emptyList());
            }
            LocalUtilityToolPack.UtilityState state =
                    (transport != null && desktopOverride != null) ? transport.state() : SHARED_UTILITY_STATE;
            HarnessV2Contracts.CatchupBrief brief =
                    LocalUtilityToolPack.fetchReturnCatchup(roomId, sinceId, transport, state);
            JSONArray bulletsJson = new JSONArray();
            for (HarnessV2Contracts.CatchupBullet b : brief.bullets) {
                bulletsJson.put(new JSONObject()
                        .put("kind", b.kind)
                        .put("text", b.text)
                        .put("targetMessageId", b.targetMessageId)
                        .put("targetVersionId", b.targetVersionId)
                        .put("threadId", b.threadId));
            }
            JSONObject resObj = new JSONObject()
                    .put("ok", !brief.bullets.isEmpty() || !"offline".equals(brief.source))
                    .put("roomId", brief.roomId)
                    .put("sinceMessageId", brief.sinceMessageId)
                    .put("source", brief.source)
                    .put("bullets", bulletsJson)
                    .put("summaryMarkdown", formatCatchupBriefMarkdown(brief));
            String out = resObj.toString();
            emitToolAudit(app, sessionId, true, "群聊三句速览", out);
            return out;
        }

        if (LocalUtilityToolPack.TOOL_DELEGATE_TO_DESKTOP_SESSION.equals(name)) {
            String hostId = safeArgs.optString("target_host_id", safeArgs.optString("hostId", "")).trim();
            String targetSid = safeArgs.optString("target_session_id", safeArgs.optString("sessionId", "")).trim();
            String wsDir = safeArgs.optString("workspace_dir", safeArgs.optString("workspaceDir", "")).trim();
            String instruction = safeArgs.optString("instruction", safeArgs.optString("text", "")).trim();
            String refMsgId = safeArgs.optString("ref_message_id", safeArgs.optString("refMessageId", "")).trim();
            String refVerId = safeArgs.optString("ref_version_id", safeArgs.optString("refVersionId", "")).trim();
            String idempKey = safeArgs.optString("idempotency_key", safeArgs.optString("requestId", "")).trim();
            boolean waitForReply = safeArgs.optBoolean("wait_for_reply", false);
            boolean lookupOnly = "receipt".equalsIgnoreCase(safeArgs.optString("action", "").trim());
            List<String> attUris = extractStringArrayArg(safeArgs, "attachment_uris");

            AccessPolicyManager.DecisionResult policy = AccessPolicyManager.evaluateLocalAction(
                    app, LocalUtilityToolPack.TOOL_DELEGATE_TO_DESKTOP_SESSION, instruction, false);
            if (policy.isBlockedPrivacy()) {
                JSONObject blocked = new JSONObject()
                        .put("ok", false)
                        .put("blockedPrivacy", true)
                        .put("failureReason", policy.reason);
                emitToolAudit(app, sessionId, false, "跨端委派（隐私拦截）", blocked.toString());
                return blocked.toString();
            }

            LocalUtilityToolPack.DelegateRequest req = new LocalUtilityToolPack.DelegateRequest(
                    hostId, targetSid, wsDir, instruction, refMsgId, refVerId, idempKey,
                    attUris, waitForReply, LocalUtilityToolPack.DEFAULT_DELEGATE_TIMEOUT_MS);
            LocalUtilityToolPack.DesktopTransportPort transport = desktopOverride != null
                    ? desktopOverride
                    : tryBuildPairedDesktopPort(app, attUris);
            LocalUtilityToolPack.DelegateResult res = lookupOnly
                    ? LocalUtilityToolPack.lookupDelegateReceipt(req, transport)
                    : LocalUtilityToolPack.delegateToDesktopSession(req, transport);
            String out = res.toJson().toString();
            emitToolAudit(app, sessionId, res.ok, "跨端会话委派", out);
            return out;
        }

        if (LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC.equals(name)) {
            String question = safeArgs.optString("question",
                    safeArgs.optString("topic", safeArgs.optString("text", ""))).trim();
            boolean anonymous = safeArgs.optBoolean("anonymous",
                    NaturalIntentBridge.isAnonymousDiscussionHint(question));
            String wsDir = safeArgs.optString("workspace_dir",
                    safeArgs.optString("workspaceDir", "")).trim();
            String requestId = safeArgs.optString("request_id",
                    safeArgs.optString("requestId", "")).trim();
            String preset = safeArgs.optString("preset", "").trim();
            boolean defaultBlind = "pair".equalsIgnoreCase(preset)
                    || NaturalIntentBridge.isBlindFirstRoundHint(question);
            boolean blindFirstRound = safeArgs.has("blind_first_round")
                    ? safeArgs.optBoolean("blind_first_round", defaultBlind)
                    : safeArgs.optBoolean("blindFirstRound", defaultBlind);
            List<String> preferredModels = extractPreferredModelsArg(safeArgs);

            AccessPolicyManager.DecisionResult policy = AccessPolicyManager.evaluateLocalAction(
                    app, LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC, question, false);
            if (policy.isBlockedPrivacy()) {
                JSONObject blocked = new JSONObject()
                        .put("ok", false)
                        .put("offline", false)
                        .put("blockedPrivacy", true)
                        .put("status", "blocked_privacy")
                        .put("message", policy.reason);
                emitToolAudit(app, sessionId, false, "发起多脑自由议题（隐私拦截）", blocked.toString());
                return blocked.toString();
            }

            LocalUtilityToolPack.MultiBrainTopicRequest req =
                    new LocalUtilityToolPack.MultiBrainTopicRequest(
                            question, anonymous, preferredModels, wsDir, requestId,
                            LocalUtilityToolPack.DEFAULT_DELEGATE_TIMEOUT_MS, preset, blindFirstRound);
            LocalUtilityToolPack.DesktopTransportPort transport = desktopOverride != null
                    ? desktopOverride
                    : tryBuildPairedDesktopPort(app, Collections.emptyList());
            LocalUtilityToolPack.MultiBrainTopicResult res =
                    LocalUtilityToolPack.startMultiBrainTopic(req, transport);
            String out = res.toJson().toString();
            emitToolAudit(app, sessionId, res.ok, "发起多脑自由议题", out);
            UiSink sinkNow = activeSink;
            if (sinkNow != null && (res.ok || res.offline)) {
                sinkNow.onMultiBrainTopicReady(res);
            }
            return out;
        }

        return buildUnknownToolJson(name);
    }

    private static List<String> extractPreferredModelsArg(JSONObject safeArgs) {
        List<String> list = extractStringArrayArg(safeArgs, "preferred_models");
        if (!list.isEmpty()) return list;
        list = extractStringArrayArg(safeArgs, "preferredModels");
        if (!list.isEmpty()) return list;
        String rawStr = safeArgs.optString("preferred_models",
                safeArgs.optString("preferredModels", "")).trim();
        if (rawStr.isEmpty()) return Collections.emptyList();
        List<String> parsed = new ArrayList<>();
        for (String part : rawStr.split("[,，、;；\\s]+")) {
            String clean = part == null ? "" : part.trim();
            if (!clean.isEmpty() && !parsed.contains(clean)) parsed.add(clean);
        }
        return parsed;
    }

    private static LocalUtilityToolPack.DesktopTransportPort tryBuildPairedDesktopPort(
            Context app, List<String> selectedUris) {
        if (app == null) return null;
        try {
            if (ConfigManager.isCleanShieldStealthActive(app)) return null;
            ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(app);
            if (!PairedUpdate.hasEncryptedUpdateChannel(host)) return null;
            return LocalUtilityToolPack.pairedDesktop(app, host, selectedUris);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 亮屏时仅拦截无意义的重复唤醒键 (KEYCODE_WAKEUP / 224)；
     * 绝不拦截 KEYCODE_POWER / KEYCODE_SLEEP / 26，确保亮屏时机主让 AI 锁屏/息屏能够正常执行。
     */
    static boolean isRedundantWakeupKeyeventWhenScreenOn(boolean mainScreenOn, String cmd) {
        if (!mainScreenOn || cmd == null || cmd.trim().isEmpty()) {
            return false;
        }
        return cmd.matches("(?is).*\\binput\\s+(?:-d\\s+\\d+\\s+)?keyevent\\s+(?:--longpress\\s+)?(?:224|KEYCODE_WAKEUP)\\b.*");
    }

    /**
     * 判断 run_shell 在无前台 UI（sink == null）时是否可直接放行：
     * 所有非毁机命令（如 am force-stop、settings put、input keyevent 26、常规查询）直接放行，不再被 sink == null 死锁；
     * 仅真正毁机/清数据高危红线命令需要前台界面当面确认。
     */
    static boolean canExecuteShellWithoutUiSink(String cmd) {
        return !PrivilegeExecutor.isHighRisk(cmd);
    }

    static boolean isExoRemoteAuditSuccess(String action, Boolean explicitOk, String output) {
        if (explicitOk != null && !explicitOk) {
            return false;
        }
        String text = output != null ? output.trim() : "";
        if (text.isEmpty()) {
            return false;
        }
        if (text.startsWith("{")) {
            try {
                JSONObject obj = new JSONObject(text);
                if (obj.has("ok") && !obj.optBoolean("ok", false)) {
                    return false;
                }
                if (obj.has("accepted") && !obj.optBoolean("accepted", false)) {
                    return false;
                }
                String err = obj.optString("error", "").trim();
                if (!err.isEmpty() && !obj.optBoolean("ok", false)) {
                    return false;
                }
            } catch (Throwable ignored) {}
        }
        String low = text.toLowerCase(java.util.Locale.ROOT);
        if (text.contains("尚未配对")
                || text.contains("未配对")
                || text.contains("未连上")
                || text.contains("暂未连上")
                || text.contains("暂未连接")
                || text.contains("无法连接")
                || text.contains("不可达")
                || text.contains("离线")
                || text.contains("开关已关闭")
                || text.contains("已暂停网络探测")
                || text.contains("失败")
                || text.contains("超时")
                || text.contains("未授权")
                || text.contains("校验未通过")
                || text.contains("未提供")
                || text.contains("暂未受理")
                || low.contains("connection refused")
                || low.contains("unreachable")
                || low.contains("timed out")
                || low.contains("timeout")
                || low.contains("unpaired")
                || low.contains("offline")
                || low.contains("unauthorized")) {
            return false;
        }
        return true;
    }

    static JSONObject executeConfigureWorkspace(Context app, JSONObject args, UiSink sink) {
        JSONObject out = new JSONObject();
        String action = args != null ? args.optString("action", "get").trim().toLowerCase(java.util.Locale.ROOT) : "get";
        if (action.isEmpty()) action = "get";
        WorkspaceLayoutConfig cfg = WorkspaceLayoutConfig.load(app);
        boolean ok = true;
        boolean changed = false;
        String highlightMod = "";
        String note = "";

        try {
            if ("get".equals(action)) {
                note = "已读取当前工作台模块配置与屏幕形态。";
            } else if ("mount".equals(action)) {
                Integer pos = args != null && args.has("position") && !args.isNull("position")
                        ? args.optInt("position") : null;
                List<String> targets = extractModuleTargets(args);
                if (targets.isEmpty()) {
                    ok = false;
                    note = "未识别要装入的功能模块，请指定 exo、console、apps、memory 或 doctor。";
                } else {
                    List<String> mountedNames = new ArrayList<>();
                    int curPos = pos != null ? pos : -1;
                    for (String raw : targets) {
                        String norm = WorkspaceLayoutConfig.normalizeModuleId(raw);
                        if (norm != null && cfg.mountModule(norm, curPos >= 0 ? curPos : null)) {
                            if (curPos >= 0) curPos++;
                            if (highlightMod.isEmpty()) highlightMod = norm;
                            mountedNames.add(WorkspaceLayoutConfig.getModulePlainName(norm));
                            changed = true;
                        }
                    }
                    if (!changed) {
                        ok = false;
                        note = "未能识别目标模块名称。";
                    } else {
                        if (!highlightMod.isEmpty()) {
                            cfg.setSideModule(highlightMod);
                        }
                        note = "已装入模块：" + joinChineseList(mountedNames);
                    }
                }
            } else if ("unmount".equals(action)) {
                List<String> targets = extractModuleTargets(args);
                if (targets.isEmpty()) {
                    ok = false;
                    note = "未识别要收起的功能模块。";
                } else {
                    List<String> hiddenNames = new ArrayList<>();
                    boolean hitMinGuard = false;
                    for (String raw : targets) {
                        String norm = WorkspaceLayoutConfig.normalizeModuleId(raw);
                        if (norm == null) continue;
                        if (cfg.unmountModule(norm)) {
                            hiddenNames.add(WorkspaceLayoutConfig.getModulePlainName(norm));
                            changed = true;
                        } else {
                            hitMinGuard = true;
                        }
                    }
                    if (!changed && hitMinGuard) {
                        ok = false;
                        note = "至少需要保留 1 个可见功能模块，未全部收起。";
                    } else if (!changed) {
                        ok = false;
                        note = "未能识别要收起的模块名称。";
                    } else {
                        note = "已收起模块：" + joinChineseList(hiddenNames)
                                + (hitMinGuard ? "（已自动保留最后 1 个模块）" : "");
                    }
                }
            } else if ("reorder".equals(action)) {
                List<String> order = extractModuleTargets(args);
                if (cfg.reorderModules(order)) {
                    changed = true;
                    note = "已按新顺序排列界面模块。";
                } else {
                    ok = false;
                    note = "请提供有效的模块顺序列表。";
                }
            } else if ("set_side_module".equals(action)) {
                String raw = args != null ? args.optString("module", "") : "";
                if (raw.trim().isEmpty()) {
                    List<String> targets = extractModuleTargets(args);
                    if (!targets.isEmpty()) raw = targets.get(0);
                }
                String norm = WorkspaceLayoutConfig.normalizeModuleId(raw);
                if (norm != null && cfg.setSideModule(norm)) {
                    changed = true;
                    highlightMod = norm;
                    note = "已将「" + WorkspaceLayoutConfig.getModulePlainName(norm) + "」装入右侧面板。";
                } else {
                    ok = false;
                    note = "未识别目标功能模块名称。";
                }
            } else if ("set_layout".equals(action)) {
                String rawLayout = args != null ? args.optString("layout", "") : "";
                if (cfg.setDualPanePref(rawLayout)) {
                    changed = true;
                    String pref = cfg.getDualPanePref();
                    note = ScreenLayoutSpec.PREF_DUAL.equals(pref)
                            ? "已切换为双栏偏好（宽屏生效）。"
                            : (ScreenLayoutSpec.PREF_SINGLE.equals(pref)
                            ? "已切换为单栏视图。"
                            : "已恢复按窗口宽度自动切换单双栏。");
                } else {
                    ok = false;
                    note = "布局模式仅支持 auto、dual 或 single。";
                }
            } else if ("reset".equals(action)) {
                cfg.reset();
                changed = true;
                highlightMod = cfg.getSideModule();
                note = "已恢复默认界面布局与全部功能模块。";
            } else {
                ok = false;
                note = "不支持的操作类型：" + action;
            }

            if (changed) {
                WorkspaceLayoutConfig.save(app, cfg);
                if (sink != null) {
                    sink.onWorkspaceLayoutUpdated(cfg.copy(), highlightMod, note);
                }
            }

            out.put("ok", ok);
            out.put("action", action);
            out.put("note", note);
            out.put("workspace", cfg.toJson());
            ScreenLayoutSpec spec = sink != null ? sink.getCurrentScreenLayoutSpec() : null;
            if (spec != null) {
                ScreenLayoutSpec refreshed = spec.withDualPanePref(cfg.getDualPanePref());
                out.put("viewport", refreshed.toJson());
                out.put("mode", refreshed.mode);
                out.put("dualPane", refreshed.dualPane);
            } else {
                out.put("mode", "unknown");
                out.put("dualPane", false);
            }
            return out;
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("action", action);
                out.put("note", "配置工作台失败：" + t.getMessage());
            } catch (Throwable ignored) {}
        }
        return out;
    }

    static JSONObject executeAssembleSurface(Context app, JSONObject args, UiSink sink) {
        JSONObject out = new JSONObject();
        try {
            List<String> requestedAdd = extractStringArrayArg(args, "modules");
            List<String> requestedDismiss = extractStringArrayArg(args, "dismiss");
            String reason = args != null ? args.optString("reason", "").trim() : "";

            List<String> dismissedIds = new ArrayList<>();
            List<String> addedIds = new ArrayList<>();
            if (!requestedDismiss.isEmpty()) {
                DynamicSurfaceAssembler.SurfaceChange dc =
                        DynamicSurfaceAssembler.dismiss(app, requestedDismiss);
                dismissedIds.addAll(dc.dismissedIds);
            }
            if (!requestedAdd.isEmpty()) {
                DynamicSurfaceAssembler.SurfaceChange ac =
                        DynamicSurfaceAssembler.assemble(app, requestedAdd, reason);
                addedIds.addAll(ac.addedIds);
                // 若模型重复装配已存在模块，也把规范化 ID 告知 UI 以便刷新状态与轻高亮
                if (addedIds.isEmpty()) {
                    addedIds.addAll(DynamicSurfaceAssembler.normalizeModuleIdList(requestedAdd));
                }
            }

            List<DynamicSurfaceAssembler.ActiveModule> activeNow =
                    DynamicSurfaceAssembler.getActiveModules(app);
            JSONArray activeArr = new JSONArray();
            for (DynamicSurfaceAssembler.ActiveModule am : activeNow) {
                activeArr.put(am.toJson());
            }

            boolean ok = !requestedAdd.isEmpty() || !requestedDismiss.isEmpty();
            StringBuilder note = new StringBuilder();
            if (!addedIds.isEmpty()) {
                note.append("已打开功能卡片：").append(DynamicSurfaceAssembler.joinModuleTitles(addedIds));
            }
            if (!dismissedIds.isEmpty()) {
                if (note.length() > 0) note.append("；");
                note.append("已收起：").append(DynamicSurfaceAssembler.joinModuleTitles(dismissedIds));
            }
            if (note.length() == 0) {
                note.append("未指定有效的功能卡片 ID（支持：remote / stealth / pocket / connect / bg_display / memory）。");
            }

            if (sink != null && (!addedIds.isEmpty() || !dismissedIds.isEmpty())) {
                sink.onSurfaceAssembled(addedIds, dismissedIds, reason);
            }

            out.put("ok", ok);
            out.put("added", new JSONArray(addedIds));
            out.put("dismissed", new JSONArray(dismissedIds));
            out.put("reason", reason);
            out.put("note", note.toString());
            out.put("activeModules", activeArr);
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("note", "打开功能卡片失败：" + t.getMessage());
            } catch (Throwable ignored) {}
        }
        return out;
    }

    /**
     * 通用声明式手机端自控原语执行器 (shellmind_control)：
     * 零硬编码宿主名/商业包名/固定端口，全部返回结构化 JSON 供手机驻留 AI 直接消费。
     */
    static JSONObject executeShellmindControl(Context app, JSONObject args, UiSink sink) {
        JSONObject out = new JSONObject();
        String action = args != null ? args.optString("action", "").trim().toLowerCase(java.util.Locale.ROOT) : "";
        try {
            out.put("action", action);
            if (action.isEmpty() || "inspect_capabilities".equals(action)) {
                out.put("action", "inspect_capabilities");
                boolean stealth = app != null && AutoStealthGuard.isLevel1ManualStealthActive(app);
                ExoHostProfileStore.HostProfile activeHost = app != null ? ExoHostProfileStore.getActiveHost(app) : null;
                boolean usbDetected = ExoRemoteClient.isUsbDirectDetected();
                boolean desktopOnline = !stealth && app != null && (usbDetected
                        || MobileCompanionServer.hasRecentDesktopContact(120_000L));
                boolean remoteOnline = !stealth && activeHost != null
                        && ExoHostProfileStore.CHANNEL_REMOTE.equals(activeHost.lastActiveChannel)
                        && activeHost.lastOnlineAtMs > 0L
                        && (System.currentTimeMillis() - activeHost.lastOnlineAtMs) <= 180_000L;
                ConnectionStateEngine.Snapshot snap = ConnectionStateEngine.capture(
                        app, desktopOnline, remoteOnline,
                        ExoRemoteClient.getLastDiscoveredHubUrl(),
                        activeHost != null ? activeHost.hostName : "");

                JSONObject connObj = new JSONObject();
                connObj.put("routeTier", snap.activeRouteTier.name());
                connObj.put("channelLabel", snap.engineChannelLabel);
                connObj.put("topPillText", snap.topPillText);
                connObj.put("wifiConnected", snap.wifiConnected);
                connObj.put("hotspotActive", snap.hotspotActive);
                connObj.put("lanCapable", snap.lanCapable);
                connObj.put("usbTunnelReady", snap.usbTunnelReady);
                connObj.put("desktopOnline", snap.desktopOnline);
                connObj.put("remoteEngineOnline", snap.remoteEngineOnline);
                connObj.put("stealthActive", stealth);

                JSONArray ifaceArr = new JSONArray();
                for (ExoRemoteClient.LocalLanInterface li : ExoRemoteClient.listActiveLocalLanInterfaces()) {
                    JSONObject io = new JSONObject();
                    io.put("name", li.name);
                    io.put("ip", li.inet4 != null ? li.inet4.getHostAddress() : "");
                    io.put("prefixLen", li.prefixLen);
                    io.put("isHotspot", ExoRemoteClient.isHotspotInterfaceName(li.name));
                    ifaceArr.put(io);
                }
                connObj.put("localLanInterfaces", ifaceArr);

                JSONArray hostsArr = new JSONArray();
                List<ExoHostProfileStore.HostProfile> savedHosts =
                        app != null ? ExoHostProfileStore.listHosts(app) : Collections.emptyList();
                for (ExoHostProfileStore.HostProfile hp : savedHosts) {
                    JSONObject ho = new JSONObject();
                    ho.put("hostId", hp.hostId);
                    ho.put("hostName", hp.hostName);
                    ho.put("isActive", activeHost != null && hp.hostId.equals(activeHost.hostId));
                    ho.put("hasUsb", hp.hasUsb());
                    ho.put("lanCount", hp.lanUrls.size());
                    ho.put("remoteCount", hp.remoteUrls.size());
                    ho.put("hasE2ee", hp.hasE2ee());
                    ho.put("selectedAgentHostId", hp.selectedAgentHostId);
                    ho.put("selectedAgentHostName", hp.selectedAgentHostName);
                    ho.put("lastActiveChannel", hp.lastActiveChannel);
                    hostsArr.put(ho);
                }

                JSONObject permsObj = new JSONObject();
                permsObj.put("overlay", snap.overlayPermGranted);
                permsObj.put("notifications", snap.notifPermGranted);
                permsObj.put("developerOptions", snap.devOptionsEnabled);
                permsObj.put("usageStats", snap.usageStatsPermGranted);
                permsObj.put("notificationListener", app != null && ShellMindNotificationService.isNotificationAccessEnabled(app));

                PrivilegeExecutor.Mode privMode = PrivilegeExecutor.detectBestMode();
                JSONObject localOcrObj = LocalOcrEngine.buildCapabilityStatusJson(app);
                JSONObject bgObj = new JSONObject();
                bgObj.put("ready", snap.bgDisplayReady);
                bgObj.put("privilegeMode", privMode != null ? privMode.name() : "NONE");
                bgObj.put("runtimeRequiresWifi", false);
                bgObj.put("runtimeRequiresUsb", false);
                bgObj.put("runtimeTruth", snap.bgDisplayReady
                        ? ProductTruthRegistry.BG_RUNTIME_TRUTH_READY
                        : ProductTruthRegistry.BG_RUNTIME_TRUTH_NOT_READY);
                bgObj.put("wirelessPairReadySteps", snap.wirelessPairReadyStepsCount());
                bgObj.put("wirelessPairBlocker", snap.bgDisplayReady
                        ? "NONE_ALREADY_READY"
                        : snap.wirelessPairBlocker.name());
                bgObj.put("reason", snap.bgDisplayReady
                        ? "后台副屏已就绪，拔线或切 4G/5G 均正常运行"
                        : (snap.bgRelayGate != null ? snap.bgRelayGate.reason : ""));
                bgObj.put("localOcrFallbackReady", localOcrObj.optBoolean("available", false));

                out.put("ok", true);
                out.put("connection", connObj);
                out.put("savedHosts", hostsArr);
                out.put("permissions", permsObj);
                out.put("bgDisplay", bgObj);
                out.put("localOcr", localOcrObj);
                out.put("note", "已读取当前设备实时连接态、已保存主机清单、权限、副屏与本地离线中文识字现状。");
                return out;
            }

            if ("discover_engines".equals(action)) {
                int timeoutMs = args != null ? args.optInt("timeout_ms", 1200) : 1200;
                List<ExoRemoteClient.DiscoveredEngineHost> discovered =
                        ExoRemoteClient.discoverEnginesViaUdp8956(app, timeoutMs);
                JSONArray discArr = new JSONArray();
                for (ExoRemoteClient.DiscoveredEngineHost d : discovered) {
                    JSONObject item = new JSONObject();
                    item.put("hostId", d.hostId);
                    item.put("hostName", d.hostName);
                    item.put("primaryLanUrl", d.primaryLanUrl());
                    item.put("lanUrlCount", d.lanUrls.size());
                    item.put("remoteUrlCount", d.remoteUrls.size());
                    item.put("hasUsbUrl", !d.usbUrl.isEmpty());
                    discArr.put(item);
                }
                // 同时检查已有主机 USB 端点
                ExoHostProfileStore.HostProfile activeHost = app != null ? ExoHostProfileStore.getActiveHost(app) : null;
                String usbOrigin = ExoRemoteClient.probeUsbDirectEndpoint(app, activeHost);
                out.put("ok", true);
                out.put("discoveredCount", discovered.size());
                out.put("discoveredHosts", discArr);
                out.put("usbDirectDetected", !usbOrigin.isEmpty());
                out.put("note", discovered.isEmpty() && usbOrigin.isEmpty()
                        ? "当前未在局域网或热点中探测到在线桌面引擎，可确认电脑引擎已启动或使用远程加密直连。"
                        : ("已发现 " + discovered.size() + " 台局域网/热点桌面引擎"
                                + (!usbOrigin.isEmpty() ? "，并检测到 USB 有线直连" : "") + "。"));
                return out;
            }

            if ("connect_host".equals(action)) {
                String requestedHostId = args != null ? args.optString("host_id", "").trim() : "";
                ExoHostProfileStore.HostProfile target = null;
                if (app != null) {
                    if (!requestedHostId.isEmpty()) {
                        target = ExoHostProfileStore.setActiveHost(app, requestedHostId);
                        if(target==null) {
                            out.put("ok",false);
                            out.put("error","selected_host_not_found");
                            out.put("note","没有找到指定电脑，请重新选择。");
                            return out;
                        }
                        RemoteRelayCommandPoller.ensureSyncedWithHostState(app);
                        ExoStreamHub.ensureSyncedWithHostState(app);
                    }
                    if (target == null) {
                        target = ExoHostProfileStore.getActiveHost(app);
                    }
                }
                if (target == null) {
                    out.put("ok", false);
                    out.put("error", "no_saved_host");
                    out.put("note", "当前尚未保存电脑主机，请先扫描配对链接或调用 discover_engines 发现局域网电脑。");
                    return out;
                }
                ExoRemoteClient.probeUsbDirectEndpoint(app, target);
                ExoRemoteClient.EngineStatusResult st = ExoRemoteClient.fetchEngineStatus(app, target);
                if (st.ok && sink != null) {
                    sink.onEngineChannelUsed(st.channelUsed, st.encrypted);
                }
                JSONArray liveHostsArr = new JSONArray();
                for (ExoRemoteClient.AgentHostInfo ah : st.hosts) {
                    JSONObject ho = new JSONObject();
                    ho.put("hostId", ah.hostId);
                    ho.put("hostName", ah.hostName);
                    ho.put("callable", ah.callable);
                    ho.put("subtitle", ExoRemoteClient.formatHostSubtitle(ah));
                    liveHostsArr.put(ho);
                }
                out.put("ok", st.ok);
                out.put("hostId", target.hostId);
                out.put("hostName", !st.hostName.isEmpty() ? st.hostName : target.hostName);
                out.put("channelUsed", st.channelUsed);
                out.put("encrypted", st.encrypted);
                out.put("agentHosts", liveHostsArr);
                out.put("error", st.error);
                out.put("note", st.ok
                        ? ("已通过 " + st.channelUsed + " 连上「" + target.hostName + "」，共发现 " + st.hosts.size() + " 个在线执行宿主。")
                        : ("暂未连上「" + target.hostName + "」：" + st.error));
                return out;
            }

            if ("switch_agent_host".equals(action)) {
                String requestedHostId = args != null ? args.optString("host_id", "").trim() : "";
                String agentHostId = args != null ? args.optString("agent_host_id", "").trim() : "";
                String agentHostName = args != null ? args.optString("agent_host_name", "").trim() : "";
                if (agentHostId.isEmpty()) {
                    out.put("ok", false);
                    out.put("error", "missing_agent_host_id");
                    out.put("note", "请传入要切换的目标执行宿主 agent_host_id（可传 auto 或引擎实时返回的宿主 ID）。");
                    return out;
                }
                ExoHostProfileStore.HostProfile target = app != null
                        ? (!requestedHostId.isEmpty()
                                ? ExoHostProfileStore.getHostById(app, requestedHostId)
                                : ExoHostProfileStore.getActiveHost(app))
                        : null;
                if (target == null) {
                    out.put("ok", false);
                    out.put("error", "no_active_host");
                    out.put("note", "当前没有已绑定的电脑主机，无法切换执行宿主。");
                    return out;
                }
                String resolvedId = agentHostId;
                String resolvedName = agentHostName;
                boolean matchedFromLive = false;
                if (ExoHostProfileStore.DEFAULT_AGENT_HOST_ID.equalsIgnoreCase(agentHostId)) {
                    resolvedId = ExoHostProfileStore.DEFAULT_AGENT_HOST_ID;
                    resolvedName = ExoHostProfileStore.DEFAULT_AGENT_HOST_NAME;
                } else {
                    // 优先向引擎实时拉取在线宿主列表进行动态解析（零写死任何宿主 ID）
                    ExoRemoteClient.EngineHostsResult hr = ExoRemoteClient.fetchEngineHosts(app, target);
                    if (hr.ok) {
                        if (sink != null) sink.onEngineChannelUsed(hr.channelUsed, hr.encrypted);
                        for (ExoRemoteClient.AgentHostInfo ah : hr.hosts) {
                            if (ah.hostId.equalsIgnoreCase(agentHostId)
                                    || ah.hostName.equalsIgnoreCase(agentHostId)) {
                                resolvedId = ah.hostId;
                                resolvedName = ah.hostName;
                                matchedFromLive = true;
                                break;
                            }
                        }
                        if (!matchedFromLive && !hr.hosts.isEmpty()) {
                            JSONArray avail = new JSONArray();
                            for (ExoRemoteClient.AgentHostInfo ah : hr.hosts) {
                                avail.put(new JSONObject()
                                        .put("hostId", ah.hostId)
                                        .put("hostName", ah.hostName)
                                        .put("callable", ah.callable));
                            }
                            out.put("ok", false);
                            out.put("error", "agent_host_not_found");
                            out.put("availableAgentHosts", avail);
                            out.put("note", "当前电脑引擎未返回名为「" + agentHostId + "」的宿主，请从 availableAgentHosts 中选择。");
                            return out;
                        }
                    }
                    if (resolvedName.isEmpty()) {
                        resolvedName = ExoHostProfileStore.resolveDefaultAgentLabel(resolvedId);
                    }
                }
                ExoHostProfileStore.HostProfile updated = ExoHostProfileStore.updateSelectedAgentHost(
                        app, target.hostId, resolvedId, resolvedName);
                if (updated != null && sink != null) {
                    sink.onConfigUpdated();
                }
                out.put("ok", updated != null);
                out.put("hostId", target.hostId);
                out.put("selectedAgentHostId", updated != null ? updated.selectedAgentHostId : resolvedId);
                out.put("selectedAgentHostName", updated != null ? updated.selectedAgentHostName : resolvedName);
                out.put("verifiedLive", matchedFromLive);
                out.put("note", updated != null
                        ? ("已将执行宿主切换为「" + updated.selectedAgentHostName + "」。")
                        : "切换执行宿主失败。");
                return out;
            }

            if ("revive_bg_display".equals(action)) {
                String targetPkg = args != null ? args.optString("target_package", "").trim() : "";
                String probePkg = !targetPkg.isEmpty() ? targetPkg
                        : (app != null ? app.getPackageName() : "");
                boolean readyNow = app != null && BgBrowserRelayController.isBgDisplayReady(app);
                PrivilegeExecutor.Mode bestMode = PrivilegeExecutor.detectBestMode();
                if (readyNow) {
                    int did = PrivilegeExecutor.ensureBgDisplay(720, 1600, 320);
                    String bgDiag = PrivilegeExecutor.getBgDisplayDiag();
                    if (did > 0) {
                        out.put("ok", true);
                        out.put("ready", true);
                        out.put("displayId", did);
                        out.put("bgDiag", bgDiag);
                        out.put("path", bestMode != null ? bestMode.name() : "SHIZUKU");
                        out.put("note", "后台副屏已就绪（displayId=" + did + "），可直接执行后台查软件任务。");
                        return out;
                    }
                    BgDisplayRecoveryEngine.RecoveryOutcome recovery =
                            BgDisplayRecoveryEngine.recoverOnDevice(app, probePkg);
                    if (recovery != null && recovery.isReady() && recovery.displayId > 0) {
                        out.put("ok", true);
                        out.put("ready", true);
                        out.put("displayId", recovery.displayId);
                        out.put("recoveryStatus", recovery.status.name());
                        out.put("bgDiag", bgDiag);
                        out.put("note", "后台副屏已通过五阶段自愈恢复（displayId=" + recovery.displayId + "）。");
                        return out;
                    }
                    String localDiag = BgDisplayRecoveryEngine.buildLocalFailureDiagnostic(recovery);
                    out.put("ok", false);
                    out.put("ready", false);
                    out.put("shizukuAlive", true);
                    out.put("bgDiag", bgDiag);
                    out.put("recoveryStatus", recovery != null ? recovery.status.name() : "");
                    out.put("localDiagnostic", localDiag);
                    out.put("note", "高权限中枢已在线，但后台虚拟副屏创建失败。\n\n" + localDiag);
                    return out;
                }
                // 真正调用 SelfAdbReviver 尝试无线调试 / 本机 ADB 唤醒 sm_shz_hub（绝不在 Root 下仅靠 echo 谎报副屏就绪）
                SelfAdbReviver.ReviveResult rev = SelfAdbReviver.autoEnsureShizukuHub(app, false);
                if (rev != null && rev.hubAlive && PrivilegeExecutor.isShizukuGranted()) {
                    PrivilegeExecutor.ensureUserServiceAsync();
                    try { Thread.sleep(300L); } catch (InterruptedException ignored) {}
                    int did = PrivilegeExecutor.ensureBgDisplay(720, 1600, 320);
                    String bgDiag = PrivilegeExecutor.getBgDisplayDiag();
                    if (did > 0) {
                        out.put("ok", true);
                        out.put("ready", true);
                        out.put("displayId", did);
                        out.put("port", rev.port);
                        out.put("bgDiag", bgDiag);
                        out.put("detail", rev.detail);
                        out.put("note", "已成功唤醒后台副屏（displayId=" + did + "），可直接执行后台查软件任务。");
                        return out;
                    }
                    BgDisplayRecoveryEngine.RecoveryOutcome recovery =
                            BgDisplayRecoveryEngine.recoverOnDevice(app, probePkg);
                    String localDiag = BgDisplayRecoveryEngine.buildLocalFailureDiagnostic(recovery);
                    out.put("ok", false);
                    out.put("ready", false);
                    out.put("shizukuAlive", true);
                    out.put("port", rev.port);
                    out.put("detail", rev.detail);
                    out.put("bgDiag", bgDiag);
                    out.put("recoveryStatus", recovery != null ? recovery.status.name() : "");
                    out.put("localDiagnostic", localDiag);
                    out.put("note", "高权限服务已唤醒，但创建后台虚拟副屏失败。\n\n" + localDiag);
                    return out;
                }
                // 离机异常路径：接入 F2 BgDisplayRecoveryEngine 5 阶段探测与自愈，并透传脱敏本地诊断
                BgDisplayRecoveryEngine.RecoveryOutcome recovery =
                        BgDisplayRecoveryEngine.recoverOnDevice(app, probePkg);
                if (recovery != null && recovery.isReady() && recovery.displayId > 0) {
                    out.put("ok", true);
                    out.put("ready", true);
                    out.put("displayId", recovery.displayId);
                    out.put("recoveryStatus", recovery.status.name());
                    out.put("note", "已通过离机五阶段探测与自愈恢复后台副屏（displayId=" + recovery.displayId + "）。");
                    return out;
                }
                String localDiag = BgDisplayRecoveryEngine.buildLocalFailureDiagnostic(recovery);
                // 诚实回报真实唤醒诊断与缺失前置
                ConnectionStateEngine.Snapshot snap = ConnectionStateEngine.capture(app, false);
                JSONArray missing = new JSONArray();
                if (!snap.wifiConnected) missing.put("wifi_connection");
                if (!snap.devOptionsEnabled) missing.put("developer_options");
                if (!snap.notifPermGranted) missing.put("post_notifications");
                if (app == null || !ConfigManager.isWirelessAdbPaired(app)) {
                    missing.put("wireless_debugging_pair");
                }
                String revDetail = (rev != null && rev.detail != null) ? rev.detail.trim() : "";
                String bgDiag = PrivilegeExecutor.getBgDisplayDiag();
                out.put("ok", false);
                out.put("ready", false);
                out.put("portFound", rev != null && rev.portFound);
                out.put("port", rev != null ? rev.port : -1);
                out.put("detail", revDetail);
                out.put("bgDiag", bgDiag);
                out.put("recoveryStatus", recovery != null ? recovery.status.name() : "");
                out.put("failedStage", recovery != null && recovery.failedStage != null ? recovery.failedStage.name() : "");
                out.put("mainDisplayTouched", recovery != null && recovery.mainDisplayTouched);
                out.put("localDiagnostic", localDiag);
                out.put("privilegeMode", bestMode != null ? bestMode.name() : "NONE");
                out.put("missingPermissions", missing);
                out.put("blocker", snap.wirelessPairBlocker.name());
                out.put("nextStep", snap.wirelessPairLaunchGate != null ? snap.wirelessPairLaunchGate.reason : "");
                String baseNote = !revDetail.isEmpty()
                        ? ("未能唤醒后台副屏：" + revDetail)
                        : (recovery != null && !recovery.userActionHint.isEmpty()
                                ? recovery.userActionHint
                                : "当前尚未完成后台副屏唤醒，请在「后台副屏」卡片或向导中开启无线调试后重试一键连接唤醒或首次 6 位码配对。");
                out.put("note", baseNote + "\n\n" + localDiag);
                return out;
            }

            out.put("ok", false);
            out.put("error", "unsupported_action");
            out.put("note", "不支持的 action：" + action
                    + "（支持：inspect_capabilities / discover_engines / connect_host / switch_agent_host / revive_bg_display）。");
        } catch (Throwable t) {
            try {
                out.put("ok", false);
                out.put("error", t.getClass().getSimpleName());
                out.put("note", "执行手机端自控失败：" + (t.getMessage() != null ? t.getMessage() : "未知异常"));
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private static List<String> extractStringArrayArg(JSONObject args, String key) {
        List<String> list = new ArrayList<>();
        if (args == null || key == null) return list;
        JSONArray arr = args.optJSONArray(key);
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) list.add(s);
            }
        } else {
            String single = args.optString(key, "").trim();
            if (!single.isEmpty()) {
                for (String part : single.split("[,，、\\s]+")) {
                    String p = part.trim();
                    if (!p.isEmpty() && !list.contains(p)) list.add(p);
                }
            }
        }
        return list;
    }

    private static List<String> extractModuleTargets(JSONObject args) {
        List<String> list = new ArrayList<>();
        if (args == null) return list;
        JSONArray arr = args.optJSONArray("modules");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String s = arr.optString(i, "").trim();
                if (!s.isEmpty()) list.add(s);
            }
        }
        String single = args.optString("module", "").trim();
        if (!single.isEmpty()) {
            for (String part : single.split("[,，、\\s]+")) {
                String p = part.trim();
                if (!p.isEmpty() && !list.contains(p)) list.add(p);
            }
        }
        return list;
    }

    private static String joinChineseList(List<String> items) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < items.size(); i++) {
            if (i > 0) sb.append("、");
            sb.append(items.get(i));
        }
        return sb.toString();
    }

    private static boolean detectAndEmitCheckpointIfNeeded(
            Context app,
            String sessionId,
            String toolName,
            JSONObject args,
            String toolOut
    ) {
        if (toolOut == null || toolOut.isEmpty()) return false;
        if ("inspect_self_diagnostics".equals(toolName)
                || "inspect_ui_layout".equals(toolName)
                || "probe_model_capabilities".equals(toolName)
                || "manage_memory_vault".equals(toolName)
                || "manage_pocket_ledger".equals(toolName)
                || "update_config".equals(toolName)
                || "update_theme".equals(toolName)
                || "assemble_surface".equals(toolName)
                || "configure_workspace".equals(toolName)
                || "record_asset_route".equals(toolName)
                || "request_credential_card".equals(toolName)
                || "read_share_link".equals(toolName)
                || LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC.equals(toolName)) {
            return false;
        }

        String op = args != null ? args.optString("op", "") : "";
        boolean isHandoffOp = "bg_app_session".equals(toolName)
                && op.toLowerCase(java.util.Locale.ROOT).contains("handoff");
        String lowerOut = toolOut.toLowerCase(java.util.Locale.ROOT);
        boolean hasHandoffText = lowerOut.contains("handoff");

        String pkg = "";
        String reason = "";
        boolean triggered = false;

        if (toolOut.trim().startsWith("{")) {
            try {
                JSONObject res = new JSONObject(toolOut);
                String guardState = res.optString("guardState", "");
                boolean handedOff = res.optBoolean("handedOff", false);
                boolean loginOrCaptcha = res.optBoolean("loginOrCaptchaHint", false);
                boolean okFlag = res.optBoolean("ok", true);
                boolean stalled = res.optBoolean("stalled", false) || !okFlag || "captcha_or_login".equals(guardState);

                triggered = isHandoffOp
                        || handedOff
                        || "payment_blocked".equals(guardState)
                        || (loginOrCaptcha && (stalled || hasHandoffText))
                        || ("bg_app_session".equals(toolName) && hasHandoffText);

                if (triggered) {
                    pkg = firstNonEmptyStr(
                            res.optString("pkg", ""),
                            res.optString("package", ""),
                            res.optString("packageName", ""),
                            args != null ? args.optString("pkg", "") : "",
                            args != null ? args.optString("package", "") : "",
                            args != null ? args.optString("packageName", "") : "",
                            args != null ? args.optString("app", "") : ""
                    );
                    reason = firstNonEmptyStr(
                            res.optString("reason", ""),
                            res.optString("message", ""),
                            args != null ? args.optString("reason", "") : ""
                    );
                }
            } catch (Throwable ignored) {}
        } else if (isHandoffOp || ("bg_app_session".equals(toolName) && hasHandoffText)) {
            triggered = true;
            if (args != null) {
                pkg = firstNonEmptyStr(
                        args.optString("pkg", ""),
                        args.optString("package", ""),
                        args.optString("packageName", ""),
                        args.optString("app", "")
                );
                reason = args.optString("reason", "");
            }
            if (reason.isEmpty()) reason = toolOut;
        }

        if (!triggered) return false;
        if (reason.trim().isEmpty()) {
            reason = "遇到登录、验证或最终确认支付界面，请顺手处理后点下方按钮继续";
        }
        String resumePrompt = "我已在小窗处理完登录/验证，请继续刚才的后台任务";
        try {
            JSONObject cp = new JSONObject();
            cp.put("pkg", pkg);
            cp.put("reason", reason);
            cp.put("resumePrompt", resumePrompt);
            emitCheckpoint(app, sessionId, pkg, reason, resumePrompt, cp);
        } catch (Throwable ignored) {}
        return true;
    }

    private static String summarizeHumanErrorForFailover(Throwable err) {
        String h = AiRouterClient.humanizeApiError(err);
        if (h == null) return "连接受阻";
        String clean = h.replace("\r", " ").replace("\n", " ").trim();
        while (clean.endsWith("。") || clean.endsWith(".")) {
            clean = clean.substring(0, clean.length() - 1).trim();
        }
        return clean.isEmpty() ? "连接受阻" : clean;
    }

    static final class BgToolAuditSummary {
        final boolean ok;
        final String title;
        final String detail;
        final String rawJson;

        BgToolAuditSummary(boolean ok, String title, String detail, String rawJson) {
            this.ok = ok;
            this.title = title;
            this.detail = detail;
            this.rawJson = rawJson;
        }
    }

    private static final String DEFAULT_BG_NOT_ACTIVATED_HINT =
            "后台副屏尚未启动，请打开" + ProductTruthRegistry.PATH_BG_DISPLAY + "唤醒或配对";

    static BgToolAuditSummary summarizeBgToolAudit(String op, JSONObject bgRes) {
        String safeOp = (op != null && !op.trim().isEmpty()) ? op.trim() : "bg_snapshot";
        String rawJson = bgRes != null ? bgRes.toString() : "{\"ok\":false,\"error\":\"empty_result\"}";
        boolean ok = bgRes != null && bgRes.optBoolean("ok", false);
        if (ok) {
            return new BgToolAuditSummary(true, "后台小屏幕 [" + safeOp + "]", rawJson, rawJson);
        }
        String reason = extractBgFailureReason(bgRes);
        String shortTitle = reason.length() > 28 ? reason.substring(0, 27) + "…" : reason;
        return new BgToolAuditSummary(
                false,
                "后台小屏幕 [" + safeOp + "] · " + shortTitle,
                reason,
                rawJson);
    }

    private static String extractBgFailureReason(JSONObject bgRes) {
        if (bgRes == null) {
            if (PrivilegeExecutor.isShizukuGranted()) {
                String liveDiag = PrivilegeExecutor.getBgDisplayDiag();
                if (liveDiag != null && !liveDiag.trim().isEmpty()) {
                    return "后台副屏创建失败：" + liveDiag.trim();
                }
            }
            return DEFAULT_BG_NOT_ACTIVATED_HINT;
        }
        boolean vdNotReady = bgRes.has("virtualDisplayReady") && !bgRes.optBoolean("virtualDisplayReady", true);
        String err = bgRes.optString("error", "").trim();
        String hint = bgRes.optString("hint", "").trim();
        String msg = bgRes.optString("message", "").trim();
        String bgDiag = bgRes.optString("bgDiag", bgRes.optString("diag", "")).trim();
        boolean errIsMachineCode = !err.isEmpty() && err.matches("^[a-z0-9_\\-]+$");

        // 若 Shizuku/sm_shz_hub 已在线，说明已激活成功，只是 VirtualDisplay 创建失败——绝不误导用户重新输 6 位码！
        if (PrivilegeExecutor.isShizukuGranted()) {
            String realDiag = !bgDiag.isEmpty() ? bgDiag : PrivilegeExecutor.getBgDisplayDiag();
            if (realDiag != null && !realDiag.trim().isEmpty()
                    && !"shizuku_not_granted".equals(realDiag.trim())) {
                return "高权限服务已在线，但后台虚拟副屏创建失败：" + realDiag.trim();
            }
        }

        String chosen = "";
        if (!err.isEmpty() && !errIsMachineCode) {
            chosen = err;
        } else if (!hint.isEmpty()) {
            chosen = hint;
        } else if (!msg.isEmpty()) {
            chosen = msg;
        } else if (!bgDiag.isEmpty()) {
            chosen = bgDiag;
        } else if (!err.isEmpty()) {
            chosen = err;
        }

        if (vdNotReady) {
            if (chosen.isEmpty() || chosen.contains("uid=2000")) {
                return DEFAULT_BG_NOT_ACTIVATED_HINT;
            }
            if (!chosen.contains("激活") && !chosen.contains("唤醒")) {
                return chosen + "（" + DEFAULT_BG_NOT_ACTIVATED_HINT + "）";
            }
        }
        return chosen.isEmpty() ? DEFAULT_BG_NOT_ACTIVATED_HINT : chosen;
    }

    static boolean isRetriableByDesktopFailover(Throwable e) {
        if (e == null) return false;
        if (e instanceof AiRouterClient.UnsupportedModalityException) {
            return false;
        }
        StringBuilder rawSb = new StringBuilder();
        Throwable cur = e;
        boolean hasIoException = false;
        int depth = 0;
        while (cur != null && depth++ < 4) {
            if (cur instanceof java.io.IOException) {
                hasIoException = true;
            }
            if (cur.getMessage() != null) {
                rawSb.append(' ').append(cur.getMessage());
            }
            cur = cur.getCause();
        }
        String low = rawSb.toString().toLowerCase(java.util.Locale.ROOT);

        // 客户端参数错误、鉴权错误、模型不存在与思考协议缺字段绝不拿去乱切电脑接力
        if (low.contains("http 400") || low.contains("bad request")
                || low.contains("http 401") || low.contains("http 403") || low.contains("http 404")
                || low.contains("invalid_argument") || low.contains("reasoning_content")
                || low.contains("unauthenticated") || low.contains("permission_denied")
                || low.contains("not_found") || low.contains("invalid api key")
                || low.contains("incorrect api key") || low.contains("api_key_invalid")) {
            return false;
        }

        // 仅允许传输超时 / 断网 / 429 限流 / 5xx 服务端故障尝试切电脑接力
        if (low.contains("http 429") || low.contains("resource_exhausted")
                || low.contains("rate limit") || low.contains("quota")
                || low.contains("http 500") || low.contains("http 502")
                || low.contains("http 503") || low.contains("http 504")
                || low.contains("unavailable") || low.contains("overloaded")
                || low.contains("bad gateway") || low.contains("service unavailable")) {
            return true;
        }
        if (hasIoException
                || low.contains("timeout") || low.contains("timed out")
                || low.contains("failed to connect") || low.contains("unable to resolve host")
                || low.contains("network is unreachable") || low.contains("connection reset")
                || low.contains("broken pipe") || low.contains("socket")) {
            return true;
        }
        return false;
    }

    static boolean shouldAttemptDesktopFailoverNow(
            boolean cellularOnly,
            String ephemeralUsbUrl,
            String savedHubUrl,
            boolean hasRecentDesktopContact,
            boolean desktopConfirmedOffline
    ) {
        if (desktopConfirmedOffline) {
            return false;
        }
        if (cellularOnly) {
            String usb = ephemeralUsbUrl != null ? ephemeralUsbUrl.trim() : "";
            String saved = savedHubUrl != null ? savedHubUrl.trim() : "";
            boolean hasUsableUsb = !usb.isEmpty();
            boolean hasRoutableRemote = !saved.isEmpty() && !ExoRemoteClient.shouldFastSkipLanProbe(true, saved);
            return hasUsableUsb || hasRoutableRemote || hasRecentDesktopContact;
        }
        return true;
    }

    static boolean isDesktopReachableForFailover(Context ctx) {
        if (ctx == null) return false;
        boolean cellularOnly = ExoRemoteClient.isCellularOnlyWithoutLanOrHotspot(ctx);
        String usb = ConfigManager.getEphemeralUsbHubUrl();
        String saved = ConfigManager.getHubUrl(ctx);
        boolean recentDesktop = MobileCompanionServer.isRunning()
                && MobileCompanionServer.hasRecentDesktopContact(60_000L);
        boolean confirmedOffline = ExoRemoteClient.isLastKnownDesktopOffline();
        return shouldAttemptDesktopFailoverNow(cellularOnly, usb, saved, recentDesktop, confirmedOffline);
    }

    static String buildErrorNoticeWithOfflineGuide(
            String humanMsg, String exoFailNote, String offlineGuide) {
        StringBuilder sb = new StringBuilder();
        sb.append(humanMsg != null && !humanMsg.trim().isEmpty()
                ? humanMsg.trim() : "模型请求暂时失败，请稍后重试。");
        if (exoFailNote != null && !exoFailNote.isEmpty()) {
            sb.append(exoFailNote);
        }
        if (offlineGuide != null && !offlineGuide.trim().isEmpty()) {
            sb.append("\n\n本机离线操作指引（无需联网）：\n").append(offlineGuide.trim());
        }
        return sb.toString();
    }

    static String simplifyFailoverReason(String raw) {
        if (raw == null) return "电脑端当前未连上";
        String s = raw.replace("❌", "").replace("⚠", "").trim();
        int braceIdx = s.indexOf('{');
        if (braceIdx >= 0) {
            s = s.substring(0, braceIdx).trim();
        }
        s = s.replaceAll("\\s+", " ").trim();
        if (s.isEmpty()) return "电脑端当前未连上";

        String low = s.toLowerCase(java.util.Locale.ROOT);
        if (low.contains("failed to connect") || low.contains("econnrefused")
                || low.contains("connection refused") || low.contains("connectexception")
                || low.contains("127.0.0.1") || low.contains("localhost") || low.contains("::1")) {
            return "当前未连上电脑工作台（电脑可能未开机、不在同一网络或数据线已拔出）";
        }
        if (low.contains("timed out") || low.contains("timeout") || low.contains("sockettimeout")) {
            return "连接电脑超时，请确认电脑工作台处于开启状态";
        }
        if (low.contains("network is unreachable") || low.contains("enetunreach")
                || low.contains("ehostunreach") || low.contains("no route to host")
                || low.contains("unable to resolve host") || low.contains("unknownhost")) {
            return "当前网络无法访问电脑，请确认手机与电脑连在同一网络";
        }
        if (low.contains("connection reset") || low.contains("broken pipe")
                || low.contains("eofexception") || low.contains("socketexception")
                || low.contains("java.net.")) {
            return "与电脑的连接已中断，请稍后重试";
        }
        if (s.length() > 72) {
            return s.substring(0, 71) + "…";
        }
        return s;
    }

    private static String buildExoPromptWithAttachments(
            Context app, String text, String imageJpegB64, byte[] audioWavBytes) {
        return buildExoPromptWithAttachments(app, text, imageJpegB64, audioWavBytes, false);
    }

    private static String buildExoPromptWithAttachments(
            Context app, String text, String imageJpegB64, byte[] audioWavBytes, boolean skipLocalModelAsr) {
        String exoPrompt = text != null ? text : "";
        boolean hasImage = imageJpegB64 != null && !imageJpegB64.isEmpty();
        boolean hasAudio = audioWavBytes != null && audioWavBytes.length > 0;
        if (hasAudio) {
            if (!skipLocalModelAsr) {
                String voiceText = "";
                try {
                    voiceText = UniversalVoiceEngine.transcribeWavBytesBestEffort(app, audioWavBytes);
                } catch (Throwable ignored) {}
                if (voiceText != null && !voiceText.trim().isEmpty()) {
                    return voiceText.trim() + " [由手机本地语音转写提供]";
                }
            }
            long ts = System.currentTimeMillis();
            String wavB64 = android.util.Base64.encodeToString(
                    audioWavBytes, android.util.Base64.NO_WRAP);
            JSONObject art = ExoRemoteClient.uploadMobileArtifact(
                    app, wavB64, "audio/wav", "voice_" + ts + ".wav", "语音指令");
            return appendArtifactReference(
                    exoPrompt,
                    art,
                    "手机已上传语音 WAV 音频（本地未配转写模型），请电脑端先听取/转写该语音指令并直接执行与回复");
        }
        if (hasImage) {
            long ts = System.currentTimeMillis();
            JSONObject art = ExoRemoteClient.uploadMobileArtifact(
                    app, imageJpegB64, "image/jpeg", "chat_" + ts + ".jpg", exoPrompt);
            if (art != null && art.optBoolean("ok", false)) {
                return appendArtifactReference(
                        exoPrompt,
                        art,
                        "手机已上传聊天图片附件，请结合图片内容与文字指令一并处理");
            }
            String fallbackOcrText = "";
            try {
                LocalOcrEngine.OcrResult ocr = LocalOcrEngine.recognizeJpegBase64Sync(
                        app, imageJpegB64, 0, 0, LocalOcrEngine.COLD_START_TIMEOUT_MS);
                if (ocr != null && ocr.hasReadableText()) {
                    fallbackOcrText = ocr.compactText;
                }
            } catch (Throwable ignored) {}
            return buildImageUploadFallbackPrompt(exoPrompt, art, fallbackOcrText);
        }
        return exoPrompt;
    }

    static String buildImageUploadFallbackPrompt(String basePrompt, JSONObject failedArt, String localOcrText) {
        String base = basePrompt != null ? basePrompt.trim() : "";
        String err = failedArt != null ? failedArt.optString("error", "").trim() : "";
        StringBuilder sb = new StringBuilder();
        if (!base.isEmpty()) sb.append(base);
        if (sb.length() > 0) sb.append("\n\n");
        if (localOcrText != null && !localOcrText.trim().isEmpty()) {
            sb.append("[图片未能直接上传到电脑");
            if (!err.isEmpty()) sb.append("（").append(err).append("）");
            sb.append("，以下为手机本机离线识别提取的图片文字内容，请结合回答：\n")
                    .append(localOcrText.trim())
                    .append("\n]");
        } else {
            sb.append("[提示：用户本轮附带了一张图片，但通过当前 HTTP 通道上传原图失败");
            if (!err.isEmpty()) sb.append("（").append(err).append("）");
            sb.append("，且图片未检出清晰文字，请勿假装已看到图片内容，可提示用户切回具体电脑会话或重试传图。]");
        }
        return sb.toString();
    }

    static String sha256HexBytes(byte[] data) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] digest = md.digest(data != null ? data : new byte[0]);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(String.format(Locale.ROOT, "%02x", b & 0xff));
            }
            return sb.toString();
        } catch (Throwable ignored) {
            return "";
        }
    }

    static JSONObject buildPinnedMaterialChunkBody(
            String requestId,
            String uploadId,
            String hostId,
            String sessionId,
            String workspaceDir,
            String filename,
            String mimeType,
            String sha256,
            int totalSize,
            int offset,
            byte[] chunkBytes
    ) throws Exception {
        return new JSONObject()
                .put("action", "chunk")
                .put("slot", 0)
                .put("name", filename)
                .put("mimeType", mimeType)
                .put("sha256", sha256)
                .put("size", totalSize)
                .put("requestId", requestId)
                .put("uploadId", uploadId)
                .put("hostId", hostId)
                .put("sessionId", sessionId)
                .put("workspaceDir", workspaceDir != null ? workspaceDir.trim() : "")
                .put("offset", offset)
                .put("dataB64", Base64.getEncoder().encodeToString(chunkBytes));
    }

    static JSONObject buildPinnedChatWithAttachmentsBody(
            String targetHostId,
            String sessionId,
            String workspaceDir,
            String text,
            String requestId,
            String uploadId,
            String filename,
            String mimeType,
            String sha256,
            int totalSize
    ) throws Exception {
        JSONObject attMeta = new JSONObject()
                .put("slot", 0)
                .put("name", filename)
                .put("mimeType", mimeType)
                .put("sha256", sha256)
                .put("size", totalSize);
        return new JSONObject()
                .put("targetHostId", targetHostId)
                .put("sessionId", sessionId.trim())
                .put("mode", "existing")
                .put("workspaceDir", workspaceDir != null ? workspaceDir.trim() : "")
                .put("requestId", requestId)
                .put("idempotencyKey", requestId)
                .put("autoActivateIdle", true)
                .put("action", "send")
                .put("text", text != null ? text : "")
                .put("uploadId", uploadId)
                .put("attachments", new JSONArray().put(attMeta));
    }

    private static ExoRemoteClient.EngineChatResult sendPinnedImageChatOverHttp(
            Context app,
            ExoHostProfileStore.HostProfile hostProfile,
            String targetHostId,
            String sessionId,
            String workspaceDir,
            String text,
            String imageJpegB64,
            String requestId
    ) {
        try {
            String rawB64 = ExoMobileFilesClient.stripDataUriPrefix(imageJpegB64);
            if (rawB64.isEmpty()) return null;
            byte[] imgBytes = Base64.getDecoder().decode(rawB64);
            if (imgBytes.length == 0 || imgBytes.length > ConversationMaterials.BINARY) return null;
            String sha256 = sha256HexBytes(imgBytes);
            if (sha256.isEmpty()) return null;
            String uploadId = UUID.randomUUID().toString();
            String filename = "chat_" + System.currentTimeMillis() + ".jpg";
            final int chunkSize = ConversationMaterials.CHUNK;
            int offset = 0;
            while (offset < imgBytes.length) {
                int len = Math.min(chunkSize, imgBytes.length - offset);
                byte[] slice = new byte[len];
                System.arraycopy(imgBytes, offset, slice, 0, len);
                JSONObject chunkBody = buildPinnedMaterialChunkBody(
                        requestId, uploadId, targetHostId, sessionId, workspaceDir,
                        filename, "image/jpeg", sha256, imgBytes.length, offset, slice);
                ExoRemoteClient.EngineJsonResponse chunkResp = ExoRemoteClient.requestEngineJson(
                        app, hostProfile, "POST", ConversationMaterials.PATH, chunkBody);
                if (!chunkResp.ok || chunkResp.data == null || !chunkResp.data.optBoolean("ok", false)) {
                    return null;
                }
                offset += len;
            }
            JSONObject chatBody = buildPinnedChatWithAttachmentsBody(
                    targetHostId, sessionId, workspaceDir, text, requestId, uploadId,
                    filename, "image/jpeg", sha256, imgBytes.length);
            ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJson(
                    app, hostProfile, "POST", "/api/exoskeleton/mobile/chat", chatBody);
            if (!r.ok) {
                return new ExoRemoteClient.EngineChatResult(false, r.status, "", "", "", false, "",
                        r.channelUsed, r.encrypted, Collections.emptyList(), Collections.emptyList(),
                        r.outcomeUnknown, r.error);
            }
            JSONObject d = r.data != null ? r.data : new JSONObject();
            MobileDeliveryReceipt receipt = new MobileDeliveryReceipt(d, targetHostId, sessionId.trim());
            boolean ok = d.optBoolean("ok", false) && receipt.validationError.isEmpty();
            String respHostId = d.optString("hostId", targetHostId);
            String respHostName = firstNonEmptyStr(
                    d.optString("hostName", ""),
                    ExoHostProfileStore.resolveDefaultAgentLabel(respHostId));
            String reply = receipt.displayText(d.optString("reply", d.optString("message", "")));
            String taskId = d.optString("taskId", d.optString("requestId", ""));
            String err = ok ? "" : firstNonEmptyStr(receipt.validationError, d.optString("error", "chat_rejected"));
            return new ExoRemoteClient.EngineChatResult(ok, r.status, respHostId, respHostName, reply,
                    receipt.queued, receipt.deliveryId.isEmpty() ? taskId : receipt.deliveryId,
                    r.channelUsed, r.encrypted, Collections.emptyList(), Collections.emptyList(),
                    false, err, receipt);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static String appendArtifactReference(String basePrompt, JSONObject art, String instruction) {
        StringBuilder sb = new StringBuilder();
        if (basePrompt != null && !basePrompt.trim().isEmpty()) {
            sb.append(basePrompt.trim());
        }
        if (instruction != null && !instruction.trim().isEmpty()) {
            if (sb.length() > 0) sb.append("\n\n");
            sb.append("[").append(instruction.trim()).append("]");
        }
        if (art != null && art.optBoolean("ok", false)) {
            String artifactPath = firstNonEmptyStr(
                    art.optString("artifactPath", ""),
                    art.optString("path", ""),
                    art.optString("entryFile", ""),
                    art.optString("imageFile", ""),
                    art.optString("audioFile", ""));
            String previewUrl = firstNonEmptyStr(
                    art.optString("previewUrl", ""),
                    art.optString("url", ""));
            String artifactId = firstNonEmptyStr(
                    art.optString("id", ""),
                    art.optString("assetId", ""));
            if (!artifactPath.isEmpty()) sb.append("\nartifactPath: ").append(artifactPath);
            if (!previewUrl.isEmpty()) sb.append("\npreviewUrl: ").append(previewUrl);
            if (!artifactId.isEmpty()) sb.append("\nartifactId: ").append(artifactId);
        } else if (art != null) {
            String err = art.optString("error", "").trim();
            if (!err.isEmpty()) {
                sb.append("\n[媒体上传异常: ").append(err).append("]");
            }
        }
        return sb.toString();
    }

    static String formatExoModelTag(String tierUsed, boolean forceEscalateMainBrain) {
        String t = tierUsed != null ? tierUsed.trim().toLowerCase(java.util.Locale.ROOT) : "";
        if (forceEscalateMainBrain || "l3_main".equals(t) || "l3".equals(t) || "main".equals(t)) {
            return "电脑端 · 深度思考";
        }
        if ("errand_no_qa".equals(t) || "l2_hydrogen".equals(t) || "l2".equals(t) || "errand".equals(t)) {
            return "电脑端 · 快查";
        }
        if ("l1_web".equals(t) || "l1".equals(t) || "web".equals(t)) {
            return "电脑端 · 快速草稿";
        }
        return "电脑端 · 自动选择";
    }

    static String formatExoModelTag(
            String tierUsed, boolean forceEscalateMainBrain, String model, String sessionScope) {
        String cleanModel = model != null ? model.trim() : "";
        String cleanScope = sessionScope != null ? sessionScope.trim() : "";
        if ("life".equalsIgnoreCase(cleanScope)) {
            return !cleanModel.isEmpty() ? ("电脑端 AI · " + cleanModel) : "电脑端 AI";
        }
        if (!cleanModel.isEmpty()) {
            return "电脑端 · " + cleanModel;
        }
        return formatExoModelTag(tierUsed, forceEscalateMainBrain);
    }

    private static String resolveSessionTitleForDesktop(Context app, String sessionId, String fallbackText) {
        if (app != null && sessionId != null && !sessionId.trim().isEmpty()) {
            HarnessSessionStore.SessionMeta meta = HarnessSessionStore.getSessionMeta(app, sessionId);
            if (meta != null && meta.title != null && !meta.title.trim().isEmpty()
                    && !HarnessSessionStore.isPlaceholderTitle(meta.title)) {
                return meta.title.trim();
            }
        }
        if (fallbackText != null && !fallbackText.trim().isEmpty()) {
            String derived = HarnessSessionStore.deriveAutoTitle(fallbackText);
            if (!derived.isEmpty()) return derived;
            String trimmed = fallbackText.trim().replaceAll("\\s+", " ");
            return trimmed.length() > 24 ? (trimmed.substring(0, 24) + "…") : trimmed;
        }
        return HarnessSessionStore.DEFAULT_SESSION_TITLE;
    }

    public static void onDesktopProgress(
            Context ctx,
            String requestId,
            String mobileSessionId,
            String stepText,
            boolean backgroundAppActive,
            String appName
    ) {
        onDesktopProgress(
                ctx, requestId, mobileSessionId, stepText, backgroundAppActive, appName,
                "", "", "", "", "");
    }

    public static void onDesktopProgress(
            Context ctx,
            String requestId,
            String mobileSessionId,
            String stepText,
            boolean backgroundAppActive,
            String appName,
            String approvalId,
            String approvalSummary,
            String humanReason,
            String riskLevel,
            String stepReached
    ) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        String cleanReqId = requestId != null ? requestId.trim() : "";
        String cleanStep = stepText != null ? stepText.trim() : "";
        String cleanApp = appName != null ? appName.trim() : "";
        String cleanApprovalId = approvalId != null ? approvalId.trim() : "";
        String cleanSummary = approvalSummary != null ? approvalSummary.trim() : "";
        String cleanReason = humanReason != null ? humanReason.trim() : "";
        String cleanRisk = riskLevel != null ? riskLevel.trim() : "";
        String cleanStepReached = stepReached != null ? stepReached.trim() : "";

        PendingDesktopTurn pending = !cleanReqId.isEmpty() ? PENDING_DESKTOP_TURNS.get(cleanReqId) : null;
        String targetSid = (pending != null && pending.sessionId != null && !pending.sessionId.trim().isEmpty())
                ? pending.sessionId.trim()
                : (mobileSessionId != null ? mobileSessionId.trim() : "");
        String activeSid = HarnessSessionStore.getActiveSessionId(app);
        UiSink sink = activeSink;

        if (!cleanApprovalId.isEmpty()) {
            String effectiveSummary = firstNonEmptyStr(cleanSummary, cleanReason, cleanStep, "电脑端请求执行敏感操作");
            String effectiveReason = firstNonEmptyStr(cleanReason, cleanSummary, cleanStep, "需机主本人当面确认后继续执行");
            String effectiveStep = firstNonEmptyStr(cleanStepReached, cleanStep);
            String originalPrompt = resolveOriginalPromptFallback(app, !targetSid.isEmpty() ? targetSid : activeSid, pending);
            RealtimeApprovalRequest req = new RealtimeApprovalRequest(
                    cleanApprovalId, effectiveSummary, effectiveReason, cleanRisk,
                    effectiveStep, cleanReqId, targetSid, originalPrompt);
            boolean isNew = ACTIVE_APPROVAL_REQUESTS.put(cleanApprovalId, req) == null;

            String sidForStatus = !targetSid.isEmpty() ? targetSid : activeSid;
            if (!sidForStatus.isEmpty()) {
                HarnessSessionStore.updateStatus(app, sidForStatus, HarnessSessionStore.STATUS_WAITING_HUMAN, null);
            }
            OverlayHudManager.updateStatus(app, "电脑端请求安全审批", effectiveSummary);
            OverlayHudManager.renderExoApproval(app, req.toJson());
            if (isNew) {
                String riskPrefix = !cleanRisk.isEmpty() ? ("[" + cleanRisk + "] ") : "";
                postUrgentDesktopNotification(
                        app,
                        cleanApprovalId,
                        "电脑端请求安全审批",
                        riskPrefix + effectiveSummary);
                if (sink != null) {
                    sink.onRealtimeApprovalRequest(req);
                }
            }
            return;
        }

        if (cleanStep.isEmpty() && !backgroundAppActive) return;

        if (backgroundAppActive) {
            String hudDetail = !cleanStep.isEmpty()
                    ? cleanStep
                    : (!cleanApp.isEmpty() ? ("正在后台副屏操作 " + cleanApp) : "不影响当前屏幕");
            OverlayHudManager.updateStatus(app, "电脑正在后台副屏帮你查信息（不影响当前屏幕）", hudDetail);
            ExoNotificationSync.showTaskProgress(app, "desktop_" + cleanReqId,
                    "电脑正在后台副屏查信息", hudDetail, 0, 0, true);
        } else {
            OverlayHudManager.updateStatus(app, "电脑端执行中", cleanStep);
            ExoNotificationSync.showTaskProgress(app, "desktop_" + cleanReqId,
                    "电脑端任务执行中", cleanStep, 0, 0, true);
        }

        if (sink != null && (targetSid.isEmpty() || targetSid.equals(activeSid))) {
            sink.onDesktopProgressUpdate(cleanReqId, cleanStep, backgroundAppActive, cleanApp);
        }
    }

    public static void onDesktopAsyncReply(
            Context ctx,
            String requestId,
            String mobileSessionId,
            boolean ok,
            String reply,
            String model,
            String tier,
            String sessionScope,
            String error
    ) {
        onDesktopAsyncReply(
                ctx, requestId, mobileSessionId, ok, reply, model, tier, sessionScope, error,
                "", "", "", "", "");
    }

    public static void onDesktopAsyncReply(
            Context ctx,
            String requestId,
            String mobileSessionId,
            boolean ok,
            String reply,
            String model,
            String tier,
            String sessionScope,
            String error,
            String failureKind,
            String stepReached,
            String humanReason,
            String handoffPackage,
            String approvalId
    ) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext();
        String cleanReqId = requestId != null ? requestId.trim() : "";
        if (cleanReqId.isEmpty()) {
            cleanReqId = "anon_" + UUID.randomUUID().toString();
        }
        if (!tryClaimDesktopRequestDelivery(cleanReqId)) {
            return;
        }

        PendingDesktopTurn pending = PENDING_DESKTOP_TURNS.remove(cleanReqId);
        String cleanMobileSid = mobileSessionId != null ? mobileSessionId.trim() : "";
        String targetSid;
        if (pending != null && pending.sessionId != null && !pending.sessionId.trim().isEmpty()) {
            targetSid = pending.sessionId.trim();
        } else if (!cleanMobileSid.isEmpty()) {
            targetSid = cleanMobileSid;
        } else {
            targetSid = HarnessSessionStore.ensureActiveSession(app).id;
        }

        String modelTag = formatExoModelTag(
                tier,
                pending != null && pending.escalateToMainBrain,
                model,
                sessionScope);
        String rawReply = reply != null ? reply.trim() : "";
        String cleanErr = error != null ? error.trim() : "";
        String cleanFailureKind = failureKind != null ? failureKind.trim() : "";
        String cleanStepReached = stepReached != null ? stepReached.trim() : "";
        String cleanHumanReason = humanReason != null ? humanReason.trim() : "";
        String cleanHandoffPkg = handoffPackage != null ? handoffPackage.trim() : "";
        String cleanApprovalId = approvalId != null ? approvalId.trim() : "";

        boolean isStructuredFailure = !ok || !cleanFailureKind.isEmpty() || !cleanApprovalId.isEmpty();
        String activeSid = HarnessSessionStore.getActiveSessionId(app);
        UiSink sink = activeSink;

        if (isStructuredFailure) {
            String resolvedReason = firstNonEmptyStr(
                    cleanHumanReason,
                    cleanErr,
                    rawReply,
                    "电脑端本次未能完整执行");
            String resolvedKind = normalizeFailureKind(cleanFailureKind, cleanApprovalId, cleanHandoffPkg);
            String resolvedHandoffPkg = ExoRemoteClient.resolveHandoffPackageString(app, cleanHandoffPkg);
            String originalPrompt = resolveOriginalPromptFallback(app, targetSid, pending);
            HarnessSessionStore.FailureMeta meta = new HarnessSessionStore.FailureMeta(
                    resolvedKind,
                    cleanStepReached,
                    resolvedReason,
                    originalPrompt,
                    resolvedHandoffPkg,
                    cleanApprovalId,
                    cleanReqId
            );
            HarnessSessionStore.appendFailureCardEvent(app, targetSid, meta);
            boolean waitingHuman = isWaitingHumanFailureKind(resolvedKind, cleanApprovalId);
            HarnessSessionStore.updateStatus(
                    app,
                    targetSid,
                    waitingHuman ? HarnessSessionStore.STATUS_WAITING_HUMAN : HarnessSessionStore.STATUS_IDLE,
                    null);

            if (sink != null && targetSid.equals(activeSid)) {
                sink.onStructuredFailureCard(meta);
                sink.onBusyStateChanged(false);
            }

            String hudBadge = FAILURE_APPROVAL_REQUIRED.equals(resolvedKind)
                    ? "电脑端请求安全审批"
                    : (FAILURE_HANDOFF_REQUIRED.equals(resolvedKind) ? "需你切前台登录或验证" : modelTag);
            String hudDetail = resolvedReason.length() > 100 ? resolvedReason.substring(0, 100) + "…" : resolvedReason;
            OverlayHudManager.updateStatus(app, hudBadge, hudDetail);

            if (waitingHuman) {
                if (!MainActivity.isChatForegroundVisible() || !cleanApprovalId.isEmpty()) {
                    String notifKey = !cleanApprovalId.isEmpty() ? cleanApprovalId : cleanReqId;
                    String notifTitle = FAILURE_APPROVAL_REQUIRED.equals(resolvedKind)
                            ? "电脑端请求安全审批"
                            : "需要你接手登录或验证";
                    postUrgentDesktopNotification(app, notifKey, notifTitle, resolvedReason);
                }
            } else if (!MainActivity.isChatForegroundVisible()) {
                postDesktopReplyNotification(app, cleanReqId, "电脑端本次未走完", resolvedReason);
            }

            DesktopReplyListener listener = DESKTOP_REPLY_LISTENERS.remove(cleanReqId);
            if (listener != null) {
                try {
                    listener.onDesktopReply(cleanReqId, targetSid, false, resolvedReason, modelTag);
                } catch (Throwable ignored) {}
            }
            return;
        }

        // 任务正常完成后，清理该 requestId 关联的残留审批告警与进度通知
        ExoNotificationSync.cancelTaskProgress(app, "desktop_" + cleanReqId);
        ExoNotificationSync.cancelTaskProgress(app, "engine_chat");
        for (RealtimeApprovalRequest ar : new ArrayList<>(ACTIVE_APPROVAL_REQUESTS.values())) {
            if (ar != null && !cleanReqId.isEmpty() && cleanReqId.equals(ar.requestId)) {
                dismissApprovalAlert(app, ar.approvalId, true);
            }
        }

        String finalReply;
        String body = !rawReply.isEmpty() ? rawReply : "已完成";
        if (pending != null && pending.fromFailover) {
            String reasonPart = (pending.failoverReason != null && !pending.failoverReason.isEmpty())
                    ? ("（" + pending.failoverReason + "）") : "";
            finalReply = "手机直连模型暂时受阻" + reasonPart + "，已由电脑端接力完成：\n\n" + body;
        } else {
            finalReply = body;
        }
        if (pending != null && pending.appendAudioNoteIfNeeded) {
            finalReply = finalReply
                    + "\n\n（本次录音未能先转为文字，如需语音操控电脑，建议点输入框用手机键盘自带的语音键直接转文字）";
        }

        persistDesktopTurnToLlmHistory(app, targetSid, pending, finalReply);

        HarnessSessionStore.appendTimelineEvent(
                app,
                targetSid,
                HarnessSessionStore.TYPE_ASSISTANT,
                "ShellMind · " + modelTag,
                finalReply,
                true,
                null);
        HarnessSessionStore.updateStatus(app, targetSid, HarnessSessionStore.STATUS_IDLE, null);

        if (sink != null && targetSid.equals(activeSid)) {
            sink.onAssistantMessage(finalReply, modelTag);
            sink.onBusyStateChanged(false);
        }

        String hudBadge = modelTag;
        String hudDetail = finalReply.length() > 100 ? finalReply.substring(0, 100) + "…" : finalReply;
        OverlayHudManager.updateStatus(app, hudBadge, hudDetail);

        if (!MainActivity.isChatForegroundVisible()) {
            String plainNotif = finalReply.replaceAll("[#*`\\n]+", " ").trim();
            postDesktopReplyNotification(app, cleanReqId, "电脑端已完成任务", plainNotif);
        }

        if (pending != null && pending.fromVoiceWake) {
            maybeSpeakAndScheduleContinuousTurn(app, finalReply, true, false);
        }

        DesktopReplyListener listener = DESKTOP_REPLY_LISTENERS.remove(cleanReqId);
        if (listener != null) {
            try {
                listener.onDesktopReply(cleanReqId, targetSid, true, finalReply, modelTag);
            } catch (Throwable ignored) {}
        }
    }

    private static String resolveOriginalPromptFallback(Context app, String targetSid, PendingDesktopTurn pending) {
        if (pending != null && pending.userPrompt != null && !pending.userPrompt.trim().isEmpty()) {
            return pending.userPrompt.trim();
        }
        String histUser = extractLastRoleTextFromHistory("user");
        if (!histUser.isEmpty()) return histUser;
        if (app != null && targetSid != null && !targetSid.isEmpty()) {
            List<HarnessSessionStore.TimelineEvent> events = HarnessSessionStore.loadTimelineEvents(app, targetSid);
            for (int i = events.size() - 1; i >= 0; i--) {
                HarnessSessionStore.TimelineEvent ev = events.get(i);
                if (ev != null && HarnessSessionStore.TYPE_USER.equals(ev.type)
                        && ev.body != null && !ev.body.trim().isEmpty()) {
                    return ev.body.trim();
                }
            }
        }
        return "";
    }

    private static int urgentNotificationIdFor(String key) {
        int code = (key != null ? Math.abs(key.hashCode()) : 1) & 0x0fffffff;
        return 42000 + (code % 10000);
    }

    private static void cancelUrgentApprovalNotification(Context app, String approvalId) {
        if (app == null || approvalId == null || approvalId.trim().isEmpty()) return;
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager)
                    app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(urgentNotificationIdFor(approvalId.trim()));
            }
        } catch (Throwable ignored) {}
    }

    public static void onIncomingDesktopPairRequest(
            Context ctx, MobileCompanionServer.IncomingPairRequest req) {
        if (req == null) return;
        UiSink sink = activeSink;
        boolean foregroundHandled = false;
        if (sink != null && MainActivity.isActivityVisible()) {
            try {
                sink.onIncomingDesktopPairRequest(req);
                foregroundHandled = true;
            } catch (Throwable ignored) {}
        } else if (sink != null) {
            try {
                sink.onIncomingDesktopPairRequest(req);
            } catch (Throwable ignored) {}
        }
        if (ctx != null && !foregroundHandled) {
            postUrgentPairRequestNotification(ctx.getApplicationContext(), req);
        }
    }

    public static void cancelIncomingPairRequestNotification(Context ctx, String requestId) {
        if (ctx == null || requestId == null || requestId.trim().isEmpty()) return;
        try {
            android.app.NotificationManager nm = (android.app.NotificationManager)
                    ctx.getApplicationContext().getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(urgentNotificationIdFor("pair:" + requestId.trim()));
            }
        } catch (Throwable ignored) {}
    }

    private static void postUrgentPairRequestNotification(
            Context app, MobileCompanionServer.IncomingPairRequest req) {
        if (app == null || req == null) return;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                if (app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    return;
                }
            }
            android.app.NotificationManager nm = (android.app.NotificationManager)
                    app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            final String channelId = "shellmind_exo_urgent";
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        channelId,
                        "电脑端安全审批与连接确认提醒",
                        android.app.NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("电脑端发起配对连接或触发高危审批时立即弹出高优提醒");
                nm.createNotificationChannel(ch);
            }

            android.content.Intent intent = new android.content.Intent(app, MainActivity.class);
            intent.setAction("io.github.shellmind.ACTION_OPEN_TAB");
            intent.putExtra("tab", "exo");
            intent.putExtra("pairRequestId", req.requestId);
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = android.app.PendingIntent.FLAG_UPDATE_CURRENT
                    | (android.os.Build.VERSION.SDK_INT >= 23 ? android.app.PendingIntent.FLAG_IMMUTABLE : 0);
            int reqCode = Math.abs(("pair:" + req.requestId).hashCode()) & 0x0fffffff;
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(app, reqCode, intent, piFlags);

            String desk = (req.desktopName != null && !req.desktopName.trim().isEmpty())
                    ? req.desktopName.trim() : "电脑工作台";
            String body = "电脑「" + desk + "」请求连接（核对码 " + req.verifyCode + "），点此允许或拒绝";

            android.app.Notification.Builder builder =
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
                            ? new android.app.Notification.Builder(app, channelId)
                            : new android.app.Notification.Builder(app);
            builder.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle("电脑连接确认")
                    .setContentText(body)
                    .setStyle(new android.app.Notification.BigTextStyle().bigText(body))
                    .setPriority(android.app.Notification.PRIORITY_HIGH)
                    .setDefaults(android.app.Notification.DEFAULT_ALL)
                    .setContentIntent(pi)
                    .setAutoCancel(true);

            nm.notify(urgentNotificationIdFor("pair:" + req.requestId), builder.build());
        } catch (Throwable ignored) {}
    }

    private static void postUrgentDesktopNotification(Context app, String key, String title, String detail) {
        postUrgentDesktopNotificationDetailed(app, key, title, detail);
    }

    static NotificationPostResult postUrgentDesktopNotificationDetailed(
            Context app, String key, String title, String detail) {
        if (app == null) return new NotificationPostResult(false, "missing_context");
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                if (app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    return new NotificationPostResult(false, "notification_permission_denied");
                }
            }
            android.app.NotificationManager nm = (android.app.NotificationManager)
                    app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return new NotificationPostResult(false, "notification_service_unavailable");
            if (android.os.Build.VERSION.SDK_INT >= 24 && !nm.areNotificationsEnabled()) {
                return new NotificationPostResult(false, "notifications_disabled_by_system");
            }

            final String channelId = "shellmind_exo_urgent";
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        channelId,
                        "电脑端安全审批与接手提醒",
                        android.app.NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("电脑端触发高危审批或需要人工登录/验证时立即弹出高优提醒");
                nm.createNotificationChannel(ch);
            }

            android.content.Intent intent = new android.content.Intent(app, MainActivity.class);
            intent.setAction("io.github.shellmind.ACTION_OPEN_TAB");
            intent.putExtra("tab", "chat");
            if (key != null && !key.trim().isEmpty()) {
                intent.putExtra("approvalId", key.trim());
            }
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = android.app.PendingIntent.FLAG_UPDATE_CURRENT
                    | (android.os.Build.VERSION.SDK_INT >= 23 ? android.app.PendingIntent.FLAG_IMMUTABLE : 0);
            int reqCode = (key != null ? Math.abs(key.hashCode()) : 1) & 0x0fffffff;
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(app, reqCode, intent, piFlags);

            String body = detail != null ? detail.trim() : "";
            if (body.length() > 160) body = body.substring(0, 160) + "…";
            if (body.isEmpty()) body = "请打开 ShellMind 一键确认或接手处理";

            android.app.Notification.Builder builder =
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
                            ? new android.app.Notification.Builder(app, channelId)
                            : new android.app.Notification.Builder(app);
            builder.setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle(title != null && !title.isEmpty() ? title : "电脑端请求确认")
                    .setContentText(body)
                    .setStyle(new android.app.Notification.BigTextStyle().bigText(body))
                    .setPriority(android.app.Notification.PRIORITY_HIGH)
                    .setDefaults(android.app.Notification.DEFAULT_ALL)
                    .setContentIntent(pi)
                    .setAutoCancel(true);

            nm.notify(urgentNotificationIdFor(key), builder.build());
            return new NotificationPostResult(true, "");
        } catch (Throwable t) {
            return new NotificationPostResult(false, "notification_post_error:" + t.getClass().getSimpleName());
        }
    }

    private static void postDesktopReplyNotification(Context app, String requestId, String title, String detail) {
        if (app == null) return;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 33) {
                if (app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        != android.content.pm.PackageManager.PERMISSION_GRANTED) {
                    return;
                }
            }
            android.app.NotificationManager nm = (android.app.NotificationManager)
                    app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;

            final String channelId = "shellmind_exo_replies";
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O) {
                android.app.NotificationChannel ch = new android.app.NotificationChannel(
                        channelId,
                        "电脑端协同结果提醒",
                        android.app.NotificationManager.IMPORTANCE_DEFAULT);
                ch.setDescription("电脑端在后台完成对话、进度或需接手确认时发出提醒");
                nm.createNotificationChannel(ch);
            }

            android.content.Intent intent = new android.content.Intent(app, MainActivity.class);
            intent.setAction("io.github.shellmind.ACTION_OPEN_TAB");
            intent.putExtra("tab", "chat");
            intent.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK
                    | android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | android.content.Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int piFlags = android.app.PendingIntent.FLAG_UPDATE_CURRENT
                    | (android.os.Build.VERSION.SDK_INT >= 23 ? android.app.PendingIntent.FLAG_IMMUTABLE : 0);
            int reqCode = (requestId != null ? Math.abs(requestId.hashCode()) : 1) & 0x0fffffff;
            android.app.PendingIntent pi = android.app.PendingIntent.getActivity(app, reqCode, intent, piFlags);

            String body = detail != null ? detail.trim() : "";
            if (body.length() > 140) body = body.substring(0, 140) + "…";
            if (body.isEmpty()) body = "点击返回 ShellMind 查看详情";

            android.app.Notification.Builder builder =
                    android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.O
                            ? new android.app.Notification.Builder(app, channelId)
                            : new android.app.Notification.Builder(app);
            builder.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title != null && !title.isEmpty() ? title : "ShellMind")
                    .setContentText(body)
                    .setStyle(new android.app.Notification.BigTextStyle().bigText(body))
                    .setContentIntent(pi)
                    .setAutoCancel(true);

            nm.notify(32000 + (reqCode % 10000), builder.build());
        } catch (Throwable ignored) {}
    }

    private static synchronized void persistDesktopTurnToLlmHistory(
            Context app,
            String targetSid,
            PendingDesktopTurn pending,
            String finalReply
    ) {
        if (app == null || targetSid == null || targetSid.trim().isEmpty()) return;
        boolean targetIsLoaded = sessionLoadedFromDisk && targetSid.equals(loadedSessionId);
        JSONArray hist = targetIsLoaded
                ? SESSION_HISTORY
                : HarnessSessionStore.loadLlmHistory(app, targetSid);
        if (hist == null) hist = new JSONArray();
        try {
            if (pending != null && pending.fromFailover && pending.userPrompt != null) {
                int len = hist.length();
                JSONObject last = len > 0 ? hist.optJSONObject(len - 1) : null;
                if (last != null && "user".equals(last.optString("role"))) {
                    String cleanPrompt = pending.userPrompt.trim();
                    if (!cleanPrompt.isEmpty()) {
                        hist.put(len - 1, new JSONObject()
                                .put("role", "user")
                                .put("parts", new JSONArray().put(new JSONObject().put("text", cleanPrompt))));
                    }
                } else if (!pending.userPrompt.trim().isEmpty()) {
                    hist.put(new JSONObject()
                            .put("role", "user")
                            .put("parts", new JSONArray().put(new JSONObject().put("text", pending.userPrompt.trim()))));
                }
                if (finalReply != null && !finalReply.trim().isEmpty()) {
                    hist.put(new JSONObject()
                            .put("role", "model")
                            .put("parts", new JSONArray().put(new JSONObject().put("text", finalReply.trim()))));
                }
            } else {
                if (pending != null && pending.userPrompt != null && !pending.userPrompt.trim().isEmpty()) {
                    hist.put(new JSONObject()
                            .put("role", "user")
                            .put("parts", new JSONArray().put(new JSONObject().put("text", pending.userPrompt.trim()))));
                }
                if (finalReply != null && !finalReply.trim().isEmpty()) {
                    hist.put(new JSONObject()
                            .put("role", "model")
                            .put("parts", new JSONArray().put(new JSONObject().put("text", finalReply.trim()))));
                }
            }
            HarnessSessionStore.saveLlmHistory(app, targetSid, targetIsLoaded ? snapshotHistory() : hist);
        } catch (Throwable ignored) {}
    }

    private static String firstNonEmptyStr(String... candidates) {
        if (candidates == null) return "";
        for (String c : candidates) {
            if (c != null && !c.trim().isEmpty()) return c.trim();
        }
        return "";
    }

    private static String verifySameSignature(Context ctx, String apkPath) {
        try {
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            int flags = android.os.Build.VERSION.SDK_INT >= 28
                    ? android.content.pm.PackageManager.GET_SIGNING_CERTIFICATES
                    : android.content.pm.PackageManager.GET_SIGNATURES;
            android.content.pm.PackageInfo curPi = pm.getPackageInfo(ctx.getPackageName(), flags);
            android.content.pm.PackageInfo newPi = pm.getPackageArchiveInfo(apkPath, flags);
            if (newPi == null) {
                return "无法解析 APK 包体，已中止安装：" + apkPath;
            }
            if (!ctx.getPackageName().equals(newPi.packageName)) {
                return "包名不匹配（预期 `" + ctx.getPackageName() + "`，实际 `" + newPi.packageName + "`），已拦截！";
            }
            String curSig = extractPrimarySignerHex(curPi);
            String newSig = extractPrimarySignerHex(newPi);
            if (curSig.isEmpty() || !curSig.equals(newSig)) {
                return "安全拦截：目标 APK 证书签名与本机已装 ShellMind 不一致，禁止覆盖安装以防损坏长期授权与本地数据！";
            }
            return null;
        } catch (Throwable t) {
            return "签名校验异常：" + t.getMessage();
        }
    }

    private static String extractPrimarySignerHex(android.content.pm.PackageInfo pi) {
        if (pi == null) return "";
        if (android.os.Build.VERSION.SDK_INT >= 28 && pi.signingInfo != null) {
            android.content.pm.Signature[] sigs = pi.signingInfo.getApkContentsSigners();
            if (sigs != null && sigs.length > 0) return sigs[0].toCharsString();
        }
        if (pi.signatures != null && pi.signatures.length > 0) {
            return pi.signatures[0].toCharsString();
        }
        return "";
    }

    static JSONObject mergeConfigPatchArgs(JSONObject args) {
        JSONObject merged = new JSONObject();
        if (args == null) return merged;
        try {
            String patchJson = args.optString("patch_json", "").trim();
            if (!patchJson.isEmpty()) {
                copyFlatKeys(new JSONObject(patchJson), merged);
            }
        } catch (Throwable ignored) {}
        JSONObject nested = args.optJSONObject("patch");
        if (nested != null) {
            copyFlatKeys(nested, merged);
        }
        JSONArray names = args.names();
        if (names != null) {
            for (int i = 0; i < names.length(); i++) {
                String k = names.optString(i, "");
                if (k.isEmpty() || "patch".equals(k) || "patch_json".equals(k)) continue;
                try {
                    merged.put(k, args.get(k));
                } catch (Throwable ignored) {}
            }
        }
        return merged;
    }

    private static void copyFlatKeys(JSONObject src, JSONObject dst) {
        if (src == null || dst == null) return;
        JSONArray names = src.names();
        if (names == null) return;
        for (int i = 0; i < names.length(); i++) {
            String k = names.optString(i, "");
            if (k.isEmpty()) continue;
            try {
                dst.put(k, src.get(k));
            } catch (Throwable ignored) {}
        }
    }

    static String buildUnknownToolJson(String name) {
        try {
            return new JSONObject()
                    .put("ok", false)
                    .put("error", "unknown_tool")
                    .put("message", "未知工具名: " + name + "，请使用已声明的工具如 bg_app_session, read_share_link, run_shell, exo_remote 等")
                    .toString();
        } catch (Throwable t) {
            return "{\"ok\":false,\"error\":\"unknown_tool\"}";
        }
    }

    static JSONObject mergeBgSessionArgs(JSONObject args) {
        JSONObject merged = new JSONObject();
        if (args == null) return merged;
        try {
            String legacyJson = args.optString("args_json", "").trim();
            if (!legacyJson.isEmpty()) {
                copyJsonKeys(new JSONObject(legacyJson), merged, false);
            }
        } catch (Throwable ignored) {}
        JSONObject params = args.optJSONObject("params");
        if (params != null) {
            copyJsonKeys(params, merged, false);
        }
        copyJsonKeys(args, merged, true);
        return merged;
    }

    private static void copyJsonKeys(JSONObject src, JSONObject dst, boolean skipWrapperKeys) {
        if (src == null || dst == null) return;
        JSONArray names = src.names();
        if (names == null) return;
        for (int i = 0; i < names.length(); i++) {
            String k = names.optString(i, "");
            if (k.isEmpty()) continue;
            if (skipWrapperKeys && ("op".equals(k) || "args_json".equals(k) || "params".equals(k))) {
                continue;
            }
            try {
                dst.put(k, src.get(k));
            } catch (Throwable ignored) {}
        }
    }

    private static boolean isUnifiedOcrJsonSuccess(String out) {
        if (out == null || !out.trim().startsWith("{")) return false;
        try {
            JSONObject obj = new JSONObject(out);
            return obj.optBoolean("ok", false) && !obj.optBoolean("sensitive", false);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 统一前台主屏 UI 批处理执行器：全部步骤收口至 UnifiedScreenEngine（无障碍优先 + 离线 OCR 坐标点击 + Shizuku 触控与 KEYCODE_PASTE 回退）。
     */
    static String executeForegroundUiActionBatch(Context app, JSONObject args) throws Exception {
        JSONObject safeArgs = args != null ? args : new JSONObject();
        String expectedPkg = safeArgs.optString("expected_package", "").trim();
        JSONArray steps = resolveForegroundUiSteps(safeArgs);
        if (steps.length() == 0) {
            return "未提供有效操作步骤。";
        }
        return UnifiedScreenEngine.withOptionalAccessibility(app, 1000, svc -> {
            StringBuilder log = new StringBuilder();
            PrivilegeExecutor.Mode mode = null;
            int[] dims = UnifiedScreenEngine.getDisplaySize(app, 0);
            int defX = Math.max(100, dims[0] / 2);
            int lowY = (int) Math.round(dims[1] * 0.75);
            int highY = (int) Math.round(dims[1] * 0.26);

            for (int i = 0; i < steps.length() && !emergencyStopRequested; i++) {
                JSONObject rawSt = steps.optJSONObject(i);
                if (rawSt == null) continue;
                JSONObject st = BgVirtualDisplayManager.normalizeActionStep(rawSt);
                String op = st.optString("op", "").trim().toLowerCase(java.util.Locale.ROOT);

                if (svc != null) {
                    String sensitiveReason = svc.scanSensitiveAcrossAllWindows();
                    if (sensitiveReason != null && !"back".equals(op)) {
                        log.append("Step ").append(i + 1).append(" 检测到敏感界面（").append(sensitiveReason)
                                .append("），已安全停机并交由机主本人操作。\n");
                        break;
                    }
                }
                if (!expectedPkg.isEmpty()) {
                    String currentPkg = UnifiedScreenEngine.resolveForegroundPackage(app, 0, svc);
                    if (!currentPkg.isEmpty() && !currentPkg.equals(expectedPkg)) {
                        log.append("Step ").append(i + 1).append(" 窗口跳变为 ").append(currentPkg)
                                .append(" (!=").append(expectedPkg).append(")，已中止剩余步骤重新对齐。\n");
                        break;
                    }
                }

                String stepTag = "批处理 " + (i + 1) + "/" + steps.length();
                UnifiedScreenEngine.ActionOutcome outcome;
                if ("click_text".equals(op)) {
                    String target = st.optString("target", st.optString("text", ""));
                    outcome = UnifiedScreenEngine.clickText(app, svc, mode, 0, target, stepTag);
                } else if ("tap_xy".equals(op) || "click_xy".equals(op)) {
                    int x = st.has("x") ? st.optInt("x", -1) : st.optInt("cx", -1);
                    int y = st.has("y") ? st.optInt("y", -1) : st.optInt("cy", -1);
                    outcome = UnifiedScreenEngine.tapXy(app, svc, mode, 0, x, y, "坐标点击", stepTag);
                } else if ("swipe".equals(op)) {
                    int x1 = st.optInt("x1", defX);
                    int y1 = st.optInt("y1", lowY);
                    int x2 = st.optInt("x2", defX);
                    int y2 = st.optInt("y2", highY);
                    int ms = st.optInt("ms", 340);
                    outcome = UnifiedScreenEngine.swipe(app, svc, mode, 0, x1, y1, x2, y2, ms);
                } else if ("scroll_down".equals(op) || "scroll_up".equals(op)) {
                    boolean up = "scroll_up".equals(op);
                    outcome = UnifiedScreenEngine.scroll(app, svc, mode, 0, up, st.optInt("ms", 350));
                } else if ("paste_text".equals(op) || "set_text".equals(op) || "input_text".equals(op)) {
                    String txt = st.optString("text", st.optString("target", ""));
                    outcome = UnifiedScreenEngine.pasteText(app, svc, mode, 0, txt);
                } else if ("enter".equals(op) || "back".equals(op) || "home".equals(op)) {
                    outcome = UnifiedScreenEngine.keyEvent(app, svc, mode, 0, op);
                } else if ("wait".equals(op)) {
                    Thread.sleep(Math.min(3000, Math.max(100, st.optInt("ms", 400))));
                    outcome = UnifiedScreenEngine.ActionOutcome.success("wait");
                } else {
                    outcome = UnifiedScreenEngine.ActionOutcome.miss("未知动作: " + op);
                }

                log.append("Step ").append(i + 1).append(" [").append(op).append("]: ")
                        .append(outcome.formatStepLog()).append('\n');
                if (outcome.blocked) {
                    break;
                }
                if (i + 1 < steps.length()) {
                    Thread.sleep(220);
                }
            }
            return log.toString();
        });
    }

    static JSONArray resolveForegroundUiSteps(JSONObject args) {
        if (args == null) return new JSONArray();
        JSONArray steps = args.optJSONArray("steps");
        if (steps == null) {
            try {
                String raw = args.optString("steps_json", "").trim();
                if (!raw.isEmpty()) steps = new JSONArray(raw);
            } catch (Throwable ignored) {}
        }
        if (steps != null && steps.length() > 0) return steps;

        JSONArray synth = new JSONArray();
        try {
            String clickText = args.optString("click_text", "").trim();
            if (!clickText.isEmpty()) {
                synth.put(new JSONObject().put("op", "click_text").put("target", clickText));
            }
            String inputText = args.optString("input_text", args.optString("paste_text", "")).trim();
            if (!inputText.isEmpty()) {
                synth.put(new JSONObject().put("op", "paste_text").put("text", inputText));
            }
            String keyAction = args.optString("key_action", "").trim().toLowerCase(java.util.Locale.ROOT);
            if ("back".equals(keyAction) || "home".equals(keyAction)
                    || "enter".equals(keyAction) || "scroll_down".equals(keyAction)
                    || "scroll_up".equals(keyAction)) {
                synth.put(new JSONObject().put("op", keyAction));
            }
        } catch (Throwable ignored) {}
        return synth;
    }
}
