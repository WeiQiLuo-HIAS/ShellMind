package io.github.shellmind;

import android.Manifest;
import android.app.AlarmManager;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.CalendarContract;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicLong;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 自然语言定时任务、循环提醒与系统日历闭环引擎 (TaskSchedulerEngine)：
 * 1. 纯 Java 中文自然语言解析，支持单次/每日/工作日/每周/每月/固定间隔与相对时间表达：
 *    - 「每天早上 8 点给我发一份重要通知简报」
 *    - 「每周五下午 5 点提醒我交周报」
 *    - 「30 分钟后提醒我关火」
 *    - 「明天下午 3 点开组会写入日历」
 * 2. 纯 Java JSON 持久化（scheduled_tasks.json），支持自定义存储文件便于纯 JVM 单测；
 * 3. 通过 {@link AlarmManager} 自动设定精确/节能降级闹钟，并支持开机重启后自动重算重载；
 * 4. 可选写入 Android 系统日历 {@link CalendarContract.Events}（带 RFC 5545 RRULE 循环规则与免权限 Intent 兜底）。
 */
public final class TaskSchedulerEngine {

    public static final String ACTION_FIRE_TASK = "io.github.shellmind.ACTION_SCHEDULED_TASK_FIRE";
    public static final String EXTRA_TASK_ID = "task_id";
    public static final String TASKS_FILE = "scheduled_tasks.json";
    public static final long MISSED_ONCE_GRACE_MS = 10L * 60L * 1000L;

    private static final AtomicLong ID_SEQ = new AtomicLong(1L);

    public enum TaskType {
        REMINDER("reminder", "定时提醒"),
        NOTIF_BRIEF("notif_brief", "重要通知简报"),
        CALENDAR_EVENT("calendar_event", "日历日程");

        public final String key;
        public final String label;

        TaskType(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public static TaskType fromKey(String key) {
            if (key == null) return REMINDER;
            String clean = key.trim().toLowerCase(Locale.ROOT);
            for (TaskType t : values()) {
                if (t.key.equals(clean)) return t;
            }
            return REMINDER;
        }
    }

    public enum RepeatRule {
        ONCE("once", "单次"),
        DAILY("daily", "每天"),
        WORKDAYS("workdays", "每个工作日"),
        WEEKLY("weekly", "每周"),
        MONTHLY("monthly", "每月"),
        INTERVAL_MS("interval", "定时间隔");

        public final String key;
        public final String label;

        RepeatRule(String key, String label) {
            this.key = key;
            this.label = label;
        }

        public static RepeatRule fromKey(String key) {
            if (key == null) return ONCE;
            String clean = key.trim().toLowerCase(Locale.ROOT);
            for (RepeatRule r : values()) {
                if (r.key.equals(clean)) return r;
            }
            return ONCE;
        }
    }

    public static final class ScheduledTask {
        public final String id;
        public final String title;
        public final String rawExpression;
        public final TaskType taskType;
        public final RepeatRule repeatRule;
        public final int hour;
        public final int minute;
        public final int dayOfWeek; // Calendar.SUNDAY..Calendar.SATURDAY (0 if unset)
        public final int dayOfMonth; // 1..31 (0 if unset)
        public final long intervalMs;
        public final long nextTriggerAt;
        public final int durationMinutes;
        public final boolean syncToCalendar;
        public final long calendarEventId;
        public final boolean enabled;
        public final long createdAt;
        public final long lastFiredAt;

        public ScheduledTask(
                String id,
                String title,
                String rawExpression,
                TaskType taskType,
                RepeatRule repeatRule,
                int hour,
                int minute,
                int dayOfWeek,
                int dayOfMonth,
                long intervalMs,
                long nextTriggerAt,
                int durationMinutes,
                boolean syncToCalendar,
                long calendarEventId,
                boolean enabled,
                long createdAt,
                long lastFiredAt
        ) {
            this.id = (id != null && !id.trim().isEmpty()) ? id.trim() : nextTaskId();
            this.title = (title != null && !title.trim().isEmpty()) ? title.trim() : "定时提醒";
            this.rawExpression = rawExpression != null ? rawExpression.trim() : "";
            this.taskType = taskType != null ? taskType : TaskType.REMINDER;
            this.repeatRule = repeatRule != null ? repeatRule : RepeatRule.ONCE;
            this.hour = hour;
            this.minute = minute;
            this.dayOfWeek = dayOfWeek;
            this.dayOfMonth = dayOfMonth;
            this.intervalMs = Math.max(0L, intervalMs);
            this.nextTriggerAt = nextTriggerAt;
            this.durationMinutes = durationMinutes > 0 ? durationMinutes : 60;
            this.syncToCalendar = syncToCalendar;
            this.calendarEventId = calendarEventId;
            this.enabled = enabled;
            this.createdAt = createdAt > 0L ? createdAt : System.currentTimeMillis();
            this.lastFiredAt = Math.max(0L, lastFiredAt);
        }

        public ScheduledTask withScheduleState(long newNextTriggerAt, boolean newEnabled, long newLastFiredAt) {
            return new ScheduledTask(
                    id, title, rawExpression, taskType, repeatRule, hour, minute, dayOfWeek,
                    dayOfMonth, intervalMs, newNextTriggerAt, durationMinutes, syncToCalendar,
                    calendarEventId, newEnabled, createdAt, newLastFiredAt);
        }

        public ScheduledTask withCalendarEventId(long newEventId) {
            return new ScheduledTask(
                    id, title, rawExpression, taskType, repeatRule, hour, minute, dayOfWeek,
                    dayOfMonth, intervalMs, nextTriggerAt, durationMinutes, syncToCalendar,
                    newEventId, enabled, createdAt, lastFiredAt);
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("id", id);
                o.put("title", title);
                o.put("rawExpression", rawExpression);
                o.put("taskType", taskType.key);
                o.put("repeatRule", repeatRule.key);
                o.put("hour", hour);
                o.put("minute", minute);
                o.put("dayOfWeek", dayOfWeek);
                o.put("dayOfMonth", dayOfMonth);
                o.put("intervalMs", intervalMs);
                o.put("nextTriggerAt", nextTriggerAt);
                o.put("durationMinutes", durationMinutes);
                o.put("syncToCalendar", syncToCalendar);
                o.put("calendarEventId", calendarEventId);
                o.put("enabled", enabled);
                o.put("createdAt", createdAt);
                o.put("lastFiredAt", lastFiredAt);
            } catch (Throwable ignored) {}
            return o;
        }

        public static ScheduledTask fromJson(JSONObject o) {
            if (o == null) return null;
            return new ScheduledTask(
                    o.optString("id", ""),
                    o.optString("title", "定时提醒"),
                    o.optString("rawExpression", ""),
                    TaskType.fromKey(o.optString("taskType", "reminder")),
                    RepeatRule.fromKey(o.optString("repeatRule", "once")),
                    o.optInt("hour", 9),
                    o.optInt("minute", 0),
                    o.optInt("dayOfWeek", 0),
                    o.optInt("dayOfMonth", 0),
                    o.optLong("intervalMs", 0L),
                    o.optLong("nextTriggerAt", 0L),
                    o.optInt("durationMinutes", 60),
                    o.optBoolean("syncToCalendar", false),
                    o.optLong("calendarEventId", -1L),
                    o.optBoolean("enabled", true),
                    o.optLong("createdAt", 0L),
                    o.optLong("lastFiredAt", 0L)
            );
        }
    }

    /**
     * 纯 Java 系统日历事件字段描述（可在纯 JVM 单元测试里无损断言，真机一键转 ContentValues）。
     */
    public static final class CalendarEventSpec {
        public final String title;
        public final String description;
        public final long dtStart;
        public final long dtEnd;
        public final int durationMinutes;
        public final String timeZoneId;
        public final String rrule;
        public final boolean hasAlarm;
        public final int reminderMinutes;

        public CalendarEventSpec(
                String title,
                String description,
                long dtStart,
                long dtEnd,
                int durationMinutes,
                String timeZoneId,
                String rrule,
                boolean hasAlarm,
                int reminderMinutes
        ) {
            this.title = title != null ? title : "";
            this.description = description != null ? description : "";
            this.dtStart = dtStart;
            this.dtEnd = dtEnd;
            this.durationMinutes = durationMinutes > 0 ? durationMinutes : 60;
            this.timeZoneId = (timeZoneId != null && !timeZoneId.isEmpty())
                    ? timeZoneId
                    : TimeZone.getDefault().getID();
            this.rrule = rrule != null ? rrule : "";
            this.hasAlarm = hasAlarm;
            this.reminderMinutes = Math.max(0, reminderMinutes);
        }

        public ContentValues toContentValues(long calendarId) {
            ContentValues cv = new ContentValues();
            cv.put(CalendarContract.Events.CALENDAR_ID, calendarId);
            cv.put(CalendarContract.Events.TITLE, title);
            cv.put(CalendarContract.Events.DESCRIPTION, description);
            cv.put(CalendarContract.Events.DTSTART, dtStart);
            cv.put(CalendarContract.Events.EVENT_TIMEZONE, timeZoneId);
            cv.put(CalendarContract.Events.HAS_ALARM, hasAlarm ? 1 : 0);
            if (!rrule.isEmpty()) {
                // Android CalendarProvider 规范：含 RRULE 的循环事件使用 DURATION 而非 DTEND
                cv.put(CalendarContract.Events.RRULE, rrule);
                cv.put(CalendarContract.Events.DURATION, "PT" + durationMinutes + "M");
            } else {
                cv.put(CalendarContract.Events.DTEND, dtEnd);
            }
            return cv;
        }
    }

    public static final class CalendarSyncResult {
        public final boolean synced;
        public final long eventId;
        public final String message;

        public CalendarSyncResult(boolean synced, long eventId, String message) {
            this.synced = synced;
            this.eventId = eventId;
            this.message = message != null ? message : "";
        }
    }

    public static final class ScheduleResult {
        public final boolean ok;
        public final ScheduledTask task;
        public final boolean alarmScheduled;
        public final boolean exactAlarm;
        public final boolean calendarSynced;
        public final long calendarEventId;
        public final String message;

        public ScheduleResult(
                boolean ok,
                ScheduledTask task,
                boolean alarmScheduled,
                boolean exactAlarm,
                boolean calendarSynced,
                long calendarEventId,
                String message
        ) {
            this.ok = ok;
            this.task = task;
            this.alarmScheduled = alarmScheduled;
            this.exactAlarm = exactAlarm;
            this.calendarSynced = calendarSynced;
            this.calendarEventId = calendarEventId;
            this.message = message != null ? message : "";
        }

        public JSONObject toJson() {
            JSONObject o = new JSONObject();
            try {
                o.put("ok", ok);
                if (task != null) o.put("task", task.toJson());
                o.put("alarmScheduled", alarmScheduled);
                o.put("exactAlarm", exactAlarm);
                o.put("calendarSynced", calendarSynced);
                o.put("calendarEventId", calendarEventId);
                o.put("message", message);
            } catch (Throwable ignored) {}
            return o;
        }
    }

    public static final class BootReloadPlan {
        public final List<ScheduledTask> updatedAllTasks;
        public final List<ScheduledTask> toSchedule;
        public final List<ScheduledTask> missedWithinGrace;
        public final int expiredCount;

        public BootReloadPlan(
                List<ScheduledTask> updatedAllTasks,
                List<ScheduledTask> toSchedule,
                List<ScheduledTask> missedWithinGrace,
                int expiredCount
        ) {
            this.updatedAllTasks = updatedAllTasks;
            this.toSchedule = toSchedule;
            this.missedWithinGrace = missedWithinGrace;
            this.expiredCount = expiredCount;
        }
    }

    // ==================== 自然语言时间与周期解析正则 ====================

    private static final Pattern REL_HALF_HOUR = Pattern.compile(
            "(?:半个?小时|半钟头)\\s*(?:后|以后|之后)");
    private static final Pattern REL_ONE_HALF_HOUR = Pattern.compile(
            "([1-9一二两三四五六七八九十])\\s*个半\\s*(?:小时|钟头)\\s*(?:后|以后|之后)");
    private static final Pattern REL_TIME = Pattern.compile(
            "(\\d+|[一二两三四五六七八九十]+)\\s*(?:个)?\\s*(秒钟?|分钟|分|小时|钟头|天)\\s*(?:后|以后|之后)");
    private static final Pattern INTERVAL_PATTERN = Pattern.compile(
            "每隔?\\s*(\\d+|[一二两三四五六七八九十半]+)\\s*(?:个)?\\s*(分钟|分|小时|钟头)");
    private static final Pattern WEEKLY_REPEAT = Pattern.compile(
            "每(?:周|星期|礼拜)\\s*([一二三四五六日天末])");
    private static final Pattern MONTHLY_REPEAT = Pattern.compile(
            "每月\\s*(\\d{1,2}|[一二三]?十[一二三四五六七八九]?|[一二三四五六七八九])\\s*[号日]");
    private static final Pattern DAILY_REPEAT = Pattern.compile("(?:每天|每日|天天)");
    private static final Pattern NEGATED_WORKDAY = Pattern.compile(
            "(?:不是|并非|非|不算|除了?|不要在?|别在|不在)\\s*(?:每个?)?(?:工作日|周一[到至]周五)");
    private static final Pattern WORKDAY_REPEAT = Pattern.compile(
            "(?<!非|是|算|除|别|不)(?:每个?工作日|工作日|周一[到至]周五)");
    private static final Pattern EXPLICIT_REPEAT_CUE = Pattern.compile(
            "(?:每天|每日|天天|每(?:周|星期|礼拜)\\s*[一二三四五六日天末]|每月\\s*(?:\\d{1,2}|[一二三]?十[一二三四五六七八九]?|[一二三四五六七八九])\\s*[号日]|每隔?\\s*(?:\\d+|[一二两三四五六七八九十半]+)\\s*(?:个)?\\s*(?:分钟|分|小时|钟头))");

    private static final Pattern ABS_YMD = Pattern.compile(
            "(20\\d{2})\\s*[-/.年]\\s*(\\d{1,2})\\s*[-/.月]\\s*(\\d{1,2})\\s*[日号]?");
    private static final Pattern ABS_MD = Pattern.compile(
            "(?<!\\d)(\\d{1,2})\\s*月\\s*(\\d{1,2})\\s*[日号]");
    private static final Pattern REL_WEEKDAY = Pattern.compile(
            "(下周|下星期|下礼拜|本周|这周|这星期|周|星期|礼拜)([一二三四五六日天])");

    private static final Pattern PERIOD_PATTERN = Pattern.compile(
            "(凌晨|清晨|早晨|早上|明早|上午|中午|下午|午后|傍晚|晚上|今晚|明晚|夜里|午夜|半夜|早(?=\\s*(?:\\d|[一二两三四五六七八九十]))|晚(?=\\s*(?:\\d|[一二两三四五六七八九十])))");
    private static final Pattern CLOCK_COLON = Pattern.compile(
            "(?<![\\d:])(\\d{1,2})\\s*[:：]\\s*(\\d{2})(?!\\d)");
    private static final Pattern CLOCK_CN = Pattern.compile(
            "(\\d{1,2}|[一二两三四五六七八九十]{1,3})\\s*[点时]\\s*(半|一刻|三刻|\\d{1,2}\\s*分?|[一二三四五]?十[一二三四五六七八九]?\\s*分?|零[一二三四五六七八九]\\s*分?|[一二三四五六七八九]\\s*分)?");

    private static final Pattern DURATION_PATTERN = Pattern.compile(
            "(?:时长|持续|大约|大概|预计)?\\s*(\\d+|[一二两三四五六七八九十半]+)\\s*(?:个)?\\s*(小时|分钟|分)(?!\\s*(?:后|以后|之后))");

    private static final Pattern BRIEF_CUE = Pattern.compile(
            "(?:通知简报|重要通知|未读汇总|消息摘要|通知摘要|每日简报|进度简报|进展简报|信息简报|早报|晚报)");
    private static final Pattern CALENDAR_CUE = Pattern.compile(
            "(?:写入日历|加到日历|同步日历|同步到日历|记到日历|加入日历|添加到日历|加个日历|日历提醒|写入日程|加个日程|创建日程)");

    private TaskSchedulerEngine() {}

    /**
     * 定时防脑补硬守卫：只有当用户原话明确包含周期表达（每天/每日/天天/每周/每星期/每礼拜/工作日/每月/每隔）时
     * 才允许非 {@link RepeatRule#ONCE} 的循环规则；未带周期词的表达（如「早七点提醒我吃药」「明天早上7点叫我」）
     * 一律强制保持单次提醒，绝不静默升级为每日循环。
     */
    static boolean isPositiveWorkdayRepeat(String userUtterance) {
        if (userUtterance == null || userUtterance.trim().isEmpty()) return false;
        String scrubbed = NEGATED_WORKDAY.matcher(userUtterance.trim()).replaceAll(" ");
        return WORKDAY_REPEAT.matcher(scrubbed).find();
    }

    public static boolean hasExplicitRepeatCue(String userUtterance) {
        if (userUtterance == null || userUtterance.trim().isEmpty()) return false;
        String clean = userUtterance.trim();
        return EXPLICIT_REPEAT_CUE.matcher(clean).find() || isPositiveWorkdayRepeat(clean);
    }

    /**
     * 对拟定的循环规则做确定性防脑补收敛：若用户原话无明确周期词，则无论上游给出何种循环规则，均强制降级为 ONCE。
     */
    public static RepeatRule enforceNoHallucinatedRepeat(String userUtterance, RepeatRule proposedRule) {
        if (proposedRule == null || proposedRule == RepeatRule.ONCE) return RepeatRule.ONCE;
        return hasExplicitRepeatCue(userUtterance) ? proposedRule : RepeatRule.ONCE;
    }

    private static String nextTaskId() {
        return "task_" + System.currentTimeMillis() + "_" + ID_SEQ.getAndIncrement();
    }

    // ==================== 1. 中文自然语言解析核心 ====================

    public static ScheduledTask parseNaturalLanguage(String input, long nowMs) {
        return parseNaturalLanguage(input, nowMs, TimeZone.getDefault());
    }

    /**
     * 将中文自然语言定时/循环/日程指令解析为结构化 {@link ScheduledTask}。
     * 无法识别有效时间表达时返回 null。
     */
    public static ScheduledTask parseNaturalLanguage(String input, long nowMs, TimeZone tz) {
        if (input == null || input.trim().isEmpty()) return null;
        String raw = input.trim();
        TimeZone zone = tz != null ? tz : TimeZone.getDefault();
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();

        boolean syncToCalendar = CALENDAR_CUE.matcher(raw).find();
        boolean isBrief = BRIEF_CUE.matcher(raw).find();
        TaskType taskType = isBrief
                ? TaskType.NOTIF_BRIEF
                : (syncToCalendar ? TaskType.CALENDAR_EVENT : TaskType.REMINDER);

        int durationMinutes = parseDurationMinutes(raw);
        String working = raw;

        // 情形 A：固定间隔循环，如「每2小时提醒我喝水」「每30分钟提醒我活动」
        Matcher intervalM = INTERVAL_PATTERN.matcher(raw);
        if (intervalM.find()) {
            String numToken = intervalM.group(1);
            String unit = intervalM.group(2);
            long intervalMs = parseIntervalToMs(numToken, unit);
            if (intervalMs > 0L) {
                long nextAt = now + intervalMs;
                Calendar cal = Calendar.getInstance(zone);
                cal.setTimeInMillis(nextAt);
                String title = cleanTaskTitle(raw.replace(intervalM.group(0), " "), taskType);
                return new ScheduledTask(
                        nextTaskId(), title, raw, taskType, RepeatRule.INTERVAL_MS,
                        cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE),
                        0, 0, intervalMs, nextAt, durationMinutes, syncToCalendar, -1L, true, now, 0L);
            }
        }

        // 情形 B：相对时间单次任务，如「30 分钟后提醒我关火」「半小时后提醒我取快递」「1个半小时后…」
        RelativeMatch rel = matchRelativeOffset(raw);
        if (rel != null) {
            long triggerAt;
            if (rel.daysOffset > 0) {
                Calendar target = Calendar.getInstance(zone);
                target.setTimeInMillis(now);
                target.add(Calendar.DAY_OF_MONTH, rel.daysOffset);
                int[] hm = extractHourMinute(raw);
                if (hm != null) {
                    target.set(Calendar.HOUR_OF_DAY, hm[0]);
                    target.set(Calendar.MINUTE, hm[1]);
                    target.set(Calendar.SECOND, 0);
                    target.set(Calendar.MILLISECOND, 0);
                    if (hm[2] > 0) {
                        target.add(Calendar.DAY_OF_MONTH, hm[2]);
                    }
                }
                triggerAt = target.getTimeInMillis();
            } else {
                triggerAt = now + rel.offsetMs;
            }
            Calendar cal = Calendar.getInstance(zone);
            cal.setTimeInMillis(triggerAt);
            String stripped = raw.replace(rel.matchedText, " ");
            stripped = stripTimePhrases(stripped);
            String title = cleanTaskTitle(stripped, taskType);
            return new ScheduledTask(
                    nextTaskId(), title, raw, taskType, RepeatRule.ONCE,
                    cal.get(Calendar.HOUR_OF_DAY), cal.get(Calendar.MINUTE),
                    0, 0, 0L, triggerAt, durationMinutes, syncToCalendar, -1L, true, now, 0L);
        }

        // 情形 C：循环规则（每周/每月/工作日/每天）或指定日期 + 时刻
        RepeatRule repeatRule = RepeatRule.ONCE;
        int dayOfWeek = 0;
        int dayOfMonth = 0;
        boolean hasDateCue = false;

        Matcher wkM = WEEKLY_REPEAT.matcher(raw);
        Matcher moM = MONTHLY_REPEAT.matcher(raw);
        if (wkM.find()) {
            repeatRule = RepeatRule.WEEKLY;
            dayOfWeek = parseChineseWeekday(wkM.group(1));
            working = working.replace(wkM.group(0), " ");
            hasDateCue = true;
        } else if (moM.find()) {
            repeatRule = RepeatRule.MONTHLY;
            dayOfMonth = Math.max(1, Math.min(31, parseChineseOrArabicInt(moM.group(1), 1)));
            working = working.replace(moM.group(0), " ");
            hasDateCue = true;
        } else if (isPositiveWorkdayRepeat(raw)) {
            repeatRule = RepeatRule.WORKDAYS;
            working = WORKDAY_REPEAT.matcher(working).replaceAll(" ");
            hasDateCue = true;
        } else if (DAILY_REPEAT.matcher(raw).find()) {
            repeatRule = RepeatRule.DAILY;
            working = DAILY_REPEAT.matcher(working).replaceAll(" ");
            hasDateCue = true;
        }
        // 确定性防脑补守卫：无明确周期词一律严保 RepeatRule.ONCE，绝不静默升级成 DAILY
        repeatRule = enforceNoHallucinatedRepeat(raw, repeatRule);

        int[] hm = extractHourMinute(raw);
        boolean hasExplicitTime = hm != null;
        int hour;
        int minute;
        int dayCarry = 0;
        if (hasExplicitTime) {
            hour = hm[0];
            minute = hm[1];
            dayCarry = hm[2];
        } else {
            // 仅给时段未给几点时的合理默认值
            if (raw.contains("今晚") || raw.contains("明晚") || raw.contains("晚上")) {
                hour = 20;
                minute = 0;
            } else if (raw.contains("下午")) {
                hour = 14;
                minute = 0;
            } else if (raw.contains("中午")) {
                hour = 12;
                minute = 0;
            } else {
                hour = 9;
                minute = 0;
            }
        }

        long nextTriggerAt;
        if (repeatRule != RepeatRule.ONCE) {
            ScheduledTask template = new ScheduledTask(
                    "tmp", "tmp", raw, taskType, repeatRule, hour, minute,
                    dayOfWeek, dayOfMonth, 0L, 0L, durationMinutes, syncToCalendar, -1L, true, now, 0L);
            nextTriggerAt = computeNextTriggerAt(template, now, zone);
        } else {
            Calendar target = Calendar.getInstance(zone);
            target.setTimeInMillis(now);
            target.set(Calendar.SECOND, 0);
            target.set(Calendar.MILLISECOND, 0);

            DateParseResult dateRes = applyExplicitOrRelativeDate(raw, target, now, zone);
            hasDateCue = hasDateCue || dateRes.matched;
            if (!hasDateCue && !hasExplicitTime) {
                return null;
            }
            target.set(Calendar.HOUR_OF_DAY, hour);
            target.set(Calendar.MINUTE, minute);
            if (dayCarry > 0) {
                target.add(Calendar.DAY_OF_MONTH, dayCarry);
            }

            // 未明确指定某一天且今天该时刻已过 -> 自动顺延到明天同一时刻；
            // 已明确指定某一天但该时间已成为过去（如「今天早上8点」「2025年1月1日」）-> 拒收返回 null，防止注册过去时间戳瞬间误响！
            if (target.getTimeInMillis() <= now) {
                if (!dateRes.matched) {
                    target.add(Calendar.DAY_OF_MONTH, 1);
                } else {
                    return null;
                }
            }
            nextTriggerAt = target.getTimeInMillis();
            if (dateRes.matchedText != null && !dateRes.matchedText.isEmpty()) {
                working = working.replace(dateRes.matchedText, " ");
            }
        }

        String title = cleanTaskTitle(stripTimePhrases(working), taskType);
        return new ScheduledTask(
                nextTaskId(), title, raw, taskType, repeatRule,
                hour, minute, dayOfWeek, dayOfMonth, 0L, nextTriggerAt,
                durationMinutes, syncToCalendar, -1L, true, now, 0L);
    }

    /**
     * 计算严格大于 {@code afterMs} 的下一次触发时间戳（供首次创建、触发后续期、重启重载共用）。
     */
    public static long computeNextTriggerAt(ScheduledTask task, long afterMs, TimeZone tz) {
        if (task == null) return 0L;
        TimeZone zone = tz != null ? tz : TimeZone.getDefault();
        long base = afterMs > 0L ? afterMs : System.currentTimeMillis();

        if (task.repeatRule == RepeatRule.ONCE) {
            return task.nextTriggerAt;
        }
        if (task.repeatRule == RepeatRule.INTERVAL_MS) {
            long step = Math.max(60_000L, task.intervalMs);
            if (task.nextTriggerAt > base) return task.nextTriggerAt;
            long candidate = task.nextTriggerAt > 0L ? task.nextTriggerAt : base;
            long diff = base - candidate;
            long jumps = (diff / step) + 1L;
            return candidate + jumps * step;
        }

        Calendar cal = Calendar.getInstance(zone);
        cal.setTimeInMillis(base);
        cal.set(Calendar.HOUR_OF_DAY, Math.max(0, Math.min(23, task.hour)));
        cal.set(Calendar.MINUTE, Math.max(0, Math.min(59, task.minute)));
        cal.set(Calendar.SECOND, 0);
        cal.set(Calendar.MILLISECOND, 0);

        if (task.repeatRule == RepeatRule.DAILY) {
            if (cal.getTimeInMillis() <= base) {
                cal.add(Calendar.DAY_OF_MONTH, 1);
            }
            return cal.getTimeInMillis();
        }

        if (task.repeatRule == RepeatRule.WORKDAYS) {
            if (cal.getTimeInMillis() <= base) {
                cal.add(Calendar.DAY_OF_MONTH, 1);
            }
            while (cal.get(Calendar.DAY_OF_WEEK) == Calendar.SATURDAY
                    || cal.get(Calendar.DAY_OF_WEEK) == Calendar.SUNDAY) {
                cal.add(Calendar.DAY_OF_MONTH, 1);
            }
            return cal.getTimeInMillis();
        }

        if (task.repeatRule == RepeatRule.WEEKLY) {
            int targetDow = (task.dayOfWeek >= Calendar.SUNDAY && task.dayOfWeek <= Calendar.SATURDAY)
                    ? task.dayOfWeek
                    : cal.get(Calendar.DAY_OF_WEEK);
            int curDow = cal.get(Calendar.DAY_OF_WEEK);
            int delta = (targetDow - curDow + 7) % 7;
            cal.add(Calendar.DAY_OF_MONTH, delta);
            if (cal.getTimeInMillis() <= base) {
                cal.add(Calendar.DAY_OF_MONTH, 7);
            }
            return cal.getTimeInMillis();
        }

        if (task.repeatRule == RepeatRule.MONTHLY) {
            int dom = Math.max(1, Math.min(31, task.dayOfMonth > 0 ? task.dayOfMonth : 1));
            int maxDayThisMonth = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
            cal.set(Calendar.DAY_OF_MONTH, Math.min(dom, maxDayThisMonth));
            if (cal.getTimeInMillis() <= base) {
                cal.set(Calendar.DAY_OF_MONTH, 1);
                cal.add(Calendar.MONTH, 1);
                int maxNext = cal.getActualMaximum(Calendar.DAY_OF_MONTH);
                cal.set(Calendar.DAY_OF_MONTH, Math.min(dom, maxNext));
            }
            return cal.getTimeInMillis();
        }

        return task.nextTriggerAt;
    }

    // ==================== 2. 日历字段构建与系统 CalendarContract.Events 闭环 ====================

    public static CalendarEventSpec buildCalendarEventSpec(ScheduledTask task, TimeZone tz) {
        TimeZone zone = tz != null ? tz : TimeZone.getDefault();
        long start = task.nextTriggerAt;
        long end = start + Math.max(15, task.durationMinutes) * 60_000L;
        String rrule = buildRfc5545Rrule(task);
        String desc = "由 ShellMind 自然语言日程引擎自动创建";
        if (!task.rawExpression.isEmpty()) {
            desc += "\n原指令：" + task.rawExpression;
        }
        return new CalendarEventSpec(
                task.title,
                desc,
                start,
                end,
                task.durationMinutes,
                zone.getID(),
                rrule,
                true,
                10
        );
    }

    public static String buildRfc5545Rrule(ScheduledTask task) {
        if (task == null) return "";
        switch (task.repeatRule) {
            case DAILY:
                return "FREQ=DAILY";
            case WORKDAYS:
                return "FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR";
            case WEEKLY:
                return "FREQ=WEEKLY;BYDAY=" + toRruleByDay(task.dayOfWeek);
            case MONTHLY:
                return "FREQ=MONTHLY;BYMONTHDAY=" + Math.max(1, Math.min(31, task.dayOfMonth));
            default:
                return "";
        }
    }

    private static String toRruleByDay(int dayOfWeek) {
        switch (dayOfWeek) {
            case Calendar.MONDAY: return "MO";
            case Calendar.TUESDAY: return "TU";
            case Calendar.WEDNESDAY: return "WE";
            case Calendar.THURSDAY: return "TH";
            case Calendar.FRIDAY: return "FR";
            case Calendar.SATURDAY: return "SA";
            case Calendar.SUNDAY:
            default: return "SU";
        }
    }

    public static boolean hasCalendarWritePermission(Context ctx) {
        if (ctx == null) return false;
        try {
            return ctx.checkSelfPermission(Manifest.permission.WRITE_CALENDAR) == PackageManager.PERMISSION_GRANTED
                    && ctx.checkSelfPermission(Manifest.permission.READ_CALENDAR) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 将任务写入系统日历 {@link CalendarContract.Events} 并附加提醒；无日历权限时返回友好提示。
     */
    public static CalendarSyncResult insertIntoSystemCalendar(Context ctx, ScheduledTask task) {
        if (ctx == null || task == null) {
            return new CalendarSyncResult(false, -1L, "缺少上下文或任务信息");
        }
        if (!hasCalendarWritePermission(ctx)) {
            return new CalendarSyncResult(false, -1L,
                    "尚未授予日历读写权限，定时提醒已生效；授权日历权限后可自动写入系统日历");
        }
        try {
            ContentResolver cr = ctx.getContentResolver();
            long calendarId = findDefaultWritableCalendarId(cr);
            if (calendarId <= 0L) {
                return new CalendarSyncResult(false, -1L, "未找到可用的本机日历账户");
            }
            CalendarEventSpec spec = buildCalendarEventSpec(task, TimeZone.getDefault());
            Uri eventUri = cr.insert(CalendarContract.Events.CONTENT_URI, spec.toContentValues(calendarId));
            if (eventUri == null) {
                return new CalendarSyncResult(false, -1L, "系统日历拒绝写入事件");
            }
            long eventId = Long.parseLong(eventUri.getLastPathSegment());

            // 写入默认提醒
            try {
                ContentValues rem = new ContentValues();
                rem.put(CalendarContract.Reminders.EVENT_ID, eventId);
                rem.put(CalendarContract.Reminders.MINUTES, spec.reminderMinutes);
                rem.put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT);
                cr.insert(CalendarContract.Reminders.CONTENT_URI, rem);
            } catch (Throwable ignored) {}

            SelfDiagnostics.log("SCHEDULER", "calendar event inserted id=" + eventId + " title=" + task.title);
            return new CalendarSyncResult(true, eventId, "已同步写入系统日历（事件 #" + eventId + "）");
        } catch (Throwable e) {
            return new CalendarSyncResult(false, -1L, "写入系统日历失败：" + e.getMessage());
        }
    }

    /**
     * 免权限兜底：构造直达系统日历新建日程页的预填 Intent。
     */
    public static Intent buildCalendarInsertIntent(ScheduledTask task) {
        CalendarEventSpec spec = buildCalendarEventSpec(task, TimeZone.getDefault());
        Intent intent = new Intent(Intent.ACTION_INSERT);
        intent.setData(CalendarContract.Events.CONTENT_URI);
        intent.putExtra(CalendarContract.Events.TITLE, spec.title);
        intent.putExtra(CalendarContract.Events.DESCRIPTION, spec.description);
        intent.putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, spec.dtStart);
        intent.putExtra(CalendarContract.EXTRA_EVENT_END_TIME, spec.dtEnd);
        if (!spec.rrule.isEmpty()) {
            intent.putExtra(CalendarContract.Events.RRULE, spec.rrule);
        }
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        return intent;
    }

    private static long findDefaultWritableCalendarId(ContentResolver cr) {
        if (cr == null) return -1L;
        Cursor c = null;
        try {
            c = cr.query(
                    CalendarContract.Calendars.CONTENT_URI,
                    new String[]{
                            CalendarContract.Calendars._ID,
                            CalendarContract.Calendars.IS_PRIMARY,
                            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL
                    },
                    CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL + " >= ?",
                    new String[]{String.valueOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR)},
                    CalendarContract.Calendars.IS_PRIMARY + " DESC, " + CalendarContract.Calendars._ID + " ASC"
            );
            if (c != null && c.moveToFirst()) {
                return c.getLong(0);
            }
        } catch (Throwable ignored) {
        } finally {
            if (c != null) try { c.close(); } catch (Throwable ignored) {}
        }
        return -1L;
    }

    // ==================== 3. JSON 持久化存储与重启重载规划 ====================

    private static File resolveStoreFile(Context ctx) {
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        return new File(app.getFilesDir(), TASKS_FILE);
    }

    public static synchronized List<ScheduledTask> loadAllTasks(Context ctx) {
        if (ctx == null) return new ArrayList<>();
        return loadAllTasks(resolveStoreFile(ctx));
    }

    public static synchronized List<ScheduledTask> loadAllTasks(File storeFile) {
        List<ScheduledTask> out = new ArrayList<>();
        if (storeFile == null || !storeFile.exists() || storeFile.length() <= 2) return out;
        try (FileInputStream fis = new FileInputStream(storeFile);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] chunk = new byte[4096];
            int total = 0;
            final int maxBytes = 512 * 1024;
            int n;
            while (total < maxBytes && (n = fis.read(chunk, 0, Math.min(chunk.length, maxBytes - total))) != -1) {
                if (n > 0) {
                    bos.write(chunk, 0, n);
                    total += n;
                }
            }
            if (bos.size() > 0) {
                JSONArray arr = new JSONArray(new String(bos.toByteArray(), StandardCharsets.UTF_8));
                for (int i = 0; i < arr.length(); i++) {
                    ScheduledTask t = ScheduledTask.fromJson(arr.optJSONObject(i));
                    if (t != null) out.add(t);
                }
            }
        } catch (Throwable ignored) {}
        out.sort(Comparator.comparingLong(a -> a.nextTriggerAt));
        return out;
    }

    public static synchronized void saveAllTasks(Context ctx, List<ScheduledTask> tasks) {
        if (ctx == null) return;
        saveAllTasks(resolveStoreFile(ctx), tasks);
    }

    public static synchronized void saveAllTasks(File storeFile, List<ScheduledTask> tasks) {
        if (storeFile == null) return;
        File parent = storeFile.getParentFile();
        if (parent != null && !parent.exists()) parent.mkdirs();
        JSONArray arr = new JSONArray();
        if (tasks != null) {
            for (ScheduledTask t : tasks) {
                if (t != null) arr.put(t.toJson());
            }
        }
        try (FileOutputStream fos = new FileOutputStream(storeFile)) {
            fos.write(arr.toString(2).getBytes(StandardCharsets.UTF_8));
        } catch (Throwable ignored) {}
    }

    public static synchronized void upsertTask(File storeFile, ScheduledTask task) {
        if (storeFile == null || task == null) return;
        List<ScheduledTask> all = loadAllTasks(storeFile);
        boolean replaced = false;
        for (int i = 0; i < all.size(); i++) {
            if (task.id.equals(all.get(i).id)) {
                all.set(i, task);
                replaced = true;
                break;
            }
        }
        if (!replaced) all.add(task);
        saveAllTasks(storeFile, all);
    }

    public static synchronized ScheduledTask getTaskById(Context ctx, String taskId) {
        if (ctx == null || taskId == null || taskId.trim().isEmpty()) return null;
        return getTaskById(resolveStoreFile(ctx), taskId);
    }

    public static synchronized ScheduledTask getTaskById(File storeFile, String taskId) {
        if (storeFile == null || taskId == null || taskId.trim().isEmpty()) return null;
        for (ScheduledTask t : loadAllTasks(storeFile)) {
            if (taskId.trim().equals(t.id)) return t;
        }
        return null;
    }

    public static synchronized List<ScheduledTask> listActiveTasks(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        return listActiveTasks(resolveStoreFile(ctx));
    }

    public static synchronized List<ScheduledTask> listActiveTasks(File storeFile) {
        List<ScheduledTask> active = new ArrayList<>();
        for (ScheduledTask t : loadAllTasks(storeFile)) {
            if (t.enabled) active.add(t);
        }
        return active;
    }

    /**
     * 纯 Java 计算开机/时区变更后的任务重载计划（便于 100% 纯 JVM 单测覆盖）。
     */
    public static BootReloadPlan planReloadAfterBoot(List<ScheduledTask> tasks, long nowMs, TimeZone tz) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        TimeZone zone = tz != null ? tz : TimeZone.getDefault();
        List<ScheduledTask> updatedAll = new ArrayList<>();
        List<ScheduledTask> toSchedule = new ArrayList<>();
        List<ScheduledTask> missedGrace = new ArrayList<>();
        int expired = 0;

        if (tasks != null) {
            for (ScheduledTask t : tasks) {
                if (t == null) continue;
                if (!t.enabled) {
                    updatedAll.add(t);
                    continue;
                }
                if (t.repeatRule == RepeatRule.ONCE) {
                    if (t.nextTriggerAt > now) {
                        updatedAll.add(t);
                        toSchedule.add(t);
                    } else if (now - t.nextTriggerAt <= MISSED_ONCE_GRACE_MS) {
                        ScheduledTask doneCopy = t.withScheduleState(t.nextTriggerAt, false, now);
                        updatedAll.add(doneCopy);
                        missedGrace.add(t);
                    } else {
                        ScheduledTask expiredCopy = t.withScheduleState(t.nextTriggerAt, false, t.lastFiredAt);
                        updatedAll.add(expiredCopy);
                        expired++;
                    }
                } else {
                    long nextAt = t.nextTriggerAt > now
                            ? t.nextTriggerAt
                            : computeNextTriggerAt(t, now, zone);
                    ScheduledTask rolled = t.withScheduleState(nextAt, true, t.lastFiredAt);
                    updatedAll.add(rolled);
                    toSchedule.add(rolled);
                }
            }
        }
        return new BootReloadPlan(updatedAll, toSchedule, missedGrace, expired);
    }

    // ==================== 4. AlarmManager 闹钟注册、取消与触发续期 ====================

    public static boolean scheduleAlarm(Context ctx, ScheduledTask task) {
        return scheduleAlarmInternal(ctx, task)[0];
    }

    private static boolean[] scheduleAlarmInternal(Context ctx, ScheduledTask task) {
        boolean scheduled = false;
        boolean exact = false;
        if (ctx == null || task == null || !task.enabled || task.nextTriggerAt <= 0L) {
            return new boolean[]{false, false};
        }
        // 防过去时间瞬间误响守卫：单次任务若计划时间已过去，绝不向 AlarmManager 注册
        if (task.repeatRule == RepeatRule.ONCE && task.nextTriggerAt <= System.currentTimeMillis()) {
            return new boolean[]{false, false};
        }
        try {
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am == null) return new boolean[]{false, false};

            PendingIntent pi = buildTaskPendingIntent(app, task.id);
            boolean canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || am.canScheduleExactAlarms();
            if (canExact) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, task.nextTriggerAt, pi);
                    scheduled = true;
                    exact = true;
                } catch (SecurityException sec) {
                    am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, task.nextTriggerAt, pi);
                    scheduled = true;
                    exact = false;
                }
            } else {
                am.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, task.nextTriggerAt, pi);
                scheduled = true;
                exact = false;
            }
        } catch (Throwable ignored) {}
        return new boolean[]{scheduled, exact};
    }

    public static void cancelAlarm(Context ctx, String taskId) {
        if (ctx == null || taskId == null || taskId.trim().isEmpty()) return;
        try {
            Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
            AlarmManager am = (AlarmManager) app.getSystemService(Context.ALARM_SERVICE);
            if (am != null) {
                am.cancel(buildTaskPendingIntent(app, taskId.trim()));
            }
        } catch (Throwable ignored) {}
    }

    static PendingIntent buildTaskPendingIntent(Context app, String taskId) {
        Intent intent = new Intent(app, ScheduledTaskReceiver.class);
        intent.setAction(ACTION_FIRE_TASK);
        intent.setData(Uri.parse("shellmind-task://task/" + taskId));
        intent.putExtra(EXTRA_TASK_ID, taskId);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT
                | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
        int reqCode = Math.abs(taskId.hashCode()) & 0x0fffffff;
        return PendingIntent.getBroadcast(app, reqCode, intent, flags);
    }

    /**
     * 一站式从中文自然语言创建定时任务：解析 -> 持久化 -> 注册 AlarmManager -> 可选同步系统日历。
     */
    public static synchronized ScheduleResult createFromNaturalLanguage(Context ctx, String utterance) {
        long now = System.currentTimeMillis();
        ScheduledTask parsed = parseNaturalLanguage(utterance, now, TimeZone.getDefault());
        if (parsed == null) {
            return new ScheduleResult(false, null, false, false, false, -1L,
                    "没能识别出明确的时间或周期，请试着说「30分钟后提醒我关火」或「每周五下午5点提醒我交周报」。");
        }
        return registerTask(ctx, parsed);
    }

    public static synchronized ScheduleResult registerTask(Context ctx, ScheduledTask task) {
        if (task == null) {
            return new ScheduleResult(false, null, false, false, false, -1L, "任务为空");
        }
        if (task.repeatRule == RepeatRule.ONCE && task.nextTriggerAt <= System.currentTimeMillis()) {
            return new ScheduleResult(false, null, false, false, false, -1L,
                    "设定的提醒时间已经过去，请指定一个未来的时间再设提醒。");
        }
        boolean alarmOk = false;
        boolean exact = false;
        boolean calOk = false;
        long calEventId = -1L;
        String calMsg = "";

        ScheduledTask finalTask = task;
        if (ctx != null) {
            if (task.syncToCalendar) {
                CalendarSyncResult calRes = insertIntoSystemCalendar(ctx, task);
                calOk = calRes.synced;
                calEventId = calRes.eventId;
                calMsg = calRes.message;
                if (calOk) {
                    finalTask = task.withCalendarEventId(calEventId);
                }
            }
            upsertTask(resolveStoreFile(ctx), finalTask);
            boolean[] alarmState = scheduleAlarmInternal(ctx, finalTask);
            alarmOk = alarmState[0];
            exact = alarmState[1];
            SelfDiagnostics.log("SCHEDULER", "scheduled id=" + finalTask.id
                    + " rule=" + finalTask.repeatRule.key
                    + " next=" + formatReadableTime(finalTask.nextTriggerAt, TimeZone.getDefault())
                    + " cal=" + calOk);
        }

        StringBuilder msg = new StringBuilder();
        msg.append("已设定").append(finalTask.repeatRule.label).append("任务「")
                .append(finalTask.title).append("」，下次触发：")
                .append(formatReadableTime(finalTask.nextTriggerAt, TimeZone.getDefault()));
        if (finalTask.syncToCalendar && !calMsg.isEmpty()) {
            msg.append("；").append(calMsg);
        }
        return new ScheduleResult(true, finalTask, alarmOk, exact, calOk, calEventId, msg.toString());
    }

    public static synchronized boolean cancelTask(Context ctx, String taskIdOrKeyword) {
        if (ctx == null || taskIdOrKeyword == null || taskIdOrKeyword.trim().isEmpty()) return false;
        String q = taskIdOrKeyword.trim();
        File store = resolveStoreFile(ctx);
        List<ScheduledTask> all = loadAllTasks(store);
        boolean hit = false;
        for (int i = 0; i < all.size(); i++) {
            ScheduledTask t = all.get(i);
            if (t.enabled && (q.equals(t.id) || t.title.contains(q))) {
                all.set(i, t.withScheduleState(t.nextTriggerAt, false, t.lastFiredAt));
                cancelAlarm(ctx, t.id);
                hit = true;
            }
        }
        if (hit) saveAllTasks(store, all);
        return hit;
    }

    /**
     * 任务触发后调用：单次任务标记停用，循环任务自动算出下一周期时间并重新挂上 AlarmManager。
     */
    public static synchronized ScheduledTask markTaskFiredAndReschedule(Context ctx, String taskId, long nowMs) {
        if (ctx == null || taskId == null || taskId.trim().isEmpty()) return null;
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        File store = resolveStoreFile(ctx);
        ScheduledTask updated = markTaskFiredInFile(store, taskId, now, TimeZone.getDefault());
        if (updated != null && updated.enabled) {
            scheduleAlarm(ctx, updated);
        }
        return updated;
    }

    public static synchronized ScheduledTask markTaskFiredInFile(
            File storeFile, String taskId, long nowMs, TimeZone tz
    ) {
        if (storeFile == null || taskId == null || taskId.trim().isEmpty()) return null;
        List<ScheduledTask> all = loadAllTasks(storeFile);
        ScheduledTask result = null;
        for (int i = 0; i < all.size(); i++) {
            ScheduledTask t = all.get(i);
            if (!taskId.trim().equals(t.id)) continue;
            if (t.repeatRule == RepeatRule.ONCE) {
                result = t.withScheduleState(t.nextTriggerAt, false, nowMs);
            } else {
                long nextAt = computeNextTriggerAt(t, nowMs, tz);
                result = t.withScheduleState(nextAt, true, nowMs);
            }
            all.set(i, result);
            break;
        }
        if (result != null) saveAllTasks(storeFile, all);
        return result;
    }

    interface MissedTaskDispatcher {
        void dispatchMissed(ScheduledTask task, long nowMs, TimeZone tz);
    }

    static final class BootReloadExecutionResult {
        final int rescheduledCount;
        final int missedDispatchedCount;
        final int expiredCount;

        BootReloadExecutionResult(int rescheduledCount, int missedDispatchedCount, int expiredCount) {
            this.rescheduledCount = rescheduledCount;
            this.missedDispatchedCount = missedDispatchedCount;
            this.expiredCount = expiredCount;
        }
    }

    static synchronized BootReloadExecutionResult executeBootReload(
            File storeFile,
            long nowMs,
            TimeZone tz,
            java.util.function.Predicate<ScheduledTask> alarmScheduler,
            MissedTaskDispatcher missedDispatcher
    ) {
        long now = nowMs > 0L ? nowMs : System.currentTimeMillis();
        TimeZone zone = tz != null ? tz : TimeZone.getDefault();
        BootReloadPlan plan = planReloadAfterBoot(loadAllTasks(storeFile), now, zone);
        // 先持久化更新状态（宽限期内补发任务已标记 enabled=false, lastFiredAt=now 防重复补发）
        saveAllTasks(storeFile, plan.updatedAllTasks);
        int scheduledCount = 0;
        for (ScheduledTask t : plan.toSchedule) {
            if (alarmScheduler != null && alarmScheduler.test(t)) {
                scheduledCount++;
            }
        }
        int missedDispatched = 0;
        for (ScheduledTask missed : plan.missedWithinGrace) {
            if (missedDispatcher != null) {
                try {
                    missedDispatcher.dispatchMissed(missed, now, zone);
                    missedDispatched++;
                } catch (Throwable ignored) {}
            }
        }
        return new BootReloadExecutionResult(scheduledCount, missedDispatched, plan.expiredCount);
    }

    private static void dispatchMissedGraceTaskNotification(
            Context ctx, ScheduledTask task, long nowMs, TimeZone tz
    ) {
        if (ctx == null || task == null) return;
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        try {
            NotificationVaultDb vault = NotificationVaultDb.getInstance(app);
            ScheduledTaskReceiver.FiredNotificationPayload payload =
                    ScheduledTaskReceiver.buildFiredNotificationPayload(task, vault, nowMs, tz);
            if (Build.VERSION.SDK_INT >= 33) {
                if (app.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                        != PackageManager.PERMISSION_GRANTED) {
                    return;
                }
            }
            NotificationManager nm = (NotificationManager) app.getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    NotificationChannel ch = new NotificationChannel(
                            ScheduledTaskReceiver.CHANNEL_ID,
                            ScheduledTaskReceiver.CHANNEL_NAME,
                            NotificationManager.IMPORTANCE_HIGH);
                    nm.createNotificationChannel(ch);
                }
                String title = payload.title.startsWith("[补发]") ? payload.title : ("[补发] " + payload.title);
                String body = "设备重启期间刚错过此提醒，现已自动补发：\n" + payload.bigText;
                Intent openIntent = new Intent(app, MainActivity.class);
                openIntent.setAction("io.github.shellmind.ACTION_OPEN_TAB");
                openIntent.putExtra("tab", "chat");
                openIntent.putExtra("scheduled_task_id", task.id);
                openIntent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK
                        | Intent.FLAG_ACTIVITY_SINGLE_TOP
                        | Intent.FLAG_ACTIVITY_CLEAR_TOP);
                int flags = PendingIntent.FLAG_UPDATE_CURRENT
                        | (Build.VERSION.SDK_INT >= 23 ? PendingIntent.FLAG_IMMUTABLE : 0);
                PendingIntent pi = PendingIntent.getActivity(app, payload.notificationId, openIntent, flags);
                Notification.Builder builder = Build.VERSION.SDK_INT >= Build.VERSION_CODES.O
                        ? new Notification.Builder(app, ScheduledTaskReceiver.CHANNEL_ID)
                        : new Notification.Builder(app);
                builder.setSmallIcon(android.R.drawable.ic_dialog_info)
                        .setContentTitle(title)
                        .setContentText(payload.shortText)
                        .setStyle(new Notification.BigTextStyle().bigText(body))
                        .setAutoCancel(true)
                        .setContentIntent(pi);
                nm.notify(payload.notificationId, builder.build());
            }
            if (ConfigManager.isPartEnabled(app, "dual-memory")) {
                DualMemoryVault.enqueuePulse("定时任务已于重启宽限期内补发：" + task.title);
            }
        } catch (Throwable ignored) {}
    }

    /**
     * 开机或时区变更时自动重载所有活跃定时任务，并真正补发宽限期内错过的单次提醒。
     */
    public static synchronized int rescheduleAllActiveTasks(Context ctx) {
        if (ctx == null) return 0;
        long now = System.currentTimeMillis();
        TimeZone tz = TimeZone.getDefault();
        File store = resolveStoreFile(ctx);
        BootReloadExecutionResult res = executeBootReload(
                store,
                now,
                tz,
                t -> scheduleAlarm(ctx, t),
                (missed, ts, zone) -> dispatchMissedGraceTaskNotification(ctx, missed, ts, zone)
        );
        SelfDiagnostics.log("SCHEDULER", "boot/reload rescheduled=" + res.rescheduledCount
                + " missedGraceDispatched=" + res.missedDispatchedCount
                + " expired=" + res.expiredCount);
        return res.rescheduledCount;
    }

    public static JSONArray listTasksJson(Context ctx, boolean onlyActive) {
        JSONArray arr = new JSONArray();
        List<ScheduledTask> list = onlyActive ? listActiveTasks(ctx) : loadAllTasks(ctx);
        for (ScheduledTask t : list) arr.put(t.toJson());
        return arr;
    }

    public static String formatReadableTime(long tsMs, TimeZone tz) {
        SimpleDateFormat sdf = new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.ROOT);
        if (tz != null) sdf.setTimeZone(tz);
        return sdf.format(new Date(tsMs));
    }

    // ==================== 内部中文数字/日期/标题清洗辅助 ====================

    private static final class RelativeMatch {
        final String matchedText;
        final long offsetMs;
        final int daysOffset;

        RelativeMatch(String matchedText, long offsetMs, int daysOffset) {
            this.matchedText = matchedText;
            this.offsetMs = offsetMs;
            this.daysOffset = daysOffset;
        }
    }

    private static RelativeMatch matchRelativeOffset(String raw) {
        Matcher oneHalf = REL_ONE_HALF_HOUR.matcher(raw);
        if (oneHalf.find()) {
            int hrs = parseChineseOrArabicInt(oneHalf.group(1), 1);
            return new RelativeMatch(oneHalf.group(0), hrs * 3600_000L + 1800_000L, 0);
        }
        Matcher half = REL_HALF_HOUR.matcher(raw);
        if (half.find()) {
            return new RelativeMatch(half.group(0), 30L * 60_000L, 0);
        }
        Matcher m = REL_TIME.matcher(raw);
        if (m.find()) {
            int val = parseChineseOrArabicInt(m.group(1), 0);
            String unit = m.group(2);
            if (val <= 0) return null;
            if (unit.startsWith("秒")) return new RelativeMatch(m.group(0), val * 1000L, 0);
            if (unit.startsWith("分")) return new RelativeMatch(m.group(0), val * 60_000L, 0);
            if (unit.startsWith("小时") || unit.startsWith("钟头")) {
                return new RelativeMatch(m.group(0), val * 3600_000L, 0);
            }
            if ("天".equals(unit)) return new RelativeMatch(m.group(0), 0L, val);
        }
        return null;
    }

    private static long parseIntervalToMs(String numToken, String unit) {
        if ("半".equals(numToken)) {
            return unit.startsWith("小时") || unit.startsWith("钟头") ? 30L * 60_000L : 30_000L;
        }
        int val = parseChineseOrArabicInt(numToken, 0);
        if (val <= 0) return 0L;
        if (unit.startsWith("小时") || unit.startsWith("钟头")) return val * 3600_000L;
        return val * 60_000L;
    }

    private static int[] extractHourMinute(String raw) {
        String period = "";
        Matcher pm = PERIOD_PATTERN.matcher(raw);
        if (pm.find()) period = pm.group(1);

        int hour = -1;
        int minute = 0;

        Matcher colon = CLOCK_COLON.matcher(raw);
        if (colon.find()) {
            hour = parseChineseOrArabicInt(colon.group(1), -1);
            minute = parseChineseOrArabicInt(colon.group(2), 0);
        } else {
            Matcher cn = CLOCK_CN.matcher(raw);
            if (cn.find()) {
                hour = parseChineseOrArabicInt(cn.group(1), -1);
                String minToken = cn.group(2);
                if (minToken != null && !minToken.trim().isEmpty()) {
                    String mt = minToken.trim().replace("分", "").trim();
                    if ("半".equals(mt)) minute = 30;
                    else if ("一刻".equals(mt)) minute = 15;
                    else if ("三刻".equals(mt)) minute = 45;
                    else minute = parseChineseOrArabicInt(mt, 0);
                }
            }
        }

        if (hour < 0 || hour > 24 || minute < 0 || minute > 59) return null;
        if (hour == 24 && minute > 0) return null;
        int dayCarry = 0;
        if (hour == 24) {
            hour = 0;
            dayCarry = 1;
        } else {
            int[] adjusted = applyDayPeriodAdjustmentWithCarry(hour, period);
            hour = adjusted[0];
            dayCarry = adjusted[1];
        }
        return new int[]{hour, minute, dayCarry};
    }

    private static int[] applyDayPeriodAdjustmentWithCarry(int hour, String period) {
        if (period == null || period.isEmpty()) return new int[]{hour, 0};
        if ("晚上".equals(period) || "今晚".equals(period) || "明晚".equals(period)
                || "夜里".equals(period) || "午夜".equals(period) || "半夜".equals(period)
                || "晚".equals(period)) {
            // 中文「晚上12点 / 今晚12点 / 午夜12点」指当晚结束的零点（次日 00:00），绝不是中午 12:00
            if (hour == 12) return new int[]{0, 1};
            if (hour >= 1 && hour <= 11) return new int[]{hour + 12, 0};
        } else if ("下午".equals(period) || "午后".equals(period) || "傍晚".equals(period)) {
            if (hour >= 1 && hour <= 11) return new int[]{hour + 12, 0};
        } else if ("中午".equals(period)) {
            if (hour >= 1 && hour <= 3) return new int[]{hour + 12, 0};
        } else if ("凌晨".equals(period)) {
            if (hour == 12) return new int[]{0, 0};
        }
        return new int[]{hour, 0};
    }

    private static final class DateParseResult {
        final boolean matched;
        final String matchedText;

        DateParseResult(boolean matched, String matchedText) {
            this.matched = matched;
            this.matchedText = matchedText;
        }
    }

    private static DateParseResult applyExplicitOrRelativeDate(
            String raw, Calendar target, long nowMs, TimeZone zone
    ) {
        Matcher ymd = ABS_YMD.matcher(raw);
        if (ymd.find()) {
            int y = Integer.parseInt(ymd.group(1));
            int m = Integer.parseInt(ymd.group(2));
            int d = Integer.parseInt(ymd.group(3));
            target.set(Calendar.YEAR, y);
            target.set(Calendar.MONTH, Math.max(0, Math.min(11, m - 1)));
            target.set(Calendar.DAY_OF_MONTH, Math.max(1, Math.min(31, d)));
            return new DateParseResult(true, ymd.group(0));
        }

        Matcher md = ABS_MD.matcher(raw);
        if (md.find()) {
            int m = Integer.parseInt(md.group(1));
            int d = Integer.parseInt(md.group(2));
            target.set(Calendar.MONTH, Math.max(0, Math.min(11, m - 1)));
            target.set(Calendar.DAY_OF_MONTH, Math.max(1, Math.min(31, d)));
            Calendar nowCal = Calendar.getInstance(zone);
            nowCal.setTimeInMillis(nowMs);
            if (target.get(Calendar.MONTH) < nowCal.get(Calendar.MONTH)
                    || (target.get(Calendar.MONTH) == nowCal.get(Calendar.MONTH)
                    && target.get(Calendar.DAY_OF_MONTH) < nowCal.get(Calendar.DAY_OF_MONTH))) {
                target.add(Calendar.YEAR, 1);
            }
            return new DateParseResult(true, md.group(0));
        }

        if (raw.contains("大后天")) {
            target.add(Calendar.DAY_OF_MONTH, 3);
            return new DateParseResult(true, "大后天");
        }
        if (raw.contains("后天")) {
            target.add(Calendar.DAY_OF_MONTH, 2);
            return new DateParseResult(true, "后天");
        }
        if (raw.contains("明天") || raw.contains("明早") || raw.contains("明晚")) {
            target.add(Calendar.DAY_OF_MONTH, 1);
            String token = raw.contains("明天") ? "明天" : (raw.contains("明早") ? "明早" : "明晚");
            return new DateParseResult(true, token);
        }
        if (raw.contains("今天") || raw.contains("今晚")) {
            return new DateParseResult(true, raw.contains("今天") ? "今天" : "今晚");
        }

        Matcher wd = REL_WEEKDAY.matcher(raw);
        if (wd.find()) {
            String prefix = wd.group(1);
            int targetDow = parseChineseWeekday(wd.group(2));
            if (targetDow > 0) {
                // ISO 周一为一周起始：Monday=0 .. Sunday=6
                int curIso = toIsoWeekdayIndex(target.get(Calendar.DAY_OF_WEEK));
                int tgtIso = toIsoWeekdayIndex(targetDow);
                if (prefix.startsWith("下")) {
                    int daysToNextMonday = 7 - curIso;
                    target.add(Calendar.DAY_OF_MONTH, daysToNextMonday + tgtIso);
                } else {
                    int delta = tgtIso - curIso;
                    if (delta < 0) delta += 7;
                    target.add(Calendar.DAY_OF_MONTH, delta);
                }
                return new DateParseResult(true, wd.group(0));
            }
        }
        return new DateParseResult(false, "");
    }

    private static int toIsoWeekdayIndex(int calendarDow) {
        return calendarDow == Calendar.SUNDAY ? 6 : (calendarDow - Calendar.MONDAY);
    }

    static int parseChineseWeekday(String ch) {
        if (ch == null || ch.isEmpty()) return 0;
        switch (ch.charAt(0)) {
            case '一': return Calendar.MONDAY;
            case '二': return Calendar.TUESDAY;
            case '三': return Calendar.WEDNESDAY;
            case '四': return Calendar.THURSDAY;
            case '五': return Calendar.FRIDAY;
            case '六':
            case '末': return Calendar.SATURDAY;
            case '日':
            case '天': return Calendar.SUNDAY;
            default: return 0;
        }
    }

    static int parseChineseOrArabicInt(String token, int fallback) {
        if (token == null) return fallback;
        String clean = token.trim();
        if (clean.isEmpty()) return fallback;
        if (clean.matches("\\d+")) {
            try {
                return Integer.parseInt(clean);
            } catch (NumberFormatException ignored) {
                return fallback;
            }
        }
        int total = 0;
        int cur = 0;
        boolean seenDigit = false;
        for (int i = 0; i < clean.length(); i++) {
            char c = clean.charAt(i);
            if (c == '十') {
                total += (cur == 0 ? 1 : cur) * 10;
                cur = 0;
                seenDigit = true;
            } else {
                int d = chineseDigit(c);
                if (d >= 0) {
                    cur = d;
                    seenDigit = true;
                }
            }
        }
        if (!seenDigit) return fallback;
        return total + cur;
    }

    private static int chineseDigit(char c) {
        switch (c) {
            case '零': case '〇': return 0;
            case '一': return 1;
            case '二': case '两': return 2;
            case '三': return 3;
            case '四': return 4;
            case '五': return 5;
            case '六': return 6;
            case '七': return 7;
            case '八': return 8;
            case '九': return 9;
            default: return -1;
        }
    }

    private static int parseDurationMinutes(String raw) {
        Matcher m = DURATION_PATTERN.matcher(raw);
        while (m.find()) {
            String full = m.group(0);
            // 仅在明确带有时长语义关键词时生效，避免误吞「30分钟后」等
            if (!full.contains("时长") && !full.contains("持续") && !full.contains("大约")
                    && !full.contains("大概") && !full.contains("预计")) {
                continue;
            }
            String num = m.group(1);
            String unit = m.group(2);
            if ("半".equals(num)) {
                return "小时".equals(unit) ? 30 : 1;
            }
            int v = parseChineseOrArabicInt(num, 0);
            if (v > 0) {
                return "小时".equals(unit) ? v * 60 : v;
            }
        }
        return 60;
    }

    private static String stripTimePhrases(String s) {
        if (s == null) return "";
        String out = s;
        out = PERIOD_PATTERN.matcher(out).replaceAll(" ");
        out = CLOCK_COLON.matcher(out).replaceAll(" ");
        out = CLOCK_CN.matcher(out).replaceAll(" ");
        out = ABS_YMD.matcher(out).replaceAll(" ");
        out = ABS_MD.matcher(out).replaceAll(" ");
        out = REL_WEEKDAY.matcher(out).replaceAll(" ");
        out = CALENDAR_CUE.matcher(out).replaceAll(" ");
        out = out.replaceAll("[，,。；;、]+(?:时长|持续|预计|大约|大概)?\\s*(?:\\d+|[一二两三四五六七八九十半]+)\\s*(?:个)?(?:小时|分钟|分)", " ");
        return out;
    }

    private static String cleanTaskTitle(String stripped, TaskType taskType) {
        if (stripped == null) return taskType.label;
        String s = stripped.replaceAll("\\s+", " ").trim();
        // 剥离常见指令前导/后缀客套语
        String[] prefixes = {
                "请帮我", "帮我", "请给我", "给我", "请提醒我", "提醒我", "记得提醒我", "叫我",
                "麻烦", "请", "准时", "按时", "定时", "自动", "发一份", "发个", "发送一份", "发送",
                "推送一份", "推送", "安排一个", "安排", "预约", "记一下", "别忘了", "记得"
        };
        boolean changed = true;
        while (changed) {
            changed = false;
            s = s.replaceAll("^[，,。：:、\\s]+", "").replaceAll("[，,。：:、\\s]+$", "");
            for (String p : prefixes) {
                if (s.startsWith(p) && s.length() > p.length()) {
                    s = s.substring(p.length()).trim();
                    changed = true;
                    break;
                }
            }
        }
        s = s.replaceAll("(?:并|然后|同时)?\\s*$", "").trim();
        if (s.isEmpty()) {
            return taskType == TaskType.NOTIF_BRIEF ? "重要通知简报" : taskType.label;
        }
        return s;
    }
}
