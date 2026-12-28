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

    static final class Project {
        final String dir, baseTitle, lastPreview;
        final boolean active, isCustomGroup;
        final int memberCount, activeCount, unreadCount;
        final long lastAtMs;
        String title;
        Project(JSONObject data) {
            dir = str(data, "workspaceDir");
            String name = str(data, "title");
            String path = dir.replace('\\', '/');
            baseTitle = name.isEmpty() ? path.substring(path.lastIndexOf('/') + 1) : name;
            title = baseTitle;
            active = data.optBoolean("active", false);
            isCustomGroup = data.optBoolean("isCustomGroup", false)
                    || "custom".equalsIgnoreCase(str(data, "kind"))
                    || dir.startsWith("group-");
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
        final String id, label;
        final boolean canSend, active, busy, muted;
        final String projectName, invitationId, liveState, activityText;
        final int typicalReplySec;
        Person(JSONObject data) {
            id = str(data, "id");
            String name = str(data, "name");
            String hint = str(data, "sessionHint");
            label = (name.isEmpty() ? str(data, "hostId") : name)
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
        final String requestId, updatedAt;
        final String threadId, visibility, refVersionId;
        final boolean broadcast, self;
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
            requestId = str(rawJson, "requestId");
            at = str(rawJson, "at");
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
        private String buildFingerprint() {
            StringBuilder sb = new StringBuilder();
            sb.append(id).append('|').append(requestId).append('|').append(updatedAt)
                    .append('|').append(refVersionId).append('|').append(text);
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
            if (cleanReq.isEmpty() || cleanReq.equals(this.requestId)) return this;
            try {
                JSONObject copy = new JSONObject(rawJson.toString());
                copy.put("requestId", cleanReq);
                return new Message(copy, this.text, this.targets, this.attachments);
            } catch (Throwable ignored) {
                return this;
            }
        }
        /**
         * 切网续拉/按原消息 ID 重拉时的幂等合并：
         * 1. 同消息 ID 的后续修正（新正文、新回复状态、修订版本号）原地更新，绝不重复落地两条消息；
         * 2. 同一张图片/附件按 sha256/mediaToken 去重并保留双边完整元数据（不丢附件、不重复渲染）；
         * 3. 历史旧页重放（incomingIsOlderPage=true）不会把已收到的新修正倒退覆盖。
         */
        Message mergeWithIncoming(Message incoming, boolean incomingIsOlderPage) {
            if (incoming == null) return this;
            if (incomingIsOlderPage) {
                List<RemoteCodexChat.Attachment> mergedAtt =
                        RemoteCodexChat.mergeAttachmentLists(this.attachments, incoming.attachments);
                if (mergedAtt.equals(this.attachments)) return this;
                return new Message(this.rawJson, this.text, this.targets, mergedAtt);
            }
            String mergedText = !incoming.text.isEmpty() ? incoming.text : this.text;
            List<Recipient> mergedTargets = !incoming.targets.isEmpty() ? incoming.targets : this.targets;
            List<RemoteCodexChat.Attachment> mergedAtt =
                    RemoteCodexChat.mergeAttachmentLists(incoming.attachments, this.attachments);
            return new Message(incoming.rawJson, mergedText, mergedTargets, mergedAtt);
        }
        HarnessV2Contracts.DualSpeedMessage toDualSpeedMessage(
                String roomId, HarnessV2Contracts.SpaceKind kind, Feed feed) {
            String actor = self ? "我" : (feed != null ? feed.person(fromId, from) : (from.isEmpty() ? "群成员" : from));
            HarnessV2Contracts.MessageVisibility vis = HarnessV2Contracts.MessageVisibility.fromWire(visibility);
            HarnessV2Contracts.LiveState state = HarnessV2Contracts.LiveState.REPLIED;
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
                    attachments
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
        final LinkedHashMap<String,Person> people = new LinkedHashMap<>();
        final LinkedHashMap<String,Person> candidates = new LinkedHashMap<>();
        final LinkedHashMap<String,Person> pending = new LinkedHashMap<>();
        final List<Message> messages = new ArrayList<>();
        Page(Project selected, JSONObject data) {
            if (!data.optBoolean("ok", false) || !selected.dir.equals(str(data, "workspaceDir"))
                    || data.optJSONArray("messages") == null) {
                throw new IllegalStateException("项目回执有变化，已停止加载，请重新选择。");
            }
            cursor = str(data, "nextCursor");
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
                if (!message.id.isEmpty()) messages.add(message);
            }
        }
    }

    static final class Feed {
        final LinkedHashMap<String,Message> messages = new LinkedHashMap<>();
        final LinkedHashMap<String,Person> people = new LinkedHashMap<>();
        final LinkedHashMap<String,Person> candidates = new LinkedHashMap<>();
        final LinkedHashMap<String,Person> pending = new LinkedHashMap<>();
        String cursor = "";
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
            boolean changed = false;
            if (older || messages.isEmpty()) cursor = page.cursor;
            if (!older) {
                loaded=true;
                pending.clear();
                pending.putAll(page.pending);
                people.clear();
                people.putAll(page.people);
                candidates.clear();
                candidates.putAll(page.candidates);
            }
            LinkedHashMap<String,Message> batch = new LinkedHashMap<>();
            for (Message incoming : page.messages) {
                Message old = messages.get(incoming.id);
                if (old == null && !incoming.requestId.isEmpty()) {
                    old = findByRequestIdLocked(incoming.requestId);
                }
                if (older && old != null) {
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
            }
            if (older) {
                batch.putAll(messages);
                messages.clear();
            }
            messages.putAll(batch);
            return changed;
        }
        private Message findByRequestIdLocked(String reqId) {
            if (reqId == null || reqId.isEmpty()) return null;
            for (Message m : messages.values()) {
                if (reqId.equals(m.requestId)) return m;
            }
            return null;
        }
        Message findByRequestId(String reqId) {
            return findByRequestIdLocked(reqId);
        }
        boolean mergeSingleMessage(Message incoming) {
            if (incoming == null || incoming.id.isEmpty()) return false;
            Message old = messages.get(incoming.id);
            if (old == null && !incoming.requestId.isEmpty()) {
                old = findByRequestIdLocked(incoming.requestId);
            }
            Message merged = old != null ? old.mergeWithIncoming(incoming, false) : incoming;
            if (old != null && !old.id.equals(merged.id)) {
                messages.remove(old.id);
            }
            boolean changed = old == null || !old.fingerprint.equals(merged.fingerprint);
            messages.put(merged.id, merged);
            return changed;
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
            if (!draft.dir.equals(respDir)) {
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
            this.dir = p.dir;
            this.text = text == null ? "" : text.trim();
            this.replyTo = replyTo == null ? "" : replyTo.trim();
            this.refVersionId = refVersionId == null ? "" : refVersionId.trim();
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
                    && dir.equals(pending.optString("workspaceDir")) && this.text.equals(pending.optString("text"))
                    && this.replyTo.equals(pending.optString("replyTo"))
                    && this.refVersionId.equals(pending.optString("refVersionId"))
                    && this.broadcast == pending.optBoolean("broadcast")
                    && this.silentNoWake == pending.optBoolean("silentNoWake", false)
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
        ExoHostProfileStore.HostProfile freshHost = requireFreshPairedHost();
        if (!PairedUpdate.hasEncryptedUpdateChannel(freshHost)) {
            throw new IllegalStateException("请先在“我的电脑”检查已配对的加密连接。");
        }
        String act = body != null ? body.optString("action", "") : "";
        boolean readOnly = "projects".equals(act) || "history".equals(act) || "conversation".equals(act);
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                app, freshHost, "POST", PATH, body, 26000, readOnly);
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
            if (!respDir.isEmpty() && !project.dir.equals(respDir)) {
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
        if (!project.dir.equals(r.optString("workspaceDir", project.dir))) throw new IllegalStateException("邀请回执中的项目有变化。");
        return str(r, "message");
    }
    SendResult send(Draft draft) throws Exception {
        JSONObject response = call(draft.body());
        return SendResult.parseSendResponse(draft, response);
    }
}
