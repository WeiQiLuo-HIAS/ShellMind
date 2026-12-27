package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * ShellMind 4.0 纯 JVM 单元测试套件：
 * 1. bg_scroll_collect 无图优先结构化采集：去重合并、连续两页无新增触底判定、stopKeywords 提前停止、
 *    uiautomator XML 文本解析与实体解码、默认无图优先策略、manifest/MCP/skill.md 暴露；
 * 2. AutoStealthGuard 自动场景隐身本能：CATEGORY_GAME、通用金融/支付/游戏包名与标题特征、用户自选清单、
 *    状态机进入暂缓与退出恢复、用户手动隐身覆盖权、零商业包名硬编码守卫；
 * 3. ThemeManager 4.0 亮暗双态定稿色板与系统 uiMode 推导 + MonoIcons 单色线性图标与零彩色 Emoji 守卫；
 * 4. 外置皮层双向记忆同步挂钩：本地记忆卡片与标过时、远端 /api/exoskeleton/memory/cards & mark-stale、
 *    兼容旧中枢 404 静默降级回本地 DualMemoryVault。
 */
public class ShellMindV4Test {

    // ==================== 1. bg_scroll_collect 测试 ====================

    @Test
    public void scrollCollectAccumulatorDedupsStopsAtBottomAndSupportsStopKeywords() {
        BgVirtualDisplayManager.ScrollCollectAccumulator acc =
                new BgVirtualDisplayManager.ScrollCollectAccumulator(100);

        int added1 = acc.mergePage(Arrays.asList("西湖国宾馆 ¥1480", "  杭州君悦   ¥1320 ", "免费取消"), null);
        assertEquals(3, added1);
        assertFalse(acc.reachedBottom);
        assertFalse(acc.shouldStop());

        // 含重复项与仅标点差异的新页面
        int added2 = acc.mergePage(Arrays.asList("西湖国宾馆 ¥1480", "杭州君悦¥1320", "柳莺里酒店 ¥1190"), null);
        assertEquals(1, added2);
        assertEquals(4, acc.getUniqueLinesCount());
        assertEquals(0, acc.consecutiveNoNewPages);

        // 连续第 1 页无新增：尚未触底
        int added3 = acc.mergePage(Arrays.asList("柳莺里酒店 ¥1190", "免费取消"), null);
        assertEquals(0, added3);
        assertFalse(acc.reachedBottom);
        assertFalse(acc.shouldStop());

        // 连续第 2 页无新增：判定触底自动停止
        int added4 = acc.mergePage(Arrays.asList("西湖国宾馆 ¥1480"), null);
        assertEquals(0, added4);
        assertTrue(acc.reachedBottom);
        assertTrue(acc.shouldStop());
        assertEquals(4, acc.pagesScanned);
        assertEquals(4, acc.toItemsJsonArray().length());
        assertTrue(acc.toCollectedText().contains("柳莺里酒店 ¥1190"));

        // stopKeywords 命中即提前停止
        BgVirtualDisplayManager.ScrollCollectAccumulator kwAcc =
                new BgVirtualDisplayManager.ScrollCollectAccumulator(100);
        kwAcc.mergePage(Arrays.asList("第一条商品", "没有更多了"), Collections.singletonList("没有更多"));
        assertTrue(kwAcc.shouldStop());
        assertEquals("没有更多", kwAcc.stoppedByKeyword);
    }

    @Test
    public void scrollCollectParsesUiAutomatorXmlAndEnforcesTextFirstNoImageDefault() throws Exception {
        String sampleXml = "<?xml version='1.0' encoding='UTF-8' standalone='yes' ?>"
                + "<hierarchy rotation=\"0\">"
                + "  <node text=\"含税总价 &amp; 明细\" content-desc=\"\" />"
                + "  <node text=\"\" content-desc=\"双早 &lt;可免费取消&gt;\" />"
                + "  <node text=\"含税总价 &amp; 明细\" content-desc=\"&#165;1320\" />"
                + "</hierarchy>";

        List<String> parsed = BgVirtualDisplayManager.parseUiAutomatorXmlTexts(sampleXml, 50);
        assertEquals(3, parsed.size());
        assertEquals("含税总价 & 明细", parsed.get(0));
        assertEquals("双早 <可免费取消>", parsed.get(1));
        assertEquals("¥1320", parsed.get(2));

        // 严格无图优先策略
        assertFalse("有可读文本且未显式要求截图时，默认严禁附图",
                BgVirtualDisplayManager.shouldAttachScrollCollectFallbackImage(5, new JSONObject()));
        assertTrue("显式 includeScreenshot=true 时允许附图",
                BgVirtualDisplayManager.shouldAttachScrollCollectFallbackImage(
                        5, new JSONObject().put("includeScreenshot", true)));
        assertTrue("0 文本且未显式禁用截图时附 1 张兜底图",
                BgVirtualDisplayManager.shouldAttachScrollCollectFallbackImage(0, new JSONObject()));
        assertFalse("0 文本但调用方显式传 includeScreenshot=false 时不强制附图",
                BgVirtualDisplayManager.shouldAttachScrollCollectFallbackImage(
                        0, new JSONObject().put("includeScreenshot", false)));

        // 操作名归一化与全链路暴露（manifest / MCP / skill.md）
        assertEquals("bg_scroll_collect", BgVirtualDisplayManager.normalizeOp("scroll_collect"));
        assertEquals("bg_scroll_collect", BgVirtualDisplayManager.normalizeOp("bg_scroll_collect"));
        assertEquals("bg_scroll_collect", MobileCompanionServer.mapMcpToolToMobileOp("mobile_scroll_collect"));

        JSONObject manifest = BgVirtualDisplayManager.buildCompanionManifest(null, 8953, new JSONArray());
        assertTrue("manifest opsMap must expose bg_scroll_collect",
                manifest.getJSONObject("opsMap").has("bg_scroll_collect"));
        JSONArray mcpTools = MobileCompanionServer.buildMcpToolsList();
        boolean foundScrollTool = false;
        for (int i = 0; i < mcpTools.length(); i++) {
            JSONObject t = mcpTools.getJSONObject(i);
            if ("mobile_scroll_collect".equals(t.getString("name"))) {
                foundScrollTool = true;
                JSONObject props = t.getJSONObject("inputSchema").getJSONObject("properties");
                assertTrue(props.has("maxPages"));
                assertTrue(props.has("direction"));
                assertTrue(props.has("stopKeywords"));
                assertTrue(props.has("includeScreenshot"));
            }
        }
        assertTrue("MCP tools/list must include mobile_scroll_collect", foundScrollTool);

        String skillMd = MobileCompanionServer.buildDynamicSkillMarkdown(8953, new JSONArray(), manifest);
        assertTrue("skill.md must document mobile_scroll_collect", skillMd.contains("mobile_scroll_collect"));
    }

    // ==================== 2. AutoStealthGuard 自动场景隐身本能测试 ====================

    @Test
    public void autoStealthGuardDetectsGamesFinanceCustomAndRespectsManualOverride() throws Exception {
        Set<String> custom = new HashSet<>(Arrays.asList("org.example.customvault", "org.example.ebank"));

        // 1. 宽泛金融/钱包/账单/游戏包名与标题若未在隐私黑名单勾选，绝不误触发自动隐身或强关无障碍
        assertFalse(AutoStealthGuard.shouldAutoStealth(
                "org.example.sandbox", AutoStealthGuard.CATEGORY_GAME_COMPAT, "普通应用", null));
        assertFalse(AutoStealthGuard.shouldAutoStealth(
                "org.example.mobilebank.app", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "App", null));
        assertFalse(AutoStealthGuard.shouldAutoStealth(
                "org.example.plain", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "账单与金融资讯", null));
        assertFalse(AutoStealthGuard.shouldAutoStealth(
                "org.example.wallet.core", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "电子钱包说明", null));

        // 2. 隐身盾认 (a) 用户在隐私黑名单中显式勾选的 App
        assertTrue(AutoStealthGuard.shouldAutoStealth(
                "org.example.customvault", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "记事本", custom));
        assertEquals("custom", AutoStealthGuard.evaluate(
                "org.example.ebank", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "手机银行", custom).category);

        // 3. 隐身盾认 (b) 真正的密码输入框或付款确认弹窗；普通含“账单/钱包/金融”文本绝不误触发
        assertTrue(AutoStealthGuard.evaluateWithControlState(
                "org.example.shop", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "商城", null, true, "").shouldStealth);
        assertEquals("sensitive_control", AutoStealthGuard.evaluateWithControlState(
                "org.example.shop", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "商城", null, false, "确认付款").category);
        assertTrue(AutoStealthGuard.evaluateWithControlState(
                "org.example.shop", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "商城", null, false, "请输入支付密码").shouldStealth);
        assertFalse(AutoStealthGuard.evaluateWithControlState(
                "org.example.notes", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "账单笔记", null, false, "本月钱包账单与金融理财总结").shouldStealth);

        // 4. 普通生活应用与本应用放行
        assertFalse(AutoStealthGuard.shouldAutoStealth(
                "org.example.notes", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "随手笔记", custom));
        assertFalse(AutoStealthGuard.shouldAutoStealth(
                "io.github.shellmind", AutoStealthGuard.CATEGORY_GAME_COMPAT, "ShellMind", custom));

        // 5. 确定性状态机：切入显式黑名单自动暂缓，退出后按需恢复；但若用户手动锁隐身则绝不擅自恢复
        AutoStealthGuard.RuntimeState sm = new AutoStealthGuard.RuntimeState();
        AutoStealthGuard.Decision bankHit = AutoStealthGuard.evaluate(
                "org.example.ebank", -1, "手机银行", custom);
        AutoStealthGuard.Decision normalApp = AutoStealthGuard.evaluate(
                "org.example.reader", -1, "阅读器", custom);

        assertEquals("enter_auto_stealth", sm.onForegroundEvaluated(true, "org.example.ebank", bankHit).action);
        assertTrue(sm.isAutoStealthActive());
        assertEquals("noop", sm.onForegroundEvaluated(true, "org.example.ebank", bankHit).action);
        assertEquals("exit_auto_stealth", sm.onForegroundEvaluated(true, "org.example.reader", normalApp).action);
        assertFalse(sm.isAutoStealthActive());

        // 用户手动开启隐身后切入切出，不得自动退出隐身
        sm.setManualStealthLocked(true);
        assertEquals("noop", sm.onForegroundEvaluated(true, "org.example.ebank", bankHit).action);
        assertEquals("noop", sm.onForegroundEvaluated(true, "org.example.reader", normalApp).action);
        assertTrue(sm.isManualStealthLocked());

        // 6. AutoStealthGuard 源码零商业包名硬编码守卫
        String guardSrc = readMainFile("java/io/github/shellmind/AutoStealthGuard.java").toLowerCase(Locale.ROOT);
        for (String commercial : Arrays.asList("tencent", "alipay", "icbc", "cmb", "ccb", "mihoyo", "netease", "meituan")) {
            assertFalse("AutoStealthGuard must have zero hardcoded commercial token: " + commercial,
                    guardSrc.contains(commercial));
        }
    }

    // ==================== 3. ThemeManager 4.0 亮暗色板 & 零彩色 Emoji 守卫 ====================

    @Test
    public void themeManagerV4PalettesAndUiModeResolutionMatchDesignSpec() {
        ThemeManager light = ThemeManager.resolveForUiMode(ThemeManager.MODE_SYSTEM, false);
        assertFalse(light.isDark);
        assertEquals("#F7F7F5", light.bg);
        assertEquals("#FFFFFF", light.surface);
        assertEquals("#F1F0EA", light.inputBg);
        assertEquals("#1E201E", light.textPrimary);
        assertEquals("#646A65", light.textSecondary);
        assertEquals("#E5E4DF", light.border);
        assertEquals("#1F6F5B", light.primaryBtnBg);
        assertEquals("#FFFFFF", light.primaryBtnFg);

        ThemeManager dark = ThemeManager.resolveForUiMode(ThemeManager.MODE_SYSTEM, true);
        assertTrue(dark.isDark);
        assertEquals("#141716", dark.bg);
        assertEquals("#1D211F", dark.surface);
        assertEquals("#252B28", dark.inputBg);
        assertEquals("#ECEEEB", dark.textPrimary);
        assertEquals("#99A39E", dark.textSecondary);
        assertEquals("#2E3532", dark.border);
        assertEquals("#3BA387", dark.primaryBtnBg);
        assertEquals("#0E1412", dark.primaryBtnFg);

        // 显式模式覆盖系统 uiMode
        assertFalse(ThemeManager.resolveForUiMode(ThemeManager.MODE_LIGHT, true).isDark);
        assertTrue(ThemeManager.resolveForUiMode(ThemeManager.MODE_DARK, false).isDark);

        // 语义克制色
        assertEquals("#22A06B", ThemeManager.SEMANTIC_GREEN);
        assertEquals("#D97706", ThemeManager.SEMANTIC_AMBER);
        assertEquals("#DC2626", ThemeManager.SEMANTIC_RED);
    }

    @Test
    public void activityMainXmlAndDemoHtmlContainZeroColorEmoji() throws Exception {
        assertTrue(MonoIcons.containsColorEmoji("💬 对话"));
        assertFalse(MonoIcons.containsColorEmoji("已连上电脑 · 随身助理"));
        assertEquals("电脑联动", MonoIcons.stripColorEmoji("🖥 电脑联动"));
        assertTrue("MonoIcons should provide full vector icon catalog", MonoIcons.Icon.values().length >= 20);

        String layoutXml = readMainFile("res/layout/activity_main.xml");
        assertFalse("activity_main.xml must have zero color emoji", MonoIcons.containsColorEmoji(layoutXml));
        assertTrue("activity_main.xml must include single-row topBar", layoutXml.contains("android:id=\"@+id/topBar\""));
        assertTrue("activity_main.xml must include mobileDrawerHost", layoutXml.contains("android:id=\"@+id/mobileDrawerHost\""));
        assertTrue("activity_main.xml must include tabletDrawerHost", layoutXml.contains("android:id=\"@+id/tabletDrawerHost\""));
        assertTrue("activity_main.xml must include tabletPreviewPane", layoutXml.contains("android:id=\"@+id/tabletPreviewPane\""));
        assertFalse("Old 2x3 tabBar must be removed from activity_main.xml", layoutXml.contains("@+id/tabBar"));
        assertFalse("Old permanent btnMode must be removed from activity_main.xml", layoutXml.contains("@+id/btnMode"));

        String demoHtml = readRepoFile("docs/demo/index.html");
        assertFalse("docs/demo/index.html must have zero color emoji", MonoIcons.containsColorEmoji(demoHtml));
        assertTrue("docs/demo/index.html must align with ShellMind 4.3 warm-paper light palette", demoHtml.contains("#F7F7F5"));
        assertTrue("docs/demo/index.html must align with ShellMind 4.3 dark palette", demoHtml.contains("#141716"));

        String manifestXml = readMainFile("AndroidManifest.xml");
        assertTrue("Manifest must support ACTION_SEND share intake", manifestXml.contains("android.intent.action.SEND"));
        assertTrue("Manifest must declare uiMode in configChanges", manifestXml.contains("uiMode"));
    }

    // ==================== 4. 外置皮层双向记忆同步与 404 静默降级测试 ====================

    @Test
    public void memoryVaultAndExoMemorySyncWorkAndGracefullyFallbackOn404() throws Exception {
        // 1. 本地记忆卡片加载、标过时与语义匹配
        File tempDir = Files.createTempDirectory("sm_v4_mem_test").toFile();
        try {
            String md = "# 偏好\n- [个人习惯] 订酒店优先靠近地铁、支持免费取消的房型\n- [工作偏好] 报价单默认保留含税总价与原版本备份\n";
            List<DualMemoryVault.MemoryCard> local = DualMemoryVault.loadHumanMemoryCardsFromDir(tempDir, md);
            assertEquals(2, local.size());
            assertFalse(local.get(0).stale);

            List<DualMemoryVault.MemoryCard> matched = DualMemoryVault.matchReferencedCards(
                    local, "帮我核对西湖酒店报价单并查一下周六房型", 3);
            assertEquals(2, matched.size());

            assertTrue(DualMemoryVault.markMemoryCardStaleInDir(tempDir, local.get(0).id, local.get(0).text, true));
            List<DualMemoryVault.MemoryCard> afterStale = DualMemoryVault.loadHumanMemoryCardsFromDir(tempDir, md);
            assertTrue(afterStale.get(0).stale);
            assertFalse(afterStale.get(1).stale);

            // 过时条目不再参与匹配
            List<DualMemoryVault.MemoryCard> matchedAfter = DualMemoryVault.matchReferencedCards(
                    afterStale, "帮我核对西湖酒店报价单并查一下周六房型", 3);
            assertEquals(1, matchedAfter.size());
        } finally {
            for (File f : tempDir.listFiles() != null ? tempDir.listFiles() : new File[0]) {
                f.delete();
            }
            tempDir.delete();
        }

        // 2. Origin 解析
        assertEquals("http://127.0.0.1:8952",
                ExoRemoteClient.resolveExoskeletonOriginUrl("http://127.0.0.1:8952/api/workbench-v2"));

        // 3. 模拟支持新接口的电脑中枢
        final AtomicReference<String> receivedMarkBody = new AtomicReference<>("");
        try (ServerSocket ss = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            Thread serverThread = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket sock = ss.accept()) {
                        String[] req = readSimpleHttp(sock);
                        if (req == null) continue;
                        if (req[0].startsWith("GET /api/exoskeleton/memory/cards")) {
                            String json = new JSONObject()
                                    .put("ok", true)
                                    .put("cards", new JSONArray()
                                            .put(new JSONObject()
                                                    .put("id", "desk_m1")
                                                    .put("text", "周末非紧急事务安静汇总，不弹窗打扰")
                                                    .put("category", "提醒方式")
                                                    .put("stale", false)))
                                    .toString();
                            writeSimpleJson(sock, 200, json);
                        } else if (req[0].startsWith("POST /api/exoskeleton/memory/mark-stale")) {
                            receivedMarkBody.set(req[1]);
                            writeSimpleJson(sock, 200, "{\"ok\":true}");
                        } else {
                            writeSimpleJson(sock, 404, "{\"error\":\"not_found\"}");
                        }
                    } catch (Throwable ignored) {
                        if (ss.isClosed()) break;
                    }
                }
            }, "test-exo-mem-ok");
            serverThread.setDaemon(true);
            serverThread.start();

            String hubUrl = "http://127.0.0.1:" + ss.getLocalPort() + "/api/workbench-v2";
            ExoRemoteClient.MemoryCardsSyncResult fetchRes =
                    ExoRemoteClient.fetchExoskeletonMemoryCardsFromUrl(null, hubUrl, "tok_mem_1");
            assertTrue(fetchRes.ok);
            assertFalse(fetchRes.fallbackLocal);
            assertEquals(1, fetchRes.cards.size());
            assertEquals("desk_m1", fetchRes.cards.get(0).id);

            ExoRemoteClient.MemoryMarkStaleResult markRes =
                    ExoRemoteClient.syncMemoryCardMarkStaleToUrl(
                            null, hubUrl, "tok_mem_1", "desk_m1", "周末非紧急事务安静汇总，不弹窗打扰", true);
            assertTrue(markRes.synced);
            assertFalse(markRes.fallbackLocal);
            assertTrue(receivedMarkBody.get().contains("desk_m1"));
        }

        // 4. 模拟旧版电脑中枢返回 404：静默降级回本地 DualMemoryVault，绝不抛错
        try (ServerSocket legacySs = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            Thread legacyThread = new Thread(() -> {
                while (!legacySs.isClosed()) {
                    try (Socket sock = legacySs.accept()) {
                        readSimpleHttp(sock);
                        writeSimpleJson(sock, 404, "{\"error\":\"not_found\"}");
                    } catch (Throwable ignored) {
                        if (legacySs.isClosed()) break;
                    }
                }
            }, "test-exo-mem-404");
            legacyThread.setDaemon(true);
            legacyThread.start();

            String legacyHub = "http://127.0.0.1:" + legacySs.getLocalPort() + "/api/workbench-v2";
            ExoRemoteClient.MemoryCardsSyncResult fetch404 =
                    ExoRemoteClient.fetchExoskeletonMemoryCardsFromUrl(null, legacyHub, "tok_old");
            assertFalse(fetch404.ok);
            assertTrue("404 must silently fall back to local memory", fetch404.fallbackLocal);
            assertEquals(404, fetch404.httpCode);

            ExoRemoteClient.MemoryMarkStaleResult mark404 =
                    ExoRemoteClient.syncMemoryCardMarkStaleToUrl(null, legacyHub, "tok_old", "m1", "偏好", true);
            assertFalse(mark404.synced);
            assertTrue("404 mark-stale must silently fall back to local", mark404.fallbackLocal);
            assertEquals(404, mark404.httpCode);
        }
    }

    @Test
    public void bgScrollCollectExposedInLocalToolsAndArgsMergedCleanly() throws Exception {
        JSONArray tools = AiRouterClient.buildToolDeclarations(null, false, "");
        JSONObject found = null;
        for (int i = 0; i < tools.length(); i++) {
            JSONObject t = tools.optJSONObject(i);
            if (t != null && "bg_scroll_collect".equals(t.optString("name", ""))) {
                found = t;
                break;
            }
        }
        assertNotNull("Local AI tool declarations must expose standalone bg_scroll_collect", found);
        JSONObject props = found.getJSONObject("parameters").getJSONObject("properties");
        assertTrue(props.has("app"));
        assertTrue(props.has("packageName"));
        assertTrue(props.has("query"));
        assertTrue(props.has("maxPages"));
        assertTrue(props.has("direction"));
        assertTrue(props.has("stopKeywords"));
        assertTrue(props.has("includeScreenshot"));

        JSONObject merged = CommandCoordinator.mergeBgSessionArgs(new JSONObject()
                .put("app", "备忘录")
                .put("maxPages", 6)
                .put("direction", "down")
                .put("stopKeywords", new JSONArray().put("已经到底"))
                .put("includeScreenshot", false));
        assertEquals("备忘录", merged.optString("app"));
        assertEquals(6, merged.optInt("maxPages"));
        assertEquals("down", merged.optString("direction"));
        assertFalse(merged.optBoolean("includeScreenshot", true));
        assertEquals(1, merged.getJSONArray("stopKeywords").length());
    }

    // ==================== 5. 黑盒验收 4 项修复回归测试 ====================

    @Test
    public void parseRemoteMemoryCardsFlatWithIsoTimestampAndDisplayText() throws Exception {
        String desktopJson = new JSONObject()
                .put("ok", true)
                .put("cards", new JSONArray()
                        .put(new JSONObject()
                                .put("id", "cortex/domains/travel.md")
                                .put("path", "cortex/domains/travel.md")
                                .put("title", "出行偏好")
                                .put("summary", "优先高铁与地铁，酒店要靠近地铁且可免费取消")
                                .put("text", "出行偏好：优先高铁与地铁，酒店要靠近地铁且可免费取消")
                                .put("category", "domain")
                                .put("domain", "travel")
                                .put("status", "active")
                                .put("stale", false)
                                .put("updatedAt", "2026-12-17T14:57:49.123Z"))
                        .put(new JSONObject()
                                .put("id", "cortex/archive/old_rule.md")
                                .put("path", "cortex/archive/old_rule.md")
                                .put("title", "旧报销流程")
                                .put("summary", "纸质发票月底前提交")
                                .put("category", "archive")
                                .put("status", "archived")
                                .put("updatedAt", "2026-12-10T08:30:00Z"))
                        .put(new JSONObject()
                                .put("path", "cortex/canon/style.md")
                                .put("title", "沟通风格")
                                .put("summary", "先给结论再列要点")
                                .put("category", "canon")
                                .put("status", "active")
                                .put("updatedAtMs", 1797519469500L)))
                .toString();

        List<DualMemoryVault.MemoryCard> cards = DualMemoryVault.parseRemoteMemoryCardsJson(desktopJson);
        assertEquals(3, cards.size());

        DualMemoryVault.MemoryCard c0 = cards.get(0);
        assertEquals("cortex/domains/travel.md", c0.id);
        assertEquals("cortex/domains/travel.md", c0.remotePath);
        assertTrue(c0.isDesktopCortexCard());
        assertEquals("出行偏好\n优先高铁与地铁，酒店要靠近地铁且可免费取消", c0.text);
        assertFalse(c0.stale);
        assertEquals(1797519469123L, c0.updatedAt);

        DualMemoryVault.MemoryCard c1 = cards.get(1);
        assertEquals("cortex/archive/old_rule.md", c1.remotePath);
        assertTrue("status=archived must be marked stale", c1.stale);
        assertEquals(1796891400000L, c1.updatedAt);

        DualMemoryVault.MemoryCard c2 = cards.get(2);
        assertEquals("cortex/canon/style.md", c2.id);
        assertEquals("cortex/canon/style.md", c2.remotePath);
        assertTrue(c2.isDesktopCortexCard());
        assertEquals(1797519469500L, c2.updatedAt);
        assertFalse(c2.stale);
    }

    @Test
    public void parseRemoteMemoryCardsGroupedFallbackMarksArchiveStale() throws Exception {
        // 无顶层 cards（或 cards 为空数组）时自动回退遍历 canon / domains / playbooks / archive
        String groupedJson = new JSONObject()
                .put("ok", true)
                .put("cards", new JSONArray())
                .put("canon", new JSONArray()
                        .put(new JSONObject()
                                .put("path", "cortex/canon/principles.md")
                                .put("title", "核心原则")
                                .put("summary", "表达保持简洁平实")
                                .put("updatedAt", "2026-12-17T01:02:03Z")))
                .put("domains", new JSONArray()
                        .put(new JSONObject()
                                .put("path", "cortex/domains/diet.md")
                                .put("title", "饮食偏好")
                                .put("summary", "避开太辣的菜")
                                .put("updatedAt", "2026-12-17T02:03:04Z")))
                .put("playbooks", new JSONArray()
                        .put(new JSONObject()
                                .put("path", "cortex/playbooks/weekly.md")
                                .put("title", "周报流程")
                                .put("summary", "周五下午整理本周产出")
                                .put("updatedAt", "2026-12-17T03:04:05Z")))
                .put("archive", new JSONArray()
                        .put(new JSONObject()
                                .put("path", "cortex/archive/legacy_vpn.md")
                                .put("title", "旧办公网络")
                                .put("summary", "已停用的旧线路")
                                .put("updatedAt", "2026-11-01T00:00:00Z")))
                .toString();

        List<DualMemoryVault.MemoryCard> cards = DualMemoryVault.parseRemoteMemoryCardsJson(groupedJson);
        assertEquals(4, cards.size());
        assertEquals("cortex/canon/principles.md", cards.get(0).remotePath);
        assertFalse(cards.get(0).stale);
        assertEquals("cortex/domains/diet.md", cards.get(1).remotePath);
        assertFalse(cards.get(1).stale);
        assertEquals("cortex/playbooks/weekly.md", cards.get(2).remotePath);
        assertFalse(cards.get(2).stale);
        assertEquals("cortex/archive/legacy_vpn.md", cards.get(3).remotePath);
        assertTrue("Cards from archive group must default to stale=true", cards.get(3).stale);
    }

    @Test
    public void exoRemoteClientMarkStalePayloadIncludesRealCortexPath() throws Exception {
        JSONObject payload = ExoRemoteClient.buildMemoryMarkStalePayload(
                "cortex/domains/foo.md", "cortex/domains/foo.md", "偏好内容", true);
        assertEquals("cortex/domains/foo.md", payload.getString("path"));
        assertEquals("cortex/domains/foo.md", payload.getString("id"));
        assertEquals("cortex/domains/foo.md", payload.getString("cardId"));
        assertEquals("偏好内容", payload.getString("text"));
        assertTrue(payload.getBoolean("stale"));
        assertEquals("shellmind-mobile", payload.getString("source"));

        // 本地手记卡片不具备 cortex/ 路径，isDesktopCortexCard() 必须为 false
        DualMemoryVault.MemoryCard localCard = new DualMemoryVault.MemoryCard(
                "local_pref_1", "推荐餐厅时避开太辣的菜", "个人习惯", "local", false, System.currentTimeMillis());
        assertFalse(localCard.isDesktopCortexCard());

        // 端到端 HTTP 验证 POST /api/exoskeleton/memory/mark-stale 携带 path 字段
        final AtomicReference<String> receivedBody = new AtomicReference<>("");
        try (ServerSocket ss = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            Thread t = new Thread(() -> {
                try (Socket sock = ss.accept()) {
                    String[] req = readSimpleHttp(sock);
                    if (req != null && req[0].startsWith("POST /api/exoskeleton/memory/mark-stale")) {
                        receivedBody.set(req[1]);
                        writeSimpleJson(sock, 200, "{\"ok\":true}");
                    }
                } catch (Throwable ignored) {}
            }, "test-exo-mark-stale-path");
            t.setDaemon(true);
            t.start();

            String hubUrl = "http://127.0.0.1:" + ss.getLocalPort() + "/api/workbench-v2";
            ExoRemoteClient.MemoryMarkStaleResult res = ExoRemoteClient.syncMemoryCardMarkStaleToUrl(
                    null, hubUrl, "tok_path_1",
                    "cortex/domains/foo.md", "cortex/domains/foo.md", "不再沿用旧规则", true);
            assertTrue(res.synced);
            JSONObject sent = new JSONObject(receivedBody.get());
            assertEquals("cortex/domains/foo.md", sent.getString("path"));
            assertEquals("cortex/domains/foo.md", sent.getString("id"));
            assertTrue(sent.getBoolean("stale"));
        }
    }

    @Test
    public void offlineQuickPocketNoteInterceptsPickupCodeZeroKeyAndWritesVault() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v4_pocket_fast").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir);

            // 1. 冷启动第一个示例芯片：零网络、零 API 密钥直接命中并落盘「随手暂存」
            FastNluEngine.FastResult r1 = FastNluEngine.tryExecuteLocal(
                    ctx, "帮我记个取件码：菜鸟驿站 4-2-1088");
            assertTrue("Pickup code chip must be intercepted locally", r1.matched);
            assertFalse("Reply badge must contain zero color emoji", MonoIcons.containsColorEmoji(r1.badge));
            assertFalse("Reply summary must contain zero color emoji", MonoIcons.containsColorEmoji(r1.summary));
            assertTrue(r1.summary.contains("临时备忘"));
            assertTrue(r1.summary.contains("菜鸟驿站 4-2-1088"));

            // 2. 含 BYPASS_CUES 词汇（如“看”“找”）的明确速记依然稳定命中
            FastNluEngine.FastResult r2 = FastNluEngine.tryExecuteLocal(
                    ctx, "帮我记一下：明天找张医生看牙");
            assertTrue("Explicit quick note with '找/看' must still hit locally", r2.matched);
            assertTrue(r2.summary.contains("明天找张医生看牙"));

            // 3. 「备忘」前缀直通
            FastNluEngine.FastResult r3 = FastNluEngine.tryExecuteLocal(
                    ctx, "备忘：周三带身份证");
            assertTrue(r3.matched);
            assertTrue(r3.summary.contains("周三带身份证"));

            // 验证 DualMemoryVault 真实持久化 3 条活跃暂存记录
            JSONArray pocket = DualMemoryVault.loadPocketItems(ctx, true);
            assertEquals(3, pocket.length());
            String dumped = pocket.toString();
            assertTrue(dumped.contains("菜鸟驿站 4-2-1088"));
            assertTrue(dumped.contains("明天找张医生看牙"));
            assertTrue(dumped.contains("周三带身份证"));

            // 4. 询问句和长期偏好声明不应被速记误拦
            assertNull(FastNluEngine.extractQuickPocketNoteBody("怎么记取件码？"));
            assertNull(FastNluEngine.extractQuickPocketNoteBody("以后记住我不喜欢吃辣"));
        } finally {
            File[] files = tmpDir.listFiles();
            if (files != null) {
                for (File f : files) f.delete();
            }
            tmpDir.delete();
        }
    }

    @Test
    public void selfExplainGuideAndFallbackWarnHaveZeroColorEmojiZeroDoubleSpaceAndV4Entries() throws Exception {
        String[] legacyTokens = {
                "顶部「电脑联动」", "右上角", "最左边的", "六大按钮", "体检授权", "能力清单", "备忘习惯"
        };
        List<String> samples = Arrays.asList(
                SelfExplainGuide.buildSystemPromptGuideBlock(),
                SelfExplainGuide.tryBuildOfflineGuideReply(SelfExplainGuide.WELCOME_NOVICE_PROMPT),
                SelfExplainGuide.tryBuildOfflineGuideReply(SelfExplainGuide.CONNECT_PC_HELP_PROMPT),
                SelfExplainGuide.tryBuildOfflineGuideReply("后台小屏幕怎么开？"),
                SelfExplainGuide.tryBuildOfflineGuideReply("悬浮球权限怎么开"),
                CommandCoordinator.buildUnconfiguredFallbackWarn("auto"),
                CommandCoordinator.buildUnconfiguredFallbackWarn("local_only")
        );
        java.util.regex.Pattern inlineDoubleSpace = java.util.regex.Pattern.compile("\\S {2,}\\S");
        for (int i = 0; i < samples.size(); i++) {
            String s = samples.get(i);
            assertNotNull(s);
            assertFalse("Must have zero color emoji: " + s, MonoIcons.containsColorEmoji(s));
            assertFalse("Must not contain inline double spaces: " + s, inlineDoubleSpace.matcher(s).find());
            if (i > 0) {
                // 所有面向用户的回复和提示连任意双空格也不允许
                assertFalse("User-facing reply must not contain double spaces: " + s, s.contains("  "));
            }
            for (String legacy : legacyTokens) {
                assertFalse("Must not contain legacy 3.x UI copy [" + legacy + "]: " + s, s.contains(legacy));
            }
        }
        String warnAuto = CommandCoordinator.buildUnconfiguredFallbackWarn("auto");
        assertTrue("Unconfigured fallback warning should stay ultra-short (<= 65 chars), actual=" + warnAuto.length(),
                warnAuto.length() <= 65);
        assertTrue(warnAuto.contains("连上电脑"));
        assertTrue(warnAuto.contains("手机模型"));
        assertTrue(warnAuto.contains("不用买密钥"));

        // 确认 MainActivity 配对确认弹窗已去掉彩色 emoji
        String mainSrc = readMainFile("java/io/github/shellmind/MainActivity.java");
        int idx = mainSrc.indexOf("private void showIncomingPairApprovalDialog");
        assertTrue(idx > 0);
        String pairMethod = mainSrc.substring(idx, Math.min(mainSrc.length(), idx + 2200));
        assertFalse("Pair confirmation dialog must have zero color emoji", MonoIcons.containsColorEmoji(pairMethod));
        assertTrue(pairMethod.contains("\"电脑连接确认\""));
        assertTrue(pairMethod.contains("\"允许\""));
        assertTrue(pairMethod.contains("\"拒绝\""));
    }

    // ==================== 6. BYOT 零服务器远程网页通道与安全双向回呼单测 ====================

    @Test
    public void remoteChannelValidatesHttpsAndRejectsDangerousSchemes() throws Exception {
        // 合法 https 与本地回环/私网测试地址放行
        assertEquals("https://remote.example.org/session?room=42",
                RemoteWebChannelManager.sanitizeAndValidateUrl("  https://remote.example.org/session?room=42  "));
        assertEquals("http://127.0.0.1:8080/chat",
                RemoteWebChannelManager.sanitizeAndValidateUrl("http://127.0.0.1:8080/chat"));
        assertEquals("http://localhost:3000/ui",
                RemoteWebChannelManager.sanitizeAndValidateUrl("http://localhost:3000/ui"));

        // 危险协议、公网明文 http、空串与含控制字符地址全部拦截
        String[] rejected = {
                "", "   ", null,
                "javascript:alert(1)",
                "JAVASCRIPT:void(0)",
                "file:///etc/passwd",
                "content://sms/inbox",
                "data:text/html,<script>alert(1)</script>",
                "intent://scan/#Intent;end",
                "http://public.example.org/chat",
                "https://remote.example.org/a\nb",
                "https://remote.example.org/with space"
        };
        for (String bad : rejected) {
            assertEquals("Must reject unsafe URL: " + bad,
                    "", RemoteWebChannelManager.sanitizeAndValidateUrl(bad));
            assertFalse(RemoteWebChannelManager.isValidUrl(bad));
        }

        // 从剪贴板混排文案提取有效链接
        assertEquals("https://remote.example.org/s/abc",
                RemoteWebChannelManager.extractFirstValidUrlFromText(
                        "这是电脑远程地址：https://remote.example.org/s/abc，直接打开即可。"));
        assertEquals("",
                RemoteWebChannelManager.extractFirstValidUrlFromText("试试 javascript:alert(1) 吧"));

        // 持久化读写验证（不含任何账号凭证）
        File tmpDir = Files.createTempDirectory("sm_v4_remote_cfg").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir);
            RemoteWebChannelManager.saveConfig(
                    ctx, "https://remote.example.org/desk", "家里电脑", true, "org.example.browser");
            RemoteWebChannelManager.Config loaded = RemoteWebChannelManager.loadConfig(ctx);
            assertTrue(loaded.hasValidUrl());
            assertEquals("https://remote.example.org/desk", loaded.url);
            assertEquals("家里电脑", loaded.label);
            assertTrue(loaded.relayEnabled);
            assertEquals("org.example.browser", loaded.preferredBrowserPackage);
        } finally {
            tmpDir.delete();
        }
    }

    @Test
    public void remoteChannelFourTierTransportPriorityOrder() {
        RemoteWebChannelManager.Config relayCfg = new RemoteWebChannelManager.Config(
                "https://remote.example.org/chat", "书房电脑", true, "");
        RemoteWebChannelManager.Config cctCfg = new RemoteWebChannelManager.Config(
                "https://remote.example.org/chat", "书房电脑", false, "");
        RemoteWebChannelManager.Config emptyCfg = new RemoteWebChannelManager.Config(
                "", "", false, "");

        // 1. USB 优先级最高
        RemoteWebChannelManager.TransportResolution rUsb =
                RemoteWebChannelManager.resolveActiveTransport(true, true, relayCfg, true);
        assertEquals(RemoteWebChannelManager.TransportMode.USB, rUsb.mode);
        assertTrue(rUsb.showPillBorder);

        // 2. 无 USB 时 LAN 次之
        RemoteWebChannelManager.TransportResolution rLan =
                RemoteWebChannelManager.resolveActiveTransport(false, true, relayCfg, true);
        assertEquals(RemoteWebChannelManager.TransportMode.LAN, rLan.mode);
        assertEquals("已连上电脑", rLan.pillText);

        // 3. 无 USB/LAN 且开启托管 + 副屏就绪 -> REMOTE_RELAY
        RemoteWebChannelManager.TransportResolution rRelay =
                RemoteWebChannelManager.resolveActiveTransport(false, false, relayCfg, true);
        assertEquals(RemoteWebChannelManager.TransportMode.REMOTE_RELAY, rRelay.mode);
        assertEquals("远程中继 · 书房电脑", rRelay.pillText);

        // 4. 副屏未就绪或未开托管 -> REMOTE_CCT
        RemoteWebChannelManager.TransportResolution rCctFromNoBg =
                RemoteWebChannelManager.resolveActiveTransport(false, false, relayCfg, false);
        assertEquals(RemoteWebChannelManager.TransportMode.REMOTE_CCT, rCctFromNoBg.mode);
        assertEquals("远程通道 · 书房电脑", rCctFromNoBg.pillText);

        RemoteWebChannelManager.TransportResolution rCctDirect =
                RemoteWebChannelManager.resolveActiveTransport(false, false, cctCfg, true);
        assertEquals(RemoteWebChannelManager.TransportMode.REMOTE_CCT, rCctDirect.mode);
        assertEquals("远程通道 · 书房电脑", rCctDirect.pillText);

        // 5. 均不可用 -> LOCAL
        RemoteWebChannelManager.TransportResolution rLocal =
                RemoteWebChannelManager.resolveActiveTransport(false, false, emptyCfg, true);
        assertEquals(RemoteWebChannelManager.TransportMode.LOCAL, rLocal.mode);
        assertEquals("随身助理", rLocal.pillText);
        assertFalse(rLocal.showPillBorder);
    }

    @Test
    public void remoteChannelBuildsPureNativeCustomTabsIntent() throws Exception {
        RemoteWebChannelManager.CustomTabsIntentSpec lightSpec =
                RemoteWebChannelManager.buildCustomTabsSpec(
                        null, "https://remote.example.org/open", false, "");
        assertNotNull(lightSpec);
        assertEquals(Intent.ACTION_VIEW, lightSpec.action);
        assertEquals("https://remote.example.org/open", lightSpec.url);
        assertTrue(lightSpec.hasSessionExtra);
        assertEquals(0xFFFFFFFF, lightSpec.toolbarColor);
        assertEquals(1, lightSpec.colorScheme);
        assertEquals(1, lightSpec.titleVisibility);
        assertTrue(lightSpec.shareMenuItem);

        RemoteWebChannelManager.CustomTabsIntentSpec darkSpec =
                RemoteWebChannelManager.buildCustomTabsSpec(
                        null, "https://remote.example.org/open", true, "");
        assertNotNull(darkSpec);
        assertEquals(0xFF111215, darkSpec.toolbarColor);
        assertEquals(2, darkSpec.colorScheme);

        assertNotNull(RemoteWebChannelManager.buildCustomTabsIntent(
                null, "https://remote.example.org/open", true, ""));
        assertNull(RemoteWebChannelManager.buildCustomTabsIntent(
                null, "javascript:alert(1)", false, ""));

        // 零新增第三方依赖与零商业浏览器硬编码守卫
        String gradleSrc = readRepoFile("app/build.gradle");
        assertFalse("app/build.gradle must not add androidx.browser", gradleSrc.contains("androidx.browser"));

        String mgrSrc = readMainFile("java/io/github/shellmind/RemoteWebChannelManager.java");
        assertTrue(mgrSrc.contains("android.support.customtabs.action.CustomTabsService"));
        assertTrue(mgrSrc.contains("android.support.customtabs.extra.SESSION"));
        assertTrue(mgrSrc.contains("android.support.customtabs.extra.TOOLBAR_COLOR"));
        assertTrue(mgrSrc.contains("android.support.customtabs.extra.COLOR_SCHEME"));
        assertTrue(mgrSrc.contains("android.support.customtabs.extra.TITLE_VISIBILITY"));
        assertTrue(mgrSrc.contains("android.support.customtabs.extra.SHARE_MENU_ITEM"));
        String lowerMgr = mgrSrc.toLowerCase(Locale.ROOT);
        for (String banned : Arrays.asList("com.android.chrome", "com.microsoft.emmx", "org.mozilla.firefox", "chatgpt.com", "claude.ai")) {
            assertFalse("RemoteWebChannelManager must not hardcode commercial package/site: " + banned,
                    lowerMgr.contains(banned));
        }
    }

    @Test
    public void relayBeaconProtocolParsesAllowedOpsAndClampsPages() throws Exception {
        // 多条信标取最后一条，并将超限 maxPages 钳制到 1..6
        String sampleReply = "先查第一项 [[EXO_MOBILE_CALL:{\"id\":\"c1\",\"op\":\"status\"}]]\n"
                + "再翻页采集 [[EXO_MOBILE_CALL:{\"id\":\"c2\",\"op\":\"bg_scroll_collect\",\"app\":\"备忘录\",\"query\":\"周报\",\"maxPages\":99}]]";
        RelayBeaconProtocol.BeaconCall parsed = RelayBeaconProtocol.parseLastMobileCall(sampleReply);
        assertNotNull(parsed);
        assertEquals("c2", parsed.id);
        assertEquals("bg_scroll_collect", parsed.op);
        assertEquals("备忘录", parsed.app);
        assertEquals("周报", parsed.query);
        assertEquals(6, parsed.maxPages);

        // 下限钳制到 1
        RelayBeaconProtocol.BeaconCall lowPage = RelayBeaconProtocol.parseLastMobileCall(
                "[[EXO_MOBILE_CALL:{\"id\":\"c3\",\"op\":\"bg_scroll_collect\",\"app\":\"记事本\",\"maxPages\":0}]]");
        assertNotNull(lowPage);
        assertEquals(1, lowPage.maxPages);

        // 非法 JSON 与无信标返回 null
        assertNull(RelayBeaconProtocol.parseLastMobileCall("普通聊天内容，没有信标"));
        assertNull(RelayBeaconProtocol.parseLastMobileCall("[[EXO_MOBILE_CALL:{bad json]]"));

        // 安全执行 pocket_add -> pocket_list 与 memory_list
        File tmpDir = Files.createTempDirectory("sm_v4_beacon_test").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir);
            RelayBeaconProtocol.BeaconCall addCall = RelayBeaconProtocol.parseLastMobileCall(
                    "[[EXO_MOBILE_CALL:{\"id\":\"p1\",\"op\":\"pocket_add\",\"text\":\"社区驿站：取件码 8-1-2044\"}]]");
            assertNotNull(addCall);
            String addRes = RelayBeaconProtocol.executeSafeMobileCall(ctx, addCall);
            assertTrue(addRes.startsWith("[[EXO_MOBILE_RESULT:"));
            assertTrue(addRes.endsWith("]]"));
            assertFalse("Result beacon must be single line", addRes.contains("\n"));

            JSONObject addJson = parseResultBeaconJson(addRes);
            assertEquals("p1", addJson.getString("id"));
            assertTrue(addJson.getBoolean("ok"));
            assertFalse(addJson.getBoolean("blocked"));

            RelayBeaconProtocol.BeaconCall listCall = RelayBeaconProtocol.parseLastMobileCall(
                    "[[EXO_MOBILE_CALL:{\"id\":\"p2\",\"op\":\"pocket_list\"}]]");
            JSONObject listJson = parseResultBeaconJson(
                    RelayBeaconProtocol.executeSafeMobileCall(ctx, listCall));
            assertTrue(listJson.getBoolean("ok"));
            assertFalse(listJson.getBoolean("blocked"));
            assertTrue(listJson.getString("data").contains("8-1-2044"));

            // 超长 data 必须被严格限制在 <= 3200 字符
            StringBuilder huge = new StringBuilder();
            for (int i = 0; i < 4000; i++) huge.append('A');
            String boundedBeacon = RelayBeaconProtocol.formatResultBeacon("big1", true, false, "ok", huge.toString());
            JSONObject boundedJson = parseResultBeaconJson(boundedBeacon);
            assertTrue(boundedJson.getString("data").length() <= RelayBeaconProtocol.MAX_RESULT_DATA_CHARS);
        } finally {
            File[] files = tmpDir.listFiles();
            if (files != null) {
                for (File f : files) f.delete();
            }
            tmpDir.delete();
        }
    }

    @Test
    public void relayBeaconProtocolHardBlocksSensitiveAndUnknownOps() throws Exception {
        String[] blockedCalls = {
                "[[EXO_MOBILE_CALL:{\"id\":\"b1\",\"op\":\"pay\",\"text\":\"付款 100 元\"}]]",
                "[[EXO_MOBILE_CALL:{\"id\":\"b2\",\"op\":\"delete\",\"text\":\"删除全部记录\"}]]",
                "[[EXO_MOBILE_CALL:{\"id\":\"b3\",\"op\":\"send_message\",\"text\":\"给张三发消息\"}]]",
                "[[EXO_MOBILE_CALL:{\"id\":\"b4\",\"op\":\"shell\",\"text\":\"ls -la\"}]]",
                "[[EXO_MOBILE_CALL:{\"id\":\"b5\",\"op\":\"exec\",\"text\":\"whoami\"}]]",
                "[[EXO_MOBILE_CALL:{\"id\":\"b6\",\"op\":\"tap\",\"text\":\"确认\"}]]",
                "[[EXO_MOBILE_CALL:{\"id\":\"b7\",\"op\":\"unknown_op\"}]]",
                // 白名单操作但携带金融/支付/密码/银行关键词同样物理硬锁
                "[[EXO_MOBILE_CALL:{\"id\":\"b8\",\"op\":\"bg_scroll_collect\",\"app\":\"手机银行\",\"query\":\"余额\"}]]",
                "[[EXO_MOBILE_CALL:{\"id\":\"b9\",\"op\":\"pocket_add\",\"text\":\"记录登录密码 123456\"}]]",
                "[[EXO_MOBILE_CALL:{\"id\":\"b10\",\"op\":\"bg_scroll_collect\",\"app\":\"org.example.wallet.core\",\"query\":\"账单\"}]]"
        };
        for (String raw : blockedCalls) {
            RelayBeaconProtocol.BeaconCall call = RelayBeaconProtocol.parseLastMobileCall(raw);
            assertNotNull("Test fixture must parse: " + raw, call);
            RelayBeaconProtocol.SafetyDecision sd = RelayBeaconProtocol.evaluateSafety(call);
            assertFalse("Must deny dangerous call: " + raw, sd.allowed);
            assertTrue("Must mark blocked=true: " + raw, sd.blocked);

            String resultBeacon = RelayBeaconProtocol.executeSafeMobileCall(null, call);
            JSONObject resJson = parseResultBeaconJson(resultBeacon);
            assertFalse("Execution must not succeed for blocked call: " + raw, resJson.getBoolean("ok"));
            assertTrue("Execution must return blocked=true: " + raw, resJson.getBoolean("blocked"));
        }
    }

    @Test
    public void bgBrowserRelayDetectsAuthChallengeAndForegroundYield() throws Exception {
        // 1. 准确识别登录、账号选择、二次验证与人机校验页
        assertTrue(BgBrowserRelayController.detectAuthOrChallengeScreen(
                "Sign in\nUse your account\nEnter your password\nNext"));
        assertTrue(BgBrowserRelayController.detectAuthOrChallengeScreen(
                "Choose an account to continue to remote workspace"));
        assertTrue(BgBrowserRelayController.detectAuthOrChallengeScreen(
                "2-Step Verification\nCheck your phone to approve"));
        assertTrue(BgBrowserRelayController.detectAuthOrChallengeScreen(
                "Verify you are human\nComplete the security check below"));
        assertTrue(BgBrowserRelayController.detectAuthOrChallengeScreen(
                "安全验证\n请拖动滑块完成人机验证"));
        assertTrue(BgBrowserRelayController.detectAuthOrChallengeScreen(
                "账号登录\n请输入手机号与验证码\n下一步"));

        // 2. 正常聊天长文不误判
        StringBuilder longChat = new StringBuilder();
        longChat.append("这是一个关于系统架构与接口设计的长篇讨论。我们聊到如果用户遇到登录过期时应该如何友好提示，");
        for (int i = 0; i < 30; i++) {
            longChat.append("正常对话正文段落：记录日常待办、行程安排、文件整理与多端协作体验优化，绝不打断主屏幕操作。");
        }
        assertFalse("Normal long chat text must not false-trigger auth screen detection",
                BgBrowserRelayController.detectAuthOrChallengeScreen(longChat.toString()));
        assertFalse(BgBrowserRelayController.detectAuthOrChallengeScreen("今天西湖天气晴，适合去苏堤散步。"));

        // 3. 前台同浏览器礼让与后台副屏未就绪优雅回退
        assertTrue(BgBrowserRelayController.shouldYieldToForegroundBrowser(
                "org.example.browser", "org.example.browser"));
        assertFalse(BgBrowserRelayController.shouldYieldToForegroundBrowser(
                "org.example.notes", "org.example.browser"));
        assertFalse(BgBrowserRelayController.shouldYieldToForegroundBrowser("", "org.example.browser"));

        RemoteWebChannelManager.Config cfg = new RemoteWebChannelManager.Config(
                "https://remote.example.org/session", "远程通道", true, "org.example.browser");
        BgBrowserRelayController.RelayResult yielded =
                BgBrowserRelayController.sendAndCollectViaBgBrowser(null, cfg, "帮我整理今天会议纪要", "org.example.browser");
        assertEquals(BgBrowserRelayController.Status.YIELDED_FOREGROUND, yielded.status);

        BgBrowserRelayController.RelayResult fallback =
                BgBrowserRelayController.sendAndCollectViaBgBrowser(null, cfg, "帮我整理今天会议纪要", "org.example.notes");
        assertEquals(BgBrowserRelayController.Status.FALLBACK_CCT, fallback.status);

        // 4. 核对 v4.0.0 教具与文档零彩色 Emoji
        assertFalse("REMOTE_CHANNEL_KIT.md must have zero color emoji",
                MonoIcons.containsColorEmoji(readRepoFile("docs/REMOTE_CHANNEL_KIT.md")));
        assertFalse("README.md must have zero color emoji",
                MonoIcons.containsColorEmoji(readRepoFile("README.md")));
        assertFalse("README_EN.md must have zero color emoji",
                MonoIcons.containsColorEmoji(readRepoFile("README_EN.md")));
    }

    private static JSONObject parseResultBeaconJson(String beacon) throws Exception {
        assertNotNull(beacon);
        assertTrue(beacon.startsWith(RelayBeaconProtocol.RESULT_PREFIX));
        assertTrue(beacon.endsWith(RelayBeaconProtocol.BEACON_SUFFIX));
        String raw = beacon.substring(
                RelayBeaconProtocol.RESULT_PREFIX.length(),
                beacon.length() - RelayBeaconProtocol.BEACON_SUFFIX.length());
        return new JSONObject(raw);
    }

    private static Context createInMemoryContext(final File filesDir) {
        final Map<String, Object> store = new ConcurrentHashMap<>();
        final SharedPreferences sp = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String m = method.getName();
                    if ("getString".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof String ? v : args[1];
                    }
                    if ("getBoolean".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof Boolean ? v : args[1];
                    }
                    if ("getInt".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof Integer ? v : args[1];
                    }
                    if ("getLong".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof Long ? v : args[1];
                    }
                    if ("contains".equals(m)) {
                        return store.containsKey(args[0]);
                    }
                    if ("edit".equals(m)) {
                        return Proxy.newProxyInstance(
                                SharedPreferences.Editor.class.getClassLoader(),
                                new Class<?>[]{SharedPreferences.Editor.class},
                                (ep, em, ea) -> {
                                    String en = em.getName();
                                    if (en.startsWith("put") && ea != null && ea.length >= 2) {
                                        store.put(String.valueOf(ea[0]), ea[1]);
                                        return ep;
                                    }
                                    if ("remove".equals(en) && ea != null && ea.length >= 1) {
                                        store.remove(String.valueOf(ea[0]));
                                        return ep;
                                    }
                                    if ("clear".equals(en)) {
                                        store.clear();
                                        return ep;
                                    }
                                    if ("commit".equals(en)) return true;
                                    return null;
                                });
                    }
                    return null;
                });
        return new ContextWrapper(null) {
            @Override public Context getApplicationContext() { return this; }
            @Override public File getFilesDir() { return filesDir; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return sp; }
            @Override public Object getSystemService(String name) { return null; }
        };
    }

    private static String[] readSimpleHttp(Socket sock) throws Exception {
        sock.setSoTimeout(2500);
        InputStream is = sock.getInputStream();
        ByteArrayOutputStream hdr = new ByteArrayOutputStream();
        int p3 = 0, p2 = 0, p1 = 0, b;
        while ((b = is.read()) != -1) {
            hdr.write(b);
            if (p3 == '\r' && p2 == '\n' && p1 == '\r' && b == '\n') break;
            p3 = p2; p2 = p1; p1 = b;
        }
        String raw = new String(hdr.toByteArray(), StandardCharsets.US_ASCII);
        String[] lines = raw.split("\\r\\n");
        if (lines.length == 0 || lines[0].trim().isEmpty()) return null;
        int len = 0;
        for (int i = 1; i < lines.length; i++) {
            if (lines[i].toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                len = Integer.parseInt(lines[i].substring("content-length:".length()).trim());
            }
        }
        String body = "";
        if (len > 0) {
            byte[] buf = new byte[len];
            int total = 0;
            while (total < len) {
                int n = is.read(buf, total, len - total);
                if (n < 0) break;
                total += n;
            }
            body = new String(buf, 0, total, StandardCharsets.UTF_8);
        }
        return new String[]{lines[0], body};
    }

    private static void writeSimpleJson(Socket sock, int code, String json) throws Exception {
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        String hdr = "HTTP/1.1 " + code + (code == 200 ? " OK" : " Not Found") + "\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n"
                + "Content-Length: " + bytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream os = sock.getOutputStream();
        os.write(hdr.getBytes(StandardCharsets.US_ASCII));
        os.write(bytes);
        os.flush();
    }

    private static String readMainFile(String relPathUnderSrcMain) throws Exception {
        File direct = new File("src/main/" + relPathUnderSrcMain);
        File nested = new File("app/src/main/" + relPathUnderSrcMain);
        File target = direct.exists() ? direct : nested;
        assertTrue("Expected file to exist: " + target.getAbsolutePath(), target.exists());
        return new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
    }

    private static String readRepoFile(String relPathFromRoot) throws Exception {
        File nested = new File(relPathFromRoot);
        File parent = new File("..", relPathFromRoot);
        File target = nested.exists() ? nested : parent;
        assertTrue("Expected repo file to exist: " + target.getAbsolutePath(), target.exists());
        return new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
    }
}
