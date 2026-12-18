package io.github.shellmind;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Build;

import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/**
 * Android 原生任务进度通知与桌面已批审批静默撤回协调器 (ExoNotificationSync)：
 * 1. 使用低打扰静音渠道（sm_task_progress, IMPORTANCE_LOW）+ setProgress + setOngoing(true)
 *    展示桌面/手机长任务实时步骤进度条，任务完成后自动撤回或转为可划掉的完成摘要；
 * 2. 结合桌面 /api/exoskeleton/mobile/status 返回的 recentlyResolvedApprovals 与当前活跃 questions 差集，
 *    自动静默撤回手机通知栏中残留的审批提醒，杜绝桌面已拍板但手机仍挂着旧提醒。
 * 纯 Android Framework 实现，零第三方依赖，核心差集与 ID 判定可纯 JVM 单测。
 */
public final class ExoNotificationSync {

    public static final String CHANNEL_TASK_PROGRESS = "sm_task_progress";
    public static final String CHANNEL_TASK_DONE = "shellmind_exo_replies";
    public static final String DEFAULT_TASK_KEY = "active_exo_task";

    private ExoNotificationSync() {}

    /**
     * 与 CommandCoordinator 审批通知保持 100% 一致的通知 ID 映射，确保静默撤回精准命中。
     */
    public static int approvalNotifId(String questionId) {
        String clean = questionId != null ? questionId.trim() : "";
        int code = (!clean.isEmpty() ? Math.abs(clean.hashCode()) : 1) & 0x0fffffff;
        return 42000 + (code % 10000);
    }

    public static int taskProgressNotifId(String taskKey) {
        String clean = (taskKey != null && !taskKey.trim().isEmpty()) ? taskKey.trim() : DEFAULT_TASK_KEY;
        int code = Math.abs(clean.hashCode()) & 0x0fffffff;
        return 52000 + (code % 10000);
    }

    /**
     * 纯函数计算应当立即静默撤回的审批 ID 集合：
     * = 桌面明确回报的 recentlyResolvedApprovals ∪ (手机本地仍在挂起的旧审批 ID - 桌面当前仍活跃的 questions ID)。
     */
    public static Set<String> computeResolvedApprovalIds(
            Collection<String> locallyActiveIds,
            Collection<String> serverActiveQuestionIds,
            Collection<String> serverRecentlyResolvedIds
    ) {
        Set<String> resolved = new LinkedHashSet<>();
        if (serverRecentlyResolvedIds != null) {
            for (String id : serverRecentlyResolvedIds) {
                String clean = id != null ? id.trim() : "";
                if (!clean.isEmpty()) resolved.add(clean);
            }
        }
        Set<String> activeOnServer = new LinkedHashSet<>();
        if (serverActiveQuestionIds != null) {
            for (String id : serverActiveQuestionIds) {
                String clean = id != null ? id.trim() : "";
                if (!clean.isEmpty()) activeOnServer.add(clean);
            }
        }
        if (locallyActiveIds != null) {
            for (String localId : locallyActiveIds) {
                String clean = localId != null ? localId.trim() : "";
                if (!clean.isEmpty() && !activeOnServer.contains(clean)) {
                    resolved.add(clean);
                }
            }
        }
        return Collections.unmodifiableSet(resolved);
    }

    /**
     * 对齐桌面审批真值：自动撤回所有已在桌面拍板或消失的手机通知，并返回需同步从首页收起的 questionId 集合。
     */
    public static Set<String> reconcileDesktopApprovals(
            Context ctx,
            Collection<String> locallyActiveIds,
            List<ExoRemoteClient.EngineQuestion> serverActiveQuestions,
            List<String> serverRecentlyResolvedIds
    ) {
        Set<String> serverActiveIds = new LinkedHashSet<>();
        if (serverActiveQuestions != null) {
            for (ExoRemoteClient.EngineQuestion q : serverActiveQuestions) {
                if (q != null && !q.questionId.isEmpty()) {
                    serverActiveIds.add(q.questionId);
                }
            }
        }
        Set<String> toCancel = computeResolvedApprovalIds(
                locallyActiveIds, serverActiveIds, serverRecentlyResolvedIds);
        if (ctx != null && !toCancel.isEmpty()) {
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            for (String qid : toCancel) {
                cancelApprovalNotification(app, qid);
                try {
                    CommandCoordinator.dismissApprovalAlert(app, qid, true);
                } catch (Throwable ignored) {}
            }
        }
        return toCancel;
    }

    public static void cancelApprovalNotification(Context ctx, String questionId) {
        if (ctx == null || questionId == null || questionId.trim().isEmpty()) return;
        try {
            NotificationManager nm = (NotificationManager)
                    ctx.getApplicationContext().getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                nm.cancel(approvalNotifId(questionId));
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 在低打扰静音渠道（sm_task_progress）展示持续任务步骤进度条。
     */
    public static void showTaskProgress(
            Context ctx,
            String taskKey,
            String title,
            String detail,
            int max,
            int current,
            boolean indeterminate
    ) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (!hasPostNotificationPermission(app)) return;
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            ensureTaskProgressChannel(nm);

            String cleanTitle = MonoIcons.stripColorEmoji(title != null ? title : "").trim();
            if (cleanTitle.isEmpty()) cleanTitle = "正在处理任务";
            String cleanDetail = MonoIcons.stripColorEmoji(detail != null ? detail : "").trim();
            if (cleanDetail.isEmpty()) cleanDetail = "进行中，完成后会自动同步结果";

            int safeMax = Math.max(0, max);
            int safeCur = safeMax > 0 ? Math.max(0, Math.min(safeMax, current)) : 0;
            boolean effectiveIndeterminate = indeterminate || safeMax <= 0;

            PendingIntent pi = buildOpenChatPendingIntent(app, taskKey);
            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(app, CHANNEL_TASK_PROGRESS)
                    : new Notification.Builder(app);
            builder.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(cleanTitle)
                    .setContentText(cleanDetail)
                    .setOngoing(true)
                    .setOnlyAlertOnce(true)
                    .setProgress(safeMax, safeCur, effectiveIndeterminate)
                    .setContentIntent(pi);
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) {
                builder.setPriority(Notification.PRIORITY_LOW);
            }
            nm.notify(taskProgressNotifId(taskKey), builder.build());
        } catch (Throwable ignored) {}
    }

    /**
     * 结束持续任务进度条：立即撤回常驻进度通知，并按需发送可滑动消除的完成摘要。
     */
    public static void completeTaskProgress(
            Context ctx,
            String taskKey,
            boolean showCompletionSummary,
            String summaryTitle,
            String summaryDetail
    ) {
        if (ctx == null) return;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        try {
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm == null) return;
            nm.cancel(taskProgressNotifId(taskKey));

            if (!showCompletionSummary || !hasPostNotificationPermission(app)) {
                return;
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                NotificationChannel doneCh = new NotificationChannel(
                        CHANNEL_TASK_DONE,
                        "电脑端协同结果提醒",
                        NotificationManager.IMPORTANCE_DEFAULT);
                doneCh.setDescription("长任务完成或需要查看结果时发出提醒");
                nm.createNotificationChannel(doneCh);
            }
            String cleanTitle = MonoIcons.stripColorEmoji(summaryTitle != null ? summaryTitle : "").trim();
            if (cleanTitle.isEmpty()) cleanTitle = "任务已完成";
            String cleanBody = MonoIcons.stripColorEmoji(summaryDetail != null ? summaryDetail : "").trim();
            if (cleanBody.length() > 140) cleanBody = cleanBody.substring(0, 140) + "…";
            if (cleanBody.isEmpty()) cleanBody = "点此返回 ShellMind 查看结果";

            PendingIntent pi = buildOpenChatPendingIntent(app, "done:" + taskKey);
            Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                    ? new Notification.Builder(app, CHANNEL_TASK_DONE)
                    : new Notification.Builder(app);
            builder.setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(cleanTitle)
                    .setContentText(cleanBody)
                    .setStyle(new Notification.BigTextStyle().bigText(cleanBody))
                    .setOngoing(false)
                    .setAutoCancel(true)
                    .setContentIntent(pi);
            nm.notify(taskProgressNotifId(taskKey) + 1, builder.build());
        } catch (Throwable ignored) {}
    }

    public static void cancelTaskProgress(Context ctx, String taskKey) {
        completeTaskProgress(ctx, taskKey, false, "", "");
    }

    private static void ensureTaskProgressChannel(NotificationManager nm) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            NotificationChannel ch = new NotificationChannel(
                    CHANNEL_TASK_PROGRESS,
                    "任务执行进度",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("任务在手机或电脑端执行过程中安静显示步骤进度条，不响铃不打扰");
            ch.setSound(null, null);
            ch.enableVibration(false);
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        }
    }

    private static boolean hasPostNotificationPermission(Context app) {
        if (app == null) return false;
        if (Build.VERSION.SDK_INT >= 33) {
            try {
                return app.checkSelfPermission(android.Manifest.permission.POST_NOTIFICATIONS)
                        == PackageManager.PERMISSION_GRANTED;
            } catch (Throwable ignored) {
                return false;
            }
        }
        return true;
    }

    private static PendingIntent buildOpenChatPendingIntent(Context app, String key) {
        Intent intent = new Intent(app, MainActivity.class);
        intent.setAction("io.github.shellmind.ACTION_OPEN_TAB");
        intent.putExtra("tab", "chat");
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                | Intent.FLAG_ACTIVITY_SINGLE_TOP
                | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        int reqCode = Math.abs((key != null ? key : DEFAULT_TASK_KEY).hashCode()) & 0x0fffffff;
        return PendingIntent.getActivity(app, reqCode, intent, flags);
    }
}
