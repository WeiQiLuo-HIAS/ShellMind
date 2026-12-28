package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Calendar;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TimeZone;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * 包 M3 专项纯 JVM 回归测试：
 * 1. CommandCoordinator 单一路由真值源、desktop_first 兼容、Checkpoint 24字恢复强走本机、
 *    历史回滚去偏置防孤立 user 轮、WS 降级 HTTP 原图附件契约、StepLoopGuard 翻页不误杀；
 * 2. HarnessSessionStore timeline.jsonl 恢复严格单调追加（超 250 条不覆写丢原记录）与窗口/分页分离；
 * 3. DualMemoryVault 尾部读取超 256KB journal、稳定内容偏好 ID、本地时区时间戳、过时过滤；
 * 4. ModelProfileManager 分片流循环读满防截断重置配置；
 * 5. AiRouterClient 去掉空 tools 数组防 400、畸形工具参数拒执自纠、零商业包名与虚构模型；
 * 6. FastNluEngine 否定词护栏、收窄宽词表防闲聊抢跑、移除商业私有深链；
 * 7. LocalUtilityToolPack 否定句不倒判决策、中文 PDF 遇 ASCII 页眉不跳过 OCR；
 * 8. TaskSchedulerEngine 否定工作日、晚上 12 点零点进位、过去时间拒收、重启宽限期补发；
 * 9. NotificationInfoExtractor 清除 25 个商业包名硬编码、通用包名友好化与通知能力驱动 IM 判定。
 */
public class M3CoordinatorMemoryAndToolsAuditFixTest {

    private static final TimeZone TZ_SHANGHAI = TimeZone.getTimeZone("Asia/Shanghai");

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @After
    public void tearDown() {
        CommandCoordinator.clearSessionHistory();
        CommandCoordinator.setAgentLoopRunningForTest(false, null);
        ExecutionGuard.resetForTest();
        NotificationInfoExtractor.resetResolvedCachesForTest();
    }

    private static String readMainJava(String filename) throws IOException {
        Path direct = Paths.get("src/main/java/io/github/shellmind/" + filename);
        if (Files.exists(direct)) {
            return new String(Files.readAllBytes(direct), StandardCharsets.UTF_8);
        }
        Path fromRoot = Paths.get("app/src/main/java/io/github/shellmind/" + filename);
        return new String(Files.readAllBytes(fromRoot), StandardCharsets.UTF_8);
    }

    private static long shanghaiTime(int year, int month1Based, int day, int hour, int minute) {
        Calendar cal = Calendar.getInstance(TZ_SHANGHAI);
        cal.clear();
        cal.set(year, month1Based - 1, day, hour, minute, 0);
        cal.set(Calendar.MILLISECOND, 0);
        return cal.getTimeInMillis();
    }

    // ==================== 1. CommandCoordinator 路由真值、运行态、附件与回滚 ====================

    @Test
    public void coordinatorSingleRouteTruthAlignsAutoLocalPreferAndAliases() {
        // 枚举规范化兼容 desktop_first -> prefer_exo
        assertEquals(CommandCoordinator.ROUTE_MODE_PREFER_EXO, CommandCoordinator.normalizeRouteMode("desktop_first"));
        assertEquals(CommandCoordinator.ROUTE_MODE_PREFER_EXO, CommandCoordinator.normalizeRouteMode("prefer_exo"));
        assertEquals(CommandCoordinator.ROUTE_MODE_LOCAL_ONLY, CommandCoordinator.normalizeRouteMode("local_only"));
        assertEquals(CommandCoordinator.ROUTE_MODE_AUTO, CommandCoordinator.normalizeRouteMode("auto"));
        assertEquals(CommandCoordinator.ROUTE_MODE_AUTO, CommandCoordinator.normalizeRouteMode(null));

        assertTrue(CommandCoordinator.describeRouteModeLabel("auto").contains("优先手机"));
        assertTrue(CommandCoordinator.describeRouteModeLabel("desktop_first").contains("优先电脑"));
        assertTrue(CommandCoordinator.describeRouteModeLabel("local_only").contains("仅手机"));

        // 1) auto + 有本地 Key + 电脑在线 -> 默认优先手机本机（彻底对齐「优先手机」文案，不暗中偷发电脑）
        CommandCoordinator.TurnRouteDecision autoWithKey = CommandCoordinator.resolveTurnRoute(
                false, false, true, true, "auto", false, true, false, false);
        assertFalse("auto with local key must prefer phone locally", autoWithKey.routeToDesktop);
        assertFalse(CommandCoordinator.shouldTryDesktopRoute(
                false, false, true, true, "auto", false, true, true, false));
        assertFalse(CommandCoordinator.shouldTryDesktopRoute(
                false, false, true, true, "auto", false, true, false, false));

        // 2) auto + 无本地 Key -> 走电脑
        CommandCoordinator.TurnRouteDecision autoNoKey = CommandCoordinator.resolveTurnRoute(
                false, false, true, true, "auto", false, false, false, false);
        assertTrue("auto without local key must route to desktop", autoNoKey.routeToDesktop);

        // 3) auto + 有本地 Key + 显式钉选电脑会话或显式升维 -> 走电脑
        assertTrue(CommandCoordinator.resolveTurnRoute(
                false, false, true, true, "auto", false, true, true, false).routeToDesktop);
        assertTrue(CommandCoordinator.resolveTurnRoute(
                false, false, true, true, "auto", true, true, false, false).routeToDesktop);

        // 4) local_only -> 绝不发电脑（含钉选也阻断）
        assertFalse(CommandCoordinator.resolveTurnRoute(
                false, false, true, true, "local_only", false, true, false, false).routeToDesktop);
        assertFalse(CommandCoordinator.resolveTurnRoute(
                false, false, true, true, "local_only", false, false, true, false).routeToDesktop);

        // 5) prefer_exo 与旧别名 desktop_first -> 优先连电脑
        assertTrue(CommandCoordinator.resolveTurnRoute(
                false, false, true, true, "prefer_exo", false, true, false, false).routeToDesktop);
        assertTrue(CommandCoordinator.resolveTurnRoute(
                false, false, true, true, "desktop_first", false, true, false, false).routeToDesktop);

        // 6) 本地 Checkpoint 续跑 -> 强制走本地恢复，不被 auto / prefer_exo 误路由去电脑
        assertFalse(CommandCoordinator.resolveTurnRoute(
                false, false, true, true, "auto", false, true, false, true).routeToDesktop);
        assertFalse(CommandCoordinator.resolveTurnRoute(
                false, false, true, true, "prefer_exo", false, true, true, true).routeToDesktop);
    }

    @Test
    public void coordinatorCheckpointResumeRemoves16CharLimitAndGuardsNegation() {
        String builtIn24CharResume = "我已在小窗处理完登录/验证，请继续刚才的后台任务";
        assertTrue(builtIn24CharResume.length() > 16);
        assertTrue(CommandCoordinator.isCheckpointOrTakeoverResumeCommand(builtIn24CharResume, true));
        assertTrue(CommandCoordinator.isCheckpointOrTakeoverResumeCommand("我处理完了，继续执行", true));
        assertTrue(CommandCoordinator.isCheckpointOrTakeoverResumeCommand("登录和滑块验证我都搞定了，你接着往下跑吧", true));

        // 否定/取消语句不误判为续跑
        assertFalse(CommandCoordinator.isCheckpointOrTakeoverResumeCommand("别继续了，算了", true));
        assertFalse(CommandCoordinator.isCheckpointOrTakeoverResumeCommand("不要继续执行", true));
        // 非等待态不触发
        assertFalse(CommandCoordinator.isCheckpointOrTakeoverResumeCommand("我处理完了，继续执行", false));
    }

    @Test
    public void coordinatorHistoryRollbackAndSourceGuardsPreventOrphanUserAndBusyLeaks() throws Exception {
        CommandCoordinator.clearSessionHistory();
        CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                .put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text", "第一轮"))));
        CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                .put("role", "model").put("parts", new JSONArray().put(new JSONObject().put("text", "第一轮回复"))));

        // 记录追加新 user 前的基线长度，模拟请求失败或优雅总结失败回滚后不留孤立 user 轮
        int baseLen = CommandCoordinator.snapshotHistory().length();
        assertEquals(2, baseLen);
        CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                .put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text", "失败轮次"))));
        CommandCoordinator.rollbackSessionHistoryTo(baseLen);
        assertEquals(2, CommandCoordinator.snapshotHistory().length());
        assertEquals("model", CommandCoordinator.snapshotHistory().getJSONObject(1).getString("role"));

        // trimTrailingOrphanUserTurnIfNeeded 清理尾部孤立 user
        CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                .put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text", "孤立总结提示"))));
        CommandCoordinator.trimTrailingOrphanUserTurnIfNeeded(0);
        assertEquals(2, CommandCoordinator.snapshotHistory().length());

        // 验证 WS 降级 HTTP 原图分片与回落提示纯函数
        byte[] fakeJpg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, 0x01, 0x02, (byte) 0xFF, (byte) 0xD9};
        String sha = CommandCoordinator.sha256HexBytes(fakeJpg);
        assertEquals(64, sha.length());
        JSONObject chunk = CommandCoordinator.buildPinnedMaterialChunkBody(
                "req-1", "up-1", "codex", "sess-1", "/repo", "chat.jpg", "image/jpeg", sha, fakeJpg.length, 0, fakeJpg);
        assertEquals("chunk", chunk.getString("action"));
        assertEquals("up-1", chunk.getString("uploadId"));
        assertFalse(chunk.getString("dataB64").isEmpty());

        JSONObject chatBody = CommandCoordinator.buildPinnedChatWithAttachmentsBody(
                "codex", "sess-1", "/repo", "看看图", "req-1", "up-1", "chat.jpg", "image/jpeg", sha, fakeJpg.length);
        assertEquals("up-1", chatBody.getString("uploadId"));
        assertEquals(1, chatBody.getJSONArray("attachments").length());

        String fallbackPrompt = CommandCoordinator.buildImageUploadFallbackPrompt(
                "帮我看这张发票", new JSONObject().put("error", "http_426"), "合计金额 128.00元");
        assertTrue(fallbackPrompt.contains("合计金额 128.00元"));
        assertTrue(fallbackPrompt.contains("离线识别"));

        // StepLoopGuard 超过 160 字的翻页内容不能因头部相同被误判为死循环
        String sameHead = "{" + "\"ok\":true,\"pkg\":\"demo.app\",\"displayId\":2,\"meta\":\"" + "x".repeat(140) + "\",\"items\":\"";
        CommandCoordinator.StepLoopGuard guard = new CommandCoordinator.StepLoopGuard(20);
        for (int page = 1; page <= 5; page++) {
            CommandCoordinator.StepLoopGuard.Decision d = guard.recordStep(Collections.singletonList(
                    new CommandCoordinator.StepLoopGuard.ToolCallOutcome(
                            "bg_app_session", "{\"op\":\"scroll\"}", sameHead + "第" + page + "页商品清单\"}")));
            assertEquals("Distinct scrolled pages must not trigger stagnation",
                    CommandCoordinator.StepLoopGuard.Decision.CONTINUE, d);
        }

        // 源码关键结构护栏：turnBaseHistoryLen 必须在 put 之前；并发 CAS 锁前置；外层 finally 统一清忙态
        String coordSrc = readMainJava("CommandCoordinator.java").replace("\r\n", "\n");
        int baseLenPos = coordSrc.indexOf("turnBaseHistoryLen = SESSION_HISTORY.length();");
        int putUserPos = coordSrc.indexOf("SESSION_HISTORY.put(new JSONObject()", baseLenPos);
        assertTrue("turnBaseHistoryLen must be captured before putting user turn",
                baseLenPos > 0 && putUserPos > baseLenPos && (putUserPos - baseLenPos) < 120);
        assertTrue("Summary rollback guard must exist", coordSrc.contains("summaryBaseLen = SESSION_HISTORY.length();"));
        assertTrue("Outer finally must clear engine progress and busy state",
                coordSrc.contains("s.onEngineProgressState(false, \"\", \"\", \"\");")
                        && coordSrc.contains("s.onBusyStateChanged(false);"));
    }

    // ==================== 2. HarnessSessionStore 250 事件恢复单调追加 ====================

    @Test
    public void harnessSessionStoreAppendsMonotonicallyBeyond250AndSeparatesWindowFromArchive() throws Exception {
        File root = tempFolder.newFolder("sessions_monotonic");
        HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(root);

        for (int i = 1; i <= 310; i++) {
            HarnessSessionStore.appendTimelineEvent(
                    root,
                    meta.id,
                    i % 2 == 1 ? HarnessSessionStore.TYPE_USER : HarnessSessionStore.TYPE_ASSISTANT,
                    i % 2 == 1 ? "你" : "助手",
                    "事件编号_" + i,
                    true,
                    null);
        }

        // 1. 磁盘与全量读取完整保留全部 310 条（绝不按 250 裁剪覆盖！）
        assertEquals(310, HarnessSessionStore.getTimelineCount(root, meta.id));
        List<HarnessSessionStore.TimelineEvent> full = HarnessSessionStore.loadTimelineEvents(root, meta.id);
        assertEquals(310, full.size());
        assertEquals("事件编号_1", full.get(0).body);
        assertEquals("事件编号_310", full.get(309).body);

        // 2. UI 滑窗与分页读取独立于持久化文件，不改写原归档
        List<HarnessSessionStore.TimelineEvent> window50 = HarnessSessionStore.loadTimelineWindow(root, meta.id, 50);
        assertEquals(50, window50.size());
        assertEquals("事件编号_261", window50.get(0).body);
        assertEquals("事件编号_310", window50.get(49).body);

        List<HarnessSessionStore.TimelineEvent> pageEarlier = HarnessSessionStore.loadTimelinePage(root, meta.id, 100, 25);
        assertEquals(25, pageEarlier.size());
        assertEquals("事件编号_76", pageEarlier.get(0).body);
        assertEquals("事件编号_100", pageEarlier.get(24).body);

        // 3. compactLlmHistory 仅压缩模型上下文，绝不截断覆盖 timeline.jsonl
        JSONArray hist = new JSONArray();
        for (int i = 1; i <= 12; i++) {
            hist.put(new JSONObject().put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text", "U" + i))));
            hist.put(new JSONObject().put("role", "model").put("parts", new JSONArray().put(new JSONObject().put("text", "M" + i))));
        }
        HarnessSessionStore.saveLlmHistory(root, meta.id, hist);
        int removed = HarnessSessionStore.compactLlmHistory(root, meta.id, 4);
        assertTrue(removed > 0);
        assertEquals(311, HarnessSessionStore.getTimelineCount(root, meta.id));

        // 4. 导出保留全量历史（第 1 条和第 310 条都在）
        String exported = HarnessSessionStore.exportSessionMarkdown(root, meta.id);
        assertTrue(exported.contains("事件编号_1"));
        assertTrue(exported.contains("事件编号_310"));
    }

    // ==================== 3. DualMemoryVault 尾部读、稳定 ID、本地时区与过时过滤 ====================

    @Test
    public void dualMemoryVaultReadsTailBeyond256KbUsesStableIdsLocalTimezoneAndFiltersStale() throws Exception {
        File memDir = tempFolder.newFolder("mem_vault");
        File journal = new File(memDir, "journal.jsonl");

        // 1. 构造 > 300KB 的 journal.jsonl，验证尾部最新记忆不会因头部 256KB 截断而永久消失
        String pad = "旧经验记录内容填充".repeat(40);
        try (FileOutputStream fos = new FileOutputStream(journal)) {
            for (int i = 1; i <= 320; i++) {
                JSONObject line = new JSONObject()
                        .put("id", "mem_old_" + i)
                        .put("kind", "experience")
                        .put("title", "历史经验")
                        .put("body", "第" + i + "条历史:" + pad);
                fos.write((line.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            }
            JSONObject latest = new JSONObject()
                    .put("id", "mem_latest_999")
                    .put("kind", "preference")
                    .put("title", "最新习惯")
                    .put("body", "超过256KB后的最新重要记忆条目");
            fos.write((latest.toString() + "\n").getBytes(StandardCharsets.UTF_8));
        }
        assertTrue("journal must exceed 256KB", journal.length() > 262144L);

        List<DualMemoryVault.MemoryCard> cards = DualMemoryVault.loadHumanMemoryCardsFromDir(memDir, "");
        boolean foundLatest = false;
        for (DualMemoryVault.MemoryCard c : cards) {
            if ("mem_latest_999".equals(c.id) && c.text.contains("超过256KB后的最新重要记忆条目")) {
                foundLatest = true;
                break;
            }
        }
        assertTrue("Latest memory beyond 256KB must be visible via tail read", foundLatest);

        // 2. 偏好条目稳定唯一 ID：增删前排条目后，目标偏好 ID 纹丝不动，标过时不发生行号错移
        String mdBefore = "# 个人偏好与习惯\n- [饮食] 避开香菜\n- [出行] 优先高铁\n";
        String mdAfterInsert = "# 个人偏好与习惯\n- [新增] 先看结论\n- [饮食] 避开香菜\n- [出行] 优先高铁\n";
        List<DualMemoryVault.MemoryCard> beforeCards = DualMemoryVault.loadHumanMemoryCardsFromDir(null, mdBefore);
        List<DualMemoryVault.MemoryCard> afterCards = DualMemoryVault.loadHumanMemoryCardsFromDir(null, mdAfterInsert);

        String railIdBefore = "";
        String railIdAfter = "";
        for (DualMemoryVault.MemoryCard c : beforeCards) {
            if ("优先高铁".equals(c.text)) railIdBefore = c.id;
        }
        for (DualMemoryVault.MemoryCard c : afterCards) {
            if ("优先高铁".equals(c.text)) railIdAfter = c.id;
        }
        assertTrue(railIdBefore.startsWith("local_pref_"));
        assertFalse("Stable pref ID must not be plain row number", "local_pref_2".equals(railIdBefore));
        assertEquals("Stable pref ID must survive line shifts", railIdBefore, railIdAfter);

        // 标过时仅命中对应条目，不伤及移位后的其他条目
        File staleDir = tempFolder.newFolder("mem_stale");
        assertTrue(DualMemoryVault.markMemoryCardStaleInDir(staleDir, railIdBefore, "优先高铁", true));
        List<DualMemoryVault.MemoryCard> afterMark = DualMemoryVault.loadHumanMemoryCardsFromDir(staleDir, mdAfterInsert);
        for (DualMemoryVault.MemoryCard c : afterMark) {
            if ("优先高铁".equals(c.text)) assertTrue(c.stale);
            else assertFalse("Unrelated pref must stay active", c.stale);
        }

        // appendUserMdBulletBounded 按整行裁剪，绝不腰斩条目
        StringBuilder hugeMd = new StringBuilder("# 个人偏好与习惯");
        for (int i = 1; i <= 80; i++) {
            hugeMd.append("\n- [偏好] 这是第").append(i).append("条非常完整的用户长期偏好记录内容");
        }
        String bounded = DualMemoryVault.appendUserMdBulletBounded(hugeMd.toString(), "- [新偏好] 末尾完整新条目", 2000);
        assertTrue(bounded.length() <= 2001);
        assertTrue(bounded.contains("- [新偏好] 末尾完整新条目"));
        for (String line : bounded.split("\\r?\\n")) {
            String t = line.trim();
            if (t.isEmpty()) continue;
            assertTrue("No mid-line truncation allowed: " + t, t.startsWith("# ") || t.startsWith("- "));
        }

        // 3. 无时区时间戳按设备本地时区解析（消除 8 小时偏移），带 Z 仍按 UTC
        TimeZone origTz = TimeZone.getDefault();
        try {
            TimeZone.setDefault(TZ_SHANGHAI);
            long naiveMs = DualMemoryVault.parseTimestampStringMs("2026-12-28 10:00:00");
            SimpleDateFormat localFmt = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.ROOT);
            localFmt.setTimeZone(TZ_SHANGHAI);
            long expectedLocal = localFmt.parse("2026-12-28 10:00:00").getTime();
            assertEquals("Naive timestamp must parse in local timezone without 8h drift", expectedLocal, naiveMs);

            long utcMs = DualMemoryVault.parseTimestampStringMs("2026-12-28T10:00:00Z");
            assertEquals(8L * 3600_000L, utcMs - naiveMs);
        } finally {
            TimeZone.setDefault(origTz);
        }

        // 4. FTS 搜索过滤过时条目 + 源码同步更新 SQLite 索引
        JSONArray rawHits = new JSONArray()
                .put(new JSONObject().put("id", "mem_1").put("body", "过时的习惯"))
                .put(new JSONObject().put("id", "mem_2").put("body", "有效的习惯"));
        Set<String> staleKeys = new LinkedHashSet<>(Arrays.asList("id:mem_1", DualMemoryVault.computeMemoryCardKey("mem_1", "过时的习惯")));
        JSONArray filtered = DualMemoryVault.filterStaleSearchHits(rawHits, staleKeys);
        assertEquals(1, filtered.length());
        assertEquals("mem_2", filtered.getJSONObject(0).getString("id"));
        assertTrue(readMainJava("DualMemoryVault.java").contains("syncFtsAfterStaleChange("));
    }

    // ==================== 4. ModelProfileManager 分片流循环读满防重置配置 ====================

    @Test
    public void modelProfileManagerLoopsReadsUntilEofWithoutResettingConfig() throws Exception {
        JSONObject expected = new JSONObject()
                .put("schema", ModelProfileManager.SCHEMA)
                .put("primary", new JSONObject()
                        .put("label", "DeepSeek")
                        .put("baseUrl", "https://api.deepseek.com/v1")
                        .put("model", "deepseek-chat")
                        .put("wireProtocol", ModelProfileManager.PROTO_OPENAI))
                .put("helper", new JSONObject()
                        .put("enabled", true)
                        .put("model", "qwen-vl-max"))
                .put("savedModels", new JSONArray().put("deepseek-chat").put("deepseek-reasoner"));
        final byte[] payload = expected.toString(2).getBytes(StandardCharsets.UTF_8);

        // 模拟单次 fis.read 最多返回 7 字节的极短分片流
        InputStream chunkedStream = new ByteArrayInputStream(payload) {
            @Override
            public synchronized int read(byte[] b, int off, int len) {
                return super.read(b, off, Math.min(len, 7));
            }
        };

        JSONObject parsed = ModelProfileManager.parseProfileStream(chunkedStream);
        assertNotNull("Chunked stream must be fully read and parsed", parsed);
        assertEquals("deepseek-chat", parsed.getJSONObject("primary").getString("model"));
        assertTrue(parsed.getJSONObject("helper").getBoolean("enabled"));
        assertEquals(2, parsed.getJSONArray("savedModels").length());
    }

    // ==================== 5. AiRouterClient 空 tools / 畸形参数 / 清理硬编码 ====================

    @Test
    public void aiRouterClientOmitsEmptyToolsRejectsMalformedArgsAndRemovesLegacyHardcodes() throws Exception {
        JSONArray history = new JSONArray().put(new JSONObject()
                .put("role", "user").put("parts", new JSONArray().put(new JSONObject().put("text", "总结一下"))));

        // 1. 空 tools 绝不塞入 Gemini payload 防 HTTP 400
        JSONObject noToolsPayload = AiRouterClient.buildGeminiRequestBody(
                "sys", history, new JSONArray(), false, "LOW");
        assertFalse("Empty toolDecls must not emit tools field", noToolsPayload.has("tools"));

        JSONArray oneTool = new JSONArray().put(new JSONObject().put("name", "demo_tool"));
        JSONObject withToolsPayload = AiRouterClient.buildGeminiRequestBody(
                "sys", history, oneTool, false, "LOW");
        assertTrue(withToolsPayload.has("tools"));

        // 2. 畸形工具 JSON 参数绝不静默清空为 {} 直接执行，必须标记 argsParseError 供模型自纠
        JSONObject malformedOaiResp = new JSONObject().put("choices", new JSONArray().put(
                new JSONObject().put("message", new JSONObject()
                        .put("role", "assistant")
                        .put("tool_calls", new JSONArray().put(new JSONObject()
                                .put("id", "call_bad_1")
                                .put("type", "function")
                                .put("function", new JSONObject()
                                        .put("name", "run_shell")
                                        .put("arguments", "{\"cmd\":\"rm -rf /tmp/broken")))))));
        JSONObject normalized = AiRouterClient.normalizeOpenAiResponseToGemini(malformedOaiResp);
        JSONObject fc = normalized.getJSONArray("candidates").getJSONObject(0)
                .getJSONObject("content").getJSONArray("parts").getJSONObject(0).getJSONObject("functionCall");
        assertFalse("Malformed arguments must carry argsParseError", fc.optString("argsParseError", "").isEmpty());
        assertTrue(fc.optString("rawArguments", "").contains("rm -rf"));

        String toolErr = CommandCoordinator.buildMalformedToolArgsErrorJson(
                fc.getString("name"), fc.getString("argsParseError"), fc.getString("rawArguments"));
        JSONObject errObj = new JSONObject(toolErr);
        assertFalse(errObj.getBoolean("ok"));
        assertEquals("malformed_tool_arguments", errObj.getString("error"));

        // 3. 清理商业包名、虚构模型与固定端口
        String routerSrc = readMainJava("AiRouterClient.java");
        assertFalse(routerSrc.contains("com.larus.nova"));
        assertFalse(routerSrc.contains("gemini-4"));
        assertFalse(routerSrc.contains("5555"));
        assertTrue(AiRouterClient.supportsGeminiThinking("gemini-2.5-pro"));
        assertFalse(AiRouterClient.supportsGeminiThinking("gemini-2.5-flash-lite"));
    }

    // ==================== 6. FastNluEngine 否定词护栏、收窄词表与移除私有深链 ====================

    @Test
    public void fastNluEngineBlocksNegationsChatHijacksAndPrivateCommercialSchemes() throws Exception {
        String[] negatedCommands = {
                "别定闹钟", "不要开手电筒", "不用进隐身", "先别静音",
                "不要调亮度", "别开勿扰", "千万别定明早7点闹钟", "不想开手电筒"
        };
        for (String cmd : negatedCommands) {
            assertTrue("Negation guard must catch: " + cmd, FastNluEngine.hasNegationGuard(cmd));
            assertTrue("Bypass must protect negated command: " + cmd, FastNluEngine.shouldBypassLocalReflex(cmd));
        }
        assertEquals(FastNluEngine.StealthCommandKind.NONE, FastNluEngine.matchOfflineStealthCommand("不用进隐身"));
        assertEquals(FastNluEngine.StealthCommandKind.NONE, FastNluEngine.matchOfflineStealthCommand("别开隐身模式"));

        // 正常隐身开关与肯定指令保持有效
        assertEquals(FastNluEngine.StealthCommandKind.EXIT, FastNluEngine.matchOfflineStealthCommand("退出隐身模式"));
        assertEquals(FastNluEngine.StealthCommandKind.ENTER, FastNluEngine.matchOfflineStealthCommand("开启隐身模式"));
        assertFalse(FastNluEngine.shouldBypassLocalReflex("打开手电筒"));

        // 普通闲聊不抢跑触发硬件
        String[] casualChat = {
                "昨晚闹钟没响害我迟到了",
                "这个手电筒真亮啊",
                "外面声音太大了真吵",
                "游戏里角色隐身了看不见"
        };
        for (String chat : casualChat) {
            assertTrue("Casual chat must bypass local reflex: " + chat,
                    FastNluEngine.shouldBypassLocalReflex(chat));
        }

        // 源码清除硬编码商业私有深链
        String nluSrc = readMainJava("FastNluEngine.java");
        for (String scheme : Arrays.asList("alipays://", "taobao://", "imeituan://", "bilibili://", "androidamap://")) {
            assertFalse("FastNluEngine must not hardcode private scheme: " + scheme, nluSrc.contains(scheme));
        }
    }

    // ==================== 7. LocalUtilityToolPack 否定句不倒判决策 + PDF ASCII 页眉触发 OCR ====================

    @Test
    public void localUtilityToolPackRejectsNegatedDecisionAndRunsOcrOnAsciiHeaderPdfPages() throws Exception {
        // 1. 否定句绝不倒判成已拍板决策
        for (String negated : Arrays.asList(
                "改成新的不行", "改为方案B不合适", "换成新版不能用", "别改成新的", "决定改成这样走不通")) {
            assertEquals("Negated change must be blocker(1), not decision(0): " + negated,
                    1, LocalUtilityToolPack.briefRank(negated, false));
            LocalUtilityToolPack.UtilityState st = new LocalUtilityToolPack.UtilityState();
            st.setTimeline("room", Collections.singletonList(
                    HarnessV2Contracts.DualSpeedMessage.fromJson(new JSONObject()
                            .put("id", "m1")
                            .put("roomId", "room")
                            .put("threadId", "t1")
                            .put("refVersionId", "v1")
                            .put("actor", "成员")
                            .put("text", negated))));
            HarnessV2Contracts.CatchupBrief brief = LocalUtilityToolPack.fetchReturnCatchup("room", "", null, st);
            assertEquals(1, brief.bullets.size());
            assertEquals("blocker", brief.bullets.get(0).kind);
        }

        // 2. 中文 PDF 遇 ASCII 页眉/页脚/URL/乱码必须触发 OCR 补读中文正文
        assertTrue(LocalUtilityToolPack.isLikelyHeaderFooterOrGarbledPdfText("Page 1"));
        assertTrue(LocalUtilityToolPack.isLikelyHeaderFooterOrGarbledPdfText("- 12 -"));
        assertTrue(LocalUtilityToolPack.isLikelyHeaderFooterOrGarbledPdfText("2026-12-28\nhttps://example.com/doc"));
        assertTrue(LocalUtilityToolPack.isLikelyHeaderFooterOrGarbledPdfText("CONFIDENTIAL\nPage 2 of 8"));
        assertTrue(LocalUtilityToolPack.isLikelyHeaderFooterOrGarbledPdfText("\uFFFD\uFFFD\uFFFDabc"));
        assertFalse(LocalUtilityToolPack.isLikelyHeaderFooterOrGarbledPdfText("PAPER 01489"));
        assertFalse(LocalUtilityToolPack.isLikelyHeaderFooterOrGarbledPdfText("这是正常的中文实验记录正文内容"));

        AtomicInteger ocrCalls = new AtomicInteger(0);
        LocalUtilityToolPack.DocumentReadResult res = LocalUtilityToolPack.readPdfPages(
                tempFolder.newFile("cn_header.pdf"), 600, new LocalUtilityToolPack.PdfPages() {
                    @Override public int count() { return 2; }
                    @Override public String text(int page) {
                        return page == 0 ? "Page 1 of 2\n2026-12-28" : "正常中文正文第2页";
                    }
                    @Override public String ocr(int page, int timeoutMs) {
                        ocrCalls.incrementAndGet();
                        assertEquals(0, page);
                        return "第一页扫描出的中文实验方案正文";
                    }
                });
        assertTrue(res.ok);
        assertEquals(1, ocrCalls.get());
        assertTrue(res.excerpt.contains("第一页扫描出的中文实验方案正文"));
        assertTrue(res.excerpt.contains("正常中文正文第2页"));
        assertEquals(Collections.singletonList(1), res.ocrPages);
    }

    // ==================== 8. TaskSchedulerEngine 四项缺陷修复 ====================

    @Test
    public void taskSchedulerFixesNegatedWorkdayMidnightPastTimeAndBootGraceDispatch() throws Exception {
        // 基准时间：2026-12-27（周日）10:00 Asia/Shanghai
        long base = shanghaiTime(2026, 12, 27, 10, 0);

        // 1. 「不是工作日」绝不判成 WORKDAYS 工作日循环
        assertFalse(TaskSchedulerEngine.hasExplicitRepeatCue("明天不是工作日，上午10点提醒我睡懒觉"));
        TaskSchedulerEngine.ScheduledTask notWorkday = TaskSchedulerEngine.parseNaturalLanguage(
                "明天不是工作日，上午10点提醒我睡懒觉", base, TZ_SHANGHAI);
        assertNotNull(notWorkday);
        assertEquals(TaskSchedulerEngine.RepeatRule.ONCE, notWorkday.repeatRule);
        assertEquals(shanghaiTime(2026, 12, 28, 10, 0), notWorkday.nextTriggerAt);

        // 正向工作日循环依然准确
        TaskSchedulerEngine.ScheduledTask positiveWorkday = TaskSchedulerEngine.parseNaturalLanguage(
                "每个工作日早上8点半提醒我打卡", base, TZ_SHANGHAI);
        assertNotNull(positiveWorkday);
        assertEquals(TaskSchedulerEngine.RepeatRule.WORKDAYS, positiveWorkday.repeatRule);

        // 2. 「晚上12点 / 今晚12点 / 明天晚上12点」解析为当晚 24:00（次日 00:00），绝不判成中午 12:00
        TaskSchedulerEngine.ScheduledTask midnight1 = TaskSchedulerEngine.parseNaturalLanguage(
                "晚上12点提醒我抢票", base, TZ_SHANGHAI);
        assertNotNull(midnight1);
        assertEquals(0, midnight1.hour);
        assertEquals(0, midnight1.minute);
        assertEquals(shanghaiTime(2026, 12, 28, 0, 0), midnight1.nextTriggerAt);

        TaskSchedulerEngine.ScheduledTask midnight2 = TaskSchedulerEngine.parseNaturalLanguage(
                "今晚12点提醒我抢票", base, TZ_SHANGHAI);
        assertNotNull(midnight2);
        assertEquals(shanghaiTime(2026, 12, 28, 0, 0), midnight2.nextTriggerAt);

        TaskSchedulerEngine.ScheduledTask midnight3 = TaskSchedulerEngine.parseNaturalLanguage(
                "明天晚上12点提醒我关机", base, TZ_SHANGHAI);
        assertNotNull(midnight3);
        assertEquals(shanghaiTime(2026, 12, 29, 0, 0), midnight3.nextTriggerAt);

        TaskSchedulerEngine.ScheduledTask noon = TaskSchedulerEngine.parseNaturalLanguage(
                "中午12点提醒我吃饭", base, TZ_SHANGHAI);
        assertNotNull(noon);
        assertEquals(12, noon.hour);
        assertEquals(shanghaiTime(2026, 12, 27, 12, 0), noon.nextTriggerAt);

        // 3. 明确过去时间拒收返回 null，绝不瞬间误响
        assertNull(TaskSchedulerEngine.parseNaturalLanguage("今天早上8点提醒我吃药", base, TZ_SHANGHAI));
        assertNull(TaskSchedulerEngine.parseNaturalLanguage("2025年1月1日9点开会", base, TZ_SHANGHAI));
        assertNull(TaskSchedulerEngine.parseNaturalLanguage("12月27日早上8点提醒我交材料", base, TZ_SHANGHAI));

        // 4. 重启宽限期（10 分钟内）错过单次提醒必须真实补发且仅补发一次
        File storeFile = new File(tempFolder.getRoot(), "boot_grace_tasks.json");
        TaskSchedulerEngine.ScheduledTask missedOnce = TaskSchedulerEngine.parseNaturalLanguage(
                "30分钟后提醒我关火", base, TZ_SHANGHAI);
        assertNotNull(missedOnce);
        TaskSchedulerEngine.upsertTask(storeFile, missedOnce);

        List<String> dispatchedIds = new ArrayList<>();
        long bootAt = missedOnce.nextTriggerAt + 4L * 60_000L; // 晚 4 分钟（在 10 分钟宽限期内）
        TaskSchedulerEngine.BootReloadExecutionResult firstBoot = TaskSchedulerEngine.executeBootReload(
                storeFile, bootAt, TZ_SHANGHAI, t -> true, (t, nowMs, tz) -> dispatchedIds.add(t.id));
        assertEquals(1, firstBoot.missedDispatchedCount);
        assertEquals(Collections.singletonList(missedOnce.id), dispatchedIds);

        // 再次重启绝不重复补发
        TaskSchedulerEngine.BootReloadExecutionResult secondBoot = TaskSchedulerEngine.executeBootReload(
                storeFile, bootAt + 60_000L, TZ_SHANGHAI, t -> true, (t, nowMs, tz) -> dispatchedIds.add(t.id));
        assertEquals(0, secondBoot.missedDispatchedCount);
        assertEquals(1, dispatchedIds.size());
    }

    // ==================== 9. NotificationInfoExtractor 零商业包名与能力驱动 IM ====================

    @Test
    public void notificationInfoExtractorRemovesCommercialPackagesAndUsesNotificationCapabilities() throws Exception {
        String src = readMainJava("NotificationInfoExtractor.java");
        for (String banned : Arrays.asList(
                "com.tencent.mm", "com.tencent.mobileqq", "com.tencent.wework",
                "com.alibaba.android.rimet", "com.ss.android.lark",
                "com.eg.android.AlipayGphone", "com.cainiao.wireless",
                "com.sankuai.meituan", "me.ele", "cn.damai", "ctrip.android.view")) {
            assertFalse("NotificationInfoExtractor must not hardcode commercial package: " + banned,
                    src.contains(banned));
        }

        // 通用包名友好化 + 运行时 PackageManager 缓存覆盖
        assertEquals("Chat Helper", NotificationInfoExtractor.getFriendlyAppName("io.example.chat_helper.app"));
        assertEquals("Order Tracker", NotificationInfoExtractor.getFriendlyAppName("org.demo.orderTracker.android"));
        NotificationInfoExtractor.registerResolvedAppName("io.example.chat_helper.app", "即时聊天");
        assertEquals("即时聊天", NotificationInfoExtractor.getFriendlyAppName("io.example.chat_helper.app"));

        // IM 判定由通知能力（RemoteInput / MessagingStyle / CATEGORY_MESSAGE）驱动
        assertTrue(NotificationInfoExtractor.isInstantMessagingNotification(true, false, null));
        assertTrue(NotificationInfoExtractor.isInstantMessagingNotification(false, true, null));
        assertTrue(NotificationInfoExtractor.isInstantMessagingNotification(false, false, "msg"));
        assertFalse(NotificationInfoExtractor.isInstantMessagingNotification(false, false, "promo"));

        // 原有静态纯函数签名兼容，且可通过运行时观测能力动态识别
        assertFalse(NotificationInfoExtractor.isInstantMessagingPackage("org.demo.opaque"));
        NotificationInfoExtractor.recordObservedImCapability("org.demo.opaque", true);
        assertTrue(NotificationInfoExtractor.isInstantMessagingPackage("org.demo.opaque"));
        assertTrue(NotificationInfoExtractor.isInstantMessagingPackage("com.android.mms"));
    }
}
