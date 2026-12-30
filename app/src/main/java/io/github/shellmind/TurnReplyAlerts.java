package io.github.shellmind;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.os.SystemClock;
import android.view.View;
import java.lang.ref.WeakReference;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;
import java.util.function.Consumer;
import io.github.shellmind.ExoHostProfileStore.HostProfile;
import static io.github.shellmind.RemoteCodexChat.*;

/** Work is driven exclusively by the existing authenticated connection. No timer or wake lock. */
final class TurnReplyAlerts {
    static final String CHANNEL="sm-conversation-answers";
    private static final String PREF="sm_turn_alerts_v1";
    private static final int CODE=402;
    private static final AtomicBoolean CHECKING=new AtomicBoolean();
    // Only share a read of this exact paired request while it is in flight.
    // No response survives in this map after the transport finishes.
    private static final class Lookup {
        final CountDownLatch ready=new CountDownLatch(1);
        boolean opened;
        Receipt result;
    }
    private static final Map<String,Lookup> active=new HashMap<>();
    private static volatile long nextCheck;
    private static WeakReference<View> owner=new WeakReference<>(null);
    private static String visiblePair="",visibleTarget="";
    private TurnReplyAlerts(){}

    // The visible inbox only needs the opaque row identity, never the reply or the host.
    private static volatile WeakReference<Consumer<String>> inbox=new WeakReference<>(null);
    static synchronized void observe(Consumer<String> listener) {
        inbox=new WeakReference<>(listener);
    }
    static synchronized void detach(Consumer<String> listener) {
        if(inbox.get()==listener)inbox.clear();
    }
    private static void changed(String id) {
        Consumer<String> visible=inbox.get();
        if(visible!=null)try {visible.accept(id);}catch(RuntimeException ignored) {}
    }

    static TurnReplyIndex index(Context ctx,HostProfile h) {
        SharedPreferences sp=ctx.getSharedPreferences(PREF,Context.MODE_PRIVATE);
        return new TurnReplyIndex(new RemoteTurnStore.Values(){
            public String get(String key){return sp.getString(key,"");}
            public boolean put(String key,String value){return sp.edit().putString(key,value).commit();}
        },RemoteTurnStore.pairKey(h));
    }
    static boolean allowed(Context ctx,HostProfile host) {
        return ctx!=null && host!=null && host.hasRemoteEngine() && host.hasToken() && host.hasE2ee()
                && !ConfigManager.isCleanShieldStealthActive(ctx) && !AutoStealthGuard.isTrueStealthActive(ctx)
                && host.samePair(ExoHostProfileStore.getActiveHost(ctx));
    }
    static synchronized void focus(View view,HostProfile host,Target t) {
        if(t!=null && host!=null && view.isShown() && view.hasWindowFocus()) {
            visiblePair=RemoteTurnStore.pairKey(host);
            visibleTarget=t.key();
            owner=new WeakReference<>(view);
        } else if(owner.get()==view) {
            visiblePair=visibleTarget="";
            owner.clear();
        }
    }
    private static synchronized String foreground(HostProfile h) {
        return owner.get()!=null && visiblePair.equals(RemoteTurnStore.pairKey(h)) ? visibleTarget : "";
    }
    static void track(Context ctx,HostProfile host,Target t,Receipt original,String scope) {
        try {
            if(allowed(ctx,host))index(ctx,host).track(t,original.requestId,scope,System.currentTimeMillis());
        } catch(RuntimeException ignored) { /* The primary receipt is still saved by RemoteTurnStore. */ }
    }
    static void record(Context ctx,HostProfile host,Target t,Receipt result,boolean reading) {
        try {
            if(result==null || !allowed(ctx,host))return;
            String id=TurnReplyIndex.token(RemoteTurnStore.pairKey(host),t,result.requestId);
            if(!result.terminal){if(!reading)changed(id);return;}
            boolean visible=reading || t.key().equals(foreground(host));
            TurnReplyIndex idx=index(ctx,host);
            TurnReplyIndex.Ref r=idx.finish(t,result,visible,System.currentTimeMillis());
            if(!reading)changed(id);
            if(visible && result.completed && !result.replyUnavailable)cancel(ctx,id);
            if(r!=null && allowed(ctx,host) && idx.enabled())post(ctx,host,r);
        } catch(RuntimeException ignored){ /* Receipt remains available even if Android refuses a notification. */ }
    }
    static Receipt lookup(Context ctx,HostProfile host,TurnReplyIndex.Ref ref,boolean manual) throws Exception {
        if(!allowed(ctx,host))throw new IllegalStateException("当前不可查收。");
        String pair=RemoteTurnStore.pairKey(host);
        if(!ref.id.equals(TurnReplyIndex.token(pair,ref.target,ref.request)))
            throw new IllegalStateException("已切换电脑，查收已停止。");
        String key=ref.id+":"+ref.binding;
        Lookup job;
        boolean first;
        synchronized(active) {
            job=active.get(key);
            first=job==null;
            if(first) {
                job=new Lookup();
                active.put(key,job);
            } else if(!manual) {
                return null;
            }
            if(manual)job.opened=true;
        }
        if(first) {
            try {
                job.result=new RemoteCodexChat(ctx,host).lookupAnswer(ref);
            } finally {
                synchronized(active) {
                    active.remove(key);
                    job.ready.countDown();
                }
            }
            // The visible, still-current page alone may mark this as viewed.
            if(!manual && job.opened)return null;
        } else if(!job.ready.await(30,TimeUnit.SECONDS)) {
            throw new IllegalStateException("原请求仍在核对中。");
        }
        if(!allowed(ctx,host))throw new IllegalStateException("已退出原配对。");
        return job.result;
    }
    static void pulse(Context ctx,Supplier<HostProfile> connected) {
        if(ctx==null || SystemClock.elapsedRealtime()<nextCheck || !CHECKING.compareAndSet(false,true))return;
        boolean started=false;
        try {
            long now=SystemClock.elapsedRealtime();
            if(now<nextCheck)return;
            nextCheck=now+30_000L;
            HostProfile h=connected.get();
            if(!allowed(ctx,h))return;
            TurnReplyIndex idx=index(ctx,h);
            if(!idx.enabled() || !ctx.getSharedPreferences(PREF,Context.MODE_PRIVATE).contains(idx.key))return;
            Thread worker=new Thread(()->{
                try {
                    if(!h.samePair(connected.get()) || !allowed(ctx,h))return;
                    TurnReplyIndex.Ref r=idx.take(System.currentTimeMillis(),foreground(h));
                    if(r==null || !idx.enabled() || r.target.key().equals(foreground(h))
                            || !h.samePair(connected.get()) || !allowed(ctx,h))return;
                    Receipt result=lookup(ctx,h,r,false);
                    if(h.samePair(connected.get()) && allowed(ctx,h) && idx.enabled())record(ctx,h,r.target,result,false);
                } catch(Exception ignored){ /* Keep the reference and its backoff. Never replay the prompt. */ }
                finally{CHECKING.set(false);}
            },"sm-check-one-receipt");
            worker.start();
            started=true;
        } catch(RuntimeException ignored) { /* The transport is independent of the notification UI. */ }
        finally {if(!started)CHECKING.set(false);}
    }
    static boolean available(Context ctx) {
        try {
            NotificationManager nm=ctx.getSystemService(NotificationManager.class);
            if(nm==null || !nm.areNotificationsEnabled())return false;
            NotificationChannel channel=nm.getNotificationChannel(CHANNEL);
            return channel==null || channel.getImportance()!=NotificationManager.IMPORTANCE_NONE;
        } catch(RuntimeException e){return false;}
    }
    static Intent open(Context ctx,String id) {
        Intent intent=new Intent(ctx,TurnReplyActivity.class);
        if(id!=null && id.matches("[0-9a-f]{64}"))
            intent.setData(Uri.parse("shellmind-answer://local/"+id));
        return intent;
    }
    private static void post(Context ctx,HostProfile host,TurnReplyIndex.Ref r) {
        if(!available(ctx))return;
        NotificationManager nm=ctx.getSystemService(NotificationManager.class);
        nm.createNotificationChannel(new NotificationChannel(CHANNEL,"离线回复",NotificationManager.IMPORTANCE_DEFAULT));
        PendingIntent click=PendingIntent.getActivity(ctx,0,open(ctx,r.id),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n=new Notification.Builder(ctx,CHANNEL)
                .setSmallIcon(android.R.drawable.ic_dialog_info).setContentTitle(r.target.hostName()+" 有新回复")
                .setContentText("点此查看完整回复").setVisibility(Notification.VISIBILITY_PRIVATE)
                .setContentIntent(click).setAutoCancel(true).setOnlyAlertOnce(true).setTimeoutAfter(TurnReplyIndex.LIFE).build();
        TurnReplyIndex current=index(ctx,host);
        TurnReplyIndex.Ref pending=current.get(r.id);
        if(pending!=null && pending.answer && !pending.seen && !pending.expired(System.currentTimeMillis())
                && allowed(ctx,host) && current.enabled() && !r.target.key().equals(foreground(host)))
            nm.notify("sm-turn-"+r.id,CODE,n);
    }
    private static void cancel(Context ctx,String id) {
        NotificationManager nm=ctx.getSystemService(NotificationManager.class);
        if(nm!=null)nm.cancel("sm-turn-"+id,CODE);
    }
    static void clearNotices(Context ctx,HostProfile h) {
        try {for(TurnReplyIndex.Ref r:index(ctx,h).all())cancel(ctx,r.id);}
        catch(RuntimeException ignored){}
    }
    static void markTargetSeen(Context ctx, HostProfile h, Target t) {
        if (ctx == null || h == null || t == null || !t.ready()) return;
        try {
            List<String> cleared = index(ctx, h).markTargetSeen(t);
            for (String id : cleared) {
                cancel(ctx, id);
                changed(id);
            }
        } catch (RuntimeException ignored) {}
    }
    static void forget(Context ctx,HostProfile h) {
        try {
            clearNotices(ctx,h);
            String key=index(ctx,h).key;
            ctx.getSharedPreferences(PREF,Context.MODE_PRIVATE).edit().remove(key).remove(key+".mode").apply();
        } catch(RuntimeException ignored){}
    }
}
