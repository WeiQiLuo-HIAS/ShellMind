package io.github.shellmind;

import android.app.Activity;
import android.app.Dialog;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import java.io.File;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import static io.github.shellmind.ProjectRoomClient.*;

/** Foreground room. Drafts and reading positions belong to the selected pairing and room. */
final class ProjectRoomDialog {

    /** 回复某条消息时的提醒策略：提醒原消息作者 vs 仅引用材料不提醒任何人。 */
    enum ReplyNotifyMode {
        NOTIFY_AUTHOR,
        QUOTE_ONLY
    }

    /** 发送目标决定模式（草稿栏 UI 与提交 payload 严格共读同一份决定）。 */
    enum SendMode {
        DIRECT_TARGETS,
        EXPLICIT_SILENT_DISCUSSION,
        BROADCAST_ALL
    }

    /** 不可变回复与收件人选择状态快照（纯 JVM 可单测）。 */
    static final class ReplySelectionState {
        final String replyTo;
        final String replyVersionId;
        final String replyThreadId;
        final String replyAuthorId;
        final ReplyNotifyMode notifyMode;
        final List<String> destinations;
        final boolean explicitSilent;

        ReplySelectionState(
                String replyTo,
                String replyVersionId,
                String replyThreadId,
                String replyAuthorId,
                ReplyNotifyMode notifyMode,
                Collection<String> destinations,
                boolean explicitSilent
        ) {
            this.replyTo = replyTo == null ? "" : replyTo.trim();
            this.replyVersionId = replyVersionId == null ? "" : replyVersionId.trim();
            this.replyThreadId = replyThreadId == null ? "" : replyThreadId.trim();
            this.replyAuthorId = replyAuthorId == null ? "" : replyAuthorId.trim();
            this.notifyMode = notifyMode != null ? notifyMode : ReplyNotifyMode.NOTIFY_AUTHOR;
            LinkedHashSet<String> ordered = new LinkedHashSet<>();
            if (destinations != null) {
                for (String id : destinations) {
                    if (id != null && !id.trim().isEmpty()) ordered.add(id.trim());
                }
            }
            this.destinations = Collections.unmodifiableList(new ArrayList<>(ordered));
            this.explicitSilent = explicitSilent && this.destinations.isEmpty();
        }

        static ReplySelectionState empty() {
            return new ReplySelectionState("", "", "", "", ReplyNotifyMode.NOTIFY_AUTHOR, Collections.emptyList(), false);
        }
    }

    /** 草稿栏与 ProjectRoomClient.send 共读的唯一发送目标决定。 */
    static final class EffectiveSendPlan {
        final SendMode mode;
        final List<String> targets;
        final boolean broadcast;
        final boolean silentNoWake;
        final boolean recipientsValid;
        final String addressButtonText;
        final String sendButtonText;
        final String editorHint;

        EffectiveSendPlan(
                SendMode mode,
                List<String> targets,
                boolean broadcast,
                boolean silentNoWake,
                boolean recipientsValid,
                String addressButtonText,
                String sendButtonText,
                String editorHint
        ) {
            this.mode = mode;
            this.targets = targets == null ? Collections.emptyList() : Collections.unmodifiableList(new ArrayList<>(targets));
            this.broadcast = broadcast;
            this.silentNoWake = silentNoWake;
            this.recipientsValid = recipientsValid;
            this.addressButtonText = addressButtonText == null ? "" : addressButtonText;
            this.sendButtonText = sendButtonText == null ? "" : sendButtonText;
            this.editorHint = editorHint == null ? "" : editorHint;
        }
    }

    /** 精确指向某条消息中某一份附件的路由目标（防止点击第 2 张附件丢失参数或退化为整条文本）。 */
    static final class AttachmentTarget {
        final String messageId;
        final int attachmentIndex;
        final String attachmentId;
        final String name;
        final String url;
        final String localPath;
        final String mediaToken;
        final String sha256;
        final String mimeType;
        final boolean isImage;
        final RemoteCodexChat.Attachment attachment;

        AttachmentTarget(String messageId, int attachmentIndex, RemoteCodexChat.Attachment attachment) {
            this.messageId = messageId == null ? "" : messageId.trim();
            this.attachmentIndex = attachmentIndex;
            this.attachment = attachment;
            this.attachmentId = attachment != null ? attachment.attachmentId : "";
            this.name = attachment != null ? attachment.name : "";
            this.url = attachment != null ? attachment.remoteUrl : "";
            this.localPath = attachment != null ? attachment.localPath : "";
            this.mediaToken = attachment != null ? attachment.mediaToken : "";
            this.sha256 = attachment != null ? attachment.sha256 : "";
            this.mimeType = attachment != null ? attachment.mimeType : "";
            this.isImage = attachment != null && attachment.isImage();
        }
    }

    /** 弹窗代际守卫：切群/重开弹窗时防止旧弹窗异步 OnDismissListener 误清掉新打开群聊状态。 */
    static final class DialogGenerationGuard {
        private final AtomicLong seq = new AtomicLong(0L);
        private final AtomicLong activeGeneration = new AtomicLong(0L);

        long claim() {
            long next = seq.incrementAndGet();
            activeGeneration.set(next);
            return next;
        }

        boolean isCurrent(long generation) {
            return generation > 0L && activeGeneration.get() == generation;
        }

        boolean releaseIfActive(long generation) {
            return generation > 0L && activeGeneration.compareAndSet(generation, 0L);
        }

        long current() {
            return activeGeneration.get();
        }
    }

    static final int FEED_CACHE_MAX_ROOMS = 6;

    /** 有界 LRU 群聊 Feed 热缓存（最近 6 个群），重进同群 0ms 即时上屏。 */
    static final class RoomFeedLruCache {
        private final int maxSize;
        private final java.util.LinkedHashMap<String, Feed> map;

        RoomFeedLruCache(int maxSize) {
            this.maxSize = Math.max(1, maxSize);
            this.map = new java.util.LinkedHashMap<String, Feed>(16, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Feed> eldest) {
                    return size() > RoomFeedLruCache.this.maxSize;
                }
            };
        }

        synchronized void put(String key, Feed feed) {
            if (key == null || key.isEmpty() || feed == null) return;
            Feed copy = new Feed();
            copy.messages.putAll(feed.messages);
            copy.people.putAll(feed.people);
            copy.candidates.putAll(feed.candidates);
            copy.pending.putAll(feed.pending);
            copy.cursor = feed.cursor;
            copy.roomSeq = feed.roomSeq;
            copy.loaded = feed.loaded;
            map.put(key, copy);
        }

        synchronized Feed get(String key) {
            if (key == null || key.isEmpty()) return null;
            Feed cached = map.get(key);
            if (cached == null) return null;
            Feed copy = new Feed();
            copy.messages.putAll(cached.messages);
            copy.people.putAll(cached.people);
            copy.candidates.putAll(cached.candidates);
            copy.pending.putAll(cached.pending);
            copy.cursor = cached.cursor;
            copy.roomSeq = cached.roomSeq;
            copy.loaded = cached.loaded;
            return copy;
        }

        synchronized int size() {
            return map.size();
        }

        synchronized void clear() {
            map.clear();
        }
    }

    static final RoomFeedLruCache ROOM_FEED_CACHE = new RoomFeedLruCache(FEED_CACHE_MAX_ROOMS);

    /**
     * 判断合并新消息后是否必须滚到底部（纯 JVM 可单测）：
     * - 加载更早历史页绝不滚底；
     * - 刚发完消息、首次无缓存加载、或合并前已处于底部 -> 必滚底；
     * - 用户正在上方翻看历史 -> 绝不强拉回底。
     */
    static boolean shouldScrollToBottomAfterMerge(
            boolean olderPage,
            boolean wasAtBottomBeforeMerge,
            boolean justSentMessage,
            boolean initialLoad
    ) {
        if (olderPage) return false;
        return justSentMessage || initialLoad || wasAtBottomBeforeMerge;
    }

    /** 群聊兜底轮询不再依赖脆弱的 hasWindowFocus()，仅绑定活跃挂载与宿主前台状态。 */
    static boolean shouldPollRoom(boolean roomActive, boolean hostResumed, boolean viewingOtherConv) {
        return roomActive && hostResumed && !viewingOtherConv;
    }

    /** 有实时 room.updated 推送时 8 秒兜底轮询；无实时推送时缩短为 3.5 秒快速轮询。 */
    static long computeRoomPollDelayMs(boolean hasActiveRoomPush) {
        return hasActiveRoomPush ? 8000L : 3500L;
    }

    /** 优先使用预加载或本地热缓存命中的群元数据，跳过多余的 loadProjects() 全量请求。 */
    static Project resolvePreloadedProject(Project preloaded, String initialDir, List<Project> cachedProjects) {
        if (preloaded != null && !preloaded.dir.isEmpty()) return preloaded;
        String targetDir = initialDir == null ? "" : initialDir.trim();
        if (targetDir.isEmpty() || cachedProjects == null || cachedProjects.isEmpty()) return null;
        for (Project p : cachedProjects) {
            if (p != null && ProjectRoomClient.sameWorkspaceDir(p.dir, targetDir)) {
                return p;
            }
        }
        return null;
    }

    static String feedCacheKey(String pairKey, String workspaceDir) {
        String normDir = ProjectRoomClient.normalizeWorkspaceDir(workspaceDir);
        if (normDir.isEmpty()) return "";
        return (pairKey == null ? "" : pairKey.trim()) + "|" + normDir;
    }

    /** 群聊行内审批直连电脑分发接口（默认直连 ExoStreamHub.sendDecisionResolveAsync，便于单测替换）。 */
    interface InlineApprovalDispatcher {
        void resolve(
                android.content.Context ctx,
                String questionId,
                String choice,
                String note,
                String workspaceDir,
                Consumer<ExoRemoteClient.EngineApprovalResult> callback
        );
    }

    static final DialogGenerationGuard DIALOG_GUARD = new DialogGenerationGuard();

    private static final InlineApprovalDispatcher DEFAULT_APPROVAL_DISPATCHER =
            (ctx, questionId, choice, note, workspaceDir, callback) ->
                    ExoStreamHub.sendDecisionResolveAsync(ctx, questionId, choice, note, workspaceDir, callback);

    static String mapDecisionToWireChoice(HarnessV2Contracts.ApprovalDecision decision) {
        if (decision == HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE) return "approve";
        return "deny";
    }

    /**
     * 共享人类可读参与者名称清洗器（仅作用于成员展示名，严禁对消息正文做任何清洗）：
     * 1. 优先按 fromId 从当前群 feed.participants（及候选/待确认列表）动态回映最新可读名；
     * 2. 自动剥离历史消息残留的短 UUID / 十六进制尾巴（如 "反重力 · 11112222…aaaa" -> "反重力"）；
     * 3. 若剥离后无可读名，则按已知宿主前缀友好回退，绝不向用户裸露系统编码。
     */
    public static String cleanHumanParticipantName(String rawName, String fromId, Feed feed) {
        String cleanId = fromId == null ? "" : fromId.trim();
        if ("owner".equalsIgnoreCase(cleanId)) {
            String cleanedRaw = DualSpeedGroupTimelineView.cleanHumanParticipantName(rawName);
            return cleanedRaw.isEmpty() ? "我" : cleanedRaw;
        }
        if (feed != null && !cleanId.isEmpty()) {
            Person member = feed.people.get(cleanId);
            if (member == null) member = feed.candidates.get(cleanId);
            if (member == null) member = feed.pending.get(cleanId);
            if (member != null && !member.label.isEmpty()) {
                String fromRoster = DualSpeedGroupTimelineView.cleanHumanParticipantName(member.label);
                if (!fromRoster.isEmpty()) return fromRoster;
            }
        }
        String cleanedRaw = DualSpeedGroupTimelineView.cleanHumanParticipantName(rawName);
        if (!cleanedRaw.isEmpty()) return cleanedRaw;
        String fallbackById = inferHostFallbackName(cleanId);
        if (!fallbackById.isEmpty()) return fallbackById;
        String rawTrim = rawName == null ? "" : rawName.trim();
        if (!rawTrim.isEmpty() && !DualSpeedGroupTimelineView.isSystemGeneratedCode(rawTrim)) {
            return rawTrim;
        }
        return "群成员";
    }

    private static String inferHostFallbackName(String fromId) {
        if (fromId == null || fromId.isEmpty()) return "";
        String low = fromId.toLowerCase(Locale.ROOT);
        if ("system".equals(low)) return "系统";
        if (low.startsWith("codex")) return "Codex";
        if (low.startsWith("antigravity")) return "反重力";
        if (low.startsWith("dsh")) return "DSH";
        if (low.startsWith("claude")) return "Claude";
        return "";
    }

    /** 清洗群聊标题，隐藏系统生成的 group-xxxx / room-xxxx / #xxxxxxxx 编码尾巴，优先展示可读标题。 */
    public static String cleanHumanRoomTitle(Project project) {
        if (project == null) return "群聊";
        return cleanHumanRoomTitle(project.title, project.dir);
    }

    public static String cleanHumanRoomTitle(String rawTitle, String workspaceDir) {
        String dir = workspaceDir == null ? "" : workspaceDir.trim();
        if ("@all".equals(dir)) {
            String cleanedAll = DualSpeedGroupTimelineView.cleanHumanParticipantName(rawTitle);
            return cleanedAll.isEmpty() ? "全员活跃大群" : cleanedAll;
        }
        String cleaned = DualSpeedGroupTimelineView.cleanHumanParticipantName(rawTitle);
        if (!cleaned.isEmpty()) return cleaned;
        String normDir = dir.replace('\\', '/');
        while (normDir.endsWith("/") && normDir.length() > 1) {
            normDir = normDir.substring(0, normDir.length() - 1);
        }
        int slash = normDir.lastIndexOf('/');
        String leaf = slash >= 0 ? normDir.substring(slash + 1) : normDir;
        String cleanedLeaf = DualSpeedGroupTimelineView.cleanHumanParticipantName(leaf);
        return cleanedLeaf.isEmpty() ? "话题群聊" : cleanedLeaf;
    }

    /**
     * 展示层投影规范化：按当前群名册动态刷新每条消息的作者可读名，同时 100% 原样保留消息正文 text、
     * 附件与所有底层精确标识（id / sessionId / refMessageId / refVersionId / threadId）。
     * 若消息处于匿名未揭盲保护态，严禁通过名册反查真实作者名，只使用干净化名。
     */
    static List<HarnessV2Contracts.DualSpeedMessage> normalizeMessagesForHumanDisplay(
            List<HarnessV2Contracts.DualSpeedMessage> rawMessages,
            Feed feed
    ) {
        if (rawMessages == null || rawMessages.isEmpty()) return Collections.emptyList();
        List<HarnessV2Contracts.DualSpeedMessage> out = new ArrayList<>(rawMessages.size());
        for (HarnessV2Contracts.DualSpeedMessage m : rawMessages) {
            if (m == null) continue;
            String cleanActor;
            if (m.isAnonymousProtected()) {
                cleanActor = DualSpeedGroupTimelineView.resolveDisplaySenderName(m);
            } else {
                boolean own = "user".equals(m.role) || "human".equals(m.role);
                cleanActor = own
                        ? (m.actor.isEmpty() ? "我" : cleanHumanParticipantName(m.actor, "owner", feed))
                        : cleanHumanParticipantName(m.actor, m.sessionId, feed);
            }
            if (cleanActor.equals(m.actor)) {
                out.add(m);
            } else {
                out.add(new HarnessV2Contracts.DualSpeedMessage(
                        m.id, m.roomId, m.spaceKind, m.role, cleanActor, m.sessionId,
                        m.text, m.createdAt, m.visibility, m.threadId,
                        m.refMessageId, m.refVersionId, m.liveState, m.deliveryChannel, m.attachments,
                        m.anonymous, m.anonymousAlias, m.revealed));
            }
        }
        return out;
    }

    /**
     * 匿名讨论防泄密闸门（纯 JVM 可单测）：
     * - 未揭盲匿名消息：拦截点击跳真实原会话，返回 false 并给出轻提示，防止暴露真实模型/宿主身份；
     * - 揭盲后或普通消息：允许跳转原会话并返回 true。
     */
    static boolean handleSenderSelection(
            HarnessV2Contracts.DualSpeedMessage message,
            Runnable onAllowOpenOriginal,
            Consumer<String> onBlockedFeedback
    ) {
        if (message == null) return false;
        if (message.isAnonymousProtected()) {
            if (onBlockedFeedback != null) {
                onBlockedFeedback.accept(DualSpeedGroupTimelineView.ANONYMOUS_JUMP_BLOCKED_HINT);
            }
            return false;
        }
        if (!DualSpeedGroupTimelineView.canJumpToOriginalSession(message)) {
            return false;
        }
        if (onAllowOpenOriginal != null) {
            onAllowOpenOriginal.run();
        }
        return true;
    }

    private static final java.util.regex.Pattern SUBSTANTIVE_ACTION_SIGNAL_PATTERN =
            java.util.regex.Pattern.compile("(?:结论|决定|拍板|方案|建议|里程碑|已完成|已修复|验收通过|总结|行动项|下一步|风险|排查)");

    /**
     * 为有实质结论、较长回复或里程碑标记的楼层按需构建轻量操作卡（纯 JVM 可单测）：
     * - 绝不给用户普通短句或纯机器过程日志乱挂卡；
     * - 提供「转给电脑执行」与「沉淀为知识卡」双动作，精确锚定楼层 roomId 与 messageId。
     */
    static Map<String, HarnessV2Contracts.ContextualActionCard> buildContextualActionCards(
            List<HarnessV2Contracts.DualSpeedMessage> messages,
            Feed feed
    ) {
        if (messages == null || messages.isEmpty()) return Collections.emptyMap();
        java.util.LinkedHashMap<String, HarnessV2Contracts.ContextualActionCard> cards =
                new java.util.LinkedHashMap<>();
        for (HarnessV2Contracts.DualSpeedMessage m : messages) {
            if (m == null || m.id.isEmpty()) continue;
            if ("user".equals(m.role) || "human".equals(m.role)) continue;
            if (DualSpeedGroupTimelineView.isMachineProcessLog(m)) continue;
            String body = m.text == null ? "" : m.text.trim();
            if (body.isEmpty()) continue;

            Message raw = feed != null ? feed.messages.get(m.id) : null;
            boolean markedMilestone = raw != null && (
                    (raw.rawJson != null && (raw.rawJson.optBoolean("milestone", false)
                            || "milestone".equalsIgnoreCase(raw.rawJson.optString("tag", ""))))
                            || "milestone".equalsIgnoreCase(raw.kind)
                            || "decision".equalsIgnoreCase(raw.kind)
                            || "deliverable".equalsIgnoreCase(raw.kind)
                            || !raw.recordType.isEmpty()
            );
            boolean hasConclusionSignal = SUBSTANTIVE_ACTION_SIGNAL_PATTERN.matcher(body).find();
            int lineCount = body.split("\\r?\\n", -1).length;
            boolean isSubstantiveLength = body.codePointCount(0, body.length()) >= 80 || lineCount >= 3;
            if (!markedMilestone && !hasConclusionSignal && !isSubstantiveLength) {
                continue;
            }
            String titleText = markedMilestone ? "里程碑后续操作" : "讨论结论操作";
            String summaryText = buildActionCardSummary(body);
            cards.put(m.id, new HarnessV2Contracts.ContextualActionCard(
                    "room-action:" + m.id,
                    "delegate_desktop",
                    titleText,
                    summaryText,
                    "转给电脑执行",
                    "存进记忆",
                    m.refVersionId,
                    m.roomId,
                    m.id
            ));
        }
        return cards.isEmpty() ? Collections.emptyMap() : Collections.unmodifiableMap(cards);
    }

    private static String buildActionCardSummary(String rawBody) {
        if (rawBody == null || rawBody.isEmpty()) return "";
        String firstLine = rawBody;
        for (String line : rawBody.split("\\r?\\n")) {
            String t = line != null ? line.trim() : "";
            if (!t.isEmpty()) {
                firstLine = t;
                break;
            }
        }
        String cleaned = MarkdownRenderer.toPlainSummary(firstLine);
        String compact = (cleaned.isEmpty() ? firstLine : cleaned).replaceAll("\\s+", " ").trim();
        if (compact.codePointCount(0, compact.length()) <= 44) return compact;
        return compact.substring(0, compact.offsetByCodePoints(0, 43)) + "…";
    }

    static final String STALE_CONCLUSION_DELEGATE_WARNING =
            "已有新补充，原结论已陈旧，请先回读最新楼层";

    /** 判定当前议题结论是否已陈旧（conclusion.stale == true）。 */
    static boolean isConclusionStaleForDelegation(
            ThoughtTopicSnapshot snapshot,
            boolean trackedConclusionStale
    ) {
        return trackedConclusionStale || (snapshot != null && snapshot.conclusionStale);
    }

    /**
     * 转委托前陈旧结论守卫（纯 JVM 可单测）：
     * 若当前议题 conclusion.stale == true，明确提醒并阻断直接委托，返回 false；
     * 仅在结论有效时放行，返回 true。
     */
    static boolean guardDelegateBeforeLaunch(
            boolean conclusionStale,
            Runnable onAllowDelegate,
            Consumer<String> onStaleBlocked
    ) {
        if (conclusionStale) {
            if (onStaleBlocked != null) {
                onStaleBlocked.accept(STALE_CONCLUSION_DELEGATE_WARNING);
            }
            return false;
        }
        if (onAllowDelegate != null) {
            onAllowDelegate.run();
        }
        return true;
    }

    /** 拼装楼层转委托给电脑的执行上下文（保留原文零正则清洗，兼容免目录自由话题帖 group-*）。 */
    static String buildDelegatePromptFromRoomMessage(
            Project project,
            HarnessV2Contracts.DualSpeedMessage message
    ) {
        String roomTitle = cleanHumanRoomTitle(project);
        String roomDir = project != null ? project.dir : (message != null ? message.roomId : "");
        boolean isTopicGroup = (project != null && project.isCustomGroup) || roomDir.startsWith("group-");
        StringBuilder sb = new StringBuilder();
        sb.append(isTopicGroup
                ? ("请根据自由话题「" + roomTitle + "」中的以下讨论结论执行后续处理")
                : ("请根据项目群「" + roomTitle + "」中的以下讨论结论执行后续处理"));
        if (message != null) {
            String shortVer = DualSpeedGroupTimelineView.formatHumanShortVersion(message.refVersionId);
            if (!shortVer.isEmpty()) {
                sb.append("（").append(shortVer).append("）");
            }
            sb.append("：\n\n");
            sb.append(message.text);
        }
        return sb.toString();
    }

    /** 提取当前楼层的知识卡来源溯源信息（sourceRoomId / sourceThreadId / sourceMessageId）。 */
    static ExoMemorySyncClient.MemorySourceProvenance buildMemoryProvenanceFromRoomMessage(
            Project project,
            HarnessV2Contracts.DualSpeedMessage message
    ) {
        String roomId = project != null && !project.dir.isEmpty()
                ? project.dir
                : (message != null ? message.roomId : "");
        String threadId = message != null ? message.threadId : "";
        String messageId = message != null ? message.id : "";
        return new ExoMemorySyncClient.MemorySourceProvenance(roomId, threadId, messageId);
    }

    /** 从原始群消息 JSON 中提取独立的 detail 技术细节字段，供前端首屏折叠、按需展开。 */
    static Map<String, String> extractMessageDetails(Feed feed) {
        if (feed == null || feed.messages.isEmpty()) return Collections.emptyMap();
        java.util.HashMap<String, String> details = new java.util.HashMap<>();
        for (Message m : feed.messages.values()) {
            if (m == null || m.id.isEmpty() || m.rawJson == null) continue;
            String detail = m.rawJson.opt("detail") instanceof String
                    ? m.rawJson.optString("detail", "").trim() : "";
            if (detail.isEmpty() && m.rawJson.opt("technicalDetail") instanceof String) {
                detail = m.rawJson.optString("technicalDetail", "").trim();
            }
            if (!detail.isEmpty()) {
                details.put(m.id, detail);
            }
        }
        return details.isEmpty() ? Collections.emptyMap() : details;
    }

    /** 纯大白话待核对横幅文案：不在界面上把 req-xxxx / UUID 糊在用户脸上，底层仍严格按 sentRequestId 核对。 */
    public static String formatPendingVerifyBannerText(boolean verifying, boolean confirmedMissing) {
        if (verifying) return "正在核对刚才发出的消息…";
        if (confirmedMissing) return "群里还没查到刚才那条消息，可重新发送（不会重复）";
        return "刚才发出的消息尚未确认送达，点右侧核对";
    }

    private static String humanizeRecordCaption(Message entry) {
        if (entry == null || (entry.origin.isEmpty() && entry.recordType.isEmpty())) return "";
        String label = "summary".equals(entry.origin) ? "历史摘要"
                : "excerpt".equals(entry.origin) ? "原文节选"
                : "event".equals(entry.origin) ? "群内原文" : "群内记录";
        String shortVer = DualSpeedGroupTimelineView.formatHumanShortVersion(entry.recordVersion);
        return shortVer.isEmpty() ? label : (label + " · " + shortVer);
    }

    /**
     * 纯逻辑状态迁移（GPT 断点 #2 根治）：
     * 点击某条消息（作者甲）的回复/引用时，立即清空之前手动或遗留的旧收件人（如乙），
     * 若作者甲仍在群内且可发则自动加入唯一目标集合；否则切入仅引用不提醒静默态，绝不默默广播全群。
     */
    static ReplySelectionState resolveReplySelectionChange(
            String replyTo,
            String replyVersionId,
            String replyThreadId,
            String authorId,
            Map<String, Person> people,
            Collection<String> previousDestinations
    ) {
        String cleanReplyTo = replyTo == null ? "" : replyTo.trim();
        String cleanVer = replyVersionId == null ? "" : replyVersionId.trim();
        String cleanThread = replyThreadId == null ? "" : replyThreadId.trim();
        String cleanAuthor = authorId == null ? "" : authorId.trim();
        if (cleanReplyTo.isEmpty()) {
            return new ReplySelectionState("", "", "", "", ReplyNotifyMode.NOTIFY_AUTHOR,
                    previousDestinations, false);
        }
        boolean canTargetAuthor = !cleanAuthor.isEmpty()
                && !"owner".equals(cleanAuthor)
                && !"system".equals(cleanAuthor)
                && people != null
                && people.containsKey(cleanAuthor)
                && people.get(cleanAuthor) != null
                && people.get(cleanAuthor).canSend;
        if (canTargetAuthor) {
            return new ReplySelectionState(
                    cleanReplyTo, cleanVer, cleanThread, cleanAuthor,
                    ReplyNotifyMode.NOTIFY_AUTHOR,
                    Collections.singletonList(cleanAuthor),
                    false
            );
        }
        return new ReplySelectionState(
                cleanReplyTo, cleanVer, cleanThread, cleanAuthor,
                ReplyNotifyMode.QUOTE_ONLY,
                Collections.emptyList(),
                true
        );
    }

    /** 在「回复作者（通知甲）」与「仅引用材料（不提醒）」之间显式切换。 */
    static ReplySelectionState applyReplyNotifyMode(
            ReplySelectionState current,
            ReplyNotifyMode nextMode,
            Map<String, Person> people
    ) {
        ReplySelectionState base = current != null ? current : ReplySelectionState.empty();
        if (nextMode == ReplyNotifyMode.QUOTE_ONLY) {
            return new ReplySelectionState(
                    base.replyTo, base.replyVersionId, base.replyThreadId, base.replyAuthorId,
                    ReplyNotifyMode.QUOTE_ONLY,
                    Collections.emptyList(),
                    true
            );
        }
        boolean authorReachable = !base.replyAuthorId.isEmpty()
                && !"owner".equals(base.replyAuthorId)
                && !"system".equals(base.replyAuthorId)
                && people != null
                && people.containsKey(base.replyAuthorId)
                && people.get(base.replyAuthorId) != null
                && people.get(base.replyAuthorId).canSend;
        if (authorReachable) {
            return new ReplySelectionState(
                    base.replyTo, base.replyVersionId, base.replyThreadId, base.replyAuthorId,
                    ReplyNotifyMode.NOTIFY_AUTHOR,
                    Collections.singletonList(base.replyAuthorId),
                    false
            );
        }
        return new ReplySelectionState(
                base.replyTo, base.replyVersionId, base.replyThreadId, base.replyAuthorId,
                ReplyNotifyMode.QUOTE_ONLY,
                Collections.emptyList(),
                true
        );
    }

    /** 用户手动增减收件人、切全群或切仅讨论（不提醒）。 */
    static ReplySelectionState applyManualDestinations(
            ReplySelectionState current,
            Collection<String> chosen,
            boolean broadcastAll,
            boolean explicitSilent
    ) {
        ReplySelectionState base = current != null ? current : ReplySelectionState.empty();
        if (explicitSilent) {
            return new ReplySelectionState(
                    base.replyTo, base.replyVersionId, base.replyThreadId, base.replyAuthorId,
                    ReplyNotifyMode.QUOTE_ONLY,
                    Collections.emptyList(),
                    true
            );
        }
        if (broadcastAll) {
            return new ReplySelectionState(
                    base.replyTo, base.replyVersionId, base.replyThreadId, base.replyAuthorId,
                    base.notifyMode,
                    Collections.emptyList(),
                    false
            );
        }
        LinkedHashSet<String> clean = new LinkedHashSet<>();
        if (chosen != null) {
            for (String id : chosen) {
                if (id != null && !id.trim().isEmpty()) clean.add(id.trim());
            }
        }
        if (clean.isEmpty()) {
            return new ReplySelectionState(
                    base.replyTo, base.replyVersionId, base.replyThreadId, base.replyAuthorId,
                    ReplyNotifyMode.QUOTE_ONLY,
                    Collections.emptyList(),
                    true
            );
        }
        return new ReplySelectionState(
                base.replyTo, base.replyVersionId, base.replyThreadId, base.replyAuthorId,
                ReplyNotifyMode.NOTIFY_AUTHOR,
                clean,
                false
        );
    }

    /** 保留上次选定发送对象与离群/不可用安全校验结果（纯 JVM 可单测）。 */
    static final class StickyRecipientResolution {
        final List<String> keptDestinations;
        final List<String> removedUnavailableIds;
        final boolean explicitSilent;
        final boolean requiresRechooseNotice;
        final String noticeText;

        StickyRecipientResolution(
                List<String> keptDestinations,
                List<String> removedUnavailableIds,
                boolean explicitSilent,
                boolean requiresRechooseNotice,
                String noticeText
        ) {
            this.keptDestinations = keptDestinations == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(keptDestinations));
            this.removedUnavailableIds = removedUnavailableIds == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(removedUnavailableIds));
            this.explicitSilent = explicitSilent;
            this.requiresRechooseNotice = requiresRechooseNotice;
            this.noticeText = noticeText == null ? "" : noticeText;
        }
    }

    /**
     * 校验已选发送对象在最新群名册中的可用性（安全红线，纯 JVM 可单测）：
     * - 仍在群且可发送的成员 -> 保留，消除连发多条时的 3 次重复点选摩擦；
     * - 若成员已离群或不可用 -> 立即清除失效成员；若原本指定的对象全部离群/不可用，
     *   绝不静默回退为全员广播（BROADCAST_ALL），强制切入 explicitSilent=true 并给出重选提示！
     */
    static StickyRecipientResolution validateStickyDestinationsAgainstRoster(
            Collection<String> currentDestinations,
            Feed feed
    ) {
        if (currentDestinations == null || currentDestinations.isEmpty()) {
            return new StickyRecipientResolution(Collections.emptyList(), Collections.emptyList(), false, false, "");
        }
        if (feed == null || !feed.loaded) {
            return new StickyRecipientResolution(new ArrayList<>(currentDestinations), Collections.emptyList(), false, false, "");
        }
        List<String> kept = new ArrayList<>();
        List<String> removed = new ArrayList<>();
        for (String id : currentDestinations) {
            if (id == null || id.trim().isEmpty()) continue;
            String cleanId = id.trim();
            Person p = feed.people.get(cleanId);
            if (p != null && p.canSend) {
                if (!kept.contains(cleanId)) kept.add(cleanId);
            } else {
                if (!removed.contains(cleanId)) removed.add(cleanId);
            }
        }
        if (removed.isEmpty()) {
            return new StickyRecipientResolution(kept, Collections.emptyList(), false, false, "");
        }
        if (kept.isEmpty()) {
            return new StickyRecipientResolution(
                    Collections.emptyList(),
                    removed,
                    true,
                    true,
                    "上次选定的成员已离群或不可用，已清除选择，请重新指定成员"
            );
        }
        return new StickyRecipientResolution(
                kept,
                removed,
                false,
                false,
                "有 " + removed.size() + " 位已离群或不可用成员已自动移出发送对象"
        );
    }

    /**
     * 发送成功后的粘性收件人决议（纯 JVM 可单测）：
     * - 发送前定向选了成员 -> 保留仍可用的发送对象供连续发言；若全部离群/不可用，绝不静默广播全群！
     * - 发送前显式仅发讨论（不提醒）-> 维持不提醒静默态；
     * - 发送前全群广播 -> 保持全群态。
     */
    static StickyRecipientResolution resolvePostSendDestinations(
            ReplySelectionState beforeSend,
            Feed feed
    ) {
        ReplySelectionState base = beforeSend != null ? beforeSend : ReplySelectionState.empty();
        if (!base.destinations.isEmpty()) {
            return validateStickyDestinationsAgainstRoster(base.destinations, feed);
        }
        if (base.explicitSilent) {
            return new StickyRecipientResolution(Collections.emptyList(), Collections.emptyList(), true, false, "");
        }
        return new StickyRecipientResolution(Collections.emptyList(), Collections.emptyList(), false, false, "");
    }

    /**
     * 唯一事实源：草稿栏展示文案与提交给 ProjectRoomClient.send(...) 的 targets 严格共读同一份决定。
     */
    static EffectiveSendPlan buildEffectiveSendPlan(ReplySelectionState state, Feed feed) {
        ReplySelectionState sel = state != null ? state : ReplySelectionState.empty();
        Feed safeFeed = feed != null ? feed : new Feed();
        if (!sel.destinations.isEmpty()) {
            boolean allValid = true;
            for (String id : sel.destinations) {
                Person member = safeFeed.people.get(id);
                if (member == null || !member.canSend) {
                    allValid = false;
                    break;
                }
            }
            String names = sel.destinations.size() == 1
                    ? cleanHumanParticipantName(safeFeed.person(sel.destinations.get(0), "已选 1 个会话"), sel.destinations.get(0), safeFeed)
                    : "已选 " + sel.destinations.size() + " 个会话";
            String addrText = !allValid && safeFeed.loaded
                    ? "原收件人已变化 · 重新选择"
                    : "@ " + names + " · 修改";
            String sendText = !allValid && safeFeed.loaded ? "待选人" : "定向发";
            String hint = "仅提醒 " + names + "（不会广播全群）";
            return new EffectiveSendPlan(
                    SendMode.DIRECT_TARGETS,
                    sel.destinations,
                    false,
                    false,
                    allValid || !safeFeed.loaded,
                    addrText,
                    sendText,
                    hint
            );
        }
        if (sel.explicitSilent) {
            String addrText = sel.replyTo.isEmpty()
                    ? "仅发讨论（不提醒） · @ 谁"
                    : "仅引用（不提醒） · @ 谁";
            return new EffectiveSendPlan(
                    SendMode.EXPLICIT_SILENT_DISCUSSION,
                    Collections.emptyList(),
                    false,
                    true,
                    true,
                    addrText,
                    "仅发讨论",
                    "仅记录在群里，不会唤醒任何助手"
            );
        }
        List<String> allMembers = new ArrayList<>(safeFeed.people.keySet());
        boolean hasAnyMember = !allMembers.isEmpty();
        return new EffectiveSendPlan(
                SendMode.BROADCAST_ALL,
                allMembers,
                true,
                false,
                hasAnyMember,
                "@ 全群 " + allMembers.size() + " 人 · @ 谁",
                allMembers.size() > 1 ? "发到全群(" + allMembers.size() + ")" : "发到全群",
                "说点什么，或 @ 某位助手"
        );
    }

    static Draft buildDraftFromPlan(
            Project project,
            String text,
            ReplySelectionState state,
            EffectiveSendPlan plan,
            List<RoomAttachment> attachments,
            Feed feed,
            JSONObject pendingSend
    ) {
        return buildDraftFromPlan(project, text, state, plan, attachments, false, feed, pendingSend);
    }

    static Draft buildDraftFromPlan(
            Project project,
            String text,
            ReplySelectionState state,
            EffectiveSendPlan plan,
            List<RoomAttachment> attachments,
            boolean anonymous,
            Feed feed,
            JSONObject pendingSend
    ) {
        if (project == null) throw new IllegalStateException("请先选择一个群聊。");
        ReplySelectionState sel = state != null ? state : ReplySelectionState.empty();
        EffectiveSendPlan eff = plan != null ? plan : buildEffectiveSendPlan(sel, feed);
        List<String> targetIds = eff.mode == SendMode.DIRECT_TARGETS
                ? eff.targets
                : Collections.emptyList();
        return new Draft(
                project,
                text,
                sel.replyTo,
                sel.replyVersionId,
                targetIds,
                eff.silentNoWake,
                attachments,
                anonymous,
                "",
                false,
                feed,
                pendingSend
        );
    }

    /** 正常回复/指定成员/仅引用讨论一步直发；仅多成员全群广播或存在未核对冲突旧单时轻量提示确认。 */
    static boolean shouldConfirmBeforeSend(
            EffectiveSendPlan plan,
            JSONObject pendingSend,
            boolean reusingPendingRequest
    ) {
        if (pendingSend != null && !reusingPendingRequest) return true;
        return plan != null && plan.mode == SendMode.BROADCAST_ALL && plan.targets.size() > 1;
    }

    /**
     * 精确解析被点击的具体附件（GPT 断点 #3 根治）：
     * 同一条消息含多张附件时，按 attachmentId / url / mediaToken / sha256 / localPath / name 精确定位对应那一份。
     */
    static AttachmentTarget resolveClickedAttachment(
            Message rawMessage,
            HarnessV2Contracts.DualSpeedMessage uiMessage,
            RemoteCodexChat.Attachment clicked
    ) {
        String msgId = rawMessage != null && !rawMessage.id.isEmpty()
                ? rawMessage.id
                : (uiMessage != null ? uiMessage.id : "");
        if (clicked == null) return null;
        List<RemoteCodexChat.Attachment> sourceList = (rawMessage != null && !rawMessage.attachments.isEmpty())
                ? rawMessage.attachments
                : (uiMessage != null ? uiMessage.attachments : Collections.emptyList());
        int matchedIdx = findExactAttachmentIndex(sourceList, clicked);
        if (matchedIdx >= 0) {
            RemoteCodexChat.Attachment matched = sourceList.get(matchedIdx);
            return new AttachmentTarget(msgId, matchedIdx, matched.mergeWith(clicked));
        }
        return new AttachmentTarget(msgId, -1, clicked);
    }

    private static int findExactAttachmentIndex(
            List<RemoteCodexChat.Attachment> list,
            RemoteCodexChat.Attachment clicked
    ) {
        if (list == null || list.isEmpty() || clicked == null) return -1;
        if (!clicked.attachmentId.isEmpty()) {
            for (int i = 0; i < list.size(); i++) {
                RemoteCodexChat.Attachment a = list.get(i);
                if (a != null && clicked.attachmentId.equals(a.attachmentId)) return i;
            }
        }
        if (!clicked.remoteUrl.isEmpty()) {
            for (int i = 0; i < list.size(); i++) {
                RemoteCodexChat.Attachment a = list.get(i);
                if (a != null && clicked.remoteUrl.equals(a.remoteUrl)) return i;
            }
        }
        if (!clicked.mediaToken.isEmpty()) {
            for (int i = 0; i < list.size(); i++) {
                RemoteCodexChat.Attachment a = list.get(i);
                if (a != null && clicked.mediaToken.equals(a.mediaToken)) return i;
            }
        }
        if (!clicked.sha256.isEmpty()) {
            for (int i = 0; i < list.size(); i++) {
                RemoteCodexChat.Attachment a = list.get(i);
                if (a != null && clicked.sha256.equalsIgnoreCase(a.sha256)) return i;
            }
        }
        if (!clicked.localPath.isEmpty()) {
            for (int i = 0; i < list.size(); i++) {
                RemoteCodexChat.Attachment a = list.get(i);
                if (a != null && clicked.localPath.equals(a.localPath)) return i;
            }
        }
        if (!clicked.name.isEmpty()) {
            for (int i = 0; i < list.size(); i++) {
                RemoteCodexChat.Attachment a = list.get(i);
                if (a != null && clicked.name.equalsIgnoreCase(a.name)
                        && (clicked.sizeBytes <= 0L || a.sizeBytes <= 0L || clicked.sizeBytes == a.sizeBytes)) {
                    return i;
                }
            }
        }
        return -1;
    }

    /** 常规刷新自动核对 pendingSend：若最新群消息列表已命中同一 requestId 则返回该条真实记录以立即消解 pendingSend。 */
    static Message reconcilePendingSendWithFeed(JSONObject pendingSend, Feed feed) {
        if (pendingSend == null || feed == null) return null;
        String reqId = pendingSend.optString("requestId", "").trim();
        if (reqId.isEmpty()) return null;
        return feed.findByRequestId(reqId);
    }

    /** 纯逻辑处理审批回传结果（成功权威确认才消卡，失败保留卡片允许重试）。 */
    static boolean applyInlineApprovalOutcome(
            String approvalId,
            HarnessV2Contracts.ApprovalDecision decision,
            ExoRemoteClient.EngineApprovalResult res,
            DualSpeedGroupTimelineView.ApprovalLedger ledger,
            List<HarnessV2Contracts.InlineApprovalRequest> pendingList
    ) {
        if (approvalId == null || approvalId.trim().isEmpty() || decision == null) return false;
        boolean resolved = res != null && res.isAuthoritativelyResolved();
        if (resolved) {
            if (ledger != null) ledger.confirm(approvalId, decision);
            if (pendingList != null) {
                pendingList.removeIf(item -> item != null && approvalId.equals(item.approvalId));
            }
            return true;
        }
        if (ledger != null) ledger.retry(approvalId);
        return false;
    }

    static String formatInlineApprovalFailure(ExoRemoteClient.EngineApprovalResult res) {
        if (res == null) return "审批未能送达电脑，卡片已保留，请重试。";
        if ("conflict".equals(res.resolutionStatus)) {
            return "该审批状态已变化（可能已在电脑处理），卡片已保留，请刷新核对。";
        }
        if ("not_found".equals(res.resolutionStatus)) {
            return "电脑端未匹配到该审批单，卡片已保留。";
        }
        String err = res.error != null ? res.error.trim() : "";
        if (!err.isEmpty() && !err.contains("_")) {
            return "审批未能回传电脑（" + err + "），卡片已保留，请重试。";
        }
        return "审批未能送达电脑，卡片已保留，请检查电脑连接后重试。";
    }

    private final Activity app;
    private final boolean projectOnly;
    private final String initialProjectDir;
    private final UnifiedHarnessShellController shellController;
    private final InlineApprovalDispatcher approvalDispatcher;
    private final RemoteAttachmentStore attachmentStore;
    private final RecentSpacesStore recentSpaces;
    private final String pairKey;
    private final LinkedHashSet<String> expanded = new LinkedHashSet<>();
    private final LinkedHashSet<String> expandedThreads = new LinkedHashSet<>();
    private final LinkedHashSet<String> manuallyCollapsedThreads = new LinkedHashSet<>();
    private final LinkedHashSet<String> userParticipatedIds = new LinkedHashSet<>();
    private final LinkedHashSet<String> freshReplyThreads = new LinkedHashSet<>();
    private final LinkedHashSet<String> expandedBodies=new LinkedHashSet<>();
    private final ThemeManager theme;
    private final ProjectRoomClient client;
    private final ExoHostProfileStore.HostProfile roomHost;
    // The owning Activity receives the system picker result and owns this state.
    private final RemoteConversationState activityChats;
    private boolean viewingConversation;
    private final Dialog dialog;
    private final LinearLayout root, timeline, versionQuoteHost, inlineApprovalHost;
    private final LinearLayout replyModeBar, pendingVerifyBar, attachmentStrip;
    private final HorizontalScrollView attachmentScroll;
    private final DualSpeedGroupTimelineView dualTimeline;
    private final DualSpeedGroupTimelineView.ApprovalLedger approvalLedger =
            new DualSpeedGroupTimelineView.ApprovalLedger();
    private final List<HarnessV2Contracts.InlineApprovalRequest> pendingApprovals = new ArrayList<>();
    private final ScrollView scroll;
    private final Button title, refresh, older, send, address, invite, catchupBtn, expandAllBtn, anonymousBtn;
    private final FrameLayout leftNavBtnHost;
    private final Button closeBtn;
    private final FrameLayout attachBtn;
    private final TextView attachCountBadge;
    private final Button replyModeAuthorBtn, replyModeSilentBtn, verifyPendingBtn, resendPendingBtn, discardPendingBtn;
    private final TextView status, quote, pendingVerifyText;
    private final EditText editor;
    private final List<Dialog> childDialogs = new ArrayList<>();
    private final LinkedHashSet<String> destinations = new LinkedHashSet<>();
    private final List<RoomAttachment> draftAttachments = new ArrayList<>();
    private Feed feed = new Feed();
    private List<HarnessV2Contracts.DualSpeedMessage> renderedDualMessages = new ArrayList<>();
    private HarnessV2Contracts.CatchupBrief activeCatchupBrief;
    private boolean expandAllThreads = false;
    private boolean anonymousPostEnabled = false;
    private boolean currentTopicConclusionStale = false;
    private boolean stickyRecipientNeedsRechoose = false;
    private boolean initialRoomLoaded = false;
    private Project project;
    private String replyTo = "";
    private String replyVersionId = "";
    private String replyThreadId = "";
    private String replyAuthorId = "";
    private ReplyNotifyMode replyNotifyMode = ReplyNotifyMode.NOTIFY_AUTHOR;
    private boolean explicitSilentMode = false;
    private JSONObject pendingSend;
    private String pendingNotFoundRequestId = "";
    private Draft lastFailedDraft;
    private HarnessV2Contracts.UnifiedSessionItem roomItem;
    private boolean binding, positionReady, followLatest = true;
    private boolean forceScrollToBottomPending = false;
    private boolean pendingRoomReload = false;
    private boolean embeddedMode = false;
    private boolean embeddedAttached = false;
    private boolean hostResumed = true;
    private ViewGroup embeddedHost;
    private Runnable embeddedCloseCallback;
    private Runnable embeddedDrawerCallback;
    private RemoteConversationPane.QuickSwitcherCallback quickSwitcherCallback;
    private Dialog quickSwitcherDialog;
    private int readingY, anchorDelta;
    private String anchorId = "";
    private final Runnable saveAfterScroll = this::rememberRoom;
    private boolean manualLoading, backgroundPolling, sending, uploadingAttachment, verifyingPending;
    private String review="";
    private final java.util.Map<String,String> invitations=new java.util.HashMap<>();
    private int epoch;
    private int previewLoadEpoch;
    private long dialogGeneration;
    private final LinearLayout pushedPreviewStripHost;
    private final ExoStreamHub.RoomUpdateListener roomUpdateListener = this::onRoomUpdatePush;
    private final ExoStreamHub.PreviewUpdateListener previewUpdateListener = this::onPreviewUpdatePush;

    private void onPreviewUpdatePush(String wsDir, String versionId, String label, String kind) {
        if (app == null || app.isFinishing() || app.isDestroyed()) return;
        app.runOnUiThread(() -> {
            if (!isRoomActive() || project == null) return;
            if (!PushedPreviewLauncher.isRealWorkspaceDir(project.dir)) return;
            if (wsDir != null && !wsDir.trim().isEmpty()
                    && !ProjectRoomClient.sameWorkspaceDir(project.dir, wsDir)) return;
            refreshPushedPreviewsForProject(project);
        });
    }

    private void refreshPushedPreviewsForProject(final Project targetProject) {
        if (pushedPreviewStripHost == null) return;
        final int reqVer = ++previewLoadEpoch;
        if (targetProject == null || !PushedPreviewLauncher.isRealWorkspaceDir(targetProject.dir)) {
            pushedPreviewStripHost.removeAllViews();
            pushedPreviewStripHost.setVisibility(View.GONE);
            return;
        }
        final String targetDir = targetProject.dir;
        final ExoHostProfileStore.HostProfile host = roomHost;
        final Runnable onOpenAll = (app instanceof MainActivity)
                ? () -> ((MainActivity) app).openDesktopFilesPushedTab()
                : null;
        AppExecutors.runIo(() -> {
            ExoMobileFilesClient.PushedPreviewsResult res =
                    ExoMobileFilesClient.fetchPushedPreviews(app.getApplicationContext(), host, targetDir, 10);
            app.runOnUiThread(() -> {
                if (!isRoomActive() || reqVer != previewLoadEpoch || project != targetProject) return;
                if (res.ok && !res.items.isEmpty()) {
                    PushedPreviewLauncher.bindInlinePreviewStrip(pushedPreviewStripHost, res.items, theme, onOpenAll);
                } else {
                    pushedPreviewStripHost.removeAllViews();
                    pushedPreviewStripHost.setVisibility(View.GONE);
                }
            });
        });
    }

    private void onRoomUpdatePush(String wsDir, long roomSeq, String messageId, String reason) {
        if (app == null || app.isFinishing() || app.isDestroyed()) return;
        app.runOnUiThread(() -> {
            if (!isRoomActive() || project == null) return;
            if (!ProjectRoomClient.sameWorkspaceDir(project.dir, wsDir)) return;
            if (sending || manualLoading || backgroundPolling) {
                pendingRoomReload = true;
                return;
            }
            load(false, false);
        });
    }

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
        this.approvalDispatcher = DEFAULT_APPROVAL_DISPATCHER;
        this.attachmentStore = new RemoteAttachmentStore(activity);
        this.recentSpaces = RecentSpacesStore.global(activity);
        this.pairKey = host != null ? RemoteTurnStore.pairKey(host) : "";
        app = activity;
        theme = ThemeManager.load(activity);
        client = new ProjectRoomClient(app, host);
        roomHost = host;
        dialog = new Dialog(activity, theme.isDark ? android.R.style.Theme_DeviceDefault_NoActionBar
                : android.R.style.Theme_DeviceDefault_Light_NoActionBar);
        root = column();
        root.setBackgroundColor(color(theme.bg));
        root.setOnApplyWindowInsetsListener((v, i) -> {
            if (!embeddedMode) {
                v.setPadding(i.getSystemWindowInsetLeft(), i.getSystemWindowInsetTop(),
                        i.getSystemWindowInsetRight(), i.getSystemWindowInsetBottom());
            } else {
                v.setPadding(0, 0, 0, 0);
            }
            return i;
        });
        LinearLayout head = row();
        head.setBackgroundColor(color(theme.surface));
        head.setPadding(dp(10), dp(8), dp(10), dp(8));
        leftNavBtnHost = new FrameLayout(app);
        closeBtn = button("返回", false);
        closeBtn.setOnClickListener(v -> {
            if (handleBackPress()) return;
            if (embeddedMode) {
                requestCloseEmbedded();
            } else {
                dialog.dismiss();
            }
        });
        leftNavBtnHost.addView(closeBtn, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        head.addView(leftNavBtnHost);
        title = button("选择群聊", true);
        LinearLayout.LayoutParams titleLp = weighted();
        titleLp.setMargins(dp(8), 0, dp(8), 0);
        title.setOnClickListener(v -> {
            if (embeddedMode && quickSwitcherCallback != null) {
                openQuickSwitcher();
            } else {
                chooseProject(false);
            }
        });
        head.addView(title, titleLp);
        refresh = button("刷新", false);
        refresh.setOnClickListener(v -> {
            if (project == null) chooseProject(true);
            else load(false, true);
        });
        head.addView(refresh);
        ImageView rightPanelBtn = new ImageView(app);
        rightPanelBtn.setImageDrawable(MonoIcons.create(app, MonoIcons.Icon.SPLIT_PANE, 18, color(theme.textPrimary)));
        rightPanelBtn.setPadding(dp(8), dp(8), dp(8), dp(8));
        rightPanelBtn.setContentDescription("打开右侧工作栏");
        rightPanelBtn.setClickable(true);
        rightPanelBtn.setFocusable(true);
        rightPanelBtn.setOnClickListener(v -> {
            if (embeddedMode && quickSwitcherCallback != null) {
                quickSwitcherCallback.onOpenRightDrawer();
            }
        });
        LinearLayout.LayoutParams rpbLp = new LinearLayout.LayoutParams(dp(34), dp(34));
        rpbLp.setMarginStart(dp(6));
        head.addView(rightPanelBtn, rpbLp);
        root.addView(head);
        View headDiv = new View(app);
        headDiv.setBackgroundColor(color(theme.border));
        root.addView(headDiv, new LinearLayout.LayoutParams(-1, 1));
        pushedPreviewStripHost = column();
        pushedPreviewStripHost.setVisibility(View.GONE);
        root.addView(pushedPreviewStripHost, new LinearLayout.LayoutParams(-1, -2));
        status = label("正在连接配对的电脑…", false, 12f);
        status.setBackgroundColor(color(theme.surface));
        status.setPadding(dp(12), dp(5), dp(12), dp(5));
        status.setSingleLine(true);
        status.setEllipsize(TextUtils.TruncateAt.END);
        root.addView(status, new LinearLayout.LayoutParams(-1, -2));

        LinearLayout tools = row();
        tools.setBackgroundColor(color(theme.bg));
        tools.setPadding(dp(12), dp(6), dp(12), dp(6));
        catchupBtn = chipButton("消息速览", true);
        catchupBtn.setSingleLine(true);
        LinearLayout.LayoutParams cbLp = new LinearLayout.LayoutParams(0, -2, 1f);
        cbLp.setMarginEnd(dp(6));
        catchupBtn.setOnClickListener(v -> requestRoomCatchupBrief());
        tools.addView(catchupBtn, cbLp);
        expandAllBtn = chipButton("看全部", false);
        expandAllBtn.setSingleLine(true);
        LinearLayout.LayoutParams ebLp = new LinearLayout.LayoutParams(0, -2, 1f);
        ebLp.setMarginEnd(dp(6));
        expandAllBtn.setOnClickListener(v -> {
            expandAllThreads = !expandAllThreads;
            if (shellController != null) shellController.showAllMessages(expandAllThreads);
            expandAllBtn.setText(expandAllThreads ? "收起讨论" : "看全部");
            renderDualSpeedTimeline();
        });
        tools.addView(expandAllBtn, ebLp);
        invite = chipButton("拉助手", false);
        invite.setSingleLine(true);
        invite.setOnClickListener(v -> inviteDialog());
        tools.addView(invite, new LinearLayout.LayoutParams(0, -2, 1f));
        root.addView(tools);
        scroll = new ScrollView(app);
        scroll.setBackgroundColor(color(theme.bg));
        scroll.setClipToPadding(false);
        scroll.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> {
            int oldH = ob - ot;
            int newH = b - t;
            if (oldH > 0 && newH > 0 && newH < oldH
                    && (followLatest || isEditorFocused())) {
                scroll.post(this::scrollToBottomNow);
            }
        });
        LinearLayout container = column();
        container.setPadding(dp(6), dp(4), dp(6), dp(18));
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

        replyModeBar = row();
        replyModeBar.setBackgroundColor(color(theme.surface));
        replyModeBar.setPadding(dp(10), dp(2), dp(10), dp(4));
        replyModeBar.setVisibility(View.GONE);
        replyModeAuthorBtn = chipButton("回复作者", true);
        replyModeAuthorBtn.setOnClickListener(v -> switchReplyNotifyMode(ReplyNotifyMode.NOTIFY_AUTHOR));
        LinearLayout.LayoutParams rmaLp = new LinearLayout.LayoutParams(-2, -2);
        rmaLp.setMarginEnd(dp(6));
        replyModeBar.addView(replyModeAuthorBtn, rmaLp);
        replyModeSilentBtn = chipButton("仅引用不提醒", false);
        replyModeSilentBtn.setOnClickListener(v -> switchReplyNotifyMode(ReplyNotifyMode.QUOTE_ONLY));
        replyModeBar.addView(replyModeSilentBtn, new LinearLayout.LayoutParams(-2, -2));
        root.addView(replyModeBar);

        pendingVerifyBar = row();
        pendingVerifyBar.setBackgroundColor(color(theme.amberSoftHex()));
        pendingVerifyBar.setPadding(dp(10), dp(6), dp(10), dp(6));
        pendingVerifyBar.setVisibility(View.GONE);
        pendingVerifyText = label("", false, 12f);
        pendingVerifyText.setTextColor(color(theme.amberTextHex()));
        pendingVerifyText.setMaxLines(2);
        pendingVerifyBar.addView(pendingVerifyText, weighted());
        verifyPendingBtn = chipButton("查一下", true);
        verifyPendingBtn.setOnClickListener(v -> verifyPendingSendByRequestId());
        LinearLayout.LayoutParams vpLp = new LinearLayout.LayoutParams(-2, -2);
        vpLp.setMarginStart(dp(6));
        pendingVerifyBar.addView(verifyPendingBtn, vpLp);
        resendPendingBtn = chipButton("重新发送", true);
        resendPendingBtn.setVisibility(View.GONE);
        resendPendingBtn.setOnClickListener(v -> resendVerifiedMissingPending());
        LinearLayout.LayoutParams rpLp = new LinearLayout.LayoutParams(-2, -2);
        rpLp.setMarginStart(dp(6));
        pendingVerifyBar.addView(resendPendingBtn, rpLp);
        discardPendingBtn = chipButton("忽略", false);
        discardPendingBtn.setVisibility(View.GONE);
        discardPendingBtn.setOnClickListener(v -> {
            if (lastFailedDraft != null) {
                feed.removeOptimisticByRequestId(lastFailedDraft.requestId);
                lastFailedDraft = null;
                renderDualSpeedTimeline();
            }
            pendingSend = null;
            pendingNotFoundRequestId = "";
            rememberRoom();
            sync();
        });
        LinearLayout.LayoutParams dpLp = new LinearLayout.LayoutParams(-2, -2);
        dpLp.setMarginStart(dp(4));
        pendingVerifyBar.addView(discardPendingBtn, dpLp);
        root.addView(pendingVerifyBar);

        attachmentScroll = new HorizontalScrollView(app);
        attachmentScroll.setBackgroundColor(color(theme.surface));
        attachmentScroll.setHorizontalScrollBarEnabled(false);
        attachmentScroll.setPadding(dp(10), dp(4), dp(10), dp(2));
        attachmentScroll.setVisibility(View.GONE);
        attachmentStrip = row();
        attachmentScroll.addView(attachmentStrip);
        root.addView(attachmentScroll);

        LinearLayout recipientRow = row();
        recipientRow.setBackgroundColor(color(theme.surface));
        recipientRow.setPadding(dp(10), dp(6), dp(10), dp(2));
        address = chipButton("@ 谁", true);
        address.setOnClickListener(v -> pickTargets());
        LinearLayout.LayoutParams addrLp = weighted();
        addrLp.setMarginEnd(dp(6));
        recipientRow.addView(address, addrLp);
        anonymousBtn = chipButton("匿名发言", false);
        anonymousBtn.setVisibility(View.GONE);
        anonymousBtn.setOnClickListener(v -> {
            anonymousPostEnabled = !anonymousPostEnabled;
            rememberRoom();
            sync();
        });
        LinearLayout.LayoutParams anonLp = new LinearLayout.LayoutParams(-2, -2);
        anonLp.setMarginEnd(dp(6));
        recipientRow.addView(anonymousBtn, anonLp);
        Button latest = chipButton("回到最新", false);
        latest.setOnClickListener(v -> scroll.post(() -> scroll.scrollTo(0, dualTimeline.getHeight() + dp(128))));
        recipientRow.addView(latest);
        root.addView(recipientRow);
        LinearLayout composer = row();
        composer.setBackgroundColor(color(theme.surface));
        composer.setPadding(dp(10), dp(4), dp(10), dp(10));
        attachBtn = AdaptiveCameraLauncher.createUnifiedPlusButton(
                app,
                theme,
                "添加附件：拍照、相册或文件",
                v -> openUnifiedRoomAttachmentSheet());
        attachCountBadge = new TextView(app);
        attachCountBadge.setTextSize(9.5f);
        attachCountBadge.setTypeface(null, Typeface.BOLD);
        attachCountBadge.setGravity(Gravity.CENTER);
        attachCountBadge.setTextColor(color(theme.primaryBtnFg));
        GradientDrawable badgeBg = new GradientDrawable();
        badgeBg.setShape(GradientDrawable.OVAL);
        badgeBg.setColor(color(theme.primaryBtnBg));
        attachCountBadge.setBackground(badgeBg);
        attachCountBadge.setVisibility(View.GONE);
        FrameLayout.LayoutParams acbLp = new FrameLayout.LayoutParams(dp(16), dp(16), Gravity.TOP | Gravity.END);
        attachBtn.addView(attachCountBadge, acbLp);
        LinearLayout.LayoutParams atLp = new LinearLayout.LayoutParams(dp(40), dp(40));
        atLp.setMarginEnd(dp(8));
        composer.addView(attachBtn, atLp);
        editor = input("说点什么，或 @ 某位助手");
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
            if (binding || !positionReady || !isRoomActive()) return;
            rememberPosition();
            root.removeCallbacks(saveAfterScroll);
            root.postDelayed(saveAfterScroll, 180);
        });
    }

    private boolean isRoomActive() {
        if (app == null || app.isFinishing() || app.isDestroyed()) return false;
        if (embeddedMode) {
            return embeddedAttached && root.getParent() != null;
        }
        return dialog != null && dialog.isShowing();
    }

    private String spaceIdFor(Project p) {
        if (p == null) return "";
        return "@all".equals(p.dir)
                ? RecentSpacesStore.globalRoomSpaceId(pairKey)
                : RecentSpacesStore.roomSpaceId(pairKey, p.dir);
    }

    String getCurrentSpaceId() {
        return spaceIdFor(project);
    }

    boolean hasUnsentDraft() {
        String txt = editor != null && editor.getText() != null ? editor.getText().toString().trim() : "";
        return !txt.isEmpty() || !draftAttachments.isEmpty();
    }

    private boolean isScrollAtBottom() {
        if (scroll == null || scroll.getChildCount() == 0) return true;
        int contentH = scroll.getChildAt(0).getHeight();
        int viewH = scroll.getHeight();
        if (contentH <= viewH) return true;
        return (scroll.getScrollY() + viewH) >= (contentH - dp(56));
    }

    private void scrollToBottomNow() {
        if (scroll == null) return;
        followLatest = true;
        scroll.post(() -> {
            if (!isRoomActive() || scroll.getChildCount() == 0) return;
            int targetY = Math.max(0, scroll.getChildAt(0).getHeight() - scroll.getHeight() + dp(128));
            scroll.scrollTo(0, targetY);
            readingY = Math.max(0, scroll.getScrollY());
        });
    }

    void setHostResumed(boolean resumed) {
        hostResumed = resumed;
        if (resumed && isRoomActive() && project != null) {
            schedule();
            if (!sending && !manualLoading && !backgroundPolling) {
                load(false, false);
            }
        } else if (!resumed) {
            rememberRoom();
            root.removeCallbacks(poll);
        }
    }

    boolean handleBackPress() {
        if (quickSwitcherDialog != null && quickSwitcherDialog.isShowing()) {
            quickSwitcherDialog.dismiss();
            quickSwitcherDialog = null;
            return true;
        }
        if (!childDialogs.isEmpty()) {
            Dialog top = childDialogs.remove(childDialogs.size() - 1);
            if (top != null && top.isShowing()) {
                top.dismiss();
                return true;
            }
        }
        if (shellController != null && shellController.handleBackPress()) {
            syncExpandedThreadsFromShell();
            renderDualSpeedTimeline();
            return true;
        }
        return false;
    }

    void triggerRefreshFromRightDrawer() {
        if (!isRoomActive()) return;
        if (project == null) chooseProject(true);
        else load(false, true);
    }

    void triggerCatchupFromRightDrawer() {
        if (!isRoomActive()) return;
        requestRoomCatchupBrief();
    }

    void triggerInviteFromRightDrawer() {
        if (!isRoomActive()) return;
        inviteDialog();
    }

    void triggerToggleExpandAllFromRightDrawer() {
        if (!isRoomActive()) return;
        expandAllThreads = !expandAllThreads;
        if (shellController != null) shellController.showAllMessages(expandAllThreads);
        if (expandAllBtn != null) expandAllBtn.setText(expandAllThreads ? "收起讨论" : "看全部");
        renderDualSpeedTimeline();
    }

    private void requestCloseEmbedded() {
        rememberRoom();
        Runnable cb = embeddedCloseCallback;
        if (cb != null) {
            cb.run();
        } else {
            detachEmbedded();
        }
    }

    void openCreateTopicDialogFromHost() {
        showCreateTopicGroupDialog();
    }

    private void openQuickSwitcher() {
        if (quickSwitcherCallback == null || app.isFinishing() || app.isDestroyed()) return;
        rememberRoom();
        List<RecentSpacesStore.SpaceEntry> spaces = (app instanceof MainActivity)
                ? ((MainActivity) app).buildUnifiedMessagesEntriesSnapshot()
                : QuickSpaceSwitcherSheet.buildMergedSpacesForSwitcher(recentSpaces, pairKey);
        if (quickSwitcherDialog != null && quickSwitcherDialog.isShowing()) {
            quickSwitcherDialog.dismiss();
        }
        quickSwitcherDialog = QuickSpaceSwitcherSheet.show(
                app,
                theme,
                getCurrentSpaceId(),
                spaces,
                false,
                true,
                new QuickSpaceSwitcherSheet.Callback() {
                    @Override
                    public void onSwitchSpace(RecentSpacesStore.SpaceEntry entry) {
                        quickSwitcherDialog = null;
                        if (entry == null || entry.spaceId.equals(getCurrentSpaceId())) return;
                        if ((entry.spaceKind == RecentSpacesStore.SpaceKind.GLOBAL_ROOM
                                || entry.spaceKind == RecentSpacesStore.SpaceKind.PROJECT_ROOM)
                                && !entry.workspaceDir.isEmpty()) {
                            List<Project> cached = recentSpaces != null
                                    ? recentSpaces.loadRoomProjects(pairKey)
                                    : Collections.emptyList();
                            Project matched = resolvePreloadedProject(null, entry.workspaceDir, cached);
                            if (matched != null) {
                                open(matched);
                                return;
                            }
                        }
                        if (quickSwitcherCallback != null) {
                            quickSwitcherCallback.onSwitchSpace(entry);
                        }
                    }

                    @Override
                    public void onLongPressSpace(RecentSpacesStore.SpaceEntry entry) {
                        quickSwitcherDialog = null;
                        if (quickSwitcherCallback != null) quickSwitcherCallback.onLongPressSpace(entry);
                    }

                    @Override
                    public void onReturnToInbox() {
                        quickSwitcherDialog = null;
                        if (quickSwitcherCallback != null) quickSwitcherCallback.onReturnToInbox();
                    }

                    @Override
                    public void onNewLocalChat() {
                        quickSwitcherDialog = null;
                        if (quickSwitcherCallback != null) quickSwitcherCallback.onNewLocalChat();
                    }

                    @Override
                    public void onManageLocalSessions() {
                        quickSwitcherDialog = null;
                        if (quickSwitcherCallback != null) quickSwitcherCallback.onManageLocalSessions();
                    }

                    @Override
                    public void onCreateTopicRoom() {
                        quickSwitcherDialog = null;
                        showCreateTopicGroupDialog();
                    }

                    @Override
                    public void onDismissed() {
                        quickSwitcherDialog = null;
                    }
                }
        );
    }

    void attachEmbedded(
            ViewGroup hostContainer,
            Project preloadedProject,
            String initialDir,
            Runnable onRequestClose,
            RemoteConversationPane.QuickSwitcherCallback onSwitchRequested
    ) {
        attachEmbedded(hostContainer, preloadedProject, initialDir, onRequestClose, onSwitchRequested, null);
    }

    void attachEmbedded(
            ViewGroup hostContainer,
            Project preloadedProject,
            String initialDir,
            Runnable onRequestClose,
            RemoteConversationPane.QuickSwitcherCallback onSwitchRequested,
            Runnable onOpenDrawer
    ) {
        if (hostContainer == null) return;
        final long myGeneration = DIALOG_GUARD.claim();
        dialogGeneration = myGeneration;
        embeddedMode = true;
        embeddedAttached = true;
        hostResumed = true;
        embeddedHost = hostContainer;
        embeddedCloseCallback = onRequestClose;
        embeddedDrawerCallback = onOpenDrawer;
        quickSwitcherCallback = onSwitchRequested;
        applyLeftNavButtonForMode();

        root.setPadding(0, 0, 0, 0);
        if (root.getParent() instanceof ViewGroup) {
            ((ViewGroup) root.getParent()).removeView(root);
        }
        hostContainer.removeAllViews();
        hostContainer.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        ExoStreamHub.addRoomUpdateListener(roomUpdateListener);
        ExoStreamHub.addPreviewUpdateListener(previewUpdateListener);
        sync();

        String targetDir = (initialDir != null && !initialDir.trim().isEmpty())
                ? initialDir.trim()
                : initialProjectDir;
        List<Project> cachedProjects = recentSpaces != null
                ? recentSpaces.loadRoomProjects(pairKey)
                : Collections.emptyList();
        Project immediate = resolvePreloadedProject(preloadedProject, targetDir, cachedProjects);
        if (immediate == null && !targetDir.isEmpty()) {
            // 即便缓存尚未预热，也直接按 targetDir 构造轻占位 Project 直连 history，彻底跳过多余 loadProjects()
            try {
                JSONObject stub = new JSONObject()
                        .put("workspaceDir", targetDir)
                        .put("title", cleanHumanRoomTitle("", targetDir));
                immediate = new Project(stub);
            } catch (Throwable ignored) {}
        }
        if (immediate != null) {
            open(immediate);
        } else {
            chooseProject(true);
        }
    }

    void detachEmbedded() {
        if (!embeddedMode && !embeddedAttached) return;
        epoch++;
        embeddedAttached = false;
        hostResumed = false;
        ExoStreamHub.removeRoomUpdateListener(roomUpdateListener);
        ExoStreamHub.removePreviewUpdateListener(previewUpdateListener);
        root.removeCallbacks(poll);
        root.removeCallbacks(saveAfterScroll);
        if (quickSwitcherDialog != null && quickSwitcherDialog.isShowing()) {
            try { quickSwitcherDialog.dismiss(); } catch (Throwable ignored) {}
        }
        quickSwitcherDialog = null;
        dismissChildDialogs();
        boolean stillActive = DIALOG_GUARD.releaseIfActive(dialogGeneration);
        if (stillActive) {
            rememberRoom();
        }
        if (project != null && !feed.messages.isEmpty()) {
            ROOM_FEED_CACHE.put(feedCacheKey(pairKey, project.dir), feed);
        }
        roomItem = null;
        project = null;
        if (embeddedHost != null && root.getParent() == embeddedHost) {
            embeddedHost.removeView(root);
        } else if (root.getParent() instanceof ViewGroup) {
            ((ViewGroup) root.getParent()).removeView(root);
        }
        embeddedHost = null;
        embeddedCloseCallback = null;
        embeddedDrawerCallback = null;
        quickSwitcherCallback = null;
    }

    private void applyLeftNavButtonForMode() {
        if (leftNavBtnHost == null) return;
        leftNavBtnHost.removeAllViews();
        if (embeddedMode && embeddedDrawerCallback != null) {
            ImageView drawerBtn = new ImageView(app);
            drawerBtn.setImageDrawable(MonoIcons.create(app, MonoIcons.Icon.MENU, 20, color(theme.textPrimary)));
            drawerBtn.setPadding(dp(8), dp(8), dp(8), dp(8));
            drawerBtn.setContentDescription("展开左侧栏");
            drawerBtn.setClickable(true);
            drawerBtn.setFocusable(true);
            drawerBtn.setOnClickListener(v -> {
                if (embeddedDrawerCallback != null) embeddedDrawerCallback.run();
            });
            leftNavBtnHost.addView(drawerBtn, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));
        } else {
            leftNavBtnHost.addView(closeBtn, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        }
    }

    private boolean isEditorFocused() {
        return editor != null && editor.hasFocus();
    }

    void onKeyboardShown() {
        if (!isRoomActive() || scroll == null) return;
        if (followLatest || isEditorFocused()) {
            scroll.post(this::scrollToBottomNow);
        }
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
        if (dialogGeneration > 0L && !DIALOG_GUARD.isCurrent(dialogGeneration)) return;
        root.removeCallbacks(saveAfterScroll);
        String draftStr = editor.getText().toString();
        if (project != null && recentSpaces != null) {
            String sid = spaceIdFor(project);
            recentSpaces.updateScroll(sid, readingY, anchorId);
            recentSpaces.updateDraft(sid, draftStr);
        }
        if (project != null && !feed.messages.isEmpty()) {
            ROOM_FEED_CACHE.put(feedCacheKey(pairKey, project.dir), feed);
        }
        JSONObject state = new JSONObject();
        try {
            state.put("selected", new JSONArray(destinations));
            state.put("pending", pendingSend);
            state.put("followLatest", followLatest);
            state.put("replyAuthorId", replyAuthorId);
            state.put("replyNotifyMode", replyNotifyMode.name());
            state.put("explicitSilent", explicitSilentMode);
            state.put("anonymousPost", anonymousPostEnabled);
            if (!draftAttachments.isEmpty()) {
                JSONArray attArr = new JSONArray();
                for (RoomAttachment att : draftAttachments) {
                    try {
                        attArr.put(att.toPersistJson());
                    } catch (Exception ignored) {}
                }
                state.put("draftAttachments", attArr);
            }
        } catch (JSONException badState) {
            tell("未能保存本群草稿和收件人。");
            return;
        }
        shellController.rememberRoom(roomItem, readingY, anchorId, anchorDelta,
                draftStr, replyTo, replyVersionId, replyThreadId, state);
    }

    private void restorePosition(Project chosen) {
        // post() can run before Android measures the first batch of message rows.
        scroll.getViewTreeObserver().addOnPreDrawListener(new android.view.ViewTreeObserver.OnPreDrawListener() {
            @Override public boolean onPreDraw() {
                scroll.getViewTreeObserver().removeOnPreDrawListener(this);
                if (project != chosen || !isRoomActive()) return true;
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
        return isRoomActive();
    }

    void dismiss() {
        if (embeddedMode) {
            detachEmbedded();
        } else if (dialog != null && dialog.isShowing()) {
            dialog.dismiss();
        }
    }

    void show() {
        final long myGeneration = DIALOG_GUARD.claim();
        dialogGeneration = myGeneration;
        embeddedMode = false;
        embeddedAttached = false;
        hostResumed = true;
        dialog.setContentView(root, new ViewGroup.LayoutParams(-1, -1));
        ExoStreamHub.addRoomUpdateListener(roomUpdateListener);
        ExoStreamHub.addPreviewUpdateListener(previewUpdateListener);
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
            hostResumed = false;
            ExoStreamHub.removeRoomUpdateListener(roomUpdateListener);
        ExoStreamHub.removePreviewUpdateListener(previewUpdateListener);
            root.removeCallbacks(poll);
            root.removeCallbacks(saveAfterScroll);
            dismissChildDialogs();
            boolean stillActive = DIALOG_GUARD.releaseIfActive(myGeneration);
            if (stillActive) {
                rememberRoom();
            }
            if (project != null && !feed.messages.isEmpty()) {
                ROOM_FEED_CACHE.put(feedCacheKey(pairKey, project.dir), feed);
            }
            roomItem = null;
            project = null;
            if (app instanceof MainActivity) {
                ((MainActivity) app).onProjectRoomDialogDismissed(this);
            }
            editor.setText("");
            pendingSend = null;
            pendingNotFoundRequestId = "";
            draftAttachments.clear();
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
        List<Project> cachedProjects = recentSpaces != null
                ? recentSpaces.loadRoomProjects(pairKey)
                : Collections.emptyList();
        Project immediate = resolvePreloadedProject(null, initialProjectDir, cachedProjects);
        if (immediate != null) {
            open(immediate);
        } else {
            chooseProject(true);
        }
    }

    private void dismissChildDialogs() {
        for (Dialog d : new ArrayList<>(childDialogs)) {
            try {
                if (d != null && d.isShowing()) d.dismiss();
            } catch (Throwable ignored) {}
        }
        childDialogs.clear();
    }

    /** 主题化圆角弹窗构建器（零裸 AlertDialog.Builder）。 */
    private Dialog showRoomThemedDialog(
            String titleText,
            String messageText,
            View bodyView,
            String positiveLabel,
            Runnable onPositive,
            String neutralLabel,
            Runnable onNeutral,
            String negativeLabel,
            Runnable onNegative
    ) {
        Dialog dlg = new Dialog(app, theme.isDark
                ? android.R.style.Theme_DeviceDefault_Dialog
                : android.R.style.Theme_DeviceDefault_Light_Dialog);
        dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

        LinearLayout card = column();
        card.setPadding(dp(18), dp(16), dp(18), dp(14));
        card.setBackground(cardBg(theme.surface, theme.borderStrong, 18));

        if (titleText != null && !titleText.isEmpty()) {
            TextView tvTitle = label(titleText, true, 16f);
            tvTitle.setPadding(0, 0, 0, dp(4));
            card.addView(tvTitle);
        }
        if (messageText != null && !messageText.isEmpty()) {
            ScrollView msgScroll = new ScrollView(app);
            TextView tvMsg = label(messageText, false, 13.8f);
            tvMsg.setTextColor(color(theme.textPrimary));
            tvMsg.setLineSpacing(dp(3), 1f);
            tvMsg.setPadding(0, dp(4), 0, dp(8));
            msgScroll.addView(tvMsg);
            LinearLayout.LayoutParams mlp = new LinearLayout.LayoutParams(-1, -2);
            mlp.topMargin = dp(4);
            mlp.bottomMargin = dp(8);
            card.addView(msgScroll, mlp);
        }
        if (bodyView != null) {
            LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(-1, -2);
            blp.topMargin = dp(6);
            blp.bottomMargin = dp(10);
            card.addView(bodyView, blp);
        }

        LinearLayout btnBar = row();
        btnBar.setPadding(0, dp(4), 0, 0);
        btnBar.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        if (neutralLabel != null && !neutralLabel.isEmpty()) {
            Button neu = chipButton(neutralLabel, false);
            neu.setOnClickListener(v -> {
                dlg.dismiss();
                if (onNeutral != null) onNeutral.run();
            });
            LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(-2, -2);
            nlp.setMarginEnd(dp(6));
            btnBar.addView(neu, nlp);
        }
        if (negativeLabel != null && !negativeLabel.isEmpty()) {
            Button neg = button(negativeLabel, false);
            neg.setOnClickListener(v -> {
                dlg.dismiss();
                if (onNegative != null) onNegative.run();
            });
            LinearLayout.LayoutParams neglp = new LinearLayout.LayoutParams(-2, -2);
            neglp.setMarginEnd(dp(6));
            btnBar.addView(neg, neglp);
        }
        if (positiveLabel != null && !positiveLabel.isEmpty()) {
            Button pos = button(positiveLabel, true);
            pos.setOnClickListener(v -> {
                dlg.dismiss();
                if (onPositive != null) onPositive.run();
            });
            btnBar.addView(pos);
        }
        if (btnBar.getChildCount() > 0) {
            card.addView(btnBar);
        }

        dlg.setContentView(card);
        dlg.setOnDismissListener(d -> childDialogs.remove(dlg));
        childDialogs.add(dlg);
        dlg.show();
        Window win = dlg.getWindow();
        if (win != null) {
            win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            int screenW = app.getResources().getDisplayMetrics().widthPixels;
            int maxW = Math.min(dp(420), Math.round(screenW * 0.90f));
            win.setLayout(maxW, WindowManager.LayoutParams.WRAP_CONTENT);
        }
        return dlg;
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
            if (!shouldPollRoom(isRoomActive(), hostResumed, viewingConversation)) return;
            if (!manualLoading && !backgroundPolling && !sending && project != null) {
                load(false, false);
            } else {
                schedule();
            }
        }
    };
    private void schedule() {
        root.removeCallbacks(poll);
        if (shouldPollRoom(isRoomActive(), hostResumed, viewingConversation) && project != null) {
            long delay = computeRoomPollDelayMs(ExoStreamHub.hasActiveRoomPush());
            root.postDelayed(poll, delay);
        }
    }
    private <T> void async(Callable<T> work, Consumer<T> success, boolean write) {
        async(work, success, write, false, null);
    }
    private <T> void async(Callable<T> work, Consumer<T> success, boolean write, boolean silentBackgroundPoll) {
        async(work, success, write, silentBackgroundPoll, null);
    }
    private <T> void async(Callable<T> work, Consumer<T> success, boolean write, boolean silentBackgroundPoll,
                           Consumer<Exception> onError) {
        final int version = epoch;
        final long gen = dialogGeneration;
        if (write) sending = true;
        else if (silentBackgroundPoll) backgroundPolling = true;
        else manualLoading = true;
        sync();
        AppExecutors.runIo(() -> {
            T output = null;
            String failure = "";
            Exception caught = null;
            boolean stale = false;
            boolean explicitHonestFailure = false;
            try { output = work.call(); }
            catch (Exception e) {
                caught = e;
                stale = e instanceof RosterChanged;
                explicitHonestFailure = e instanceof AnonymousUnsupportedException
                        || e instanceof OutcomeUnknownException;
                failure = e instanceof IllegalStateException && e.getMessage() != null
                        ? e.getMessage() : "暂时无法连接这台电脑。";
            }
            final T value = output;
            final String problem = failure;
            final Exception errObj = caught;
            final boolean changed = stale;
            final boolean keepExactMessage = explicitHonestFailure;
            app.runOnUiThread(() -> {
                if (version != epoch || !DIALOG_GUARD.isCurrent(gen)
                        || !isRoomActive()) return;
                if (write) sending = false;
                else if (silentBackgroundPoll) backgroundPolling = false;
                else manualLoading = false;
                if (problem.isEmpty()) success.accept(value);
                else {
                    if (changed) review = problem;
                    if (!silentBackgroundPoll || write) {
                        setStatusNotice(problem + (write && !changed && !keepExactMessage ? " 请先刷新核对，未重发。" : ""));
                    }
                    if (write) Toast.makeText(app, status.getText(), Toast.LENGTH_LONG).show();
                    if (onError != null && errObj != null) onError.accept(errObj);
                }
                sync();
                if (pendingRoomReload && !sending && !manualLoading && !backgroundPolling && project != null) {
                    pendingRoomReload = false;
                    load(false, false);
                    return;
                }
                schedule();
            });
        });
    }

    private ReplySelectionState currentReplySelectionState() {
        return new ReplySelectionState(
                replyTo, replyVersionId, replyThreadId, replyAuthorId,
                replyNotifyMode, destinations, explicitSilentMode);
    }

    private void applyReplySelectionState(ReplySelectionState next) {
        ReplySelectionState s = next != null ? next : ReplySelectionState.empty();
        replyTo = s.replyTo;
        replyVersionId = s.replyVersionId;
        replyThreadId = s.replyThreadId;
        replyAuthorId = s.replyAuthorId;
        replyNotifyMode = s.notifyMode;
        explicitSilentMode = s.explicitSilent;
        destinations.clear();
        destinations.addAll(s.destinations);
    }

    private void switchReplyNotifyMode(ReplyNotifyMode mode) {
        stickyRecipientNeedsRechoose = false;
        ReplySelectionState next = applyReplyNotifyMode(currentReplySelectionState(), mode, feed.people);
        applyReplySelectionState(next);
        rememberRoom();
        sync();
    }

    private void clearReplyReference() {
        replyTo = "";
        replyVersionId = "";
        replyThreadId = "";
        replyAuthorId = "";
        replyNotifyMode = ReplyNotifyMode.NOTIFY_AUTHOR;
        if (explicitSilentMode && destinations.isEmpty() && !stickyRecipientNeedsRechoose) {
            explicitSilentMode = false;
        }
        rememberRoom();
        sync();
    }

    private void applyStickyRosterValidation(boolean notifyUser) {
        if (destinations.isEmpty() || !feed.loaded) return;
        StickyRecipientResolution res = validateStickyDestinationsAgainstRoster(destinations, feed);
        if (res.removedUnavailableIds.isEmpty()) {
            stickyRecipientNeedsRechoose = false;
            return;
        }
        destinations.clear();
        destinations.addAll(res.keptDestinations);
        if (res.requiresRechooseNotice) {
            // 安全红线：上次选定的成员全部离群/不可用，绝不静默回退为全员广播！
            explicitSilentMode = true;
            stickyRecipientNeedsRechoose = true;
            if (notifyUser && !res.noticeText.isEmpty()) {
                setStatusNotice(res.noticeText);
                tell(res.noticeText);
            }
        } else if (notifyUser && !res.noticeText.isEmpty()) {
            tell(res.noticeText);
        }
        rememberRoom();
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

    private void setStatusNotice(String text) {
        String clean = text == null ? "" : text.trim();
        status.setText(clean);
        status.setVisibility(clean.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void clearStatusNotice() {
        setStatusNotice("");
    }

    private void requestRoomCatchupBrief() {
        if (project == null) return;
        final Project chosen = project;
        final String roomId = chosen.dir;
        final String sinceId = CommandCoordinator.getSharedUtilityState().cursor(roomId);
        setStatusNotice("正在整理消息速览…");
        final boolean[] usedRecentFallback = {false};
        async(() -> {
            LocalUtilityToolPack.DesktopTransportPort port = null;
            try {
                if (PairedUpdate.hasEncryptedUpdateChannel(roomHost)
                        && !ConfigManager.isCleanShieldStealthActive(app)) {
                    port = LocalUtilityToolPack.pairedDesktop(app, roomHost, Collections.emptyList());
                }
            } catch (Throwable ignored) {}
            HarnessV2Contracts.CatchupBrief result = LocalUtilityToolPack.fetchReturnCatchup(
                    roomId, sinceId, port, CommandCoordinator.getSharedUtilityState());
            if ((result == null || result.bullets.isEmpty()) && sinceId != null && !sinceId.isEmpty()) {
                HarnessV2Contracts.CatchupBrief recent = LocalUtilityToolPack.fetchReturnCatchup(
                        roomId, "", port, CommandCoordinator.getSharedUtilityState());
                if (recent != null && !recent.bullets.isEmpty()) {
                    usedRecentFallback[0] = true;
                    return recent;
                }
            }
            return result;
        }, brief -> {
            if (project != chosen) return;
            activeCatchupBrief = brief;
            if (brief == null || brief.bullets.isEmpty()) {
                setStatusNotice("当前群里暂时还没有可汇总的对话进展。");
            } else if (usedRecentFallback[0]) {
                setStatusNotice("暂无新增未读，为你整理了近期 " + brief.bullets.size() + " 条关键进展，点任意一条可跳回原话。");
            } else {
                setStatusNotice("已整理 " + brief.bullets.size() + " 条消息速览，点任意一条可跳回原话。");
            }
            renderDualSpeedTimeline();
            if (brief != null && !brief.bullets.isEmpty()) {
                followLatest = false;
                scroll.post(() -> {
                    if (isRoomActive() && project == chosen) scroll.scrollTo(0, 0);
                });
            }
        }, false);
    }

    private final DualSpeedGroupTimelineView.TimelineCallbacks dualTimelineCallbacks =
            new DualSpeedGroupTimelineView.TimelineCallbacks() {
                @Override
                public void onToggleThread(String threadId, boolean expand) {
                    if (expand) {
                        expandedThreads.add(threadId);
                        manuallyCollapsedThreads.remove(threadId);
                        freshReplyThreads.remove(threadId);
                    } else {
                        expandedThreads.remove(threadId);
                        manuallyCollapsedThreads.add(threadId);
                    }
                    if (shellController != null) shellController.setThreadExpanded(threadId, expand);
                    renderDualSpeedTimeline();
                }

                @Override
                public void onMemberSelected(HarnessV2Contracts.DualSpeedMessage message) {
                    handleSenderSelection(message, () -> {
                        Message raw = feed.messages.get(message.id);
                        if (raw != null) openMember(raw, message.sessionId);
                    }, ProjectRoomDialog.this::tell);
                }

                @Override
                public void onAnonymousSenderClicked(HarnessV2Contracts.DualSpeedMessage message) {
                    handleSenderSelection(message, null, ProjectRoomDialog.this::tell);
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
                    stickyRecipientNeedsRechoose = false;
                    Message raw = refMessageId != null ? feed.messages.get(refMessageId) : null;
                    String authorId = raw != null ? raw.fromId : "";
                    ReplySelectionState next = resolveReplySelectionChange(
                            refMessageId, refVersionId, threadId, authorId, feed.people, destinations);
                    applyReplySelectionState(next);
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
                            tell("当前记录中找不到这条原文，正在核对群记录…");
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
                    if (request == null || decision == null || request.approvalId.isEmpty()) return;
                    final long gen = dialogGeneration;
                    final int ver = epoch;
                    final String wsDir = currentRoomSpaceId();
                    final String wireChoice = mapDecisionToWireChoice(decision);
                    setStatusNotice("正在向电脑回传确认结果…");
                    approvalDispatcher.resolve(app, request.approvalId, wireChoice, "", wsDir, res ->
                            app.runOnUiThread(() -> {
                                if (!DIALOG_GUARD.isCurrent(gen) || ver != epoch
                                        || !isRoomActive()) {
                                    return;
                                }
                                boolean resolved = applyInlineApprovalOutcome(
                                        request.approvalId, decision, res, approvalLedger, pendingApprovals);
                                if (resolved) {
                                    AccessPolicyManager.recordInlineDecision(request.approvalId, decision);
                                    setApprovalReceipt(request.approvalId, decision);
                                    if (shellController != null) {
                                        shellController.dispatchInlineApproval(request.approvalId, decision);
                                    }
                                    String labelText = decision == HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE
                                            ? "已允许本次" : "已拒绝";
                                    setStatusNotice("已通知电脑：" + labelText);
                                    tell("已通知电脑：" + labelText);
                                } else {
                                    setApprovalReceipt(request.approvalId, null);
                                    String errMsg = formatInlineApprovalFailure(res);
                                    setStatusNotice(errMsg);
                                    tell(errMsg);
                                }
                            }));
                }

                @Override
                public void onContextualActionPrimary(HarnessV2Contracts.ContextualActionCard card) {
                    handleDelegateActionCard(card);
                }

                @Override
                public void onContextualActionSecondary(HarnessV2Contracts.ContextualActionCard card) {
                    handleSaveMemoryActionCard(card);
                }

                @Override
                public void onCancelVersionLockedReply() {
                    clearReplyReference();
                }

                @Override
                public void onAttachmentPreviewRequested(
                        HarnessV2Contracts.DualSpeedMessage message,
                        RemoteCodexChat.Attachment attachment
                ) {
                    Message raw = message != null ? feed.messages.get(message.id) : null;
                    AttachmentTarget target = resolveClickedAttachment(raw, message, attachment);
                    if (target == null) {
                        tell("未能识别所点击的附件。");
                        return;
                    }
                    openRoomAttachment(target);
                }
            };

    private HarnessV2Contracts.DualSpeedMessage findRenderedMessageById(String messageId) {
        if (messageId == null || messageId.trim().isEmpty()) return null;
        String cleanId = messageId.trim();
        for (HarnessV2Contracts.DualSpeedMessage m : renderedDualMessages) {
            if (m != null && cleanId.equals(m.id)) return m;
        }
        return null;
    }

    private void refreshThoughtConclusionStaleQuietly(final Project targetProject) {
        if (targetProject == null) return;
        final String dir = targetProject.dir;
        if (!targetProject.isCustomGroup && !dir.startsWith("group-") && !dir.startsWith("thought-")) {
            return;
        }
        final int ver = epoch;
        final long gen = dialogGeneration;
        AppExecutors.runIo(() -> {
            try {
                ThoughtTopicSnapshot snap = client.fetchThoughtTopic(dir);
                final boolean stale = isConclusionStaleForDelegation(snap, false);
                app.runOnUiThread(() -> {
                    if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                            || !isRoomActive() || project != targetProject) {
                        return;
                    }
                    currentTopicConclusionStale = stale;
                });
            } catch (Throwable ignored) {}
        });
    }

    private void handleDelegateActionCard(HarnessV2Contracts.ContextualActionCard card) {
        if (card == null || project == null) return;
        final Project chosen = project;
        boolean allowed = guardDelegateBeforeLaunch(currentTopicConclusionStale, null, warnMsg -> {
            setStatusNotice(warnMsg);
            showRoomThemedDialog(
                    "原结论已陈旧",
                    warnMsg,
                    null,
                    "刷新最新楼层",
                    () -> {
                        currentTopicConclusionStale = false;
                        load(false, true);
                        refreshThoughtConclusionStaleQuietly(chosen);
                    },
                    null,
                    null,
                    "知道了",
                    null
            );
        });
        if (!allowed) {
            return;
        }
        final HarnessV2Contracts.DualSpeedMessage msg = findRenderedMessageById(card.targetSessionId);
        if (msg == null) {
            tell("未找到对应的讨论楼层，请刷新后重试。");
            return;
        }
        final String delegatePrompt = buildDelegatePromptFromRoomMessage(chosen, msg);
        LinearLayout body = column();
        EditText promptEdit = input("确认或补充给电脑的执行指令");
        promptEdit.setText(delegatePrompt);
        promptEdit.setMaxLines(6);
        body.addView(promptEdit);
        showRoomThemedDialog(
                "转给电脑执行",
                "已自动带出当前楼层原文与讨论上下文，可直接发给电脑执行或带入群草稿。",
                body,
                "发给电脑执行",
                () -> {
                    String finalPrompt = promptEdit.getText().toString().trim();
                    if (finalPrompt.isEmpty()) {
                        tell("执行指令不能为空。");
                        return;
                    }
                    final int ver = epoch;
                    final long gen = dialogGeneration;
                    final String roomTitle = cleanHumanRoomTitle(chosen);
                    final String roomId = chosen.dir;
                    setStatusNotice("正在转给电脑执行…");
                    AppExecutors.runIo(() -> {
                        ExoRemoteClient.DelegateResult dr = ExoRemoteClient.delegateEngineeringCommandToExo(
                                app.getApplicationContext(), finalPrompt, roomId, roomTitle);
                        app.runOnUiThread(() -> {
                            if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                                    || !isRoomActive()) {
                                return;
                            }
                            if (dr != null && dr.accepted) {
                                String okMsg = dr.pending
                                        ? "已转给电脑排队处理，完成后会在电脑汇报或离线回复中通知你。"
                                        : "电脑已收到并开始处理这项讨论结论。";
                                setStatusNotice(okMsg);
                                tell(okMsg);
                            } else {
                                String reason = (dr != null && dr.humanReason != null && !dr.humanReason.trim().isEmpty())
                                        ? dr.humanReason.trim()
                                        : "未能转给电脑执行，请检查电脑连接后重试。";
                                setStatusNotice(reason);
                                tell(reason);
                            }
                        });
                    });
                },
                "带入草稿",
                () -> {
                    String draftText = promptEdit.getText().toString().trim();
                    if (!draftText.isEmpty()) {
                        editor.setText(draftText);
                        editor.setSelection(draftText.length());
                    }
                    dualTimelineCallbacks.onInterjectThread(msg.threadId, msg.id, msg.refVersionId);
                },
                "取消",
                null
        );
    }

    private void handleSaveMemoryActionCard(HarnessV2Contracts.ContextualActionCard card) {
        if (card == null || project == null) return;
        final Project chosen = project;
        final HarnessV2Contracts.DualSpeedMessage msg = findRenderedMessageById(card.targetSessionId);
        if (msg == null || msg.text.trim().isEmpty()) {
            tell("未找到可沉淀的讨论内容。");
            return;
        }
        final String roomTitle = cleanHumanRoomTitle(chosen);
        final String cardTitle = roomTitle + " · 讨论结论";
        final String bodyText = msg.text.trim();
        final String domain = chosen.isCustomGroup ? "mobile-notes" : "work";
        final ExoMemorySyncClient.MemorySourceProvenance provenance =
                buildMemoryProvenanceFromRoomMessage(chosen, msg);
        final int ver = epoch;
        final long gen = dialogGeneration;
        setStatusNotice("正在存进记忆…");
        AppExecutors.runIo(() -> {
            DualMemoryVault.appendDreamingMemory(
                    app.getApplicationContext(),
                    "experience",
                    cardTitle,
                    bodyText,
                    false,
                    provenance.sourceRoomId,
                    provenance.sourceThreadId,
                    provenance.sourceMessageId
            );
            ExoRemoteClient.MemoryProposeResult res = ExoMemorySyncClient.proposeMemoryCardToDesktop(
                    app.getApplicationContext(), domain, cardTitle, bodyText, provenance);
            app.runOnUiThread(() -> {
                if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                        || !isRoomActive()) {
                    return;
                }
                String tip = (res != null && res.synced)
                        ? "已存进记忆，并同步到电脑（已记录来源讨论）。"
                        : "已存进手机记忆（已记录来源讨论，连上电脑后可同步）。";
                setStatusNotice(tip);
                tell(tip);
            });
        });
    }

    private void renderDualSpeedTimeline() {
        String roomId = currentRoomSpaceId();
        HarnessV2Contracts.SpaceKind kind = currentSpaceKind();
        renderedDualMessages = normalizeMessagesForHumanDisplay(
                feed.toDualSpeedMessages(roomId, kind), feed);
        if (!roomId.isEmpty() && !renderedDualMessages.isEmpty()) {
            try {
                CommandCoordinator.getSharedUtilityState().setTimeline(roomId, renderedDualMessages);
            } catch (Throwable ignored) {}
        }
        java.util.Map<String, DualSpeedGroupTimelineView.MessageReceipts> receipts =
                DualSpeedGroupTimelineView.receiptIndex(
                        roomId, kind, renderedDualMessages, feed.toAuthorizedRoomMessagesJson());
        java.util.Map<String, String> messageDetails = extractMessageDetails(feed);
        java.util.Map<String, HarnessV2Contracts.ContextualActionCard> actionCards =
                buildContextualActionCards(renderedDualMessages, feed);
        dualTimeline.setFreshReplyThreadIds(freshReplyThreads);
        dualTimeline.renderTimeline(
                renderedDualMessages,
                expandedThreads,
                expandAllThreads,
                theme,
                dualTimelineCallbacks,
                activeCatchupBrief,
                actionCards,
                receipts,
                messageDetails
        );
        if (renderedDualMessages.isEmpty()) {
            timeline.setVisibility(View.VISIBLE);
            timeline.removeAllViews();
            timeline.addView(label(
                    initialRoomLoaded
                            ? "当前群里还没有消息。可以直接发言，或点上方「拉助手」加入成员。"
                            : "正在同步最近群消息…",
                    false,
                    14f));
        } else {
            timeline.setVisibility(View.GONE);
            timeline.removeAllViews();
        }
        renderInlineApprovals();
    }

    private void sync() {
        title.setEnabled(!sending && !manualLoading);
        refresh.setEnabled(!sending && !manualLoading);
        catchupBtn.setEnabled(project != null && !sending && !manualLoading);
        expandAllBtn.setEnabled(project != null && !sending && !manualLoading);
        invite.setEnabled(project != null && !sending && !manualLoading && review.isEmpty());
        invite.setText(feed.pending.isEmpty() ? "拉助手" : "拉助手(" + feed.pending.size() + ")");
        older.setVisibility(feed.cursor.isEmpty() ? View.GONE : View.VISIBLE);
        older.setEnabled(!manualLoading && !sending);
        editor.setEnabled(project != null && !sending);
        boolean canAttach = project != null && !sending && !uploadingAttachment
                && draftAttachments.size() < ProjectRoomClient.MAX_ATTACHMENTS;
        attachBtn.setEnabled(canAttach);
        attachBtn.setAlpha(canAttach ? 1.0f : 0.48f);
        if (uploadingAttachment) {
            attachCountBadge.setText("…");
            attachCountBadge.setVisibility(View.VISIBLE);
        } else if (!draftAttachments.isEmpty()) {
            attachCountBadge.setText(String.valueOf(draftAttachments.size()));
            attachCountBadge.setVisibility(View.VISIBLE);
        } else {
            attachCountBadge.setVisibility(View.GONE);
        }

        ReplySelectionState sel = currentReplySelectionState();
        EffectiveSendPlan plan = buildEffectiveSendPlan(sel, feed);
        boolean needsRechoose = stickyRecipientNeedsRechoose && destinations.isEmpty();
        boolean missingQuote = feed.loaded && !replyTo.isEmpty() && !feed.messages.containsKey(replyTo);
        // 后台 8 秒静默轮询（backgroundPolling）严禁锁死发送键和选人按钮
        boolean canSendNow = project != null && !sending && !manualLoading && !uploadingAttachment
                && review.isEmpty() && plan.recipientsValid && !missingQuote;
        send.setEnabled(canSendNow);
        send.setAlpha(canSendNow ? 1.0f : 0.48f);
        address.setEnabled(project != null && !sending && !manualLoading && review.isEmpty());
        send.setText(sending ? "发送中" : uploadingAttachment ? "上传中" : !review.isEmpty() ? "请刷新"
                : needsRechoose ? "待选人"
                : !plan.recipientsValid ? "待选人" : missingQuote ? "待核对" : plan.sendButtonText);
        address.setText(needsRechoose ? "上次对象已离开 · 重新 @ 谁" : plan.addressButtonText);
        boolean showAnonChip = (project != null && project.anonymousMode) || anonymousPostEnabled;
        anonymousBtn.setVisibility(showAnonChip ? View.VISIBLE : View.GONE);
        anonymousBtn.setEnabled(project != null && !sending);
        anonymousBtn.setText(anonymousPostEnabled ? "匿名发言：开" : "匿名发言：关");
        styleModeChip(anonymousBtn, anonymousPostEnabled);
        String hintBase = needsRechoose ? "上次选定的成员已离群或不可用，请先重新指定成员" : plan.editorHint;
        editor.setHint(draftAttachments.isEmpty()
                ? (anonymousPostEnabled ? "匿名发言中 · " + hintBase : hintBase)
                : "可补充说明，或直接点发送附件 · " + hintBase);

        // 精简为唯一 1 层被引用预览条（合并原版本条 + 取消引用条 + 提醒模式条，彻底消灭 4 层堆叠）
        versionQuoteHost.removeAllViews();
        quote.setVisibility(View.GONE);
        replyModeBar.setVisibility(View.GONE);
        if (!replyTo.isEmpty()) {
            Message source = feed.messages.get(replyTo);
            String sourceAuthor = source == null ? "" : cleanHumanParticipantName(source.from, source.fromId, feed);
            String cleanPreview = source == null
                    ? "引用原话暂未加载"
                    : DualSpeedGroupTimelineView.extractSingleLayerQuotePreview(source.text, 32);
            String shortVer = DualSpeedGroupTimelineView.formatHumanShortVersion(replyVersionId);
            String headLabel = !shortVer.isEmpty()
                    ? ("回复" + shortVer)
                    : (sourceAuthor.isEmpty() ? "引用消息" : ("回复 " + sourceAuthor));
            String oneLineCaption = cleanPreview.isEmpty() ? headLabel : (headLabel + "：" + cleanPreview);

            LinearLayout bar = row();
            bar.setBackground(cardBg(theme.accentSoftHex(), theme.border, 12));
            bar.setPadding(dp(10), dp(5), dp(6), dp(5));

            TextView captionView = label(oneLineCaption, false, 12.5f);
            captionView.setTextColor(color(theme.accentTextHex()));
            captionView.setSingleLine(true);
            captionView.setEllipsize(TextUtils.TruncateAt.END);
            captionView.setPadding(0, dp(2), dp(6), dp(2));
            captionView.setOnClickListener(v -> dualTimelineCallbacks.onOriginalRequested(replyTo, replyVersionId));
            bar.addView(captionView, weighted());

            Person author = !replyAuthorId.isEmpty() ? feed.people.get(replyAuthorId) : null;
            boolean authorSendable = author != null && author.canSend;
            boolean notifyAuthorActive = authorSendable && !explicitSilentMode
                    && destinations.size() == 1 && destinations.contains(replyAuthorId);
            TextView modePill = label(notifyAuthorActive ? "提醒对方" : "仅引用", true, 11.2f);
            modePill.setSingleLine(true);
            modePill.setPadding(dp(8), dp(3), dp(8), dp(3));
            modePill.setTextColor(color(notifyAuthorActive ? theme.primaryBtnFg : theme.textSecondary));
            modePill.setBackground(cardBg(notifyAuthorActive ? theme.primaryBtnBg : theme.surface, theme.border, 99));
            modePill.setEnabled(authorSendable && !sending);
            modePill.setAlpha(authorSendable ? 1.0f : 0.55f);
            modePill.setOnClickListener(v -> switchReplyNotifyMode(
                    notifyAuthorActive ? ReplyNotifyMode.QUOTE_ONLY : ReplyNotifyMode.NOTIFY_AUTHOR));
            LinearLayout.LayoutParams mplp = new LinearLayout.LayoutParams(-2, -2);
            mplp.setMarginEnd(dp(4));
            bar.addView(modePill, mplp);

            TextView cancelQuoteBtn = label("×", true, 15f);
            cancelQuoteBtn.setTextColor(color(theme.textSecondary));
            cancelQuoteBtn.setPadding(dp(6), dp(2), dp(6), dp(2));
            cancelQuoteBtn.setContentDescription("取消引用");
            cancelQuoteBtn.setOnClickListener(v -> clearReplyReference());
            bar.addView(cancelQuoteBtn);

            versionQuoteHost.addView(bar, new LinearLayout.LayoutParams(-1, -2));
            versionQuoteHost.setVisibility(View.VISIBLE);
        } else {
            versionQuoteHost.setVisibility(View.GONE);
        }

        if (pendingSend != null && !pendingSend.optString("requestId", "").trim().isEmpty()) {
            String pendingId = pendingSend.optString("requestId", "").trim();
            boolean confirmedMissing = pendingId.equals(pendingNotFoundRequestId);
            pendingVerifyBar.setVisibility(View.VISIBLE);
            pendingVerifyText.setText(formatPendingVerifyBannerText(verifyingPending, confirmedMissing));
            verifyPendingBtn.setVisibility(View.VISIBLE);
            verifyPendingBtn.setEnabled(!verifyingPending && !sending);
            verifyPendingBtn.setText(verifyingPending ? "核对中" : "查一下");
            resendPendingBtn.setText("重新发送");
            resendPendingBtn.setVisibility(confirmedMissing ? View.VISIBLE : View.GONE);
            resendPendingBtn.setEnabled(confirmedMissing && !verifyingPending && !sending);
            discardPendingBtn.setVisibility(confirmedMissing ? View.VISIBLE : View.GONE);
            discardPendingBtn.setEnabled(!verifyingPending && !sending);
        } else if (lastFailedDraft != null) {
            pendingVerifyBar.setVisibility(View.VISIBLE);
            pendingVerifyText.setText("刚才的消息未能发出去，点右侧一键重试");
            verifyPendingBtn.setVisibility(View.GONE);
            resendPendingBtn.setText("重新发送");
            resendPendingBtn.setVisibility(View.VISIBLE);
            resendPendingBtn.setEnabled(!sending);
            discardPendingBtn.setVisibility(View.VISIBLE);
            discardPendingBtn.setEnabled(!sending);
        } else {
            pendingVerifyBar.setVisibility(View.GONE);
        }

        renderDraftAttachments();
    }

    private void styleModeChip(Button b, boolean active) {
        b.setTextColor(color(active ? theme.accentTextHex() : theme.textSecondary));
        b.setBackground(cardBg(active ? theme.accentSoftHex() : theme.surface,
                active ? theme.accent : theme.border, 99));
    }

    private void renderDraftAttachments() {
        attachmentStrip.removeAllViews();
        if (draftAttachments.isEmpty()) {
            attachmentScroll.setVisibility(View.GONE);
            return;
        }
        attachmentScroll.setVisibility(View.VISIBLE);
        for (int i = 0; i < draftAttachments.size(); i++) {
            final int idx = i;
            final RoomAttachment att = draftAttachments.get(i);
            LinearLayout chip = row();
            chip.setBackground(cardBg(theme.inputBg, theme.border, 12));
            chip.setPadding(dp(8), dp(4), dp(6), dp(4));
            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(-2, -2);
            if (i > 0) clp.setMarginStart(dp(6));
            chip.setLayoutParams(clp);
            TextView nameView = label((att.isImage() ? "[图] " : "[文件] ") + att.name, false, 12f);
            nameView.setSingleLine(true);
            nameView.setMaxWidth(dp(160));
            nameView.setEllipsize(TextUtils.TruncateAt.END);
            nameView.setOnClickListener(v -> openRoomAttachment(new AttachmentTarget("", idx, att.toUiAttachment())));
            chip.addView(nameView);
            TextView rm = label("×", true, 13f);
            rm.setPadding(dp(6), dp(2), dp(4), dp(2));
            rm.setEnabled(!sending && !uploadingAttachment);
            rm.setOnClickListener(v -> {
                if (sending || uploadingAttachment || idx >= draftAttachments.size()) return;
                draftAttachments.remove(idx);
                rememberRoom();
                sync();
            });
            chip.addView(rm);
            attachmentStrip.addView(chip);
        }
    }

    private void chooseProject(boolean initial) {
        if (manualLoading || sending) return;
        async(client::loadProjects, projects -> {
            if (projects.isEmpty()) { setStatusNotice("电脑当前没有可打开的群聊。"); return; }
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
                if (current == null) { setStatusNotice("电脑没有可打开的项目群，请点上方切换总群。"); return; }
                open(current);
                return;
            }
            if (initial) {
                Project all = projects.get(0);
                for (Project p : projects) if ("@all".equals(p.dir)) all = p;
                open(all);
                return;
            }
            ScrollView listScroll = new ScrollView(app);
            LinearLayout listBox = column();
            listScroll.addView(listBox);
            final Dialog[] pickerRef = new Dialog[1];
            for (Project p : projects) {
                String labelText = cleanHumanRoomTitle(p)
                        + (p.anonymousMode ? " · 匿名讨论" : "")
                        + (p.active ? " · 当前项目" : "");
                TextView rowView = label(labelText, project != null && project.dir.equals(p.dir), 14.5f);
                rowView.setTextColor(color(theme.textPrimary));
                rowView.setPadding(dp(12), dp(11), dp(12), dp(11));
                rowView.setBackground(cardBg(
                        project != null && project.dir.equals(p.dir) ? theme.accentSoftHex() : theme.inputBg,
                        theme.border, 12));
                LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(-1, -2);
                rlp.bottomMargin = dp(6);
                rowView.setLayoutParams(rlp);
                rowView.setOnClickListener(v -> {
                    if (pickerRef[0] != null) pickerRef[0].dismiss();
                    if (project != null && project.dir.equals(p.dir)) return;
                    open(p);
                });
                listBox.addView(rowView);
            }
            LinearLayout wrap = column();
            wrap.addView(listScroll, new LinearLayout.LayoutParams(-1, dp(280)));
            pickerRef[0] = showRoomThemedDialog(
                    "选择总群或话题",
                    "",
                    wrap,
                    "新建自由话题",
                    this::showCreateTopicGroupDialog,
                    null,
                    null,
                    "取消",
                    null
            );
        }, false);
    }

    /** 自由话题创建失败时的诚实反馈文案（纯 JVM 可单测）：明确区分匿名不支持与网络未确认，绝不静默降级进实名群。 */
    static String formatCreateTopicFailureMessage(Throwable err, boolean anonymousMode) {
        if (err instanceof AnonymousUnsupportedException) {
            String msg = err.getMessage() != null ? err.getMessage().trim() : "";
            return !msg.isEmpty() ? msg : "当前电脑版本暂不支持匿名讨论，已停止创建，绝不会改发进实名真群。";
        }
        if (err instanceof OutcomeUnknownException) {
            String msg = err.getMessage() != null ? err.getMessage().trim() : "";
            return !msg.isEmpty() ? msg : "创建请求网络未确认，未自动重试或另建新群，请先刷新列表核对。";
        }
        String raw = err instanceof IllegalStateException && err.getMessage() != null
                ? err.getMessage().trim() : "";
        if (anonymousMode) {
            if (!raw.isEmpty()) {
                return raw.contains("实名") ? raw : (raw + "（已停止创建，未改发进实名真群。）");
            }
            return "匿名话题创建未完成，已停止提交，绝不会改发进实名真群。";
        }
        return !raw.isEmpty() ? raw : "暂时无法创建自由话题，请检查电脑连接后重试。";
    }

    private void showCreateTopicGroupDialog() {
        if (sending || manualLoading) return;
        LinearLayout box = column();
        TextView hint = label("无需选择本地项目目录，输入话题名称即可发起自由讨论帖。", false, 12.5f);
        box.addView(hint);

        EditText titleInput = input("话题名称（如：架构方案评审）");
        titleInput.setSingleLine(true);
        LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(-1, -2);
        tlp.topMargin = dp(6);
        tlp.bottomMargin = dp(8);
        box.addView(titleInput, tlp);

        CheckBox cbAnon = new CheckBox(app);
        cbAnon.setText("匿名讨论（公布前隐藏各自名字）");
        cbAnon.setTextColor(color(theme.textPrimary));
        cbAnon.setTextSize(13f);
        box.addView(cbAnon);

        CheckBox cbBlind = new CheckBox(app);
        cbBlind.setText("首轮各自独立回答，互不干扰");
        cbBlind.setTextColor(color(theme.textPrimary));
        cbBlind.setTextSize(13f);
        box.addView(cbBlind);

        List<String> seedMembers = new ArrayList<>();
        for (Person p : feed.people.values()) {
            if (p == null || !p.canSend) continue;
            if (!p.hostId.isEmpty() && !p.sessionId.isEmpty()) {
                seedMembers.add(p.hostId + ":" + p.sessionId);
            } else if (!p.id.isEmpty() && p.id.contains(":")) {
                seedMembers.add(p.id);
            }
        }

        showRoomThemedDialog(
                "新建自由话题帖",
                "",
                box,
                "创建并进入",
                () -> {
                    String topicTitle = titleInput.getText().toString().trim();
                    if (topicTitle.isEmpty()) {
                        tell("请输入话题名称。");
                        return;
                    }
                    boolean anonMode = cbAnon.isChecked();
                    boolean blindFirst = cbBlind.isChecked();
                    String reqId = UUID.randomUUID().toString();
                    String originRoomId = currentRoomSpaceId();
                    setStatusNotice(anonMode ? "正在创建匿名讨论话题…" : "正在创建自由话题帖…");
                    async(() -> {
                        try {
                            return client.createTopicGroup(
                                    topicTitle, seedMembers, anonMode, blindFirst, reqId, originRoomId);
                        } catch (Exception err) {
                            String honestMsg = formatCreateTopicFailureMessage(err, anonMode);
                            if (err instanceof AnonymousUnsupportedException) {
                                throw new AnonymousUnsupportedException(honestMsg);
                            }
                            if (err instanceof OutcomeUnknownException) {
                                throw new OutcomeUnknownException(honestMsg);
                            }
                            throw new IllegalStateException(honestMsg);
                        }
                    }, created -> {
                        tell("已创建自由话题帖「" + cleanHumanRoomTitle(created) + "」");
                        open(created);
                    }, true);
                },
                null,
                null,
                "取消",
                null
        );
    }
    private void open(Project next) {
        rememberRoom();
        binding = true;
        positionReady = false;
        epoch++;
        manualLoading = false;
        backgroundPolling = false;
        pendingRoomReload = false;
        forceScrollToBottomPending = false;
        verifyingPending = false;
        uploadingAttachment = false;
        lastFailedDraft = null;
        project = next;
        review = "";
        activeCatchupBrief = null;
        currentTopicConclusionStale = false;
        expanded.clear();
        expandedThreads.clear();
        manuallyCollapsedThreads.clear();
        userParticipatedIds.clear();
        freshReplyThreads.clear();
        expandedBodies.clear();
        draftAttachments.clear();
        String cleanTitle = cleanHumanRoomTitle(next);
        title.setText(cleanTitle + "  ▾");
        title.setContentDescription("切换群聊，当前为" + cleanTitle);

        // 0ms 热缓存秒开：优先从静态 LRU 恢复最近 6 个群的 Feed 快照
        Feed cachedFeed = ROOM_FEED_CACHE.get(feedCacheKey(pairKey, next.dir));
        boolean hasCachedFeed = cachedFeed != null && !cachedFeed.messages.isEmpty();
        initialRoomLoaded = hasCachedFeed;
        stickyRecipientNeedsRechoose = false;
        feed = hasCachedFeed ? cachedFeed : new Feed();

        destinations.clear();
        roomItem = new HarnessV2Contracts.UnifiedSessionItem(
                next.dir, currentSpaceKind(), roomHost != null ? roomHost.hostId : "", cleanTitle, next.dir, next.dir,
                HarnessV2Contracts.LiveState.REPLIED, false, 0, System.currentTimeMillis());
        Runnable syncSpace = () -> shellController.selectPairedRoom(roomItem, roomHost);
        if (app instanceof MainActivity) {
            ((MainActivity) app).runInsideRoomDialogSpaceSync(syncSpace);
        } else {
            syncSpace.run();
        }
        if (recentSpaces != null) {
            RecentSpacesStore.SpaceKind sk = "@all".equals(next.dir)
                    ? RecentSpacesStore.SpaceKind.GLOBAL_ROOM
                    : RecentSpacesStore.SpaceKind.PROJECT_ROOM;
            recentSpaces.recordVisit(RecentSpacesStore.SpaceEntry.builder(spaceIdFor(next), sk)
                    .pairKey(pairKey)
                    .workspaceDir(next.dir)
                    .title(cleanTitle)
                    .subtitle(!next.lastPreview.isEmpty() ? next.lastPreview
                            : (next.memberCount > 0 ? next.memberCount + " 位成员" : "点击进入群聊"))
                    .lastActivityMs(next.lastAtMs > 0L ? next.lastAtMs : System.currentTimeMillis())
                    .build());
        }
        JSONObject state = shellController.roomSnapshot(roomItem);
        JSONObject room = state.optJSONObject("room");
        if (room == null) room = new JSONObject();
        JSONArray selected = room.optJSONArray("selected");
        for (int i = 0; selected != null && i < selected.length(); i++) {
            String sid = selected.optString(i, "").trim();
            if (!sid.isEmpty()) destinations.add(sid);
        }
        pendingSend = room.optJSONObject("pending");
        pendingNotFoundRequestId = "";
        replyAuthorId = room.optString("replyAuthorId", "").trim();
        String savedMode = room.optString("replyNotifyMode", "");
        replyNotifyMode = "QUOTE_ONLY".equals(savedMode)
                ? ReplyNotifyMode.QUOTE_ONLY : ReplyNotifyMode.NOTIFY_AUTHOR;
        explicitSilentMode = room.optBoolean("explicitSilent", false) && destinations.isEmpty();
        anonymousPostEnabled = room.has("anonymousPost")
                ? room.optBoolean("anonymousPost", next.anonymousMode)
                : next.anonymousMode;
        JSONArray savedAtts = room.optJSONArray("draftAttachments");
        for (int i = 0; savedAtts != null && i < savedAtts.length(); i++) {
            RoomAttachment att = RoomAttachment.fromJson(savedAtts.optJSONObject(i));
            if (att != null) draftAttachments.add(att);
        }
        anchorId = state.optString("anchorId");
        anchorDelta = state.optInt("anchorDelta");
        readingY = state.optInt("scrollOffsetPx");
        followLatest = room.optBoolean("followLatest", true);
        if (readingY <= 0 && anchorId.isEmpty() && recentSpaces != null) {
            RecentSpacesStore.SpaceEntry savedEntry = recentSpaces.getSpace(spaceIdFor(next));
            if (savedEntry != null) {
                if (savedEntry.scrollY > 0) readingY = savedEntry.scrollY;
                if (!savedEntry.scrollAnchorId.isEmpty()) anchorId = savedEntry.scrollAnchorId;
            }
        }
        syncExpandedThreadsFromShell();
        replyTo = state.optString("replyRefMessageId");
        replyVersionId = state.optString("replyRefVersionId");
        replyThreadId = shellController.getReplyThreadId();
        String restoredDraft = state.optString("draftText");
        if (restoredDraft.isEmpty() && recentSpaces != null) {
            restoredDraft = recentSpaces.getDraftText(spaceIdFor(next));
        }
        editor.setText(restoredDraft);
        editor.setSelection(editor.length());
        timeline.removeAllViews();
        dualTimeline.removeAllViews();
        binding = false;
        if (hasCachedFeed) {
            applyStickyRosterValidation(false);
            renderDualSpeedTimeline();
            restorePosition(next);
            setStatusNotice("正在同步最新消息…");
            load(false, false);
        } else {
            timeline.setVisibility(View.VISIBLE);
            timeline.removeAllViews();
            timeline.addView(label("正在同步最近群消息…", false, 14f));
            setStatusNotice("正在加载群消息…");
            load(false, true);
        }
        refreshThoughtConclusionStaleQuietly(next);
        refreshPushedPreviewsForProject(next);
    }
    private void load(boolean olderPage, boolean manual) {
        boolean silentPoll = !olderPage && !manual;
        if (project == null || sending) return;
        if (silentPoll && (manualLoading || backgroundPolling)) {
            pendingRoomReload = true;
            return;
        }
        if (!silentPoll && manualLoading) {
            if (!olderPage) pendingRoomReload = true;
            return;
        }
        final Project chosen = project;
        final String cursor = olderPage ? feed.cursor : "";
        if (manual) setStatusNotice(olderPage ? "正在加载更早消息…" : "正在刷新群聊…");
        async(() -> client.history(chosen, cursor), page -> {
            // 必须在任何 feed.merge() 与 renderDualSpeedTimeline() 之前先计算 wasAtBottom 与旧消息集
            boolean initial = feed.messages.isEmpty();
            boolean firstRoomSyncCompleted = !initialRoomLoaded;
            initialRoomLoaded = true;
            boolean wasAtBottom = isScrollAtBottom() || followLatest;
            boolean justSent = forceScrollToBottomPending;
            forceScrollToBottomPending = false;
            int previous = dualTimeline.getHeight();
            int y = scroll.getScrollY();
            java.util.Set<String> previousMsgIds = new LinkedHashSet<>(feed.messages.keySet());

            String delta = olderPage ? "" : feed.rosterDelta(page);
            if (!olderPage && manual) review = "";
            else if (!delta.isEmpty()) review = delta + "。请刷新并重新确认名单。";
            boolean changed = feed.merge(page, olderPage) || firstRoomSyncCompleted;
            if (!olderPage) {
                applyStickyRosterValidation(true);
            }

            // 常规刷新自动按 requestId 比对消解待核对发送与乐观占位
            Message reconciled = reconcilePendingSendWithFeed(pendingSend, feed);
            if (reconciled != null) {
                clearPendingSendIfMatches(reconciled.requestId);
                lastFailedDraft = null;
                changed = true;
            }
            if (lastFailedDraft != null && feed.findByRequestId(lastFailedDraft.requestId) != null) {
                lastFailedDraft = null;
                changed = true;
            }

            if (!feed.messages.isEmpty()) {
                ROOM_FEED_CACHE.put(feedCacheKey(pairKey, chosen.dir), feed);
            }

            // 讨论串新回复自动显形：用户刚发言或参与的讨论串有新回复时自动展开，其他串高亮「新回复」
            if (!olderPage && !previousMsgIds.isEmpty()) {
                List<HarnessV2Contracts.DualSpeedMessage> previewDual = normalizeMessagesForHumanDisplay(
                        feed.toDualSpeedMessages(chosen.dir, currentSpaceKind()), feed);
                java.util.Set<String> autoExpand = DualSpeedGroupTimelineView.collectAutoExpandThreadsForActiveReplies(
                        previewDual, userParticipatedIds, previousMsgIds, manuallyCollapsedThreads);
                if (!autoExpand.isEmpty()) {
                    expandedThreads.addAll(autoExpand);
                    freshReplyThreads.removeAll(autoExpand);
                    changed = true;
                }
                java.util.Set<String> freshOthers = DualSpeedGroupTimelineView.findThreadsWithFreshReplies(
                        previewDual, previousMsgIds);
                for (String tid : freshOthers) {
                    if (!expandedThreads.contains(tid)) {
                        freshReplyThreads.add(tid);
                        changed = true;
                    }
                }
            }

            if (recentSpaces != null && !feed.messages.isEmpty()) {
                Message latestMsg = null;
                for (Message m : feed.messages.values()) latestMsg = m;
                String latestPreview = latestMsg != null
                        ? RemoteCodexChat.compactSummaryTitle(latestMsg.text) : "";
                boolean anyWorking = false;
                for (Person p : feed.people.values()) {
                    if (p != null && p.busy) { anyWorking = true; break; }
                }
                recentSpaces.updateLiveStatus(
                        spaceIdFor(chosen),
                        !latestPreview.isEmpty() ? latestPreview : null,
                        0,
                        anyWorking,
                        false,
                        changed ? System.currentTimeMillis() : 0L);
            }

            String statusMsg = !review.isEmpty() ? review
                    : !delta.isEmpty() ? delta + "。请重新确认 @ 对象。"
                    : reconciled != null ? "已确认刚才的消息发出成功，未重复发送。"
                    : pendingSend != null ? "刚才发出的消息待确认，可点下方「查一下」。"
                    : "";
            setStatusNotice(statusMsg);
            if (initial || changed || manual || justSent) {
                renderDualSpeedTimeline();
                if (!positionReady && !justSent && !feed.messages.isEmpty()) {
                    restorePosition(chosen);
                    return;
                }
                final boolean needScrollBottom = shouldScrollToBottomAfterMerge(
                        olderPage, wasAtBottom, justSent, initial);
                scroll.post(() -> {
                    if (!isRoomActive() || project != chosen) return;
                    if (olderPage) {
                        scroll.scrollTo(0, y + Math.max(0, dualTimeline.getHeight() - previous));
                    } else if (needScrollBottom) {
                        scroll.scrollTo(0, dualTimeline.getHeight() + dp(128));
                        followLatest = true;
                    }
                });
            }
        }, false, silentPoll);
    }

    private void clearPendingSendIfMatches(String matchedReqId) {
        if (pendingSend == null) return;
        String pendingText = pendingSend.optString("text", "");
        pendingSend = null;
        pendingNotFoundRequestId = "";
        if (editor.getText().toString().trim().equals(pendingText)) {
            binding = true;
            editor.setText("");
            draftAttachments.clear();
            binding = false;
        }
        rememberRoom();
    }

    private void verifyPendingSendByRequestId() {
        if (project == null || pendingSend == null || verifyingPending || sending) return;
        final Project chosen = project;
        final String reqId = pendingSend.optString("requestId", "").trim();
        if (reqId.isEmpty()) {
            pendingSend = null;
            pendingNotFoundRequestId = "";
            rememberRoom();
            sync();
            return;
        }
        final int ver = epoch;
        final long gen = dialogGeneration;
        verifyingPending = true;
        setStatusNotice("正在核对刚才发出的消息…");
        sync();
        AppExecutors.runIo(() -> {
            SentRequestLookupResult result = client.lookupSentRequest(chosen, reqId);
            app.runOnUiThread(() -> {
                if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                        || !isRoomActive() || project != chosen) {
                    return;
                }
                verifyingPending = false;
                if (result.state == SentRequestLookupState.FOUND && result.message != null) {
                    feed.reconcileOptimisticWithServer(result.message);
                    clearPendingSendIfMatches(reqId);
                    lastFailedDraft = null;
                    renderDualSpeedTimeline();
                    setStatusNotice("已确认发出，未重复发送。");
                    tell("已确认发出，未重复发送。");
                } else if (result.state == SentRequestLookupState.NOT_FOUND) {
                    pendingNotFoundRequestId = reqId;
                    setStatusNotice("群里还没查到刚才那条消息，可点「重新发送」重试。");
                    tell("群里还没查到刚才那条消息，可点「重新发送」。");
                } else {
                    pendingNotFoundRequestId = "";
                    String msg = !result.detail.isEmpty() ? result.detail : "查询暂不可用，已保留刚才的草稿。";
                    setStatusNotice(msg);
                    tell(msg);
                }
                sync();
            });
        });
    }

    private void resendVerifiedMissingPending() {
        if (project == null || sending || verifyingPending) return;
        if (lastFailedDraft != null && pendingSend == null) {
            Draft retry = lastFailedDraft;
            lastFailedDraft = null;
            publish(retry);
            return;
        }
        if (pendingSend == null) return;
        String pendingReq = pendingSend.optString("requestId", "").trim();
        if (pendingReq.isEmpty() || !pendingReq.equals(pendingNotFoundRequestId)) {
            verifyPendingSendByRequestId();
            return;
        }
        try {
            String text = pendingSend.optString("text", "");
            String refId = pendingSend.optString("replyTo", "");
            String refVer = pendingSend.optString("refVersionId", "");
            boolean wasBroadcast = pendingSend.optBoolean("broadcast", false);
            boolean wasSilent = pendingSend.optBoolean("silentNoWake", false);
            boolean wasAnonymous = pendingSend.optBoolean("anonymous", false);
            String wasAlias = pendingSend.optString("anonymousAlias", "");
            boolean wasRevealed = pendingSend.optBoolean("revealed", false);
            List<String> targetIds = new ArrayList<>();
            if (!wasBroadcast && !wasSilent) {
                JSONArray arr = pendingSend.optJSONArray("targets");
                for (int i = 0; arr != null && i < arr.length(); i++) {
                    String tid = arr.optString(i, "").trim();
                    if (!tid.isEmpty()) targetIds.add(tid);
                }
            }
            List<RoomAttachment> atts = new ArrayList<>();
            JSONArray attArr = pendingSend.optJSONArray("attachments");
            for (int i = 0; attArr != null && i < attArr.length(); i++) {
                RoomAttachment a = RoomAttachment.fromJson(attArr.optJSONObject(i));
                if (a != null) atts.add(a);
            }
            Draft retryDraft = new Draft(project, text, refId, refVer, targetIds, wasSilent, atts,
                    wasAnonymous, wasAlias, wasRevealed, feed, pendingSend);
            publish(retryDraft);
        } catch (IllegalStateException e) {
            tell(e.getMessage());
        }
    }

    private void openRoomAttachment(AttachmentTarget target) {
        if (target == null || target.attachment == null) return;
        final String displayName = !target.name.isEmpty() ? target.name : target.attachment.badgeLabel();
        File local = findLocalAttachmentFile(target.attachment);
        if (local != null && local.isFile()) {
            presentLocalAttachment(local, target, displayName);
            return;
        }
        if (target.mediaToken.isEmpty() && !ProjectRoomClient.isSafeRoomUploadUrl(target.url)) {
            tell("附件「" + displayName + "」暂未缓存到本机，且缺少可下载链接。");
            return;
        }
        final Project chosen = project;
        final int ver = epoch;
        final long gen = dialogGeneration;
        setStatusNotice("正在读取附件「" + displayName + "」…");
        AppExecutors.runIo(() -> {
            try {
                byte[] bytes = client.downloadAttachmentBytes(target.attachment);
                File cached = cacheRoomAttachmentBytes(target.attachment, bytes);
                app.runOnUiThread(() -> {
                    if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                            || !isRoomActive() || project != chosen) {
                        return;
                    }
                    if (cached != null && cached.isFile()) {
                        clearStatusNotice();
                        presentLocalAttachment(cached, target, displayName);
                    } else {
                        String msg = "附件「" + displayName + "」写入本机缓存失败。";
                        setStatusNotice(msg);
                        tell(msg);
                    }
                });
            } catch (Exception err) {
                final String msg = err instanceof IllegalStateException && err.getMessage() != null
                        ? err.getMessage() : "暂时无法读取附件「" + displayName + "」。";
                app.runOnUiThread(() -> {
                    if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                            || !isRoomActive() || project != chosen) {
                        return;
                    }
                    setStatusNotice("附件「" + displayName + "」：" + msg);
                    tell("附件「" + displayName + "」：" + msg);
                });
            }
        });
    }

    private File findLocalAttachmentFile(RemoteCodexChat.Attachment att) {
        if (att == null) return null;
        File checked = DualSpeedGroupTimelineView.localMedia(app.getFilesDir(), att.localPath);
        if (checked != null && checked.isFile()) return checked;
        if (!att.localPath.isEmpty()) {
            File direct = new File(att.localPath);
            if (direct.isFile() && direct.length() > 0) return direct;
        }
        if (!att.mediaToken.isEmpty()) {
            File f = attachmentStore.getCachedMediaFile(att.mediaToken);
            if (f != null && f.isFile()) return f;
        }
        if (!att.attachmentId.isEmpty()) {
            File f = attachmentStore.getCachedMediaFile("room-att:" + att.attachmentId);
            if (f != null && f.isFile()) return f;
        }
        if (!att.remoteUrl.isEmpty()) {
            File f = attachmentStore.getCachedMediaFile("room-url:" + att.remoteUrl);
            if (f != null && f.isFile()) return f;
        }
        if (!att.sha256.isEmpty()) {
            File f = attachmentStore.getCachedMediaFile("room-sha:" + att.sha256);
            if (f != null && f.isFile()) return f;
        }
        return null;
    }

    private File cacheRoomAttachmentBytes(RemoteCodexChat.Attachment att, byte[] bytes) {
        if (att == null || bytes == null || bytes.length == 0) return null;
        File saved = null;
        if (!att.mediaToken.isEmpty()) {
            saved = attachmentStore.saveDownloadedMedia(att.mediaToken, att.mimeType, bytes);
        }
        if (!att.attachmentId.isEmpty()) {
            File byId = attachmentStore.saveDownloadedMedia("room-att:" + att.attachmentId, att.mimeType, bytes);
            if (saved == null) saved = byId;
        }
        if (!att.remoteUrl.isEmpty()) {
            File byUrl = attachmentStore.saveDownloadedMedia("room-url:" + att.remoteUrl, att.mimeType, bytes);
            if (saved == null) saved = byUrl;
        }
        if (!att.sha256.isEmpty()) {
            File bySha = attachmentStore.saveDownloadedMedia("room-sha:" + att.sha256, att.mimeType, bytes);
            if (saved == null) saved = bySha;
        }
        if (saved == null) {
            saved = attachmentStore.saveDownloadedMedia("room-name:" + att.name + ":" + bytes.length, att.mimeType, bytes);
        }
        return saved;
    }

    private void presentLocalAttachment(File file, AttachmentTarget target, String displayName) {
        if (target.isImage) {
            ChatAttachmentMedia.showFullImageViewer(app, file, displayName);
            return;
        }
        if ("text".equals(target.attachment.kind)) {
            byte[] raw = ChatAttachmentMedia.readFileBytes(file);
            if (raw != null && raw.length > 0) {
                String textContent = new String(raw, StandardCharsets.UTF_8);
                if (textContent.length() > 30000) {
                    textContent = textContent.substring(0, 30000) + "\n…（已截断，可点外部应用打开完整文件）";
                }
                ScrollView sv = new ScrollView(app);
                TextView tv = label(textContent, false, 13.5f);
                tv.setTextColor(color(theme.textPrimary));
                tv.setTextIsSelectable(true);
                tv.setPadding(dp(4), dp(4), dp(4), dp(4));
                sv.addView(tv);
                LinearLayout wrap = column();
                wrap.addView(sv, new LinearLayout.LayoutParams(-1, dp(320)));
                showRoomThemedDialog(
                        displayName,
                        "",
                        wrap,
                        "其他应用打开",
                        () -> openViaExternalChooser(file, target, displayName),
                        null,
                        null,
                        "关闭",
                        null
                );
                return;
            }
        }
        openViaExternalChooser(file, target, displayName);
    }

    private void openViaExternalChooser(File file, AttachmentTarget target, String displayName) {
        String kind = "pdf".equals(target.attachment.kind)
                ? HarnessSessionStore.Attachment.KIND_PDF
                : HarnessSessionStore.Attachment.KIND_FILE;
        HarnessSessionStore.Attachment wrapped = new HarnessSessionStore.Attachment(
                kind, file.getAbsolutePath(), displayName, file.length());
        ChatAttachmentMedia.openAttachmentFile(app, wrapped);
    }

    private void openUnifiedRoomAttachmentSheet() {
        if (project == null || sending || uploadingAttachment) return;
        if (draftAttachments.size() >= ProjectRoomClient.MAX_ATTACHMENTS) {
            tell("单条消息最多附带 " + ProjectRoomClient.MAX_ATTACHMENTS + " 个附件。");
            return;
        }
        Dialog sheet = AdaptiveCameraLauncher.showUnifiedPlusSheet(
                app,
                theme,
                new AdaptiveCameraLauncher.AttachmentSheetCallbacks() {
                    @Override
                    public void onTakePhoto() {
                        launchCameraForRoomAttachment();
                    }

                    @Override
                    public void onPickGallery() {
                        launchGalleryForRoomAttachment();
                    }

                    @Override
                    public void onPickFile() {
                        pickRoomAttachments();
                    }
                });
        if (sheet != null) {
            sheet.setOnDismissListener(d -> childDialogs.remove(sheet));
            childDialogs.add(sheet);
        }
    }

    private void launchCameraForRoomAttachment() {
        if (project == null || sending || uploadingAttachment) return;
        if (draftAttachments.size() >= ProjectRoomClient.MAX_ATTACHMENTS) {
            tell("单条消息最多附带 " + ProjectRoomClient.MAX_ATTACHMENTS + " 个附件。");
            return;
        }
        final Project chosen = project;
        final int ver = epoch;
        final long gen = dialogGeneration;
        AdaptiveCameraLauncher.launchCamera(app, new AdaptiveCameraLauncher.CaptureCallback() {
            @Override
            public void onCaptured(AdaptiveCameraLauncher.CameraResult result) {
                if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                        || !isRoomActive() || project != chosen) {
                    return;
                }
                if (result == null || result.imageFile == null || !result.imageFile.isFile()) {
                    tell("拍照未获取到有效图片，请重试。");
                    return;
                }
                uploadingAttachment = true;
                setStatusNotice("正在上传拍照图片…");
                sync();
                AppExecutors.runIo(() -> {
                    try {
                        byte[] bytes = ChatAttachmentMedia.readFileBytes(result.imageFile);
                        if (bytes == null || bytes.length == 0) {
                            throw new IllegalStateException("无法读取拍照图片，请重试。");
                        }
                        RoomAttachment ra = client.uploadAttachment(result.displayName, result.mimeType, bytes, "");
                        File cached = cacheRoomAttachmentBytes(ra.toUiAttachment(), bytes);
                        if (cached != null && cached.isFile()) {
                            ra = new RoomAttachment(ra.id, ra.sha256, ra.name, ra.kind, ra.mime,
                                    ra.size, ra.path, ra.url, cached.getAbsolutePath());
                        }
                        final RoomAttachment finalRa = ra;
                        app.runOnUiThread(() -> {
                            uploadingAttachment = false;
                            if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                                    || !isRoomActive() || project != chosen) {
                                return;
                            }
                            draftAttachments.add(finalRa);
                            clearStatusNotice();
                            rememberRoom();
                            sync();
                        });
                    } catch (Exception err) {
                        final String msg = err instanceof IllegalStateException && err.getMessage() != null
                                ? err.getMessage() : "拍照图片上传失败，请检查电脑连接后重试。";
                        app.runOnUiThread(() -> {
                            uploadingAttachment = false;
                            if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                                    || !isRoomActive() || project != chosen) {
                                return;
                            }
                            setStatusNotice(msg);
                            tell(msg);
                            sync();
                        });
                    }
                });
            }

            @Override
            public void onFailed(String humanReason) {
                if (ver == epoch && DIALOG_GUARD.isCurrent(gen) && isRoomActive()
                        && humanReason != null && !humanReason.trim().isEmpty()) {
                    setStatusNotice(humanReason);
                }
            }
        });
    }

    private void launchGalleryForRoomAttachment() {
        if (project == null || sending || uploadingAttachment) return;
        if (draftAttachments.size() >= ProjectRoomClient.MAX_ATTACHMENTS) {
            tell("单条消息最多附带 " + ProjectRoomClient.MAX_ATTACHMENTS + " 个附件。");
            return;
        }
        final Project chosen = project;
        final int ver = epoch;
        final long gen = dialogGeneration;
        AdaptiveCameraLauncher.launchGallery(app, true, data -> uploadPickedIntentToRoom(chosen, ver, gen, data));
    }

    private void pickRoomAttachments() {
        if (project == null || sending || uploadingAttachment) return;
        if (draftAttachments.size() >= ProjectRoomClient.MAX_ATTACHMENTS) {
            tell("单条消息最多附带 " + ProjectRoomClient.MAX_ATTACHMENTS + " 个附件。");
            return;
        }
        if (activityChats == null || activityChats.disposed()) {
            tell("当前无法打开文件选择器。");
            return;
        }
        final Project chosen = project;
        final int ver = epoch;
        final long gen = dialogGeneration;
        try {
            activityChats.picker.open(app, data -> uploadPickedIntentToRoom(chosen, ver, gen, data));
        } catch (IllegalStateException e) {
            tell(e.getMessage());
        }
    }

    private void uploadPickedIntentToRoom(Project chosen, int ver, long gen, Intent data) {
        if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                || !isRoomActive() || project != chosen) {
            return;
        }
        uploadingAttachment = true;
        setStatusNotice("正在上传群聊附件…");
        sync();
        AppExecutors.runIo(() -> {
            List<ConversationMaterials.Item> copied = null;
            try {
                int remainingSlots = ProjectRoomClient.MAX_ATTACHMENTS - draftAttachments.size();
                copied = ConversationFilePicker.copy(app, data, 0, 0);
                int limit = Math.min(remainingSlots, copied.size());
                List<RoomAttachment> uploaded = new ArrayList<>();
                for (int i = 0; i < limit; i++) {
                    ConversationMaterials.Item item = copied.get(i);
                    byte[] bytes = ChatAttachmentMedia.readFileBytes(item.file);
                    if (bytes == null || bytes.length == 0) {
                        throw new IllegalStateException("无法读取附件「" + item.name + "」。");
                    }
                    RoomAttachment ra = client.uploadAttachment(item.name, item.mime, bytes, "");
                    File cached = cacheRoomAttachmentBytes(ra.toUiAttachment(), bytes);
                    if (cached != null && cached.isFile()) {
                        ra = new RoomAttachment(ra.id, ra.sha256, ra.name, ra.kind, ra.mime,
                                ra.size, ra.path, ra.url, cached.getAbsolutePath());
                    }
                    uploaded.add(ra);
                }
                final List<RoomAttachment> finalUploaded = uploaded;
                app.runOnUiThread(() -> {
                    uploadingAttachment = false;
                    if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                            || !isRoomActive() || project != chosen) {
                        return;
                    }
                    draftAttachments.addAll(finalUploaded);
                    clearStatusNotice();
                    rememberRoom();
                    sync();
                });
            } catch (Exception err) {
                final String msg = err instanceof IllegalStateException && err.getMessage() != null
                        ? err.getMessage() : "附件上传失败，请检查电脑连接后重试。";
                app.runOnUiThread(() -> {
                    uploadingAttachment = false;
                    if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                            || !isRoomActive() || project != chosen) {
                        return;
                    }
                    setStatusNotice(msg);
                    tell(msg);
                    sync();
                });
            } finally {
                if (copied != null) {
                    for (ConversationMaterials.Item item : copied) {
                        try { item.remove(); } catch (Throwable ignored) {}
                    }
                }
            }
        });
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
        Project chosen = project;
        if (chosen == null || sending || manualLoading) return;
        setStatusNotice("正在核对本群消息…");
        async(()->client.original(chosen,id),entry->{
            if(project!=chosen)return;
            ScrollView scrollback=new ScrollView(app);
            LinearLayout content=column();
            content.setPadding(dp(16),dp(6),dp(16),dp(10));
            content.addView(label(cleanHumanRoomTitle(chosen)+" · "+time(entry.at),false,13));
            String recCaption = humanizeRecordCaption(entry);
            if(!recCaption.isEmpty())content.addView(label(recCaption,true,14));
            TextView full=label(entry.text.isEmpty()?"本群目前只有消息标题。":entry.text,false,16);
            full.setTextIsSelectable(true);
            full.setLineSpacing(dp(3),1f);
            content.addView(full);
            for(Recipient target:entry.targets) {
                String cleanTargetName = cleanHumanParticipantName(target.name, target.id, feed);
                String cleanTargetStatus = DualSpeedGroupTimelineView.humanizeStatusText(target.status);
                content.addView(label(cleanTargetName + (cleanTargetStatus.isEmpty() ? "" : " · " + cleanTargetStatus),true,14));
                if(!target.reply.isEmpty()) {
                    TextView response=label(target.reply,false,15);
                    response.setTextIsSelectable(true);
                    content.addView(response);
                }
            }
            scrollback.addView(content);
            clearStatusNotice();
            LinearLayout wrap = column();
            wrap.addView(scrollback, new LinearLayout.LayoutParams(-1, dp(340)));
            showRoomThemedDialog(
                    entry.title.isEmpty() ? "群消息详情" : entry.title,
                    "",
                    wrap,
                    null,
                    null,
                    null,
                    null,
                    "返回群聊",
                    null
            );
        },false);
    }
    private void bindMember(TextView text, Message message, String id, String label) {
        if (message != null && message.anonymous && !message.revealed) {
            text.setContentDescription(label + "，" + DualSpeedGroupTimelineView.ANONYMOUS_JUMP_BLOCKED_HINT);
            text.setOnClickListener(v -> tell(DualSpeedGroupTimelineView.ANONYMOUS_JUMP_BLOCKED_HINT));
            return;
        }
        if (!RoomConversationLink.validMember(id) || !feed.people.containsKey(id)) return;
        text.setText(text.getText() + "　›");
        text.setContentDescription("查看 " + label + " 的对话");
        text.setPaintFlags(text.getPaintFlags() | android.graphics.Paint.UNDERLINE_TEXT_FLAG);
        text.setMinHeight(dp(42));
        text.setGravity(Gravity.CENTER_VERTICAL);
        text.setOnClickListener(v -> openMember(message, id));
    }
    private boolean currentMember(Project from, String id) {
        return !viewingConversation && !activityChats.disposed() && isRoomActive()
                && from == project
                && feed.people.containsKey(id) && roomHost != null
                && roomHost.samePair(ExoHostProfileStore.getActiveHost(app));
    }
    private void openMember(Message message, String id) {
        if (message != null && message.anonymous && !message.revealed) {
            tell(DualSpeedGroupTimelineView.ANONYMOUS_JUMP_BLOCKED_HINT);
            return;
        }
        Project from = project;
        if (from == null || manualLoading || sending) { tell("正在同步，请稍后点选会话。"); return; }
        if (!currentMember(from, id)) { tell("请先刷新核对当前群和电脑。"); return; }
        CharSequence summary = status.getText();
        setStatusNotice("正在打开这位成员的对话…");
        async(() -> client.conversation(from, id, message.id), link -> {
            setStatusNotice(summary != null ? summary.toString() : "");
            if (!currentMember(from, id)) return;
            RemoteCodexChat.Target t = link.target;
            Runnable open = () -> {
                if (!currentMember(from, id)) { tell("原群或电脑已变化，请重新选择。"); return; }
                ExoHostProfileStore.HostProfile freshHost =
                        ExoHostProfileStore.resolveFreshSamePairHost(app, roomHost);
                if (freshHost == null) { tell("原群或电脑已变化，请重新选择。"); return; }
                if (embeddedMode && quickSwitcherCallback != null && t != null && t.ready()) {
                    rememberRoom();
                    RecentSpacesStore.SpaceEntry entry = RecentSpacesStore.SpaceEntry.builder(
                                    RecentSpacesStore.directSpaceId(pairKey, t.hostId, t.session),
                                    RecentSpacesStore.SpaceKind.DIRECT_HOST)
                            .pairKey(pairKey)
                            .hostId(t.hostId)
                            .sessionId(t.session)
                            .workspaceDir(t.workspace)
                            .title(MobileRedesignViews.sanitizeDirectTargetTitle(t))
                            .subtitle(MobileRedesignViews.sanitizeDirectTargetSubtitle(t))
                            .build();
                    quickSwitcherCallback.onSwitchSpace(entry);
                    return;
                }
                int savedY = scroll.getScrollY();
                viewingConversation = true;
                root.removeCallbacks(poll);
                new RemoteConversationPane(app, freshHost, activityChats, destination -> {
                    viewingConversation = false;
                    if (!isRoomActive() || project != from) return;
                    // Keep the very same dialog, feed, quote, address selection and draft.
                    scroll.post(() -> {
                        if (isRoomActive() && project == from && !viewingConversation)
                            scroll.scrollTo(0, savedY);
                    });
                    if (activityChats.disposed() || !roomHost.samePair(ExoHostProfileStore.getActiveHost(app))) {
                        setStatusNotice("电脑已变化，请回到对应电脑重新打开群聊。");
                        return;
                    }
                    boolean global = "@all".equals(from.dir);
                    if (!destination.isEmpty() && global != "all".equals(destination)) chooseProject(false);
                    else schedule();
                }).open(t.hostId, t);
            };
            if (link.differentWorkspace || link.projectOnly) {
                String note = (link.differentWorkspace ? "\n该助手所在的项目和当前群不同。" : "")
                        + (link.projectOnly ? "\n仅确认本项目有该成员的往来，尚未确认当前在线。" : "");
                showRoomThemedDialog(
                        "查看对话",
                        t.hostName() + " · " + t.title + "\n" + t.workspace + note
                                + "\n\n打开只读取记录。发给这里的消息不会发布到群里。",
                        null,
                        "打开会话",
                        open,
                        null,
                        null,
                        "留在群里",
                        null
                );
            } else open.run();
        }, false);
    }

    private void drawMessage(Message m) {
        boolean anonProtected = m.anonymous && !m.revealed;
        String sender = anonProtected
                ? (!m.anonymousAlias.isEmpty() ? m.anonymousAlias : "匿名成员")
                : (m.self ? "我" : cleanHumanParticipantName(m.from, m.fromId, feed));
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
        card.addView(label(mode, false, 12f));
        if (!m.replyTo.isEmpty()) {
            Message source = feed.messages.get(m.replyTo);
            TextView quoted = label(source == null ? "引用了较早的一条消息"
                    : "回复 " + cleanHumanParticipantName(source.from, source.fromId, feed) + "　" + preview(source.text), false, 12f);
            quoted.setMaxLines(3);
            quoted.setOnClickListener(v->openOriginal(m.replyTo));
            quoted.setBackground(bg(theme.inputBg));
            card.addView(quoted);
        }
        if (!m.title.isEmpty() && !m.title.equals(m.text.trim())) card.addView(label(m.title, true, 14f));
        String recCaption = humanizeRecordCaption(m);
        if(!recCaption.isEmpty())card.addView(label(recCaption,true,13));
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
                    "查看原文";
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
            String identity = cleanHumanParticipantName(r.name, r.id, feed);
            String cleanStatus = DualSpeedGroupTimelineView.humanizeStatusText(r.status);
            TextView recipient = label(identity + (r.readConfirmed ? " · 已读" : " · 未确认已读")
                    + (cleanStatus.isEmpty() ? "" : " · " + cleanStatus), true, 13f);
            bindMember(recipient, m, r.id, identity);
            receipt.addView(recipient);
            if (!r.at.isEmpty()) {
                receipt.addView(label(time(r.at), false, 11f));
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
            tell("目前还没有可以 @ 的助手，可以先点「拉助手」加入。");
            return;
        }
        boolean[] selected = new boolean[choices.size()];
        LinearLayout body = column();
        ScrollView sv = new ScrollView(app);
        LinearLayout listBox = column();
        sv.addView(listBox);
        for (int i = 0; i < choices.size(); i++) {
            final int idx = i;
            Person person = choices.get(i);
            selected[i] = destinations.contains(person.id);
            CheckBox cb = new CheckBox(app);
            cb.setText(cleanHumanParticipantName(person.label, person.id, feed)
                    + (person.active ? " · 活跃" : " · 闲置"));
            cb.setChecked(selected[i]);
            cb.setTextColor(color(theme.textPrimary));
            cb.setTextSize(14f);
            cb.setPadding(dp(4), dp(8), dp(4), dp(8));
            cb.setOnCheckedChangeListener((buttonView, isChecked) -> selected[idx] = isChecked);
            listBox.addView(cb);
        }
        body.addView(sv, new LinearLayout.LayoutParams(-1, dp(220)));

        CheckBox cbAnonSend = new CheckBox(app);
        cbAnonSend.setText("匿名发言（本条消息以化名发送）");
        cbAnonSend.setChecked(anonymousPostEnabled);
        cbAnonSend.setTextColor(color(theme.textSecondary));
        cbAnonSend.setTextSize(12.8f);
        cbAnonSend.setPadding(dp(4), dp(8), dp(4), dp(4));
        body.addView(cbAnonSend);

        showRoomThemedDialog(
                "选择提醒哪些会话？",
                "",
                body,
                "确定",
                () -> {
                    stickyRecipientNeedsRechoose = false;
                    anonymousPostEnabled = cbAnonSend.isChecked();
                    LinkedHashSet<String> next = new LinkedHashSet<>();
                    for (int i = 0; i < selected.length; i++) if (selected[i]) next.add(choices.get(i).id);
                    ReplySelectionState updated = next.isEmpty()
                            ? applyManualDestinations(currentReplySelectionState(), Collections.emptyList(), false, true)
                            : applyManualDestinations(currentReplySelectionState(), next, false, false);
                    applyReplySelectionState(updated);
                    rememberRoom();
                    sync();
                },
                "发到全群",
                () -> {
                    stickyRecipientNeedsRechoose = false;
                    anonymousPostEnabled = cbAnonSend.isChecked();
                    applyReplySelectionState(applyManualDestinations(
                            currentReplySelectionState(), Collections.emptyList(), true, false));
                    rememberRoom();
                    sync();
                },
                "仅发讨论(不提醒)",
                () -> {
                    stickyRecipientNeedsRechoose = false;
                    anonymousPostEnabled = cbAnonSend.isChecked();
                    applyReplySelectionState(applyManualDestinations(
                            currentReplySelectionState(), Collections.emptyList(), false, true));
                    rememberRoom();
                    sync();
                }
        );
    }

    private void confirmMessage() {
        if (project == null || sending || manualLoading || uploadingAttachment || !review.isEmpty()) return;
        if (stickyRecipientNeedsRechoose && destinations.isEmpty()) {
            tell("上次选定的成员已离群或不可用，请先重新指定发送对象。");
            pickTargets();
            return;
        }
        final ReplySelectionState sel = currentReplySelectionState();
        final EffectiveSendPlan plan = buildEffectiveSendPlan(sel, feed);
        final Draft candidate;
        try {
            candidate = buildDraftFromPlan(
                    project, editor.getText().toString(), sel, plan, draftAttachments,
                    anonymousPostEnabled, feed, pendingSend);
        } catch (IllegalStateException e) {
            tell(e.getMessage());
            return;
        }
        if (!shouldConfirmBeforeSend(plan, pendingSend, candidate.reusingRequest)) {
            publish(candidate);
            return;
        }
        StringBuilder names = new StringBuilder();
        for (String id : candidate.targets) {
            names.append("\n• ").append(cleanHumanParticipantName(feed.person(id, ""), id, feed));
        }
        String detail;
        if (candidate.broadcast) {
            detail = "全群广播将逐一提醒本群全部 " + candidate.targets.size() + " 个会话：" + names;
        } else {
            detail = "将发给选中的 " + candidate.targets.size() + " 个会话：" + names;
        }
        if (pendingSend != null && !candidate.reusingRequest) {
            detail += "\n上一笔发送尚未核对。内容或收件人已变化，继续将另发一条（建议先点「查一下」）。";
        }
        String previewBody = !candidate.text.isEmpty()
                ? candidate.text
                : ("[" + candidate.attachments.size() + " 个附件]");
        showRoomThemedDialog(
                "确认发到「" + cleanHumanRoomTitle(project) + "」？",
                detail + "\n\n" + previewBody,
                null,
                "确认发送",
                () -> publish(candidate),
                null,
                null,
                "取消",
                null
        );
    }

    private void publish(Draft draft) {
        if (sending || manualLoading || !review.isEmpty() || project == null || !project.dir.equals(draft.dir)) return;
        try { draft.checkRecipients(feed); } catch (IllegalStateException e) { tell(e.getMessage()); return; }
        try {
            pendingSend = draft.pendingSnapshot();
            pendingNotFoundRequestId = "";
        } catch (Exception error) {
            tell("无法准备消息，未发送。");
            return;
        }
        // 1. 立即递增 epoch 作废发送前所有 8 秒在途旧轮询，防止旧快照覆盖新消息
        epoch++;
        manualLoading = false;
        backgroundPolling = false;
        pendingRoomReload = false;
        lastFailedDraft = null;
        root.removeCallbacks(poll);

        // 2. 0ms 乐观消息上屏 + 记录本轮参与讨论串 + 显式强制滚到底部
        List<RemoteCodexChat.Attachment> uiAtts = new ArrayList<>();
        for (RoomAttachment att : draft.attachments) {
            if (att != null) uiAtts.add(att.toUiAttachment());
        }
        Message optimistic = feed.addOptimisticMessageWithAttachments(
                "opt-" + draft.requestId, draft.requestId, draft.text, uiAtts, Instant.now().toString());
        userParticipatedIds.add(draft.requestId);
        if (optimistic != null && !optimistic.id.isEmpty()) userParticipatedIds.add(optimistic.id);
        if (!draft.replyTo.isEmpty()) userParticipatedIds.add(draft.replyTo);
        if (!replyThreadId.isEmpty()) {
            userParticipatedIds.add(replyThreadId);
            manuallyCollapsedThreads.remove(replyThreadId);
            expandedThreads.add(replyThreadId);
        }

        binding = true;
        editor.setText("");
        draftAttachments.clear();
        binding = false;
        if (recentSpaces != null && project != null) {
            String sid = spaceIdFor(project);
            recentSpaces.updateDraft(sid, "");
            recentSpaces.updateLiveStatus(sid, RemoteCodexChat.compactSummaryTitle(draft.text),
                    0, true, false, System.currentTimeMillis());
        }
        rememberRoom();
        forceScrollToBottomPending = true;
        followLatest = true;
        renderDualSpeedTimeline();
        scrollToBottomNow();

        final ReplySelectionState sentSelectionSnapshot = currentReplySelectionState();
        setStatusNotice("正在发送…");
        async(() -> client.send(draft), sendRes -> {
            StickyRecipientResolution postSend = resolvePostSendDestinations(sentSelectionSnapshot, feed);
            binding = true;
            pendingSend = null;
            pendingNotFoundRequestId = "";
            lastFailedDraft = null;
            destinations.clear();
            destinations.addAll(postSend.keptDestinations);
            explicitSilentMode = postSend.explicitSilent;
            stickyRecipientNeedsRechoose = postSend.requiresRechooseNotice;
            replyTo = "";
            replyVersionId = "";
            replyThreadId = "";
            replyAuthorId = "";
            replyNotifyMode = ReplyNotifyMode.NOTIFY_AUTHOR;
            binding = false;
            rememberRoom();
            sync();
            if (postSend.requiresRechooseNotice && !postSend.noticeText.isEmpty()) {
                tell(postSend.noticeText);
            }
            if (sendRes != null && sendRes.message != null) {
                feed.reconcileOptimisticWithServer(sendRes.message);
                userParticipatedIds.add(sendRes.message.id);
                if (!sendRes.message.threadId.isEmpty()) {
                    userParticipatedIds.add(sendRes.message.threadId);
                    manuallyCollapsedThreads.remove(sendRes.message.threadId);
                    expandedThreads.add(sendRes.message.threadId);
                }
                if (project != null) {
                    ROOM_FEED_CACHE.put(feedCacheKey(pairKey, project.dir), feed);
                }
                renderDualSpeedTimeline();
                scrollToBottomNow();
            }
            forceScrollToBottomPending = true;
            String feedback = buildSendFeedback(sendRes);
            setStatusNotice(feedback);
            tell(feedback);
            load(false, true);
        }, true, false, err -> {
            if (err instanceof OutcomeUnknownException) {
                // 结果未明：保留 pendingSend 与乐观态供核对，等刷新或核对自动收敛
                renderDualSpeedTimeline();
                return;
            }
            // 确定失败（非未明）：标红失败气泡并支持 1 键重试
            feed.markOptimisticFailed(draft.requestId, err != null && err.getMessage() != null
                    ? err.getMessage() : "发送失败");
            pendingSend = null;
            pendingNotFoundRequestId = "";
            lastFailedDraft = draft;
            rememberRoom();
            renderDualSpeedTimeline();
        });
    }

    static String buildSendFeedback(SendResult sendRes) {
        if (sendRes == null) {
            return "已发出，点消息下方的已读人数可查看各助手状态。";
        }
        if (!sendRes.deliveryNote.isEmpty()) {
            return sendRes.deliveryNote;
        }
        if (!sendRes.waitingHostTargets.isEmpty()) {
            List<String> names = new ArrayList<>();
            for (WaitingHostTarget w : sendRes.waitingHostTargets) {
                String cleanWaitName = cleanHumanParticipantName(w.displayName(), w.id, null);
                if (!cleanWaitName.isEmpty()) names.add(cleanWaitName);
            }
            return "已发到群里，以下助手目前未开启自动收消息，请在电脑上点开它："
                    + String.join("、", names);
        }
        if (sendRes.silentNoWake) {
            return "已发到群讨论（仅记录，未提醒助手）。";
        }
        return "已发出，点消息下方的已读人数可查看各助手状态。";
    }

    private void inviteDialog() {
        if (project == null || sending) return;
        if(feed.candidates.isEmpty() && feed.pending.isEmpty()) {tell("暂时没有其他可拉入的助手，请刷新群聊。");return;}
        final Project room = project;
        LinearLayout box = column();
        box.setPadding(dp(14), dp(8), dp(14), dp(8));
        EditText query = input("搜索成员名称或项目");
        query.setSingleLine(true);
        box.addView(query);
        ScrollView pane = new ScrollView(app);
        LinearLayout list = column();
        pane.addView(list);
        box.addView(pane, new LinearLayout.LayoutParams(-1, dp(300)));
        final Dialog[] selectRef = new Dialog[1];
        Runnable redraw = () -> {
            String needle = query.getText().toString().trim().toLowerCase(Locale.ROOT);
            list.removeAllViews();
            for(Person person:feed.pending.values()) {
                String cleanPendingLabel = cleanHumanParticipantName(person.label, person.id, feed);
                if(!cleanPendingLabel.toLowerCase(Locale.ROOT).contains(needle)
                        && !person.label.toLowerCase(Locale.ROOT).contains(needle))continue;
                TextView pending=label(cleanPendingLabel+" · 邀请待确认，查看详情  ›",true,14);
                pending.setOnClickListener(v->{
                    if (selectRef[0] != null) selectRef[0].dismiss();
                    openOriginal(person.invitationId);
                });
                list.addView(pending);
            }
            for (Person person : feed.candidates.values()) {
                String cleanCandLabel = cleanHumanParticipantName(person.label, person.id, feed);
                String value = cleanCandLabel + (person.projectName.isEmpty() ? "" : "\n" + person.projectName)
                        + (person.active ? " · 活跃" : " · 闲置");
                if (!value.toLowerCase(Locale.ROOT).contains(needle)
                        && !person.label.toLowerCase(Locale.ROOT).contains(needle)) continue;
                TextView line = label(value, true, 14f);
                line.setPadding(dp(10), dp(12), dp(10), dp(12));
                line.setOnClickListener(v -> {
                    if (selectRef[0] != null) selectRef[0].dismiss();
                    showRoomThemedDialog(
                            "邀请到「" + cleanHumanRoomTitle(room) + "」？",
                            cleanCandLabel + "\n\n拉入后对方会收到本群讨论内容并参与回答，可能会消耗额度。",
                            null,
                            "确认邀请",
                            () -> {
                                if (sending || room != project || !feed.candidates.containsKey(person.id)) {
                                    tell("可邀请名单已变化，请刷新核对。");
                                    return;
                                }
                                String inviteKey=room.dir+"\n"+person.id;
                                final String requestId=invitations.computeIfAbsent(inviteKey,k->UUID.randomUUID().toString());
                                root.removeCallbacks(poll);
                                setStatusNotice("正在提交邀请…");
                                async(() -> client.invite(room, person.id, requestId, feed), message -> {
                                    invitations.remove(inviteKey);
                                    tell(message.isEmpty() ? "邀请已发出，可在群里查看对方是否收到。" : message);
                                    load(false, true);
                                }, true);
                            },
                            null,
                            null,
                            "取消",
                            null
                    );
                });
                list.addView(line);
            }
            if (list.getChildCount() == 0) list.addView(label("没有匹配的助手。", false, 13f));
        };
        query.addTextChangedListener(new TextWatcher() {
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {}
            public void onTextChanged(CharSequence s, int start, int before, int count) {}
            public void afterTextChanged(Editable s) { redraw.run(); }
        });
        redraw.run();
        selectRef[0] = showRoomThemedDialog(
                "拉助手进群",
                "",
                box,
                null,
                null,
                null,
                null,
                "取消",
                null
        );
    }
}
