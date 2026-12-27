package io.github.shellmind;

import android.content.Context;
import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/** Paired project room. All requests carry the selected project except discovery. */
final class ProjectRoomClient {
    static final String PATH = "/api/exoskeleton/mobile/room";
    private final Context app;
    private final ExoHostProfileStore.HostProfile host;

    ProjectRoomClient(Context app, ExoHostProfileStore.HostProfile host) {
        this.app = app.getApplicationContext();
        this.host = host;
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
        final String threadId, visibility, refVersionId;
        final boolean broadcast, self;
        final String origin,recordType,recordVersion,verificationId,previewVersionId;
        final List<Recipient> targets = new ArrayList<>();
        final String fingerprint;
        final JSONObject rawJson;
        Message(JSONObject row) {
            rawJson = row != null ? row : new JSONObject();
            id = str(row, "id");
            at = str(row, "at");
            from = str(row, "from");
            fromId = str(row, "fromId");
            kind = str(row, "kind");
            title = str(row, "title");
            text = row.opt("text") instanceof String ? row.optString("text") : "";
            replyTo = str(row, "replyTo");
            ticketId = str(row, "ticketId");
            threadId = str(row, "threadId");
            visibility = str(row, "visibility");
            JSONObject record=row.optJSONObject("record");
            origin=str(record,"origin");
            recordType=str(record,"type");
            recordVersion=str(record,"version");
            verificationId=str(record,"verificationId");
            previewVersionId=str(record,"previewVersionId");
            String explicitVer = str(row, "refVersionId");
            refVersionId = !explicitVer.isEmpty() ? explicitVer : recordVersion;
            self = Boolean.TRUE.equals(row.opt("self")) || "owner".equals(fromId);
            JSONArray list = row.optJSONArray("targets");
            for (int i = 0; list != null && i < list.length(); i++) {
                JSONObject r = list.optJSONObject(i);
                if (r != null) targets.add(new Recipient(r));
            }
            broadcast=Boolean.TRUE.equals(row.opt("broadcast")) && !targets.isEmpty();
            fingerprint = row.toString();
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
                    Collections.emptyList()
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
            for (Message msg : page.messages) {
                Message old = messages.get(msg.id);
                if (older && old != null) continue;
                if (old == null || !old.fingerprint.equals(msg.fingerprint)) changed = true;
                batch.put(msg.id, msg);
            }
            if (older) {
                batch.putAll(messages);
                messages.clear();
            }
            messages.putAll(batch);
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

    static final class Draft {
        final String dir, text, replyTo, refVersionId, requestId;
        final List<String> targets;
        final boolean broadcast, reusingRequest;
        Draft(Project p, String text, String replyTo, List<String> ids, Feed feed) {
            this(p, text, replyTo, "", ids, feed);
        }
        Draft(Project p, String text, String replyTo, String refVersionId, List<String> ids, Feed feed) {
            this(p, text, replyTo, refVersionId, ids, feed, null);
        }
        Draft(Project p, String text, String replyTo, String refVersionId, List<String> ids, Feed feed, JSONObject pending) {
            this.dir = p.dir;
            this.text = text.trim();
            this.replyTo = replyTo == null ? "" : replyTo.trim();
            this.refVersionId = refVersionId == null ? "" : refVersionId.trim();
            this.broadcast = ids.isEmpty();
            List<String> targetList = broadcast ? new ArrayList<>(feed.people.keySet()) : new ArrayList<>(ids);
            // Only reuse the id with the original body, reference and exact audience.
            JSONArray previous = pending == null ? null : pending.optJSONArray("targets");
            boolean same = previous != null && previous.length() == targetList.size()
                    && dir.equals(pending.optString("workspaceDir")) && this.text.equals(pending.optString("text"))
                    && this.replyTo.equals(pending.optString("replyTo"))
                    && this.refVersionId.equals(pending.optString("refVersionId"))
                    && broadcast == pending.optBoolean("broadcast") && !str(pending, "requestId").isEmpty();
            if (same) {
                List<String> order = new ArrayList<>();
                for (int i = 0; i < previous.length(); i++) order.add(previous.optString(i));
                same = new HashSet<>(order).equals(new HashSet<>(targetList));
                if (same) targetList = order;
            }
            this.targets = Collections.unmodifiableList(targetList);
            this.reusingRequest = same;
            this.requestId = same ? str(pending, "requestId") : UUID.randomUUID().toString();
            if (this.text.isEmpty() || this.text.length() > 6000) throw new IllegalStateException("请输入 1 到 6000 个字符。");
            if (!this.replyTo.isEmpty() && !feed.messages.containsKey(this.replyTo)) throw new IllegalStateException("引用的消息已变化。");
            checkRecipients(feed);
        }
        void checkRecipients(Feed feed) {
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
            return obj;
        }
    }

    static final class RosterChanged extends IllegalStateException {
        RosterChanged(String message){super(message);}
    }
    private void requireComputer() {
        if(host==null || !host.samePair(ExoHostProfileStore.getActiveHost(app)))
            throw new IllegalStateException("配对电脑已切换，请重新打开群聊。");
    }
    RoomConversationLink conversation(Project p, String id, String msg) throws Exception {
        JSONObject data = call(RoomConversationLink.request(p.dir, id, msg));
        return RoomConversationLink.read(data, p.dir, id, msg);
    }

    private JSONObject call(JSONObject body) {
        if (host == null || !PairedUpdate.hasEncryptedUpdateChannel(host)) {
            throw new IllegalStateException("请先在“我的电脑”检查已配对的加密连接。");
        }
        requireComputer();
        String act = body != null ? body.optString("action", "") : "";
        boolean readOnly = "projects".equals(act) || "history".equals(act) || "conversation".equals(act);
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                app, host, "POST", PATH, body, 26000, readOnly);
        requireComputer();
        if(r==null)throw new IllegalStateException("未收到电脑的群聊回包。");
        if (!r.ok || !r.encrypted || r.data == null || !r.data.optBoolean("ok", false)) {
            if ("stealth_active".equals(r.error)) throw new IllegalStateException("隐身期间不会连接电脑。");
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
    void send(Draft draft) throws Exception {
        JSONObject response = call(draft.body());
        if (!draft.dir.equals(response.optString("workspaceDir", draft.dir))) {
            throw new IllegalStateException("发送结果与所选项目不一致，请核对。");
        }
    }
}
