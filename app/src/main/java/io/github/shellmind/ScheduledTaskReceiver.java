package io.github.shellmind;

import android.Manifest;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.TimeZone;

/**
 * 定时任务触发与开机自动重载广播接收器 (ScheduledTaskReceiver)：
 * 1. 处理 {@link TaskSchedulerEngine#ACTION_FIRE_TASK}：发出高可读中文通知（BigTextStyle），
 *    若任务类型为「重要通知/进度简报」({@link TaskSchedulerEngine.TaskType#NOTIF_BRIEF})，
 *    自动从 {@link NotificationVaultDb} 汇总近期重要未读消息、快递取件码、取餐码、行程与账单消费一并呈现；
 *    随后自动续期循环任务或停用已完成单次任务。
 * 2. 处理 {@link Intent#ACTION_BOOT_COMPLETED} / {@link Intent#ACTION_MY_PACKAGE_REPLACED} /
 *    时间与时区变更广播：开机后自动重载全部活跃定时任务到 {@link android.app.AlarmManager}。
 */
public class ScheduledTaskReceiver extends BroadcastReceiver {

    public static final String CHANNEL_ID = "sm_scheduled_tasks";
    public static final String CHANNEL_NAME = "定时提醒与智能简报";

    public static final class FiredNotificationPayload {
        public final int notificationId;
        public final String title;
        public final String shortText;
        public final String bigText;

        public FiredNotificationPayload(int notificationId, String title, String shortText, String bigText) {
            this.notificationId = notificationId;
            this.title = title != null ? title : "";
            this.shortText = shortText != null ? shortText : "";
            this.bigText = bigText != null ? bigText : "";
        }
    }

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null) return;
        String action = intent.getAction();
        if (action == null) return;

        if (Intent.ACTION_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_LOCKED_BOOT_COMPLETED.equals(action)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(action)
                || Intent.ACTION_TIME_CHANGED.equals(action)
                || Intent.ACTION_TIMEZONE_CHANGED.equals(action)) {
            // 开机/包更新后仅被动清空过期的自动恢复失败缓存，绝不主动开启无线调试
            SelfAdbReviver.invalidateAutoResumeFailureCache(action);
            int reloaded = TaskSchedulerEngine.rescheduleAllActiveTasks(context);
            SelfDiagnostics.log("SCHEDULER", "receiver action=" + action + " reloaded=" + reloaded);
            return;
        }

        if (TaskSchedulerEngine.ACTION_FIRE_TASK.equals(action)) {
            String taskId = intent.getStringExtra(TaskSchedulerEngine.EXTRA_TASK_ID);
            if (taskId == null || taskId.trim().isEmpty()) return;
            handleTaskFire(context, taskId.trim());
        }
    }

    private void handleTaskFire(Context ctx, String taskId) {
        long now = System.currentTimeMillis();
        TaskSchedulerEngine.ScheduledTask task = TaskSchedulerEngine.getTaskById(ctx, taskId);
        if (task == null || !task.enabled) {
            return;
        }

        NotificationVaultDb vault = NotificationVaultDb.getInstance(ctx);
        FiredNotificationPayload payload = buildFiredNotificationPayload(task, vault, now, TimeZone.getDefault());
        postTaskNotification(ctx, payload, task.id);

        TaskSchedulerEngine.ScheduledTask nextState =
                TaskSchedulerEngine.markTaskFiredAndReschedule(ctx, task.id, now);

        if (ConfigManager.isPartEnabled(ctx, "dual-memory")) {
            DualMemoryVault.enqueuePulse("定时任务已触发：" + task.title);
        }
        SelfDiagnostics.log("SCHEDULER", "fired id=" + task.id
                + " title=" + task.title
                + " nextEnabled=" + (nextState != null && nextState.enabled));
    }

    /**
     * 纯静态构造定时任务触发时的中文通知标题与展开详情（可直接纯 JVM 单测）。
     */
    public static FiredNotificationPayload buildFiredNotificationPayload(
            TaskSchedulerEngine.ScheduledTask task,
            NotificationVaultDb vault,
            long nowMs,
            TimeZone tz
    ) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        int notifId = 62000 + (Math.abs(task.id.hashCode()) % 10000);

        if (task.taskType == TaskSchedulerEngine.TaskType.NOTIF_BRIEF) {
            long since24h = now - 24L * 3600L * 1000L;
            String brief = vault != null
                    ? vault.buildHumanBriefText(since24h, now)
                    : "近 24 小时暂无待处理的重要通知、取件码或行程提醒。";
            String title = task.title.isEmpty() ? "ShellMind 重要通知简报" : task.title;
            String firstLine = firstNonEmptyLine(brief);
            return new FiredNotificationPayload(notifId, title, firstLine, brief);
        }

        String prefix = task.taskType == TaskSchedulerEngine.TaskType.CALENDAR_EVENT
                ? "日程提醒："
                : "定时提醒：";
        String title = prefix + task.title;
        StringBuilder body = new StringBuilder();
        body.append("计划时间：").append(TaskSchedulerEngine.formatReadableTime(now, tz));
        if (task.repeatRule != TaskSchedulerEngine.RepeatRule.ONCE) {
            body.append("（").append(task.repeatRule.label).append("循环）");
        }
        if (task.syncToCalendar && task.calendarEventId > 0L) {
            body.append("\n已同步至系统日历（事件 #").append(task.calendarEventId).append("）");
        }
        if (!task.rawExpression.isEmpty() && !task.rawExpression.equals(task.title)) {
            body.append("\n原指令：").append(task.rawExpression);
        }
        String big = body.toString();
        return new FiredNotificationPayload(notifId, title, firstNonEmptyLine(big), big);
    }

    private static String firstNonEmptyLine(String text) {
        if (text == null || text.trim().isEmpty()) return "";
        for (String line : text.split("\\r?\\n")) {
            String clean = line.trim();
            if (!clean.isEmpty()) {
                return clean.length() > 72 ? clean.substring(0, 71) + "…" : clean;
            }
        }
        return "";
    }

    private static void postTaskNotification(Context ctx, FiredNotificationPayload payload, String taskId) {
        if (ctx == null || payload == null) return;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    return;
                }
            } catch (Throwable ignored) {
                return;
            }
        }
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel ch = new NotificationChannel(
                        CHANNEL_ID, CHANNEL_NAME, NotificationManager.IMPORTANCE_HIGH);
                ch.setDescription("ShellMind 定时提醒、循环任务与每日重要通知简报");
                nm.createNotificationChannel(ch);
            }

            Intent openIntent = new Intent(app, MainActivity.class);
            openIntent.setAction("io.github.shellmind.ACTION_OPEN_TAB");
            openIntent.putExtra("tab", "chat");
            openIntent.putExtra("scheduled_task_id", taskId);
            openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                    | Intent.FLAG_ACTIVITY_SINGLE_TOP
                    | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            int flags = PendingIntent.FLAG_UPDATE_CURRENT
                    | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
            PendingIntent pi = PendingIntent.getActivity(app, payload.notificationId, openIntent, flags);

            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(app, CHANNEL_ID)
                    : new Notification.Builder(app);
            builder.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(payload.title)
                    .setContentText(payload.shortText)
                    .setStyle(new Notification.BigTextStyle().bigText(payload.bigText))
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                builder.setPriority(Notification.PRIORITY_HIGH);
            }
            nm.notify(payload.notificationId, builder.build());
        } catch (Throwable ignored) {}
    }
}
