package io.github.shellmind;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/** Paired project room. All requests carry the selected project except discovery. */
final class ProjectRoomClient {
    static final String PATH = "/api/exoskeleton/mobile/room";
    static final String THOUGHT_PATH = "/api/exoskeleton/thought";
    static final String PROJECT_ROOM_PATH = "/api/exoskeleton/project-room";
    static final String UPLOAD_PATH = "/api/exoskeleton/project-room/upload";
    static final String UPLOAD_PREFIX = "/api/exoskeleton/project-room/upload/";
    static final int MAX_ATTACHMENTS = 6;
    static final int MAX_ATTACHMENT_BYTES = 10 * 1024 * 1024;
    private final Context app;
    private final ExoHostProfileStore.HostProfile pinnedHost;
    private final Supplier<ExoHostProfileStore.HostProfile> activeHostSupplier;

    ProjectRoomClient(Context app, ExoHostProfileStore.HostProfile host) {
        this(app, host, null);
    }

    ProjectRoomClient(
            Context app,
            ExoHostProfileStore.HostProfile pinnedHost,
            Supplier<ExoHostProfileStore.HostProfile> activeHostSupplier
    ) {
        this.app = app != null ? app.getApplicationContext() : null;
        this.pinnedHost = pinnedHost;
        this.activeHostSupplier = activeHostSupplier != null
                ? activeHostSupplier
                : () -> ExoHostProfileStore.getActiveHost(this.app);
    }

    private static String str(JSONObject item, String field) {
        if (item == null || item.isNull(field) || !(item.opt(field) instanceof String)) return "";
        return item.optString(field, "").trim();
    }

    /**
     * 跨平台 workspaceDir 归一化：
     * - 特殊群标识 "@all" 与 "group-*" 原样精确保留；
     * - Windows 盘符路径统一斜杠为 '/'、去重复与尾斜杠、盘符及路径大小写归一化；
     * - UNC 路径保留开头 "//" 并归一化斜杠与尾斜杠；
     * - Unix 路径合并重复 '/' 并去尾斜杠（根目录 "/" 保留）。
     */
    static String normalizeWorkspaceDir(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.isEmpty()) return "";
        if ("@all".equals(s) || s.startsWith("group-")) {
            return s;
        }
        boolean isUnc = s.startsWith("\\\\") || s.startsWith("//");
        String norm = s.replace('\\', '/');
        if (isUnc) {
            norm = "//" + norm.replaceFirst("^/+", "").replaceAll("/+", "/");
            while (norm.length() > 2 && norm.endsWith("/")) {
                norm = norm.substring(0, norm.length() - 1);
            }
            return norm.toLowerCase(Locale.ROOT);
        }
        norm = norm.replaceAll("/+", "/");
        if (norm.length() >= 2 && Character.isLetter(norm.charAt(0)) && norm.charAt(1) == ':') {
            if (norm.length() == 2) {
                return (norm + "/").toLowerCase(Locale.ROOT);
            }
            while (norm.length() > 3 && norm.endsWith("/")) {
                norm = norm.substring(0, norm.length() - 1);
            }
            return norm.toLowerCase(Locale.ROOT);
        }
        while (norm.length() > 1 && norm.endsWith("/")) {
            norm = norm.substring(0, norm.length() - 1);
        }
        return norm;
    }

    static boolean sameWorkspaceDir(String a, String b) {
        return normalizeWorkspaceDir(a).equals(normalizeWorkspaceDir(b));
    }

    static final class Project {
        final String dir, baseTitle, lastPreview;
        final boolean active, isCustomGroup, anonymousMode, blindFirstRound;
        final int memberCount, activeCount, unreadCount;
        final long lastAtMs;
        String title;
        Project(JSONObject data) {
            String wsDir = str(data, "workspaceDir");
            if (wsDir.isEmpty()) wsDir = str(data, "groupId");
            if (wsDir.isEmpty()) wsDir = str(data, "roomId");
            if (wsDir.isEmpty()) wsDir = str(data, "id");
            dir = wsDir;
            String name = str(data, "title");
            String path = dir.replace('\\', '/');
            baseTitle = name.isEmpty() ? path.substring(path.lastIndexOf('/') + 1) : name;
            title = baseTitle;
            active = data.optBoolean("active", false);
            isCustomGroup = data.optBoolean("isCustomGroup", false)
                    || "custom".equalsIgnoreCase(str(data, "kind"))
                    || dir.startsWith("group-");
            anonymousMode = data.optBoolean("anonymous", data.optBoolean("anonymousMode", false));
            blindFirstRound = data.optBoolean("blindFirstRound", false);
            memberCount = Math.max(0, data.optInt("memberCount", 0));
            activeCount = Math.max(0, data.optInt("activeCount", 0));
            unreadCount = Math.max(0, data.optInt("unreadCount", 0));
            lastPreview = str(data, "lastPreview");
            long parsedTs = parseIsoTimeMs(str(data, "lastAt"));
            lastAtMs = parsedTs > 0 ? parsedTs : 0L;
        }
    }
    private static long parseIsoTimeMs(String raw) {
        if (raw == null || raw.isEmpty()) return 0L;
        try {
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                return java.time.Instant.parse(raw).toEpochMilli();
            }
        } catch (Throwable ignored) {}
        try {
            java.text.SimpleDateFormat sdf = new java.text.SimpleDateFormat(
                    "yyyy-MM-dd'T'HH:mm:ss", java.util.Locale.US);
            sdf.setTimeZone(java.util.TimeZone.getTimeZone("UTC"));
            String trimmed = raw.length() >= 19 ? raw.substring(0, 19) : raw;
            java.util.Date d = sdf.parse(trimmed);
            return d != null ? d.getTime() : 0L;
        } catch (Throwable ignored) {
            return 0L;
        }
    }
    static List<Project> projects(JSONObject data) {
        JSONArray a = data.optJSONArray("projects");
        List<Project> projects = new ArrayList<>();
        Set<String> dirs = new HashSet<>();
        for (int i = 0; a != null && i < a.length(); i++) {
            JSONObject row = a.optJSONObject(i);
            if (row == null) continue;
            Project p = new Project(row);
            if (!p.dir.isEmpty() && dirs.add(p.dir)) projects.add(p);
        }
        for(Project p:projects) {
            if("@all".equals(p.dir))continue;
            List<Project> same=new ArrayList<>();
            for(Project other:projects)if(p.baseTitle.equalsIgnoreCase(other.baseTitle) && p!=other)same.add(other);
            if(!same.isEmpty())p.title=p.baseTitle+" · "+shortestParent(p,same);
        }
        return projects;
    }
    private static String path(String dir) {
        return dir.replace('\\','/').replaceAll("/+","/").replaceFirst("/$","");
    }
    private static String parent(String dir) {
        String path=path(dir);
        int slash=path.lastIndexOf('/');
        return slash<0?"":slash==0?"/":path.substring(0,slash);
    }
    private static String suffix(String raw,int count) {
        int at=raw.length();
        for(int i=0;i<count;i++) {
            at=raw.lastIndexOf('/',at-1);
            if(at<0)return raw;
        }
        return raw.substring(at+1);
    }
    private static String shortestParent(Project current,List<Project> others) {
        String folder=parent(current.dir);
        int limit=folder.split("/",-1).length;
        for(int depth=1;depth<=limit;depth++) {
            String hint=suffix(folder,depth);
            if(hint.isEmpty())continue;
            boolean unique=true;
            for(Project other:others)if(hint.equalsIgnoreCase(suffix(parent(other.dir),depth))) {unique=false;break;}
            if(unique)return hint;
        }
        // Labels may be user supplied. Two sibling directories can share a label.
        String name=suffix(path(current.dir),1);
        boolean unique=!name.isEmpty() && !name.equalsIgnoreCase(current.baseTitle);
        for(Project other:others)if(name.equalsIgnoreCase(suffix(path(other.dir),1)))unique=false;
        if(unique)return name;
        // Stable final tie-break for two endpoint spellings with identical labels.
        return "#"+UUID.nameUUIDFromBytes(current.dir.getBytes(java.nio.charset.StandardCharsets.UTF_8))
                .toString().substring(0,8);
    }

    static final class Person {
        final String id, label, hostId, sessionId;
        final boolean canSend, active, busy, muted;
        final String projectName, invitationId, liveState, activityText;
        final int typicalReplySec;
        Person(JSONObject data) {
            id = str(data, "id");
            String parsedHost = str(data, "hostId");
            if (parsedHost.isEmpty()) parsedHost = str(data, "host");
            String parsedSess = str(data, "sessionId");
            if ((parsedHost.isEmpty() || parsedSess.isEmpty()) && id.contains(":")) {
                int sep = id.indexOf(':');
                String left = id.substring(0, sep).trim();
                String right = id.substring(sep + 1).trim();
                if (parsedHost.isEmpty() && !left.isEmpty()) parsedHost = left;
                if (parsedSess.isEmpty() && !right.isEmpty()) parsedSess = right;
            }
            hostId = parsedHost;
            sessionId = parsedSess;
            String name = str(data, "name");
            String hint = str(data, "sessionHint");
            label = (name.isEmpty() ? parsedHost : name)
                    + (hint.isEmpty() || name.contains(hint) ? "" : " · " + hint);
            canSend = data.optBoolean("canSend", false);
            active = data.optBoolean("active", false);
            busy = data.optBoolean("busy", false);
            muted = data.optBoolean("muted", false);
            liveState = str(data, "liveState");
            activityText = str(data, "activityText");
            typicalReplySec = Math.max(0, data.optInt("typicalReplySec", 0));
            projectName = str(data, "projectName");
            invitationId = str(data, "messageId");
        }
    }

    static final class Recipient {
        final String id, name, status, deliveryId, at, reply;
        final boolean readConfirmed;
        Recipient(JSONObject data) {
            id = str(data, "id");
            name = str(data, "name");
            status = str(data, "status").isEmpty() ? "未确认" : str(data, "status");
            deliveryId = str(data, "deliveryId");
            at = str(data, "at");
            reply = data.opt("reply") instanceof String ? data.optString("reply") : "";
            readConfirmed = Boolean.TRUE.equals(data.opt("readConfirmed"));
        }
    }

    static final class Message {
        final String id, at, from, fromId, kind, title, text, replyTo, ticketId;
        final String requestId, clientRequestId, updatedAt;
        final String threadId, visibility, refVersionId;
        final long seq, atMs;
        final boolean broadcast, self;
        final boolean optimistic, failed;
        final String errorText;
        final boolean anonymous, revealed;
        final String anonymousAlias;
        final String origin,recordType,recordVersion,verificationId,previewVersionId;
        final List<Recipient> targets = new ArrayList<>();
        final List<RemoteCodexChat.Attachment> attachments;
        final String fingerprint;
        final JSONObject rawJson;
        Message(JSONObject row) {
            this(row, null, null, null);
        }
        private Message(
                JSONObject row,
                String overrideText,
                List<Recipient> overrideTargets,
                List<RemoteCodexChat.Attachment> overrideAttachments
        ) {
            rawJson = row != null ? row : new JSONObject();
            id = str(rawJson, "id");
            String parsedReq = str(rawJson, "requestId");
            String parsedClientReq = str(rawJson, "clientRequestId");
            requestId = !parsedReq.isEmpty() ? parsedReq : parsedClientReq;
            clientRequestId = !parsedClientReq.isEmpty() ? parsedClientReq : parsedReq;
            at = str(rawJson, "at");
            long rawAtMs = rawJson.optLong("atMs", rawJson.optLong("createdAtMs", 0L));
            atMs = rawAtMs > 0L ? rawAtMs : parseIsoTimeMs(at);
            long rawSeq = rawJson.optLong("seq", 0L);
            if (rawSeq <= 0L) rawSeq = rawJson.optLong("messageSeq", 0L);
            if (rawSeq <= 0L) rawSeq = rawJson.optLong("roomSeq", 0L);
            seq = Math.max(0L, rawSeq);
            optimistic = Boolean.TRUE.equals(rawJson.opt("optimistic"));
            failed = Boolean.TRUE.equals(rawJson.opt("failed"));
            errorText = str(rawJson, "errorText");
            updatedAt = str(rawJson, "updatedAt");
            from = str(rawJson, "from");
            fromId = str(rawJson, "fromId");
            kind = str(rawJson, "kind");
            title = str(rawJson, "title");
            String parsedText = rawJson.opt("text") instanceof String ? rawJson.optString("text") : "";
            text = overrideText != null ? overrideText : parsedText;
            replyTo = str(rawJson, "replyTo");
            ticketId = str(rawJson, "ticketId");
            threadId = str(rawJson, "threadId");
            visibility = str(rawJson, "visibility");
            anonymous = Boolean.TRUE.equals(rawJson.opt("anonymous"));
            anonymousAlias = str(rawJson, "anonymousAlias");
            revealed = Boolean.TRUE.equals(rawJson.opt("revealed"));
            JSONObject record=rawJson.optJSONObject("record");
            origin=str(record,"origin");
            recordType=str(record,"type");
            recordVersion=str(record,"version");
            verificationId=str(record,"verificationId");
            previewVersionId=str(record,"previewVersionId");
            String explicitVer = str(rawJson, "refVersionId");
            refVersionId = !explicitVer.isEmpty() ? explicitVer : recordVersion;
            self = Boolean.TRUE.equals(rawJson.opt("self")) || "owner".equals(fromId);
            if (overrideTargets != null) {
                targets.addAll(overrideTargets);
            } else {
                JSONArray list = rawJson.optJSONArray("targets");
                for (int i = 0; list != null && i < list.length(); i++) {
                    JSONObject r = list.optJSONObject(i);
                    if (r != null) targets.add(new Recipient(r));
                }
            }
            if (overrideAttachments != null) {
                attachments = RemoteCodexChat.dedupeAttachments(overrideAttachments);
            } else {
                List<RemoteCodexChat.Attachment> parsedAtts = new ArrayList<>();
                JSONArray attArr = rawJson.optJSONArray("attachments");
                for (int i = 0; attArr != null && i < attArr.length(); i++) {
                    RemoteCodexChat.Attachment att = RemoteCodexChat.Attachment.fromJson(attArr.optJSONObject(i));
                    if (att != null) parsedAtts.add(att);
                }
                attachments = RemoteCodexChat.dedupeAttachments(parsedAtts);
            }
            broadcast=Boolean.TRUE.equals(rawJson.opt("broadcast")) && !targets.isEmpty();
            fingerprint = buildFingerprint();
        }
        boolean matchesRequestId(String reqId) {
            if (reqId == null) return false;
            String clean = reqId.trim();
            if (clean.isEmpty()) return false;
            return clean.equals(requestId) || clean.equals(clientRequestId);
        }
        private String buildFingerprint() {
            StringBuilder sb = new StringBuilder();
            sb.append(id).append('|').append(requestId).append('|').append(clientRequestId)
                    .append('|').append(seq).append('|').append(atMs)
                    .append('|').append(optimistic).append('|').append(failed).append('|').append(errorText)
                    .append('|').append(updatedAt)
                    .append('|').append(refVersionId).append('|').append(anonymous)
                    .append('|').append(anonymousAlias).append('|').append(revealed)
                    .append('|').append(text);
            for (Recipient r : targets) {
                sb.append('|').append(r.id).append(':').append(r.status).append(':')
                        .append(r.readConfirmed).append(':').append(r.deliveryId).append(':').append(r.reply);
            }
            for (RemoteCodexChat.Attachment a : attachments) {
                sb.append('|').append(a.attachmentId).append(':').append(a.sha256)
                        .append(':').append(a.mediaToken).append(':').append(a.remoteUrl)
                        .append(':').append(a.name).append(':').append(a.localPath);
            }
            return sb.toString();
        }
        Message withRequestId(String reqId) {
            String cleanReq = reqId == null ? "" : reqId.trim();
            if (cleanReq.isEmpty() || (cleanReq.equals(this.requestId) && cleanReq.equals(this.clientRequestId))) {
                return this;
            }
            try {
                JSONObject copy = new JSONObject(rawJson.toString());
                copy.put("requestId", cleanReq);
                if (str(copy, "clientRequestId").isEmpty()) {
                    copy.put("clientRequestId", cleanReq);
                }
                return new Message(copy, this.text, this.targets, this.attachments);
            } catch (Throwable ignored) {
                return this;
            }
        }
        Message withOptimisticFailed(String err) {
            String cleanErr = err == null ? "" : err.trim();
            try {
                JSONObject copy = new JSONObject(rawJson.toString());
                copy.put("optimistic", true);
                copy.put("failed", true);
                copy.put("errorText", cleanErr);
                return new Message(copy, this.text, this.targets, this.attachments);
            } catch (Throwable ignored) {
                return this;
            }
        }
        /**
         * 切网续拉/按原消息 ID 重拉时的幂等合并：
         * 1. 同消息 ID 或同 requestId/clientRequestId 的后续修正原地更新，绝不重复落地两条消息；
         * 2. 本地乐观消息遇到服务端正式消息时平滑收敛替换，保留本地附件缩略图与 requestId；
         * 3. 同一张图片/附件按 sha256/mediaToken 去重并保留双边完整元数据（不丢附件、不重复渲染）；
         * 4. 历史旧页重放（incomingIsOlderPage=true）不会把已收到的新修正倒退覆盖。
         */
        Message mergeWithIncoming(Message incoming, boolean incomingIsOlderPage) {
            if (incoming == null) return this;
            // 绝不用本地乐观消息倒覆盖已经落地的服务端正式消息
            if (!this.optimistic && incoming.optimistic) {
                return this;
            }
            // 本地乐观消息收到服务端确认消息：正式消息胜出，并保留 requestId 与本地附件元数据
            if (this.optimistic && !incoming.optimistic) {
                String mergedText = !incoming.text.isEmpty() ? incoming.text : this.text;
                List<Recipient> mergedTargets = !incoming.targets.isEmpty() ? incoming.targets : this.targets;
                List<RemoteCodexChat.Attachment> mergedAtt =
                        RemoteCodexChat.mergeAttachmentLists(incoming.attachments, this.attachments);
                JSONObject baseJson = enrichIncomingJson(incoming.rawJson, this);
                return new Message(baseJson, mergedText, mergedTargets, mergedAtt);
            }
            if (incomingIsOlderPage) {
                List<RemoteCodexChat.Attachment> mergedAtt =
                        RemoteCodexChat.mergeAttachmentLists(this.attachments, incoming.attachments);
                boolean needReq = this.requestId.isEmpty() && !incoming.requestId.isEmpty();
                boolean needSeq = this.seq <= 0L && incoming.seq > 0L;
                if (mergedAtt.equals(this.attachments) && !needReq && !needSeq) return this;
                JSONObject baseJson = this.rawJson;
                if (needReq || needSeq) {
                    try {
                        baseJson = new JSONObject(this.rawJson.toString());
                        if (needReq) {
                            baseJson.put("requestId", incoming.requestId);
                            if (!incoming.clientRequestId.isEmpty()) {
                                baseJson.put("clientRequestId", incoming.clientRequestId);
                            }
                        }
                        if (needSeq) baseJson.put("seq", incoming.seq);
                    } catch (Throwable ignored) {}
                }
                return new Message(baseJson, this.text, this.targets, mergedAtt);
            }
            String mergedText = !incoming.text.isEmpty() ? incoming.text : this.text;
            List<Recipient> mergedTargets = !incoming.targets.isEmpty() ? incoming.targets : this.targets;
            List<RemoteCodexChat.Attachment> mergedAtt =
                    RemoteCodexChat.mergeAttachmentLists(incoming.attachments, this.attachments);
            JSONObject baseJson = enrichIncomingJson(incoming.rawJson, this);
            return new Message(baseJson, mergedText, mergedTargets, mergedAtt);
        }
        private static JSONObject enrichIncomingJson(JSONObject incomingJson, Message prev) {
            if (incomingJson == null || prev == null) return incomingJson;
            boolean needReq = str(incomingJson, "requestId").isEmpty() && !prev.requestId.isEmpty();
            boolean needClientReq = str(incomingJson, "clientRequestId").isEmpty() && !prev.clientRequestId.isEmpty();
            boolean needSeq = incomingJson.optLong("seq", 0L) <= 0L
                    && incomingJson.optLong("messageSeq", 0L) <= 0L
                    && incomingJson.optLong("roomSeq", 0L) <= 0L
                    && prev.seq > 0L;
            if (!needReq && !needClientReq && !needSeq) return incomingJson;
            try {
                JSONObject copy = new JSONObject(incomingJson.toString());
                if (needReq) copy.put("requestId", prev.requestId);
                if (needClientReq) copy.put("clientRequestId", prev.clientRequestId);
                if (needSeq) copy.put("seq", prev.seq);
                return copy;
            } catch (Throwable ignored) {
                return incomingJson;
            }
        }
        HarnessV2Contracts.DualSpeedMessage toDualSpeedMessage(
                String roomId, HarnessV2Contracts.SpaceKind kind, Feed feed) {
            boolean anonProtected = anonymous && !revealed;
            String actor = anonProtected
                    ? (!anonymousAlias.isEmpty() ? anonymousAlias : "匿名成员")
                    : (self ? "我" : (feed != null ? feed.person(fromId, from) : (from.isEmpty() ? "群成员" : from)));
            HarnessV2Contracts.MessageVisibility vis = HarnessV2Contracts.MessageVisibility.fromWire(visibility);
            HarnessV2Contracts.LiveState state = optimistic
                    ? (failed ? HarnessV2Contracts.LiveState.OFFLINE : HarnessV2Contracts.LiveState.WAITING)
                    : HarnessV2Contracts.LiveState.REPLIED;
            if (!targets.isEmpty()) {
                boolean anyWorking = false;
                boolean anyUnconfirmed = false;
                for (Recipient r : targets) {
                    if (!r.readConfirmed) anyUnconfirmed = true;
                    if (r.status.contains("处理") || r.status.contains("思考") || r.status.contains("运行")) {
                        anyWorking = true;
                    }
                }
                if (anyWorking) state = HarnessV2Contracts.LiveState.WORKING;
                else if (anyUnconfirmed && readCount() == 0) state = HarnessV2Contracts.LiveState.WAITING;
            }
            return new HarnessV2Contracts.DualSpeedMessage(
                    id,
                    roomId,
                    kind,
                    self ? "user" : "assistant",
                    actor,
                    fromId,
                    text,
                    at,
                    vis,
                    threadId,
                    replyTo,
                    refVersionId,
                    state,
                    broadcast ? "broadcast" : "room",
                    attachments,
                    anonymous,
                    anonymousAlias,
                    revealed
            );
        }
        String mode() {return targets.isEmpty() ? "普通讨论" : broadcast ? "群发" : "定向投递";}
        String recordLabel() {
            if(origin.isEmpty() && recordType.isEmpty())return "";
            String label="summary".equals(origin)?"历史摘要":"excerpt".equals(origin)?"原文节选":"event".equals(origin)?"群内原件":"群内记录";
            if(!recordVersion.isEmpty())label+=" · "+recordVersion;
            if(!verificationId.isEmpty())label+=" · 验收 "+verificationId;
            if(!previewVersionId.isEmpty())label+=" · 原型 "+previewVersionId;
            return label;
        }
        boolean needsDetail(){return !recordLabel().isEmpty() || !preview(text).equals(text);}
        int readCount() {
            int count = 0;
            for (Recipient recipient : targets) if (recipient.readConfirmed) count++;
            return count;
        }
    }

    static String preview(String body) {
        if(body==null || body.isEmpty())return "";
        int position=0,lines=1,chars=0;
        while(position<body.length() && chars<480) {
            int cp=body.codePointAt(position);
            if(cp=='\n' && ++lines>10)break;
            position+=Character.charCount(cp);
            chars++;
        }
        return position==body.length()?body:body.substring(0,position)+"…";
    }
    static final class Page {
        final String cursor;
        final long roomSeq;
        final LinkedHashMap<String,Person> people = new LinkedHashMap<>();
        final LinkedHashMap<String,Person> candidates = new LinkedHashMap<>();
        final LinkedHashMap<String,Person> pending = new LinkedHashMap<>();
        final List<Message> messages = new ArrayList<>();
        Page(Project selected, JSONObject data) {
            if (!data.optBoolean("ok", false) || !sameWorkspaceDir(selected.dir, str(data, "workspaceDir"))
                    || data.optJSONArray("messages") == null) {
                throw new IllegalStateException("项目回执有变化，已停止加载，请重新选择。");
            }
            cursor = str(data, "nextCursor");
            long explicitRoomSeq = Math.max(0L, data.optLong("roomSeq",
                    data.optLong("latestSeq", data.optLong("seq", 0L))));
            long maxMsgSeq = 0L;
            JSONArray users = data.optJSONArray("participants");
            for (int i = 0; users != null && i < users.length(); i++) {
                JSONObject obj = users.optJSONObject(i);
                if (obj == null) continue;
                Person p = new Person(obj);
                if (!p.id.isEmpty()) people.put(p.id, p);
            }
            JSONArray invites = data.optJSONArray("candidates");
            for (int i = 0; invites != null && i < invites.length(); i++) {
                JSONObject row = invites.optJSONObject(i);
                if (row == null) continue;
                Person p = new Person(row);
                if (!p.id.isEmpty()) candidates.put(p.id, p);
            }
            JSONArray waiting=data.optJSONArray("pendingInvitations");
            for(int i=0;waiting!=null && i<waiting.length();i++) {
                JSONObject row=waiting.optJSONObject(i);
                if(row==null)continue;
                Person p=new Person(row);
                if(!p.id.isEmpty() && !p.invitationId.isEmpty()) {
                    pending.put(p.id,p);
                    candidates.remove(p.id);
                }
            }
            JSONArray rows = data.optJSONArray("messages");
            for (int i = 0; rows != null && i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row == null) continue;
                Message message = new Message(row);
                if (!message.id.isEmpty()) {
                    messages.add(message);
                    if (message.seq > maxMsgSeq) maxMsgSeq = message.seq;
                }
            }
            roomSeq = explicitRoomSeq > 0L ? explicitRoomSeq : maxMsgSeq;
        }
    }

    static final class Feed {
        final LinkedHashMap<String,Message> messages = new LinkedHashMap<>();
        final LinkedHashMap<String,Person> people = new LinkedHashMap<>();
        final LinkedHashMap<String,Person> candidates = new LinkedHashMap<>();
        final LinkedHashMap<String,Person> pending = new LinkedHashMap<>();
        String cursor = "";
        long roomSeq = 0L;
        boolean loaded;
        String rosterDelta(Page next) {
            if(!loaded)return "";
            int added=0,removed=0,changed=0;
            for(Person p:next.people.values()) {
                Person old=people.get(p.id);
                if(old==null)added++;
                else if(old.canSend!=p.canSend || !old.label.equals(p.label))changed++;
            }
            for(String id:people.keySet())if(!next.people.containsKey(id))removed++;
            if(added+removed+changed==0)return "";
            return "成员变化"+(added>0?" · 新增 "+added+" 位":"")+(removed>0?" · 移出 "+removed+" 位":"")
                    +(changed>0?" · 信息更新 "+changed+" 位":"");
        }
        boolean merge(Page page, boolean older) {
            if (page == null) return false;
            boolean staleSnapshot = !older && page.roomSeq > 0L && roomSeq > 0L && page.roomSeq < roomSeq;
            boolean changed = false;
            if (older || messages.isEmpty()) cursor = page.cursor;
            if (!older && (!staleSnapshot || !loaded)) {
                loaded = true;
                pending.clear();
                pending.putAll(page.pending);
                people.clear();
                people.putAll(page.people);
                candidates.clear();
                candidates.putAll(page.candidates);
            }
            if (!older && page.roomSeq > roomSeq) {
                roomSeq = page.roomSeq;
            }
            boolean conservativeMerge = older || staleSnapshot;
            LinkedHashMap<String,Message> batch = new LinkedHashMap<>();
            for (Message incoming : page.messages) {
                Message old = findMatchingExistingLocked(incoming);
                if (conservativeMerge && old != null && !old.optimistic) {
                    Message kept = old.mergeWithIncoming(incoming, true);
                    if (!old.fingerprint.equals(kept.fingerprint)) {
                        messages.put(old.id, kept);
                        changed = true;
                    }
                    continue;
                }
                Message existingInBatch = batch.get(incoming.id);
                Message merged = old != null ? old.mergeWithIncoming(incoming, false) : incoming;
                if (existingInBatch != null) {
                    merged = existingInBatch.mergeWithIncoming(merged, false);
                }
                if (old != null && !old.id.equals(merged.id)) {
                    messages.remove(old.id);
                    changed = true;
                }
                if (old == null || !old.fingerprint.equals(merged.fingerprint)) changed = true;
                batch.put(merged.id, merged);
                if (merged.seq > roomSeq) roomSeq = merged.seq;
            }
            if (older) {
                batch.putAll(messages);
                messages.clear();
            }
            messages.putAll(batch);
            if (resortMessagesLocked()) changed = true;
            return changed;
        }
        private Message findMatchingExistingLocked(Message incoming) {
            if (incoming == null) return null;
            Message old = !incoming.id.isEmpty() ? messages.get(incoming.id) : null;
            if (old == null && !incoming.requestId.isEmpty()) {
                old = findByRequestIdLocked(incoming.requestId);
            }
            if (old == null && !incoming.clientRequestId.isEmpty()
                    && !incoming.clientRequestId.equals(incoming.requestId)) {
                old = findByRequestIdLocked(incoming.clientRequestId);
            }
            return old;
        }
        private Message findByRequestIdLocked(String reqId) {
            if (reqId == null || reqId.trim().isEmpty()) return null;
            for (Message m : messages.values()) {
                if (m != null && m.matchesRequestId(reqId)) return m;
            }
            return null;
        }
        Message findByRequestId(String reqId) {
            return findByRequestIdLocked(reqId);
        }
        boolean mergeSingleMessage(Message incoming) {
            if (incoming == null || incoming.id.isEmpty()) return false;
            Message old = findMatchingExistingLocked(incoming);
            Message merged = old != null ? old.mergeWithIncoming(incoming, false) : incoming;
            if (old != null && !old.id.equals(merged.id)) {
                messages.remove(old.id);
            }
            boolean changed = old == null || !old.fingerprint.equals(merged.fingerprint);
            messages.put(merged.id, merged);
            if (merged.seq > roomSeq) roomSeq = merged.seq;
            if (resortMessagesLocked()) changed = true;
            return changed;
        }

        /**
         * 一等公民本地乐观消息：群聊点击发送瞬间立即可上屏，不依赖任何弹窗草稿拼装。
         */
        Message addOptimisticMessage(
                String localId,
                String requestId,
                String text,
                List<String> attachmentNames,
                String atIso
        ) {
            List<RemoteCodexChat.Attachment> atts = new ArrayList<>();
            if (attachmentNames != null) {
                for (String rawName : attachmentNames) {
                    String n = rawName == null ? "" : rawName.trim();
                    if (!n.isEmpty()) {
                        atts.add(new RemoteCodexChat.Attachment(n, "", "", 0L, "", "", ""));
                    }
                }
            }
            return addOptimisticMessageWithAttachments(localId, requestId, text, atts, atIso);
        }

        Message addOptimisticMessageWithAttachments(
                String localId,
                String requestId,
                String text,
                List<RemoteCodexChat.Attachment> attachments,
                String atIso
        ) {
            String cleanReq = requestId == null ? "" : requestId.trim();
            String cleanId = localId == null || localId.trim().isEmpty()
                    ? ("opt-" + (!cleanReq.isEmpty() ? cleanReq : UUID.randomUUID().toString()))
                    : localId.trim();
            String iso = atIso != null && !atIso.trim().isEmpty()
                    ? atIso.trim()
                    : java.time.Instant.now().toString();
            JSONObject obj = new JSONObject();
            try {
                obj.put("id", cleanId);
                if (!cleanReq.isEmpty()) {
                    obj.put("requestId", cleanReq);
                    obj.put("clientRequestId", cleanReq);
                }
                obj.put("at", iso);
                obj.put("atMs", parseIsoTimeMs(iso));
                obj.put("from", "我");
                obj.put("fromId", "owner");
                obj.put("self", true);
                obj.put("optimistic", true);
                obj.put("failed", false);
                obj.put("text", text == null ? "" : text);
            } catch (Throwable ignored) {}
            Message opt = new Message(obj, text == null ? "" : text, Collections.emptyList(), attachments);
            mergeSingleMessage(opt);
            return messages.get(opt.id);
        }

        boolean markOptimisticFailed(String requestId, String errorText) {
            String cleanKey = requestId == null ? "" : requestId.trim();
            if (cleanKey.isEmpty()) return false;
            Message target = findByRequestIdLocked(cleanKey);
            if (target == null) target = messages.get(cleanKey);
            if (target == null) return false;
            Message updated = target.withOptimisticFailed(errorText);
            messages.put(updated.id, updated);
            return true;
        }

        boolean reconcileOptimisticWithServer(Message serverMsg) {
            return mergeSingleMessage(serverMsg);
        }

        boolean removeOptimisticByRequestId(String requestId) {
            String cleanKey = requestId == null ? "" : requestId.trim();
            if (cleanKey.isEmpty()) return false;
            Message target = findByRequestIdLocked(cleanKey);
            if (target == null) target = messages.get(cleanKey);
            if (target == null || !target.optimistic) return false;
            return messages.remove(target.id) != null;
        }

        /**
         * 严格满足传递性的稳定排序：
         * - 若全部消息既无 seq 又无 atMs，保持现有 LinkedHashMap 插入顺序（兼容老翻页顺序）；
         * - 带 seq > 0 的正式消息按 (seq ASC, atMs ASC, 原序 ASC) 排；
         * - 无 seq 但带 atMs > 0 的非乐观消息按 atMs 归并到对应时间位（若无 seq 消息则整体按 atMs 稳定排序）；
         * - 无 seq 的本地乐观消息稳排在末尾并按 (atMs ASC, 原序 ASC) 排序。
         */
        private boolean resortMessagesLocked() {
            if (messages.size() <= 1) return false;
            boolean hasAnySeq = false;
            boolean hasAnyAtMs = false;
            for (Message m : messages.values()) {
                if (m.seq > 0L) hasAnySeq = true;
                if (m.atMs > 0L) hasAnyAtMs = true;
            }
            if (!hasAnySeq && !hasAnyAtMs) return false;

            List<Message> original = new ArrayList<>(messages.values());
            List<Integer> seqBucket = new ArrayList<>();
            List<Integer> timedNoSeqBucket = new ArrayList<>();
            List<Integer> untimedNoSeqBucket = new ArrayList<>();
            List<Integer> optimisticNoSeqBucket = new ArrayList<>();

            for (int i = 0; i < original.size(); i++) {
                Message m = original.get(i);
                if (m.seq > 0L) {
                    seqBucket.add(i);
                } else if (m.optimistic) {
                    optimisticNoSeqBucket.add(i);
                } else if (m.atMs > 0L) {
                    timedNoSeqBucket.add(i);
                } else {
                    untimedNoSeqBucket.add(i);
                }
            }

            seqBucket.sort((ia, ib) -> {
                Message a = original.get(ia);
                Message b = original.get(ib);
                int c = Long.compare(a.seq, b.seq);
                if (c != 0) return c;
                if (a.atMs > 0L && b.atMs > 0L) {
                    c = Long.compare(a.atMs, b.atMs);
                    if (c != 0) return c;
                }
                return Integer.compare(ia, ib);
            });

            timedNoSeqBucket.sort((ia, ib) -> {
                Message a = original.get(ia);
                Message b = original.get(ib);
                int c = Long.compare(a.atMs, b.atMs);
                return c != 0 ? c : Integer.compare(ia, ib);
            });

            optimisticNoSeqBucket.sort((ia, ib) -> {
                Message a = original.get(ia);
                Message b = original.get(ib);
                if (a.atMs > 0L && b.atMs > 0L) {
                    int c = Long.compare(a.atMs, b.atMs);
                    if (c != 0) return c;
                }
                return Integer.compare(ia, ib);
            });

            List<Message> ordered = new ArrayList<>(original.size());
            // 无 seq 无 atMs 的历史条目保持前置顺序
            for (int idx : untimedNoSeqBucket) {
                ordered.add(original.get(idx));
            }
            // 将 seqBucket 与 timedNoSeqBucket 线性稳定归并（若 seq 项带 atMs 则按时间戳穿插，否则 seq 优先在前）
            int si = 0, ti = 0;
            while (si < seqBucket.size() && ti < timedNoSeqBucket.size()) {
                Message sm = original.get(seqBucket.get(si));
                Message tm = original.get(timedNoSeqBucket.get(ti));
                if (sm.atMs > 0L && tm.atMs < sm.atMs) {
                    ordered.add(tm);
                    ti++;
                } else {
                    ordered.add(sm);
                    si++;
                }
            }
            while (si < seqBucket.size()) ordered.add(original.get(seqBucket.get(si++)));
            while (ti < timedNoSeqBucket.size()) ordered.add(original.get(timedNoSeqBucket.get(ti++)));
            for (int idx : optimisticNoSeqBucket) {
                ordered.add(original.get(idx));
            }

            boolean orderChanged = false;
            for (int i = 0; i < original.size(); i++) {
                if (original.get(i) != ordered.get(i)) {
                    orderChanged = true;
                    break;
                }
            }
            if (!orderChanged) return false;
            messages.clear();
            for (Message m : ordered) {
                messages.put(m.id, m);
            }
            return true;
        }
        String person(String id, String label) {
            Person p = people.get(id);
            return p != null && !p.label.isEmpty() ? p.label : label.isEmpty() ? "未标注会话" : label;
        }
        List<HarnessV2Contracts.DualSpeedMessage> toDualSpeedMessages(
                String roomId, HarnessV2Contracts.SpaceKind kind) {
            List<HarnessV2Contracts.DualSpeedMessage> out = new ArrayList<>(messages.size());
            for (Message m : messages.values()) {
                if (m != null && !m.id.isEmpty()) {
                    out.add(m.toDualSpeedMessage(roomId, kind, this));
                }
            }
            return out;
        }
        JSONArray toAuthorizedRoomMessagesJson() {
            JSONArray arr = new JSONArray();
            for (Message m : messages.values()) {
                if (m != null && m.rawJson != null) {
                    arr.put(m.rawJson);
                }
            }
            return arr;
        }
    }

    /** 群聊附件元数据（与桌面 /api/exoskeleton/project-room/upload 及 room send attachments 严格对齐）。 */
    static final class RoomAttachment {
        final String id, sha256, name, kind, mime, path, url, localPath;
        final long size;

        RoomAttachment(String id, String sha256, String name, String kind, String mime,
                       long size, String path, String url, String localPath) {
            this.id = id == null ? "" : id.trim();
            this.sha256 = sha256 == null ? "" : sha256.trim().toLowerCase(Locale.ROOT);
            this.name = name == null ? "" : name.trim();
            this.mime = RemoteCodexChat.Attachment.inferMimeType(mime, kind, this.name);
            this.kind = "image".equalsIgnoreCase(kind == null ? "" : kind.trim())
                    || this.mime.startsWith("image/") ? "image" : "file";
            this.size = Math.max(0L, size);
            this.path = path == null ? "" : path.trim();
            this.url = url == null ? "" : url.trim();
            this.localPath = localPath == null ? "" : localPath.trim();
        }

        boolean isImage() {
            return "image".equals(kind) || mime.startsWith("image/");
        }

        JSONObject toWireJson() throws Exception {
            JSONObject o = new JSONObject()
                    .put("id", id)
                    .put("name", name.isEmpty() ? "附件" : name)
                    .put("kind", kind)
                    .put("mime", mime)
                    .put("size", size);
            if (!sha256.isEmpty()) o.put("sha256", sha256);
            if (!path.isEmpty()) o.put("path", path);
            if (!url.isEmpty()) o.put("url", url);
            return o;
        }

        JSONObject toPersistJson() throws Exception {
            JSONObject o = toWireJson();
            if (!localPath.isEmpty()) o.put("localPath", localPath);
            return o;
        }

        RemoteCodexChat.Attachment toUiAttachment() {
            return new RemoteCodexChat.Attachment(
                    id, name.isEmpty() ? "附件" : name, kind, mime, size, "", sha256, localPath, url);
        }

        String identityKey() {
            if (!id.isEmpty()) return "id:" + id;
            if (!sha256.isEmpty()) return "sha:" + sha256;
            if (!url.isEmpty()) return "url:" + url;
            return "name:" + name + ":" + size;
        }

        static RoomAttachment fromJson(JSONObject o) {
            if (o == null) return null;
            String id = str(o, "id");
            String sha = str(o, "sha256");
            String name = str(o, "name");
            String kind = str(o, "kind");
            String mime = !str(o, "mime").isEmpty() ? str(o, "mime") : str(o, "mimeType");
            long size = o.optLong("size", o.optLong("sizeBytes", 0L));
            String path = str(o, "path");
            String url = str(o, "url");
            String localPath = str(o, "localPath");
            if (name.isEmpty() && path.isEmpty() && url.isEmpty() && id.isEmpty()) return null;
            return new RoomAttachment(id, sha, name.isEmpty() ? "附件" : name, kind, mime, size, path, url, localPath);
        }

        static RoomAttachment fromUploadResponse(JSONObject resp, String localPath) {
            if (resp == null || !resp.optBoolean("ok", false)) {
                String err = resp != null ? str(resp, "error") : "";
                throw new IllegalStateException(err.isEmpty() ? "群聊附件上传未成功。" : err);
            }
            JSONObject att = resp.optJSONObject("attachment");
            if (att == null) throw new IllegalStateException("电脑未返回已上传的附件信息。");
            RoomAttachment parsed = fromJson(att);
            if (parsed == null) throw new IllegalStateException("电脑返回的附件信息不完整。");
            if (localPath == null || localPath.trim().isEmpty()) return parsed;
            return new RoomAttachment(parsed.id, parsed.sha256, parsed.name, parsed.kind,
                    parsed.mime, parsed.size, parsed.path, parsed.url, localPath.trim());
        }
    }

    static final class WaitingHostTarget {
        final String id, name, deliveryId;

        WaitingHostTarget(String id, String name, String deliveryId) {
            this.id = id == null ? "" : id.trim();
            this.name = name == null ? "" : name.trim();
            this.deliveryId = deliveryId == null ? "" : deliveryId.trim();
        }

        String displayName() {
            return !name.isEmpty() ? name : id;
        }
    }

    static final class SendResult {
        final String workspaceDir, requestId, messageId, deliveryNote;
        final boolean replay, partial, silentNoWake;
        final List<WaitingHostTarget> waitingHostTargets;
        final List<String> skippedMutedIds;
        final Message message;

        SendResult(String workspaceDir, String requestId, String messageId, boolean replay, boolean partial,
                   boolean silentNoWake, String deliveryNote, List<WaitingHostTarget> waitingHostTargets,
                   List<String> skippedMutedIds, Message message) {
            this.workspaceDir = workspaceDir == null ? "" : workspaceDir.trim();
            this.requestId = requestId == null ? "" : requestId.trim();
            this.messageId = messageId == null ? "" : messageId.trim();
            this.replay = replay;
            this.partial = partial;
            this.silentNoWake = silentNoWake;
            this.deliveryNote = deliveryNote == null ? "" : deliveryNote.trim();
            this.waitingHostTargets = waitingHostTargets == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(waitingHostTargets));
            this.skippedMutedIds = skippedMutedIds == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(skippedMutedIds));
            this.message = message;
        }

        static SendResult parseSendResponse(Draft draft, JSONObject response) {
            if (draft == null) throw new IllegalStateException("发送草稿为空。");
            if (response == null || !response.optBoolean("ok", false)) {
                String err = response != null ? str(response, "error") : "";
                throw new IllegalStateException(err.isEmpty() ? "未收到电脑的发送确认。" : err);
            }
            String respDir = response.optString("workspaceDir", draft.dir);
            if (!sameWorkspaceDir(draft.dir, respDir)) {
                throw new IllegalStateException("发送结果与所选项目不一致，请核对。");
            }
            JSONObject msgObj = response.optJSONObject("message");
            Message parsedMsg = msgObj != null ? new Message(msgObj).withRequestId(draft.requestId) : null;
            String messageId = !str(response, "messageId").isEmpty()
                    ? str(response, "messageId")
                    : (parsedMsg != null ? parsedMsg.id : "");
            String reqId = !str(response, "requestId").isEmpty() ? str(response, "requestId") : draft.requestId;
            boolean replay = response.optBoolean("replay", false);
            boolean partial = response.optBoolean("partial", false);
            String deliveryNote = str(response, "deliveryNote");

            List<WaitingHostTarget> waiting = new ArrayList<>();
            JSONArray waitArr = response.optJSONArray("waitingHostTargets");
            for (int i = 0; waitArr != null && i < waitArr.length(); i++) {
                JSONObject w = waitArr.optJSONObject(i);
                if (w == null) continue;
                String wid = str(w, "id");
                String wname = str(w, "name");
                String wdel = str(w, "deliveryId");
                if (!wid.isEmpty() || !wname.isEmpty()) {
                    waiting.add(new WaitingHostTarget(wid, wname, wdel));
                }
            }
            List<String> skipped = new ArrayList<>();
            JSONArray skipArr = response.optJSONArray("skippedMutedIds");
            for (int i = 0; skipArr != null && i < skipArr.length(); i++) {
                String sid = skipArr.optString(i, "").trim();
                if (!sid.isEmpty()) skipped.add(sid);
            }
            boolean silentNoWake = response.has("silentNoWake")
                    ? response.optBoolean("silentNoWake", draft.silentNoWake)
                    : (draft.silentNoWake || (!draft.broadcast && draft.targets.isEmpty()));
            return new SendResult(
                    respDir, reqId, messageId, replay, partial, silentNoWake,
                    deliveryNote, waiting, skipped, parsedMsg);
        }
    }

    /** 按原请求号 sentRequestId 核对结果三态：已查到 / 确认未入群 / 查询暂不可用。 */
    enum SentRequestLookupState {
        FOUND,
        NOT_FOUND,
        QUERY_UNAVAILABLE
    }

    static final class SentRequestLookupResult {
        final SentRequestLookupState state;
        final String sentRequestId;
        final Message message;
        final String detail;

        SentRequestLookupResult(SentRequestLookupState state, String sentRequestId, Message message, String detail) {
            this.state = state != null ? state : SentRequestLookupState.QUERY_UNAVAILABLE;
            this.sentRequestId = sentRequestId == null ? "" : sentRequestId.trim();
            this.message = message;
            this.detail = detail == null ? "" : detail.trim();
        }
    }

    static final class Draft {
        final String dir, text, replyTo, refVersionId, requestId;
        final List<String> targets;
        final List<RoomAttachment> attachments;
        final boolean broadcast, silentNoWake, reusingRequest;
        final boolean anonymous, revealed;
        final String anonymousAlias;

        Draft(Project p, String text, String replyTo, List<String> ids, Feed feed) {
            this(p, text, replyTo, "", ids, feed);
        }
        Draft(Project p, String text, String replyTo, String refVersionId, List<String> ids, Feed feed) {
            this(p, text, replyTo, refVersionId, ids, feed, null);
        }
        Draft(Project p, String text, String replyTo, String refVersionId, List<String> ids, Feed feed, JSONObject pending) {
            this(p, text, replyTo, refVersionId, ids, false, Collections.emptyList(), feed, pending);
        }
        Draft(
                Project p,
                String text,
                String replyTo,
                String refVersionId,
                List<String> ids,
                boolean explicitSilentNoWake,
                List<RoomAttachment> attachments,
                Feed feed,
                JSONObject pending
        ) {
            this(p, text, replyTo, refVersionId, ids, explicitSilentNoWake, attachments,
                    false, "", false, feed, pending);
        }
        Draft(
                Project p,
                String text,
                String replyTo,
                String refVersionId,
                List<String> ids,
                boolean explicitSilentNoWake,
                List<RoomAttachment> attachments,
                boolean anonymous,
                String anonymousAlias,
                boolean revealed,
                Feed feed,
                JSONObject pending
        ) {
            this.dir = p.dir;
            this.text = text == null ? "" : text.trim();
            this.replyTo = replyTo == null ? "" : replyTo.trim();
            this.refVersionId = refVersionId == null ? "" : refVersionId.trim();
            this.anonymous = anonymous;
            this.anonymousAlias = anonymousAlias == null ? "" : anonymousAlias.trim();
            this.revealed = revealed;
            List<String> safeIds = ids == null ? Collections.emptyList() : ids;
            List<RoomAttachment> cleanAttachments = new ArrayList<>();
            if (attachments != null) {
                for (RoomAttachment att : attachments) {
                    if (att != null) cleanAttachments.add(att);
                }
            }
            if (cleanAttachments.size() > MAX_ATTACHMENTS) {
                throw new IllegalStateException("单条消息最多附带 " + MAX_ATTACHMENTS + " 个附件。");
            }
            this.attachments = Collections.unmodifiableList(cleanAttachments);
            this.silentNoWake = explicitSilentNoWake && safeIds.isEmpty();
            this.broadcast = !this.silentNoWake && safeIds.isEmpty();
            List<String> targetList = this.silentNoWake
                    ? new ArrayList<>()
                    : (this.broadcast ? new ArrayList<>(feed.people.keySet()) : new ArrayList<>(safeIds));
            // Only reuse the id with the original body, reference, attachments and exact audience.
            JSONArray previous = pending == null ? null : pending.optJSONArray("targets");
            boolean sameAttachments = samePendingAttachments(pending, this.attachments);
            boolean same = previous != null && previous.length() == targetList.size()
                    && sameWorkspaceDir(dir, pending.optString("workspaceDir")) && this.text.equals(pending.optString("text"))
                    && this.replyTo.equals(pending.optString("replyTo"))
                    && this.refVersionId.equals(pending.optString("refVersionId"))
                    && this.broadcast == pending.optBoolean("broadcast")
                    && this.silentNoWake == pending.optBoolean("silentNoWake", false)
                    && this.anonymous == pending.optBoolean("anonymous", false)
                    && this.anonymousAlias.equals(pending.optString("anonymousAlias", "").trim())
                    && this.revealed == pending.optBoolean("revealed", false)
                    && sameAttachments
                    && !str(pending, "requestId").isEmpty();
            if (same) {
                List<String> order = new ArrayList<>();
                for (int i = 0; i < previous.length(); i++) order.add(previous.optString(i));
                same = new HashSet<>(order).equals(new HashSet<>(targetList));
                if (same) targetList = order;
            }
            this.targets = Collections.unmodifiableList(targetList);
            this.reusingRequest = same;
            this.requestId = same ? str(pending, "requestId") : UUID.randomUUID().toString();
            if ((this.text.isEmpty() && this.attachments.isEmpty()) || this.text.length() > 6000) {
                throw new IllegalStateException("请输入 1 到 6000 个字符。");
            }
            if (!this.replyTo.isEmpty() && !feed.messages.containsKey(this.replyTo)) {
                throw new IllegalStateException("引用的消息已变化。");
            }
            checkRecipients(feed);
        }

        private static boolean samePendingAttachments(JSONObject pending, List<RoomAttachment> current) {
            if (pending == null) return false;
            JSONArray prev = pending.optJSONArray("attachments");
            int prevLen = prev == null ? 0 : prev.length();
            if (prevLen != current.size()) return false;
            for (int i = 0; i < prevLen; i++) {
                RoomAttachment p = RoomAttachment.fromJson(prev.optJSONObject(i));
                if (p == null || !p.identityKey().equals(current.get(i).identityKey())) return false;
            }
            return true;
        }

        void checkRecipients(Feed feed) {
            if (silentNoWake) {
                return;
            }
            if (targets.isEmpty()) throw new IllegalStateException("当前群里没有可提醒的会话，请先邀请成员。");
            if (broadcast) {
                if (!feed.people.keySet().equals(new HashSet<>(targets))) {
                    throw new IllegalStateException("群成员已变化，请重新确认群发。");
                }
                return;
            }
            for (String id : targets) {
                Person recipient = feed.people.get(id);
                if (recipient == null || !recipient.canSend) throw new IllegalStateException("收件人已变化，请重新选择。");
            }
        }

        JSONObject body() throws Exception {
            JSONObject obj = new JSONObject().put("action", "send").put("workspaceDir", dir)
                    .put("requestId", requestId).put("text", text).put("targets", new JSONArray(targets));
            if (broadcast) obj.put("broadcast", true);
            if (!replyTo.isEmpty()) obj.put("replyTo", replyTo);
            if (!refVersionId.isEmpty()) {
                JSONObject locked = NaturalIntentBridge.buildVersionLockedReplyPayload(
                        text, replyTo, refVersionId, requestId, "", Collections.emptyList());
                obj.put("refMessageId", locked.optString("refMessageId", replyTo));
                obj.put("refVersionId", locked.optString("refVersionId", refVersionId));
            }
            if (!attachments.isEmpty()) {
                JSONArray attArr = new JSONArray();
                for (RoomAttachment att : attachments) {
                    attArr.put(att.toWireJson());
                }
                obj.put("attachments", attArr);
            }
            if (anonymous) {
                obj.put("anonymous", true);
                if (!anonymousAlias.isEmpty()) obj.put("anonymousAlias", anonymousAlias);
                if (revealed) obj.put("revealed", true);
            }
            return obj;
        }

        JSONObject pendingSnapshot() throws Exception {
            JSONObject snap = body();
            if (silentNoWake) snap.put("silentNoWake", true);
            if (!attachments.isEmpty()) {
                JSONArray persisted = new JSONArray();
                for (RoomAttachment att : attachments) {
                    persisted.put(att.toPersistJson());
                }
                snap.put("attachments", persisted);
            }
            return snap;
        }
    }

    static final class RosterChanged extends IllegalStateException {
        RosterChanged(String message){super(message);}
    }
    /** 发送已出站但外层回包不可确认（如 502 / 200 非 JSON / 读断链），绝不重复 POST，请切网后按原号续拉核对。 */
    static final class OutcomeUnknownException extends IllegalStateException {
        OutcomeUnknownException(String message){super(message);}
    }
    /** 电脑端不支持匿名议题或匿名开关被拒：严禁静默降级发往实名真群。 */
    static final class AnonymousUnsupportedException extends IllegalStateException {
        final String errorCode;
        AnonymousUnsupportedException(String message) {
            this("anonymous_unsupported", message);
        }
        AnonymousUnsupportedException(String errorCode, String message) {
            super(message);
            this.errorCode = errorCode == null || errorCode.trim().isEmpty()
                    ? "anonymous_unsupported" : errorCode.trim();
        }
    }
    /**
     * 每次请求前仅取一次最新 active 档案快照并核对 samePair：
     * - 非同一配对电脑或已退出配对时直接抛出异常（零网络发出）；
     * - 属于同一配对电脑时返回最新快照，后续通道校验与发包全链路使用最新地址，不被旧快照压盖。
     */
    private ExoHostProfileStore.HostProfile requireFreshPairedHost() {
        ExoHostProfileStore.HostProfile active = activeHostSupplier.get();
        ExoHostProfileStore.HostProfile fresh = ExoHostProfileStore.resolveFreshSamePairHost(pinnedHost, active);
        if (fresh == null) {
            throw new IllegalStateException("配对电脑已切换，请重新打开群聊。");
        }
        return fresh;
    }
    RoomConversationLink conversation(Project p, String id, String msg) throws Exception {
        JSONObject data = call(RoomConversationLink.request(p.dir, id, msg));
        return RoomConversationLink.read(data, p.dir, id, msg);
    }

    private JSONObject call(JSONObject body) {
        return callPath(PATH, body);
    }

    private JSONObject callPath(String endpointPath, JSONObject body) {
        ExoHostProfileStore.HostProfile freshHost = requireFreshPairedHost();
        if (!PairedUpdate.hasEncryptedUpdateChannel(freshHost)) {
            throw new IllegalStateException("请先在“我的电脑”检查已配对的加密连接。");
        }
        String targetPath = endpointPath == null || endpointPath.trim().isEmpty() ? PATH : endpointPath.trim();
        String act = body != null ? body.optString("action", "") : "";
        boolean readOnly = "projects".equals(act) || "history".equals(act)
                || "conversation".equals(act) || "read".equals(act);
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                app, freshHost, "POST", targetPath, body, readOnly ? 26000 : 0, readOnly);
        requireFreshPairedHost();
        if(r==null)throw new IllegalStateException("未收到电脑的群聊回包。");
        if (!r.ok || !r.encrypted || r.data == null || !r.data.optBoolean("ok", false)) {
            if ("stealth_active".equals(r.error)) throw new IllegalStateException("隐身期间不会连接电脑。");
            if (!readOnly && r.outcomeUnknown) {
                throw new OutcomeUnknownException("本次群聊消息已发出但回包未能确认，未自动重发。请刷新或切网后按原消息号核对群记录。");
            }
            if (r.status == 401 || r.status == 403) throw new IllegalStateException("请核对这台电脑的远程配对和项目授权。");
            if ("conversation".equals(body.optString("action")) && (r.status == 409 || r.status == 400 || r.status == 404))
                throw new IllegalStateException("暂时无法核对这位成员的会话，请刷新群聊或从对应软件查看。");
            if (r.status == 409) {
                if(r.encrypted && r.data!=null && "roster_changed".equals(r.data.optString("reason"))) {
                    String notice=str(r.data,"error");
                    if(!notice.isEmpty() && notice.length()<=300)throw new RosterChanged(notice);
                }
                throw new RosterChanged("项目或收件人有变化，请刷新后核对。");
            }
            if(r.status==404 && body.has("messageId"))throw new IllegalStateException("本群已无法核对这条原件。");
            throw new IllegalStateException("暂时没有收到电脑的群聊回包，请检查中转后刷新。");
        }
        String respComputerId = !str(r.data, "computerId").isEmpty()
                ? str(r.data, "computerId") : str(r.data, "hostId");
        String respKeyId = str(r.data, "keyId");
        if ((!respComputerId.isEmpty() && !RemoteCodexChat.supported(respComputerId)
                && !freshHost.hostId.equals(respComputerId))
                || (!respKeyId.isEmpty() && !freshHost.keyId.equalsIgnoreCase(respKeyId))) {
            throw new IllegalStateException("回包电脑身份与当前配对不一致，已拦截。");
        }
        return r.data;
    }

    List<Project> loadProjects() throws Exception {
        return projects(call(new JSONObject().put("action", "projects").put("summary", "overview")));
    }
    Page history(Project project, String cursor) throws Exception {
        return new Page(project,call(historyRequest(project,cursor,"")));
    }
    static JSONObject historyRequest(Project project,String cursor,String id) throws Exception {
        if(project==null || project.dir.isEmpty() || (!id.isEmpty() && !cursor.isEmpty()))
            throw new IllegalStateException("查原件不能同时翻页。");
        JSONObject body=new JSONObject().put("action","history").put("workspaceDir",project.dir);
        if(!id.isEmpty())body.put("messageId",id);
        if(!cursor.isEmpty())body.put("cursor",cursor);
        return body;
    }
    static Message checkedOriginal(Project project,String id,JSONObject data) {
        Page result=new Page(project,data);
        if(id.isEmpty() || data.optJSONArray("messages").length()!=1 || result.messages.size()!=1
                || !id.equals(result.messages.get(0).id))
            throw new IllegalStateException("电脑没有返回对应的群消息原件。");
        return result.messages.get(0);
    }
    Message original(Project project,String id) throws Exception {
        if(id.isEmpty())throw new IllegalStateException("缺少原消息编号。");
        return checkedOriginal(project,id,call(historyRequest(project,"",id)));
    }
    static JSONObject sentRequestHistoryRequest(Project project, String sentRequestId) throws Exception {
        String cleanId = sentRequestId == null ? "" : sentRequestId.trim();
        if (project == null || project.dir.isEmpty() || cleanId.isEmpty()) {
            throw new IllegalStateException("缺少原发送编号或目标群聊。");
        }
        return new JSONObject()
                .put("action", "history")
                .put("workspaceDir", project.dir)
                .put("sentRequestId", cleanId);
    }

    static SentRequestLookupResult parseSentRequestLookup(
            Project project,
            String sentRequestId,
            ExoRemoteClient.EngineJsonResponse response
    ) {
        String cleanId = sentRequestId == null ? "" : sentRequestId.trim();
        if (project == null || project.dir.isEmpty() || cleanId.isEmpty()) {
            return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                    "缺少原发送编号或目标群聊，暂无法核对。");
        }
        if (response == null) {
            return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                    "未收到电脑的核对回包，已保留原号。");
        }
        if ("stealth_active".equals(response.error)) {
            return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                    "隐身期间不会连接电脑，已保留原号。");
        }
        if (response.ok && response.encrypted && response.data != null && response.data.optBoolean("ok", false)) {
            String respDir = str(response.data, "workspaceDir");
            if (!respDir.isEmpty() && !sameWorkspaceDir(project.dir, respDir)) {
                return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                        "核对回执所属群聊不一致，已保留原号。");
            }
            String respReq = str(response.data, "sentRequestId");
            if (!respReq.isEmpty() && !cleanId.equals(respReq)) {
                return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                        "核对回执编号与原发送号不一致，已保留原号。");
            }
            JSONArray rows = response.data.optJSONArray("messages");
            if (rows == null || rows.length() == 0) {
                return new SentRequestLookupResult(SentRequestLookupState.NOT_FOUND, cleanId, null,
                        "群记录中未查到这一笔发送，可复用原号安全重发。");
            }
            if (rows.length() == 1) {
                JSONObject first = rows.optJSONObject(0);
                if (first != null) {
                    Message found = new Message(first).withRequestId(cleanId);
                    if (!found.id.isEmpty()) {
                        return new SentRequestLookupResult(SentRequestLookupState.FOUND, cleanId, found,
                                "已按原发送号核对到群内真实记录，无需重发。");
                    }
                }
            }
            return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                    "电脑返回的核对记录格式异常，已保留原号。");
        }
        if (response.encrypted && response.status == 404) {
            String err = response.data != null ? str(response.data, "error") : "";
            return new SentRequestLookupResult(SentRequestLookupState.NOT_FOUND, cleanId, null,
                    !err.isEmpty() ? err : "群记录中尚未查到这一笔发送，可复用原号安全重发。");
        }
        if (response.status == 401 || response.status == 403) {
            return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                    "配对或项目授权未通过，核对暂不可用，已保留原号。");
        }
        if (response.status == 400) {
            String err = response.data != null ? str(response.data, "error") : "";
            return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                    !err.isEmpty() ? err : "当前电脑版本暂不支持按原发送号精确核对，请刷新列表确认。");
        }
        return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                "当前暂时无法连接电脑核对，已保留原号与草稿，请稍后再试。");
    }

    SentRequestLookupResult lookupSentRequest(Project project, String sentRequestId) {
        String cleanId = sentRequestId == null ? "" : sentRequestId.trim();
        try {
            ExoHostProfileStore.HostProfile freshHost = requireFreshPairedHost();
            if (!PairedUpdate.hasEncryptedUpdateChannel(freshHost)) {
                return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                        "请先检查已配对的加密连接后再核对。");
            }
            JSONObject body = sentRequestHistoryRequest(project, cleanId);
            ExoRemoteClient.EngineJsonResponse resp = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                    app, freshHost, "POST", PATH, body, 20000, true);
            requireFreshPairedHost();
            if (resp != null && resp.ok && resp.encrypted && resp.data != null) {
                String respComputerId = !str(resp.data, "computerId").isEmpty()
                        ? str(resp.data, "computerId") : str(resp.data, "hostId");
                String respKeyId = str(resp.data, "keyId");
                if ((!respComputerId.isEmpty() && !RemoteCodexChat.supported(respComputerId)
                        && !freshHost.hostId.equals(respComputerId))
                        || (!respKeyId.isEmpty() && !freshHost.keyId.equalsIgnoreCase(respKeyId))) {
                    return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                            "核对回包电脑身份不一致，已拦截。");
                }
            }
            return parseSentRequestLookup(project, cleanId, resp);
        } catch (IllegalStateException e) {
            return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                    e.getMessage() != null ? e.getMessage() : "暂时无法核对这一笔。");
        } catch (Exception e) {
            return new SentRequestLookupResult(SentRequestLookupState.QUERY_UNAVAILABLE, cleanId, null,
                    "核对请求未能发出，已保留原号，请稍后再试。");
        }
    }

    static JSONObject buildUploadRequest(String name, String mime, byte[] bytes) throws Exception {
        if (bytes == null || bytes.length == 0 || bytes.length > MAX_ATTACHMENT_BYTES) {
            throw new IllegalStateException("单文件大小须在 1 字节至 10MB 之间。");
        }
        String safeName = name == null ? "" : name.replaceAll("[\\x00-\\x1f\\\\/]", "_").trim();
        if (safeName.isEmpty()) safeName = "附件.bin";
        if (safeName.length() > 140) safeName = safeName.substring(0, 140);
        String safeMime = mime == null ? "" : mime.trim().toLowerCase(Locale.ROOT);
        return new JSONObject()
                .put("name", safeName)
                .put("mime", safeMime)
                .put("dataBase64", Base64.getEncoder().encodeToString(bytes));
    }

    RoomAttachment uploadAttachment(String name, String mime, byte[] bytes, String localPath) throws Exception {
        ExoHostProfileStore.HostProfile freshHost = requireFreshPairedHost();
        if (!PairedUpdate.hasEncryptedUpdateChannel(freshHost)) {
            throw new IllegalStateException("请先在“我的电脑”检查已配对的加密连接。");
        }
        JSONObject reqBody = buildUploadRequest(name, mime, bytes);
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                app, freshHost, "POST", UPLOAD_PATH, reqBody, 35000, false);
        requireFreshPairedHost();
        if (r == null) throw new IllegalStateException("未收到电脑的附件上传回包。");
        if (!r.ok || !r.encrypted || r.data == null || !r.data.optBoolean("ok", false)) {
            if ("stealth_active".equals(r.error)) throw new IllegalStateException("隐身期间不会连接电脑。");
            if (r.status == 401 || r.status == 403) throw new IllegalStateException("请核对这台电脑的远程配对和授权。");
            if (r.status == 413) throw new IllegalStateException("单文件大小超过 10MB 上限。");
            if (r.status == 415) throw new IllegalStateException("电脑端暂不支持该附件格式。");
            String serverErr = r.data != null ? str(r.data, "error") : "";
            throw new IllegalStateException(!serverErr.isEmpty() ? serverErr : "附件上传失败，请检查电脑连接后重试。");
        }
        return RoomAttachment.fromUploadResponse(r.data, localPath);
    }

    static boolean isSafeRoomUploadUrl(String url) {
        if (url == null) return false;
        String clean = url.trim();
        if (!clean.startsWith(UPLOAD_PREFIX) || clean.contains("..") || clean.contains("\\")) return false;
        String leaf = clean.substring(UPLOAD_PREFIX.length());
        return !leaf.isEmpty() && !leaf.contains("/") && leaf.matches("^[A-Za-z0-9_-]{8,64}\\.[A-Za-z0-9]{1,8}$");
    }

    static byte[] extractDownloadedAttachmentBytes(ExoRemoteClient.EngineJsonResponse r, boolean isBinaryFile) {
        if (r == null || !r.ok || !r.encrypted || r.data == null) {
            String err = (r != null && r.data != null) ? str(r.data, "error") : "";
            throw new IllegalStateException(!err.isEmpty() ? err : "暂时无法从电脑读取该附件。");
        }
        String b64 = str(r.data, "dataB64");
        if (b64.isEmpty()) b64 = str(r.data, "dataBase64");
        if (b64.isEmpty()) b64 = str(r.data, "base64");
        if (!b64.isEmpty()) {
            try {
                byte[] decoded = Base64.getDecoder().decode(b64);
                if (decoded.length == 0 || decoded.length > MAX_ATTACHMENT_BYTES) {
                    throw new IllegalStateException("附件内容大小超出安全范围。");
                }
                return decoded;
            } catch (IllegalArgumentException bad) {
                throw new IllegalStateException("附件编码无效，无法打开。");
            }
        }
        if (r.data.has("rawText") && !isBinaryFile) {
            String rawText = r.data.optString("rawText", "");
            if (!rawText.isEmpty()) {
                return rawText.getBytes(StandardCharsets.UTF_8);
            }
        }
        throw new IllegalStateException(isBinaryFile
                ? "电脑端暂未提供该图片或二进制附件的加密下载，请在电脑端或已缓存设备查看。"
                : "该附件内容为空或暂不可读。");
    }

    byte[] downloadAttachmentBytes(RemoteCodexChat.Attachment att) throws Exception {
        if (att == null) throw new IllegalStateException("缺少附件信息。");
        ExoHostProfileStore.HostProfile freshHost = requireFreshPairedHost();
        if (!PairedUpdate.hasEncryptedUpdateChannel(freshHost)) {
            throw new IllegalStateException("请先在“我的电脑”检查已配对的加密连接。");
        }
        if (!att.mediaToken.isEmpty()) {
            JSONObject body = new JSONObject().put("mediaToken", att.mediaToken);
            ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                    app, freshHost, "POST", RemoteCodexChat.SESSION_MEDIA, body, 30000, true);
            requireFreshPairedHost();
            return extractDownloadedAttachmentBytes(r, att.isImage() || "pdf".equals(att.kind));
        }
        if (isSafeRoomUploadUrl(att.remoteUrl)) {
            ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                    app, freshHost, "GET", att.remoteUrl.trim(), null, 30000, true);
            requireFreshPairedHost();
            boolean binary = att.isImage() || "pdf".equals(att.kind)
                    || att.name.toLowerCase(Locale.ROOT).endsWith(".cdx");
            return extractDownloadedAttachmentBytes(r, binary);
        }
        throw new IllegalStateException("该附件缺少可读取的编号或地址。");
    }

    static JSONObject invitation(Project project, String id, String requestId, Feed feed) throws Exception {
        if (!feed.candidates.containsKey(id)) throw new IllegalStateException("邀请名单已变化，请刷新。");
        return new JSONObject().put("action", "join").put("workspaceDir", project.dir)
                .put("participantId", id).put("requestId", requestId);
    }
    String invite(Project project, String id, String requestId, Feed feed) throws Exception {
        JSONObject r = call(invitation(project, id, requestId, feed));
        if (!sameWorkspaceDir(project.dir, r.optString("workspaceDir", project.dir))) throw new IllegalStateException("邀请回执中的项目有变化。");
        return str(r, "message");
    }
    /** 议题结贴成果与未完查证快照（来自 POST /api/exoskeleton/thought action="read"）。 */
    static final class ThoughtTopicSnapshot {
        final String topicId, roomId, title, status, conclusion;
        final boolean anonymous, revealed, conclusionStale;
        final JSONObject rawJson;

        ThoughtTopicSnapshot(
                String topicId,
                String roomId,
                String title,
                String status,
                String conclusion,
                boolean anonymous,
                boolean revealed,
                JSONObject rawJson
        ) {
            this(topicId, roomId, title, status, conclusion, anonymous, revealed, false, rawJson);
        }

        ThoughtTopicSnapshot(
                String topicId,
                String roomId,
                String title,
                String status,
                String conclusion,
                boolean anonymous,
                boolean revealed,
                boolean conclusionStale,
                JSONObject rawJson
        ) {
            this.topicId = topicId == null ? "" : topicId.trim();
            this.roomId = roomId == null ? "" : roomId.trim();
            this.title = title == null ? "" : title.trim();
            this.status = status == null ? "" : status.trim();
            this.conclusion = conclusion == null ? "" : conclusion.trim();
            this.anonymous = anonymous;
            this.revealed = revealed;
            this.conclusionStale = conclusionStale;
            this.rawJson = rawJson != null ? rawJson : new JSONObject();
        }
    }

    /** 构造唯一后端议题路由 POST /api/exoskeleton/thought action="create" 请求体（免 workspaceDir，逐字对齐 thought-topic.mjs）。 */
    static JSONObject buildCreateThoughtTopicRequest(
            String title,
            String question,
            List<String> memberIds,
            boolean anonymousMode,
            boolean blindFirstRound,
            String requestId
    ) throws Exception {
        return buildCreateThoughtTopicRequest(
                title, question, memberIds, anonymousMode, blindFirstRound, false, requestId);
    }

    static JSONObject buildCreateThoughtTopicRequest(
            String title,
            String question,
            List<String> memberIds,
            boolean anonymousMode,
            boolean blindFirstRound,
            boolean oneTapPair,
            String requestId
    ) throws Exception {
        return buildCreateThoughtTopicRequest(
                title, question, memberIds, anonymousMode, blindFirstRound, oneTapPair, requestId, "");
    }

    static JSONObject buildCreateThoughtTopicRequest(
            String title,
            String question,
            List<String> memberIds,
            boolean anonymousMode,
            boolean blindFirstRound,
            boolean oneTapPair,
            String requestId,
            String originRoomId
    ) throws Exception {
        List<JSONObject> participants = new ArrayList<>();
        if (memberIds != null) {
            for (String m : memberIds) {
                JSONObject seat = parseThoughtParticipantSpec(m, "", "");
                if (seat != null) {
                    participants.add(seat);
                }
            }
        }
        return buildCreateThoughtTopicRequestWithParticipants(
                title, question, participants, anonymousMode, blindFirstRound, oneTapPair, requestId, originRoomId);
    }

    /**
     * 构造符合 daemon/thought-topic.mjs addSeats() 契约的议题建帖请求体：
     * participants 数组元素严格为包含 hostId（及 existing_session 的 sessionId）的 JSONObject，
     * 绝不传递纯字符串数组。
     */
    static JSONObject buildCreateThoughtTopicRequestWithParticipants(
            String title,
            String question,
            List<JSONObject> participantSpecs,
            boolean anonymousMode,
            boolean blindFirstRound,
            boolean oneTapPair,
            String requestId
    ) throws Exception {
        return buildCreateThoughtTopicRequestWithParticipants(
                title, question, participantSpecs, anonymousMode, blindFirstRound, oneTapPair, requestId, "");
    }

    static JSONObject buildCreateThoughtTopicRequestWithParticipants(
            String title,
            String question,
            List<JSONObject> participantSpecs,
            boolean anonymousMode,
            boolean blindFirstRound,
            boolean oneTapPair,
            String requestId,
            String originRoomId
    ) throws Exception {
        String cleanTitle = title == null ? "" : title.trim();
        if (cleanTitle.isEmpty() || cleanTitle.length() > 120) {
            throw new IllegalStateException("请输入 1 到 120 个字符的话题名称。");
        }
        String cleanQuestion = (question != null && !question.trim().isEmpty())
                ? question.trim() : cleanTitle;
        JSONArray participantsArr = new JSONArray();
        Set<String> seenKeys = new HashSet<>();
        if (participantSpecs != null) {
            for (JSONObject rawSpec : participantSpecs) {
                if (rawSpec == null) continue;
                String host = str(rawSpec, "hostId");
                if (host.isEmpty()) host = str(rawSpec, "host");
                if (host.isEmpty() || host.length() > 80) continue;
                String sessionId = str(rawSpec, "sessionId");
                String model = str(rawSpec, "model");
                boolean existing = "existing_session".equals(str(rawSpec, "kind")) || !sessionId.isEmpty();
                if (existing) {
                    if (sessionId.isEmpty() || sessionId.length() > 180) continue;
                    if (!seenKeys.add(host + ":" + sessionId)) continue;
                } else if (model.isEmpty() || model.length() > 160) {
                    continue;
                }
                participantsArr.put(new JSONObject(rawSpec.toString()));
            }
        }
        String cleanReqId = (requestId != null && !requestId.trim().isEmpty())
                ? requestId.trim()
                : UUID.randomUUID().toString();
        JSONObject origin = new JSONObject().put("clientKind", "mobile_room");
        String cleanOriginRoomId = originRoomId == null ? "" : originRoomId.trim();
        if (!cleanOriginRoomId.isEmpty() && cleanOriginRoomId.length() <= 2048) {
            origin.put("roomId", cleanOriginRoomId);
        }
        boolean hasParticipants = participantsArr.length() > 0;
        boolean effectiveBlindFirstRound = blindFirstRound || (!hasParticipants && oneTapPair);
        JSONObject obj = new JSONObject()
                .put("action", "create")
                .put("title", cleanTitle)
                .put("question", cleanQuestion)
                .put("anonymous", anonymousMode)
                .put("blindFirstRound", effectiveBlindFirstRound)
                .put("origin", origin)
                .put("requestId", cleanReqId);
        if (hasParticipants) {
            obj.put("participants", participantsArr);
            obj.put("autoRun", true);
        } else if (oneTapPair) {
            obj.put("preset", "pair");
            obj.put("autoRun", true);
        } else {
            obj.put("autoRun", false);
        }
        return obj;
    }

    /**
     * 将已有会话成员标识（如 "codex:sess-1"）转为 thought-topic.mjs addSeats() 接受的 existing_session 对象；
     * 若缺少 hostId 或 sessionId 则返回 null，绝不拼装无 hostId 的坏对象或纯字符串。
     */
    static JSONObject parseThoughtParticipantSpec(
            String rawMemberId,
            String label,
            String explicitPerspective
    ) throws Exception {
        String clean = rawMemberId == null ? "" : rawMemberId.trim();
        if (clean.isEmpty()) return null;
        int sep = clean.indexOf(':');
        if (sep <= 0 || sep >= clean.length() - 1) {
            return null;
        }
        String hostId = clean.substring(0, sep).trim();
        String sessionId = clean.substring(sep + 1).trim();
        if (hostId.isEmpty() || hostId.length() > 80 || sessionId.isEmpty() || sessionId.length() > 180) {
            return null;
        }
        return buildExistingSessionParticipant(hostId, sessionId, clean, label, explicitPerspective);
    }

    static JSONObject buildExistingSessionParticipant(
            String hostId,
            String sessionId,
            String participantId,
            String label,
            String explicitPerspective
    ) throws Exception {
        String cleanHost = hostId == null ? "" : hostId.trim();
        String cleanSess = sessionId == null ? "" : sessionId.trim();
        if (cleanHost.isEmpty() || cleanHost.length() > 80 || cleanSess.isEmpty() || cleanSess.length() > 180) {
            throw new IllegalStateException("参与者缺少有效的参与端或原会话标识。");
        }
        JSONObject p = new JSONObject()
                .put("kind", "existing_session")
                .put("hostId", cleanHost)
                .put("sessionId", cleanSess);
        String cleanPartId = participantId == null ? "" : participantId.trim();
        if (!cleanPartId.isEmpty()) {
            p.put("participantId", cleanPartId);
        }
        String cleanLabel = label == null ? "" : DualSpeedGroupTimelineView.cleanHumanParticipantName(label);
        if (!cleanLabel.isEmpty() && cleanLabel.length() <= 100) {
            p.put("label", cleanLabel);
        }
        String cleanPerspective = explicitPerspective == null ? "" : explicitPerspective.trim();
        if (!cleanPerspective.isEmpty()
                && !cleanPerspective.equals(cleanHost)
                && !cleanPerspective.equals(cleanLabel)) {
            p.put("perspective", cleanPerspective);
        }
        return p;
    }

    /**
     * 构造单个议题参与者结构：输出符合 thought-topic.mjs 的 existing_session 对象，
     * 绝不把模型名或成员显示名硬填为 perspective，仅当用户明确指定发言视角时才附带 perspective 字段。
     */
    static JSONObject buildThoughtParticipant(String participantId, String explicitPerspective) throws Exception {
        JSONObject seat = parseThoughtParticipantSpec(participantId, "", explicitPerspective);
        if (seat == null) {
            throw new IllegalStateException("参与者缺少有效的 hostId:sessionId 标识。");
        }
        return seat;
    }

    static JSONObject buildReadThoughtTopicRequest(String topicId) throws Exception {
        String cleanId = topicId == null ? "" : topicId.trim();
        if (cleanId.isEmpty()) {
            throw new IllegalStateException("缺少议题编号，无法查回议题进展。");
        }
        return new JSONObject()
                .put("action", "read")
                .put("topicId", cleanId)
                .put("origin", new JSONObject().put("clientKind", "mobile_room"));
    }

    static ThoughtTopicSnapshot parseThoughtTopicResponse(JSONObject data) {
        if (data == null || !data.optBoolean("ok", false)) {
            String err = data != null ? str(data, "error") : "";
            throw new IllegalStateException(!err.isEmpty() ? err : "未能查回议题详情，请稍后重试。");
        }
        JSONObject node = data.optJSONObject("thought");
        if (node == null) node = data.optJSONObject("topic");
        if (node == null) node = data.optJSONObject("group");
        if (node == null) node = data;
        String topicId = str(node, "topicId");
        if (topicId.isEmpty()) topicId = str(node, "id");
        if (topicId.isEmpty()) topicId = str(data, "topicId");
        String roomId = str(node, "roomId");
        if (roomId.isEmpty()) roomId = str(node, "workspaceDir");
        if (roomId.isEmpty()) roomId = str(node, "groupId");
        if (roomId.isEmpty()) roomId = topicId;
        String title = str(node, "title");
        if (title.isEmpty()) title = str(node, "question");
        String status = str(node, "status");
        String conclusion = "";
        boolean conclusionStale = node.optBoolean("conclusionStale", data.optBoolean("conclusionStale", false));
        Object rawConclusion = node.opt("conclusion");
        if (rawConclusion instanceof JSONObject) {
            JSONObject cObj = (JSONObject) rawConclusion;
            conclusion = str(cObj, "text");
            if (conclusion.isEmpty()) conclusion = str(cObj, "summary");
            if (conclusion.isEmpty()) conclusion = str(cObj, "content");
            if (cObj.optBoolean("stale", false)) {
                conclusionStale = true;
            }
        } else {
            conclusion = str(node, "conclusion");
        }
        JSONObject topConclusion = data.optJSONObject("conclusion");
        if (topConclusion != null) {
            if (conclusion.isEmpty()) {
                conclusion = str(topConclusion, "text");
                if (conclusion.isEmpty()) conclusion = str(topConclusion, "summary");
            }
            if (topConclusion.optBoolean("stale", false)) {
                conclusionStale = true;
            }
        }
        if (conclusion.isEmpty()) conclusion = str(node, "summary");
        if (conclusion.isEmpty()) conclusion = str(node, "outcome");
        boolean anonymous = node.optBoolean("anonymous", data.optBoolean("anonymous", false));
        boolean revealed = node.optBoolean("revealed", data.optBoolean("revealed", false));
        return new ThoughtTopicSnapshot(
                topicId, roomId, title, status, conclusion, anonymous, revealed, conclusionStale, node);
    }

    /** 查回议题结贴成果与未完查证（POST /api/exoskeleton/thought action="read"）。 */
    ThoughtTopicSnapshot fetchThoughtTopic(String topicId) throws Exception {
        JSONObject resp = callPath(THOUGHT_PATH, buildReadThoughtTopicRequest(topicId));
        return parseThoughtTopicResponse(resp);
    }

    static boolean isAnonymousUnsupportedResponse(JSONObject data) {
        if (data == null) return false;
        if (data.has("anonymousSupported") && !data.optBoolean("anonymousSupported", true)) {
            return true;
        }
        String errCode = str(data, "errorCode");
        String code = str(data, "code");
        String reason = str(data, "reason");
        String err = str(data, "error");
        return "anonymous_unsupported".equalsIgnoreCase(errCode)
                || "anonymous_unsupported".equalsIgnoreCase(code)
                || "anonymous_unsupported".equalsIgnoreCase(reason)
                || "anonymous_unsupported".equalsIgnoreCase(err);
    }

    /**
     * 仅当 /api/exoskeleton/thought 明确返回加密 404/405/501、未开启匿名模式、且无明确业务错误码时，
     * 才允许平滑回退旧核心 /api/exoskeleton/project-room action="create_group"。
     * 业务拒绝（400/403/409/422 或带 errorCode/code）、匿名模式、超时/outcomeUnknown 或 5xx 严禁降级或另建新群。
     */
    static boolean shouldFallbackThoughtToLegacyCreateGroup(
            ExoRemoteClient.EngineJsonResponse response,
            boolean anonymousMode
    ) {
        if (anonymousMode || response == null || !response.encrypted || response.outcomeUnknown) {
            return false;
        }
        if (isAnonymousUnsupportedResponse(response.data)) {
            return false;
        }
        if (response.data != null
                && (!str(response.data, "errorCode").isEmpty() || !str(response.data, "code").isEmpty())) {
            return false;
        }
        return response.status == 404 || response.status == 405 || response.status == 501;
    }

    static JSONObject buildCreateTopicGroupRequest(
            String title,
            List<String> memberIds,
            boolean anonymousMode,
            boolean blindFirstRound,
            String requestId
    ) throws Exception {
        String cleanTitle = title == null ? "" : title.trim();
        if (cleanTitle.isEmpty() || cleanTitle.length() > 120) {
            throw new IllegalStateException("请输入 1 到 120 个字符的话题名称。");
        }
        List<String> cleanMembers = new ArrayList<>();
        Set<String> seen = new HashSet<>();
        if (memberIds != null) {
            for (String m : memberIds) {
                String clean = m == null ? "" : m.trim();
                if (!clean.isEmpty() && seen.add(clean)) {
                    cleanMembers.add(clean);
                }
            }
        }
        String cleanReqId = (requestId != null && !requestId.trim().isEmpty())
                ? requestId.trim()
                : UUID.randomUUID().toString();
        JSONObject obj = new JSONObject()
                .put("action", "create_group")
                .put("title", cleanTitle)
                .put("memberIds", new JSONArray(cleanMembers))
                .put("requestId", cleanReqId);
        if (anonymousMode) {
            obj.put("anonymous", true);
        }
        if (blindFirstRound) {
            obj.put("blindFirstRound", true);
        }
        return obj;
    }

    static Project parseCreatedTopicGroup(
            JSONObject response,
            String fallbackTitle,
            boolean anonymousMode,
            boolean blindFirstRound
    ) throws Exception {
        if (anonymousMode && isAnonymousUnsupportedResponse(response)) {
            throw new AnonymousUnsupportedException(
                    "当前电脑版本暂不支持匿名讨论，已停止创建，绝不会改发进实名真群。");
        }
        if (response == null || !response.optBoolean("ok", false)) {
            if (isAnonymousUnsupportedResponse(response)) {
                throw new AnonymousUnsupportedException(
                        "当前电脑版本暂不支持匿名讨论，已停止创建，绝不会改发进实名真群。");
            }
            String err = response != null ? str(response, "error") : "";
            throw new IllegalStateException(!err.isEmpty() ? err : "未能新建自由话题帖，请稍后重试。");
        }
        JSONObject source = response.optJSONObject("thought");
        if (source == null) source = response.optJSONObject("topic");
        if (source == null) source = response.optJSONObject("group");
        if (source == null) source = response.optJSONObject("project");
        if (source == null) source = response;
        if (anonymousMode && isAnonymousUnsupportedResponse(source)) {
            throw new AnonymousUnsupportedException(
                    "当前电脑版本暂不支持匿名讨论，已停止创建，绝不会改发进实名真群。");
        }
        String dir = str(source, "workspaceDir");
        if (dir.isEmpty()) dir = str(source, "roomId");
        if (dir.isEmpty()) dir = str(source, "groupId");
        if (dir.isEmpty()) dir = str(source, "topicId");
        if (dir.isEmpty()) dir = str(source, "id");
        if (dir.isEmpty()) dir = str(response, "workspaceDir");
        if (dir.isEmpty()) dir = str(response, "roomId");
        if (dir.isEmpty()) dir = str(response, "groupId");
        if (dir.isEmpty()) dir = str(response, "topicId");
        if (dir.isEmpty()) {
            throw new IllegalStateException("电脑端未返回新建话题帖的标识。");
        }
        JSONObject normalized = new JSONObject(source.toString());
        normalized.put("workspaceDir", dir);
        if (str(normalized, "title").isEmpty() && fallbackTitle != null && !fallbackTitle.trim().isEmpty()) {
            normalized.put("title", fallbackTitle.trim());
        }
        normalized.put("isCustomGroup", true);
        if (!normalized.has("anonymous") && anonymousMode) {
            normalized.put("anonymous", true);
        }
        if (!normalized.has("blindFirstRound") && blindFirstRound) {
            normalized.put("blindFirstRound", true);
        }
        return new Project(normalized);
    }

    /**
     * 免项目目录新建自由话题帖：
     * 1. 首选唯一议题路由 POST /api/exoskeleton/thought (action="create")；
     * 2. 若返回 anonymousSupported==false 或 errorCode=="anonymous_unsupported"，明确拒发（绝不降级发真群）；
     * 3. 超时/outcomeUnknown 或 5xx 绝不另建新群；
     * 4. 仅当 /api/exoskeleton/thought 明确返回 404/405/501 且 anonymousMode==false 时，
     *    才平滑回退 /api/exoskeleton/project-room action="create_group" 兼容老核心。
     */
    Project createTopicGroup(
            String title,
            List<String> memberIds,
            boolean anonymousMode,
            boolean blindFirstRound,
            String requestId
    ) throws Exception {
        return createTopicGroup(title, memberIds, anonymousMode, blindFirstRound, requestId, "");
    }

    Project createTopicGroup(
            String title,
            List<String> memberIds,
            boolean anonymousMode,
            boolean blindFirstRound,
            String requestId,
            String originRoomId
    ) throws Exception {
        String cleanReqId = (requestId != null && !requestId.trim().isEmpty())
                ? requestId.trim() : UUID.randomUUID().toString();
        JSONObject thoughtReq = buildCreateThoughtTopicRequest(
                title, title, memberIds, anonymousMode, blindFirstRound, false, cleanReqId, originRoomId);
        ExoHostProfileStore.HostProfile freshHost = requireFreshPairedHost();
        if (!PairedUpdate.hasEncryptedUpdateChannel(freshHost)) {
            throw new IllegalStateException("请先在“我的电脑”检查已配对的加密连接。");
        }
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                app, freshHost, "POST", THOUGHT_PATH, thoughtReq, 26000, false);
        requireFreshPairedHost();
        if (r == null) {
            throw new OutcomeUnknownException("自由话题创建请求未收到电脑确认，未自动重试或另建新群，请刷新列表核对。");
        }
        if ("stealth_active".equals(r.error)) {
            throw new IllegalStateException("隐身期间不会连接电脑。");
        }
        if (r.outcomeUnknown) {
            throw new OutcomeUnknownException("自由话题创建请求已发出但回包未能确认，未自动重发或另建新群，请刷新列表核对。");
        }
        if (r.data != null) {
            String respComputerId = !str(r.data, "computerId").isEmpty()
                    ? str(r.data, "computerId") : str(r.data, "hostId");
            String respKeyId = str(r.data, "keyId");
            if ((!respComputerId.isEmpty() && !RemoteCodexChat.supported(respComputerId)
                    && !freshHost.hostId.equals(respComputerId))
                    || (!respKeyId.isEmpty() && !freshHost.keyId.equalsIgnoreCase(respKeyId))) {
                throw new IllegalStateException("回包电脑身份与当前配对不一致，已拦截。");
            }
            if (isAnonymousUnsupportedResponse(r.data)) {
                throw new AnonymousUnsupportedException(
                        "当前电脑版本暂不支持匿名讨论，已停止创建，绝不会改发进实名真群。");
            }
        }
        if (r.ok && r.encrypted && r.data != null && r.data.optBoolean("ok", false)) {
            return parseCreatedTopicGroup(r.data, title, anonymousMode, blindFirstRound);
        }
        if (shouldFallbackThoughtToLegacyCreateGroup(r, anonymousMode)) {
            JSONObject legacyReq = buildCreateTopicGroupRequest(
                    title, memberIds, false, blindFirstRound, cleanReqId);
            JSONObject legacyResp = callPath(PROJECT_ROOM_PATH, legacyReq);
            return parseCreatedTopicGroup(legacyResp, title, false, blindFirstRound);
        }
        if (anonymousMode && (r.status == 404 || r.status == 405 || r.status == 501)) {
            throw new AnonymousUnsupportedException(
                    "当前电脑版本暂不支持匿名议题，已停止创建，绝不会改发进实名真群。");
        }
        if (r.status == 401 || r.status == 403) {
            throw new IllegalStateException("请核对这台电脑的远程配对和项目授权。");
        }
        if (r.status >= 500) {
            throw new OutcomeUnknownException("电脑处理话题创建时出现异常，未另建新群，请先刷新列表确认。");
        }
        String serverErr = r.data != null ? str(r.data, "error") : "";
        throw new IllegalStateException(!serverErr.isEmpty()
                ? serverErr : "未能新建自由话题帖，请检查电脑连接后重试。");
    }

    SendResult send(Draft draft) throws Exception {
        JSONObject response = call(draft.body());
        return SendResult.parseSendResponse(draft, response);
    }
}
