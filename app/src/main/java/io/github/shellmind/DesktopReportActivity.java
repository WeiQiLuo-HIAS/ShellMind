package io.github.shellmind;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.DialogInterface;
import android.content.Intent;
import android.provider.Settings;
import android.content.pm.PackageManager;
import android.os.Build;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.widget.Toast;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.os.Bundle;
import android.view.Gravity;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import org.json.JSONArray;
import org.json.JSONObject;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

public final class DesktopReportActivity extends Activity {
    private LinearLayout timeline;
    private Button headUpdateButton;
    private String shown = "";
    private static final int ASK_REPORTS=22419;
    private boolean askedNotifications;
    private String pendingAction="";
    private Dialog openDialog;
    private String visibleReport="";
    private ThemeManager theme;
    private RemoteConversationState conversations = new RemoteConversationState();
    private String conversationComputer="";
    private final java.util.Map<String, java.util.List<ExoMobileFilesClient.PushedPreviewItem>> workspacePreviewsCache =
            new java.util.concurrent.ConcurrentHashMap<>();
    private final java.util.Set<String> workspacePreviewsLoading =
            java.util.Collections.newSetFromMap(new java.util.concurrent.ConcurrentHashMap<>());

    /** 汇报条目关联讨论/成果定位描述（纯 JVM 可单测，零十六进制裸编号）。 */
    static final class DiscussionLink {
        final String roomId;
        final String roomTitle;
        final boolean topicGroup;
        final String sourceBadge;

        DiscussionLink(String roomId, String roomTitle, boolean topicGroup, String sourceBadge) {
            this.roomId = roomId == null ? "" : roomId.trim();
            this.roomTitle = roomTitle == null ? "" : roomTitle.trim();
            this.topicGroup = topicGroup;
            this.sourceBadge = sourceBadge == null ? "" : sourceBadge.trim();
        }

        boolean available() {
            return !roomId.isEmpty();
        }
    }

    static String humanizeReportHostLabel(String rawHostId) {
        String clean = rawHostId == null ? "" : rawHostId.trim();
        if (clean.isEmpty()) return "电脑汇报";
        String low = clean.toLowerCase(Locale.ROOT);
        if ("codex".equals(low)) return "Codex";
        if ("antigravity".equals(low)) return "反重力";
        if ("dsh".equals(low)) return "DSH";
        String stripped = DualSpeedGroupTimelineView.cleanHumanParticipantName(clean);
        return stripped.isEmpty() ? "电脑汇报" : stripped;
    }

    /**
     * 提取汇报条目的关联讨论（支持 roomId / topicId / groupId 与免目录 group-* 工作区），
     * 并输出面向人类的干净大白话来源标识（零十六进制裸编号）。
     */
    static DiscussionLink extractDiscussionLink(JSONObject row, DesktopReports.Report report) {
        String roomId = "";
        String rawRoomTitle = "";
        boolean explicitTopic = false;
        if (row != null) {
            roomId = row.optString("roomId", "").trim();
            if (roomId.isEmpty()) {
                roomId = row.optString("topicId", "").trim();
                if (!roomId.isEmpty()) explicitTopic = true;
            }
            if (roomId.isEmpty()) {
                roomId = row.optString("groupId", "").trim();
                if (!roomId.isEmpty()) explicitTopic = true;
            }
            rawRoomTitle = row.optString("roomTitle",
                    row.optString("topicTitle", row.optString("groupTitle", ""))).trim();
        }
        String ws = report != null ? report.workspace.trim()
                : (row != null ? row.optString("workspaceDir", "").trim() : "");
        if (roomId.isEmpty() && ("@all".equals(ws) || ws.startsWith("group-"))) {
            roomId = ws;
        }
        boolean isTopicGroup = explicitTopic || roomId.startsWith("group-");
        String cleanTitle = roomId.isEmpty() ? "" : ProjectRoomDialog.cleanHumanRoomTitle(rawRoomTitle, roomId);
        String sourceBadge;
        if ("@all".equals(roomId)) {
            sourceBadge = "来源：全员大群";
        } else if (isTopicGroup && !roomId.isEmpty()) {
            sourceBadge = cleanTitle.isEmpty() || "话题群聊".equals(cleanTitle)
                    ? "来源：自由话题讨论"
                    : ("来源：自由话题 · " + cleanTitle);
        } else if (!roomId.isEmpty()) {
            sourceBadge = cleanTitle.isEmpty() || "话题群聊".equals(cleanTitle)
                    ? "来源：项目群聊"
                    : ("来源：项目群聊 · " + cleanTitle);
        } else {
            String hostLabel = humanizeReportHostLabel(report != null ? report.hostId : "");
            sourceBadge = "来源：" + hostLabel;
        }
        return new DiscussionLink(roomId, cleanTitle, isTopicGroup, sourceBadge);
    }

    static boolean shouldShowPairedUpdateControls(Context ctx) {
        return ConfigManager.isDeveloperModeEnabled(ctx);
    }

    static boolean shouldShowPairedUpdateControls(boolean developerModeEnabled) {
        return developerModeEnabled;
    }

    static boolean canTriggerPairedUpdate(boolean developerModeEnabled, PairedUpdate.Manifest offer) {
        return developerModeEnabled && (offer == null || offer.newer());
    }

    @Override protected void onActivityResult(int requestCode,int resultCode,android.content.Intent data) {
        super.onActivityResult(requestCode,resultCode,data);
        if(!shouldShowPairedUpdateControls(this) || !PairedUpdate.activityResult(this,requestCode,resultCode)) {
            conversations.picker.result(requestCode,resultCode,data);
        }
    }
    @Override protected void onDestroy() {
        if(openDialog!=null)openDialog.dismiss();
        PairedUpdate.close(this);
        conversations.dispose();
        super.onDestroy();
    }
    @Override protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        if(openDialog!=null)openDialog.dismiss();
        PairedUpdate.close(this);
        pendingAction=reportAction(intent);
    }
    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putString("currentReport",visibleReport.isEmpty()?pendingAction:visibleReport);
        state.putBoolean("askedNotifications",askedNotifications);
    }
    private String reportAction(Intent intent) {
        String action=intent==null?null:intent.getAction();
        return action!=null && action.startsWith(DesktopReports.OPEN)?action:"";
    }
    private final Runnable refresh = new Runnable() {
        @Override public void run() {
            if (isFinishing() || isDestroyed()) return;
            if (hasWindowFocus()) display();
            timeline.postDelayed(this,3000);
        }
    };
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
    private GradientDrawable cardBg(String fillHex, String strokeHex, int radiusDp) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(ThemeManager.parseColorSafe(fillHex, Color.WHITE));
        if (strokeHex != null && !strokeHex.isEmpty()) {
            d.setStroke(Math.max(1, dp(1) / 2), ThemeManager.parseColorSafe(strokeHex, Color.LTGRAY));
        }
        d.setCornerRadius(dp(radiusDp));
        return d;
    }
    private Button styledBtn(String label, boolean primary) {
        Button b = new Button(this);
        b.setAllCaps(false);
        b.setText(label);
        b.setTextSize(13f);
        b.setTypeface(null, android.graphics.Typeface.BOLD);
        b.setMinHeight(dp(38));
        b.setMinimumHeight(dp(38));
        b.setPadding(dp(12), dp(6), dp(12), dp(6));
        b.setTextColor(ThemeManager.parseColorSafe(primary ? theme.primaryBtnFg : theme.textPrimary, Color.BLACK));
        b.setBackground(cardBg(primary ? theme.primaryBtnBg : theme.surface, primary ? null : theme.border, 12));
        return b;
    }
    private TextView text(String value,float size) {
        TextView v = new TextView(this);
        v.setText(value);
        v.setTextSize(size);
        v.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary,android.graphics.Color.DKGRAY));
        v.setPadding(dp(6),dp(8),dp(6),dp(8));
        return v;
    }
    private void applySystemBarColors() {
        android.view.Window win = getWindow();
        if (win == null || theme == null) return;
        int bgColor = ThemeManager.parseColorSafe(theme.surface, Color.WHITE);
        int navColor = ThemeManager.parseColorSafe(theme.bg, Color.WHITE);
        win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_STATUS);
        win.clearFlags(android.view.WindowManager.LayoutParams.FLAG_TRANSLUCENT_NAVIGATION);
        win.addFlags(android.view.WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS);
        win.setStatusBarColor(bgColor);
        win.setNavigationBarColor(navColor);
        View decor = win.getDecorView();
        if (decor == null) return;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            android.view.WindowInsetsController controller = win.getInsetsController();
            if (controller != null) {
                int lightMask = android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS
                        | android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS;
                controller.setSystemBarsAppearance(theme.isDark ? 0 : lightMask, lightMask);
            }
        } else {
            int flags = decor.getSystemUiVisibility();
            if (!theme.isDark) {
                flags |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    flags |= View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            } else {
                flags &= ~View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR;
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    flags &= ~View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                }
            }
            decor.setSystemUiVisibility(flags);
        }
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        RichContentViewerDialog.installGlobalHook();
        theme = ThemeManager.load(this);
        applySystemBarColors();
        pendingAction=state==null?reportAction(getIntent()):state.getString("currentReport","");
        askedNotifications=state!=null && state.getBoolean("askedNotifications",false);
        LinearLayout root = new LinearLayout(this);
        root.setFitsSystemWindows(true);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(ThemeManager.parseColorSafe(theme.bg,android.graphics.Color.WHITE));
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.setBackgroundColor(ThemeManager.parseColorSafe(theme.surface, Color.WHITE));
        head.setPadding(dp(12), dp(8), dp(12), dp(8));
        Button back = styledBtn("返回", false);
        back.setOnClickListener(v -> finish());
        head.addView(back);
        TextView headTitle = text("电脑汇报",17);
        headTitle.setTypeface(null, android.graphics.Typeface.BOLD);
        headTitle.setPadding(dp(12), dp(4), dp(8), dp(4));
        head.addView(headTitle,new LinearLayout.LayoutParams(0,-2,1));
        headUpdateButton = styledBtn("检查更新", true);
        headUpdateButton.setOnClickListener(v -> {
            if (!ConfigManager.isDeveloperModeEnabled(this)) return;
            PairedUpdate.show(this);
        });
        headUpdateButton.setVisibility(ConfigManager.isDeveloperModeEnabled(this) ? View.VISIBLE : View.GONE);
        head.addView(headUpdateButton);
        root.addView(head);
        View headDiv = new View(this);
        headDiv.setBackgroundColor(ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
        root.addView(headDiv, new LinearLayout.LayoutParams(-1, 1));
        ScrollView scroll = new ScrollView(this);
        timeline = new LinearLayout(this);
        timeline.setOrientation(LinearLayout.VERTICAL);
        timeline.setPadding(dp(14),dp(8),dp(14),dp(18));
        scroll.addView(timeline);
        root.addView(scroll,new LinearLayout.LayoutParams(-1,0,1));
        setContentView(root);
    }
    @Override protected void onResume() {
        super.onResume();
        if (headUpdateButton != null) {
            headUpdateButton.setVisibility(ConfigManager.isDeveloperModeEnabled(this) ? View.VISIBLE : View.GONE);
        }
        display();
        if(!pendingAction.isEmpty()) {
            String target=pendingAction;
            pendingAction="";
            openNotification(target);
        }
        timeline.removeCallbacks(refresh);
        timeline.postDelayed(refresh,3000);
    }
    @Override protected void onPause() {
        timeline.removeCallbacks(refresh);
        super.onPause();
    }
    /** 主题化圆角弹窗构建器（零裸 AlertDialog.Builder）。 */
    private final class ThemedDialogBuilder {
        private String dlgTitle = "";
        private String dlgMessage = "";
        private View customView;
        private String posLabel = "";
        private DialogInterface.OnClickListener posListener;
        private String neuLabel = "";
        private DialogInterface.OnClickListener neuListener;
        private String negLabel = "";
        private DialogInterface.OnClickListener negListener;

        ThemedDialogBuilder setTitle(String title) { this.dlgTitle = title == null ? "" : title; return this; }
        ThemedDialogBuilder setMessage(String msg) { this.dlgMessage = msg == null ? "" : msg; return this; }
        ThemedDialogBuilder setView(View v) { this.customView = v; return this; }
        ThemedDialogBuilder setPositiveButton(String label, DialogInterface.OnClickListener l) {
            this.posLabel = label == null ? "" : label; this.posListener = l; return this;
        }
        ThemedDialogBuilder setNeutralButton(String label, DialogInterface.OnClickListener l) {
            this.neuLabel = label == null ? "" : label; this.neuListener = l; return this;
        }
        ThemedDialogBuilder setNegativeButton(String label, DialogInterface.OnClickListener l) {
            this.negLabel = label == null ? "" : label; this.negListener = l; return this;
        }

        Dialog show() {
            Dialog dlg = new Dialog(DesktopReportActivity.this, theme.isDark
                    ? android.R.style.Theme_DeviceDefault_Dialog
                    : android.R.style.Theme_DeviceDefault_Light_Dialog);
            dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

            LinearLayout card = new LinearLayout(DesktopReportActivity.this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(18), dp(16), dp(18), dp(14));
            card.setBackground(cardBg(theme.surface, theme.borderStrong, 18));

            if (!dlgTitle.isEmpty()) {
                TextView tvTitle = text(dlgTitle, 16f);
                tvTitle.setTypeface(null, android.graphics.Typeface.BOLD);
                tvTitle.setPadding(0, 0, 0, dp(4));
                card.addView(tvTitle);
            }
            if (!dlgMessage.isEmpty()) {
                TextView tvMsg = text(dlgMessage, 14f);
                tvMsg.setLineSpacing(dp(3), 1f);
                tvMsg.setPadding(0, dp(4), 0, dp(8));
                card.addView(tvMsg);
            }
            if (customView != null) {
                LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(-1, -2);
                vlp.topMargin = dp(4);
                vlp.bottomMargin = dp(10);
                card.addView(customView, vlp);
            }

            LinearLayout btnBar = new LinearLayout(DesktopReportActivity.this);
            btnBar.setOrientation(LinearLayout.HORIZONTAL);
            btnBar.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
            if (!neuLabel.isEmpty()) {
                Button b = styledBtn(neuLabel, false);
                b.setOnClickListener(v -> {
                    dlg.dismiss();
                    if (neuListener != null) neuListener.onClick(dlg, DialogInterface.BUTTON_NEUTRAL);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.setMarginEnd(dp(6));
                btnBar.addView(b, lp);
            }
            if (!negLabel.isEmpty()) {
                Button b = styledBtn(negLabel, false);
                b.setOnClickListener(v -> {
                    dlg.dismiss();
                    if (negListener != null) negListener.onClick(dlg, DialogInterface.BUTTON_NEGATIVE);
                });
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
                lp.setMarginEnd(dp(6));
                btnBar.addView(b, lp);
            }
            if (!posLabel.isEmpty()) {
                Button b = styledBtn(posLabel, true);
                b.setOnClickListener(v -> {
                    dlg.dismiss();
                    if (posListener != null) posListener.onClick(dlg, DialogInterface.BUTTON_POSITIVE);
                });
                btnBar.addView(b);
            }
            if (btnBar.getChildCount() > 0) {
                card.addView(btnBar);
            }

            dlg.setContentView(card);
            dlg.show();
            Window win = dlg.getWindow();
            if (win != null) {
                win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                int screenW = getResources().getDisplayMetrics().widthPixels;
                int maxW = Math.min(dp(420), Math.round(screenW * 0.90f));
                win.setLayout(maxW, WindowManager.LayoutParams.WRAP_CONTENT);
            }
            return dlg;
        }
    }

    private ThemedDialogBuilder createThemedDialog() {
        return new ThemedDialogBuilder();
    }

    private void explain(String message) {
        if(isFinishing() || isDestroyed())return;
        openDialog=createThemedDialog().setTitle("无法打开原汇报").setMessage(message)
                .setNegativeButton("返回列表",null).show();
    }
    private DesktopReports.Report original(ExoHostProfileStore.HostProfile host,String action) {
        if(host==null || !host.hasE2ee() || !host.hasToken())return null;
        try {return DesktopReports.find(action,DesktopReports.pair(host),DesktopReports.read(this,host));}
        catch(Exception unavailable){return null;}
    }
    private JSONObject findRawRow(ExoHostProfileStore.HostProfile host, String reportId) {
        if (host == null || reportId == null || reportId.isEmpty()) return null;
        try {
            JSONArray rows = DesktopReports.read(this, host);
            for (int i = 0; i < rows.length(); i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null && reportId.equals(row.optString("reportId", ""))) {
                    return row;
                }
            }
        } catch (Exception ignored) {}
        return null;
    }
    private void openNotification(String action) {
        String pair=DesktopReports.originalPair(action);
        ExoHostProfileStore.HostProfile source=null;
        for(ExoHostProfileStore.HostProfile candidate:ExoHostProfileStore.listHosts(this))
            if(DesktopReports.pair(candidate).equals(pair)) {source=candidate;break;}
        if(source==null) {explain("原电脑已移除或配对已变更。没有打开其他汇报。");return;}
        if(original(source,action)==null) {explain("本条汇报已过期、被移除或原件已变化。");return;}
        final ExoHostProfileStore.HostProfile host=source;
        if(sameComputer(host)) {showOriginal(host,action);return;}
        String cleanHostName = host.humanDisplayName(ExoHostProfileStore.listHosts(this));
        openDialog=createThemedDialog().setTitle("查看另一台电脑的汇报")
                .setMessage("这条通知来自 "+cleanHostName+"。切回这台电脑后才能查看并确认打开。")
                .setNegativeButton("取消",null).setPositiveButton("切回并查看",(dialog,which)->{
                    if(original(host,action)==null){explain("原汇报已变化，请从原电脑重新核对。");return;}
                    synchronized(ExoHostProfileStore.class) {
                        if(!host.samePair(ExoHostProfileStore.getHostById(this,host.hostId))
                                || !host.samePair(ExoHostProfileStore.setActiveHost(this,host.hostId))) {
                            explain("原配对已变化，请先核对电脑。");return;
                        }
                    }
                    RemoteRelayCommandPoller.ensureSyncedWithHostState(getApplicationContext());
                    ExoStreamHub.ensureSyncedWithHostState(getApplicationContext());
                    display();
                    showOriginal(host,action);
                }).show();
    }
    private void showOriginal(ExoHostProfileStore.HostProfile host,String action) {
        DesktopReports.Report report=original(host,action);
        if(report==null || !sameComputer(host)){explain("未能核对原汇报或原电脑。");return;}
        detail(host,report,findRawRow(host,report.id));
    }
    private void askForNotifications() {
        if(Build.VERSION.SDK_INT>=33 && checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)!=PackageManager.PERMISSION_GRANTED
                && (!askedNotifications || shouldShowRequestPermissionRationale(android.Manifest.permission.POST_NOTIFICATIONS))) {
            askedNotifications=true;
            requestPermissions(new String[]{android.Manifest.permission.POST_NOTIFICATIONS},ASK_REPORTS);
            return;
        }
        try {
            startActivity(new Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                    .putExtra(Settings.EXTRA_APP_PACKAGE,getPackageName()));
        } catch(Exception unavailable) {Toast.makeText(this,"请在系统的应用通知设置中查看。",Toast.LENGTH_LONG).show();}
    }
    @Override public void onRequestPermissionsResult(int request,String[] names,int[] results) {
        super.onRequestPermissionsResult(request,names,results);
        if(request==ASK_REPORTS) {shown="";display();}
    }
    private void display() {
        try {
            ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(this);
            JSONArray rows = host == null ? new JSONArray() : DesktopReports.read(this,host);
            boolean enabled=DesktopReports.notificationsEnabled(this);
            boolean developerMode=ConfigManager.isDeveloperModeEnabled(this);
            if (headUpdateButton != null) {
                headUpdateButton.setVisibility(developerMode ? View.VISIBLE : View.GONE);
            }
            StringBuilder key = new StringBuilder(host==null ? "" : DesktopReports.pair(host));
            key.append(enabled).append(askedNotifications).append(developerMode);
            for (int i=0; i<rows.length(); i++) {
                JSONObject row=rows.getJSONObject(i);
                key.append('\n').append(row.getString("reportId")).append(row.optLong("at")).append(DesktopReports.status(row));
            }
            if (host!=null && !DesktopReports.pending(rows).isEmpty()) ExoStreamHub.flushReportOpens(host.hostId,host.keyId);
            if (key.toString().equals(shown)) return;
            timeline.removeAllViews();
            shown=key.toString();
            if(host!=null) {
                String cleanPc = host.humanDisplayName(ExoHostProfileStore.listHosts(this));
                timeline.addView(text("当前电脑 " + cleanPc, 13));
            }
            if(!enabled) {
                timeline.addView(text("系统通知未开启。收到的汇报仍会保存在这里。",13));
                Button notifications=new Button(this);
                notifications.setText("开启汇报通知");
                notifications.setOnClickListener(v->askForNotifications());
                timeline.addView(notifications);
            }
            if (rows.length()==0) timeline.addView(text("暂无电脑汇报。收到后会保留最近 60 条。",15));
            else timeline.addView(text("点开某条汇报后，会向这台电脑确认你已打开这条消息。",13));
            for (int i=0; i<Math.min(rows.length(),DesktopReports.MAX); i++) {
                JSONObject row=rows.getJSONObject(i);
                DesktopReports.Report report=new DesktopReports.Report(row,row.optLong("at"));
                DiscussionLink link = extractDiscussionLink(row, report);
                String date=Instant.ofEpochMilli(report.at).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("MM-dd HH:mm"));
                LinearLayout card=new LinearLayout(this);
                card.setOrientation(LinearLayout.VERTICAL);
                card.setBackground(cardBg(theme.surface, theme.border, 14));
                card.setPadding(dp(14),dp(11),dp(14),dp(11));
                card.addView(text(date+"  ·  "+DesktopReports.status(row),12));
                TextView title=text(report.title,17);
                title.setTypeface(null,android.graphics.Typeface.BOLD);
                card.addView(title);
                if(developerMode && report.update!=null)card.addView(text(report.update.summary()+"  ·  "+
                        (report.update.newer()?"点开可下载":report.update.installedLabel()),14));
                card.addView(text(link.sourceBadge+"   ·   查看详情  ›",13));
                if (host != null && PushedPreviewLauncher.isRealWorkspaceDir(report.workspace)) {
                    String wsNorm = ProjectRoomClient.normalizeWorkspaceDir(report.workspace);
                    java.util.List<ExoMobileFilesClient.PushedPreviewItem> cachedPv = workspacePreviewsCache.get(wsNorm);
                    if (cachedPv != null && !cachedPv.isEmpty()) {
                        final ExoMobileFilesClient.PushedPreviewItem latestPv =
                                PushedPreviewLauncher.pickLatestItem(cachedPv);
                        Button btnPv = styledBtn("查看推送成品 · " + latestPv.displayTitle(), true);
                        LinearLayout.LayoutParams pvLp = new LinearLayout.LayoutParams(-1, -2);
                        pvLp.topMargin = dp(8);
                        btnPv.setLayoutParams(pvLp);
                        btnPv.setOnClickListener(v -> PushedPreviewLauncher.openPushedPreview(this, latestPv, theme));
                        card.addView(btnPv);
                    } else if (workspacePreviewsLoading.add(wsNorm)) {
                        final ExoHostProfileStore.HostProfile fetchHost = host;
                        final String fetchWs = report.workspace;
                        AppExecutors.runIo(() -> {
                            try {
                                ExoMobileFilesClient.PushedPreviewsResult res =
                                        ExoMobileFilesClient.fetchPushedPreviews(getApplicationContext(), fetchHost, fetchWs, 8);
                                if (res.ok) {
                                    workspacePreviewsCache.put(wsNorm, res.items);
                                    if (!res.items.isEmpty()) {
                                        runOnUiThread(() -> {
                                            if (!isFinishing() && !isDestroyed()) {
                                                shown = "";
                                                display();
                                            }
                                        });
                                    }
                                }
                            } finally {
                                workspacePreviewsLoading.remove(wsNorm);
                            }
                        });
                    }
                }
                card.setFocusable(true);
                card.setOnClickListener(v -> detail(host,report,row));
                LinearLayout.LayoutParams lp=new LinearLayout.LayoutParams(-1,-2);
                lp.bottomMargin=dp(10);
                timeline.addView(card,lp);
            }
        } catch (Exception invalid) {
            shown = "";
            timeline.removeAllViews();
            timeline.addView(text("暂时无法读取本机汇报。",14));
        }
    }
    private boolean sameComputer(ExoHostProfileStore.HostProfile host) {
        ExoHostProfileStore.HostProfile current=ExoHostProfileStore.getActiveHost(this);
        return host.samePair(current);
    }
    private void detail(ExoHostProfileStore.HostProfile host,DesktopReports.Report report,JSONObject rawRow) {
        String action=report.openAction(DesktopReports.pair(host));
        if(!sameComputer(host) || original(host,action)==null) {display();explain("本条汇报已变化或原电脑已切换。");return;}
        DiscussionLink link = extractDiscussionLink(rawRow, report);
        String cleanPc = host.humanDisplayName(ExoHostProfileStore.listHosts(this));
        ScrollView pane=new ScrollView(this);
        LinearLayout content=new LinearLayout(this);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(4),dp(4),dp(4),dp(8));
        content.addView(text(cleanPc + "  ·  " + link.sourceBadge, 13));
        LinearLayout bodyBox = new LinearLayout(this);
        bodyBox.setOrientation(LinearLayout.VERTICAL);
        bodyBox.setPadding(dp(6), dp(8), dp(6), dp(8));
        MarkdownRenderer.renderInto(this, bodyBox, report.text, theme, 14.5f, theme.textPrimary);
        content.addView(bodyBox);

        if (PushedPreviewLauncher.isRealWorkspaceDir(report.workspace)) {
            final LinearLayout previewBox = new LinearLayout(this);
            previewBox.setOrientation(LinearLayout.VERTICAL);
            previewBox.setVisibility(View.GONE);
            LinearLayout.LayoutParams pblp = new LinearLayout.LayoutParams(-1, -2);
            pblp.topMargin = dp(8);
            content.addView(previewBox, pblp);

            final String wsNorm = ProjectRoomClient.normalizeWorkspaceDir(report.workspace);
            final java.util.function.Consumer<java.util.List<ExoMobileFilesClient.PushedPreviewItem>> bindPreviewSlot = items -> {
                previewBox.removeAllViews();
                if (items == null || items.isEmpty()) {
                    previewBox.setVisibility(View.GONE);
                    return;
                }
                previewBox.setVisibility(View.VISIBLE);
                ExoMobileFilesClient.PushedPreviewItem latestPv = PushedPreviewLauncher.pickLatestItem(items);
                Button btnOpenPv = styledBtn("查看推送成品（" + items.size() + "）· " + latestPv.displayTitle(), true);
                btnOpenPv.setOnClickListener(v -> PushedPreviewLauncher.openPushedPreview(this, latestPv, theme));
                previewBox.addView(btnOpenPv, new LinearLayout.LayoutParams(-1, -2));
                if (items.size() > 1) {
                    LinearLayout stripWrap = new LinearLayout(this);
                    stripWrap.setOrientation(LinearLayout.VERTICAL);
                    LinearLayout.LayoutParams swlp = new LinearLayout.LayoutParams(-1, -2);
                    swlp.topMargin = dp(6);
                    PushedPreviewLauncher.bindInlinePreviewStrip(stripWrap, items, theme, null);
                    previewBox.addView(stripWrap, swlp);
                }
            };
            java.util.List<ExoMobileFilesClient.PushedPreviewItem> cachedPv = workspacePreviewsCache.get(wsNorm);
            if (cachedPv != null && !cachedPv.isEmpty()) {
                bindPreviewSlot.accept(cachedPv);
            }
            AppExecutors.runIo(() -> {
                ExoMobileFilesClient.PushedPreviewsResult res =
                        ExoMobileFilesClient.fetchPushedPreviews(getApplicationContext(), host, report.workspace, 8);
                if (res.ok) {
                    workspacePreviewsCache.put(wsNorm, res.items);
                    runOnUiThread(() -> {
                        if (!isFinishing() && !isDestroyed()) {
                            bindPreviewSlot.accept(res.items);
                        }
                    });
                }
            });
        }
        boolean developerMode = ConfigManager.isDeveloperModeEnabled(this);
        if(developerMode && report.update!=null) {
            PairedUpdate.Manifest update=report.update;
            TextView info=text(update.summary()+"\n"+(update.newer()?"来源和清单核对后下载，安装须由你在手机上确认。":update.installedLabel()),15);
            info.setTypeface(null,android.graphics.Typeface.BOLD);
            info.setPadding(0,dp(12),0,0);
            content.addView(info);
            if(update.newer()) {
                Button download=styledBtn("下载并校验 v"+update.name, true);
                download.setOnClickListener(v->{
                    if(!ConfigManager.isDeveloperModeEnabled(this)) return;
                    if(!sameComputer(host) || original(host,action)==null) {explain("原电脑或汇报已变化，请重新核对。");return;}
                    PairedUpdate.show(this,host,update);
                });
                content.addView(download);
            }
        }
        final Dialog[] detailRef = new Dialog[1];
        if (link.available()) {
            Button openDiscussion = styledBtn("查看关联讨论", false);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(-1, -2);
            dlp.topMargin = dp(8);
            openDiscussion.setLayoutParams(dlp);
            openDiscussion.setOnClickListener(v -> {
                if (!sameComputer(host)) {
                    explain("当前电脑已切换。");
                    return;
                }
                if (detailRef[0] != null && detailRef[0].isShowing()) {
                    detailRef[0].dismiss();
                }
                startActivity(MainActivity.createOpenRoomIntent(this, link.roomId, link.roomTitle));
                finish();
            });
            content.addView(openDiscussion);
        }
        pane.addView(content);
        LinearLayout paneWrap = new LinearLayout(this);
        paneWrap.setOrientation(LinearLayout.VERTICAL);
        paneWrap.addView(pane, new LinearLayout.LayoutParams(-1, dp(320)));
        ThemedDialogBuilder builder=createThemedDialog()
                .setTitle(report.title).setView(paneWrap).setNegativeButton("返回列表",null);
        if(developerMode && report.update==null)builder.setNeutralButton("检查更新",(d,w) -> {
            if(!ConfigManager.isDeveloperModeEnabled(this)) return;
            if(sameComputer(host))PairedUpdate.show(this,host,null);
            else explain("当前电脑已切换。");
        });
        RemoteCodexChat.Target target=new RemoteCodexChat.Target(report.hostId,report.session,report.workspace,report.title);
        if(target.ready()) {
            builder.setPositiveButton("回到原会话",(d,w) -> {
                if(sameComputer(host)) {
                    startActivity(MainActivity.createOpenDirectSessionIntent(this, target));
                    finish();
                }
            });
        }
        Dialog detail=builder.show();
        detailRef[0] = detail;
        openDialog=detail;
        visibleReport=action;
        detail.setOnDismissListener(d -> {
            if(openDialog==detail)openDialog=null;
            if(visibleReport.equals(action))visibleReport="";
            if(!isFinishing() && !isDestroyed())display();
        });
        bodyBox.post(() -> {
            if (!detail.isShowing() || isFinishing() || isDestroyed() || !sameComputer(host)
                    || !bodyBox.isAttachedToWindow() || bodyBox.getWindowVisibility()!=View.VISIBLE) return;
            getWindow().getDecorView().post(() -> {
                if(!detail.isShowing() || !bodyBox.isShown() || !sameComputer(host)) return;
                markOpened(host,report);
            });
        });
    }

    private void markOpened(ExoHostProfileStore.HostProfile host,DesktopReports.Report report) {
            DesktopReportActivity activity=this;
            android.content.Context app=getApplicationContext();
            new Thread(() -> {
                if (DesktopReports.opened(app,host,report)) ExoStreamHub.flushReportOpens(host.hostId,host.keyId);
                else activity.runOnUiThread(() -> {
                    if(!activity.isFinishing() && !activity.isDestroyed())
                        Toast.makeText(activity,"本次打开尚未记录，请稍后再试。",Toast.LENGTH_SHORT).show();
                });
            },"sm-opened-report").start();
    }
}
