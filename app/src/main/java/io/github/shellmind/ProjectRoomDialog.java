package io.github.shellmind;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.text.Editable;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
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
     */
    static List<HarnessV2Contracts.DualSpeedMessage> normalizeMessagesForHumanDisplay(
            List<HarnessV2Contracts.DualSpeedMessage> rawMessages,
            Feed feed
    ) {
        if (rawMessages == null || rawMessages.isEmpty()) return Collections.emptyList();
        List<HarnessV2Contracts.DualSpeedMessage> out = new ArrayList<>(rawMessages.size());
        for (HarnessV2Contracts.DualSpeedMessage m : rawMessages) {
            if (m == null) continue;
            boolean own = "user".equals(m.role) || "human".equals(m.role);
            String cleanActor = own
                    ? (m.actor.isEmpty() ? "我" : cleanHumanParticipantName(m.actor, "owner", feed))
                    : cleanHumanParticipantName(m.actor, m.sessionId, feed);
            if (cleanActor.equals(m.actor)) {
                out.add(m);
            } else {
                out.add(new HarnessV2Contracts.DualSpeedMessage(
                        m.id, m.roomId, m.spaceKind, m.role, cleanActor, m.sessionId,
                        m.text, m.createdAt, m.visibility, m.threadId,
                        m.refMessageId, m.refVersionId, m.liveState, m.deliveryChannel, m.attachments));
            }
        }
        return out;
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
        if (confirmedMissing) return "群里还没查到刚才那条消息，可安全补发（不会重复）";
        return "刚才发出的消息尚未确认送达，点右侧核对";
    }

    private static String humanizeRecordCaption(Message entry) {
        if (entry == null || (entry.origin.isEmpty() && entry.recordType.isEmpty())) return "";
        String label = "summary".equals(entry.origin) ? "历史摘要"
                : "excerpt".equals(entry.origin) ? "原文节选"
                : "event".equals(entry.origin) ? "群内原件" : "群内记录";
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
                    ? "仅发讨论（不提醒） · 选择收件人"
                    : "仅引用材料（不提醒） · 选择收件人";
            return new EffectiveSendPlan(
                    SendMode.EXPLICIT_SILENT_DISCUSSION,
                    Collections.emptyList(),
                    false,
                    true,
                    true,
                    addrText,
                    "仅发讨论",
                    "仅记录在群里，不会唤醒任何会话"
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
                "@ 全群 " + allMembers.size() + " 人 · 选择收件人",
                allMembers.size() > 1 ? "发到全群(" + allMembers.size() + ")" : "发到全群",
                "消息将提醒群内所有会话"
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
    private final LinearLayout replyModeBar, pendingVerifyBar, attachmentStrip;
    private final HorizontalScrollView attachmentScroll;
    private final DualSpeedGroupTimelineView dualTimeline;
    private final DualSpeedGroupTimelineView.ApprovalLedger approvalLedger =
            new DualSpeedGroupTimelineView.ApprovalLedger();
    private final List<HarnessV2Contracts.InlineApprovalRequest> pendingApprovals = new ArrayList<>();
    private final ScrollView scroll;
    private final Button title, refresh, older, send, address, invite, catchupBtn, expandAllBtn, attachBtn;
    private final Button replyModeAuthorBtn, replyModeSilentBtn, verifyPendingBtn, resendPendingBtn, discardPendingBtn;
    private final TextView status, quote, pendingVerifyText;
    private final EditText editor;
    private final LinkedHashSet<String> destinations = new LinkedHashSet<>();
    private final List<RoomAttachment> draftAttachments = new ArrayList<>();
    private Feed feed = new Feed();
    private List<HarnessV2Contracts.DualSpeedMessage> renderedDualMessages = new ArrayList<>();
    private HarnessV2Contracts.CatchupBrief activeCatchupBrief;
    private boolean expandAllThreads = false;
    private Project project;
    private String replyTo = "";
    private String replyVersionId = "";
    private String replyThreadId = "";
    private String replyAuthorId = "";
    private ReplyNotifyMode replyNotifyMode = ReplyNotifyMode.NOTIFY_AUTHOR;
    private boolean explicitSilentMode = false;
    private JSONObject pendingSend;
    private String pendingNotFoundRequestId = "";
    private HarnessV2Contracts.UnifiedSessionItem roomItem;
    private boolean binding, positionReady, followLatest = true;
    private int readingY, anchorDelta;
    private String anchorId = "";
    private final Runnable saveAfterScroll = this::rememberRoom;
    private boolean manualLoading, backgroundPolling, sending, uploadingAttachment, verifyingPending;
    private String review="";
    private final java.util.Map<String,String> invitations=new java.util.HashMap<>();
    private int epoch;
    private long dialogGeneration;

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
        verifyPendingBtn = chipButton("核对这一笔", true);
        verifyPendingBtn.setOnClickListener(v -> verifyPendingSendByRequestId());
        LinearLayout.LayoutParams vpLp = new LinearLayout.LayoutParams(-2, -2);
        vpLp.setMarginStart(dp(6));
        pendingVerifyBar.addView(verifyPendingBtn, vpLp);
        resendPendingBtn = chipButton("安全补发", true);
        resendPendingBtn.setVisibility(View.GONE);
        resendPendingBtn.setOnClickListener(v -> resendVerifiedMissingPending());
        LinearLayout.LayoutParams rpLp = new LinearLayout.LayoutParams(-2, -2);
        rpLp.setMarginStart(dp(6));
        pendingVerifyBar.addView(resendPendingBtn, rpLp);
        discardPendingBtn = chipButton("忽略", false);
        discardPendingBtn.setVisibility(View.GONE);
        discardPendingBtn.setOnClickListener(v -> {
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
        attachBtn = chipButton("附件", false);
        attachBtn.setOnClickListener(v -> pickRoomAttachments());
        LinearLayout.LayoutParams atLp = new LinearLayout.LayoutParams(-2, -2);
        atLp.setMarginEnd(dp(6));
        composer.addView(attachBtn, atLp);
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
        if (dialogGeneration > 0L && !DIALOG_GUARD.isCurrent(dialogGeneration)) return;
        root.removeCallbacks(saveAfterScroll);
        JSONObject state = new JSONObject();
        try {
            state.put("selected", new JSONArray(destinations));
            state.put("pending", pendingSend);
            state.put("followLatest", followLatest);
            state.put("replyAuthorId", replyAuthorId);
            state.put("replyNotifyMode", replyNotifyMode.name());
            state.put("explicitSilent", explicitSilentMode);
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
        final long myGeneration = DIALOG_GUARD.claim();
        dialogGeneration = myGeneration;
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
            root.removeCallbacks(saveAfterScroll);
            boolean stillActive = DIALOG_GUARD.releaseIfActive(myGeneration);
            if (stillActive) {
                rememberRoom();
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
            if (!manualLoading && !backgroundPolling && !sending && project != null && root.hasWindowFocus()) {
                load(false, false);
            } else {
                schedule();
            }
        }
    };
    private void schedule() {
        root.removeCallbacks(poll);
        if (dialog.isShowing() && project != null && !viewingConversation) root.postDelayed(poll, 8000);
    }
    private <T> void async(Callable<T> work, Consumer<T> success, boolean write) {
        async(work, success, write, false);
    }
    private <T> void async(Callable<T> work, Consumer<T> success, boolean write, boolean silentBackgroundPoll) {
        final int version = epoch;
        final long gen = dialogGeneration;
        if (write) sending = true;
        else if (silentBackgroundPoll) backgroundPolling = true;
        else manualLoading = true;
        sync();
        AppExecutors.runIo(() -> {
            T output = null;
            String failure = "";
            boolean stale = false;
            try { output = work.call(); }
            catch (Exception e) {
                stale = e instanceof RosterChanged;
                failure = e instanceof IllegalStateException && e.getMessage() != null
                        ? e.getMessage() : "暂时无法连接这台电脑。";
            }
            final T value = output;
            final String problem = failure;
            final boolean changed = stale;
            app.runOnUiThread(() -> {
                if (version != epoch || !DIALOG_GUARD.isCurrent(gen)
                        || !dialog.isShowing() || app.isFinishing() || app.isDestroyed()) return;
                if (write) sending = false;
                else if (silentBackgroundPoll) backgroundPolling = false;
                else manualLoading = false;
                if (problem.isEmpty()) success.accept(value);
                else {
                    if (changed) review = problem;
                    if (!silentBackgroundPoll || write) {
                        status.setText(problem + (write && !changed ? " 请先刷新核对，未重发。" : ""));
                    }
                    if (write) Toast.makeText(app, status.getText(), Toast.LENGTH_LONG).show();
                }
                sync();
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
        if (explicitSilentMode && destinations.isEmpty()) {
            explicitSilentMode = false;
        }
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
                    if (request == null || decision == null || request.approvalId.isEmpty()) return;
                    final long gen = dialogGeneration;
                    final int ver = epoch;
                    final String wsDir = currentRoomSpaceId();
                    final String wireChoice = mapDecisionToWireChoice(decision);
                    status.setText("正在向电脑回传审批决定…");
                    approvalDispatcher.resolve(app, request.approvalId, wireChoice, "", wsDir, res ->
                            app.runOnUiThread(() -> {
                                if (!DIALOG_GUARD.isCurrent(gen) || ver != epoch
                                        || !dialog.isShowing() || app.isFinishing() || app.isDestroyed()) {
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
                                    status.setText("审批已回传电脑：" + labelText);
                                    tell("审批已送达电脑：" + labelText);
                                } else {
                                    setApprovalReceipt(request.approvalId, null);
                                    String errMsg = formatInlineApprovalFailure(res);
                                    status.setText(errMsg);
                                    tell(errMsg);
                                }
                            }));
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
                    Message raw = message != null ? feed.messages.get(message.id) : null;
                    AttachmentTarget target = resolveClickedAttachment(raw, message, attachment);
                    if (target == null) {
                        tell("未能识别所点击的附件。");
                        return;
                    }
                    openRoomAttachment(target);
                }
            };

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
        dualTimeline.renderTimeline(
                renderedDualMessages,
                expandedThreads,
                expandAllThreads,
                theme,
                dualTimelineCallbacks,
                activeCatchupBrief,
                java.util.Collections.emptyMap(),
                receipts,
                messageDetails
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

    private void sync() {
        title.setEnabled(!sending && !manualLoading);
        refresh.setEnabled(!sending && !manualLoading);
        catchupBtn.setEnabled(project != null && !sending && !manualLoading);
        expandAllBtn.setEnabled(project != null && !sending && !manualLoading);
        invite.setEnabled(project != null && !sending && !manualLoading && review.isEmpty());
        invite.setText(feed.pending.isEmpty() ? "邀请会话" : "邀请 · " + feed.pending.size() + " 待确认");
        older.setVisibility(feed.cursor.isEmpty() ? View.GONE : View.VISIBLE);
        older.setEnabled(!manualLoading && !sending);
        editor.setEnabled(project != null && !sending);
        attachBtn.setEnabled(project != null && !sending && !uploadingAttachment
                && draftAttachments.size() < ProjectRoomClient.MAX_ATTACHMENTS);
        attachBtn.setText(uploadingAttachment ? "上传中"
                : draftAttachments.isEmpty() ? "附件" : "附件(" + draftAttachments.size() + ")");

        ReplySelectionState sel = currentReplySelectionState();
        EffectiveSendPlan plan = buildEffectiveSendPlan(sel, feed);
        boolean missingQuote = feed.loaded && !replyTo.isEmpty() && !feed.messages.containsKey(replyTo);
        // 后台 8 秒静默轮询（backgroundPolling）严禁锁死发送键和选人按钮
        boolean canSendNow = project != null && !sending && !manualLoading && !uploadingAttachment
                && review.isEmpty() && plan.recipientsValid && !missingQuote;
        send.setEnabled(canSendNow);
        send.setAlpha(canSendNow ? 1.0f : 0.48f);
        address.setEnabled(project != null && !sending && !manualLoading && review.isEmpty());
        send.setText(sending ? "发送中" : uploadingAttachment ? "上传中" : !review.isEmpty() ? "请刷新"
                : !plan.recipientsValid ? "待选人" : missingQuote ? "待核对" : plan.sendButtonText);
        address.setText(plan.addressButtonText);
        editor.setHint(draftAttachments.isEmpty()
                ? plan.editorHint
                : "可补充说明，或直接点发送附件 · " + plan.editorHint);

        Message source = feed.messages.get(replyTo);
        String sourceAuthor = source == null ? "" : cleanHumanParticipantName(source.from, source.fromId, feed);
        String bannerPreview = source == null ? ""
                : (sourceAuthor.isEmpty() ? source.text : (sourceAuthor + "：" + source.text));
        DualSpeedGroupTimelineView.VersionLockedReplyBanner banner =
                new DualSpeedGroupTimelineView.VersionLockedReplyBanner(
                        replyTo, replyVersionId, bannerPreview);
        versionQuoteHost.removeAllViews();
        if (banner.isActive() && !banner.humanBannerText().isEmpty()) {
            versionQuoteHost.setVisibility(View.VISIBLE);
            versionQuoteHost.addView(DualSpeedGroupTimelineView.renderVersionLockedReplyBanner(
                    app, banner, theme, dualTimelineCallbacks));
            quote.setVisibility(View.GONE);
        } else {
            versionQuoteHost.setVisibility(View.GONE);
            quote.setVisibility(replyTo.isEmpty() ? View.GONE : View.VISIBLE);
            if (!replyTo.isEmpty()) quote.setText("取消引用  ×   " + (source == null
                    ? "引用原话暂未加载" : sourceAuthor + "　" + source.text));
        }

        if (!replyTo.isEmpty()) {
            replyModeBar.setVisibility(View.VISIBLE);
            Person author = !replyAuthorId.isEmpty() ? feed.people.get(replyAuthorId) : null;
            boolean authorSendable = author != null && author.canSend;
            String cleanAuthorLabel = authorSendable
                    ? cleanHumanParticipantName(author.label, author.id, feed) : "";
            boolean notifyAuthorActive = authorSendable && !explicitSilentMode
                    && destinations.size() == 1 && destinations.contains(replyAuthorId);
            boolean quoteOnlyActive = explicitSilentMode && destinations.isEmpty();
            replyModeAuthorBtn.setEnabled(authorSendable && !sending);
            replyModeAuthorBtn.setAlpha(authorSendable ? 1.0f : 0.48f);
            replyModeAuthorBtn.setText(authorSendable
                    ? "回复作者（提醒 " + cleanAuthorLabel + "）"
                    : "原消息作者不在可提醒名单");
            styleModeChip(replyModeAuthorBtn, notifyAuthorActive);
            replyModeSilentBtn.setEnabled(!sending);
            replyModeSilentBtn.setText("仅引用材料（不提醒）");
            styleModeChip(replyModeSilentBtn, quoteOnlyActive);
        } else {
            replyModeBar.setVisibility(View.GONE);
        }

        if (pendingSend != null && !pendingSend.optString("requestId", "").trim().isEmpty()) {
            String pendingId = pendingSend.optString("requestId", "").trim();
            boolean confirmedMissing = pendingId.equals(pendingNotFoundRequestId);
            pendingVerifyBar.setVisibility(View.VISIBLE);
            pendingVerifyText.setText(formatPendingVerifyBannerText(verifyingPending, confirmedMissing));
            verifyPendingBtn.setEnabled(!verifyingPending && !sending);
            verifyPendingBtn.setText(verifyingPending ? "核对中" : "核对这一笔");
            resendPendingBtn.setVisibility(confirmedMissing ? View.VISIBLE : View.GONE);
            resendPendingBtn.setEnabled(confirmedMissing && !verifyingPending && !sending);
            discardPendingBtn.setVisibility(confirmedMissing ? View.VISIBLE : View.GONE);
            discardPendingBtn.setEnabled(!verifyingPending && !sending);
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
                labels[i] = cleanHumanRoomTitle(p) + (p.active ? " · 当前项目" : "");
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
        manualLoading = false;
        backgroundPolling = false;
        verifyingPending = false;
        uploadingAttachment = false;
        project = next;
        review = "";
        activeCatchupBrief = null;
        expanded.clear();
        expandedThreads.clear();
        expandedBodies.clear();
        draftAttachments.clear();
        String cleanTitle = cleanHumanRoomTitle(next);
        title.setText(cleanTitle + "  ▾");
        title.setContentDescription("切换群聊，当前为" + cleanTitle);
        feed = new Feed();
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
        JSONArray savedAtts = room.optJSONArray("draftAttachments");
        for (int i = 0; savedAtts != null && i < savedAtts.length(); i++) {
            RoomAttachment att = RoomAttachment.fromJson(savedAtts.optJSONObject(i));
            if (att != null) draftAttachments.add(att);
        }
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
        boolean silentPoll = !olderPage && !manual;
        if (project == null || sending) return;
        if (silentPoll && (manualLoading || backgroundPolling)) return;
        if (!silentPoll && manualLoading) return;
        final Project chosen = project;
        final String cursor = olderPage ? feed.cursor : "";
        if (manual) status.setText(olderPage ? "正在加载更早消息…" : "正在刷新群聊…");
        async(() -> client.history(chosen, cursor), page -> {
            boolean initial = feed.messages.isEmpty();
            boolean atBottom = scroll.getScrollY() + scroll.getHeight() >= dualTimeline.getHeight() + older.getHeight() - dp(48);
            int previous = dualTimeline.getHeight();
            int y = scroll.getScrollY();
            String delta = olderPage ? "" : feed.rosterDelta(page);
            if (!olderPage && manual) review = "";
            else if (!delta.isEmpty()) review = delta + "。请刷新并重新确认名单。";
            boolean changed = feed.merge(page, olderPage);

            // 常规刷新自动按 requestId 比对消解待核对发送
            Message reconciled = reconcilePendingSendWithFeed(pendingSend, feed);
            if (reconciled != null) {
                clearPendingSendIfMatches(reconciled.requestId);
                changed = true;
            }

            int active = 0;
            for (Person p : feed.people.values()) if (p.active) active++;
            String normal = feed.people.size() + " 个会话 · " + active + " 个活跃  ·  "
                    + java.time.LocalTime.now().format(DateTimeFormatter.ofPattern("HH:mm:ss")) + " 已更新";
            status.setText(!review.isEmpty() ? review
                    : !delta.isEmpty() ? delta + "。请重新核对收件人。"
                    : reconciled != null ? "已确认刚才的消息发出成功，未重复发送。"
                    : pendingSend != null ? "刚才发出的消息待确认，可点下方「核对这一笔」。"
                    : normal);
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
        status.setText("正在核对刚才发出的消息…");
        sync();
        AppExecutors.runIo(() -> {
            SentRequestLookupResult result = client.lookupSentRequest(chosen, reqId);
            app.runOnUiThread(() -> {
                if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                        || !dialog.isShowing() || project != chosen || app.isFinishing() || app.isDestroyed()) {
                    return;
                }
                verifyingPending = false;
                if (result.state == SentRequestLookupState.FOUND && result.message != null) {
                    feed.mergeSingleMessage(result.message);
                    clearPendingSendIfMatches(reqId);
                    renderDualSpeedTimeline();
                    status.setText("已确认发出，未重复发送。");
                    tell("已确认发出，未重复发送。");
                } else if (result.state == SentRequestLookupState.NOT_FOUND) {
                    pendingNotFoundRequestId = reqId;
                    status.setText("群里还没查到刚才那条消息，可点「安全补发」重发。");
                    tell("群里还没查到刚才那条消息，可点「安全补发」。");
                } else {
                    pendingNotFoundRequestId = "";
                    String msg = !result.detail.isEmpty() ? result.detail : "查询暂不可用，已保留刚才的草稿。";
                    status.setText(msg);
                    tell(msg);
                }
                sync();
            });
        });
    }

    private void resendVerifiedMissingPending() {
        if (project == null || pendingSend == null || sending || verifyingPending) return;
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
            Draft retryDraft = new Draft(project, text, refId, refVer, targetIds, wasSilent, atts, feed, pendingSend);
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
        status.setText("正在读取附件「" + displayName + "」…");
        AppExecutors.runIo(() -> {
            try {
                byte[] bytes = client.downloadAttachmentBytes(target.attachment);
                File cached = cacheRoomAttachmentBytes(target.attachment, bytes);
                app.runOnUiThread(() -> {
                    if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                            || !dialog.isShowing() || project != chosen || app.isFinishing() || app.isDestroyed()) {
                        return;
                    }
                    if (cached != null && cached.isFile()) {
                        status.setText("已打开附件：" + displayName);
                        presentLocalAttachment(cached, target, displayName);
                    } else {
                        String msg = "附件「" + displayName + "」写入本机缓存失败。";
                        status.setText(msg);
                        tell(msg);
                    }
                });
            } catch (Exception err) {
                final String msg = err instanceof IllegalStateException && err.getMessage() != null
                        ? err.getMessage() : "暂时无法读取附件「" + displayName + "」。";
                app.runOnUiThread(() -> {
                    if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                            || !dialog.isShowing() || app.isFinishing() || app.isDestroyed()) {
                        return;
                    }
                    status.setText("附件「" + displayName + "」：" + msg);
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
                tv.setTextIsSelectable(true);
                tv.setPadding(dp(14), dp(10), dp(14), dp(10));
                sv.addView(tv);
                new AlertDialog.Builder(app)
                        .setTitle(displayName)
                        .setView(sv)
                        .setPositiveButton("其他应用打开", (d, w) -> openViaExternalChooser(file, target, displayName))
                        .setNegativeButton("关闭", null)
                        .show();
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
            activityChats.picker.open(app, data -> {
                if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                        || !dialog.isShowing() || project != chosen) {
                    return;
                }
                uploadingAttachment = true;
                status.setText("正在上传群聊附件…");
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
                                    || !dialog.isShowing() || project != chosen) {
                                return;
                            }
                            draftAttachments.addAll(finalUploaded);
                            status.setText("已上传 " + finalUploaded.size() + " 个附件，可直接发送。");
                            rememberRoom();
                            sync();
                        });
                    } catch (Exception err) {
                        final String msg = err instanceof IllegalStateException && err.getMessage() != null
                                ? err.getMessage() : "附件上传失败，请检查电脑连接后重试。";
                        app.runOnUiThread(() -> {
                            uploadingAttachment = false;
                            if (ver != epoch || !DIALOG_GUARD.isCurrent(gen)
                                    || !dialog.isShowing() || project != chosen) {
                                return;
                            }
                            status.setText(msg);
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
            });
        } catch (IllegalStateException e) {
            tell(e.getMessage());
        }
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
        status.setText("正在核对本群原件…");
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
        if (from == null || manualLoading || sending) { tell("正在同步，请稍后点选会话。"); return; }
        if (!currentMember(from, id)) { tell("请先刷新核对当前群和电脑。"); return; }
        CharSequence summary = status.getText();
        status.setText("正在核对这位成员的原会话…");
        async(() -> client.conversation(from, id, message.id), link -> {
            status.setText(summary);
            if (!root.hasWindowFocus() || !currentMember(from, id)) return;
            RemoteCodexChat.Target t = link.target;
            Runnable open = () -> {
                if (!currentMember(from, id)) { tell("原群或电脑已变化，请重新选择。"); return; }
                ExoHostProfileStore.HostProfile freshHost =
                        ExoHostProfileStore.resolveFreshSamePairHost(app, roomHost);
                if (freshHost == null) { tell("原群或电脑已变化，请重新选择。"); return; }
                int savedY = scroll.getScrollY();
                viewingConversation = true;
                root.removeCallbacks(poll);
                new RemoteConversationPane(app, freshHost, activityChats, destination -> {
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
        String sender = m.self ? "我" : cleanHumanParticipantName(m.from, m.fromId, feed);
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
            tell("目前没有可以定向选择的会话，可先邀请会话加入。");
            return;
        }
        String[] labels = new String[choices.size()];
        boolean[] selected = new boolean[labels.length];
        for (int i = 0; i < labels.length; i++) {
            Person person = choices.get(i);
            labels[i] = cleanHumanParticipantName(person.label, person.id, feed) + (person.active ? " · 活跃" : " · 闲置");
            selected[i] = destinations.contains(person.id);
        }
        new AlertDialog.Builder(app).setTitle("选择提醒哪些会话？")
                .setMultiChoiceItems(labels, selected, (d, i, checked) -> selected[i] = checked)
                .setPositiveButton("确定", (d, w) -> {
                    LinkedHashSet<String> next = new LinkedHashSet<>();
                    for (int i = 0; i < selected.length; i++) if (selected[i]) next.add(choices.get(i).id);
                    ReplySelectionState updated = next.isEmpty()
                            ? applyManualDestinations(currentReplySelectionState(), Collections.emptyList(), false, true)
                            : applyManualDestinations(currentReplySelectionState(), next, false, false);
                    applyReplySelectionState(updated);
                    rememberRoom();
                    sync();
                })
                .setNeutralButton("发到全群", (d, w) -> {
                    applyReplySelectionState(applyManualDestinations(
                            currentReplySelectionState(), Collections.emptyList(), true, false));
                    rememberRoom();
                    sync();
                })
                .setNegativeButton("仅发讨论(不提醒)", (d, w) -> {
                    applyReplySelectionState(applyManualDestinations(
                            currentReplySelectionState(), Collections.emptyList(), false, true));
                    rememberRoom();
                    sync();
                }).show();
    }

    private void confirmMessage() {
        if (project == null || sending || manualLoading || uploadingAttachment || !review.isEmpty()) return;
        final ReplySelectionState sel = currentReplySelectionState();
        final EffectiveSendPlan plan = buildEffectiveSendPlan(sel, feed);
        final Draft candidate;
        try {
            candidate = buildDraftFromPlan(
                    project, editor.getText().toString(), sel, plan, draftAttachments, feed, pendingSend);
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
            detail += "\n上一笔发送尚未核对。内容或收件人已变化，继续将另发一条（建议先点「核对这一笔」）。";
        }
        String previewBody = !candidate.text.isEmpty()
                ? candidate.text
                : ("[" + candidate.attachments.size() + " 个附件]");
        new AlertDialog.Builder(app).setTitle("确认发到「" + cleanHumanRoomTitle(project) + "」？")
                .setMessage(detail + "\n\n" + previewBody)
                .setPositiveButton("确认发送", (d, w) -> publish(candidate))
                .setNegativeButton("取消", null)
                .show();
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
        rememberRoom();
        root.removeCallbacks(poll);
        status.setText("正在发送…");
        async(() -> client.send(draft), sendRes -> {
            binding = true;
            pendingSend = null;
            pendingNotFoundRequestId = "";
            editor.setText("");
            draftAttachments.clear();
            destinations.clear();
            explicitSilentMode = false;
            binding = false;
            clearReplyReference();
            if (sendRes != null && sendRes.message != null) {
                feed.mergeSingleMessage(sendRes.message);
                renderDualSpeedTimeline();
            }
            String feedback = buildSendFeedback(sendRes);
            status.setText(feedback);
            tell(feedback);
            load(false, true);
        }, true);
    }

    static String buildSendFeedback(SendResult sendRes) {
        if (sendRes == null) {
            return "已提交，点消息下方的已读人数可查每个会话的回执。";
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
            return "已发到群里，以下对象尚未接入后台接收，请先在电脑轻触或开启后台接收："
                    + String.join("、", names);
        }
        if (sendRes.silentNoWake) {
            return "已发到群讨论（仅记录，未提醒会话）。";
        }
        return "已提交，点消息下方的已读人数可查每个会话的回执。";
    }

    private void inviteDialog() {
        if (project == null || sending) return;
        if(feed.candidates.isEmpty() && feed.pending.isEmpty()) {tell("暂时没有其他可邀请会话，请刷新群聊。");return;}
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
        AlertDialog select = new AlertDialog.Builder(app).setTitle("邀请会话 · 含闲置会话")
                .setView(box).setNegativeButton("取消", null).create();
        Runnable redraw = () -> {
            String needle = query.getText().toString().trim().toLowerCase(Locale.ROOT);
            list.removeAllViews();
            for(Person person:feed.pending.values()) {
                String cleanPendingLabel = cleanHumanParticipantName(person.label, person.id, feed);
                if(!cleanPendingLabel.toLowerCase(Locale.ROOT).contains(needle)
                        && !person.label.toLowerCase(Locale.ROOT).contains(needle))continue;
                TextView pending=label(cleanPendingLabel+" · 邀请待确认，查看原件  ›",true,14);
                pending.setOnClickListener(v->{select.dismiss();openOriginal(person.invitationId);});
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
                    select.dismiss();
                    new AlertDialog.Builder(app).setTitle("邀请到「" + cleanHumanRoomTitle(room) + "」？")
                            .setMessage(cleanCandLabel + "\n\n对方原会话将被触发并获得本群上下文，可能使用相应额度。")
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
