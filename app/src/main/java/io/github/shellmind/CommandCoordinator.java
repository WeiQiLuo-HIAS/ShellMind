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

import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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
                    normOut = normOut.substring(0, OUTPUT_HEAD_LIMIT);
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
        default void onAssistantMessageWithMemoryRefs(
                String markdown, String modelTag, List<ExoRemoteClient.MemoryRef> memoryRefs) {
            onAssistantMessage(markdown, modelTag);
        }
        default void onSurfaceAssembled(List<String> addedIds, List<String> dismissedIds, String reason) {}
        default void onOpenOrganDeckRequested() {}
        default void onWorkspaceLayoutUpdated(WorkspaceLayoutConfig cfg, String highlightModuleId, String actionNote) {}
        default ScreenLayoutSpec getCurrentScreenLayoutSpec() { return null; }
        default String requestCredentialCard(String slot, String title, String presetProvider, String reason) {
            return "当前无交互界面，请打开 ShellMind 主台面进行安全配置。";
        }
        default android.app.Activity getHostActivity() {
            return UiLayoutInspector.getForegroundActivity();
        }
    }

    private static final android.os.Handler MAIN = new android.os.Handler(android.os.Looper.getMainLooper());
    private static final long CONTINUOUS_ECHO_GUARD_MS = 350L;
    private static final int MAX_DELIVERED_REQUEST_IDS = 200;
    private static volatile Runnable pendingContinuousTurnRunnable;
    private static volatile UiSink activeSink;
    private static final AtomicBoolean agentLoopRunning = new AtomicBoolean(false);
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

    public static boolean isAgentLoopRunning() {
        return agentLoopRunning.get();
    }

    public static synchronized void reloadActiveSessionIntoMemory(Context ctx) {
        if (ctx == null) return;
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
        HarnessSessionStore.appendTimelineEvent(app, sessionId, HarnessSessionStore.TYPE_USER, "你", text, true, null);
        UiSink sink = activeSink;
        if (sink != null) sink.onUserTurn(text);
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
        DualMemoryVault.enqueuePulse("机主中途插话纠偏：" + steerText.trim());
        FeedbackController.pulseListen(app);
        OverlayHudManager.updateStatus(app, "已注入插话", steerText.trim());
        emitSystemNote(app, sid, "已向下一轮推理尾部注入插话纠偏：" + steerText.trim());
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

    public static void requestEmergencyStop(Context ctx, String reason) {
        emergencyStopRequested = true;
        cancelPendingContinuousVoiceTurn();
        Context app = ctx.getApplicationContext();
        String sid = ensureSessionLoaded(app);
        PrivilegeSeedManager.forceDisableOwnAccessibility(app);
        FeedbackController.pulseWarn(app);
        String msg = "已紧急制动：" + (reason != null ? reason : "人工中止");
        OverlayHudManager.updateStatus(app, "已急停", msg);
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
        if (!"/compact".equals(cmd) && !"/new".equals(cmd) && !"/export".equals(cmd) && !"/clear".equals(cmd)) {
            return false;
        }

        Context app = ctx.getApplicationContext();
        String sessionId = ensureSessionLoaded(app);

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
                            UiSink sDone = activeSink;
                            if (sDone != null) sDone.onBusyStateChanged(false);
                            return;
                        }
                        PENDING_DESKTOP_TURNS.put(reqId, new PendingDesktopTurn(
                                reqId, sessionId, promptToSend, modelTag, false,
                                false, "", false, false));
                        OverlayHudManager.updateStatus(app, "电脑端重新处理中…", promptToSend);
                        emitSystemNote(app, sessionId, tag + "：电脑端已接单处理，完成后会自动送回本对话…");
                        ExoRemoteClient.watchPendingReplyAsync(app, reqId);
                        return;
                    }
                    if (!cleanDrReqId.isEmpty() && !tryClaimDesktopRequestDelivery(cleanDrReqId)) {
                        UiSink sDone = activeSink;
                        if (sDone != null) sDone.onBusyStateChanged(false);
                        return;
                    }
                    appendTextPairToHistory(promptToSend, dr.replyMarkdown);
                    HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                    OverlayHudManager.updateStatus(app, modelTag,
                            dr.replyMarkdown.length() > 100 ? dr.replyMarkdown.substring(0, 100) + "…" : dr.replyMarkdown);
                    emitAssistantMessage(app, sessionId, dr.replyMarkdown, modelTag);
                    HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
                    UiSink sDone = activeSink;
                    if (sDone != null) sDone.onBusyStateChanged(false);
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
            }
            UiSink sEnd = activeSink;
            if (sEnd != null) sEnd.onBusyStateChanged(false);
        }, "sm_exo_recovery").start();
    }

    public static void dispatchMultimodalAsync(
            Context ctx,
            String rawInput,
            String imageJpegB64,
            byte[] audioWavBytes,
            boolean fromVoiceWake
    ) {
        dispatchMultimodalAsync(ctx, rawInput, imageJpegB64, audioWavBytes, fromVoiceWake, false);
    }

    public static void dispatchMultimodalAsync(
            Context ctx,
            String rawInput,
            String imageJpegB64,
            byte[] audioWavBytes,
            boolean fromVoiceWake,
            boolean forceEscalateMainBrain
    ) {
        dispatchMultimodalInternal(
                ctx, rawInput, imageJpegB64, audioWavBytes, fromVoiceWake, forceEscalateMainBrain, false, null);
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
        boolean hasImage = imageJpegB64 != null && !imageJpegB64.isEmpty();
        boolean hasAudio = audioWavBytes != null && audioWavBytes.length > 0;
        if (ctx == null || (!hasImage && !hasAudio && (rawInput == null || rawInput.trim().isEmpty()))) return;

        final Context app = ctx.getApplicationContext();
        final String text = (rawInput != null && !rawInput.trim().isEmpty())
                ? rawInput.trim()
                : (hasImage ? "请帮我查看并处理这张图片里的内容" : "请听取并执行语音指令");
        if (!hasImage && !hasAudio && !forceEscalateMainBrain && handleUserCommand(app, text)) {
            return;
        }
        final String sessionId = ensureSessionLoaded(app);

        if (agentLoopRunning.get()) {
            if (!hasImage && !hasAudio) {
                injectUserSteer(app, text);
            } else {
                String msg = "上一轮任务还在执行中，请等几秒完成或先停止后再发送图片或语音。";
                emitSystemNote(app, sessionId, msg);
                OverlayHudManager.updateStatus(app, "任务执行中", msg);
            }
            return;
        }

        String displayTurn = text;
        if (userDisplayOverride != null && !userDisplayOverride.trim().isEmpty()) {
            displayTurn = userDisplayOverride.trim();
        } else {
            if (forceEscalateMainBrain) displayTurn = "[请电脑仔细想一想] " + text;
            if (hasImage) displayTurn = "[附图片] " + text;
            else if (hasAudio) displayTurn = "[语音指令]";
        }

        emitUserTurn(app, sessionId, displayTurn);

        new Thread(() -> {
            // Stage 0: <1ms 本地快匹配拦截（仅纯文本直达，强制升维时不拦截）
            if (!hasImage && !hasAudio && !forceEscalateMainBrain) {
                FastNluEngine.FastResult fast = FastNluEngine.tryExecuteLocal(app, text);
                if (fast.matched) {
                    String histNote = (fast.summary != null && fast.badge != null && fast.summary.startsWith(fast.badge))
                            ? fast.summary
                            : ("[本地秒执行] " + fast.badge + "：" + fast.summary);
                    appendTextPairToHistory(text, histNote);
                    HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                    OverlayHudManager.updateStatus(app, fast.badge, fast.summary);
                    emitFastReflexHit(app, sessionId, fast);
                    HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
                    maybeSpeakAndScheduleContinuousTurn(app, fast.summary, fromVoiceWake, false);
                    return;
                }
            }

            // Stage 1: 根据 exo_route_mode / 无本地 API Key / 主动升维，优先走外骨骼引擎原生多宿主对话（USB > LAN > 远程加密直连），兼容旧工作台
            ModelProfileManager.syncPrimaryFromPrefs(app);
            final String apiKey = ModelProfileManager.getApiKeyForSlot(app, "primary");
            final String routeMode = ConfigManager.getExoRouteMode(app);
            final boolean exoEnabled = ConfigManager.isPartEnabled(app, "exo-remote");
            final ExoHostProfileStore.HostProfile activeEngineHost = !ConfigManager.isCleanShieldStealthActive(app)
                    ? ExoHostProfileStore.getActiveHost(app) : null;
            final boolean hasEngineHost = activeEngineHost != null && activeEngineHost.hasAnyEndpoint();
            final boolean hasExoPair = !ConfigManager.getHubToken(app).isEmpty();
            final boolean shouldRouteExo = !bypassExoForThisTurn && (forceEscalateMainBrain
                    || "prefer_exo".equals(routeMode)
                    || (!"local_only".equals(routeMode) && apiKey.isEmpty()));
            String exoFailDetail = "";
            ExoRemoteClient.DelegateResult failedDr = null;

            if (shouldRouteExo && exoEnabled && (hasEngineHost || hasExoPair)) {
                String exoPrompt = buildExoPromptWithAttachments(app, text, imageJpegB64, audioWavBytes);
                String sessionTitle = resolveSessionTitleForDesktop(app, sessionId, text);

                // Stage 1A: 优先走引擎级原生多宿主接口 POST /api/exoskeleton/mobile/chat（USB/LAN/REMOTE E2EE 全自动）
                if (hasEngineHost && !forceEscalateMainBrain) {
                    String targetAgentId = activeEngineHost.selectedAgentHostId;
                    String targetAgentName = activeEngineHost.selectedAgentHostName;
                    UiSink sProg = activeSink;
                    if (sProg != null) {
                        sProg.onEngineProgressState(true, targetAgentName,
                                "正在由 " + targetAgentName + " 处理",
                                "目标主机：" + activeEngineHost.hostName + " · 原生竖屏直连");
                    }
                    ExoNotificationSync.showTaskProgress(
                            app,
                            "engine_chat",
                            "正在由 " + targetAgentName + " 处理",
                            "目标主机：" + activeEngineHost.hostName,
                            0,
                            0,
                            true);
                    ExoRemoteClient.EngineChatResult ecr = ExoRemoteClient.sendEngineChat(
                            app, activeEngineHost, targetAgentId, exoPrompt);
                    if (ecr.ok) {
                        UiSink sCh = activeSink;
                        if (sCh != null) {
                            sCh.onEngineChannelUsed(ecr.channelUsed, ecr.encrypted);
                        }
                        String actorTag = !ecr.hostName.isEmpty() ? ecr.hostName : targetAgentName;
                        if (ecr.encrypted) {
                            actorTag = actorTag + " · 加密直连";
                        }
                        if (!ecr.questions.isEmpty()) {
                            UiSink sQ = activeSink;
                            if (sQ != null) sQ.onEngineQuestionsReceived(ecr.questions);
                        }
                        if (ecr.queued && ecr.reply.trim().isEmpty()) {
                            HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_RUNNING, null);
                            UiSink sQProg = activeSink;
                            if (sQProg != null) {
                                sQProg.onEngineProgressState(true, actorTag,
                                        "已交由 " + actorTag + " 排队处理",
                                        "完成后将自动在当前对话呈送结果");
                            }
                            ExoNotificationSync.showTaskProgress(
                                    app,
                                    "engine_chat",
                                    "已交由 " + actorTag + " 处理",
                                    "任务排队执行中，完成后自动同步结果",
                                    0,
                                    0,
                                    true);
                            emitSystemNote(app, sessionId, "已交由 " + actorTag + " 处理，完成后会自动回复到本对话。");
                            return;
                        }
                        UiSink sDone = activeSink;
                        if (sDone != null) sDone.onEngineProgressState(false, "", "", "");
                        String replyText = !ecr.reply.trim().isEmpty() ? ecr.reply.trim() : "已收到引擎响应。";
                        ExoNotificationSync.completeTaskProgress(
                                app,
                                "engine_chat",
                                !MainActivity.isChatForegroundVisible(),
                                actorTag + " 已完成",
                                replyText);
                        appendTextPairToHistory(exoPrompt, replyText);
                        HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                        OverlayHudManager.updateStatus(app, actorTag,
                                replyText.length() > 100 ? replyText.substring(0, 100) + "…" : replyText);
                        emitAssistantMessageWithMemoryRefs(app, sessionId, replyText, actorTag, ecr.memoryRefs);
                        HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
                        maybeSpeakAndScheduleContinuousTurn(app, replyText, fromVoiceWake, false);
                        return;
                    }
                    ExoNotificationSync.cancelTaskProgress(app, "engine_chat");
                    UiSink sEnd = activeSink;
                    if (sEnd != null) sEnd.onEngineProgressState(false, "", "", "");
                    // 防重放守卫：POST 指令已发出但读响应超时，绝不自动切备用通道或旧工作台重发一遍！
                    if (ecr.outcomeUnknown) {
                        String unknownNotice = "指令已发往电脑，但等待回复超时；为避免重复执行已停止自动重发，请先查看电脑端当前状态。";
                        OverlayHudManager.updateStatus(app, "等待回复超时", "未自动重发以防重复执行");
                        emitSystemNote(app, sessionId, unknownNotice);
                        HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
                        return;
                    }
                    // 仅当目标确实返回 404（旧版桌面工作台未升级 /api/exoskeleton/mobile/chat）时才兼容回落 Stage 1B；
                    // 其他情况（如网络不可达、令牌失效、加密校验失败等）直接给出清晰原因，不再盲撞旧 hub_url 拖慢或弹旧版红卡。
                    if (ecr.status != 404) {
                        String detailErr = (ecr.error != null && !ecr.error.trim().isEmpty())
                                ? "（" + ecr.error.trim() + "）" : "";
                        exoFailDetail = (ecr.status == 401 || ecr.status == 403)
                                ? "电脑引擎拒绝了当前令牌，请在连接电脑弹窗里重新粘贴配对链接"
                                : "暂未连上电脑外骨骼引擎，请检查电脑是否开机或切换网络通道" + detailErr;
                        OverlayHudManager.updateStatus(app, "暂未连上电脑引擎", exoFailDetail);
                        emitSystemNote(app, sessionId, exoFailDetail);
                        HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
                        return;
                    }
                }

                // Stage 1B: 兼容旧版桌面工作台 (/api/workbench-v2)
                if (hasExoPair) {
                    UiSink sOldProg = activeSink;
                    if (sOldProg != null) {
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
                            HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_RUNNING, null);
                            UiSink sBusy = activeSink;
                            if (sBusy != null) sBusy.onBusyStateChanged(true);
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
                        HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
                        maybeSpeakAndScheduleContinuousTurn(app, dr.replyMarkdown, fromVoiceWake, false);
                        return;
                    }
                    failedDr = dr;
                    exoFailDetail = dr.replyMarkdown != null ? dr.replyMarkdown : "";
                    boolean hasStructuredBlocker = !dr.failureKind.isEmpty() || !dr.approvalId.isEmpty();
                    if (hasStructuredBlocker || "prefer_exo".equals(routeMode) || forceEscalateMainBrain) {
                        if (apiKey.isEmpty() && !hasImage && !hasAudio
                                && (dr.approvalId == null || dr.approvalId.isEmpty())) {
                            String offlineGuide = SelfExplainGuide.tryBuildOfflineGuideReply(text);
                            if (offlineGuide != null && !offlineGuide.isEmpty()) {
                                appendTextPairToHistory(text, offlineGuide);
                                HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                                OverlayHudManager.updateStatus(app, "随身新手引导", "已为你整理好上手步骤");
                                emitAssistantMessage(app, sessionId, offlineGuide, "随身新手引导");
                                HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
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
                    }
                    if (!apiKey.isEmpty()) {
                        emitSystemNote(app, sessionId, "电脑端暂未响应，已回退本机模型继续执行。");
                    }
                }
            } else if (shouldRouteExo && !apiKey.isEmpty() && "prefer_exo".equals(routeMode)) {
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
                        HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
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
                HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
                return;
            }

            if (!agentLoopRunning.compareAndSet(false, true)) {
                emitSystemNote(app, sessionId, "上一轮任务仍在执行中，请稍后再试或先停止当前任务。");
                return;
            }
            emergencyStopRequested = false;
            boolean waitingHumanCheckpoint = false;
            boolean handedOffPendingToDesktop = false;
            HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_RUNNING, null);
            UiSink sStart = activeSink;
            if (sStart != null) sStart.onBusyStateChanged(true);
            OverlayHudManager.updateStatus(app, hasAudio ? "正在听声规划..." : "思考规划中...",
                    hasImage ? "正在分析图片并调度工具..." : text);

            int turnBaseHistoryLen = -1;
            boolean emittedAssistantReply = false;
            try {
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
                    VisionGateway.VisionPartsResult vr = VisionGateway.buildMultimodalUserParts(app, fg, text + pulseTail, imageJpegB64);
                    userParts = vr.parts;
                } else if (hasAudio) {
                    userParts.put(new JSONObject().put("text", text + pulseTail));
                    userParts.put(new JSONObject().put("inlineData", new JSONObject()
                            .put("mimeType", "audio/wav")
                            .put("data", android.util.Base64.encodeToString(audioWavBytes, android.util.Base64.NO_WRAP))));
                } else {
                    userParts.put(new JSONObject().put("text", text + pulseTail));
                }

                synchronized (CommandCoordinator.class) {
                    SESSION_HISTORY.put(new JSONObject()
                            .put("role", "user")
                            .put("parts", userParts));
                    turnBaseHistoryLen = SESSION_HISTORY.length();
                }

                int stepGuard = 0;
                int maxSteps = ConfigManager.getAgentMaxSteps(app);
                StepLoopGuard loopGuard = new StepLoopGuard(maxSteps);
                StepLoopGuard.Decision loopStopReason = StepLoopGuard.Decision.CONTINUE;
                boolean emittedFinalTextAfterLastTool = false;
                String lastAssistantReply = "";
                String lastTurnImageB64 = hasImage ? imageJpegB64 : null;
                while (!emergencyStopRequested && stepGuard++ < maxSteps) {
                    boolean sensitive = ShellMindAccessibilityService.isLastScreenSensitive();
                    String themeJson = ThemeManager.load(app).toJson().toString();

                    AiRouterClient.RouteResponse routeResp;
                    try {
                        routeResp = AiRouterClient.generateWithFailover(
                                app, baseUrl, apiKey, preferredModel, thinkLevel, modeDesc,
                                themeJson, SESSION_HISTORY, sensitive, text, stepGuard);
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
                                emitSystemNote(app, sessionId, "当前模型不支持直接听语音，且未配置语音转写模型。亮屏请用输入法语音键，或在抽屉「设置」→「进阶选项」切换支持语音的模型。");
                                break;
                            }
                        } else {
                            throw ume;
                        }
                    }

                    if (emergencyStopRequested) break;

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
                        if (emergencyStopRequested) break;
                        JSONObject fc = calls.get(cIdx);
                        String callId = fc.optString("id", "call_" + stepGuard + "_" + cIdx);
                        String name = fc.getString("name");
                        JSONObject args = fc.optJSONObject("args");
                        if (args == null) args = new JSONObject();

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
                        String toolOut = executeSingleTool(app, sessionId, name, args, toolVisuals);
                        stepOutcomes.add(new StepLoopGuard.ToolCallOutcome(name, args.toString(), toolOut));
                        if (detectAndEmitCheckpointIfNeeded(app, sessionId, name, args, toolOut)) {
                            waitingHumanCheckpoint = true;
                        }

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
                        try {
                            String summaryPrompt = (loopStopReason == StepLoopGuard.Decision.STOP_STAGNANT)
                                    ? StepLoopGuard.STAGNATION_STOP_SUMMARY_PROMPT
                                    : StepLoopGuard.MAX_STEPS_SUMMARY_PROMPT;
                            synchronized (CommandCoordinator.class) {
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
                                appendSingleTurnToHistory("model", summaryText);
                                String modelUsed = summaryResp.actualModelUsed != null && !summaryResp.actualModelUsed.isEmpty()
                                        ? summaryResp.actualModelUsed : preferredModel;
                                emitAssistantMessage(app, sessionId, summaryText, modelUsed);
                                OverlayHudManager.updateStatus(app, modelUsed,
                                        summaryText.length() > 110 ? summaryText.substring(0, 110) + "…" : summaryText);
                                maybeSpeakAndScheduleContinuousTurn(app, summaryText, fromVoiceWake, waitingHumanCheckpoint);
                            }
                        } catch (Throwable ignored) {}
                    }
                    if (!emittedAssistantReply) {
                        OverlayHudManager.updateStatus(app, "已暂停本轮排查", "请继续追问或切换方向");
                        emitSystemNote(app, sessionId, "已先暂停本轮连续排查，上方已保留刚才查到的全部工具记录，你可以直接追问继续。");
                    }
                }
            } catch (Throwable e) {
                if (!emittedAssistantReply && turnBaseHistoryLen >= 0) {
                    rollbackSessionHistoryTo(turnBaseHistoryLen);
                }
                boolean canFailoverToExo = !bypassExoForThisTurn
                        && !emergencyStopRequested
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
                                        + "\n\n（本次录音未能先转为文字，如需语音操控电脑，建议点输入框使用讯飞/搜狗输入法语音键直接转文字）";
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
                ExoNotificationSync.cancelTaskProgress(app, "local_agent");
                scrubBinaryInlineDataFromHistory();
                HarnessSessionStore.saveLlmHistory(app, sessionId, snapshotHistory());
                if (!waitingHumanCheckpoint && !handedOffPendingToDesktop) {
                    HarnessSessionStore.updateStatus(app, sessionId, HarnessSessionStore.STATUS_IDLE, null);
                }
                agentLoopRunning.set(false);
                PrivilegeSeedManager.forceDisableOwnAccessibility(app);
                if (!handedOffPendingToDesktop) {
                    UiSink s = activeSink;
                    if (s != null) s.onBusyStateChanged(false);
                }
            }
        }).start();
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
        if ("local_only".equals(routeMode)) {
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
                boolean approved = sink != null && sink.requestHighRiskApproval(
                        "同签名覆盖更新 ShellMind（保留全部配置、记忆与系统授权）",
                        cmd,
                        "覆盖安装 " + apkFile.getName());
                String out = approved
                        ? PrivilegeExecutor.execute(PrivilegeExecutor.detectBestMode(), cmd)
                        : "已取消覆盖更新。";
                emitToolAudit(app, sessionId, approved, "APK 覆盖更新", out);
                return out;
            }

            if ("update_theme".equals(name)) {
                ThemeManager updated = ThemeManager.applyPatchAndSave(app, args);
                if (sink != null) sink.onThemeUpdated();
                emitToolAudit(app, sessionId, true, "热换肤 [" + updated.name + "]", updated.toJsonString());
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
                        "手机端自控 [" + args.optString("action", "") + "]", out);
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
                ShellMindAccessibilityService.SemanticDump dump =
                        PrivilegeSeedManager.withAccessibilityPulse(app, 850, svc -> svc.dumpSemanticTree(maxNodes));
                String out = dump.toJson().toString();
                emitToolAudit(app, sessionId, true, "临时读屏 (" + dump.packageName + ")", out);
                return out;
            }

            if ("ui_action_batch".equals(name)) {
                String expectedPkg = args.optString("expected_package", "").trim();
                JSONArray steps = resolveForegroundUiSteps(args);
                String out = PrivilegeSeedManager.withAccessibilityPulse(app, 1000, svc -> {
                    StringBuilder log = new StringBuilder();
                    for (int i = 0; i < steps.length() && !emergencyStopRequested; i++) {
                        JSONObject st = steps.getJSONObject(i);
                        String op = st.optString("op", "");
                        String sensitiveReason = svc.scanSensitiveAcrossAllWindows();
                        if (sensitiveReason != null) {
                            log.append("Step ").append(i + 1).append(" 检测到敏感界面（").append(sensitiveReason)
                                    .append("），已安全停机并交由用户本人操作。\n");
                            break;
                        }
                        if (!expectedPkg.isEmpty()) {
                            ShellMindAccessibilityService.SemanticDump check = svc.dumpSemanticTree(10);
                            if (check.sensitive) {
                                log.append("Step ").append(i + 1).append(" 检测到敏感界面，已安全停机。\n");
                                break;
                            }
                            if (!check.packageName.isEmpty() && !check.packageName.equals(expectedPkg)) {
                                log.append("Step ").append(i + 1).append(" 窗口跳变为 ").append(check.packageName)
                                        .append(" (!=").append(expectedPkg).append(")，已中止剩余步骤重新对齐。\n");
                                break;
                            }
                        }
                        String stepTag = "批处理 " + (i + 1) + "/" + steps.length();
                        boolean ok = true;
                        if ("click_text".equals(op)) {
                            ok = svc.clickNodeByText(st.optString("target"), stepTag);
                        } else if ("click_xy".equals(op)) {
                            ok = svc.dispatchTap(st.optInt("x"), st.optInt("y"), null, "坐标点击", stepTag);
                        } else if ("paste_text".equals(op)) {
                            String txt = st.optString("target", st.optString("text", ""));
                            ok = svc.inputTextIntoEditable(txt);
                            if (!ok) PrivilegeSeedManager.pasteTextZeroFlicker(app, txt);
                            ok = true;
                        } else if ("back".equals(op)) {
                            ok = svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK);
                        } else if ("home".equals(op)) {
                            ok = svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_HOME);
                        } else if ("wait".equals(op)) {
                            Thread.sleep(Math.min(3000, Math.max(100, st.optInt("ms", 400))));
                        }
                        log.append("Step ").append(i + 1).append(" [").append(op).append("]: ").append(ok ? "OK" : "MISS").append('\n');
                        Thread.sleep(260);
                    }
                    return log.toString();
                });
                emitToolAudit(app, sessionId, true, "批量 UI 步进 (" + steps.length() + "步)", out);
                return out;
            }

            if ("invoke_oem_capability".equals(name)) {
                String role = args.optString("role", OemPrivilegeDiscovery.ROLE_AGENT_GUI);
                String payload = args.optString("payload_text", "");
                String out = OemPrivilegeDiscovery.invokeByRole(app, role, payload);
                boolean okOem = out.startsWith("✅") || (out.startsWith("已") && !out.contains("失败"));
                emitToolAudit(app, sessionId, okOem, "OEM 特权调度 [" + role + "]", out);
                return out;
            }

            if ("launch_app_freeform".equals(name)) {
                String target = args.optString("package_or_component", "");
                String preset = args.optString("bounds_preset", "center");
                String out = ParallelWindowRunner.launchFreeform(app, target, preset);
                boolean okFf = out.startsWith("✅") || (out.startsWith("已") && !out.contains("失败"));
                emitToolAudit(app, sessionId, okFf, "并行小窗 [" + target + "]", out);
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
                            .append(", clients=").append(clients.size()).append("\n");
                    for (ShizukuCompatHub.ClientAppInfo c : clients) {
                        sb.append("- ").append(c.label).append(" (").append(c.packageName)
                                .append("): allowed=").append(c.allowed).append('\n');
                    }
                    out = sb.toString();
                }
                emitToolAudit(app, sessionId, true, "内置权限共享 [" + act + "]", out);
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
                if ("add".equalsIgnoreCase(act)) {
                    JSONObject item = DualMemoryVault.addPocketItem(app, "errand",
                            args.optString("topic", "临时事项"),
                            args.optString("note", ""),
                            args.optInt("ttl_hours", 24));
                    out = "已记入临时备忘: " + item.toString();
                } else if ("done".equalsIgnoreCase(act)) {
                    boolean ok = DualMemoryVault.markPocketDone(app, args.optString("topic"));
                    out = ok ? "已划掉完成事项" : "未找到匹配的活跃待办事项";
                } else {
                    out = DualMemoryVault.loadPocketItems(app, true).toString(2);
                }
                emitToolAudit(app, sessionId, true, "临时备忘 [" + act + "]", out);
                return out;
            }

            if ("manage_memory_vault".equals(name)) {
                String act = args.optString("action", "search");
                String qt = args.optString("query_or_title", "");
                String out;
                if ("remember".equalsIgnoreCase(act)) {
                    String body = args.optString("body", qt);
                    out = DualMemoryVault.appendDreamingMemory(app, "correction", qt,
                            body, args.optBoolean("pin_to_user_md", true));
                    if (ConfigManager.isExoPaired(app) && !ConfigManager.isCleanShieldStealthActive(app)) {
                        String domain = args.optString("domain", "mobile-preferences");
                        ExoRemoteClient.proposeMemoryCardToDesktopAsync(app, domain, qt, body);
                    }
                } else {
                    out = DualMemoryVault.searchMemoryFts(app, qt, 8).toString(2);
                }
                emitToolAudit(app, sessionId, true, "长期记忆库 [" + act + "]", out);
                return out;
            }

            if ("notif_quick_reply".equals(name)) {
                String act = args.optString("action", "list");
                String out = "reply".equalsIgnoreCase(act)
                        ? ShellMindNotificationService.replyDirect(app, args.optString("target"), args.optString("message"))
                        : ShellMindNotificationService.getRecentNotificationsJson().toString(2);
                emitToolAudit(app, sessionId, true, "通知快回 [" + act + "]", out);
                return out;
            }

            if ("exo_remote".equals(name)) {
                String act = args.optString("action", "state");
                String out;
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
                    out = ExoRemoteClient.sendRoleDialogue(
                            app,
                            args.optString("target", ""),
                            msg,
                            args.optString("ticket_id", ""),
                            args.optBoolean("urgent", false)
                    ).toString(2);
                } else if ("dialogue_list".equalsIgnoreCase(act)) {
                    out = ExoRemoteClient.fetchRoleDialogue(
                            app,
                            args.optString("target", ""),
                            args.optString("ticket_id", ""),
                            args.optInt("limit", 30)
                    ).toString(2);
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
                        out = new JSONObject()
                                .put("ok", false)
                                .put("error", "no_image_or_active_bg_display")
                                .put("message", "未提供 image_b64 且当前没有活跃后台副屏画面，请先启动后台副屏或传入图片")
                                .toString(2);
                    } else {
                        String label = args.optString("label", "");
                        String ticketId = args.optString("ticket_id", args.optString("ticketId", ""));
                        String note = args.optString("note", "");
                        out = ExoRemoteClient.uploadMobileArtifact(
                                app, b64, label, ticketId, note, null).toString(2);
                    }
                } else {
                    ExoRemoteClient.ProbeStatus ps = ExoRemoteClient.probeAndFetchState(app, false);
                    out = ps.message + (ps.statePayload != null ? ("\n" + ps.statePayload.toString()) : "");
                }
                emitToolAudit(app, sessionId, true, "连接电脑 [" + act + "]", out);
                return out;
            }

            if ("run_shell".equals(name)) {
                String purpose = args.optString("purpose", "执行命令");
                String cmd = args.optString("command", "");
                String change = args.optString("expected_change", "无写入改动");
                boolean risky = PrivilegeExecutor.isHighRisk(cmd);
                boolean approved = !risky || (sink != null && sink.requestHighRiskApproval(purpose, cmd, change));
                String out = approved
                        ? PrivilegeExecutor.execute(PrivilegeExecutor.detectBestMode(), cmd)
                        : "高危命令已被拦截（需机主在界面当面确认）。";
                emitToolAudit(app, sessionId, approved, cmd, out);
                return out;
            }

            String errJson = buildUnknownToolJson(name);
            emitToolAudit(app, sessionId, false, "未知工具 [" + name + "]", errJson);
            return errJson;
        } catch (Throwable t) {
            return "工具执行错误 (" + name + "): " + t.getMessage();
        }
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
                bgObj.put("wirelessPairReadySteps", snap.wirelessPairReadyStepsCount());
                bgObj.put("wirelessPairBlocker", snap.wirelessPairBlocker.name());
                bgObj.put("reason", snap.bgRelayGate != null ? snap.bgRelayGate.reason : "");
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
                boolean readyNow = app != null && BgBrowserRelayController.isBgDisplayReady(app);
                PrivilegeExecutor.Mode bestMode = PrivilegeExecutor.detectBestMode();
                if (readyNow) {
                    out.put("ok", true);
                    out.put("ready", true);
                    out.put("path", bestMode != null ? bestMode.name() : "READY");
                    out.put("note", "后台副屏已处于就绪状态，可直接执行后台查软件任务。");
                    return out;
                }
                // 尝试使用已有的合法高权限通道验证唤醒
                if (bestMode == PrivilegeExecutor.Mode.SHIZUKU || bestMode == PrivilegeExecutor.Mode.ROOT) {
                    String probeOut = PrivilegeExecutor.execute(bestMode, "echo sm_bg_ok");
                    boolean alive = probeOut != null && probeOut.contains("sm_bg_ok");
                    if (alive) {
                        out.put("ok", true);
                        out.put("ready", true);
                        out.put("path", bestMode.name());
                        out.put("note", "已通过本机已授权的高权限通道确认后台副屏可用。");
                        return out;
                    }
                }
                // 诚实回报缺失的前置权限与大白话引导（绝不写死固定端口或厂商步骤）
                ConnectionStateEngine.Snapshot snap = ConnectionStateEngine.capture(app, false);
                JSONArray missing = new JSONArray();
                if (!snap.wifiConnected) missing.put("wifi_connection");
                if (!snap.devOptionsEnabled) missing.put("developer_options");
                if (!snap.notifPermGranted) missing.put("post_notifications");
                missing.put("wireless_debugging_pair");
                out.put("ok", false);
                out.put("ready", false);
                out.put("privilegeMode", bestMode != null ? bestMode.name() : "NONE");
                out.put("missingPermissions", missing);
                out.put("blocker", snap.wirelessPairBlocker.name());
                out.put("nextStep", snap.wirelessPairLaunchGate != null ? snap.wirelessPairLaunchGate.reason : "");
                out.put("note", "当前尚未完成后台副屏所需授权，请先满足前置条件后在「设置 -> 进阶选项 -> 后台副屏与无线调试」按步骤配对。");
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
                || "read_share_link".equals(toolName)) {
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
        } else if (isHandoffOp || hasHandoffText) {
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
            "后台副屏尚未激活，请从左侧滑开抽屉点底部「设置」→ 展开「进阶选项」→「后台副屏与无线调试」用 6 位码激活";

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
            return DEFAULT_BG_NOT_ACTIVATED_HINT;
        }
        boolean vdNotReady = bgRes.has("virtualDisplayReady") && !bgRes.optBoolean("virtualDisplayReady", true);
        String err = bgRes.optString("error", "").trim();
        String hint = bgRes.optString("hint", "").trim();
        String msg = bgRes.optString("message", "").trim();
        boolean errIsMachineCode = !err.isEmpty() && err.matches("^[a-z0-9_\\-]+$");

        String chosen = "";
        if (!err.isEmpty() && !errIsMachineCode) {
            chosen = err;
        } else if (!hint.isEmpty()) {
            chosen = hint;
        } else if (!msg.isEmpty()) {
            chosen = msg;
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
            return appendArtifactReference(
                    exoPrompt,
                    art,
                    "手机已上传聊天图片附件，请结合图片内容与文字指令一并处理");
        }
        return exoPrompt;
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
                    + "\n\n（本次录音未能先转为文字，如需语音操控电脑，建议点输入框使用讯飞/搜狗输入法语音键直接转文字）";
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
        } catch (Throwable ignored) {}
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
            String inputText = args.optString("input_text", "").trim();
            if (!inputText.isEmpty()) {
                synth.put(new JSONObject().put("op", "paste_text").put("text", inputText));
            }
        } catch (Throwable ignored) {}
        return synth;
    }
}
