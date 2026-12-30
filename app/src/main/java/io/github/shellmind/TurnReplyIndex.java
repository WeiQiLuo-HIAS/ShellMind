package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import java.util.ArrayList;
import java.util.List;
import static io.github.shellmind.RemoteCodexChat.*;

/** A bounded list of references into RemoteTurnStore. No answer text, drafts or keys. */
final class TurnReplyIndex {
    static final long LIFE=48L*60*60*1000;
    static final int LIMIT=48;
    private static final long[] WAIT={30,60,120,300,900,1800,3600};
    private static final int DONE_START=3; // 5 minutes, then 15, 30 and 60.
    private static final Object LOCK=new Object();
    private final RemoteTurnStore.Values values;
    private final String pair;
    final String key;

    TurnReplyIndex(RemoteTurnStore.Values values,String pair) {
        if(!pair.matches("[0-9a-f]{64}"))throw new IllegalArgumentException("电脑配对无效。");
        this.values=values;
        this.pair=pair;
        key="answers."+pair;
    }
    boolean enabled(){return !"off".equals(values.get(key+".mode"));}
    boolean enable(boolean flag){synchronized(LOCK){return values.put(key+".mode",flag?"on":"off");}}
    static String token(String pair,Target t,String id) {
        return RemoteTurnStore.hash(new JSONArray().put(pair).put(t.hostId).put(t.workspace).put(t.session).put(id).toString());
    }
    private static boolean safe(String s,int max) {
        return s!=null && !s.isEmpty() && s.length()<=max && s.trim().equals(s) && !s.matches("(?s).*\\p{Cntrl}.*");
    }
    static final class Ref {
        final Target target;
        final String id,request,binding;
        final long at;
        int tries;
        long next;
        boolean closed,answer,seen,done;
        Ref(Target target,String request,String id,String binding,long now) {
            this.target=target;
            this.request=request;
            this.id=id;
            this.binding=binding;
            at=now;
            next=now+WAIT[0]*1000;
        }
        boolean expired(long now){return now<at || now-at>=LIFE;}
        JSONObject json() throws Exception {
            return new JSONObject().put("app",target.hostId).put("sid",target.session).put("dir",target.workspace)
                    .put("id",id).put("request",request).put("binding",binding).put("at",at).put("tries",tries)
                    .put("next",next).put("closed",closed).put("answer",answer).put("seen",seen).put("done",done);
        }
        RemoteTurnStore.Entry original(List<RemoteTurnStore.Entry> entries) {
            RemoteTurnStore.Entry found=null;
            for(RemoteTurnStore.Entry e:entries) {
                if(!request.equals(e.route.requestId))continue;
                boolean allowEmptyDigest = ("completed_no_reply".equals(e.route.state) && !e.route.replyUnavailable)
                        || ("replied".equals(e.route.state) && e.route.replyUnavailable);
                boolean digestInvalid = e.route.completed
                        ? (allowEmptyDigest
                            ? !e.replyHash.isEmpty()
                            : (e.route.replyUnavailable || !e.replyHash.matches("[0-9a-f]{64}")))
                        : (!e.replyHash.isEmpty() || e.route.replyUnavailable);
                if(found!=null || e.at<=0 || !e.messageHash.matches("[0-9a-f]{64}") || digestInvalid ||
                        (e.route.deliveryId.isEmpty() ? e.route.terminal : !safe(e.route.deliveryId,512)))
                    throw new IllegalStateException("本机原请求记录不完整或重复，请回原会话核对。");
                found=e;
            }
            if(found==null)throw new IllegalStateException("未找到对应的本机原请求，请回原会话核对。");
            return found;
        }
        void verify(Target t,String scope,String pair) {
            if(!id.equals(token(pair,t,request)) || !binding.equals(RemoteTurnStore.hash(scope)) ||
                    ("codex".equals(t.hostId) ? !scope.isEmpty() : !scope.matches("[0-9a-f]{64}")))
                throw new IllegalStateException("已切换配对或原会话，查收已停止。");
        }
    }
    private List<Ref> restore() {
        List<Ref> rows=new ArrayList<>();
        String raw=values.get(key);
        if(raw.isEmpty())return rows;
        try {
            JSONArray a=new JSONArray(raw);
            if(a.length()>LIMIT)throw new IllegalStateException();
            java.util.Set<String> ids=new java.util.HashSet<>();
            for(int i=0;i<a.length();i++) {
                JSONObject o=a.getJSONObject(i);
                Target t=new Target(o.getString("app"),o.getString("sid"),o.getString("dir"),"");
                Ref r=new Ref(t,o.getString("request"),o.getString("id"),o.getString("binding"),o.getLong("at"));
                r.next=o.getLong("next");
                r.tries=o.getInt("tries");
                r.closed=o.getBoolean("closed");
                r.answer=o.getBoolean("answer");
                r.seen=o.getBoolean("seen");
                if(o.has("done")) {
                    if(!(o.get("done") instanceof Boolean))throw new IllegalStateException();
                    r.done=o.getBoolean("done");
                }
                if(!valid(t,r.request) || !r.id.equals(token(pair,t,r.request)) || !r.binding.matches("[0-9a-f]{64}")
                        || !ids.add(r.id) || r.tries<0 || r.tries>=WAIT.length || r.at<=0 || r.next<r.at
                        || r.done && (r.closed || r.tries<DONE_START) || r.answer && !r.closed || r.seen && !r.answer)
                    throw new IllegalStateException();
                rows.add(r);
            }
            return rows;
        } catch(Exception e){throw new IllegalStateException("查收目录暂时无法读取，未覆盖原件。");}
    }
    private static boolean valid(Target t,String request) {
        return t.ready() && safe(t.session,512) && safe(t.workspace,4096) && safe(request,120);
    }
    List<Ref> all(){synchronized(LOCK){return restore();}}
    Ref get(String id) {
        if(id!=null && id.matches("[0-9a-f]{64}"))for(Ref r:all())if(id.equals(r.id))return r;
        return null;
    }
    private void save(List<Ref> rows) {
        JSONArray a=new JSONArray();
        try {for(Ref r:rows)a.put(r.json());}
        catch(Exception e){throw new IllegalStateException("无法生成查收目录。");}
        if(!values.put(key,a.toString()))throw new IllegalStateException("无法保存查收目录。");
    }
    void track(Target t,String request,String scope,long now) {
        synchronized(LOCK) {
            if(!valid(t,request) || now<=0)return;
            Ref entry=new Ref(t,request,token(pair,t,request),RemoteTurnStore.hash(scope),now);
            entry.verify(t,scope,pair);
            List<Ref> rows=restore();
            for(Ref r:rows)if(r.id.equals(entry.id)){
                r.verify(t,scope,pair);
                return;
            }
            if(rows.size()>=LIMIT) {
                int last=rows.size()-1;
                for(int i=last;i>=0;i--) {
                    Ref r=rows.get(i);
                    if(r.seen || r.closed && !r.answer || r.expired(now)){last=i;break;}
                }
                rows.remove(last);
            }
            rows.add(0,entry);
            save(rows);
        }
    }
    /** Claim at most one due reference before I/O. Never hold the lock over transport or UI. */
    Ref take(long now,String foreground) {
        synchronized(LOCK) {
            if(!enabled())return null;
            List<Ref> rows=restore();
            Ref found=null;
            for(Ref r:rows) {
                if(r.closed || r.expired(now) || r.next>now || r.target.key().equals(foreground))continue;
                if(found==null || found.next>=r.next)found=r;
            }
            if(found!=null) {
                found.tries=Math.min(found.tries+1,WAIT.length-1);
                found.next=now+WAIT[found.tries]*1000;
                save(rows);
            }
            return found;
        }
    }
    /** Only the first confirmed terminal answer may create a system notification. */
    Ref finish(Target t,Receipt receipt,boolean visible,long now) {
        if(!receipt.terminal || !safe(receipt.deliveryId,512))return null;
        boolean finalAnswer=receipt.completed && !receipt.replyUnavailable
                && !receipt.reply.trim().isEmpty() && "replied".equals(receipt.state);
        if(!finalAnswer && (receipt.replyUnavailable
                || !receipt.state.matches("done|rejected|failed|completed_no_reply")
                || (receipt.completed && ("failed".equals(receipt.state) || "rejected".equals(receipt.state)))))return null;
        synchronized(LOCK) {
            String id=token(pair,t,receipt.requestId);
            List<Ref> rows=restore();
            for(Ref r:rows)if(r.id.equals(id)) {
                if(r.closed) {
                    if(visible && finalAnswer && r.answer && !r.seen){r.seen=true;save(rows);}
                    return null;
                }
                // A signed "done" can still be followed by a separate reply.
                // Repeated polls must not reset the deadline or accelerate retries.
                if("done".equals(receipt.state)) {
                    if(!r.done) {
                        r.done=true;
                        r.tries=DONE_START;
                        r.next=Math.max(now,r.at)+WAIT[DONE_START]*1000;
                        save(rows);
                    }
                    return null;
                }
                r.done=false;
                r.closed=true;
                r.answer=finalAnswer;
                r.seen=finalAnswer && visible;
                save(rows);
                return r.answer && !r.seen && !r.expired(now) && enabled() ? r : null;
            }
            return null;
        }
    }

    /** Mark all unread answered offline replies belonging to a conversation target as seen. */
    List<String> markTargetSeen(Target t) {
        List<String> cleared = new ArrayList<>();
        if (t == null || !t.ready()) return cleared;
        String targetKey = t.key();
        synchronized (LOCK) {
            List<Ref> rows = restore();
            boolean dirty = false;
            for (Ref r : rows) {
                if (r != null && r.answer && !r.seen && targetKey.equals(r.target.key())) {
                    r.seen = true;
                    dirty = true;
                    cleared.add(r.id);
                }
            }
            if (dirty) save(rows);
        }
        return cleared;
    }
}
