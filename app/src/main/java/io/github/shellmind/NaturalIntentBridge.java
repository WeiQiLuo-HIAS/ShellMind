package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * Exoskeleton & ShellMind Harness v2 — Framework F3: Plain-Language Natural Intent Bridge.
 *
 * Eliminates slash commands (`/xxx`) and mandatory `@` mention memorization:
 * - Produces lightweight advisory route hints & safety flags without hard-locking the LLM.
 * - Generates on-demand contextual action cards beneath replies (zero chrome when idle).
 * - Builds version-locked reply payloads so approval of v2 can never drift onto v4.
 */
public final class NaturalIntentBridge {

    private NaturalIntentBridge() {}

    public static final String CARD_KIND_DELEGATE_DESKTOP = "delegate_desktop";
    public static final String CARD_KIND_COMPARE_VERSIONS = "compare_versions";
    public static final String CARD_KIND_RESTORE_SNAPSHOT = "restore_snapshot";
    public static final String CARD_KIND_OPEN_FILE = "open_file";

    private static final Pattern VERSION_MENTION_PATTERN = Pattern.compile(
            "(?i)(?:第\\s*[0-9一二三四五六七八九十]+\\s*版|\\bv\\d+(?:\\.\\d+)?\\b|版本差异|版本对照|对比两版)"
    );
    private static final Pattern FILE_EXT_PATTERN = Pattern.compile(
            "(?i)\\b\\S+\\.(?:pdf|md|markdown|txt|csv|json)\\b"
    );

    /** High-level routing hint derived from user utterance and live session context. */
    public enum IntentRouteHint {
        LOCAL_ONLY("local_only"),
        LOCAL_WITH_TOOLS("local_with_tools"),
        CROSS_DEVICE_ASSIST("cross_device_assist"),
        DIRECT_REMOTE_SESSION("direct_remote_session");

        public final String wire;

        IntentRouteHint(String wire) {
            this.wire = wire;
        }
    }

    /** A local navigation choice only. This identifier is never a desktop session or send target. */
    public static final class RoomCandidate {
        public final String roomId;
        public final String displayLabel;
        private RoomCandidate(HarnessV2Contracts.UnifiedSessionItem room) {
            roomId = room.id;
            String name = room.title.replaceAll("[\\r\\n\\t]+", " ").trim();
            String kind = room.spaceKind == HarnessV2Contracts.SpaceKind.GLOBAL_ROOM ? "总群" : "项目群";
            if (name.contains("/") || name.contains("\\") || name.equals(kind)) name = "";
            displayLabel = name.isEmpty() ? kind : LocalUtilityToolPack.clip(name, 64) + " · " + kind;
        }
    }

    private static List<RoomCandidate> roomChoices(List<HarnessV2Contracts.UnifiedSessionItem> sessions) {
        Map<String, RoomCandidate> rooms = new LinkedHashMap<>();
        for (HarnessV2Contracts.UnifiedSessionItem s : sessions)
            if (s != null && !s.id.isEmpty() && (s.spaceKind == HarnessV2Contracts.SpaceKind.PROJECT_ROOM
                    || s.spaceKind == HarnessV2Contracts.SpaceKind.GLOBAL_ROOM))
                rooms.putIfAbsent(s.id, new RoomCandidate(s));
        return Collections.unmodifiableList(new ArrayList<>(rooms.values()));
    }

    private static String selectRoomNote(List<RoomCandidate> rooms) {
        if (rooms.isEmpty()) return "请先选择要查看的群聊。当前没有可选群，请先打开群聊列表。";
        List<String> labels = new ArrayList<>();
        for (int i = 0; i < Math.min(3, rooms.size()); i++) labels.add(rooms.get(i).displayLabel);
        return "请先选择要查看的群聊（" + String.join("、", labels) + (rooms.size() > 3 ? "等" : "") + "）。";
    }

    /** A display-safe choice. Bind taps using (hostId, sessionId); never parse the human label. */
    public static final class SessionCandidate {
        public final String sessionId;
        public final String hostId;
        public final String title;
        public final String projectLabel;
        public final String hostLabel;
        public final long lastActiveMs;
        public final String timeLabel;
        public final String displayLabel;

        private SessionCandidate(HarnessV2Contracts.UnifiedSessionItem session) {
            sessionId = session.id;
            hostId = session.hostId;
            hostLabel = friendlyHostName(hostId);
            String name = session.title.replaceAll("[\\r\\n\\t]+", " ").trim();
            if (name.isEmpty() || name.matches("(?is).*(?:[a-z]:[/\\\\]|[/\\\\]{2}|(?:^|\\s)/\\S+).*")
                    || !session.workspaceDir.isEmpty() && name.contains(session.workspaceDir))
                name = "电脑会话";
            title = LocalUtilityToolPack.clip(name, 80);
            projectLabel = projectTail(session.workspaceDir);
            lastActiveMs = session.lastActiveMs;
            timeLabel = lastActiveMs <= 0 ? "活动时间未知" : DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm", Locale.ROOT)
                    .withZone(ZoneId.systemDefault()).format(Instant.ofEpochMilli(lastActiveMs));
            displayLabel = title + " · " + hostLabel + " · " + (projectLabel.isEmpty() ? "未指定项目" : projectLabel)
                    + " · " + timeLabel + (session.liveState == HarnessV2Contracts.LiveState.OFFLINE ? " · 离线" : "");
        }
    }

    private static String projectTail(String path) {
        String p = safe(path).replace('\\', '/').replaceAll("[\\r\\n\\t]", " ");
        if (p.startsWith("//")) p = p.replaceFirst("^//[^/]+/[^/]+/?", "");
        p = p.replaceFirst("(?i)^(?:[a-z]:)?/+", "")
                .replaceFirst("(?i)^(?:users|home|documents and settings)/[^/]+(?:/|$)", "");
        List<String> parts = new ArrayList<>();
        for (String part : p.split("/+"))
            if (!part.isEmpty() && !part.equals(".") && !part.equals("..") && !part.contains(":"))
                parts.add(LocalUtilityToolPack.clip(part, 50));
        return String.join("/", parts.subList(Math.max(0, parts.size() - 2), parts.size()));
    }

    private static List<SessionCandidate> summaries(List<HarnessV2Contracts.UnifiedSessionItem> sessions) {
        List<SessionCandidate> choices = new ArrayList<>();
        for (HarnessV2Contracts.UnifiedSessionItem s : sessions) if (desktop(s)) choices.add(new SessionCandidate(s));
        return Collections.unmodifiableList(choices);
    }

    /**
     * Lightweight advisory intent analysis. Always non-binding ({@link #advisoryOnly} = true) so
     * the LLM retains full reasoning freedom and is never trapped by rigid keyword rules.
     */
    public static final class IntentAnalysis {
        public final IntentRouteHint routeHint;
        public final String normalizedUtterance;
        public final boolean requiresDesktopOnline;
        public final boolean desktopReachable;
        public final boolean sensitiveActionDetected;
        public final String suggestedHostId;
        public final String suggestedSessionId;
        public final String suggestedToolName;
        public final String humanFallbackNote;
        public final List<String> candidateSessionIds;
        public final List<SessionCandidate> candidateSummaries;
        public final String suggestedRoomId;
        public final boolean requiresRoomSelection;
        public final List<RoomCandidate> candidateRooms;
        public final boolean useCachedMessagesOnly;
        public final boolean advisoryOnly;
        public final boolean requiresInlineApproval;
        public final boolean explicitLocalOnly;
        /** Desktop session disambiguation only. A group picker uses requiresRoomSelection and candidateRooms. */
        public final boolean requiresTargetSelection;
        public final String refMessageId;
        public final String refVersionId;

        public IntentAnalysis(
                IntentRouteHint routeHint,
                String normalizedUtterance,
                boolean requiresDesktopOnline,
                boolean desktopReachable,
                boolean sensitiveActionDetected,
                String suggestedHostId,
                String suggestedSessionId,
                String suggestedToolName,
                String humanFallbackNote,
                List<String> candidateSessionIds
        ) {
            this(routeHint, normalizedUtterance, requiresDesktopOnline, desktopReachable, sensitiveActionDetected,
                    suggestedHostId, suggestedSessionId, suggestedToolName, humanFallbackNote, candidateSessionIds,
                    HarnessV2Contracts.AccessMode.STANDARD, false, "", "");
        }

        private IntentAnalysis(IntentRouteHint routeHint, String normalizedUtterance, boolean requiresDesktopOnline,
                               boolean desktopReachable, boolean sensitiveActionDetected, String suggestedHostId,
                               String suggestedSessionId, String suggestedToolName, String humanFallbackNote,
                               List<String> candidateSessionIds, HarnessV2Contracts.AccessMode mode, boolean localOnly,
                               String messageId, String versionId) {
            this(routeHint, normalizedUtterance, requiresDesktopOnline, desktopReachable, sensitiveActionDetected,
                    suggestedHostId, suggestedSessionId, suggestedToolName, humanFallbackNote, candidateSessionIds,
                    mode, localOnly, messageId, versionId, Collections.emptyList(), "", Collections.emptyList());
        }

        private IntentAnalysis(IntentRouteHint routeHint, String normalizedUtterance, boolean requiresDesktopOnline,
                               boolean desktopReachable, boolean sensitiveActionDetected, String suggestedHostId,
                               String suggestedSessionId, String suggestedToolName, String humanFallbackNote,
                               List<String> candidateSessionIds, HarnessV2Contracts.AccessMode mode, boolean localOnly,
                               String messageId, String versionId, List<SessionCandidate> choices, String roomId,
                               List<RoomCandidate> roomChoices) {
            this.candidateSummaries = Collections.unmodifiableList(new ArrayList<>(choices));
            this.suggestedRoomId = safe(roomId);
            boolean catchup = LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP.equals(suggestedToolName);
            this.candidateRooms = Collections.unmodifiableList(new ArrayList<>(roomChoices));
            this.requiresRoomSelection = (catchup || roomNavigation(normalizedUtterance)) && this.suggestedRoomId.isEmpty();
            this.useCachedMessagesOnly = catchup && (localOnly || !desktopReachable);
            this.requiresInlineApproval = sensitiveActionDetected && mode != HarnessV2Contracts.AccessMode.FULL_ACCESS;
            this.explicitLocalOnly = localOnly;
            boolean projectFreeMultiBrain = LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC.equals(suggestedToolName);
            this.requiresTargetSelection = !projectFreeMultiBrain
                    && (routeHint == IntentRouteHint.CROSS_DEVICE_ASSIST
                    || routeHint == IntentRouteHint.DIRECT_REMOTE_SESSION) && safe(suggestedSessionId).isEmpty();
            this.refMessageId = safe(messageId);
            this.refVersionId = safe(versionId);
            this.routeHint = routeHint == null ? IntentRouteHint.LOCAL_ONLY : routeHint;
            this.normalizedUtterance = normalizedUtterance == null ? "" : normalizedUtterance.trim();
            this.requiresDesktopOnline = requiresDesktopOnline;
            this.desktopReachable = desktopReachable;
            this.sensitiveActionDetected = sensitiveActionDetected;
            this.suggestedHostId = safe(suggestedHostId);
            this.suggestedSessionId = safe(suggestedSessionId);
            this.suggestedToolName = safe(suggestedToolName);
            this.humanFallbackNote = safe(humanFallbackNote);
            this.candidateSessionIds = candidateSessionIds == null || candidateSessionIds.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(candidateSessionIds));
            this.advisoryOnly = true;
        }
    }

    /**
     * Analyzes a plain-language user utterance to produce an advisory routing hint, safety
     * boundary marker, and candidate desktop session enrichment without enforcing `/` syntax.
     */
    public static IntentAnalysis analyzeUserUtterance(
            String utterance,
            boolean desktopOnline,
            List<HarnessV2Contracts.UnifiedSessionItem> activeSessions
    ) {
        return analyzeUserUtterance(utterance, desktopOnline, activeSessions, HarnessV2Contracts.AccessMode.STANDARD, null);
    }

    /** previous must be the actual view state of this conversation, never a global last-active guess. */
    public static IntentAnalysis analyzeUserUtterance(String utterance, boolean desktopOnline,
            List<HarnessV2Contracts.UnifiedSessionItem> activeSessions, HarnessV2Contracts.AccessMode mode,
            HarnessV2Contracts.LocalViewState previous) {
        String text = safe(utterance), lower = text.toLowerCase(Locale.ROOT);
        boolean sensitive = detectSensitiveBoundary(lower);
        boolean localOnly = containsAny(lower, "只在本地", "只在手机", "仅在本地", "不要联网", "别联网", "不联网",
                "别传到网上", "别发给电脑", "不要发给电脑", "别外发", "不要外发", "不要上传", "离线处理", "local only", "offline only");
        boolean history = previous != null && containsAny(lower, "刚才那个", "刚才的", "上一版", "上一个项目",
                "那个会话", "接着上次", "原会话", "这一版", "这个版本", "那一版", "上次那个", "继续之前");
        String message = history ? previous.replyRefMessageId : "";
        String version = history ? previous.replyRefVersionId : "";
        List<HarnessV2Contracts.UnifiedSessionItem> sessions = activeSessions == null
                ? Collections.emptyList() : activeSessions;
        String words = lower.replaceAll("\\s+", "");
        localOnly = localOnly || containsAny(words, "仅本机", "只用本机", "仅在本机", "只在本机", "仅用本机",
                "只看本机", "只看手机", "手机缓存", "本机缓存", "本地缓存", "不连电脑", "不要连电脑");
        if (!localOnly && requestsMultiBrainDiscussion(text)) {
            boolean reachable = desktopOnline && !containsAny(words, "断网", "没网", "没有网络", "网络断了",
                    "没信号", "电脑离线", "电脑不在线", "电脑没开", "离线讨论");
            boolean anonymousHint = isAnonymousDiscussionHint(text);
            String modeLabel = anonymousHint ? "匿名多脑讨论" : "多脑自由议题讨论";
            String note = reachable
                    ? ("已识别为" + modeLabel + "（无需绑定项目）。电脑在线，优先通过扩展组合工具落盘议题并邀请在线助手参与，不退化为单模型闲聊。")
                    : ("当前仅手机单脑在线，电脑未连接，暂无法拉起多台电脑助手参与" + modeLabel
                            + "；可先记为本机待讨论议题或先由手机单脑整理初稿，连上电脑后再一键拉群。");
            return new IntentAnalysis(
                    IntentRouteHint.CROSS_DEVICE_ASSIST,
                    text,
                    true,
                    reachable,
                    sensitive,
                    "",
                    "",
                    LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC,
                    note,
                    Collections.emptyList(),
                    mode,
                    false,
                    message,
                    version,
                    Collections.emptyList(),
                    "",
                    Collections.emptyList()
            );
        }
        boolean groupWrite = requestsGroupPost(words);
        if (groupWrite) {
            return new IntentAnalysis(IntentRouteHint.LOCAL_ONLY, text, false, desktopOnline, sensitive, "", "", "",
                    "请核对要发送的群聊和正文。尚未发送任何消息。", Collections.emptyList(),
                    mode, localOnly, "", "");
        }
        if (roomNavigation(words)) {
            List<RoomCandidate> choices = roomChoices(sessions);
            String room = resolveRoom(words, sessions, previous);
            String note = room.isEmpty() ? selectRoomNote(choices) : "可返回上次查看的群聊。";
            return new IntentAnalysis(IntentRouteHint.LOCAL_ONLY, text, false, desktopOnline, sensitive, "", "", "",
                    note + "只切换到群聊，不读取新消息或发言。", Collections.emptyList(), mode, localOnly,
                    "", "", Collections.emptyList(), room, choices);
        }
        String localTool = suggestLocalUtilityTool(words);
        if (LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP.equals(localTool)
                && (localOnly || !containsAny(words, "发给电脑", "交给电脑", "转发给", "转交给", "派给电脑"))) {
            boolean reachable = desktopOnline && !containsAny(words, "断网", "没网", "没有网络", "网络断了",
                    "没信号", "电脑离线", "电脑不在线", "电脑没开", "离线查看", "离线看看");
            String room = resolveRoom(words, sessions, previous);
            List<RoomCandidate> choices = roomChoices(sessions);
            String note = room.isEmpty() ? selectRoomNote(choices) : "";
            note += localOnly ? "只读手机缓存，不联网。"
                    : !reachable ? "电脑或网络离线，只能查看手机已缓存的消息。"
                    : "按上次读到的位置查看群聊，最多显示三条进展。";
            return new IntentAnalysis(IntentRouteHint.LOCAL_WITH_TOOLS, text, !localOnly && reachable, reachable,
                    sensitive, "", "", localTool, note, Collections.emptyList(), mode, localOnly,
                    "", "", Collections.emptyList(), room, choices);
        }
        if (localOnly || text.isEmpty()) {
            boolean onDevice = LocalUtilityToolPack.TOOL_READ_LOCAL_DOCUMENT.equals(localTool)
                    || LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP.equals(localTool);
            return new IntentAnalysis(onDevice ? IntentRouteHint.LOCAL_WITH_TOOLS : IntentRouteHint.LOCAL_ONLY,
                    text, false, desktopOnline, sensitive, "", "", onDevice ? localTool : "",
                    localOnly ? "仅使用本机资料，不连接电脑或网络。" : "", Collections.emptyList(),
                    mode, localOnly, message, version);
        }
        Set<String> hosts = hostHints(lower);
        String host = hosts.size() == 1 ? hosts.iterator().next() : "";
        boolean direct = asksToContinueRemoteSession(lower);
        boolean explicitSend = mentionsDesktopCollaboration(lower)
                || containsAny(lower, "交给", "发给", "派给", "转给", "转交", "让反重力", "让codex", "让 codex", "让dsh");
        boolean named = false;
        for (HarnessV2Contracts.UnifiedSessionItem s : sessions)
            if (desktop(s) && relevance(lower, s, history ? previous : null) > 0) { named = true; break; }
        boolean remote = direct || mentionsDesktopCollaboration(lower)
                || (!hosts.isEmpty() || named) && (explicitSend || localTool.isEmpty()
                && containsAny(lower, "继续", "接着", "执行", "改一下", "落地", "切换", "处理", "接手", "打开"));
        if (!remote || !localTool.isEmpty() && !explicitSend && !direct) {
            boolean catchup = LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP.equals(localTool);
            return new IntentAnalysis(localTool.isEmpty() ? IntentRouteHint.LOCAL_ONLY : IntentRouteHint.LOCAL_WITH_TOOLS,
                    text, catchup && desktopOnline, desktopOnline, sensitive, "", "", localTool,
                    catchup && !desktopOnline ? "电脑离线，按手机上的已读位置整理本地速览。" : "",
                    Collections.emptyList(), mode, false, message, version);
        }
        List<HarnessV2Contracts.UnifiedSessionItem> ranked = rank(lower, hosts, sessions, history ? previous : null);
        // Explicit titles, paths and history anchors restrict the choices. Recency only orders ties.
        if (!ranked.isEmpty()) {
            int best = relevance(lower, ranked.get(0), history ? previous : null);
            if (best >= 60) ranked.removeIf(item -> relevance(lower, item, history ? previous : null) < best);
        }
        List<SessionCandidate> choices = summaries(ranked);
        List<String> ids = new ArrayList<>();
        for (HarnessV2Contracts.UnifiedSessionItem s : ranked) ids.add(s.id);
        HarnessV2Contracts.UnifiedSessionItem first = ranked.isEmpty() ? null : ranked.get(0);
        boolean ambiguous = hosts.size() > 1 || ranked.size() > 1
                && relevance(lower, first, history ? previous : null)
                == relevance(lower, ranked.get(1), history ? previous : null);
        if (ambiguous) first = null;
        boolean reachable = desktopOnline && (first == null || first.liveState != HarnessV2Contracts.LiveState.OFFLINE);
        String note = ambiguous ? "有多个可能的原会话，请先确认目标。" : first == null
                ? "未找到所指的原会话，请先选择目标。" : "";
        if (ambiguous) {
            for (int i = 0; i < Math.min(3, choices.size()); i++)
                note += "\n" + (i + 1) + ". " + choices.get(i).displayLabel;
            if (choices.size() > 3) note += "\n另有 " + (choices.size() - 3) + " 个候选。";
            if (!reachable) note += "\n";
        }
        if (!reachable) note += direct ? "电脑离线，可先查看本机历史，联网后再打开原会话。"
                : "电脑离线，可先在手机保留草稿，待上线后确认发送。";
        boolean sameHistory = history && first != null && previous.spaceId.equals(first.id);
        return new IntentAnalysis(direct && first != null ? IntentRouteHint.DIRECT_REMOTE_SESSION
                : IntentRouteHint.CROSS_DEVICE_ASSIST, text, true, reachable, sensitive,
                first == null ? host : first.hostId, first == null ? "" : first.id,
                direct || first == null || !reachable ? "" : LocalUtilityToolPack.TOOL_DELEGATE_TO_DESKTOP_SESSION,
                note, ids, mode, false, sameHistory ? message : "", sameHistory ? version : "", choices, "", Collections.emptyList());
    }

    private static boolean desktop(HarnessV2Contracts.UnifiedSessionItem s) {
        return s != null && s.spaceKind == HarnessV2Contracts.SpaceKind.DIRECT_HOST && !s.id.isEmpty()
                && RemoteCodexChat.supported(s.hostId) && !s.id.startsWith("ws:") && !s.id.startsWith("strm_");
    }

    private static Set<String> hostHints(String lower) {
        Set<String> hosts = new LinkedHashSet<>();
        if (containsAny(lower, "反重力", "antigravity")) hosts.add("antigravity");
        if (lower.contains("codex")) hosts.add("codex");
        if (containsAny(lower, "dsh", "工作台")) hosts.add("dsh");
        return hosts;
    }

    private static int relevance(String text, HarnessV2Contracts.UnifiedSessionItem s,
                                 HarnessV2Contracts.LocalViewState previous) {
        String title = s.title.toLowerCase(Locale.ROOT), path = s.workspaceDir.toLowerCase(Locale.ROOT);
        String leaf = extractLeafName(path);
        if (s.id.length() >= 4 && text.contains(s.id.toLowerCase(Locale.ROOT))) return 100;
        if (path.length() >= 4 && text.replace('\\', '/').contains(path.replace('\\', '/'))) return 90;
        String relative = projectTail(path);
        if (relative.contains("/") && text.replace('\\', '/').contains(relative)) return 85;
        if (title.length() >= 2 && text.contains(title)) return 80;
        if (!leaf.isEmpty() && text.contains(leaf)) return 70;
        if (previous != null && s.id.equals(previous.spaceId)) return 60;
        int score = 0;
        for (String token : (title + " " + leaf).split("[\\s._/\\\\:—-]+"))
            if (token.length() >= 3 && text.contains(token)) score++;
        return score;
    }

    private static List<HarnessV2Contracts.UnifiedSessionItem> rank(String text, Set<String> hosts,
            List<HarnessV2Contracts.UnifiedSessionItem> sessions, HarnessV2Contracts.LocalViewState previous) {
        List<HarnessV2Contracts.UnifiedSessionItem> ordered = new ArrayList<>();
        Set<String> unique = new LinkedHashSet<>();
        for (HarnessV2Contracts.UnifiedSessionItem s : sessions)
            if (desktop(s) && (hosts.isEmpty() || hosts.contains(s.hostId)) && unique.add(s.hostId + "\n" + s.id))
                ordered.add(s);
        ordered.sort((a, b) -> {
            int r = Integer.compare(relevance(text, b, previous), relevance(text, a, previous));
            if (r == 0) r = Boolean.compare(a.liveState == HarnessV2Contracts.LiveState.OFFLINE,
                    b.liveState == HarnessV2Contracts.LiveState.OFFLINE);
            if (r == 0) r = Boolean.compare(b.needsHuman, a.needsHuman);
            if (r == 0) r = Long.compare(b.lastActiveMs, a.lastActiveMs);
            return r != 0 ? r : a.id.compareTo(b.id);
        });
        return ordered;
    }

    /**
     * Generates zero-to-three on-demand contextual action cards beneath an assistant reply.
     * Returns an empty list for ordinary conversational replies so the screen stays uncluttered.
     */
    public static List<HarnessV2Contracts.ContextualActionCard> buildContextualCards(
            String assistantReply,
            String refVersionId,
            List<HarnessV2Contracts.UnifiedSessionItem> desktopSessions
    ) {
        String reply = assistantReply == null ? "" : assistantReply.trim();
        String lockedVersion = safe(refVersionId);
        if (reply.isEmpty() || containsAny(reply, "不要发送", "不要发给电脑", "别发给电脑", "仅本地", "仅在本地")) {
            return Collections.emptyList();
        }

        List<HarnessV2Contracts.UnifiedSessionItem> sessions = desktopSessions == null
                ? Collections.emptyList()
                : desktopSessions;
        String lower = reply.toLowerCase(Locale.ROOT);
        List<HarnessV2Contracts.ContextualActionCard> cards = new ArrayList<>();


        // Card 1: Direct desktop handoff when a usable desktop session exists and reply is actionable.
        HarnessV2Contracts.UnifiedSessionItem targetDesktop = pickBestDesktopSession(lower, sessions);
        if (targetDesktop != null && looksActionableForDesktop(reply, lower)) {
            String hostLabel = friendlyHostName(targetDesktop.hostId);
            String title = "直接发给电脑" + hostLabel;
            String summary = targetDesktop.title.isEmpty()
                    ? ("将当前结果直接交给电脑端 " + hostLabel + " 继续处理")
                    : ("发往「" + targetDesktop.title + "」继续执行");
            cards.add(new HarnessV2Contracts.ContextualActionCard(
                    "card_delegate_" + compactId(targetDesktop.id, targetDesktop.hostId),
                    CARD_KIND_DELEGATE_DESKTOP,
                    title,
                    summary,
                    "直接发给电脑",
                    "先留在手机",
                    lockedVersion,
                    targetDesktop.hostId,
                    targetDesktop.id
            ));
        }

        // Card 2: Version diff comparison when version lock or multi-version revision is referenced.
        if (!lockedVersion.isEmpty() || VERSION_MENTION_PATTERN.matcher(reply).find()) {
            String title = lockedVersion.isEmpty()
                    ? "对照修改前后版本"
                    : ("对照 " + lockedVersion + " 与当前版本");
            String summary = lockedVersion.isEmpty()
                    ? "快速查看关键版本之间的改动差异，避免改串版本"
                    : ("已锁定引用版本 " + lockedVersion + "，可随时对比差异再拍板");
            cards.add(new HarnessV2Contracts.ContextualActionCard(
                    "card_compare_" + (lockedVersion.isEmpty() ? "latest" : lockedVersion),
                    CARD_KIND_COMPARE_VERSIONS,
                    title,
                    summary,
                    "对照版本差异",
                    "暂不查看",
                    lockedVersion,
                    "",
                    ""
            ));
        }

        // Card 3: One-tap snapshot rollback when reply mentions backup/snapshot/checkpoint.
        if (mentionsRollbackSnapshot(lower)) {
            cards.add(new HarnessV2Contracts.ContextualActionCard(
                    "card_restore_" + (lockedVersion.isEmpty() ? "snapshot" : lockedVersion),
                    CARD_KIND_RESTORE_SNAPSHOT,
                    "一键撤回改前快照",
                    "保留改动前状态，不满意可随时恢复原样",
                    "撤回改前快照",
                    "保留当前改动",
                    lockedVersion,
                    targetDesktop == null ? "" : targetDesktop.hostId,
                    targetDesktop == null ? "" : targetDesktop.id
            ));
        }

        if (cards.size() < 3 && FILE_EXT_PATTERN.matcher(reply).find()
                && containsAny(lower, "已保存", "已生成", "请打开", "查看文件", "可打开", "已导出")) {
            cards.add(new HarnessV2Contracts.ContextualActionCard(
                    "card_open_" + RemoteTurnStore.hash(reply).substring(0, 16), CARD_KIND_OPEN_FILE,
                    "查看本次文件", "在原消息中选择附件", "查看附件", "暂不查看", lockedVersion, "", ""));
        }
        return cards.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(cards);
    }

    /**
     * Builds a version-locked outbound reply JSON payload ensuring user approval or feedback on
     * an earlier version (e.g. v2) is physically bound to {@code refVersionId} and never drifts
     * onto a newer version (e.g. v4).
     */
    public static JSONObject buildVersionLockedReplyPayload(
            String userText,
            String refMessageId,
            String refVersionId
    ) {
        return buildVersionLockedReplyPayload(userText, refMessageId, refVersionId, UUID.randomUUID().toString(),
                "", Collections.emptyList());
    }

    /** Reuse clientMessageId for a retry of this exact turn. Attachments are opaque IDs, never phone paths. */
    public static JSONObject buildVersionLockedReplyPayload(String userText, String refMessageId, String refVersionId,
                                    String clientMessageId, String quotedText, List<String> attachmentIds) {
        String id = safe(clientMessageId);
        if (!id.matches("[a-zA-Z0-9._:@-]{1,80}")) throw new IllegalArgumentException("需要稳定的本次消息编号");
        JSONArray attachments = new JSONArray();
        Set<String> unique = new LinkedHashSet<>();
        if (attachmentIds != null) for (String raw : attachmentIds) {
            String token = safe(raw);
            if (!validRef(token) || !unique.add(token) || unique.size() > ConversationMaterials.FILES)
                throw new IllegalArgumentException("请核对附件引用");
            JSONObject attachment = new JSONObject();
            putQuiet(attachment, "attachmentId", token);
            attachments.put(attachment);
        }
        String cleanText = userText == null ? "" : userText.trim();
        String cleanRefMsg = safe(refMessageId);
        String cleanRefVer = safe(refVersionId);
        boolean versionLocked = !cleanRefVer.isEmpty();

        JSONObject payload = new JSONObject();
        putQuiet(payload, "clientMessageId", id);
        putQuiet(payload, "idempotencyKey", id);
        putQuiet(payload, "requestId", id);
        putQuiet(payload, "refPreview", cleanRefMsg.isEmpty() ? ""
                : LocalUtilityToolPack.clip(safe(quotedText).replaceAll("\\s+", " "), 160));
        putQuiet(payload, "attachments", attachments);
        putQuiet(payload, "protocol", HarnessV2Contracts.PROTOCOL);
        putQuiet(payload, "text", cleanText);
        putQuiet(payload, "refMessageId", cleanRefMsg);
        putQuiet(payload, "refVersionId", cleanRefVer);
        putQuiet(payload, "versionLock", versionLocked);
        putQuiet(payload, "strictVersionBinding", versionLocked);
        putQuiet(payload, "slashCommandSyntax", false);
        return payload;
    }

    private static boolean validRef(String id) {
        return id.matches("[a-zA-Z0-9_@-][a-zA-Z0-9._:@-]{0,191}") && !id.contains("..");
    }

    /** UI-local lifecycle. The host still checks source, access policy and authorization at click time. */
    public static final class CardTray {
        private final Map<String, HarnessV2Contracts.ContextualActionCard> cards = new LinkedHashMap<>();
        private final Map<String, String> detail = new LinkedHashMap<>();
        private final List<HarnessV2Contracts.UnifiedSessionItem> targets;
        private final String message;

        private CardTray(String message, List<HarnessV2Contracts.UnifiedSessionItem> targets) {
            this.message = safe(message);
            this.targets = targets;
        }
        public List<HarnessV2Contracts.ContextualActionCard> visible() {
            return Collections.unmodifiableList(new ArrayList<>(cards.values()));
        }
        public List<HarnessV2Contracts.UnifiedSessionItem> targets() {
            return Collections.unmodifiableList(targets);
        }
        public List<SessionCandidate> candidateSummaries() { return summaries(targets); }
        public boolean dismiss(String cardId) {
            detail.remove(cardId);
            return cards.remove(cardId) != null;
        }
        public boolean selectTarget(String cardId, String host, String session) {
            HarnessV2Contracts.ContextualActionCard c = cards.get(cardId);
            if (c == null || !CARD_KIND_DELEGATE_DESKTOP.equals(c.kind)) return false;
            for (HarnessV2Contracts.UnifiedSessionItem t : targets)
                if (t.hostId.equals(host) && t.id.equals(session) && t.liveState != HarnessV2Contracts.LiveState.OFFLINE) {
                    cards.put(cardId, new HarnessV2Contracts.ContextualActionCard(cardId, c.kind,
                            "发给电脑" + friendlyHostName(host), "发往「" + t.title + "」", "确认发送", "留在手机",
                            c.refVersionId, host, session));
                    return true;
                }
            return false;
        }
        /** Consume exactly once. A stale click, dismissed card or unresolved target produces no action. */
        public JSONObject consume(String id) {
            HarnessV2Contracts.ContextualActionCard c = cards.get(id);
            if (c == null || CARD_KIND_DELEGATE_DESKTOP.equals(c.kind) && c.targetSessionId.isEmpty()) return null;
            JSONObject intent = new JSONObject();
            putQuiet(intent, "kind", c.kind);
            putQuiet(intent, "refMessageId", message);
            putQuiet(intent, "refVersionId", c.refVersionId);
            putQuiet(intent, "strictVersionBinding", !c.refVersionId.isEmpty());
            putQuiet(intent, "targetHostId", c.targetHostId);
            putQuiet(intent, "targetSessionId", c.targetSessionId);
            putQuiet(intent, "idempotencyKey", "card_" + RemoteTurnStore.hash(new JSONArray().put(id)
                    .put(c.targetHostId).put(c.targetSessionId).toString()));
            if (detail.containsKey(id)) putQuiet(intent, CARD_KIND_OPEN_FILE.equals(c.kind) ? "fileRef" : "snapshotId",
                    detail.get(id));
            dismiss(id);
            return intent;
        }
        private void add(HarnessV2Contracts.ContextualActionCard c, String ref) {
            String id = "action_" + RemoteTurnStore.hash(new JSONArray().put(message).put(c.kind)
                    .put(c.refVersionId).put(c.targetHostId).put(c.targetSessionId).put(ref).toString());
            cards.put(id, new HarnessV2Contracts.ContextualActionCard(id, c.kind, c.title, c.summary, c.primaryLabel,
                    c.secondaryLabel, c.refVersionId, c.targetHostId, c.targetSessionId));
            if (!ref.isEmpty()) detail.put(id, ref);
        }
    }

    /** A present actions array, including [], is authoritative. No fallback to instructions embedded in reply text. */
    public static CardTray buildCardTray(String assistantReply, String messageId, String refVersionId,
            List<HarnessV2Contracts.UnifiedSessionItem> sessions, JSONArray actions) {
        String lower = safe(assistantReply).toLowerCase(Locale.ROOT);
        List<HarnessV2Contracts.UnifiedSessionItem> candidates = rank(lower, Collections.emptySet(),
                sessions == null ? Collections.emptyList() : sessions, null);
        CardTray tray = new CardTray(messageId, candidates);
        String version = safe(refVersionId);
        if (actions == null) {
            for (HarnessV2Contracts.ContextualActionCard c : buildContextualCards(assistantReply, version, sessions))
                tray.add(c, "");
            return tray;
        }
        for (int i = 0; i < Math.min(actions.length(), 32) && tray.cards.size() < 3; i++) {
            JSONObject a = actions.optJSONObject(i);
            if (a == null || !a.optBoolean("enabled", true)) continue;
            String kind = safe(a.optString("kind", ""));
            String locked = safe(a.optString("refVersionId", version));
            if (!version.isEmpty() && !version.equals(locked)
                    || a.has("refMessageId") && !tray.message.equals(a.opt("refMessageId"))) continue;
            String title, label, host = "", session = "", ref = "", summary = "";
            switch (kind) {
                case CARD_KIND_DELEGATE_DESKTOP: {
                    String wantedHost = safe(a.optString("targetHostId", ""));
                    String wantedSession = safe(a.optString("targetSessionId", ""));
                    List<HarnessV2Contracts.UnifiedSessionItem> matching = new ArrayList<>();
                    for (HarnessV2Contracts.UnifiedSessionItem t : candidates)
                        if (t.liveState != HarnessV2Contracts.LiveState.OFFLINE
                                && (wantedHost.isEmpty() || wantedHost.equals(t.hostId))
                                && (wantedSession.isEmpty() || wantedSession.equals(t.id))) matching.add(t);
                    if (matching.isEmpty()) continue;
                    if (matching.size() == 1) {
                        HarnessV2Contracts.UnifiedSessionItem t = matching.get(0);
                        host = t.hostId;
                        session = t.id;
                        summary = "发往「" + t.title + "」";
                    }
                    title = session.isEmpty() ? "选择电脑原会话" : "发给电脑" + friendlyHostName(host);
                    label = session.isEmpty() ? "选择会话" : "确认发送";
                    break;
                }
                case CARD_KIND_COMPARE_VERSIONS:
                    if (locked.isEmpty()) continue;
                    title = "对照引用版本"; label = "查看差异"; summary = locked; break;
                case CARD_KIND_RESTORE_SNAPSHOT:
                    ref = safe(a.optString("snapshotId", ""));
                    if (!validRef(ref)) continue;
                    title = "恢复改前快照"; label = "核对快照"; summary = "确认范围后再恢复"; break;
                case CARD_KIND_OPEN_FILE:
                    ref = safe(a.optString("fileRef", a.optString("attachmentId", "")));
                    if (!validRef(ref)) continue;
                    title = "查看附件"; label = "打开文件";
                    summary = LocalUtilityToolPack.clip(safe(a.optString("name", "本条消息中的文件")), 80); break;
                default: continue;
            }
            tray.add(new HarnessV2Contracts.ContextualActionCard("", kind, title, summary, label, "暂不处理",
                    locked, host, session), ref);
        }
        return tray;
    }

    /**
     * Recognizes plain-language requests to start a multi-brain / anonymous / project-free topic
     * discussion from the home chat without requiring slash commands or pre-bound workspaces.
     * Deliberately avoids matching ordinary single-assistant Q&A, concept questions, or unread catchup.
     */
    public static boolean requestsMultiBrainDiscussion(String text) {
        String clean = safe(text);
        if (clean.length() < 3) return false;
        String lower = clean.toLowerCase(Locale.ROOT);
        String words = lower.replaceAll("\\s+", "");

        // Do not hijack unread catchup, room inspection, or explicit forwarding into an existing room.
        if (containsAny(words,
                "未读", "错过了", "漏了什么", "聊了什么", "聊了些什么", "讨论了什么", "讨论了些什么",
                "说了什么", "转发到群", "发到群", "发给群", "回复大家", "发一条消息", "发条消息")) {
            return false;
        }

        // Do not hijack pure definitional questions like "什么是匿名讨论" unless an action verb is also present.
        boolean pureDefinitionQuestion = containsAny(words, "是什么意思", "什么意思", "什么叫", "什么是", "指什么", "定义")
                && !containsAny(words, "帮我", "开个", "开一", "发起", "新建", "建个", "拉个", "拉几", "叫几",
                "找几", "一起", "一下", "聊聊", "想想", "来个", "搞个");
        if (pureDefinitionQuestion) {
            return false;
        }

        return containsAny(words,
                "多找几个脑子", "找几个脑子", "多几个脑子", "几个脑子一起", "几个脑子想", "几个脑子帮",
                "多找几个人", "找几个人看看", "找几个人看下", "找几个人看一下", "找几个人评", "找几个人帮",
                "找几个人一起", "找几个人聊聊", "找几个人讨论", "找几个人想想",
                "请几个人看看", "请几个人看下", "请几个人看一下", "请几个人分别", "请几个人评", "请几个人讨论",
                "叫几个人看看", "叫几个人评", "叫几个人讨论", "拉几个人看看", "拉几个人讨论",
                "找几位看看", "请几位看看", "请几位分别", "分别看看这版", "分别看看这份", "背靠背评",
                "叫几个ai", "找几个ai", "拉几个ai", "几个ai一起", "多个ai一起", "多个ai讨论", "多个ai帮",
                "叫几个助手", "找几个助手", "拉几个助手", "几个助手一起", "多个助手一起", "多个助手讨论",
                "多模型讨论", "多个模型一起", "多个模型讨论", "多助手讨论", "多脑讨论", "多脑一起",
                "群策群力", "集思广益",
                "拉个群讨论", "拉群讨论", "开个群讨论", "建个群讨论", "建个话题群", "建个讨论群", "拉个自由群",
                "匿名讨论", "匿名聊聊", "匿名评一下", "匿名评一评", "匿名议题", "匿名盲评", "开个匿名",
                "盲评一下", "做个盲评", "找几个盲评",
                "发起自由议题", "开个自由议题", "开自由议题", "发起自由讨论",
                "开个自由帖", "发个自由帖", "发自由帖", "自由帖讨论",
                "发起话题讨论", "发起议题", "开个议题", "开个话题讨论", "新开个议题", "新建议题", "新开话题讨论"
        );
    }

    /** Detects whether the user explicitly asked for anonymous identity isolation (decoupled from blindFirstRound). */
    public static boolean isAnonymousDiscussionHint(String text) {
        String words = safe(text).toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        return containsAny(words, "匿名", "不署名", "隐藏身份");
    }

    /** Detects whether the user asked for a blind/independent first round (decoupled from anonymous identity). */
    public static boolean isBlindFirstRoundHint(String text) {
        String words = safe(text).toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
        return containsAny(words, "盲评", "背靠背", "分别看", "互不干扰", "先各自");
    }

    /** Extracts optional preferred assistant / model hints mentioned in plain language. */
    public static List<String> extractPreferredModelHints(String text) {
        String lower = safe(text).toLowerCase(Locale.ROOT);
        if (lower.isEmpty()) return Collections.emptyList();
        List<String> hints = new ArrayList<>();
        if (lower.contains("codex")) hints.add("codex");
        if (containsAny(lower, "反重力", "antigravity")) hints.add("antigravity");
        if (containsAny(lower, "dsh", "工作台")) hints.add("dsh");
        if (lower.contains("claude")) hints.add("claude");
        if (lower.contains("gemini")) hints.add("gemini");
        if (containsAny(lower, "deepseek", "深度求索")) hints.add("deepseek");
        return hints.isEmpty() ? Collections.emptyList() : Collections.unmodifiableList(hints);
    }

    private static boolean detectSensitiveBoundary(String lower) {
        return containsAny(lower,
                "删除文件", "删除全部", "清空", "卸载", "强停", "修改系统设置", "恢复出厂", "重启设备", "关闭权限", "格式化", "强制推送", "force push", "rm -rf",
                "覆盖写入", "重置仓库", "git push -f", "push --force", "pm uninstall", "settings put", "am force-stop", "reset --hard", "转账", "付款", "群发"
        );
    }

    private static boolean mentionsDesktopCollaboration(String lower) {
        return containsAny(lower,
                "发给电脑", "交给电脑", "让电脑", "电脑上", "电脑端", "同步到电脑", "桌面端", "原会话"
        );
    }

    private static boolean asksToContinueRemoteSession(String lower) {
        return containsAny(lower,
                "切到", "打开那个会话", "继续电脑上的", "回到那个对话", "接着刚才电脑"
        );
    }

    private static boolean roomNavigation(String words) {
        return safe(words).replaceAll("\\s+", "").matches("(?:请|帮我)?(?:回到|返回|打开|回|切回|切到|进入)(?:群聊|群里)[。！？!?]*");
    }

    private static boolean requestsGroupPost(String words) {
        if (!containsAny(words, "群", "大家")) return false;
        String affirmative = words.replaceAll("(?:不要|不用|别|禁止)(?:再|替我|帮我)?(?:回复|发消息|发送|转发|群发|发言)", "");
        return containsAny(affirmative, "群发", "转发", "发到群", "发群里", "发给群", "发送到", "发给大家", "告诉大家",
                "回复群", "在群里回", "在群里说", "回一条", "回个消息", "发一条", "发条消息", "帮我回复", "替我回复")
                || affirmative.matches(".*(?:给|到|向|在).{0,32}群(?:聊|里|中)?(?:发(?!生|了什么)|说(?!了什么)|通知|回复|转达).*");
    }

    /** Only a uniquely named group or the actual current group can supply an implicit read target. */
    private static String resolveRoom(String words, List<HarnessV2Contracts.UnifiedSessionItem> sessions,
                                      HarnessV2Contracts.LocalViewState previous) {
        Set<String> named = new LinkedHashSet<>();
        String current = "";
        for (HarnessV2Contracts.UnifiedSessionItem s : sessions) {
            if (s == null || s.id.isEmpty() || s.spaceKind != HarnessV2Contracts.SpaceKind.PROJECT_ROOM
                    && s.spaceKind != HarnessV2Contracts.SpaceKind.GLOBAL_ROOM) continue;
            String title = s.title.toLowerCase(Locale.ROOT).replaceAll("\\s+", "");
            if (title.length() >= 2 && !title.matches("群聊|项目群|群消息|群组|消息") && words.contains(title))
                named.add(s.id);
            if (previous != null && previous.spaceId.equals(s.id)) current = s.id;
        }
        if (!named.isEmpty()) return named.size() == 1 ? named.iterator().next() : "";
        if (containsAny(words, "另一个群", "其他群", "其他的群", "别的群", "所有群", "哪个群")) return "";
        if (words.contains("群") && !containsAny(words, "当前群", "这个群", "本群", "刚才那个群", "回到群聊",
                "看看群聊", "看看群里", "看一下群里", "看下群里")
                && !words.startsWith("群聊") && !words.startsWith("群里")) return "";
        return current;
    }

    private static String suggestLocalUtilityTool(String lower) {
        boolean returning = containsAny(lower, "我离开期间", "我离开的这段", "我不在的时候", "我不在期间", "我不在时",
                "我没看的时候", "我走之后", "离开这段时间", "刚回来", "刚回到群");
        boolean groupRead = containsAny(lower, "群聊", "群里", "群中", "群消息", "大家", "群的消息", "群未读")
                && containsAny(lower, "未读", "新消息", "看看", "看一下", "看下", "聊了", "聊到", "说了",
                "发生", "讨论了", "错过", "补一下", "进展", "总结");
        if (returning || groupRead || containsAny(lower, "未读消息", "未读的消息", "刚才错过了", "漏了什么",
                "错过了什么", "汇总一下进展", "速览", "进展总结")) {
            return LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP;
        }
        if (FILE_EXT_PATTERN.matcher(lower).find()
                || containsAny(lower, "读一下这个文件", "看下这份pdf", "读取本地文档", "读这份本地文档", "读一下本地文档", "解析表格", "打开这份文档")) {
            return LocalUtilityToolPack.TOOL_READ_LOCAL_DOCUMENT;
        }
        if (containsAny(lower, "联网查", "上网查", "搜一下", "查一下最新", "帮我搜索", "看看网页", "http://", "https://")) {
            return LocalUtilityToolPack.TOOL_WEB_SEARCH_AND_DIGEST;
        }
        return "";
    }

    private static HarnessV2Contracts.UnifiedSessionItem pickBestDesktopSession(
            String lowerReply,
            List<HarnessV2Contracts.UnifiedSessionItem> sessions
    ) {
        Set<String> hosts = hostHints(lowerReply);
        if (hosts.size() > 1) return null;
        List<HarnessV2Contracts.UnifiedSessionItem> candidates = rank(lowerReply, hosts, sessions, null);
        if (candidates.isEmpty()) return null;
        HarnessV2Contracts.UnifiedSessionItem target = candidates.get(0);
        if (target.liveState == HarnessV2Contracts.LiveState.OFFLINE) return null;
        if (candidates.size() > 1 && relevance(lowerReply, target, null)
                == relevance(lowerReply, candidates.get(1), null)) return null;
        return target;
    }

    private static boolean looksActionableForDesktop(String reply, String lowerReply) {
        if (reply.contains("```")) {
            return true;
        }
        return containsAny(lowerReply,
                "发给电脑", "交给电脑", "电脑端执行", "在电脑上", "发给反重力", "发给codex", "发给dsh",
                "补丁", "修改方案", "待电脑", "派给电脑", "同步给电脑"
        );
    }

    private static boolean mentionsRollbackSnapshot(String lowerReply) {
        return containsAny(lowerReply,
                "改前快照", "已备份", "一键撤回", "可回退", "检查点", "snapshot", "rollback"
        );
    }

    static String friendlyHostName(String hostId) {
        String h = safe(hostId).toLowerCase(Locale.ROOT);
        if ("antigravity".equals(h)) return "反重力";
        if ("codex".equals(h)) return "Codex";
        if ("dsh".equals(h)) return "DSH";
        return h.isEmpty() ? "会话" : hostId;
    }

    private static String extractLeafName(String path) {
        String clean = safe(path).replace('\\', '/');
        while (clean.endsWith("/") && clean.length() > 1) {
            clean = clean.substring(0, clean.length() - 1);
        }
        int idx = clean.lastIndexOf('/');
        String leaf = idx >= 0 ? clean.substring(idx + 1) : clean;
        return leaf.length() >= 2 ? leaf : "";
    }

    private static String compactId(String sessionId, String hostId) {
        String base = !safe(sessionId).isEmpty() ? safe(sessionId) : safe(hostId);
        return base.isEmpty() ? "default" : base.replaceAll("[^A-Za-z0-9_-]", "_");
    }

    private static boolean containsAny(String haystack, String... needles) {
        for (String needle : needles) {
            if (needle != null && !needle.isEmpty() && haystack.contains(needle)) {
                return true;
            }
        }
        return false;
    }

    private static void putQuiet(JSONObject obj, String key, Object value) {
        try {
            obj.put(key, value);
        } catch (JSONException ignored) {
            // Safe static keys and primitive values never throw.
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
