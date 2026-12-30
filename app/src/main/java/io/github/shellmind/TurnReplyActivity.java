package io.github.shellmind;

import android.app.Activity;
import android.content.Intent;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.*;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;
import io.github.shellmind.ExoHostProfileStore.HostProfile;
import io.github.shellmind.TurnReplyIndex.Ref;
import static io.github.shellmind.RemoteCodexChat.*;

/** Private in-app inbox. An Android notification contains only an opaque reference. */
public final class TurnReplyActivity extends Activity {
    private static final DateTimeFormatter WHEN=DateTimeFormatter.ofPattern("MM-dd HH:mm")
            .withZone(ZoneId.systemDefault());
    private final RemoteConversationState conversations=new RemoteConversationState();
    private HostProfile computer;
    private TurnReplyIndex index;
    private ThemeManager theme;
    private LinearLayout list;
    private ScrollView scroll;
    private TextView heading;
    private int revision;
    private String selected="";
    private boolean started,asked,resumed,detailPending;
    private final java.util.Map<String,Button> visibleRows=new java.util.HashMap<>();
    private final java.util.function.Consumer<String> changed=id->runOnUiThread(()->refreshRow(id));

    private int dp(int n){return Math.round(n*getResources().getDisplayMetrics().density);}
    private TextView text(String value,int size) {
        TextView t=new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary,android.graphics.Color.DKGRAY));
        t.setPadding(dp(6),dp(8),dp(6),dp(8));
        return t;
    }
    private GradientDrawable cardBg(String fillHex, String strokeHex, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(ThemeManager.parseColorSafe(fillHex, Color.WHITE));
        if (strokeHex != null && !strokeHex.isEmpty()) {
            d.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(strokeHex, Color.LTGRAY));
        }
        d.setCornerRadius(dp(radiusDp));
        return d;
    }
    private Button button(String value,Runnable run) {
        Button b=new Button(this);
        b.setAllCaps(false);
        b.setText(value);
        b.setTextSize(13.2f);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setMinHeight(dp(40));
        b.setMinimumHeight(dp(40));
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        b.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        b.setBackground(cardBg(theme.surface, theme.border, 13));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
        lp.bottomMargin = dp(8);
        b.setLayoutParams(lp);
        b.setOnClickListener(v->run.run());
        return b;
    }
    private boolean live(){return !isDestroyed() && !isFinishing() && TurnReplyAlerts.allowed(this,computer);}
    private void invalid() {
        revision++;
        detailPending=false;
        selected="";
        visibleRows.clear();
        list.removeAllViews();
        list.addView(text("无法核对这台电脑的原配对。请退出隐身或选回原电脑，再从会话列表打开回信。",16));
    }
    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        RichContentViewerDialog.installGlobalHook();
        theme=ThemeManager.load(this);
        LinearLayout root=new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        root.setBackgroundColor(ThemeManager.parseColorSafe(theme.bg,android.graphics.Color.WHITE));
        LinearLayout head=new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setBackgroundColor(ThemeManager.parseColorSafe(theme.surface, Color.WHITE));
        head.setPadding(dp(12), dp(8), dp(12), dp(8));
        Button backBtn = button("返回",this::back);
        backBtn.setLayoutParams(new LinearLayout.LayoutParams(-2, -2));
        head.addView(backBtn);
        heading=text("原会话回信",17);
        heading.setTypeface(null, android.graphics.Typeface.BOLD);
        heading.setPadding(dp(12), dp(4), dp(8), dp(4));
        head.addView(heading,new LinearLayout.LayoutParams(0,-2,1));
        root.addView(head);
        View headDiv = new View(this);
        headDiv.setBackgroundColor(ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
        root.addView(headDiv, new LinearLayout.LayoutParams(-1, 1));
        scroll=new ScrollView(this);
        list=new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(dp(12),dp(4),dp(12),dp(20));
        scroll.addView(list);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
        computer=ExoHostProfileStore.getActiveHost(this);
        if(!live()){invalid();return;}
        index=TurnReplyAlerts.index(this,computer);
        Uri uri=getIntent().getData();
        if(uri==null)showList();
        else if(uri.toString().matches("shellmind-answer://local/[a-f0-9]{64}"))detail(uri.getLastPathSegment());
        else invalid();
    }
    private void back() {if(selected.isEmpty())finish();else showList();}
    @Override public void onBackPressed(){back();}
    @Override protected void onResume() {
        super.onResume();
        resumed=true;
        if(!live() || index==null){invalid();return;}
        TurnReplyAlerts.observe(changed);
        if(detailPending && !selected.isEmpty())detail(selected);
        else if(started && selected.isEmpty())showList();
        started=true;
    }
    @Override protected void onPause() {
        resumed=false;
        TurnReplyAlerts.detach(changed);
        // A response delivered after leaving the activity is not a view.
        // A new generation performs only a receipt query on return.
        if(detailPending)revision++;
        super.onPause();
    }
    @Override protected void onActivityResult(int request,int result,Intent data){
        super.onActivityResult(request,result,data);
        conversations.picker.result(request,result,data);
    }
    @Override protected void onDestroy() {
        revision++;
        TurnReplyAlerts.detach(changed);
        conversations.dispose();
        super.onDestroy();
    }
    private void grant() {
        if(Build.VERSION.SDK_INT>=33 && !asked && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                !=android.content.pm.PackageManager.PERMISSION_GRANTED) {
            asked=true;
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},402);
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()));
        } catch(RuntimeException e){Toast.makeText(this,"请从系统设置打开应用通知。",Toast.LENGTH_SHORT).show();}
    }
    @Override public void onRequestPermissionsResult(int request,String[] permissions,int[] results) {
        super.onRequestPermissionsResult(request,permissions,results);
        if(request==402 && index!=null && selected.isEmpty())showList();
    }
    private void beginPage(String title) {
        revision++;
        visibleRows.clear();
        heading.setText(title);
        list.removeAllViews();
        scroll.scrollTo(0,0);
    }
    /** 成果找回互通：解析关联的讨论帖/群聊 roomId（支持显式 roomId/topicId 以及免目录 group-* 与项目群）。 */
    static String resolveAssociatedRoomId(
            RemoteCodexChat.Target target,
            String explicitRoomId,
            String explicitTopicId
    ) {
        String room = explicitRoomId == null ? "" : explicitRoomId.trim();
        if (!room.isEmpty()) return room;
        String topic = explicitTopicId == null ? "" : explicitTopicId.trim();
        if (!topic.isEmpty()) return topic;
        if (target == null) return "";
        String ws = target.workspace == null ? "" : target.workspace.trim();
        if (ws.isEmpty()) return "";
        return ws;
    }

    /** 面向人类的干净来源标识（零十六进制裸编号，区分自由话题、全员大群、项目讨论与单聊会话）。 */
    static String formatCleanSourceLabel(RemoteCodexChat.Target target, String roomId) {
        String cleanRoom = roomId == null ? "" : roomId.trim();
        if ("@all".equals(cleanRoom)) {
            return "来源：全员大群";
        }
        if (cleanRoom.startsWith("group-")) {
            String rawTitle = target != null ? (!target.projectName.isEmpty() ? target.projectName : target.title) : "";
            String cleanTitle = ProjectRoomDialog.cleanHumanRoomTitle(rawTitle, cleanRoom);
            return cleanTitle.isEmpty() || "话题群聊".equals(cleanTitle)
                    ? "来源：自由话题讨论"
                    : ("来源：自由话题 · " + cleanTitle);
        }
        if (!cleanRoom.isEmpty()) {
            String rawTitle = target != null && !target.projectName.isEmpty() ? target.projectName : "";
            String cleanTitle = ProjectRoomDialog.cleanHumanRoomTitle(rawTitle, cleanRoom);
            if (!cleanTitle.isEmpty() && !"话题群聊".equals(cleanTitle)) {
                return "来源：项目讨论 · " + cleanTitle;
            }
        }
        if (target != null) {
            String hostName = target.hostName();
            if (!hostName.isEmpty() && !DualSpeedGroupTimelineView.isSystemGeneratedCode(hostName)) {
                return "来源：" + hostName + " 对话";
            }
        }
        return "来源：原会话回信";
    }

    static String formatCleanComputerLabel(HostProfile host) {
        if (host == null) return "配对电脑";
        String name = host.displayName();
        return name.isEmpty() ? "配对电脑" : name;
    }

    private void showList() {
        if(!live() || index==null){invalid();return;}
        detailPending=false;
        selected="";
        beginPage("原会话回信");
        boolean enabled=index.enabled();
        boolean available=TurnReplyAlerts.available(this);
        list.addView(text(formatCleanComputerLabel(computer)+" · "+(enabled?"回信提醒已开启":"已暂停自动查收"),17));
        list.addView(text(enabled ? "连接可用时，自动查收近 48 小时的任务回信。系统暂停连接时会延后。"
                : "仍可点下面的记录逐条核对，或从原会话查看。",14));
        list.addView(button(enabled?"暂停这台电脑的回信提醒":"开启这台电脑的回信提醒",()->{
            if(!live()){invalid();return;}
            if(!index.enable(!enabled))Toast.makeText(this,"手机未能保存设置。",Toast.LENGTH_SHORT).show();
            else if(enabled)TurnReplyAlerts.clearNotices(this,computer);
            showList();
        }));
        if(enabled && !available) {
            list.addView(text("系统通知未开放。仍可在这里看回信。",14));
            list.addView(button("允许系统通知",this::grant));
        }
        try {
            List<Ref> rows=index.all();
            if(rows.isEmpty())list.addView(text("还没有新记录。向支持查收的原会话发送消息后，就能在这里看到。",15));
            else list.addView(text("最近 "+rows.size()+" 条 · 最多保留 48 个查收入口",14));
            RemoteCodexChat client=new RemoteCodexChat(this,computer);
            java.util.Map<String,List<RemoteTurnStore.Entry>> cache=new java.util.HashMap<>();
            for(Ref r:rows) {
                Button b=button(rowText(r,client,cache),()->detail(r.id));
                visibleRows.put(r.id,b);
                b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                list.addView(b);
            }
        } catch(RuntimeException e){list.addView(text("查收目录无法读取，请从原会话的回执查看。",15));}
    }
    private String rowText(Ref r,RemoteCodexChat client,
            java.util.Map<String,List<RemoteTurnStore.Entry>> cache) {
        String status;
        try {
            Receipt receipt=r.original(cache.computeIfAbsent(r.target.key(),k->client.entries(r.target))).route;
            status=receipt.title();
            if(r.answer && !r.seen)status="有新回信";
            else if(!r.closed && r.expired(System.currentTimeMillis()))status+=" · 仅手动";
        } catch(RuntimeException e){status="待核对原件";}
        String assocRoomId = resolveAssociatedRoomId(r.target, "", "");
        String cleanSource = formatCleanSourceLabel(r.target, assocRoomId);
        return r.target.hostName()+"  ·  "+status+"\n"+r.target.label()+"\n"
                +WHEN.format(Instant.ofEpochMilli(r.at))+"  ·  "+cleanSource;
    }
    // Keep the existing button, scroll position and focus. entries() reads local records only.
    private void refreshRow(String id) {
        if(!resumed || !selected.isEmpty() || index==null)return;
        Button row=visibleRows.get(id);
        if(row==null)return;
        if(!live()){invalid();return;}
        try {
            Ref ref=index.get(id);
            if(ref!=null) {
                row.setText(rowText(ref,new RemoteCodexChat(this,computer),new java.util.HashMap<>()));
                return;
            }
        } catch(RuntimeException ignored){}
        row.setText("待核对原件，请返回列表重新查看");
    }
    private void detail(String id) {
        if(!live()){invalid();return;}
        selected=id;
        detailPending=true;
        if(!resumed)return;
        beginPage("查收这一次");
        Ref row;
        try{row=index.get(id);}catch(RuntimeException e){row=null;}
        if(row==null) {
            detailPending=false;
            list.addView(text("本机没有这条原请求，可能已换电脑、移除配对或记录已过期。未查询其他会话。",16));
            return;
        }
        final Ref r=row;
        final String assocRoomId = resolveAssociatedRoomId(r.target, "", "");
        final String sourceLabel = formatCleanSourceLabel(r.target, assocRoomId);
        list.addView(text(formatCleanComputerLabel(computer)+"  ·  "+r.target.hostName()+"\n"+r.target.label()
                +"\n"+WHEN.format(Instant.ofEpochMilli(r.at))+"  ·  "+sourceLabel,14));
        final TextView status=text("正在向原电脑核对这次请求…",16);
        final LinearLayout bodyBox=new LinearLayout(this);
        bodyBox.setOrientation(LinearLayout.VERTICAL);
        bodyBox.setPadding(dp(6),dp(8),dp(6),dp(8));
        list.addView(status);
        Button refresh=button("只查原件",()->detail(id));
        refresh.setEnabled(false);
        list.addView(refresh);
        Button open=button("进入原会话",()->{
            if(!live()){invalid();return;}
            startActivity(MainActivity.createOpenDirectSessionIntent(this, r.target));
            finish();
        });
        open.setEnabled(false);
        list.addView(open);
        if (!assocRoomId.isEmpty()) {
            Button openRoom = button("查看关联讨论", () -> {
                if (!live()) { invalid(); return; }
                startActivity(MainActivity.createOpenRoomIntent(this, assocRoomId, ""));
                finish();
            });
            list.addView(openRoom);
        }
        list.addView(bodyBox);
        int generation=revision;
        new Thread(()->{
            Receipt result=null;
            try {result=TurnReplyAlerts.lookup(getApplicationContext(),computer,r,true);}
            catch(Exception ignored){}
            final Receipt reply=result;
            runOnUiThread(()->{
                if(!resumed || isFinishing() || isDestroyed() || generation!=revision)return;
                detailPending=false;
                if(!live()){invalid();return;}
                refresh.setEnabled(true);
                if(reply==null) {
                    status.setText("暂时无法核对这次回信。请检查连接后再查，没有重发任务。");
                    return;
                }
                open.setEnabled(true);
                status.setText(reply.title());
                if(reply.completed) {
                    MarkdownRenderer.renderInto(this, bodyBox, reply.reply, theme, 14.5f, theme.textPrimary);
                } else if(!reply.reply.isEmpty()) {
                    MarkdownRenderer.renderInto(this, bodyBox, "**中间进度**\n\n" + reply.reply, theme, 14.5f, theme.textPrimary);
                } else {
                    bodyBox.removeAllViews();
                }
                TurnReplyAlerts.record(this,computer,r.target,reply,true);
            });
        },"sm-open-answer").start();
    }
}
