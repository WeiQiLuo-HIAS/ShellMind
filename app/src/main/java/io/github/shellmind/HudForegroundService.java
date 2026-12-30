package io.github.shellmind;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.os.Build;
import android.os.IBinder;

/**
 * 极轻量悬浮球保活与 Android 15 麦克风前台保权服务：
 * 配合 0ms 透明跳板 VoiceTriggerActivity 升级为 FOREGROUND_SERVICE_TYPE_MICROPHONE，
 * 确保在其他应用/桌面之上点击悬浮球时，Android 15 AudioFlinger 100% 放行麦克风收音。
 */
public class HudForegroundService extends Service {

    private static final String CHANNEL_ID = "sm_hud_channel";
    private static final int NOTIF_ID = 2048;
    private static volatile boolean micActive = false;
    private static volatile boolean serviceRunning = false;

    public static void ensureStarted(Context ctx) {
        ensureStarted(ctx, false);
    }

    public static void ensureStarted(Context ctx, boolean promoteMic) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (AutoStealthGuard.isTrueStealthActive(app)) {
            stopQuietly(app);
            return;
        }
        if (promoteMic) micActive = true;
        try {
            Intent i = new Intent(app, HudForegroundService.class);
            i.putExtra("promote_mic", promoteMic || micActive);
            if (serviceRunning) {
                app.startService(i);
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                app.startForegroundService(i);
            } else {
                app.startService(i);
            }
        } catch (Throwable e) {
            SelfDiagnostics.log("FGS", "startForegroundService err: " + e.getMessage());
        }
    }

    public static void demoteMicQuietly(Context ctx) {
        boolean wasMic = micActive;
        micActive = false;
        // 仅对已运行中的麦克风前台服务通过普通 startService 降级，确保零前台服务超时竞态
        if (ctx == null || !wasMic || !serviceRunning) {
            return;
        }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (AutoStealthGuard.isTrueStealthActive(app)) {
            stopQuietly(app);
            return;
        }
        try {
            Intent i = new Intent(app, HudForegroundService.class);
            i.putExtra("demote_mic", true);
            app.startService(i);
        } catch (Throwable ignored) {}
    }

    public static void stopQuietly(Context ctx) {
        micActive = false;
        serviceRunning = false;
        if (ctx == null) return;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        try {
            app.stopService(new Intent(app, HudForegroundService.class));
        } catch (Throwable ignored) {}
    }

    @Override
    public void onCreate() {
        super.onCreate();
        serviceRunning = true;
        promoteForeground(micActive);
    }

    @Override
    public void onDestroy() {
        serviceRunning = false;
        micActive = false;
        super.onDestroy();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        boolean demote = intent != null && intent.getBooleanExtra("demote_mic", false);
        boolean wantMic = intent != null && intent.getBooleanExtra("promote_mic", false);
        if (demote) {
            micActive = false;
        } else if (wantMic) {
            micActive = true;
        }
        promoteForeground(micActive);
        return START_STICKY;
    }

    private void promoteForeground(boolean wantMic) {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, "ShellMind 悬浮球", NotificationManager.IMPORTANCE_LOW);
                ch.setSound(null, null);
                ch.enableVibration(false);
                nm.createNotificationChannel(ch);
            }

            Intent voiceIntent = new Intent(this, VoiceTriggerActivity.class);
            voiceIntent.setAction("io.github.shellmind.ACTION_VOICE_TRIGGER");
            PendingIntent piVoice = PendingIntent.getActivity(
                    this, 1, voiceIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Intent shieldIntent = new Intent(this, VoiceTriggerActivity.class);
            shieldIntent.setAction("io.github.shellmind.ACTION_CLEAN_SHIELD");
            PendingIntent piShield = PendingIntent.getActivity(
                    this, 2, shieldIntent, PendingIntent.FLAG_UPDATE_CURRENT | PendingIntent.FLAG_IMMUTABLE);

            Notification.Builder b = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(this, CHANNEL_ID)
                    : new Notification.Builder(this);

            Notification n = b.setSmallIcon(R.drawable.ic_tile_mic)
                    .setContentTitle("ShellMind 悬浮球运行中")
                    .setContentText("轻点直接语音提问，平时零后台打扰")
                    .setContentIntent(piVoice)
                    .setOngoing(true)
                    .addAction(new Notification.Action.Builder(null, "隐私隐身", piShield).build())
                    .build();

            if (Build.VERSION.SDK_INT >= 34) {
                boolean hasMicPerm = checkSelfPermission(Manifest.permission.RECORD_AUDIO)
                        == PackageManager.PERMISSION_GRANTED;
                if (wantMic && hasMicPerm) {
                    try {
                        startForeground(NOTIF_ID, n,
                                ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE
                                        | ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
                        SelfDiagnostics.log("FGS", "Promoted FGS with MICROPHONE|SPECIAL_USE");
                        return;
                    } catch (Throwable micErr) {
                        micActive = false;
                        SelfDiagnostics.log("FGS", "Mic FGS fallback to SPECIAL_USE: " + micErr.getMessage());
                    }
                }
                startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            } else {
                startForeground(NOTIF_ID, n);
            }
        } catch (Throwable e) {
            micActive = false;
            SelfDiagnostics.log("FGS", "promoteForeground err: " + e.getMessage());
            stopSelf();
        }
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }
}
