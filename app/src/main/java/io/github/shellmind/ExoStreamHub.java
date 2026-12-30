package io.github.shellmind;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;

/**
 * ShellMind 阶段二全双工 E2EE 实时流总装中枢 (ExoStreamHub)：
 * 1. 自动按 USB > 局域网 Wi-Fi/热点 > 公网 frp/远程 E2EE 优先级拉起 ExoE2eeStreamClient；
 * 2. WS 握手在线时自动暂停 RemoteRelayCommandPoller HTTP 长轮询（省电防重复拉取）；
 *    一旦 WS 断开或服务端暂不支持升级，无缝自动降级回 HTTP 长轮询并补发未确认回执，用户零感知断档；
 * 3. 统一承载 5 类全双工多路复用业务流：
 *    - session.attach / session.mirror（在线宿主、电脑会话、工作区、蓝图草稿数、近期对话尾段）
 *    - session.send / session.delta / session.send_ack（文字/语音转写/图片 base64 实时流式对话）
 *    - decision.sync / decision.resolve / decision.resolve_ack（秒级同步 + A1 严格五态守门）
 *    - control.action / control.ack（急停/恢复、切工作区、蓝图草稿采纳/放弃、安全快照撤回）
 *    - relay.command -> relay.ack -> A4 持久化账本 + 三层支付/密码红线 -> relay.result
 */
public final class ExoStreamHub {

    public static final String ACTION_SWITCH_WORKSPACE = "switch_workspace";
    public static final String ACTION_BLUEPRINT_ADOPT = "blueprint_adopt";
    public static final String ACTION_BLUEPRINT_DISCARD = "blueprint_discard";
    public static final String ACTION_EMERGENCY_STOP = "emergency_stop";
    public static final String ACTION_EMERGENCY_RESUME = "emergency_resume";
    public static final String ACTION_UNDO_SNAPSHOT = "undo_snapshot";
    public static final String ACTION_USB_IGNITE_BG_DISPLAY = "usb_ignite_bg_display";

    public static final long DEFAULT_SEND_TIMEOUT_MS = 120_000L;
    public static final long DEFAULT_DECISION_TIMEOUT_MS = 10_000L;
    public static final long DEFAULT_CONTROL_TIMEOUT_MS = 12_000L;
    public static final long RECONNECT_GRACE_WINDOW_MS = 45_000L;

    public enum TransportMode {
        FULL_DUPLEX_WS,
        HTTP_POLLING_FALLBACK,
        OFFLINE
    }

    public static final class StreamEndpointSelection {
        public final String baseUrl;
        public final String channel;
        public final String transportLabel;
        public final String hostId;
        public final String hostName;
        public final String keyId;
        public final String e2eeKeyB64;
        public final String bearerToken;
        public final String deviceId;

        public StreamEndpointSelection(
                String baseUrl,
                String channel,
                String transportLabel,
                String hostId,
                String hostName,
                String keyId,
                String e2eeKeyB64,
                String bearerToken,
                String deviceId
        ) {
            this.baseUrl = clean(baseUrl);
            this.channel = clean(channel);
            this.transportLabel = clean(transportLabel);
            this.hostId = clean(hostId);
            this.hostName = cleanHuman(hostName);
            this.keyId = clean(keyId).toLowerCase(Locale.ROOT);
            this.e2eeKeyB64 = clean(e2eeKeyB64);
            this.bearerToken = clean(bearerToken);
            this.deviceId = RemoteRelayCommandPoller.sanitizeRelayDeviceId(deviceId);
        }

        public boolean isValid() {
            return !baseUrl.isEmpty()
                    && ExoE2eeCrypto.isValidKeyId(keyId)
                    && ExoE2eeCrypto.isValidKeyBase64(e2eeKeyB64);
        }

        public String signature() {
            return baseUrl + "|" + hostId + "|" + keyId + "|" + deviceId + "|" + bearerToken.hashCode();
        }
    }

    public static final class SessionSummary {
        public final String sessionId;
        public final String hostId;
        public final String title;
        public final String workspaceDir;
        public final String runState;
        public final String updatedAt;
        public final String projectName;
        public final String summary;

        public SessionSummary(
                String sessionId,
                String hostId,
                String title,
                String workspaceDir,
                String runState,
                String updatedAt
        ) {
            this(sessionId, hostId, title, workspaceDir, runState, updatedAt, "", "");
        }

        public SessionSummary(
                String sessionId,
                String hostId,
                String title,
                String workspaceDir,
                String runState,
                String updatedAt,
                String projectName,
                String summary
        ) {
            this.sessionId = clean(sessionId);
            this.hostId = clean(hostId);
            this.workspaceDir = clean(workspaceDir);
            this.runState = clean(runState);
            this.updatedAt = clean(updatedAt);
            this.projectName = cleanHuman(projectName);
            this.summary = cleanHuman(summary);
            String cleanTitle = cleanHuman(title);
            if (RemoteCodexChat.isBlankOrRawId(cleanTitle, this.sessionId)) {
                String fromSummary = RemoteCodexChat.compactSummaryTitle(this.summary);
                if (!fromSummary.isEmpty()) {
                    this.title = fromSummary;
                } else {
                    String hostLabel = hostDisplayName(this.hostId);
                    String suffix = RemoteCodexChat.shortCodeSuffix(this.sessionId);
                    this.title = hostLabel + " 对话" + (suffix.isEmpty() ? "" : " " + suffix);
                }
            } else {
                this.title = cleanTitle;
            }
        }

        public boolean isRunning() {
            return RemoteCodexChat.isRunningState(runState);
        }

        public boolean isWaiting() {
            return RemoteCodexChat.isWaitingState(runState);
        }

        public long updatedAtEpochMs() {
            return RemoteCodexChat.parseEpochMs(updatedAt);
        }

        public String displayTitle() {
            return title;
        }

        public String displaySubtitle() {
            return displaySubtitle(System.currentTimeMillis());
        }

        public String displaySubtitle(long nowMs) {
            return RemoteCodexChat.buildHumanSubtitle(runState, projectName, workspaceDir, updatedAt, nowMs);
        }

        public RemoteCodexChat.Target toTarget() {
            return new RemoteCodexChat.Target(
                    hostId, sessionId, workspaceDir, title, runState, updatedAt, projectName, summary);
        }

        private static String hostDisplayName(String hostId) {
            if ("codex".equals(hostId)) return "Codex";
            if ("antigravity".equals(hostId)) return "反重力";
            if ("dsh".equals(hostId)) return "DSH";
            return hostId.isEmpty() ? "电脑" : hostId;
        }
    }

    public static List<SessionSummary> sortSessions(List<SessionSummary> input) {
        List<SessionSummary> out = input == null ? new ArrayList<>() : new ArrayList<>(input);
        out.sort((a, b) -> {
            if (a == b) return 0;
            if (a == null) return 1;
            if (b == null) return -1;
            int pa = RemoteCodexChat.stateSortPriority(a.runState);
            int pb = RemoteCodexChat.stateSortPriority(b.runState);
            if (pa != pb) return Integer.compare(pa, pb);
            long ta = a.updatedAtEpochMs();
            long tb = b.updatedAtEpochMs();
            if (ta != tb) return Long.compare(tb, ta);
            return 0;
        });
        return out;
    }

    public static final class WorkspaceSummary {
        public final String workspaceDir;
        public final String name;
        public final boolean active;
        public final int blueprintDraftCount;

        public WorkspaceSummary(String workspaceDir, String name, boolean active, int blueprintDraftCount) {
            this.workspaceDir = clean(workspaceDir);
            String cleanName = cleanHuman(name);
            this.name = !cleanName.isEmpty() ? cleanName : extractWorkspaceBasename(this.workspaceDir);
            this.active = active;
            this.blueprintDraftCount = Math.max(0, blueprintDraftCount);
        }
    }

    public static final class MirrorMessage {
        public final String role;
        public final String text;
        public final String sender;
        public final String ts;

        public MirrorMessage(String role, String text, String sender, String ts) {
            this.role = clean(role).toLowerCase(Locale.ROOT);
            this.text = cleanHuman(text);
            this.sender = cleanHuman(sender);
            this.ts = clean(ts);
        }
    }

    public static final class SafetyStateEvent {
        public final boolean halted;
        public final String action;
        public final String reason;
        public final String eventId;
        public final long receivedAtMs;

        public SafetyStateEvent(boolean halted, String action, String reason, String eventId, long receivedAtMs) {
            this.halted = halted;
            this.action = clean(action);
            this.reason = cleanHuman(reason);
            this.eventId = clean(eventId);
            this.receivedAtMs = receivedAtMs > 0L ? receivedAtMs : System.currentTimeMillis();
        }
    }

    public static final class HandoffReadyEvent {
        public final String handoffId;
        public final String projectName;
        public final String summary;
        public final String workspaceDir;
        public final String eventId;
        public final long receivedAtMs;

        public HandoffReadyEvent(
                String handoffId,
                String projectName,
                String summary,
                String workspaceDir,
                String eventId,
                long receivedAtMs
        ) {
            this.handoffId = clean(handoffId);
            this.projectName = cleanHuman(projectName);
            this.summary = cleanHuman(summary);
            this.workspaceDir = clean(workspaceDir);
            this.eventId = clean(eventId);
            this.receivedAtMs = receivedAtMs > 0L ? receivedAtMs : System.currentTimeMillis();
        }
    }

    public static final class MirrorSnapshot {
        public final String hostId;
        public final String sessionId;
        public final String workspaceDir;
        public final String workspaceSummary;
        public final String title;
        public final String runState;
        public final int blueprintDraftCount;
        public final List<ExoRemoteClient.AgentHostInfo> hosts;
        public final List<SessionSummary> sessions;
        public final List<WorkspaceSummary> workspaces;
        public final List<ExoRemoteClient.EngineQuestion> questions;
        public final List<String> resolvedIds;
        public final List<MirrorMessage> messages;
        public final long receivedAtMs;

        public MirrorSnapshot(
                String hostId,
                String sessionId,
                String workspaceDir,
                String workspaceSummary,
                String title,
                String runState,
                int blueprintDraftCount,
                List<ExoRemoteClient.AgentHostInfo> hosts,
                List<SessionSummary> sessions,
                List<WorkspaceSummary> workspaces,
                List<ExoRemoteClient.EngineQuestion> questions,
                List<MirrorMessage> messages,
                long receivedAtMs
        ) {
            this(hostId, sessionId, workspaceDir, workspaceSummary, title, runState, blueprintDraftCount,
                    hosts, sessions, workspaces, questions, Collections.emptyList(), messages, receivedAtMs);
        }

        public MirrorSnapshot(
                String hostId,
                String sessionId,
                String workspaceDir,
                String workspaceSummary,
                String title,
                String runState,
                int blueprintDraftCount,
                List<ExoRemoteClient.AgentHostInfo> hosts,
                List<SessionSummary> sessions,
                List<WorkspaceSummary> workspaces,
                List<ExoRemoteClient.EngineQuestion> questions,
                List<String> resolvedIds,
                List<MirrorMessage> messages,
                long receivedAtMs
        ) {
            this.hostId = clean(hostId);
            this.sessionId = clean(sessionId);
            this.workspaceDir = clean(workspaceDir);
            this.workspaceSummary = cleanHuman(workspaceSummary);
            this.title = cleanHuman(title);
            this.runState = clean(runState);
            this.blueprintDraftCount = Math.max(0, blueprintDraftCount);
            this.hosts = hosts != null ? Collections.unmodifiableList(new ArrayList<>(hosts)) : Collections.emptyList();
            this.sessions = sessions != null ? Collections.unmodifiableList(new ArrayList<>(sessions)) : Collections.emptyList();
            this.workspaces = workspaces != null ? Collections.unmodifiableList(new ArrayList<>(workspaces)) : Collections.emptyList();
            this.questions = questions != null ? Collections.unmodifiableList(new ArrayList<>(questions)) : Collections.emptyList();
            this.resolvedIds = resolvedIds != null ? Collections.unmodifiableList(new ArrayList<>(resolvedIds)) : Collections.emptyList();
            this.messages = messages != null ? Collections.unmodifiableList(new ArrayList<>(messages)) : Collections.emptyList();
            this.receivedAtMs = receivedAtMs > 0L ? receivedAtMs : System.currentTimeMillis();
        }
    }

    public static final class StreamSendResult {
        public final boolean sentOverStream;
        public final boolean ok;
        public final boolean outcomeUnknown;
        public final String requestId;
        public final String hostId;
        public final String sessionId;
        public final String reply;
        public final String error;
        public final boolean streamedAnyDelta;
        public final MobileDeliveryReceipt receipt;

        public StreamSendResult(
                boolean sentOverStream,
                boolean ok,
                boolean outcomeUnknown,
                String requestId,
                String hostId,
                String sessionId,
                String reply,
                String error,
                boolean streamedAnyDelta
        ) {
            this(sentOverStream, ok, outcomeUnknown, requestId, hostId, sessionId, reply, error, streamedAnyDelta, null);
        }

        private StreamSendResult(boolean sentOverStream, boolean ok, boolean outcomeUnknown, String requestId,
                String hostId, String sessionId, String reply, String error, boolean streamedAnyDelta, MobileDeliveryReceipt receipt) {
            this.receipt = receipt;
            this.sentOverStream = sentOverStream;
            this.ok = ok;
            this.outcomeUnknown = outcomeUnknown;
            this.requestId = clean(requestId);
            this.hostId = clean(hostId);
            this.sessionId = clean(sessionId);
            this.reply = cleanHuman(reply);
            this.error = clean(error);
            this.streamedAnyDelta = streamedAnyDelta;
        }

        public static StreamSendResult notSent(String reason) {
            return new StreamSendResult(false, false, false, "", "", "", "", reason, false);
        }
    }

    public static final class ControlActionResult {
        public final boolean sentOverStream;
        public final boolean ok;
        public final String requestId;
        public final String action;
        public final String message;
        public final String error;
        public final JSONObject result;

        public ControlActionResult(
                boolean sentOverStream,
                boolean ok,
                String requestId,
                String action,
                String message,
                String error,
                JSONObject result
        ) {
            this.sentOverStream = sentOverStream;
            this.ok = ok;
            this.requestId = clean(requestId);
            this.action = clean(action);
            this.message = cleanHuman(message);
            this.error = clean(error);
            this.result = result;
        }

        public static ControlActionResult notSent(String action, String reason) {
            return new ControlActionResult(false, false, "", action, "", reason, null);
        }
    }

    public interface FallbackPollerController {
        void setSuppressedByStream(boolean suppressed);
        void ensurePollerSynced();
        boolean isPollerRunning();
        default void onStreamEndpointFailed(StreamEndpointSelection failedSelection, int attempt) {}
    }

    public interface StreamClientFactory {
        ExoE2eeStreamClient create(
                ExoE2eeStreamClient.Config config,
                ExoE2eeStreamClient.StreamListener listener
        );
    }

    public interface RoomUpdateListener {
        void onRoomUpdated(String workspaceDir, long roomSeq, String messageId, String reason);
    }

    public interface SessionUpdateListener {
        void onSessionUpdated(String hostId, String sessionId, String deliveryId, String requestId, String state);
    }

    public interface PreviewUpdateListener {
        void onPreviewUpdated(String workspaceDir, String versionId, String label, String kind);
    }

    public interface OrphanReplayListener {
        default void onOrphanSessionDelta(
                String requestId,
                String hostId,
                String sessionId,
                String deltaText,
                String stageNote,
                JSONObject rawFrame
        ) {}

        void onOrphanSessionSendAck(
                String requestId,
                String hostId,
                String sessionId,
                String deliveryId,
                boolean ok,
                String reply,
                String error,
                JSONObject rawFrame
        );
    }

    public interface UiObserver {
        default void onTransportModeChanged(TransportMode mode, String channelUsed, boolean fullDuplex) {}
        default void onMirrorUpdated(MirrorSnapshot mirror) {}
        default void onAssistantDelta(String requestId, String actorLabel, String accumulatedText, String stageNote, JSONObject artifact) {}
        default void onAssistantDone(String requestId, String actorLabel, String finalText, boolean ok, String error) {}
        default void onDecisionSyncReceived(List<ExoRemoteClient.EngineQuestion> questions, List<String> resolvedIds) {}
        default void onControlAckReceived(ControlActionResult res) {}
        default void onSafetyStateChanged(SafetyStateEvent event) {}
        default void onHandoffReadyReceived(HandoffReadyEvent event) {}
    }

    private static final class PendingSendTurn {
        final String requestId;
        final String actorLabel;
        final CountDownLatch latch = new CountDownLatch(1);
        final StringBuilder accumulated = new StringBuilder();
        final AtomicBoolean streamedAnyDelta = new AtomicBoolean(false);
        volatile String lastStage = "";
        volatile String finalHostId = "";
        volatile String finalSessionId = "";
        volatile String finalReply = "";
        volatile String error = "";
        volatile boolean ok = false;
        volatile boolean ackReceived = false;
        volatile boolean reconnecting = false;
        volatile long disconnectedAtMs = 0L;
        volatile ScheduledFuture<?> graceFuture;

        final String expectedHost;
        final String expectedSession;
        volatile MobileDeliveryReceipt receipt;

        PendingSendTurn(String requestId, String actorLabel, String hostId, String sessionId) {
            this.expectedHost = clean(hostId);
            this.expectedSession = clean(sessionId);
            this.requestId = requestId;
            this.actorLabel = actorLabel;
        }

        void cancelGraceTimer() {
            ScheduledFuture<?> f = graceFuture;
            graceFuture = null;
            if (f != null) {
                f.cancel(false);
            }
        }
    }

    private static final class PendingDecisionTurn {
        final String requestId;
        final CountDownLatch latch = new CountDownLatch(1);
        volatile ExoRemoteClient.EngineApprovalResult result;

        PendingDecisionTurn(String requestId) {
            this.requestId = requestId;
        }
    }

    private static final class PendingControlTurn {
        final String requestId;
        final String action;
        final CountDownLatch latch = new CountDownLatch(1);
        volatile ControlActionResult result;

        PendingControlTurn(String requestId, String action) {
            this.requestId = requestId;
            this.action = action;
        }
    }

    private static final ScheduledExecutorService GRACE_SCHEDULER = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sm-stream-grace");
        t.setDaemon(true);
        return t;
    });

    /**
     * 可独立实例化与纯 JVM 单测的全双工总装引擎。
     */
    public static final class Engine {
        private final FallbackPollerController fallbackPoller;
        private final StreamClientFactory clientFactory;
        private final UiObserver observer;
        private final Object lock = new Object();

        private final ConcurrentHashMap<String, PendingSendTurn> pendingSends = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<String, PendingDecisionTurn> pendingDecisions = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<String, PendingControlTurn> pendingControls = new ConcurrentHashMap<>();
        private final ConcurrentHashMap<String, Set<String>> knownDecisionIdsByHost = new ConcurrentHashMap<>();
        private final CopyOnWriteArrayList<RoomUpdateListener> roomUpdateListeners = new CopyOnWriteArrayList<>();
        private final CopyOnWriteArrayList<SessionUpdateListener> sessionUpdateListeners = new CopyOnWriteArrayList<>();
        private final CopyOnWriteArrayList<PreviewUpdateListener> previewUpdateListeners = new CopyOnWriteArrayList<>();
        private final CopyOnWriteArrayList<OrphanReplayListener> orphanReplayListeners = new CopyOnWriteArrayList<>();
        private final AtomicLong selectionGeneration = new AtomicLong(0L);

        private volatile ExoE2eeStreamClient activeClient;
        private volatile StreamEndpointSelection activeSelection;
        private volatile TransportMode transportMode = TransportMode.OFFLINE;
        private volatile MirrorSnapshot latestMirror;
        private volatile SafetyStateEvent latestSafetyState;
        private volatile HandoffReadyEvent latestHandoffReady;
        private volatile String lastDisconnectReason = "";
        private volatile boolean roomPushActiveOnConnection = false;
        private volatile boolean sessionPushActiveOnConnection = false;
        private volatile long reconnectGraceWindowMs = RECONNECT_GRACE_WINDOW_MS;

        public Engine(
                FallbackPollerController fallbackPoller,
                StreamClientFactory clientFactory,
                UiObserver observer
        ) {
            this.fallbackPoller = fallbackPoller != null ? fallbackPoller : new FallbackPollerController() {
                @Override public void setSuppressedByStream(boolean suppressed) {}
                @Override public void ensurePollerSynced() {}
                @Override public boolean isPollerRunning() { return false; }
            };
            this.clientFactory = clientFactory != null ? clientFactory
                    : (cfg, listener) -> new ExoE2eeStreamClient(cfg, listener);
            this.observer = observer != null ? observer : new UiObserver() {};
        }

        public void syncToSelection(StreamEndpointSelection selection) {
            if (selection == null || !selection.isValid()) {
                stopAndFallback(false);
                return;
            }
            ExoE2eeStreamClient oldClient = null;
            ExoE2eeStreamClient newClient;
            synchronized (lock) {
                if (activeClient != null
                        && !activeClient.isClosed()
                        && activeSelection != null
                        && activeSelection.signature().equals(selection.signature())) {
                    return;
                }
                oldClient = activeClient;
                activeClient = null;
                // The old listener is ignored after selection changes. Release its waiters now.
                if (oldClient != null) failAllPendingTurns("stream_endpoint_changed");
                if (activeSelection == null || !selection.hostId.equals(activeSelection.hostId)) latestMirror = null;
                activeSelection = selection;
                final long nextGeneration = selectionGeneration.incrementAndGet();
                if (transportMode != TransportMode.FULL_DUPLEX_WS) {
                    transportMode = fallbackPoller.isPollerRunning()
                            ? TransportMode.HTTP_POLLING_FALLBACK
                            : TransportMode.OFFLINE;
                }

                // A different connection starts with no transport resume id.
                ExoE2eeStreamClient.Config cfg = ExoE2eeStreamClient.Config.builder()
                        .baseUrl(selection.baseUrl)
                        .deviceId(selection.deviceId)
                        .keyId(selection.keyId)
                        .e2eeKeyB64(selection.e2eeKeyB64)
                        .bearerToken(selection.bearerToken)
                        .connectTimeoutMs(ExoHostProfileStore.CHANNEL_LAN.equals(selection.channel) ? 2_200 : ExoE2eeStreamClient.DEFAULT_CONNECT_TIMEOUT_MS)
                        .autoReconnect(true)
                        .build();
                newClient = clientFactory.create(cfg, createInternalListener(selection, nextGeneration));
                activeClient = newClient;
            }
            if (oldClient != null) {
                try { oldClient.close(); } catch (Throwable ignored) {}
            }
            // 启动 WS 握手前先允许 HTTP 轮询作为平滑托底，等 WS 真正 onConnected 成功后再暂停 HTTP 轮询！
            fallbackPoller.setSuppressedByStream(false);
            fallbackPoller.ensurePollerSynced();
            newClient.start();
        }

        public void notifyNetworkChanged(StreamEndpointSelection latestSelection) {
            if (latestSelection == null || !latestSelection.isValid()) {
                stopAndFallback(false);
                return;
            }
            ExoE2eeStreamClient clientToNudge = null;
            boolean endpointChanged = false;
            synchronized (lock) {
                if (activeSelection == null || !activeSelection.signature().equals(latestSelection.signature())) {
                    endpointChanged = true;
                } else {
                    clientToNudge = activeClient;
                }
            }
            if (endpointChanged || clientToNudge == null || clientToNudge.isClosed()) {
                syncToSelection(latestSelection);
            } else {
                clientToNudge.notifyNetworkChanged();
            }
        }

        public void stopAndFallback(boolean keepHttpFallback) {
            ExoE2eeStreamClient oldClient;
            synchronized (lock) {
                selectionGeneration.incrementAndGet();
                oldClient = activeClient;
                activeClient = null;
                activeSelection = null;
                latestMirror = null;
                roomPushActiveOnConnection = false;
                sessionPushActiveOnConnection = false;
                failAllPendingTurns("stream_stopped");
            }
            if (oldClient != null) {
                try { oldClient.close(); } catch (Throwable ignored) {}
            }
            if (keepHttpFallback) {
                fallbackPoller.setSuppressedByStream(false);
                fallbackPoller.ensurePollerSynced();
                updateTransportMode(TransportMode.HTTP_POLLING_FALLBACK, "");
            } else {
                fallbackPoller.setSuppressedByStream(false);
                updateTransportMode(TransportMode.OFFLINE, "");
            }
        }

        public boolean isConnected() {
            ExoE2eeStreamClient c = activeClient;
            return c != null && c.isConnected();
        }

        public void addRoomUpdateListener(RoomUpdateListener listener) {
            if (listener != null && !roomUpdateListeners.contains(listener)) {
                roomUpdateListeners.add(listener);
            }
        }

        public void removeRoomUpdateListener(RoomUpdateListener listener) {
            if (listener != null) roomUpdateListeners.remove(listener);
        }

        public void addSessionUpdateListener(SessionUpdateListener listener) {
            if (listener != null && !sessionUpdateListeners.contains(listener)) {
                sessionUpdateListeners.add(listener);
            }
        }

        public void removeSessionUpdateListener(SessionUpdateListener listener) {
            if (listener != null) sessionUpdateListeners.remove(listener);
        }

        public void addPreviewUpdateListener(PreviewUpdateListener listener) {
            if (listener != null && !previewUpdateListeners.contains(listener)) {
                previewUpdateListeners.add(listener);
            }
        }

        public void removePreviewUpdateListener(PreviewUpdateListener listener) {
            if (listener != null) previewUpdateListeners.remove(listener);
        }

        public void addOrphanReplayListener(OrphanReplayListener listener) {
            if (listener != null && !orphanReplayListeners.contains(listener)) {
                orphanReplayListeners.add(listener);
            }
        }

        public void removeOrphanReplayListener(OrphanReplayListener listener) {
            if (listener != null) orphanReplayListeners.remove(listener);
        }

        public boolean hasActiveRoomPush() {
            return isConnected() && roomPushActiveOnConnection;
        }

        public boolean hasActiveSessionPush() {
            return isConnected() && sessionPushActiveOnConnection;
        }

        public void setReconnectGraceWindowMs(long graceMs) {
            this.reconnectGraceWindowMs = Math.max(100L, graceMs);
        }

        public int getPendingSendCount() {
            return pendingSends.size();
        }

        public TransportMode getTransportMode() {
            if (isConnected()) return TransportMode.FULL_DUPLEX_WS;
            return transportMode;
        }

        public StreamEndpointSelection getActiveSelection() {
            return activeSelection;
        }

        public MirrorSnapshot getLatestMirror() {
            return latestMirror;
        }

        public SafetyStateEvent getLatestSafetyState() {
            return latestSafetyState;
        }

        public HandoffReadyEvent getLatestHandoffReady() {
            return latestHandoffReady;
        }

        private List<String> reconcileMirrorDecisionIds(
                String hostId,
                List<ExoRemoteClient.EngineQuestion> mirrorQuestions,
                List<String> explicitResolvedIds
        ) {
            String key = clean(hostId);
            Set<String> prevIds = knownDecisionIdsByHost.getOrDefault(key, Collections.emptySet());
            List<String> mergedResolved = computeMirrorResolvedIds(prevIds, mirrorQuestions, explicitResolvedIds);
            Set<String> nextIds = ConcurrentHashMap.newKeySet();
            if (mirrorQuestions != null) {
                for (ExoRemoteClient.EngineQuestion q : mirrorQuestions) {
                    if (q != null && !q.questionId.isEmpty()) nextIds.add(q.questionId);
                }
            }
            knownDecisionIdsByHost.put(key, nextIds);
            return mergedResolved;
        }

        private void trackIncrementalDecisionSync(
                String hostId,
                List<ExoRemoteClient.EngineQuestion> incomingQuestions,
                List<String> resolvedIds
        ) {
            String key = clean(hostId);
            Set<String> tracked = knownDecisionIdsByHost.computeIfAbsent(key, k -> ConcurrentHashMap.newKeySet());
            if (resolvedIds != null) {
                for (String rid : resolvedIds) {
                    String c = clean(rid);
                    if (!c.isEmpty()) tracked.remove(c);
                }
            }
            if (incomingQuestions != null) {
                for (ExoRemoteClient.EngineQuestion q : incomingQuestions) {
                    if (q != null && !q.questionId.isEmpty()) tracked.add(q.questionId);
                }
            }
        }

        public String getLastDisconnectReason() {
            return lastDisconnectReason;
        }

        public long getSelectionGeneration() {
            return selectionGeneration.get();
        }

        public boolean sendSessionAttach(String hostId, String sessionId, String workspaceDir, int tailLimit) {
            ExoE2eeStreamClient c = activeClient;
            if (c == null || !c.isConnected()) return false;
            String reqId = "att_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            return c.sendSessionAttach(reqId, hostId, sessionId, workspaceDir, tailLimit > 0 ? tailLimit : 40);
        }

        public StreamSendResult sendSessionMessageAndWait(
                String hostId,
                String sessionId,
                String workspaceDir,
                String text,
                String inputMode,
                JSONArray attachments,
                String actorLabel,
                long timeoutMs
        ) {
            return sendToComputer("", hostId, sessionId, workspaceDir, text, inputMode, attachments, actorLabel, timeoutMs);
        }

        private StreamSendResult sendToComputer(String computerId, String hostId, String sessionId, String workspaceDir,
                String text, String inputMode, JSONArray attachments, String actorLabel, long timeoutMs) {
            String reqId = "sreq_" + UUID.randomUUID().toString();
            PendingSendTurn turn = new PendingSendTurn(reqId, cleanHuman(actorLabel), hostId, sessionId);
            ExoE2eeStreamClient c;
            synchronized (lock) {
                c = activeClient;
                if (c == null || !c.isConnected() || (!clean(computerId).isEmpty()
                        && (activeSelection == null || !computerId.equals(activeSelection.hostId)))) {
                    return StreamSendResult.notSent("stream_not_connected_to_target");
                }
                pendingSends.put(reqId, turn);
            }

            boolean written = c.sendSessionMessage(
                    reqId, hostId, clean(sessionId), clean(workspaceDir), text, inputMode, attachments);
            if (!written) {
                pendingSends.remove(reqId);
                // A failed write may already have crossed the wire. Do not retry it on HTTP.
                return new StreamSendResult(true, false, true, reqId, hostId, sessionId, "", "stream_write_unknown", false);
            }

            long waitMs = timeoutMs > 0L ? timeoutMs : DEFAULT_SEND_TIMEOUT_MS;
            boolean finished = false;
            try {
                finished = turn.latch.await(waitMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                turn.cancelGraceTimer();
                pendingSends.remove(reqId, turn);
            }

            String accumulatedText;
            synchronized (turn.accumulated) {
                accumulatedText = turn.accumulated.toString().trim();
            }
            if (!finished || !turn.ackReceived) {
                // 帧已发往电脑但等待回执超时或中途断链：严禁上层静默走 HTTP 重发造成重复执行！
                String partialOrErr = !turn.error.isEmpty() ? turn.error : "stream_reply_timeout";
                return new StreamSendResult(
                        true, false, true, reqId,
                        turn.finalHostId, turn.finalSessionId,
                        accumulatedText, partialOrErr, turn.streamedAnyDelta.get());
            }
            String finalReply = !turn.finalReply.isEmpty() ? turn.finalReply : accumulatedText;
            return new StreamSendResult(
                    true, turn.ok, false, reqId,
                    turn.finalHostId, turn.finalSessionId,
                    finalReply, turn.error, turn.streamedAnyDelta.get(), turn.receipt);
        }

        /**
         * 通过全双工加密流提交待拍板决议（严格沿用 A1 权威五态门禁）；
         * 若 WS 未连接或写帧失败则返回 null，交由上层无缝降级到 HTTP submitEngineApproval。
         */
        public ExoRemoteClient.EngineApprovalResult resolveDecisionSync(
                String questionId,
                String choice,
                String note,
                String workspaceDir,
                long timeoutMs
        ) {
            return resolveDecisionSync(questionId, choice, note, workspaceDir, "", timeoutMs);
        }

        public ExoRemoteClient.EngineApprovalResult resolveDecisionSync(
                String questionId,
                String choice,
                String note,
                String workspaceDir,
                String seenArtifactVersion,
                long timeoutMs
        ) {
            String reqId = "dec_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            PendingDecisionTurn turn = new PendingDecisionTurn(reqId);
            ExoE2eeStreamClient c;
            synchronized (lock) {
                c = activeClient;
                if (c == null || !c.isConnected()) return null;
                pendingDecisions.put(reqId, turn);
            }

            String ws = clean(workspaceDir); // Global approvals have no workspace. Never substitute the active tab.
            boolean written = c.sendDecisionResolve(reqId, questionId, choice, note, ws, false, seenArtifactVersion);
            if (!written) {
                pendingDecisions.remove(reqId);
                return null;
            }
            long waitMs = timeoutMs > 0L ? timeoutMs : DEFAULT_DECISION_TIMEOUT_MS;
            try {
                turn.latch.await(waitMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                pendingDecisions.remove(reqId);
            }
            if (turn.result != null) {
                return turn.result;
            }
            return new ExoRemoteClient.EngineApprovalResult(
                    false, 0, "", "stream_decision_timeout", false, false, "error");
        }

        public ControlActionResult sendControlActionSync(String action, JSONObject payload, long timeoutMs) {
            String reqId = "ctl_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
            PendingControlTurn turn = new PendingControlTurn(reqId, clean(action));
            ExoE2eeStreamClient c;
            synchronized (lock) {
                c = activeClient;
                if (c == null || !c.isConnected()) return ControlActionResult.notSent(action, "stream_not_connected");
                pendingControls.put(reqId, turn);
            }
            boolean written = c.sendControlAction(reqId, action, payload != null ? payload : new JSONObject());
            if (!written) {
                pendingControls.remove(reqId);
                return ControlActionResult.notSent(action, "stream_write_failed");
            }
            long waitMs = timeoutMs > 0L ? timeoutMs : DEFAULT_CONTROL_TIMEOUT_MS;
            try {
                turn.latch.await(waitMs, TimeUnit.MILLISECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            } finally {
                pendingControls.remove(reqId);
            }
            if (turn.result != null) {
                return turn.result;
            }
            return new ControlActionResult(true, false, reqId, action, "", "stream_control_timeout", null);
        }

        private static List<ExoRemoteClient.EngineQuestion> fromComputer(
                List<ExoRemoteClient.EngineQuestion> questions, StreamEndpointSelection selection) {
            List<ExoRemoteClient.EngineQuestion> scoped = new ArrayList<>();
            for (ExoRemoteClient.EngineQuestion q : questions) scoped.add(q.withSourceHost(selection.hostId, selection.hostName));
            return scoped;
        }

        private ExoE2eeStreamClient.StreamListener createInternalListener(
                final StreamEndpointSelection sel, final long generation) {
            return new ExoE2eeStreamClient.StreamListener() {
                private boolean isCurrentSelection() {
                    return selectionGeneration.get() == generation && activeSelection == sel;
                }

                @Override
                public void onConnected(ExoE2eeStreamClient.HandshakeInfo info) {
                    if (!isCurrentSelection()) return;
                    lastDisconnectReason = "";
                    // 重连恢复后取消断连宽限计时器，保留 in-flight pendingSends 等待 RingBuffer 重放补帧
                    synchronized (lock) {
                        for (PendingSendTurn t : pendingSends.values()) {
                            t.reconnecting = false;
                            t.cancelGraceTimer();
                        }
                    }
                    // 关键省电与去重纪律：全双工 WS 真正握手成功后立刻暂停 HTTP 长轮询！
                    fallbackPoller.setSuppressedByStream(true);
                    updateTransportMode(TransportMode.FULL_DUPLEX_WS, sel.channel);

                    // 握手成功立即请求一次 session.mirror 拉取宿主、会话、工作区、蓝图与未决拍板
                    ExplicitTarget target = explicitTarget();
                    if (target != null && target.matches(sel.hostId, "auto")) {
                        sendSessionAttach(target.hostId, target.sessionId, target.workspaceDir, 40);
                    } else {
                        sendSessionAttach("auto", "", "", 40);
                    }
                }

                @Override
                public void onDisconnected(String reason, Throwable error) {
                    if (!isCurrentSelection()) return;
                    lastDisconnectReason = clean(reason);
                    roomPushActiveOnConnection = false;
                    sessionPushActiveOnConnection = false;
                    // 关键容错降级纪律：WS 断开立刻解除抑制，无缝唤醒 HTTP 长轮询托底！
                    fallbackPoller.setSuppressedByStream(false);
                    fallbackPoller.ensurePollerSynced();
                    synchronized (lock) {
                        if (!isCurrentSelection()) return;
                        // 断连瞬间不再清光 pendingSends：标记为 reconnecting 并保留宽限窗口等待重连补帧；
                        // 审批与控制帧保持快速失败释放以走 HTTP 兜底。
                        markPendingSendsReconnectingLocked("stream_disconnected:" + lastDisconnectReason);
                        failPendingDecisionsAndControlsLocked("stream_disconnected:" + lastDisconnectReason);
                    }
                    TransportMode nextMode = fallbackPoller.isPollerRunning()
                            ? TransportMode.HTTP_POLLING_FALLBACK
                            : TransportMode.OFFLINE;
                    updateTransportMode(nextMode, sel.channel);
                }

                @Override
                public void onConnectAttemptFailed(int attempt, String reason, Throwable error) {
                    if (!isCurrentSelection()) return;
                    lastDisconnectReason = clean(reason);
                    // 首次/后续 WS 升级失败（如校园网 AP 隔离死链 LAN 或拔掉 USB 线）：
                    // LAN 首次失败即触发短周期熔断并立刻切远程中转，绝不再硬等 18 秒！
                    fallbackPoller.setSuppressedByStream(false);
                    fallbackPoller.ensurePollerSynced();
                    TransportMode nextMode = fallbackPoller.isPollerRunning()
                            ? TransportMode.HTTP_POLLING_FALLBACK
                            : TransportMode.OFFLINE;
                    updateTransportMode(nextMode, sel.channel);
                    if (ExoHostProfileStore.CHANNEL_LAN.equals(sel.channel)
                            || (attempt >= 2 && ExoHostProfileStore.CHANNEL_USB.equals(sel.channel))) {
                        fallbackPoller.onStreamEndpointFailed(sel, attempt);
                    }
                }

                @Override
                public void onResyncRequired(long earliestSeq, long latestSeq, JSONObject rawFrame) {
                    if (!isCurrentSelection()) return;
                    sendSessionAttach("auto", "", "", 40);
                }

                @Override
                public void onSessionMirror(String sessionId, JSONObject frame) {
                    if (!isCurrentSelection()) return;
                    MirrorSnapshot snap = parseMirrorSnapshot(frame);
                    latestMirror = snap;
                    if (frame != null) {
                        JSONObject caps = frame.optJSONObject("capabilities");
                        if (frame.optBoolean("roomPushSupported", false)
                                || (caps != null && caps.optBoolean("roomPush", false))) {
                            roomPushActiveOnConnection = true;
                        }
                        if (frame.optBoolean("sessionPushSupported", false)
                                || (caps != null && caps.optBoolean("sessionPush", false))) {
                            sessionPushActiveOnConnection = true;
                        }
                        JSONObject safetyObj = frame.optJSONObject("safety");
                        if (safetyObj != null && safetyObj.has("halted")) {
                            boolean halted = safetyObj.optBoolean("halted", false);
                            SafetyStateEvent prevSafety = latestSafetyState;
                            if (prevSafety == null || prevSafety.halted != halted) {
                                SafetyStateEvent mirrorSafety = new SafetyStateEvent(
                                        halted,
                                        halted ? "safety.stopped" : "safety.resumed",
                                        safetyObj.optString("reason", ""),
                                        "",
                                        System.currentTimeMillis());
                                latestSafetyState = mirrorSafety;
                                if (halted || prevSafety != null) {
                                    safeCall(() -> observer.onSafetyStateChanged(mirrorSafety));
                                }
                            }
                        }
                    }
                    safeCall(() -> observer.onMirrorUpdated(snap));
                    List<String> resolvedIds = reconcileMirrorDecisionIds(
                            sel.hostId, snap.questions, snap.resolvedIds);
                    if (!snap.questions.isEmpty() || !resolvedIds.isEmpty()) {
                        safeCall(() -> observer.onDecisionSyncReceived(fromComputer(snap.questions, sel), resolvedIds));
                    }
                }

                @Override
                public void onSessionDelta(String sessionId, JSONObject frame) {
                    if (!isCurrentSelection() || frame == null) return;
                    String reqId = clean(frame.optString("requestId", ""));
                    // A broadcast cannot identify a turn, even if only one sender is waiting.
                    if (reqId.isEmpty()) return;
                    PendingSendTurn turn = pendingSends.get(reqId);
                    if (turn != null) {
                        String host = clean(frame.optString("hostId", ""));
                        String sid = clean(sessionId);
                        if (!turn.expectedHost.isEmpty() && !"auto".equals(turn.expectedHost)
                                && !host.isEmpty() && !turn.expectedHost.equals(host)) return;
                        if (!turn.expectedSession.isEmpty() && !sid.isEmpty()
                                && !turn.expectedSession.equals(sid)) return;
                    }

                    String deltaText = extractDeltaText(frame);
                    String stageNote = extractDeltaStageNote(frame);
                    JSONObject artifact = frame.optJSONObject("artifact");
                    if (artifact == null) artifact = frame.optJSONObject("card");
                    if (artifact == null) {
                        JSONArray artArr = frame.optJSONArray("artifacts");
                        if (artArr != null && artArr.length() > 0) {
                            artifact = artArr.optJSONObject(0);
                        }
                    }

                    String accumulatedNow;
                    String actorLabel = sel.hostName.isEmpty() ? "电脑外骨骼" : sel.hostName;
                    if (turn != null) {
                        if (!turn.actorLabel.isEmpty()) actorLabel = turn.actorLabel;
                        if (!stageNote.isEmpty()) turn.lastStage = stageNote;
                        synchronized (turn.accumulated) {
                            if (!deltaText.isEmpty()) {
                                if (frame.optBoolean("replace", false)) {
                                    turn.accumulated.setLength(0);
                                }
                                turn.accumulated.append(deltaText);
                                turn.streamedAnyDelta.set(true);
                            }
                            accumulatedNow = turn.accumulated.toString();
                        }
                    } else {
                        accumulatedNow = deltaText;
                    }

                    final String fReqId = reqId;
                    final String fActor = actorLabel;
                    final String fAcc = accumulatedNow;
                    final String fStage = stageNote;
                    final JSONObject fArt = artifact;
                    if (turn == null && (!deltaText.isEmpty() || !stageNote.isEmpty())) {
                        String host = clean(frame.optString("hostId", ""));
                        String sid = clean(sessionId);
                        for (OrphanReplayListener l : orphanReplayListeners) {
                            safeCall(() -> l.onOrphanSessionDelta(fReqId, host, sid, deltaText, fStage, frame));
                        }
                    }
                    if (!fAcc.isEmpty() || !fStage.isEmpty() || fArt != null) {
                        safeCall(() -> observer.onAssistantDelta(fReqId, fActor, fAcc, fStage, fArt));
                    }
                }

                @Override
                public void onSessionSendAck(JSONObject frame) {
                    if (!isCurrentSelection() || frame == null) return;
                    String reqId = clean(frame.optString("requestId", ""));
                    PendingSendTurn turn = !reqId.isEmpty() ? pendingSends.get(reqId) : null;
                    String actorLabel = sel.hostName.isEmpty() ? "电脑外骨骼" : sel.hostName;
                    if (turn == null) {
                        // 超出宽限或迟到的补帧 ack 绝不静默丢弃：交由 OrphanReplayListener 与 observer 落盘刷新
                        String hostId = clean(frame.optString("hostId", ""));
                        String sid = clean(frame.optString("sessionId", frame.optString("conversationId", "")));
                        MobileDeliveryReceipt orphanReceipt = new MobileDeliveryReceipt(frame, hostId, sid);
                        boolean accepted = frame.optBoolean("ok", false);
                        boolean ok = accepted && orphanReceipt.validationError.isEmpty();
                        String reply = cleanHuman(ok ? orphanReceipt.displayText(frame.optString("reply", "")) : "");
                        String err = clean(accepted ? orphanReceipt.validationError : frame.optString("error", "电脑未确认投递"));
                        String delId = orphanReceipt.deliveryId;
                        for (OrphanReplayListener l : orphanReplayListeners) {
                            safeCall(() -> l.onOrphanSessionSendAck(reqId, hostId, sid, delId, ok, reply, err, frame));
                        }
                        if (!reqId.isEmpty() && (!reply.isEmpty() || !ok)) {
                            final String fActor = actorLabel;
                            safeCall(() -> observer.onAssistantDone(reqId, fActor, reply, ok, err));
                        }
                        return;
                    }
                    turn.reconnecting = false;
                    turn.cancelGraceTimer();
                    MobileDeliveryReceipt receipt = new MobileDeliveryReceipt(frame, turn.expectedHost, turn.expectedSession);
                    turn.receipt = receipt;
                    boolean accepted = frame.optBoolean("ok", false);
                    boolean ok = accepted && receipt.validationError.isEmpty();
                    String reply = ok ? receipt.displayText(frame.optString("reply", "")) : "";
                    String err = accepted ? receipt.validationError : frame.optString("error", "电脑未确认投递");
                    String hostId = frame.optString("hostId", "");
                    String sid = frame.optString("sessionId", "");

                    String finalText = cleanHuman(reply);
                    if (!turn.actorLabel.isEmpty()) actorLabel = turn.actorLabel;
                    turn.ok = ok;
                    turn.ackReceived = true;
                    turn.finalHostId = clean(hostId);
                    turn.finalSessionId = clean(sid);
                    turn.error = clean(err);
                    synchronized (turn.accumulated) {
                        if (finalText.isEmpty()) {
                            finalText = turn.accumulated.toString().trim();
                        }
                    }
                    turn.finalReply = finalText;
                    final String fActor = actorLabel;
                    final String fText = finalText;
                    if (ok && receipt.queued) {
                        // A queue-only acknowledgement may be the first and only frame.
                        safeCall(() -> observer.onAssistantDelta(reqId, fActor, fText, "投递回执", null));
                    }
                    safeCall(() -> observer.onAssistantDone(reqId, fActor, fText, ok, clean(err)));
                    turn.latch.countDown();
                }

                private void handleDecisionOrCrossEventFrame(String explicitType, JSONObject frame) {
                    if (!isCurrentSelection() || frame == null) return;
                    String rawType = !clean(explicitType).isEmpty()
                            ? clean(explicitType).toLowerCase(Locale.ROOT)
                            : clean(frame.optString("type", "")).toLowerCase(Locale.ROOT);
                    JSONObject dataObj = frame.optJSONObject("data");
                    String nestedEvent = firstNonEmpty(
                            frame.optString("eventName", ""),
                            frame.optString("action", ""),
                            dataObj != null ? dataObj.optString("eventName", "") : "",
                            dataObj != null ? dataObj.optString("action", "") : "").toLowerCase(Locale.ROOT);
                    String frameType = ("decision.sync".equals(rawType) && !nestedEvent.isEmpty())
                            ? nestedEvent
                            : rawType;
                    if ("room.updated".equals(frameType)
                            || "room.message".equals(frameType)
                            || "room.needs_human".equals(frameType)) {
                        String ws = firstNonEmpty(
                                frame.optString("workspaceDir", ""),
                                frame.optString("roomId", ""),
                                frame.optString("groupId", ""),
                                dataObj != null ? dataObj.optString("workspaceDir", "") : "",
                                dataObj != null ? dataObj.optString("roomId", "") : "");
                        long roomSeq = Math.max(0L, frame.optLong("roomSeq",
                                frame.optLong("seq", frame.optLong("latestSeq",
                                        dataObj != null ? dataObj.optLong("roomSeq", dataObj.optLong("seq", 0L)) : 0L))));
                        String messageId = firstNonEmpty(
                                frame.optString("messageId", ""),
                                frame.optString("msgId", ""),
                                frame.optString("id", ""),
                                dataObj != null ? dataObj.optString("messageId", "") : "");
                        String reason = firstNonEmpty(
                                frame.optString("reason", ""),
                                frame.optString("action", ""),
                                dataObj != null ? dataObj.optString("reason", "") : "",
                                frameType);
                        roomPushActiveOnConnection = true;
                        for (RoomUpdateListener l : roomUpdateListeners) {
                            safeCall(() -> l.onRoomUpdated(ws, roomSeq, messageId, reason));
                        }
                        return;
                    }
                    if ("session.updated".equals(frameType)
                            || "session.reply_ready".equals(frameType)
                            || "session.reply".equals(frameType)
                            || "session.message_sent".equals(frameType)
                            || "session.message_injected".equals(frameType)
                            || "session.delivery_acked".equals(frameType)
                            || "session.message_queued".equals(frameType)
                            || "web_ai.message_replied".equals(frameType)) {
                        String hId = firstNonEmpty(
                                frame.optString("hostId", ""),
                                frame.optString("targetHostId", ""),
                                frame.optString("host", ""),
                                dataObj != null ? dataObj.optString("hostId", "") : "");
                        String sId = firstNonEmpty(
                                frame.optString("sessionId", ""),
                                frame.optString("conversationId", ""),
                                dataObj != null ? dataObj.optString("sessionId", "") : "",
                                dataObj != null ? dataObj.optString("conversationId", "") : "");
                        String delId = firstNonEmpty(
                                frame.optString("deliveryId", ""),
                                dataObj != null ? dataObj.optString("deliveryId", "") : "");
                        String reqId = firstNonEmpty(
                                frame.optString("requestId", ""),
                                frame.optString("clientRequestId", ""),
                                dataObj != null ? dataObj.optString("requestId", "") : "",
                                dataObj != null ? dataObj.optString("clientRequestId", "") : "");
                        String state = firstNonEmpty(
                                frame.optString("state", ""),
                                frame.optString("status", ""),
                                frame.optString("deliveryStatus", ""),
                                dataObj != null ? dataObj.optString("state", "") : "",
                                dataObj != null ? dataObj.optString("status", "") : "");
                        if (state.isEmpty()) {
                            if ("session.reply_ready".equals(frameType)) state = "replied";
                            else if ("session.message_queued".equals(frameType)) state = "queued";
                            else if ("session.message_sent".equals(frameType)) state = "delivered";
                        }
                        sessionPushActiveOnConnection = true;
                        final String finalState = state;
                        for (SessionUpdateListener l : sessionUpdateListeners) {
                            safeCall(() -> l.onSessionUpdated(hId, sId, delId, reqId, finalState));
                        }
                        return;
                    }
                    if ("preview.updated".equals(frameType)
                            || "preview.registered".equals(frameType)
                            || "preview.switched".equals(frameType)) {
                        String ws = firstNonEmpty(
                                frame.optString("workspaceDir", ""),
                                frame.optString("workspace", ""),
                                frame.optString("projectDir", ""),
                                dataObj != null ? dataObj.optString("workspaceDir", "") : "",
                                dataObj != null ? dataObj.optString("workspace", "") : "");
                        String verId = firstNonEmpty(
                                frame.optString("versionId", ""),
                                frame.optString("previewId", ""),
                                frame.optString("id", ""),
                                dataObj != null ? dataObj.optString("versionId", "") : "",
                                dataObj != null ? dataObj.optString("previewId", "") : "",
                                dataObj != null ? dataObj.optString("id", "") : "");
                        String lbl = firstNonEmpty(
                                frame.optString("label", ""),
                                frame.optString("title", ""),
                                frame.optString("name", ""),
                                dataObj != null ? dataObj.optString("label", "") : "",
                                dataObj != null ? dataObj.optString("title", "") : "",
                                dataObj != null ? dataObj.optString("name", "") : "");
                        String kind = firstNonEmpty(
                                frame.optString("kind", ""),
                                frame.optString("previewKind", ""),
                                dataObj != null ? dataObj.optString("kind", "") : "",
                                dataObj != null ? dataObj.optString("previewKind", "") : "",
                                dataObj != null ? dataObj.optString("type", "") : "");
                        for (PreviewUpdateListener l : previewUpdateListeners) {
                            safeCall(() -> l.onPreviewUpdated(ws, verId, lbl, kind));
                        }
                        return;
                    }
                    SafetyStateEvent safetyEv = parseSafetyEvent(frame);
                    if (safetyEv != null) {
                        latestSafetyState = safetyEv;
                        safeCall(() -> observer.onSafetyStateChanged(safetyEv));
                        return;
                    }
                    HandoffReadyEvent handoffEv = parseHandoffReadyEvent(frame);
                    if (handoffEv != null) {
                        latestHandoffReady = handoffEv;
                        safeCall(() -> observer.onHandoffReadyReceived(handoffEv));
                        return;
                    }
                    List<ExoRemoteClient.EngineQuestion> questions = parseDecisionSyncQuestions(frame);
                    List<String> resolvedIds = parseDecisionSyncResolvedIds(frame);
                    if (!questions.isEmpty() || !resolvedIds.isEmpty()) {
                        trackIncrementalDecisionSync(sel.hostId, questions, resolvedIds);
                        safeCall(() -> observer.onDecisionSyncReceived(fromComputer(questions, sel), resolvedIds));
                    }
                }

                @Override
                public void onDecisionSync(JSONObject frame) {
                    handleDecisionOrCrossEventFrame("decision.sync", frame);
                }

                @Override
                public void onUnhandledFrame(String type, JSONObject frame) {
                    handleDecisionOrCrossEventFrame(type, frame);
                }

                @Override
                public void onDecisionResolveAck(JSONObject frame) {
                    if (!isCurrentSelection() || frame == null) return;
                    String reqId = clean(frame.optString("requestId", ""));
                    ExoRemoteClient.EngineApprovalResult parsed = parseDecisionResolveAck(frame);
                    PendingDecisionTurn turn = !reqId.isEmpty() ? pendingDecisions.get(reqId) : null;
                    if (turn != null) {
                        turn.result = parsed;
                        turn.latch.countDown();
                    }
                }

                @Override
                public void onControlAck(JSONObject frame) {
                    if (!isCurrentSelection() || frame == null) return;
                    String reqId = clean(frame.optString("requestId", ""));
                    String action = clean(frame.optString("action", ""));
                    boolean ok = frame.optBoolean("ok", true);
                    String err = clean(frame.optString("error", ""));
                    JSONObject resObj = frame.optJSONObject("result");
                    String msg = "";
                    if (resObj != null) {
                        msg = firstNonEmpty(
                                resObj.optString("message", ""),
                                resObj.optString("summary", ""),
                                resObj.optString("detail", ""));
                    }
                    if (msg.isEmpty() && ok) {
                        msg = formatDefaultControlSuccessMessage(action);
                    }
                    ControlActionResult ackRes = new ControlActionResult(true, ok, reqId, action, msg, err, resObj);
                    PendingControlTurn turn = !reqId.isEmpty() ? pendingControls.get(reqId) : null;
                    safeCall(() -> observer.onControlAckReceived(ackRes));
                    if (turn != null) {
                        turn.result = ackRes;
                        turn.latch.countDown();
                    }
                    if (ok && (ACTION_SWITCH_WORKSPACE.equals(action)
                            || ACTION_BLUEPRINT_ADOPT.equals(action)
                            || ACTION_BLUEPRINT_DISCARD.equals(action)
                            || ACTION_UNDO_SNAPSHOT.equals(action))) {
                        sendSessionAttach("auto", "", "", 40);
                    }
                }

                @Override
                public void onStreamError(String code, String error, String requestId, JSONObject rawFrame) {
                    if (!isCurrentSelection()) return;
                    if (!clean(requestId).isEmpty()) {
                        PendingSendTurn sendTurn = pendingSends.get(clean(requestId));
                        if (sendTurn != null) {
                            sendTurn.ok = false;
                            sendTurn.ackReceived = true;
                            sendTurn.error = !clean(error).isEmpty() ? clean(error) : clean(code);
                            sendTurn.latch.countDown();
                        }
                        PendingControlTurn ctlTurn = pendingControls.get(clean(requestId));
                        if (ctlTurn != null) {
                            ctlTurn.result = new ControlActionResult(
                                    true, false, clean(requestId), ctlTurn.action, "",
                                    !clean(error).isEmpty() ? clean(error) : clean(code), rawFrame);
                            ctlTurn.latch.countDown();
                        }
                    }
                }
            };
        }

        private void updateTransportMode(TransportMode next, String channelUsed) {
            this.transportMode = next != null ? next : TransportMode.OFFLINE;
            boolean fullDuplex = this.transportMode == TransportMode.FULL_DUPLEX_WS;
            safeCall(() -> observer.onTransportModeChanged(this.transportMode, clean(channelUsed), fullDuplex));
        }

        private void markPendingSendsReconnectingLocked(String reason) {
            long now = System.currentTimeMillis();
            long graceMs = reconnectGraceWindowMs;
            for (PendingSendTurn t : pendingSends.values()) {
                if (t.ackReceived || t.reconnecting) continue;
                t.reconnecting = true;
                t.disconnectedAtMs = now;
                t.cancelGraceTimer();
                t.graceFuture = GRACE_SCHEDULER.schedule(() -> {
                    if (!t.ackReceived && t.reconnecting) {
                        t.error = reason + "_grace_expired";
                        t.latch.countDown();
                    }
                }, graceMs, TimeUnit.MILLISECONDS);
            }
        }

        private void failPendingDecisionsAndControlsLocked(String reason) {
            for (PendingDecisionTurn t : pendingDecisions.values()) {
                if (t.result == null) {
                    t.result = new ExoRemoteClient.EngineApprovalResult(
                            false, 0, "", reason, false, false, "error");
                    t.latch.countDown();
                }
            }
            for (PendingControlTurn t : pendingControls.values()) {
                if (t.result == null) {
                    t.result = new ControlActionResult(true, false, t.requestId, t.action, "", reason, null);
                    t.latch.countDown();
                }
            }
        }

        private void failAllPendingTurns(String reason) {
            for (PendingSendTurn t : pendingSends.values()) {
                t.reconnecting = false;
                t.cancelGraceTimer();
                if (!t.ackReceived) {
                    t.error = reason;
                    t.latch.countDown();
                }
            }
            failPendingDecisionsAndControlsLocked(reason);
        }
    }

    // ==================== 纯解析函数（纯 JVM 确定性可单测） ====================

    /**
     * 按 USB > 当前活跃端点 > 局域网 > 公网 frp > 远程 E2EE 优先级选择最适合建立全双工流的端点。
     * 硬门禁：必须具备有效 32 字节 E2EE 密钥与 keyId，绝不以明文方式尝试建连！
     */
    public static StreamEndpointSelection selectBestStreamEndpoint(
            ExoHostProfileStore.HostProfile host,
            boolean wifiOrHotspotActive,
            boolean usbDetected,
            String usbOriginUrl,
            String lastActiveEndpoint,
            String fallbackToken,
            String deviceId
    ) {
        return selectBestStreamEndpoint(
                host, wifiOrHotspotActive, usbDetected, usbOriginUrl,
                lastActiveEndpoint, fallbackToken, deviceId, false);
    }

    /**
     * 支持当前 Wi-Fi 短周期 LAN 熔断（lanCircuitOpen=true）的选路重载：
     * 一旦当前 Wi-Fi 下 LAN 触发熔断，立刻跳过失效 LAN（含 LAN 类型的 lastActiveEndpoint），
     * 直接首选已验证的公网/远程中转端点，不再回退死链 LAN 卡死。
     */
    public static StreamEndpointSelection selectBestStreamEndpoint(
            ExoHostProfileStore.HostProfile host,
            boolean wifiOrHotspotActive,
            boolean usbDetected,
            String usbOriginUrl,
            String lastActiveEndpoint,
            String fallbackToken,
            String deviceId,
            boolean lanCircuitOpen
    ) {
        if (host == null || !host.hasE2ee()) return null;
        String token = !host.token.isEmpty() ? host.token : clean(fallbackToken);
        if (token.isEmpty()) return null;

        // 1. USB 有线直连最高优先级
        String cleanUsb = host.usbUrl;
        if (cleanUsb.isEmpty() && ConfigManager.isUsbLoopbackUrl(usbOriginUrl)) cleanUsb = clean(usbOriginUrl);
        if (usbDetected && !cleanUsb.isEmpty()) {
            return new StreamEndpointSelection(
                    cleanUsb, ExoHostProfileStore.CHANNEL_USB, "usb",
                    host.hostId, host.hostName, host.keyId, host.e2eeKey, token, deviceId);
        }

        // 2. 已实测成功的当前活跃端点（拔掉 USB、离开 Wi-Fi 或当前 Wi-Fi 触发 LAN 熔断后必须严格丢弃失效本地端点，自动切往公网远程 E2EE）
        String activeEp = clean(lastActiveEndpoint);
        // A recently active endpoint can belong to a different paired computer.
        if (!activeEp.isEmpty() && (activeEp.equals(host.usbUrl) || host.lanUrls.contains(activeEp)
                || host.remoteUrls.contains(activeEp) || activeEp.equals(host.customFrpUrl))) {
            boolean isUsbEp = ConfigManager.isUsbLoopbackUrl(activeEp);
            boolean isLanEp = !isUsbEp && ExoRemoteClient.isRfc1918PrivateLanHost(activeEp);
            if (isUsbEp) {
                if (usbDetected) {
                    return new StreamEndpointSelection(
                            activeEp, ExoHostProfileStore.CHANNEL_USB, "usb",
                            host.hostId, host.hostName, host.keyId, host.e2eeKey, token, deviceId);
                }
            } else if (isLanEp) {
                if (wifiOrHotspotActive && !lanCircuitOpen) {
                    return new StreamEndpointSelection(
                            activeEp, ExoHostProfileStore.CHANNEL_LAN, "lan",
                            host.hostId, host.hostName, host.keyId, host.e2eeKey, token, deviceId);
                }
            } else {
                String lbl = (!host.customFrpUrl.isEmpty() && host.customFrpUrl.equals(activeEp))
                        || ExoE2eeCrypto.isFrpPublicEndpoint(activeEp) ? "frp" : "remote";
                return new StreamEndpointSelection(
                        activeEp, ExoHostProfileStore.CHANNEL_REMOTE, lbl,
                        host.hostId, host.hostName, host.keyId, host.e2eeKey, token, deviceId);
            }
        }

        // 3. 局域网 Wi-Fi / 个人热点直连（当前 Wi-Fi 已熔断 LAN 时直接跳过）
        if (wifiOrHotspotActive && !lanCircuitOpen && host.hasLan()) {
            return new StreamEndpointSelection(
                    host.primaryLanUrl(), ExoHostProfileStore.CHANNEL_LAN, "lan",
                    host.hostId, host.hostName, host.keyId, host.e2eeKey, token, deviceId);
        }

        // 4. 公网 frp 加密直连
        String frpUrl = host.primaryFrpUrl();
        if (!frpUrl.isEmpty()) {
            return new StreamEndpointSelection(
                    frpUrl, ExoHostProfileStore.CHANNEL_REMOTE, "frp",
                    host.hostId, host.hostName, host.keyId, host.e2eeKey, token, deviceId);
        }

        // 5. 其他远程 E2EE 端点
        String remoteUrl = host.primaryRemoteUrl();
        if (!remoteUrl.isEmpty()) {
            return new StreamEndpointSelection(
                    remoteUrl, ExoHostProfileStore.CHANNEL_REMOTE, "remote",
                    host.hostId, host.hostName, host.keyId, host.e2eeKey, token, deviceId);
        }

        return null;
    }

    /**
     * 严格按 A1 权威五态门禁解析 decision.resolve_ack：
     * 仅当顶层 ok==true 且内层 result 未返回 not_found/conflict/error/matched=false/resolved=false，
     * 并且明确权威生效时，才允许客户端移出本地待办卡。
     */
    public static ExoRemoteClient.EngineApprovalResult parseDecisionResolveAck(JSONObject frame) {
        if (frame == null) {
            return new ExoRemoteClient.EngineApprovalResult(false, 0, "", "empty_resolve_ack", false, false, "error");
        }
        boolean topOk = frame.optBoolean("ok", false);
        String topErr = clean(frame.optString("error", ""));
        JSONObject inner = frame.optJSONObject("result");
        JSONObject merged = new JSONObject();
        try {
            if (inner != null) {
                java.util.Iterator<String> keys = inner.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    merged.put(k, inner.opt(k));
                }
            }
            if (!merged.has("ok")) merged.put("ok", topOk);
            if (!topOk) merged.put("ok", false);
            if (!merged.has("status") && !clean(frame.optString("status", "")).isEmpty()) {
                merged.put("status", clean(frame.optString("status", "")));
            }
            if (!merged.has("matched") && frame.has("matched")) {
                merged.put("matched", frame.optBoolean("matched", false));
            }
            if (!merged.has("resolved") && frame.has("resolved")) {
                merged.put("resolved", frame.optBoolean("resolved", false));
            }
            if (!merged.has("httpStatus") && frame.has("httpStatus")) {
                merged.put("httpStatus", frame.optInt("httpStatus", 0));
            }
            if (!topErr.isEmpty() && merged.optString("error", "").trim().isEmpty()) {
                merged.put("error", topErr);
            }
        } catch (Throwable ignored) {}

        int status = merged.optInt("httpStatus", merged.optInt("statusCode", 0));
        String rawSt = clean(merged.optString("status", "")).toLowerCase(Locale.ROOT);
        if (status <= 0) {
            if ("not_found".equals(rawSt)) status = 404;
            else if ("conflict".equals(rawSt)) status = 409;
            else if (!topOk || "error".equals(rawSt)) status = 500;
            else status = 200;
        }
        boolean httpOk = topOk && status >= 200 && status < 300;
        ExoRemoteClient.EngineJsonResponse fakeResp = new ExoRemoteClient.EngineJsonResponse(
                httpOk, status, merged, ExoHostProfileStore.CHANNEL_REMOTE, "", true, topErr);
        return ExoRemoteClient.parseEngineApprovalResponse(fakeResp);
    }

    public static MirrorSnapshot parseMirrorSnapshot(JSONObject frame) {
        if (frame == null) {
            return new MirrorSnapshot("", "", "", "", "", "", 0,
                    Collections.emptyList(), Collections.emptyList(), Collections.emptyList(),
                    Collections.emptyList(), Collections.emptyList(), System.currentTimeMillis());
        }
        String hostId = clean(frame.optString("hostId", ""));
        String sessionId = clean(frame.optString("sessionId", ""));
        String workspaceDir = clean(frame.optString("workspaceDir", ""));
        String workspaceSummary = firstNonEmpty(
                frame.optString("workspaceSummary", ""),
                frame.optString("summary", ""));
        String title = cleanHuman(frame.optString("title", ""));
        String runState = clean(frame.optString("runState", ""));

        int draftCount = frame.optInt("blueprintDraftCount",
                frame.optInt("draftCount", -1));
        if (draftCount < 0) {
            JSONArray bpArr = frame.optJSONArray("blueprints");
            if (bpArr == null) bpArr = frame.optJSONArray("blueprintDrafts");
            draftCount = bpArr != null ? bpArr.length() : 0;
        }

        JSONArray hostsArr = frame.optJSONArray("hosts");
        if (hostsArr == null) hostsArr = frame.optJSONArray("onlineHosts");
        if (hostsArr == null) hostsArr = frame.optJSONArray("shells");
        List<ExoRemoteClient.AgentHostInfo> hosts = ExoRemoteClient.parseAgentHostsArray(hostsArr);

        List<SessionSummary> sessions = new ArrayList<>();
        Set<String> seenSessions = new LinkedHashSet<>();
        JSONArray sessArr = frame.optJSONArray("sessions");
        if (sessArr != null) {
            for (int i = 0; i < sessArr.length(); i++) {
                JSONObject o = sessArr.optJSONObject(i);
                if (o == null) continue;
                String rawSid = clean(o.optString("sessionId", ""));
                String rawId = clean(o.optString("id", ""));
                if (!rawSid.isEmpty() && !rawId.isEmpty() && !rawSid.equals(rawId)) continue;
                String sid = !rawSid.isEmpty() ? rawSid : rawId;
                if (sid.isEmpty() || "host_state".equals(o.optString("source"))) continue;
                String sHost = clean(o.optString("hostId", o.optString("host", "")));
                String sWs = clean(o.optString("workspaceDir", o.optString("workspace", "")));
                String dedupKey = sHost + "\n" + sWs + "\n" + sid;
                if (!seenSessions.add(dedupKey)) continue;
                String sUpdatedAt = extractSessionTime(o);
                sessions.add(new SessionSummary(
                        sid,
                        sHost,
                        firstNonEmpty(o.optString("title", ""), o.optString("name", "")),
                        sWs,
                        o.optString("runState", o.optString("status", "")),
                        sUpdatedAt,
                        o.optString("projectName", o.optString("project", "")),
                        o.optString("summary", o.optString("preview", ""))));
            }
        }
        sessions = sortSessions(sessions);

        List<WorkspaceSummary> workspaces = new ArrayList<>();
        JSONArray wsArr = frame.optJSONArray("workspaces");
        if (wsArr == null) wsArr = frame.optJSONArray("workspaceList");
        if (wsArr != null) {
            for (int i = 0; i < wsArr.length(); i++) {
                Object raw = wsArr.opt(i);
                if (raw instanceof JSONObject) {
                    JSONObject o = (JSONObject) raw;
                    String dir = firstNonEmpty(o.optString("workspaceDir", ""), o.optString("dir", ""), o.optString("path", ""));
                    if (dir.isEmpty()) continue;
                    boolean isActive = o.optBoolean("active", !workspaceDir.isEmpty() && workspaceDir.equals(dir));
                    workspaces.add(new WorkspaceSummary(
                            dir,
                            firstNonEmpty(o.optString("name", ""), o.optString("label", "")),
                            isActive,
                            o.optInt("blueprintDraftCount", o.optInt("draftCount", 0))));
                } else if (raw instanceof String && !((String) raw).trim().isEmpty()) {
                    String dir = ((String) raw).trim();
                    workspaces.add(new WorkspaceSummary(dir, "", !workspaceDir.isEmpty() && workspaceDir.equals(dir), 0));
                }
            }
        }

        List<ExoRemoteClient.EngineQuestion> questions = parseDecisionSyncQuestions(frame);
        List<String> resolvedIds = parseDecisionSyncResolvedIds(frame);

        List<MirrorMessage> messages = new ArrayList<>();
        JSONArray msgArr = frame.optJSONArray("messages");
        if (msgArr == null) msgArr = frame.optJSONArray("timeline");
        if (msgArr == null) msgArr = frame.optJSONArray("tail");
        if (msgArr != null) {
            for (int i = 0; i < msgArr.length(); i++) {
                JSONObject o = msgArr.optJSONObject(i);
                if (o == null) continue;
                String role = firstNonEmpty(o.optString("role", ""), o.optString("type", ""), "assistant");
                String txt = firstNonEmpty(o.optString("text", ""), o.optString("content", ""), o.optString("markdown", ""));
                if (txt.isEmpty()) continue;
                messages.add(new MirrorMessage(
                        role,
                        txt,
                        firstNonEmpty(o.optString("sender", ""), o.optString("actor", "")),
                        firstNonEmpty(o.optString("ts", ""), o.optString("createdAt", ""))));
            }
        }

        return new MirrorSnapshot(
                hostId, sessionId, workspaceDir, workspaceSummary, title, runState, draftCount,
                hosts, sessions, workspaces, questions, resolvedIds, messages, System.currentTimeMillis());
    }

    /**
     * 解析桌面端推送的急停/恢复事件（支持 decision.sync.action 与顶层帧 type）：
     * safety.emergency_stop / safety.stopped / safety.resumed / emergency_stop / emergency_resume。
     */
    public static SafetyStateEvent parseSafetyEvent(JSONObject frame) {
        if (frame == null) return null;
        String type = clean(frame.optString("type", "")).toLowerCase(Locale.ROOT);
        String action = clean(frame.optString("action", "")).toLowerCase(Locale.ROOT);
        String key = !action.isEmpty() ? action : type;
        boolean isStop = "safety.emergency_stop".equals(key)
                || "safety.stopped".equals(key)
                || "emergency_stop".equals(key)
                || "safety_stop".equals(key)
                || "safety.emergency_stop".equals(type)
                || "safety.stopped".equals(type);
        boolean isResume = "safety.resumed".equals(key)
                || "emergency_resume".equals(key)
                || "safety_resume".equals(key)
                || "safety.resumed".equals(type);
        if (!isStop && !isResume) return null;
        boolean halted = frame.has("halted") ? frame.optBoolean("halted", isStop) : isStop;
        String reason = firstNonEmpty(
                frame.optString("reason", ""),
                frame.optString("summary", ""),
                frame.optString("message", ""));
        String eventId = firstNonEmpty(
                frame.optString("eventId", ""),
                frame.optString("id", ""));
        return new SafetyStateEvent(halted, !action.isEmpty() ? action : type, reason, eventId, System.currentTimeMillis());
    }

    /**
     * 解析桌面端推送的交接就绪事件（即使无 questionId 也能按 action/handoffId 路由，绝不静默丢弃）：
     * handoff_ready / task.handoff_ready / handoff.ready。
     */
    public static HandoffReadyEvent parseHandoffReadyEvent(JSONObject frame) {
        if (frame == null) return null;
        String type = clean(frame.optString("type", "")).toLowerCase(Locale.ROOT);
        String action = clean(frame.optString("action", "")).toLowerCase(Locale.ROOT);
        boolean isHandoff = "handoff_ready".equals(action)
                || "task.handoff_ready".equals(action)
                || "handoff.ready".equals(action)
                || "handoff_ready".equals(type)
                || "task.handoff_ready".equals(type)
                || "handoff.ready".equals(type);
        if (!isHandoff) return null;
        String eventId = firstNonEmpty(frame.optString("eventId", ""), frame.optString("id", ""));
        String projectName = firstNonEmpty(
                frame.optString("projectName", ""),
                frame.optString("project", ""),
                frame.optString("title", ""));
        String summary = firstNonEmpty(
                frame.optString("summary", ""),
                frame.optString("detail", ""),
                frame.optString("message", ""));
        String workspaceDir = clean(frame.optString("workspaceDir", ""));
        String handoffId = firstNonEmpty(
                frame.optString("handoffId", ""),
                eventId,
                "handoff:" + (!projectName.isEmpty() ? projectName : (!summary.isEmpty() ? summary : "ready")));
        return new HandoffReadyEvent(handoffId, projectName, summary, workspaceDir, eventId, System.currentTimeMillis());
    }

    /**
     * 计算重连镜像 session.mirror 的已消解审批卡 ID 列表：
     * 合并服务端显式 resolvedIds 与「上次已知待决集合 - 最新镜像 pendingDecisions」差集，确保桌面已决旧卡在手机端立即消解。
     */
    public static List<String> computeMirrorResolvedIds(
            Collection<String> previouslyKnownIds,
            List<ExoRemoteClient.EngineQuestion> currentMirrorQuestions,
            List<String> explicitResolvedIds
    ) {
        Set<String> resolved = new LinkedHashSet<>();
        if (explicitResolvedIds != null) {
            for (String id : explicitResolvedIds) {
                String c = clean(id);
                if (!c.isEmpty()) resolved.add(c);
            }
        }
        Set<String> currentIds = new LinkedHashSet<>();
        if (currentMirrorQuestions != null) {
            for (ExoRemoteClient.EngineQuestion q : currentMirrorQuestions) {
                if (q != null && !q.questionId.isEmpty()) {
                    currentIds.add(q.questionId);
                }
            }
        }
        if (previouslyKnownIds != null) {
            for (String prevId : previouslyKnownIds) {
                String c = clean(prevId);
                if (!c.isEmpty() && !currentIds.contains(c)) {
                    resolved.add(c);
                }
            }
        }
        return new ArrayList<>(resolved);
    }

    public static List<ExoRemoteClient.EngineQuestion> parseDecisionSyncQuestions(JSONObject frame) {
        if (frame == null) return Collections.emptyList();
        if (parseSafetyEvent(frame) != null || parseHandoffReadyEvent(frame) != null) {
            return Collections.emptyList();
        }
        JSONArray arr = frame.optJSONArray("questions");
        if (arr == null) arr = frame.optJSONArray("pendingQuestions");
        if (arr == null) arr = frame.optJSONArray("pendingDecisions");
        List<ExoRemoteClient.EngineQuestion> out = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                ExoRemoteClient.EngineQuestion q = parseSingleQuestion(arr.optJSONObject(i));
                if (q != null) out.add(q);
            }
        }
        if (out.isEmpty()) {
            JSONObject single = frame.optJSONObject("question");
            if (single == null) single = frame.optJSONObject("approval");
            if (single != null) {
                ExoRemoteClient.EngineQuestion q = parseSingleQuestion(single);
                if (q != null) out.add(q);
            } else {
                String action = clean(frame.optString("action", "")).toLowerCase(Locale.ROOT);
                if (!"resolved".equals(action) && !"revoked".equals(action) && !"dismissed".equals(action)) {
                    ExoRemoteClient.EngineQuestion q = parseSingleQuestion(frame);
                    if (q != null) out.add(q);
                }
            }
        }
        return out;
    }

    public static List<String> parseDecisionSyncResolvedIds(JSONObject frame) {
        if (frame == null) return Collections.emptyList();
        Set<String> ids = new LinkedHashSet<>();
        JSONArray arr = frame.optJSONArray("resolvedIds");
        if (arr == null) arr = frame.optJSONArray("recentlyResolvedApprovals");
        if (arr == null) arr = frame.optJSONArray("resolvedApprovals");
        if (arr == null) arr = frame.optJSONArray("resolvedQuestionIds");
        if (arr != null) {
            for (String id : ExoRemoteClient.parseResolvedApprovalIds(arr)) {
                if (!id.isEmpty()) ids.add(id);
            }
        }
        String action = clean(frame.optString("action", "")).toLowerCase(Locale.ROOT);
        if ("resolved".equals(action) || "revoked".equals(action) || "dismissed".equals(action)) {
            String qid = firstNonEmpty(
                    frame.optString("questionId", ""),
                    frame.optString("approvalId", ""),
                    frame.optString("eventId", ""),
                    frame.optString("id", ""));
            if (!qid.isEmpty()) ids.add(qid);
        }
        return new ArrayList<>(ids);
    }

    private static ExoRemoteClient.EngineQuestion parseSingleQuestion(JSONObject o) {
        if (o == null) return null;
        String type = clean(o.optString("type", "")).toLowerCase(Locale.ROOT);
        String action = clean(o.optString("action", "")).toLowerCase(Locale.ROOT);
        boolean isRemoteApproval = "remote.approval".equals(type)
                || "remote.approval".equals(action)
                || "approval_requested".equals(action)
                || "approval.requested".equals(action);

        String topic = cleanHuman(firstNonEmpty(o.optString("topic", ""), o.optString("toolName", "")));
        String projectName = cleanHuman(firstNonEmpty(o.optString("projectName", ""), o.optString("project", "")));
        String goal = cleanHuman(o.optString("goal", ""));
        String changeSummary = cleanHuman(firstNonEmpty(o.optString("changeSummary", ""), o.optString("diffSummary", "")));
        String waitingImpact = cleanHuman(firstNonEmpty(o.optString("waitingImpact", ""), o.optString("impact", "")));

        String rawQuestion = cleanHuman(o.optString("question", ""));
        String rawTitle = cleanHuman(firstNonEmpty(
                o.optString("title", ""),
                topic,
                o.optString("summary", ""),
                rawQuestion,
                changeSummary));
        String rawDetail = cleanHuman(firstNonEmpty(
                o.optString("detail", ""),
                !rawQuestion.equals(rawTitle) ? rawQuestion : "",
                o.optString("reason", ""),
                o.optString("context", ""),
                o.optString("summary", "")));
        if (rawDetail.isEmpty()) {
            StringBuilder composed = new StringBuilder();
            if (!goal.isEmpty()) composed.append(goal);
            if (!changeSummary.isEmpty()) {
                if (composed.length() > 0) composed.append(" · ");
                composed.append(changeSummary);
            }
            if (!waitingImpact.isEmpty()) {
                if (composed.length() > 0) composed.append(" · ");
                composed.append(waitingImpact);
            }
            rawDetail = composed.toString().trim();
        }

        String qid = firstNonEmpty(
                o.optString("questionId", ""),
                o.optString("approvalId", ""),
                o.optString("eventId", ""),
                o.optString("handoffId", ""),
                o.optString("id", ""));
        if (qid.isEmpty() && isRemoteApproval && (!rawTitle.isEmpty() || !rawDetail.isEmpty())) {
            String seed = action + "|" + topic + "|" + projectName + "|" + rawTitle + "|" + rawDetail;
            qid = "remote-approval-" + Integer.toHexString(seed.hashCode());
        }
        if (qid.isEmpty() || (rawTitle.isEmpty() && rawDetail.isEmpty())) return null;

        String hostName = firstNonEmpty(o.optString("hostName", ""), o.optString("actor", ""), "电脑端");
        List<String> opts = new ArrayList<>();
        JSONArray oa = o.optJSONArray("options");
        if (oa != null) {
            for (int i = 0; i < oa.length(); i++) {
                Object raw = oa.opt(i);
                if (raw instanceof JSONObject) {
                    String lbl = firstNonEmpty(((JSONObject) raw).optString("label", ""),
                            ((JSONObject) raw).optString("title", ""),
                            ((JSONObject) raw).optString("id", ""));
                    if (!lbl.isEmpty()) opts.add(cleanHuman(lbl));
                } else if (raw != null && raw != JSONObject.NULL) {
                    String lbl = cleanHuman(String.valueOf(raw));
                    if (!lbl.isEmpty()) opts.add(lbl);
                }
            }
        }
        if (opts.isEmpty()) {
            opts.add("同意继续");
            opts.add("暂不执行");
        }
        String artVer = clean(o.optString("artifactVersion", ""));
        return new ExoRemoteClient.EngineQuestion(
                qid, rawTitle, rawDetail, cleanHuman(hostName),
                opts, artVer, "", o.optString("workspaceDir", ""),
                topic, projectName, goal, changeSummary, waitingImpact);
    }

    public static String extractDeltaText(JSONObject frame) {
        if (frame == null) return "";
        if ("stage".equals(frame.optString("kind", "")) || "done".equals(frame.optString("kind", ""))) return "";
        String raw = firstNonEmpty(
                frame.optString("delta", ""),
                frame.optString("chunk", ""),
                frame.optString("text", ""),
                frame.optString("content", ""));
        return cleanHuman(raw);
    }

    public static String extractDeltaStageNote(JSONObject frame) {
        if (frame == null) return "";
        String summary = firstNonEmpty(
                frame.optString("stageLabel", ""),
                frame.optString("summary", ""),
                frame.optString("step", ""));
        if (!summary.isEmpty()) return cleanHuman(summary);
        String stage = clean(frame.optString("stage", "")).toLowerCase(Locale.ROOT);
        if ("dispatched".equals(stage)) return "已派发至电脑宿主处理";
        if ("thinking".equals(stage) || "reasoning".equals(stage)) return "电脑宿主正在思考";
        if ("tool".equals(stage) || "executing".equals(stage)) return "电脑正在执行工具操作";
        if ("streaming".equals(stage) || "reply".equals(stage)) return "正在实时回传回答";
        if ("done".equals(stage) || "completed".equals(stage)) return "电脑处理已完成";
        return cleanHuman(stage);
    }

    public static JSONArray buildImageAttachmentsJson(String imageJpegB64) {
        String cleanB64 = clean(imageJpegB64);
        if (cleanB64.isEmpty()) return null;
        JSONArray arr = new JSONArray();
        try {
            JSONObject item = new JSONObject();
            item.put("type", "image");
            item.put("mimeType", "image/jpeg");
            item.put("name", "mobile_photo.jpg");
            item.put("dataB64", cleanB64);
            arr.put(item);
        } catch (Throwable ignored) {}
        return arr;
    }

    public static String formatDefaultControlSuccessMessage(String action) {
        String a = clean(action).toLowerCase(Locale.ROOT);
        if (ACTION_SWITCH_WORKSPACE.equals(a)) return "已切换电脑活跃工作区";
        if (ACTION_BLUEPRINT_ADOPT.equals(a)) return "已采纳蓝图草稿";
        if (ACTION_BLUEPRINT_DISCARD.equals(a)) return "已放弃蓝图草稿";
        if (ACTION_EMERGENCY_STOP.equals(a)) return "已向电脑发出急停指令";
        if (ACTION_EMERGENCY_RESUME.equals(a)) return "已恢复电脑执行状态";
        if (ACTION_UNDO_SNAPSHOT.equals(a)) return "已触发电脑安全快照撤回";
        if (ACTION_USB_IGNITE_BG_DISPLAY.equals(a)) return "已通过电脑 USB 点亮后台副屏";
        return "电脑控制指令已执行";
    }

    // ==================== Android 全局单例门面 ====================

    private static final Object SINGLETON_LOCK = new Object();
    private static volatile Engine sGlobalEngine;
    private static volatile Context sAppContext;
    private static final CopyOnWriteArrayList<RoomUpdateListener> GLOBAL_ROOM_LISTENERS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<SessionUpdateListener> GLOBAL_SESSION_LISTENERS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<PreviewUpdateListener> GLOBAL_PREVIEW_LISTENERS = new CopyOnWriteArrayList<>();
    private static final CopyOnWriteArrayList<OrphanReplayListener> GLOBAL_ORPHAN_LISTENERS = new CopyOnWriteArrayList<>();
    private static final ExecutorService DECISION_RESOLVE_EXECUTOR = Executors.newCachedThreadPool(r -> {
        Thread t = new Thread(r, "sm-decision-resolve");
        t.setDaemon(true);
        return t;
    });

    // 与被动镜像 sessionId 彻底隔离：仅在用户明确点选「继续电脑上的对话」时记录，默认发送一律为空，避免误把休眠旧会话送进排队
    static final class ExplicitTarget {
        final String computerId, hostId, sessionId, title, workspaceDir;
        ExplicitTarget(String pc, String host, String sid, String name, String workspace) {
            computerId = clean(pc);
            hostId = clean(host);
            sessionId = clean(sid);
            title = cleanHuman(name);
            workspaceDir = clean(workspace);
        }

        boolean matches(String pc, String host) {
            return (computerId.isEmpty() || computerId.equals(clean(pc)))
                    && (clean(host).isEmpty() || "auto".equals(host) || hostId.equals(clean(host)));
        }
    }

    private static volatile ExplicitTarget selectedTarget;
    static ExplicitTarget explicitTarget() { return selectedTarget; }

    public static void setExplicitTargetSession(String hostId, String sessionId, String title, String workspaceDir) {
        setExplicitTargetSession("", hostId, sessionId, title, workspaceDir);
    }

    public static void setExplicitTargetSession(String computerId, String hostId, String sessionId, String title, String workspaceDir) {
        selectedTarget = clean(sessionId).isEmpty() ? null : new ExplicitTarget(computerId, hostId, sessionId, title, workspaceDir);
    }

    public static void clearExplicitTargetSession() { selectedTarget = null; }

    public static String getExplicitTargetSessionId(String forHostId) {
        ExplicitTarget t = selectedTarget;
        return t != null && t.matches(t.computerId, forHostId) ? t.sessionId : "";
    }
    public static String getExplicitTargetSessionTitle() {
        ExplicitTarget t = selectedTarget;
        return t == null ? "" : t.title;
    }
    public static String getExplicitTargetWorkspaceDir() {
        ExplicitTarget t = selectedTarget;
        return t == null ? "" : t.workspaceDir;
    }

    private static Engine ensureGlobalEngine(Context ctx) {
        if (ctx != null) {
            sAppContext = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        }
        synchronized (SINGLETON_LOCK) {
            if (sGlobalEngine != null) return sGlobalEngine;
            FallbackPollerController pollerCtrl = new FallbackPollerController() {
                @Override
                public void setSuppressedByStream(boolean suppressed) {
                    RemoteRelayCommandPoller.setSuppressedByFullDuplexStream(sAppContext, suppressed);
                }

                @Override
                public void ensurePollerSynced() {
                    if (sAppContext != null) {
                        RemoteRelayCommandPoller.ensureSyncedWithHostState(sAppContext);
                    }
                }

                @Override
                public boolean isPollerRunning() {
                    return RemoteRelayCommandPoller.isActiveRunning();
                }

                @Override
                public void onStreamEndpointFailed(StreamEndpointSelection failedSelection, int attempt) {
                    Context app = sAppContext;
                    if (app == null || failedSelection == null) return;
                    if (ExoHostProfileStore.CHANNEL_USB.equals(failedSelection.channel)) {
                        ExoRemoteClient.clearUsbDirectCache();
                        ConfigManager.setEphemeralUsbHubUrl("");
                    } else if (ExoHostProfileStore.CHANNEL_LAN.equals(failedSelection.channel)) {
                        String netKey = ExoConnectionResilienceEngine.resolveCurrentNetworkKey(app);
                        ExoConnectionResilienceEngine.global().getLanBreaker().recordLanFailure(
                                netKey, System.currentTimeMillis(), "ws_lan_connect_failed");
                        ExoHostProfileStore.recordLanUrlFailureAndPrune(
                                app, failedSelection.hostId, failedSelection.baseUrl);
                    }
                    ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(app);
                    if (host == null || !host.hasE2ee()) return;
                    String remoteFallback = !host.primaryFrpUrl().isEmpty()
                            ? host.primaryFrpUrl() : host.primaryRemoteUrl();
                    if (!remoteFallback.isEmpty() && !remoteFallback.equals(failedSelection.baseUrl)) {
                        String token = !host.token.isEmpty() ? host.token : clean(ConfigManager.getHubToken(app));
                        if (!token.isEmpty()) {
                            String lbl = ExoE2eeCrypto.isFrpPublicEndpoint(remoteFallback) ? "frp" : "remote";
                            StreamEndpointSelection remoteSel = new StreamEndpointSelection(
                                    remoteFallback, ExoHostProfileStore.CHANNEL_REMOTE, lbl,
                                    host.hostId, host.hostName, host.keyId, host.e2eeKey, token,
                                    RemoteRelayCommandPoller.resolveStableDeviceId(app));
                            Engine eng = sGlobalEngine;
                            if (eng != null) {
                                eng.syncToSelection(remoteSel);
                            }
                        }
                    }
                }
            };
            StreamClientFactory factory = (cfg, listener) -> new ExoE2eeStreamClient(cfg, listener, sAppContext);
            UiObserver observer = new UiObserver() {
                @Override
                public void onTransportModeChanged(TransportMode mode, String channelUsed, boolean fullDuplex) {
                    CommandCoordinator.notifyStreamStateChanged(mode.name(), channelUsed, fullDuplex);
                }

                @Override
                public void onMirrorUpdated(MirrorSnapshot mirror) {
                    CommandCoordinator.notifyStreamMirrorUpdated(mirror);
                }

                @Override
                public void onAssistantDelta(
                        String requestId, String actorLabel, String accumulatedText, String stageNote, JSONObject artifact) {
                    CommandCoordinator.notifyStreamAssistantDelta(requestId, actorLabel, accumulatedText, stageNote, artifact);
                }

                @Override
                public void onAssistantDone(
                        String requestId, String actorLabel, String finalText, boolean ok, String error) {
                    CommandCoordinator.notifyStreamAssistantDone(requestId, actorLabel, finalText, ok, error);
                }

                @Override
                public void onDecisionSyncReceived(
                        List<ExoRemoteClient.EngineQuestion> questions, List<String> resolvedIds) {
                    if (sAppContext != null) {
                        CommandCoordinator.notifyRemoteDecisionPushDetailed(sAppContext, questions, resolvedIds);
                    }
                    if (resolvedIds != null && !resolvedIds.isEmpty()) {
                        CommandCoordinator.notifyStreamDecisionRevoked(resolvedIds);
                    }
                }

                @Override
                public void onControlAckReceived(ControlActionResult res) {
                    if (res != null) {
                        CommandCoordinator.notifyStreamControlAck(
                                res.action, res.ok, !res.message.isEmpty() ? res.message : res.error, res.result);
                    }
                }

                @Override
                public void onSafetyStateChanged(SafetyStateEvent event) {
                    if (event == null) return;
                    JSONObject raw = new JSONObject();
                    try {
                        raw.put("halted", event.halted);
                        raw.put("action", event.action);
                        if (!event.reason.isEmpty()) raw.put("reason", event.reason);
                        if (!event.eventId.isEmpty()) raw.put("eventId", event.eventId);
                    } catch (Throwable ignored) {}
                    String act = event.halted ? ACTION_EMERGENCY_STOP : ACTION_EMERGENCY_RESUME;
                    String msg = !event.reason.isEmpty()
                            ? event.reason
                            : (event.halted ? "电脑已进入急停保护状态" : "电脑已恢复运行");
                    CommandCoordinator.notifyStreamControlAck(act, true, msg, raw);
                }

                @Override
                public void onHandoffReadyReceived(HandoffReadyEvent event) {
                    if (event == null) return;
                    JSONObject raw = new JSONObject();
                    try {
                        raw.put("handoffId", event.handoffId);
                        if (!event.projectName.isEmpty()) raw.put("projectName", event.projectName);
                        if (!event.summary.isEmpty()) raw.put("summary", event.summary);
                        if (!event.workspaceDir.isEmpty()) raw.put("workspaceDir", event.workspaceDir);
                        if (!event.eventId.isEmpty()) raw.put("eventId", event.eventId);
                    } catch (Throwable ignored) {}
                    String msg = !event.summary.isEmpty()
                            ? event.summary
                            : (!event.projectName.isEmpty() ? (event.projectName + " 已生成交接摘要") : "电脑任务交接已就绪");
                    CommandCoordinator.notifyStreamControlAck("task.handoff_ready", true, msg, raw);
                }
            };
            sGlobalEngine = new Engine(pollerCtrl, factory, observer);
            sGlobalEngine.addRoomUpdateListener((ws, roomSeq, msgId, reason) -> {
                for (RoomUpdateListener l : GLOBAL_ROOM_LISTENERS) {
                    safeCall(() -> l.onRoomUpdated(ws, roomSeq, msgId, reason));
                }
            });
            sGlobalEngine.addSessionUpdateListener((hId, sId, delId, reqId, state) -> {
                for (SessionUpdateListener l : GLOBAL_SESSION_LISTENERS) {
                    safeCall(() -> l.onSessionUpdated(hId, sId, delId, reqId, state));
                }
            });
            sGlobalEngine.addPreviewUpdateListener((ws, verId, lbl, kind) -> {
                for (PreviewUpdateListener l : GLOBAL_PREVIEW_LISTENERS) {
                    safeCall(() -> l.onPreviewUpdated(ws, verId, lbl, kind));
                }
            });
            sGlobalEngine.addOrphanReplayListener(new OrphanReplayListener() {
                @Override
                public void onOrphanSessionDelta(
                        String requestId, String hostId, String sessionId,
                        String deltaText, String stageNote, JSONObject rawFrame) {
                    for (OrphanReplayListener l : GLOBAL_ORPHAN_LISTENERS) {
                        safeCall(() -> l.onOrphanSessionDelta(requestId, hostId, sessionId, deltaText, stageNote, rawFrame));
                    }
                }

                @Override
                public void onOrphanSessionSendAck(
                        String requestId, String hostId, String sessionId, String deliveryId,
                        boolean ok, String reply, String error, JSONObject rawFrame) {
                    for (OrphanReplayListener l : GLOBAL_ORPHAN_LISTENERS) {
                        safeCall(() -> l.onOrphanSessionSendAck(requestId, hostId, sessionId, deliveryId, ok, reply, error, rawFrame));
                    }
                    CommandCoordinator.notifyStreamOrphanSendAck(
                            sAppContext, requestId, hostId, sessionId, deliveryId, ok, reply, error);
                }
            });
            return sGlobalEngine;
        }
    }

    public static void ensureSyncedWithHostState(Context ctx) {
        if (ctx == null) {
            stopQuietly();
            return;
        }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (!ConfigManager.isPartEnabled(app, "exo-remote")
                || AutoStealthGuard.isTrueStealthActive(app)
                || ConfigManager.isCleanShieldStealthActive(app)) {
            stopQuietly();
            return;
        }
        StreamEndpointSelection sel = resolveSelectionForContext(app);
        Engine eng = ensureGlobalEngine(app);
        if (sel == null || !sel.isValid()) {
            eng.stopAndFallback(RemoteRelayCommandPoller.shouldRunForContext(app));
            return;
        }
        eng.syncToSelection(sel);
    }

    public static void notifyNetworkChanged(Context ctx) {
        if (ctx == null) {
            stopQuietly();
            return;
        }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (!ConfigManager.isPartEnabled(app, "exo-remote")
                || AutoStealthGuard.isTrueStealthActive(app)
                || ConfigManager.isCleanShieldStealthActive(app)) {
            stopQuietly();
            return;
        }
        ExoConnectionResilienceEngine.global().onNetworkChanged(
                ExoConnectionResilienceEngine.resolveCurrentNetworkKey(app));
        StreamEndpointSelection sel = resolveSelectionForContext(app);
        Engine eng = ensureGlobalEngine(app);
        if (sel == null || !sel.isValid()) {
            eng.stopAndFallback(RemoteRelayCommandPoller.shouldRunForContext(app));
            return;
        }
        eng.notifyNetworkChanged(sel);
    }

    public static void stopQuietly() {
        Engine eng;
        synchronized (SINGLETON_LOCK) {
            eng = sGlobalEngine;
        }
        if (eng != null) {
            eng.stopAndFallback(false);
        }
        RemoteRelayCommandPoller.setSuppressedByFullDuplexStream(null, false);
    }

    public static boolean isStreamConnected() {
        Engine eng = sGlobalEngine;
        return eng != null && eng.isConnected();
    }

    public static void addRoomUpdateListener(RoomUpdateListener listener) {
        if (listener != null && !GLOBAL_ROOM_LISTENERS.contains(listener)) {
            GLOBAL_ROOM_LISTENERS.add(listener);
        }
    }

    public static void removeRoomUpdateListener(RoomUpdateListener listener) {
        if (listener != null) GLOBAL_ROOM_LISTENERS.remove(listener);
    }

    public static void addSessionUpdateListener(SessionUpdateListener listener) {
        if (listener != null && !GLOBAL_SESSION_LISTENERS.contains(listener)) {
            GLOBAL_SESSION_LISTENERS.add(listener);
        }
    }

    public static void removeSessionUpdateListener(SessionUpdateListener listener) {
        if (listener != null) GLOBAL_SESSION_LISTENERS.remove(listener);
    }

    public static void addPreviewUpdateListener(PreviewUpdateListener listener) {
        if (listener != null && !GLOBAL_PREVIEW_LISTENERS.contains(listener)) {
            GLOBAL_PREVIEW_LISTENERS.add(listener);
        }
    }

    public static void removePreviewUpdateListener(PreviewUpdateListener listener) {
        if (listener != null) GLOBAL_PREVIEW_LISTENERS.remove(listener);
    }

    public static void addOrphanReplayListener(OrphanReplayListener listener) {
        if (listener != null && !GLOBAL_ORPHAN_LISTENERS.contains(listener)) {
            GLOBAL_ORPHAN_LISTENERS.add(listener);
        }
    }

    public static void removeOrphanReplayListener(OrphanReplayListener listener) {
        if (listener != null) GLOBAL_ORPHAN_LISTENERS.remove(listener);
    }

    public static boolean hasActiveRoomPush() {
        Engine eng = sGlobalEngine;
        return eng != null && eng.hasActiveRoomPush();
    }

    public static boolean hasActiveSessionPush() {
        Engine eng = sGlobalEngine;
        return eng != null && eng.hasActiveSessionPush();
    }

    public static TransportMode getActiveTransportMode() {
        Engine eng = sGlobalEngine;
        if (eng == null) {
            return RemoteRelayCommandPoller.isActiveRunning()
                    ? TransportMode.HTTP_POLLING_FALLBACK
                    : TransportMode.OFFLINE;
        }
        return eng.getTransportMode();
    }

    public static String getActiveChannel() {
        Engine eng = sGlobalEngine;
        StreamEndpointSelection sel = eng != null ? eng.getActiveSelection() : null;
        return (eng != null && eng.isConnected() && sel != null) ? sel.channel : "";
    }

    public static String getActiveEndpointUrl() {
        Engine eng = sGlobalEngine;
        StreamEndpointSelection sel = eng != null ? eng.getActiveSelection() : null;
        return (eng != null && eng.isConnected() && sel != null) ? sel.baseUrl : "";
    }

    public static String getActiveTransportLabel() {
        Engine eng = sGlobalEngine;
        StreamEndpointSelection sel = eng != null ? eng.getActiveSelection() : null;
        return (eng != null && eng.isConnected() && sel != null) ? sel.transportLabel : "";
    }

    static void flushReportOpens(String pc,String keyId) {
        Engine engine = sGlobalEngine;
        if (engine == null) return;
        StreamEndpointSelection selected = engine.getActiveSelection();
        ExoE2eeStreamClient client = engine.activeClient;
        if (client != null && selected != null && selected == engine.getActiveSelection() && selected.hostId.equals(clean(pc))
                && selected.keyId.equalsIgnoreCase(clean(keyId))) client.flushReportOpens();
    }

    static boolean connectedToComputer(String pc) {
        Engine engine = sGlobalEngine;
        StreamEndpointSelection s = engine == null ? null : engine.getActiveSelection();
        return s != null && s.hostId.equals(clean(pc)) && engine.isConnected();
    }

    static StreamSendResult sendToComputer(String pc, String host, String sid, String workspace,
            String text, String inputMode, JSONArray attachments, String actor, long timeout) {
        Engine engine = sGlobalEngine;
        if (engine == null) return StreamSendResult.notSent("stream_not_connected");
        return engine.sendToComputer(pc, host, sid, workspace, text, inputMode, attachments, actor, timeout);
    }

    public static MirrorSnapshot getLatestMirror() {
        Engine eng = sGlobalEngine;
        return eng != null ? eng.getLatestMirror() : null;
    }

    public static SafetyStateEvent getLatestSafetyState() {
        Engine eng = sGlobalEngine;
        return eng != null ? eng.getLatestSafetyState() : null;
    }

    public static HandoffReadyEvent getLatestHandoffReady() {
        Engine eng = sGlobalEngine;
        return eng != null ? eng.getLatestHandoffReady() : null;
    }

    public static boolean attachDesktopSession(String hostId, String sessionId, String workspaceDir, int tailLimit) {
        Engine eng = sGlobalEngine;
        return eng != null && eng.sendSessionAttach(hostId, sessionId, workspaceDir, tailLimit);
    }

    public static StreamSendResult sendSessionMessageAndWait(
            String hostId,
            String sessionId,
            String workspaceDir,
            String text,
            String inputMode,
            JSONArray attachments,
            String actorLabel,
            long timeoutMs
    ) {
        Engine eng = sGlobalEngine;
        if (eng == null || !eng.isConnected()) {
            return StreamSendResult.notSent("stream_not_connected");
        }
        return eng.sendSessionMessageAndWait(
                hostId, sessionId, workspaceDir, text, inputMode, attachments, actorLabel, timeoutMs);
    }

    public static ExoRemoteClient.EngineApprovalResult resolveDecisionSync(
            String questionId,
            String choice,
            String note,
            String workspaceDir,
            long timeoutMs
    ) {
        return resolveDecisionSync(questionId, choice, note, workspaceDir, "", timeoutMs);
    }

    public static ExoRemoteClient.EngineApprovalResult resolveDecisionSync(
            String questionId,
            String choice,
            String note,
            String workspaceDir,
            String seenArtifactVersion,
            long timeoutMs
    ) {
        Engine eng = sGlobalEngine;
        if (eng == null || !eng.isConnected()) return null;
        return eng.resolveDecisionSync(questionId, choice, note, workspaceDir, seenArtifactVersion, timeoutMs);
    }

    /**
     * 公开异步审批回传接口（供群聊行内审批与待办卡片调用，绝不阻塞主线程）：
     * 优先经全双工 E2EE 实时流发送 decision.resolve，WS 未连或写失败时自动无缝降级走多通道 HTTP submitEngineApproval。
     */
    public static void sendDecisionResolveAsync(
            Context ctx,
            String questionId,
            String choice,
            String note,
            Consumer<ExoRemoteClient.EngineApprovalResult> callback
    ) {
        sendDecisionResolveAsync(ctx, questionId, choice, note, "", "", callback);
    }

    public static void sendDecisionResolveAsync(
            Context ctx,
            String questionId,
            String choice,
            String note,
            String workspaceDir,
            Consumer<ExoRemoteClient.EngineApprovalResult> callback
    ) {
        sendDecisionResolveAsync(ctx, questionId, choice, note, workspaceDir, "", callback);
    }

    public static void sendDecisionResolveAsync(
            Context ctx,
            String questionId,
            String choice,
            String note,
            String workspaceDir,
            String seenArtifactVersion,
            Consumer<ExoRemoteClient.EngineApprovalResult> callback
    ) {
        final Context appCtx = ctx != null
                ? (ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx)
                : sAppContext;
        final String cleanQid = clean(questionId);
        final String cleanChoice = clean(choice);
        final String cleanNote = note != null ? note.trim() : "";
        final String cleanWs = clean(workspaceDir);
        final String cleanVer = clean(seenArtifactVersion);
        DECISION_RESOLVE_EXECUTOR.execute(() -> {
            ExoRemoteClient.EngineApprovalResult res = null;
            try {
                if (cleanQid.isEmpty()) {
                    res = new ExoRemoteClient.EngineApprovalResult(
                            false, 400, "", "missing_question_id", false, false, "error");
                } else {
                    res = resolveDecisionSync(
                            cleanQid, cleanChoice, cleanNote, cleanWs, cleanVer, DEFAULT_DECISION_TIMEOUT_MS);
                    if (res == null && appCtx != null) {
                        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(appCtx);
                        if (activeHost != null && activeHost.hasAnyEndpoint()) {
                            res = ExoRemoteClient.submitEngineApproval(
                                    appCtx, activeHost, cleanQid, cleanChoice, cleanNote, cleanVer, cleanWs);
                        } else {
                            res = new ExoRemoteClient.EngineApprovalResult(
                                    false, 0, "", "no_active_host", false, false, "error");
                        }
                    }
                    if (res == null) {
                        res = new ExoRemoteClient.EngineApprovalResult(
                                false, 0, "", "stream_not_connected", false, false, "error");
                    }
                    if (res.isAuthoritativelyResolved()) {
                        Engine eng = sGlobalEngine;
                        StreamEndpointSelection curSel = eng != null ? eng.getActiveSelection() : null;
                        if (eng != null && curSel != null) {
                            eng.trackIncrementalDecisionSync(
                                    curSel.hostId, Collections.emptyList(), Collections.singletonList(cleanQid));
                        }
                        if (appCtx != null) {
                            CommandCoordinator.notifyRemoteDecisionPushDetailed(
                                    appCtx, Collections.emptyList(), Collections.singletonList(cleanQid));
                        }
                    }
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("StreamHub", "sendDecisionResolveAsync", err);
                res = new ExoRemoteClient.EngineApprovalResult(
                        false, 0, "",
                        err.getMessage() != null ? err.getMessage() : "resolve_exception",
                        false, false, "error");
            }
            if (callback != null) {
                final ExoRemoteClient.EngineApprovalResult finalRes = res;
                safeCall(() -> callback.accept(finalRes));
            }
        });
    }

    public static ControlActionResult sendControlActionSync(String action, JSONObject payload, long timeoutMs) {
        Engine eng = sGlobalEngine;
        if (eng == null || !eng.isConnected()) {
            return ControlActionResult.notSent(action, "stream_not_connected");
        }
        return eng.sendControlActionSync(action, payload, timeoutMs);
    }

    private static StreamEndpointSelection resolveSelectionForContext(Context app) {
        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(app);
        if (host == null || !host.hasE2ee()) return null;
        boolean wifiOrHotspot = WirelessAdbPairer.isWifiConnected(app)
                || ExoRemoteClient.isMobileHotspotActive(app);
        boolean usbDetected = ExoRemoteClient.isUsbDirectDetectedForHost(host.hostId);
        String usbOrigin = ExoRemoteClient.getLastDetectedUsbOriginForHost(host.hostId);
        String netKey = ExoConnectionResilienceEngine.resolveCurrentNetworkKey(app);
        boolean lanCircuitOpen = wifiOrHotspot
                && ExoConnectionResilienceEngine.global().getLanBreaker().isOpen(netKey, System.currentTimeMillis());
        String verifiedActive = ExoConnectionResilienceEngine.global().getLastVerifiedEndpointForHost(host.hostId);
        String lastActive = !verifiedActive.isEmpty() ? verifiedActive : ExoRemoteClient.getLastActiveEngineEndpoint();
        String fallbackToken = ConfigManager.getHubToken(app);
        String deviceId = RemoteRelayCommandPoller.resolveStableDeviceId(app);
        return selectBestStreamEndpoint(
                host, wifiOrHotspot, usbDetected, usbOrigin, lastActive, fallbackToken, deviceId, lanCircuitOpen);
    }

    private static String extractWorkspaceBasename(String dir) {
        String s = clean(dir).replace('\\', '/');
        while (s.endsWith("/") && s.length() > 1) s = s.substring(0, s.length() - 1);
        int idx = s.lastIndexOf('/');
        return idx >= 0 && idx + 1 < s.length() ? s.substring(idx + 1) : s;
    }

    private static void safeCall(Runnable r) {
        try { r.run(); } catch (Throwable ignored) {}
    }

    private static String clean(String s) {
        return s != null ? s.trim() : "";
    }

    private static String cleanHuman(String s) {
        return s != null ? MonoIcons.stripColorEmoji(s).trim() : "";
    }

    private static String extractSessionTime(JSONObject o) {
        if (o == null) return "";
        for (String key : new String[]{"updatedAt", "lastModifiedAt", "modifiedAt", "lastActiveAt"}) {
            if (!o.has(key) || o.isNull(key)) continue;
            Object raw = o.opt(key);
            if (raw instanceof Number) {
                long v = ((Number) raw).longValue();
                if (v > 0L) return String.valueOf(v);
            } else if (raw instanceof String) {
                String s = ((String) raw).trim();
                if (!s.isEmpty()) return s;
            }
        }
        return "";
    }

    private static String firstNonEmpty(String... vals) {
        if (vals == null) return "";
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }
}
