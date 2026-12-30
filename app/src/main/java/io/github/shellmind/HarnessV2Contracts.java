package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/**
 * Exoskeleton & ShellMind Harness v2 — Master Mobile Framework Contracts.
 *
 * Mirrors desktop `core/harness-v2-contracts.mjs` 1:1 so mobile and desktop share one
 * dual-speed message schema, version-locked citations, honest 3-state live indicators,
 * two-tier access policy (including DSH-style FULL_ACCESS), and zero-overlap framework ports.
 */
public final class HarnessV2Contracts {

    private HarnessV2Contracts() {}

    public static final String PROTOCOL = "exo.harness.v2";

    public static final String ROUTE_SESSIONS_OVERVIEW = "/api/exoskeleton/mobile/sessions/overview";
    public static final String ROUTE_ROOM_TIMELINE_V2 = "/api/exoskeleton/room/timeline-v2";
    public static final String ROUTE_ROOM_CATCHUP = "/api/exoskeleton/room/catchup";
    public static final String ROUTE_SESSION_MEDIA = "/api/exoskeleton/mobile/session-media";
    public static final String ROUTE_MOBILE_DELEGATE = "/api/exoskeleton/mobile/delegate-session";

    public enum SpaceKind {
        DIRECT_LOCAL("direct_local"),
        DIRECT_HOST("direct_host"),
        PROJECT_ROOM("project_room"),
        GLOBAL_ROOM("global_room");

        public final String wire;
        SpaceKind(String wire) { this.wire = wire; }

        public static SpaceKind fromWire(String raw) {
            if (raw != null) {
                for (SpaceKind k : values()) {
                    if (k.wire.equals(raw.trim())) return k;
                }
            }
            return DIRECT_LOCAL;
        }
    }

    public enum MessageVisibility {
        MAIN("main"),
        THREAD("thread");

        public final String wire;
        MessageVisibility(String wire) { this.wire = wire; }

        public static MessageVisibility fromWire(String raw) {
            return "thread".equals(raw) ? THREAD : MAIN;
        }
    }

    public enum LiveState {
        WAITING("waiting"),
        WORKING("working"),
        REPLIED("replied"),
        OFFLINE("offline");

        public final String wire;
        LiveState(String wire) { this.wire = wire; }

        public static LiveState fromWire(String raw) {
            if (raw != null) {
                for (LiveState s : values()) {
                    if (s.wire.equals(raw.trim())) return s;
                }
            }
            return REPLIED;
        }
    }

    public enum AccessMode {
        STANDARD("standard"),
        FULL_ACCESS("full_access");

        public final String wire;
        AccessMode(String wire) { this.wire = wire; }

        public static AccessMode fromWire(String raw) {
            return "full_access".equalsIgnoreCase(raw == null ? "" : raw.trim()) ? FULL_ACCESS : STANDARD;
        }
    }

    public enum ApprovalDecision {
        ALLOW_ONCE("allow_once"),
        DENY("deny");

        public final String wire;
        ApprovalDecision(String wire) { this.wire = wire; }
    }

    /** Unified drawer/switcher item representing local chats, desktop host sessions, or rooms. */
    public static final class UnifiedSessionItem {
        public final String id;
        public final SpaceKind spaceKind;
        public final String hostId;
        public final String title;
        public final String subtitle;
        public final String workspaceDir;
        public final LiveState liveState;
        public final boolean needsHuman;
        public final int unreadCount;
        public final long lastActiveMs;

        public UnifiedSessionItem(
                String id,
                SpaceKind spaceKind,
                String hostId,
                String title,
                String subtitle,
                String workspaceDir,
                LiveState liveState,
                boolean needsHuman,
                int unreadCount,
                long lastActiveMs
        ) {
            this.id = safe(id);
            this.spaceKind = spaceKind == null ? SpaceKind.DIRECT_LOCAL : spaceKind;
            this.hostId = safe(hostId);
            this.title = safe(title);
            this.subtitle = safe(subtitle);
            this.workspaceDir = safe(workspaceDir);
            this.liveState = liveState == null ? LiveState.REPLIED : liveState;
            this.needsHuman = needsHuman;
            this.unreadCount = Math.max(0, unreadCount);
            this.lastActiveMs = lastActiveMs;
        }
    }

    /** Canonical dual-speed timeline message with explicit threadId and version-locked refVersionId. */
    public static final class DualSpeedMessage {
        public final String id;
        public final String roomId;
        public final SpaceKind spaceKind;
        public final String role;
        public final String actor;
        public final String sessionId;
        public final String text;
        public final String createdAt;
        public final MessageVisibility visibility;
        public final String threadId;
        public final String refMessageId;
        public final String refVersionId;
        public final LiveState liveState;
        public final String deliveryChannel;
        public final List<RemoteCodexChat.Attachment> attachments;
        public final boolean anonymous;
        public final String anonymousAlias;
        public final boolean revealed;

        public DualSpeedMessage(
                String id,
                String roomId,
                SpaceKind spaceKind,
                String role,
                String actor,
                String sessionId,
                String text,
                String createdAt,
                MessageVisibility visibility,
                String threadId,
                String refMessageId,
                String refVersionId,
                LiveState liveState,
                String deliveryChannel,
                List<RemoteCodexChat.Attachment> attachments
        ) {
            this(
                    id, roomId, spaceKind, role, actor, sessionId, text, createdAt,
                    visibility, threadId, refMessageId, refVersionId, liveState,
                    deliveryChannel, attachments, false, "", false
            );
        }

        public DualSpeedMessage(
                String id,
                String roomId,
                SpaceKind spaceKind,
                String role,
                String actor,
                String sessionId,
                String text,
                String createdAt,
                MessageVisibility visibility,
                String threadId,
                String refMessageId,
                String refVersionId,
                LiveState liveState,
                String deliveryChannel,
                List<RemoteCodexChat.Attachment> attachments,
                boolean anonymous,
                String anonymousAlias,
                boolean revealed
        ) {
            this.id = safe(id);
            this.roomId = safe(roomId);
            this.spaceKind = spaceKind == null ? SpaceKind.PROJECT_ROOM : spaceKind;
            this.role = safe(role).isEmpty() ? "assistant" : safe(role);
            this.actor = safe(actor);
            this.sessionId = safe(sessionId);
            this.text = text == null ? "" : text;
            this.createdAt = safe(createdAt);
            this.threadId = safe(threadId);
            this.refMessageId = safe(refMessageId);
            this.refVersionId = safe(refVersionId);
            this.liveState = liveState == null ? LiveState.REPLIED : liveState;
            this.deliveryChannel = safe(deliveryChannel);
            this.attachments = attachments == null || attachments.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(attachments));
            this.anonymous = anonymous;
            this.anonymousAlias = safe(anonymousAlias);
            this.revealed = revealed;
            boolean forceMain = "user".equals(this.role) || "human".equals(this.role)
                    || !this.attachments.isEmpty() || this.threadId.isEmpty();
            this.visibility = forceMain
                    ? MessageVisibility.MAIN
                    : (visibility == null ? MessageVisibility.MAIN : visibility);
        }

        /** 是否处于匿名未揭盲保护态（禁止暴露真实身份或直跳原会话）。 */
        public boolean isAnonymousProtected() {
            return anonymous && !revealed;
        }

        /** 当前对外展示称谓：未揭盲匿名消息优先返回干净化名，绝不外泄真实 actor。 */
        public String effectiveDisplayActor() {
            if (isAnonymousProtected()) {
                return !anonymousAlias.isEmpty() ? anonymousAlias : "匿名成员";
            }
            return actor;
        }

        public static DualSpeedMessage fromJson(JSONObject obj) {
            if (obj == null) return null;
            List<RemoteCodexChat.Attachment> atts = new ArrayList<>();
            JSONArray arr = obj.optJSONArray("attachments");
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    RemoteCodexChat.Attachment a = RemoteCodexChat.Attachment.fromJson(arr.optJSONObject(i));
                    if (a != null) atts.add(a);
                }
            }
            return new DualSpeedMessage(
                    obj.optString("id", ""),
                    obj.optString("roomId", ""),
                    SpaceKind.fromWire(obj.optString("spaceKind", "project_room")),
                    obj.optString("role", "assistant"),
                    obj.optString("actor", ""),
                    obj.optString("sessionId", ""),
                    obj.optString("text", ""),
                    obj.optString("createdAt", ""),
                    MessageVisibility.fromWire(obj.optString("visibility", "main")),
                    obj.optString("threadId", ""),
                    obj.optString("refMessageId", ""),
                    obj.optString("refVersionId", ""),
                    LiveState.fromWire(obj.optString("liveState", "replied")),
                    obj.optString("deliveryChannel", ""),
                    atts,
                    obj.optBoolean("anonymous", false),
                    obj.optString("anonymousAlias", ""),
                    obj.optBoolean("revealed", false)
            );
        }
    }

    /** Collapsed thread line rendered inside the main timeline, expandable in place. */
    public static final class ThreadSummaryLine {
        public final String threadId;
        public final List<String> participants;
        public final String topicLabel;
        public final int messageCount;
        public final String latestPreview;
        public final boolean active;

        public ThreadSummaryLine(
                String threadId,
                List<String> participants,
                String topicLabel,
                int messageCount,
                String latestPreview,
                boolean active
        ) {
            this.threadId = safe(threadId);
            this.participants = participants == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(participants));
            this.topicLabel = safe(topicLabel);
            this.messageCount = Math.max(0, messageCount);
            this.latestPreview = safe(latestPreview);
            this.active = active;
        }
    }

    /** On-demand 3-line human catchup summary displayed near unread boundary on return. */
    public static final class CatchupBullet {
        public final String kind;
        public final String text;
        public final String targetMessageId;
        public final String targetVersionId;
        public final String threadId;

        public CatchupBullet(String kind, String text, String targetMessageId, String targetVersionId, String threadId) {
            this.kind = safe(kind).isEmpty() ? "update" : safe(kind);
            this.text = safe(text);
            this.targetMessageId = safe(targetMessageId);
            this.targetVersionId = safe(targetVersionId);
            this.threadId = safe(threadId);
        }
    }

    public static final class CatchupBrief {
        public final String roomId;
        public final String sinceMessageId;
        public final String source;
        public final List<CatchupBullet> bullets;

        public CatchupBrief(String roomId, String sinceMessageId, String source, List<CatchupBullet> bullets) {
            this.roomId = safe(roomId);
            this.sinceMessageId = safe(sinceMessageId);
            this.source = safe(source).isEmpty() ? "deterministic" : safe(source);
            this.bullets = bullets == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(bullets));
        }

        public static CatchupBrief fromJson(JSONObject obj) {
            if (obj == null) return new CatchupBrief("", "", "deterministic", Collections.emptyList());
            List<CatchupBullet> list = new ArrayList<>();
            JSONArray arr = obj.optJSONArray("bullets");
            if (arr != null) {
                for (int i = 0; i < arr.length() && list.size() < 3; i++) {
                    JSONObject b = arr.optJSONObject(i);
                    if (b == null) continue;
                    String text = safe(b.optString("text", ""));
                    if (!text.isEmpty()) {
                        list.add(new CatchupBullet(
                                b.optString("kind", "update"),
                                text,
                                b.optString("targetMessageId", ""),
                                b.optString("targetVersionId", ""),
                                b.optString("threadId", "")
                        ));
                    }
                }
            }
            return new CatchupBrief(
                    obj.optString("roomId", ""),
                    obj.optString("sinceMessageId", ""),
                    obj.optString("source", "deterministic"),
                    list
            );
        }
    }

    /** Inline chat approval card model for sensitive actions in STANDARD access mode. */
    public static final class InlineApprovalRequest {
        public final String approvalId;
        public final String actionKind;
        public final String title;
        public final String summary;
        public final String commandPreview;
        public final long createdAtMs;

        public InlineApprovalRequest(
                String approvalId,
                String actionKind,
                String title,
                String summary,
                String commandPreview,
                long createdAtMs
        ) {
            this.approvalId = safe(approvalId);
            this.actionKind = safe(actionKind);
            this.title = safe(title);
            this.summary = safe(summary);
            this.commandPreview = safe(commandPreview);
            this.createdAtMs = createdAtMs;
        }
    }

    /** Contextual action card rendered beneath an assistant reply (no slash commands required). */
    public static final class ContextualActionCard {
        public final String cardId;
        public final String kind; // delegate_desktop | compare_versions | restore_snapshot | open_file
        public final String title;
        public final String summary;
        public final String primaryLabel;
        public final String secondaryLabel;
        public final String refVersionId;
        public final String targetHostId;
        public final String targetSessionId;

        public ContextualActionCard(
                String cardId,
                String kind,
                String title,
                String summary,
                String primaryLabel,
                String secondaryLabel,
                String refVersionId,
                String targetHostId,
                String targetSessionId
        ) {
            this.cardId = safe(cardId);
            this.kind = safe(kind);
            this.title = safe(title);
            this.summary = safe(summary);
            this.primaryLabel = safe(primaryLabel);
            this.secondaryLabel = safe(secondaryLabel);
            this.refVersionId = safe(refVersionId);
            this.targetHostId = safe(targetHostId);
            this.targetSessionId = safe(targetSessionId);
        }
    }

    /** Local-only per-conversation view state (never cross-device synced). */
    public static final class LocalViewState {
        public final String spaceId;
        public final int scrollOffsetPx;
        public final String draftText;
        public final String replyRefMessageId;
        public final String replyRefVersionId;
        public final List<String> expandedThreadIds;

        public LocalViewState(
                String spaceId,
                int scrollOffsetPx,
                String draftText,
                String replyRefMessageId,
                String replyRefVersionId,
                List<String> expandedThreadIds
        ) {
            this.spaceId = safe(spaceId);
            this.scrollOffsetPx = Math.max(0, scrollOffsetPx);
            this.draftText = draftText == null ? "" : draftText;
            this.replyRefMessageId = safe(replyRefMessageId);
            this.replyRefVersionId = safe(replyRefVersionId);
            this.expandedThreadIds = expandedThreadIds == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(expandedThreadIds));
        }
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
