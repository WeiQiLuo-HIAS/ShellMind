package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;

import static org.junit.Assert.*;

/**
 * 通知智能摘要中枢 + 6 类信息自动捕手 + 7 天通知聚合库 + 自然语言定时任务与日历闭环单元测试。
 */
public class NotifHubAndSchedulerTest {

    private static final TimeZone TZ_SHANGHAI = TimeZone.getTimeZone("Asia/Shanghai");

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    private static long shanghaiTime(int year, int month1Based, int day, int hour, int minute) {
        Calendar cal = Calendar.getInstance(TZ_SHANGHAI);
        cal.clear();
        cal.set(year, month1Based - 1, day, hour, minute, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    // ==================== 1. 6 类信息自动捕手与防误报 ====================

    @Test
    public void extractsAllSixCardTypesAccurately() {
        long ts = shanghaiTime(2026, 12, 27, 10, 0);

        // 1. 快递取件码（兼容既有规则且屏蔽 VIP 促销）
        assertNull(NotificationInfoExtractor.extractPickupCode("凭券立减 VIP888"));
        assertNull(ShellMindNotificationService.extractPickupCode("凭券立减 VIP888"));
        assertEquals("5-2-1088", ShellMindNotificationService.extractPickupCode(
                "您的包裹已到驿站，取件码 5-2-1088 请及时领取"));
        NotificationInfoExtractor.ExtractedCard pickup = NotificationInfoExtractor.extractPickupCard(
                "com.cainiao.wireless", "菜鸟驿站",
                "【菜鸟驿站】您的包裹已到南门菜鸟驿站，凭提货码 A3-12-405 领取", ts);
        assertNotNull(pickup);
        assertEquals(NotificationInfoExtractor.CardType.PICKUP, pickup.cardType);
        assertEquals("A3-12-405", pickup.primaryCode);
        assertEquals("南门菜鸟驿站", pickup.metadata.optString("station"));

        // 2. 外卖/饮品取餐码
        NotificationInfoExtractor.ExtractedCard food = NotificationInfoExtractor.extractFoodCard(
                "com.sankuai.meituan.takeoutnew", "瑞幸咖啡",
                "【瑞幸咖啡】您的生椰拿铁已制作完成，取餐码 A128，请前往吧台领取", ts);
        assertNotNull(food);
        assertEquals(NotificationInfoExtractor.CardType.FOOD_ORDER, food.cardType);
        assertEquals("A128", food.primaryCode);
        assertEquals("瑞幸咖啡", food.metadata.optString("merchant"));
        assertEquals("3056", NotificationInfoExtractor.extractFoodCode("【肯德基】您的订单已出餐，取餐号 #3056"));

        // 3. 电影/演出取票码
        NotificationInfoExtractor.ExtractedCard ticket = NotificationInfoExtractor.extractTicketCard(
                "com.sankuai.movie", "猫眼电影",
                "【猫眼电影】购票成功！万达影城 5号厅 6排8座，取票码：8492 3106，请提前入场", ts);
        assertNotNull(ticket);
        assertEquals(NotificationInfoExtractor.CardType.TICKET, ticket.cardType);
        assertEquals("84923106", ticket.primaryCode);
        assertEquals("5号厅 6排8座", ticket.metadata.optString("seat"));
        assertEquals("DM992817", NotificationInfoExtractor.extractTicketCode("【大麦】演唱会电子票验票码 DM992817"));

        // 4. 高铁/动车/火车车次与座位（及防游戏鼠标型号误报）
        NotificationInfoExtractor.ExtractedCard train = NotificationInfoExtractor.extractTrainCard(
                "com.MobileTicket", "铁路12306",
                "【铁路12306】购票成功：12月28日 G1234次 05车12A号，杭州东站 08:30开，检票口12A", ts);
        assertNotNull(train);
        assertEquals(NotificationInfoExtractor.CardType.TRAIN, train.cardType);
        assertEquals("G1234 05车12A", train.primaryCode);
        assertEquals("G1234", train.metadata.optString("trainNo"));
        assertEquals("05车", train.metadata.optString("coach"));
        assertEquals("12A", train.metadata.optString("seat"));
        assertEquals("12A", train.metadata.optString("gate"));
        assertEquals("08:30", train.metadata.optString("departTime"));
        assertNull("Non-rail product model must not trigger train card",
                NotificationInfoExtractor.extractTrainCard("com.shop", "数码商城", "罗技 G502 游戏鼠标限时特价", ts));

        // 5. 航班号与登机口（及防普通产品型号误报）
        NotificationInfoExtractor.ExtractedCard flight = NotificationInfoExtractor.extractFlightCard(
                "com.umetrip.android.msky.app", "航旅纵横",
                "【航旅纵横】CA1234 航班将于 14:20 起飞，首都机场T3航站楼，登机口 B12，座位 32A", ts);
        assertNotNull(flight);
        assertEquals(NotificationInfoExtractor.CardType.FLIGHT, flight.cardType);
        assertEquals("CA1234 登机口B12", flight.primaryCode);
        assertEquals("CA1234", flight.metadata.optString("flightNo"));
        assertEquals("B12", flight.metadata.optString("gate"));
        assertEquals("T3", flight.metadata.optString("terminal"));
        assertEquals("32A", flight.metadata.optString("seat"));
        assertNull("Non-aviation product code must not trigger flight card",
                NotificationInfoExtractor.extractFlightCard("com.shop", "蓝牙音箱", "新款 CA1234 蓝牙音箱限时直降", ts));

        // 6. 账单消费与收入金额（隔离余额、拦截满减广告）
        NotificationInfoExtractor.ExtractedCard wxBill = NotificationInfoExtractor.extractBillCard(
                "com.tencent.mm", "微信支付",
                "微信支付凭证：您在星巴克消费 ¥38.50", ts);
        assertNotNull(wxBill);
        assertEquals(NotificationInfoExtractor.CardType.BILL, wxBill.cardType);
        assertEquals("¥38.50", wxBill.primaryCode);
        assertEquals(38.50, wxBill.amount, 0.001);
        assertEquals("expense", wxBill.direction);
        assertEquals("星巴克", wxBill.metadata.optString("merchant"));

        NotificationInfoExtractor.ExtractedCard bankBill = NotificationInfoExtractor.extractBillCard(
                "com.android.mms", "招商银行",
                "【招商银行】您尾号8848的储蓄卡12月27日支出(消费)128.00元，余额2345.67元", ts);
        assertNotNull(bankBill);
        assertEquals(128.00, bankBill.amount, 0.001);
        assertEquals("expense", bankBill.direction);

        NotificationInfoExtractor.ExtractedCard incomeBill = NotificationInfoExtractor.extractBillCard(
                "com.eg.android.AlipayGphone", "支付宝",
                "【支付宝】收款到账 260.5元，来自张三", ts);
        assertNotNull(incomeBill);
        assertEquals(260.50, incomeBill.amount, 0.001);
        assertEquals("income", incomeBill.direction);
        assertEquals("+¥260.50", incomeBill.primaryCode);

        assertNull("Promo coupon must not be captured as bill",
                NotificationInfoExtractor.extractBillCard(
                        "com.sankuai.meituan", "美团", "限时满100减30元优惠券等你来领", ts));
    }

    // ==================== 2. 富文本合并（修复第 8 路缺陷）与 Smart Reply 3 选 1 ====================

    @Test
    public void richNotificationAssemblerMergesBigTextAndMultiMessagesWithoutLoss() {
        // 模拟微信多条合并 MessagingStyle 通知（占位 text 为 "[3条] 新消息"）
        String merged = NotificationInfoExtractor.assembleRichNotificationText(
                "项目交付群",
                "[3条] 新消息",
                "",
                Arrays.asList(
                        "张三: 我刚把包裹放驿站了，取件码 9-3-2044",
                        "李四: @我 明天下午 3 点开组会别忘了",
                        "王五: 收到"
                ),
                Collections.emptyList()
        );
        assertTrue(merged.contains("取件码 9-3-2044"));
        assertTrue(merged.contains("@我 明天下午 3 点开组会别忘了"));
        assertFalse("Placeholder summary should not pollute merged messages", merged.contains("[3条] 新消息"));

        // 从合并富文本中依然能精准抓出第一条里的取件码
        List<NotificationInfoExtractor.ExtractedCard> cards =
                NotificationInfoExtractor.extractAll("com.tencent.mm", "项目交付群", merged, 1_700_000_000_000L);
        assertEquals(1, cards.size());
        assertEquals("9-3-2044", cards.get(0).primaryCode);

        // 模拟折叠长短信：EXTRA_TEXT 被截断，完整取票码与高铁信息在 EXTRA_BIG_TEXT 中
        String longMerged = NotificationInfoExtractor.assembleRichNotificationText(
                "铁路12306",
                "【铁路12306】您已购票成功...",
                "【铁路12306】您已购票成功：D312次 08车04F 二等座 19:45开 检票口B6",
                Collections.emptyList(),
                Collections.emptyList()
        );
        assertTrue(longMerged.contains("D312次 08车04F"));
        List<NotificationInfoExtractor.ExtractedCard> trainCards =
                NotificationInfoExtractor.extractAll("com.MobileTicket", "铁路12306", longMerged, 1_700_000_000_000L);
        assertEquals(1, trainCards.size());
        assertEquals("D312 08车04F", trainCards.get(0).primaryCode);
    }

    @Test
    public void smartReplyAlwaysGeneratesThreeContextualChineseSuggestions() {
        List<String> where = NotificationInfoExtractor.suggestSmartReplies(
                "com.tencent.mm", "李明", "你到哪了？快到了吗");
        assertEquals(3, where.size());
        assertTrue(where.get(0).contains("路上"));

        List<String> meeting = NotificationInfoExtractor.suggestSmartReplies(
                "com.ss.android.lark", "产品组", "下午三点开会方便接个语音吗");
        assertEquals(3, meeting.size());
        assertTrue(meeting.get(0).contains("方便") || meeting.get(2).contains("准时"));

        List<String> progress = NotificationInfoExtractor.suggestSmartReplies(
                "com.alibaba.android.rimet", "王经理", "周报写好了吗？发我一下看看");
        assertEquals(3, progress.size());
        assertTrue(progress.get(0).contains("马上"));

        List<String> errand = NotificationInfoExtractor.suggestSmartReplies(
                "com.tencent.mm", "室友", "下班顺路帮我取一下快递");
        assertEquals(3, errand.size());
        assertTrue(errand.get(0).contains("顺路"));

        List<String> fallback = NotificationInfoExtractor.suggestSmartReplies(
                "com.tencent.mobileqq", "同学", "哈哈哈哈");
        assertEquals(3, fallback.size());
        for (String s : fallback) {
            assertFalse(s.trim().isEmpty());
        }
    }

    // ==================== 3. 7 天通知聚合库（SQLite DDL + 内存后端聚合/清理/账单统计） ====================

    @Test
    public void notificationVaultAggregatesUnreadPrunesSevenDaysAndTracksCards() throws Exception {
        // 校验 SQLite DDL 语句关键表与列完整存在
        assertTrue(NotificationVaultDb.SQL_CREATE_NOTIFICATIONS.contains("CREATE TABLE IF NOT EXISTS notifications"));
        assertTrue(NotificationVaultDb.SQL_CREATE_CARDS.contains("CREATE TABLE IF NOT EXISTS extracted_cards"));

        // 模拟 Android PackageManager 在纯 JVM 单元测试中动态解析系统应用名（不再依赖硬编码商业包名表）
        NotificationInfoExtractor.registerResolvedAppName("com.tencent.mm", "微信");

        NotificationVaultDb vault = NotificationVaultDb.createInMemoryForTest();
        long now = shanghaiTime(2026, 12, 27, 18, 0);
        long eightDaysAgo = now - 8L * 24L * 3600L * 1000L;
        long twoHoursAgo = now - 2L * 3600L * 1000L;
        long oneHourAgo = now - 3600L * 1000L;

        // 写入 8 天前的过期通知与旧取件码
        vault.recordNotification("old_1", "com.cainiao.wireless", "菜鸟", "菜鸟",
                "取件码 1-1-1111", "取件码 1-1-1111", false, eightDaysAgo);

        // 写入近期通知：微信群聊 2 条（含 @我 重点）、单聊 1 条、快递、航班、消费账单
        vault.recordNotification("wx_g1", "com.tencent.mm", "实验室大群", "师兄",
                "今晚一起吃火锅吗", "今晚一起吃火锅吗", true, twoHoursAgo);
        vault.recordNotification("wx_g2", "com.tencent.mm", "实验室大群", "导师",
                "@我 明天组会PPT请提前发群里", "@我 明天组会PPT请提前发群里", true, oneHourAgo);
        vault.recordNotification("wx_p1", "com.tencent.mm", "张三", "张三",
                "你到哪了？", "你到哪了？", true, now - 600_000L);
        vault.recordNotification("cn_1", "com.cainiao.wireless", "菜鸟驿站", "菜鸟驿站",
                "包裹已到，取件码 6-2-8899", "包裹已到，取件码 6-2-8899", false, now - 500_000L);
        vault.recordNotification("fl_1", "com.umetrip.android.msky.app", "航旅纵横", "航旅纵横",
                "MU5101 航班值机成功，T2航站楼，登机口 C08",
                "MU5101 航班值机成功，T2航站楼，登机口 C08", false, now - 400_000L);
        vault.recordNotification("pay_1", "com.tencent.mm", "微信支付", "微信支付",
                "您在瑞幸消费 ¥19.90", "您在瑞幸消费 ¥19.90", false, now - 300_000L);
        vault.recordNotification("pay_2", "com.eg.android.AlipayGphone", "支付宝", "支付宝",
                "收款到账 100.00元", "收款到账 100.00元", false, now - 200_000L);

        // 写入近期通知时已自动触发 7 天过期清理，8 天前旧取件码已不在库中
        List<NotificationInfoExtractor.ExtractedCard> pickups =
                vault.queryCards(NotificationInfoExtractor.CardType.PICKUP, true, 10, now);
        assertEquals(1, pickups.size());
        assertEquals("6-2-8899", pickups.get(0).primaryCode);

        // 显式验证 8 天后调用 pruneExpired 能精准清理当前通知与卡片
        NotificationVaultDb pruneCheckVault = NotificationVaultDb.createInMemoryForTest();
        pruneCheckVault.recordNotification("old_only", "com.cainiao.wireless", "菜鸟", "菜鸟",
                "取件码 1-1-1111", "取件码 1-1-1111", false, eightDaysAgo);
        int pruned = pruneCheckVault.pruneExpired(now);
        assertEquals("Old notification + old pickup card should both be pruned", 2, pruned);
        assertTrue(pruneCheckVault.getRecentNotifications(10, 0L).isEmpty());
        assertTrue(pruneCheckVault.queryCards(null, false, 10, now).isEmpty());

        // 校验按会话聚合未读：重点会话（微信支付动账与含 @我 的实验室大群）应排在更新但非重点的「张三」之前
        List<NotificationVaultDb.ConversationGroup> groups = vault.getUnreadConversations("com.tencent.mm", 10);
        assertEquals(3, groups.size());
        assertEquals("微信支付", groups.get(0).convTitle);
        assertEquals("实验室大群", groups.get(1).convTitle);
        assertEquals("张三", groups.get(2).convTitle);

        NotificationVaultDb.ConversationGroup labGroup = groups.get(1);
        assertEquals(2, labGroup.unreadCount);
        assertEquals(1, labGroup.importantCount);
        assertEquals(3, labGroup.smartReplies.size());

        // 按应用聚合未读数
        Map<String, Integer> byApp = vault.getUnreadCountByApp();
        assertEquals(Integer.valueOf(4), byApp.get("微信"));

        // 标记会话已读
        assertEquals(2, vault.markConversationRead("com.tencent.mm", "实验室大群"));
        assertEquals(Integer.valueOf(2), vault.getUnreadCountByApp().get("微信"));

        // 校验账单收支汇总
        NotificationVaultDb.SpendingSummary spend = vault.getSpendingSummary(now - 24L * 3600_000L, now);
        assertEquals(19.90, spend.totalExpense, 0.001);
        assertEquals(1, spend.expenseCount);
        assertEquals(100.00, spend.totalIncome, 0.001);
        assertEquals(1, spend.incomeCount);

        // 校验核销取件码后不再出现在活跃卡片
        assertTrue(vault.markCardDone("6-2-8899"));
        assertTrue(vault.queryCards(NotificationInfoExtractor.CardType.PICKUP, true, 10, now).isEmpty());

        // 校验综合简报 JSON 与文本包含行程和账单
        JSONObject digest = vault.buildDigestJson(now - 24L * 3600_000L, now);
        assertEquals(7, digest.getInt("retentionDays"));
        String brief = digest.getString("briefText");
        assertTrue(brief.contains("MU5101"));
        assertTrue(brief.contains("19.90"));
    }

    // ==================== 4. 自然语言定时任务与周期解析 ====================

    @Test
    public void naturalLanguageParserHandlesAllCanonicalChineseExpressions() {
        // 基准时间：2026-12-27（周日）10:00:00 Asia/Shanghai
        long base = shanghaiTime(2026, 12, 27, 10, 0);

        // 例 1：每天早上 8 点给我发一份重要通知简报 -> 因今天 08:00 已过，应排到明天 2026-12-28 08:00
        TaskSchedulerEngine.ScheduledTask dailyBrief = TaskSchedulerEngine.parseNaturalLanguage(
                "每天早上 8 点给我发一份重要通知简报", base, TZ_SHANGHAI);
        assertNotNull(dailyBrief);
        assertEquals(TaskSchedulerEngine.RepeatRule.DAILY, dailyBrief.repeatRule);
        assertEquals(TaskSchedulerEngine.TaskType.NOTIF_BRIEF, dailyBrief.taskType);
        assertEquals(8, dailyBrief.hour);
        assertEquals(0, dailyBrief.minute);
        assertEquals("重要通知简报", dailyBrief.title);
        assertEquals(shanghaiTime(2026, 12, 28, 8, 0), dailyBrief.nextTriggerAt);
        assertFalse(dailyBrief.syncToCalendar);

        // 例 2：每周五下午 5 点提醒我交周报 -> 下一个周五 2027-01-01 17:00
        TaskSchedulerEngine.ScheduledTask weeklyReport = TaskSchedulerEngine.parseNaturalLanguage(
                "每周五下午 5 点提醒我交周报", base, TZ_SHANGHAI);
        assertNotNull(weeklyReport);
        assertEquals(TaskSchedulerEngine.RepeatRule.WEEKLY, weeklyReport.repeatRule);
        assertEquals(Calendar.FRIDAY, weeklyReport.dayOfWeek);
        assertEquals(17, weeklyReport.hour);
        assertEquals(0, weeklyReport.minute);
        assertEquals("交周报", weeklyReport.title);
        assertEquals(shanghaiTime(2027, 1, 1, 17, 0), weeklyReport.nextTriggerAt);

        // 例 3：30 分钟后提醒我关火 -> 10:30
        TaskSchedulerEngine.ScheduledTask stoveTimer = TaskSchedulerEngine.parseNaturalLanguage(
                "30 分钟后提醒我关火", base, TZ_SHANGHAI);
        assertNotNull(stoveTimer);
        assertEquals(TaskSchedulerEngine.RepeatRule.ONCE, stoveTimer.repeatRule);
        assertEquals(TaskSchedulerEngine.TaskType.REMINDER, stoveTimer.taskType);
        assertEquals("关火", stoveTimer.title);
        assertEquals(base + 30L * 60_000L, stoveTimer.nextTriggerAt);

        // 例 4：明天下午 3 点开组会写入日历 -> 2026-12-28 15:00 + 同步日历
        TaskSchedulerEngine.ScheduledTask meeting = TaskSchedulerEngine.parseNaturalLanguage(
                "明天下午 3 点开组会写入日历", base, TZ_SHANGHAI);
        assertNotNull(meeting);
        assertEquals(TaskSchedulerEngine.RepeatRule.ONCE, meeting.repeatRule);
        assertEquals(TaskSchedulerEngine.TaskType.CALENDAR_EVENT, meeting.taskType);
        assertTrue(meeting.syncToCalendar);
        assertEquals("开组会", meeting.title);
        assertEquals(shanghaiTime(2026, 12, 28, 15, 0), meeting.nextTriggerAt);

        // 进阶用例：工作日、固定间隔、中文数字时间、不误吞「一起」的「一」
        TaskSchedulerEngine.ScheduledTask workday = TaskSchedulerEngine.parseNaturalLanguage(
                "每个工作日早上八点半提醒我打卡", base, TZ_SHANGHAI);
        assertNotNull(workday);
        assertEquals(TaskSchedulerEngine.RepeatRule.WORKDAYS, workday.repeatRule);
        assertEquals(8, workday.hour);
        assertEquals(30, workday.minute);
        // 周日 10:00 的下一个工作日是周一 2026-12-28 08:30
        assertEquals(shanghaiTime(2026, 12, 28, 8, 30), workday.nextTriggerAt);

        TaskSchedulerEngine.ScheduledTask drinkWater = TaskSchedulerEngine.parseNaturalLanguage(
                "每2小时提醒我喝水", base, TZ_SHANGHAI);
        assertNotNull(drinkWater);
        assertEquals(TaskSchedulerEngine.RepeatRule.INTERVAL_MS, drinkWater.repeatRule);
        assertEquals(2L * 3600_000L, drinkWater.intervalMs);
        assertEquals("喝水", drinkWater.title);

        TaskSchedulerEngine.ScheduledTask noSwallowOne = TaskSchedulerEngine.parseNaturalLanguage(
                "明天上午 10 点一起讨论论文", base, TZ_SHANGHAI);
        assertNotNull(noSwallowOne);
        assertEquals(10, noSwallowOne.hour);
        assertEquals(0, noSwallowOne.minute);
        assertEquals("一起讨论论文", noSwallowOne.title);

        // 无时间语义的普通对话应返回 null
        assertNull(TaskSchedulerEngine.parseNaturalLanguage("帮我把这段文字润色一下", base, TZ_SHANGHAI));
    }

    // ==================== 5. 日历字段与 RFC 5545 RRULE 构建 ====================

    @Test
    public void calendarEventSpecBuildsCorrectFieldsAndRrule() {
        long base = shanghaiTime(2026, 12, 27, 10, 0);

        TaskSchedulerEngine.ScheduledTask onceMeeting = TaskSchedulerEngine.parseNaturalLanguage(
                "明天下午 3 点开组会写入日历，时长90分钟", base, TZ_SHANGHAI);
        assertNotNull(onceMeeting);
        TaskSchedulerEngine.CalendarEventSpec onceSpec =
                TaskSchedulerEngine.buildCalendarEventSpec(onceMeeting, TZ_SHANGHAI);
        assertEquals("开组会", onceSpec.title);
        assertEquals(shanghaiTime(2026, 12, 28, 15, 0), onceSpec.dtStart);
        assertEquals(shanghaiTime(2026, 12, 28, 16, 30), onceSpec.dtEnd);
        assertEquals(90, onceSpec.durationMinutes);
        assertEquals("", onceSpec.rrule);
        assertEquals("Asia/Shanghai", onceSpec.timeZoneId);
        assertTrue(onceSpec.hasAlarm);

        TaskSchedulerEngine.ScheduledTask weekly = TaskSchedulerEngine.parseNaturalLanguage(
                "每周五下午 5 点提醒我交周报写入日历", base, TZ_SHANGHAI);
        assertNotNull(weekly);
        TaskSchedulerEngine.CalendarEventSpec weeklySpec =
                TaskSchedulerEngine.buildCalendarEventSpec(weekly, TZ_SHANGHAI);
        assertEquals("FREQ=WEEKLY;BYDAY=FR", weeklySpec.rrule);

        TaskSchedulerEngine.ScheduledTask workday = TaskSchedulerEngine.parseNaturalLanguage(
                "每个工作日早上 9 点站会写入日历", base, TZ_SHANGHAI);
        assertNotNull(workday);
        assertEquals("FREQ=WEEKLY;BYDAY=MO,TU,WE,TH,FR",
                TaskSchedulerEngine.buildRfc5545Rrule(workday));
    }

    // ==================== 6. JSON 持久化、触发续期、重启重载与简报通知组装 ====================

    @Test
    public void persistenceBootReloadAndBriefNotificationPayloadWorkEndToEnd() throws Exception {
        File storeFile = new File(tempFolder.getRoot(), "scheduled_tasks.json");
        long t0 = shanghaiTime(2026, 12, 27, 10, 0);

        TaskSchedulerEngine.ScheduledTask dailyBrief = TaskSchedulerEngine.parseNaturalLanguage(
                "每天早上 8 点给我发一份重要通知简报", t0, TZ_SHANGHAI);
        TaskSchedulerEngine.ScheduledTask futureOnce = TaskSchedulerEngine.parseNaturalLanguage(
                "明天下午 3 点开组会写入日历", t0, TZ_SHANGHAI);
        TaskSchedulerEngine.ScheduledTask soonOnce = TaskSchedulerEngine.parseNaturalLanguage(
                "30 分钟后提醒我关火", t0, TZ_SHANGHAI);
        assertNotNull(dailyBrief);
        assertNotNull(futureOnce);
        assertNotNull(soonOnce);

        TaskSchedulerEngine.upsertTask(storeFile, dailyBrief);
        TaskSchedulerEngine.upsertTask(storeFile, futureOnce);
        TaskSchedulerEngine.upsertTask(storeFile, soonOnce);
        assertEquals(3, TaskSchedulerEngine.loadAllTasks(storeFile).size());

        // 模拟关机到 2026-12-28 08:05 重启：
        // - dailyBrief 原计划 08:00 已过期 -> 重载应自动滚动到 2026-12-29 08:00 且仍在 toSchedule 中
        // - futureOnce 计划 2026-12-28 15:00 未到 -> 保持原时刻且在 toSchedule 中
        // - soonOnce 原计划 2026-12-27 10:30 已超宽限期 -> 标记失效，expiredCount = 1
        long bootAt = shanghaiTime(2026, 12, 28, 8, 5);
        TaskSchedulerEngine.BootReloadPlan plan = TaskSchedulerEngine.planReloadAfterBoot(
                TaskSchedulerEngine.loadAllTasks(storeFile), bootAt, TZ_SHANGHAI);
        assertEquals(2, plan.toSchedule.size());
        assertEquals(1, plan.expiredCount);
        assertEquals(0, plan.missedWithinGrace.size());

        TaskSchedulerEngine.ScheduledTask rolledBrief = null;
        for (TaskSchedulerEngine.ScheduledTask t : plan.toSchedule) {
            if (dailyBrief.id.equals(t.id)) rolledBrief = t;
        }
        assertNotNull(rolledBrief);
        assertEquals(shanghaiTime(2026, 12, 29, 8, 0), rolledBrief.nextTriggerAt);

        // 模拟在宽限期内（晚了 5 分钟）重启的单次任务 -> 命中 missedWithinGrace
        TaskSchedulerEngine.BootReloadPlan gracePlan = TaskSchedulerEngine.planReloadAfterBoot(
                Collections.singletonList(soonOnce), soonOnce.nextTriggerAt + 5L * 60_000L, TZ_SHANGHAI);
        assertEquals(1, gracePlan.missedWithinGrace.size());
        assertEquals(0, gracePlan.expiredCount);

        // 模拟触发每日简报任务后自动续期，单次任务触发后停用
        TaskSchedulerEngine.ScheduledTask afterFireDaily = TaskSchedulerEngine.markTaskFiredInFile(
                storeFile, dailyBrief.id, shanghaiTime(2026, 12, 28, 8, 0), TZ_SHANGHAI);
        assertNotNull(afterFireDaily);
        assertTrue(afterFireDaily.enabled);
        assertEquals(shanghaiTime(2026, 12, 29, 8, 0), afterFireDaily.nextTriggerAt);

        TaskSchedulerEngine.ScheduledTask afterFireOnce = TaskSchedulerEngine.markTaskFiredInFile(
                storeFile, soonOnce.id, soonOnce.nextTriggerAt, TZ_SHANGHAI);
        assertNotNull(afterFireOnce);
        assertFalse(afterFireOnce.enabled);

        // 验证 ScheduledTaskReceiver 触发「重要通知简报」时能把 NotificationVaultDb 的取件码/高铁/重点消息打包进通知
        // 模拟 Android PackageManager 在纯 JVM 单元测试中动态解析系统应用名（不再依赖硬编码商业包名表）
        NotificationInfoExtractor.registerResolvedAppName("com.tencent.mm", "微信");

        NotificationVaultDb vault = NotificationVaultDb.createInMemoryForTest();
        long fireNow = shanghaiTime(2026, 12, 28, 8, 0);
        vault.recordNotification("k1", "com.cainiao.wireless", "菜鸟驿站", "菜鸟驿站",
                "包裹到达，取件码 7-1-3022", "包裹到达，取件码 7-1-3022", false, fireNow - 3600_000L);
        vault.recordNotification("k2", "com.MobileTicket", "铁路12306", "铁路12306",
                "G1234次 05车12A 09:30开", "G1234次 05车12A 09:30开", false, fireNow - 1800_000L);
        vault.recordNotification("k3", "com.tencent.mm", "课题组群", "导师",
                "@我 今天上午确认实验方案", "@我 今天上午确认实验方案", true, fireNow - 900_000L);

        ScheduledTaskReceiver.FiredNotificationPayload briefPayload =
                ScheduledTaskReceiver.buildFiredNotificationPayload(dailyBrief, vault, fireNow, TZ_SHANGHAI);
        assertEquals("重要通知简报", briefPayload.title);
        assertTrue(briefPayload.bigText.contains("7-1-3022"));
        assertTrue(briefPayload.bigText.contains("G1234"));
        assertTrue(briefPayload.bigText.contains("课题组群"));

        ScheduledTaskReceiver.FiredNotificationPayload reminderPayload =
                ScheduledTaskReceiver.buildFiredNotificationPayload(futureOnce, vault, fireNow, TZ_SHANGHAI);
        assertEquals("日程提醒：开组会", reminderPayload.title);
        assertTrue(reminderPayload.bigText.contains("明天下午 3 点开组会写入日历"));

        // 空库简报应给出友好静默提示，不返回空串
        NotificationVaultDb emptyVault = NotificationVaultDb.createInMemoryForTest();
        ScheduledTaskReceiver.FiredNotificationPayload emptyBrief =
                ScheduledTaskReceiver.buildFiredNotificationPayload(dailyBrief, emptyVault, fireNow, TZ_SHANGHAI);
        assertTrue(emptyBrief.bigText.contains("暂无待处理"));
    }

    @Test
    public void monthlyAndIntervalAndWeekdayBoundariesAreAccurate() {
        // 2026-01-31 12:00 设定「每月31号上午9点提醒我对账」-> 1月31日9点已过，2月无31日应落在 2026-02-28 09:00
        long jan31Noon = shanghaiTime(2026, 1, 31, 12, 0);
        TaskSchedulerEngine.ScheduledTask monthly = TaskSchedulerEngine.parseNaturalLanguage(
                "每月31号上午9点提醒我对账", jan31Noon, TZ_SHANGHAI);
        assertNotNull(monthly);
        assertEquals(TaskSchedulerEngine.RepeatRule.MONTHLY, monthly.repeatRule);
        assertEquals(31, monthly.dayOfMonth);
        assertEquals("对账", monthly.title);
        assertEquals(shanghaiTime(2026, 2, 28, 9, 0), monthly.nextTriggerAt);
        assertEquals("FREQ=MONTHLY;BYMONTHDAY=31", TaskSchedulerEngine.buildRfc5545Rrule(monthly));

        // 相对日期：半小时后 / 1个半小时后 / 下周三
        long sunday10am = shanghaiTime(2026, 12, 27, 10, 0);
        TaskSchedulerEngine.ScheduledTask halfHr = TaskSchedulerEngine.parseNaturalLanguage(
                "半小时后提醒我取快递", sunday10am, TZ_SHANGHAI);
        assertNotNull(halfHr);
        assertEquals(sunday10am + 30L * 60_000L, halfHr.nextTriggerAt);
        assertEquals("取快递", halfHr.title);

        TaskSchedulerEngine.ScheduledTask oneHalfHr = TaskSchedulerEngine.parseNaturalLanguage(
                "1个半小时后提醒我查看反应", sunday10am, TZ_SHANGHAI);
        assertNotNull(oneHalfHr);
        assertEquals(sunday10am + 90L * 60_000L, oneHalfHr.nextTriggerAt);
        assertEquals("查看反应", oneHalfHr.title);

        // 2026-12-27 是周日，下周三应是 2026-12-30（ISO 周起点周一，下周一是 12-28）
        TaskSchedulerEngine.ScheduledTask nextWed = TaskSchedulerEngine.parseNaturalLanguage(
                "下周三上午9点半项目评审写入日历", sunday10am, TZ_SHANGHAI);
        assertNotNull(nextWed);
        assertEquals(shanghaiTime(2026, 12, 30, 9, 30), nextWed.nextTriggerAt);
        assertTrue(nextWed.syncToCalendar);
        assertEquals("项目评审", nextWed.title);

        // 兜底默认 Smart Reply 在无上下文时仍返回 3 条有效中文建议
        List<String> defaultReplies = ShellMindNotificationService.getSmartRepliesForTarget("不存在的联系人");
        assertEquals(3, defaultReplies.size());
    }

    // ==================== 7. 定时防脑补硬守卫（未说周期词严保 ONCE，绝不静默升级 DAILY） ====================

    @Test
    public void noHallucinatedRepeatGuardEnforcesOnceWithoutExplicitCycleWords() {
        // 基准时间：2026-12-27（周日）10:00:00 Asia/Shanghai
        long base = shanghaiTime(2026, 12, 27, 10, 0);

        // 组 1：「早七点提醒我吃药」（未说每天）-> 严格 ONCE，顺延到次日 07:00，标题干净提取「吃药」
        TaskSchedulerEngine.ScheduledTask medicineOnce = TaskSchedulerEngine.parseNaturalLanguage(
                "早七点提醒我吃药", base, TZ_SHANGHAI);
        assertNotNull(medicineOnce);
        assertEquals(TaskSchedulerEngine.RepeatRule.ONCE, medicineOnce.repeatRule);
        assertEquals(7, medicineOnce.hour);
        assertEquals(0, medicineOnce.minute);
        assertEquals("吃药", medicineOnce.title);
        assertEquals(shanghaiTime(2026, 12, 28, 7, 0), medicineOnce.nextTriggerAt);
        assertFalse(TaskSchedulerEngine.hasExplicitRepeatCue("早七点提醒我吃药"));
        assertEquals(TaskSchedulerEngine.RepeatRule.ONCE,
                TaskSchedulerEngine.enforceNoHallucinatedRepeat("早七点提醒我吃药", TaskSchedulerEngine.RepeatRule.DAILY));

        // 组 2：「明天早上 7 点叫我」-> 严格 ONCE，绝不脑补成 DAILY
        TaskSchedulerEngine.ScheduledTask wakeOnce = TaskSchedulerEngine.parseNaturalLanguage(
                "明天早上 7 点叫我", base, TZ_SHANGHAI);
        assertNotNull(wakeOnce);
        assertEquals(TaskSchedulerEngine.RepeatRule.ONCE, wakeOnce.repeatRule);
        assertEquals(7, wakeOnce.hour);
        assertEquals(0, wakeOnce.minute);
        assertEquals(shanghaiTime(2026, 12, 28, 7, 0), wakeOnce.nextTriggerAt);

        // 组 3：「今晚 8 点开会」&「下午 3 点交材料」-> 均严格 ONCE
        TaskSchedulerEngine.ScheduledTask tonightMeeting = TaskSchedulerEngine.parseNaturalLanguage(
                "今晚 8 点开会", base, TZ_SHANGHAI);
        assertNotNull(tonightMeeting);
        assertEquals(TaskSchedulerEngine.RepeatRule.ONCE, tonightMeeting.repeatRule);
        assertEquals(20, tonightMeeting.hour);
        assertEquals(0, tonightMeeting.minute);
        assertEquals("开会", tonightMeeting.title);
        assertEquals(shanghaiTime(2026, 12, 27, 20, 0), tonightMeeting.nextTriggerAt);

        TaskSchedulerEngine.ScheduledTask afternoonSubmit = TaskSchedulerEngine.parseNaturalLanguage(
                "下午 3 点交材料", base, TZ_SHANGHAI);
        assertNotNull(afternoonSubmit);
        assertEquals(TaskSchedulerEngine.RepeatRule.ONCE, afternoonSubmit.repeatRule);
        assertEquals(15, afternoonSubmit.hour);
        assertEquals(0, afternoonSubmit.minute);
        assertEquals("交材料", afternoonSubmit.title);
        assertEquals(shanghaiTime(2026, 12, 27, 15, 0), afternoonSubmit.nextTriggerAt);

        // 组 4：显式「每天早上7点提醒我吃药」/「天天早七点提醒我吃药」-> 严格 DAILY
        TaskSchedulerEngine.ScheduledTask dailyMedicine = TaskSchedulerEngine.parseNaturalLanguage(
                "每天早上7点提醒我吃药", base, TZ_SHANGHAI);
        assertNotNull(dailyMedicine);
        assertEquals(TaskSchedulerEngine.RepeatRule.DAILY, dailyMedicine.repeatRule);
        assertEquals(7, dailyMedicine.hour);
        assertEquals(0, dailyMedicine.minute);
        assertEquals("吃药", dailyMedicine.title);
        assertTrue(TaskSchedulerEngine.hasExplicitRepeatCue("每天早上7点提醒我吃药"));

        TaskSchedulerEngine.ScheduledTask tiantianMedicine = TaskSchedulerEngine.parseNaturalLanguage(
                "天天早七点提醒我吃药", base, TZ_SHANGHAI);
        assertNotNull(tiantianMedicine);
        assertEquals(TaskSchedulerEngine.RepeatRule.DAILY, tiantianMedicine.repeatRule);
        assertEquals(7, tiantianMedicine.hour);
        assertEquals("吃药", tiantianMedicine.title);
    }
}
