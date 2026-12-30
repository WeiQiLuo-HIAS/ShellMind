package io.github.shellmind;

import android.content.SharedPreferences;
import org.json.JSONArray;
import org.json.JSONObject;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.List;
import static io.github.shellmind.RemoteCodexChat.*;

/** Local lookup routes only. Never persist the question, reply, file names or pairing credentials here. */
final class RemoteTurnStore {
    private static final Object LOCK=new Object();
    private static final int COMPLETED_LIMIT=60;
    interface Values {
        String get(String key);
        boolean put(String key,String value);
    }
    private final Values values;
    private final ExoHostProfileStore.HostProfile computer;
    private final String pair;
    RemoteTurnStore(SharedPreferences prefs,ExoHostProfileStore.HostProfile host) {
        this(new Values() {
            public String get(String key){return prefs.getString(key,"");}
            public boolean put(String key,String value){return prefs.edit().putString(key,value).commit();}
        },host);
    }
    RemoteTurnStore(Values values,ExoHostProfileStore.HostProfile host) {
        this.values=values;
        computer=host;
        pair=pairKey(host);
    }
    private static String hex(byte[] input) {
        StringBuilder out=new StringBuilder();
        for(byte b:input)out.append(Character.forDigit((b>>4)&15,16)).append(Character.forDigit(b&15,16));
        return out.toString();
    }
    static String hash(String value) {
        try {return hex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(Exception ignored){throw new IllegalStateException("无法核对本次收件记录。");}
    }
    static String pairKey(ExoHostProfileStore.HostProfile host) {
        return hash(new JSONArray().put(host.hostId).put(host.keyId).put(host.token).put(host.e2eeKey).toString());
    }
    private void persist(String key,String value) {
        if(!values.put(key,value))throw new IllegalStateException("无法保存查收编号，请检查手机可用空间。");
    }
    String existingScope() {
        synchronized(LOCK) {
            String value=values.get("scope."+pair);
            if(!value.matches("[0-9a-f]{64}"))throw new IllegalStateException("原配对的查收标记不可用。");
            return value;
        }
    }
    String scope() {
        synchronized(LOCK) {
            String key="scope."+pair, value=values.get(key);
            if(value.isEmpty()) {
                byte[] random=new byte[32];
                new SecureRandom().nextBytes(random);
                value=hex(random);
                persist(key,value);
            }
            if(!value.matches("[0-9a-f]{64}"))throw new IllegalStateException("配对查收标记异常，已停止发信。");
            return value;
        }
    }
    private String key(Target t) {return "turns."+hash(pair+"\n"+t.key());}

    static final class Entry {
        final Receipt route;
        final long at;
        final String messageHash,replyHash;
        final int attachments;
        Entry(Receipt route,long at,String messageHash,int attachments,String replyHash) {
            this.route=route;
            this.at=at;
            this.messageHash=messageHash;
            this.attachments=attachments;
            this.replyHash=replyHash;
        }
        JSONObject json() throws Exception {
            JSONObject out = new JSONObject().put("request",route.requestId).put("delivery",route.deliveryId)
                    .put("state",route.state).put("terminal",route.terminal).put("complete",route.completed)
                    .put("signed",route.readConfirmed).put("wake",route.wake)
                    .put("at",at).put("hash",messageHash).put("count",attachments).put("answer",replyHash);
            if (route.replyUnavailable) {
                out.put("replyUnavailable", true);
            }
            if (route.terminal && !route.completed && !route.statusText.isEmpty()) {
                out.put("statusText", route.statusText);
            }
            return out;
        }
        static Entry parse(JSONObject data) throws Exception {
            boolean replyUnavailable = false;
            if (data.has("replyUnavailable")) {
                Object rawUnavailable = data.get("replyUnavailable");
                if (!(rawUnavailable instanceof Boolean)) {
                    throw new IllegalStateException("本机查收记录字段类型异常。");
                }
                replyUnavailable = (Boolean) rawUnavailable;
            }
            String statusText = "";
            if (data.has("statusText")) {
                Object rawStatusText = data.get("statusText");
                if (!(rawStatusText instanceof String)) {
                    throw new IllegalStateException("本机查收记录状态文案类型异常。");
                }
                String s = (String) rawStatusText;
                if (s.length() > 80) {
                    throw new IllegalStateException("本机查收记录状态文案过长。");
                }
                for (int i = 0; i < s.length(); i++) {
                    if (Character.isISOControl(s.charAt(i))) {
                        throw new IllegalStateException("本机查收记录状态文案含控制字符。");
                    }
                }
                statusText = s;
            }
            Receipt route=new Receipt(data.getString("request"),data.getString("delivery"),data.getString("state"),"",
                    data.getBoolean("complete"),data.getBoolean("terminal"),data.optBoolean("signed"),data.optString("wake"),
                    replyUnavailable, statusText);
            return new Entry(route,data.getLong("at"),data.getString("hash"),data.getInt("count"),data.optString("answer"));
        }
        boolean matches(String text){return !messageHash.isEmpty() && messageHash.equals(hash(text.trim()));}
    }
    static Receipt exact(List<Entry> rows,Message msg) {
        if(!"user".equals(msg.role) || msg.requestId.isEmpty() && msg.deliveryId.isEmpty())return null;
        Receipt found=null;
        for(Entry e:rows) {
            Receipt r=e.route;
            if(!msg.requestId.isEmpty() && !msg.requestId.equals(r.requestId)
                    || !msg.deliveryId.isEmpty() && !msg.deliveryId.equals(r.deliveryId))continue;
            if(found!=null)return null;
            found=r;
        }
        return found;
    }
    List<Entry> list(Target target) {
        synchronized(LOCK) {
            List<Entry> result=new ArrayList<>();
            String raw=values.get(key(target));
            if(raw.isEmpty()) {
                if("codex".equals(target.hostId)) {
                    String[] ids=values.get(target.index(computer)).split("\n",-1);
                    if(ids.length==2 && !ids[0].isEmpty())
                        result.add(new Entry(Receipt.pending(ids[0],ids[1]),0L,"",0,""));
                }
                return result;
            }
            try {
                JSONArray rows=new JSONArray(raw);
                for(int i=0;i<rows.length();i++)result.add(Entry.parse(rows.getJSONObject(i)));
                return result;
            } catch(Exception ignored){throw new IllegalStateException("本机查收记录暂时无法读取，未覆盖原内容。");}
        }
    }
    private void save(Target t,List<Entry> entries) {
        JSONArray rows=new JSONArray();
        int closed=0;
        try {
            for(Entry e:entries) {
                if(e.route.terminal && ++closed>COMPLETED_LIMIT)continue;
                rows.put(e.json());
            }
        } catch(Exception ignored){throw new IllegalStateException("无法记录本次投递号。");}
        persist(key(t),rows.toString());
    }
    Receipt reserve(Target t,String requestId,String text,int attachments) {
        synchronized(LOCK) {
            List<Entry> rows=list(t);
            for(Entry saved:rows)if(saved.route.requestId.equals(requestId)) {
                if(!saved.matches(text) || saved.attachments!=attachments)
                    throw new IllegalStateException("原请求的正文或资料已变化，未发送。");
                return saved.route;
            }
            Receipt route=Receipt.pending(requestId,"");
            rows.add(0,new Entry(route,System.currentTimeMillis(),hash(text.trim()),attachments,""));
            save(t,rows);
            return route;
        }
    }
    private static int phase(Receipt r) {
        if(r.completed)return 7;
        if(r.terminal)return 6;
        switch(r.state) {
            case "in_progress":return 5;
            case "acknowledged":return 4;
            case "delivered":return 3;
            case "accepted":return 2;
            case "queued":return 1;
            default:return 0;
        }
    }
    Receipt update(Target t,Receipt result) {
        synchronized(LOCK) {
            List<Entry> rows=list(t);
            for(int i=0;i<rows.size();i++) {
                Entry row=rows.get(i);
                Receipt old=row.route;
                if(!old.requestId.equals(result.requestId))continue;
                if(!old.deliveryId.isEmpty() && !old.deliveryId.equals(result.deliveryId))
                    throw new IllegalStateException("投递编号已变化，已保留原回执。");
                // "done" / empty-reply terminal may gain an explicit answer later. A failed or rejected
                // turn may not be revived by a delayed or contradictory response.
                if(old.terminal && ("failed".equals(old.state) || "rejected".equals(old.state))) {
                    if (old.statusText.isEmpty() && !result.statusText.isEmpty()
                            && old.state.equals(result.state) && result.terminal && !result.completed) {
                        Receipt enriched = new Receipt(old.requestId,
                                !old.deliveryId.isEmpty() ? old.deliveryId : result.deliveryId,
                                old.state, "", false, true, old.readConfirmed, old.wake, false, result.statusText);
                        rows.set(i, new Entry(enriched, row.at, row.messageHash, row.attachments, row.replyHash));
                        save(t, rows);
                        return enriched;
                    }
                    return old;
                }
                boolean hasRealReply = result.completed && !result.replyUnavailable
                        && result.reply != null && !result.reply.trim().isEmpty();
                String answer = hasRealReply ? hash(result.reply) : "";
                if(!row.replyHash.isEmpty()) {
                    if(result.completed && answer.isEmpty()) return old;
                    if(!row.replyHash.equals(answer))
                        throw new IllegalStateException("这条请求已收到正式答复，请查原会话核对。");
                }
                boolean upgradingWithRealReply = hasRealReply && row.replyHash.isEmpty();
                if(!upgradingWithRealReply && (phase(result)<phase(old) || (old.terminal && !result.completed && !old.state.equals(result.state))))return old;
                if(!upgradingWithRealReply && ((old.readConfirmed && !result.readConfirmed && !result.terminal) ||
                        (!old.deliveryId.isEmpty() && result.waitingForId())))return old;
                if(!upgradingWithRealReply && old.state.equals(result.state) && old.deliveryId.equals(result.deliveryId)
                        && old.readConfirmed==result.readConfirmed && old.completed==result.completed
                        && old.wake.equals(result.wake) && old.terminal==result.terminal
                        && old.replyUnavailable==result.replyUnavailable
                        && old.statusText.equals(result.statusText))return result;
                String storedHash = !row.replyHash.isEmpty() ? row.replyHash : answer;
                rows.set(i,new Entry(result,row.at,row.messageHash,row.attachments,storedHash));
                save(t,rows);
                return result;
            }
            throw new IllegalStateException("本机没有这次请求的原始记录。");
        }
    }
}
