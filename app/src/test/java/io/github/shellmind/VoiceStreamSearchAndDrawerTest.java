package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

/**
 * 路 F 独立单元测试：
 * 1. VoiceBargeInController 纯 Java 自适应底噪 VAD 语音打断算法；
 * 2. AiRouterClient OpenAI / Gemini 双协议 SSE 流式解析与消费器；
 * 3. FeedbackController 流式分句器（中英文标点切句 + 取消 80/160 字硬截断）；
 * 4. LocalUtilityToolPack 国内稳定检索源（Bing 中文 / 搜狗 / 百度 / DuckDuckGo）与结构化 sources；
 * 5. MarkdownRenderer 安全外链解析 + SourceCardsViewBuilder 来源卡片清洗与校验；
 * 6. MainDrawerController + UnifiedSessionDrawerController 统一侧栏去重验证；
 * 7. ConfigManager 隐私黑名单 Set<String> 持久化 + AutoStealthGuard 常见游戏包与黑名单自动隐身。
 */
public class VoiceStreamSearchAndDrawerTest {

    // ==================== 1. VoiceBargeInController 自适应底噪 VAD ====================

    @Test
    public void bargeInVadIgnoresWarmupAndTransientNoiseThenTriggersOnSustainedSpeech() {
        VoiceBargeInController.AdaptiveVadDetector vad = new VoiceBargeInController.AdaptiveVadDetector();
        short[] quietFrame = sineFrame(320, 400.0, 120.0);
        short[] speechFrame = sineFrame(320, 450.0, 2600.0);
        short[] dcOffsetFrame = constantFrame(320, (short) 4000);

        // 起播保护窗（前 5 帧）即使是高能量回声也绝不误打断
        for (int i = 0; i < VoiceBargeInController.AdaptiveVadDetector.DEFAULT_WARMUP_FRAMES; i++) {
            VoiceBargeInController.VadFrameResult r = vad.processFrame(speechFrame);
            assertFalse("Warmup frame should not trigger barge-in", r.bargeInTriggered);
        }

        // 静音期底噪平滑回落，不触发
        for (int i = 0; i < 20; i++) {
            VoiceBargeInController.VadFrameResult r = vad.processFrame(quietFrame);
            assertFalse(r.speechDetected);
            assertFalse(r.bargeInTriggered);
        }
        double settledFloor = vad.getNoiseFloorRms();
        assertTrue("Noise floor should adapt downward toward quiet level", settledFloor < 400.0);

        // 瞬态噪音（仅 2 帧人声能量后回到静音）不触发并清零连续计数
        assertFalse(vad.processFrame(speechFrame).bargeInTriggered);
        assertFalse(vad.processFrame(speechFrame).bargeInTriggered);
        assertEquals(2, vad.getConsecutiveSpeechFrames());
        assertFalse(vad.processFrame(quietFrame).bargeInTriggered);
        assertEquals(0, vad.getConsecutiveSpeechFrames());

        // 纯直流偏移（过零率 0）被过滤不误触发
        for (int i = 0; i < 6; i++) {
            VoiceBargeInController.VadFrameResult dcRes = vad.processFrame(dcOffsetFrame);
            assertFalse("DC offset must not trigger voice barge-in", dcRes.bargeInTriggered);
        }

        // 持续人声（4 帧 ~80ms）稳定触发打断
        VoiceBargeInController.VadFrameResult last = null;
        for (int i = 0; i < VoiceBargeInController.AdaptiveVadDetector.DEFAULT_TRIGGER_FRAMES; i++) {
            last = vad.processFrame(speechFrame);
            if (i < VoiceBargeInController.AdaptiveVadDetector.DEFAULT_TRIGGER_FRAMES - 1) {
                assertFalse(last.bargeInTriggered);
            }
        }
        assertNotNull(last);
        assertTrue(last.speechDetected);
        assertTrue("Sustained human speech must trigger barge-in", last.bargeInTriggered);
    }

    // ==================== 2. AiRouterClient OpenAI / Gemini SSE 流式解析 ====================

    @Test
    public void aiRouterParsesOpenAiAndGeminiSseStreamsCorrectly() throws Exception {
        String openAiSse = ""
                + ": keep-alive\n\n"
                + "data: {\"choices\":[{\"delta\":{\"reasoning_content\":\"内部思考\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"content\":\"你好，\"}}]}\n\n"
                + "data: {\"choices\":[{\"delta\":{\"content\":\"今天天气不错。\"}}]}\n\n"
                + "data: [DONE]\n\n";
        List<String> oaiChunks = new ArrayList<>();
        String[] oaiDone = {""};
        String oaiFull = AiRouterClient.consumeSseStream(
                new ByteArrayInputStream(openAiSse.getBytes(StandardCharsets.UTF_8)),
                true,
                new AiRouterClient.StreamListener() {
                    @Override public void onDelta(String textChunk) { oaiChunks.add(textChunk); }
                    @Override public void onComplete(String fullText) { oaiDone[0] = fullText; }
                    @Override public void onError(String err) { fail("Unexpected error: " + err); }
                }
        );
        assertEquals(Arrays.asList("你好，", "今天天气不错。"), oaiChunks);
        assertEquals("你好，今天天气不错。", oaiFull);
        assertEquals("你好，今天天气不错。", oaiDone[0]);

        String geminiSse = ""
                + "data: {\"candidates\":[{\"content\":{\"parts\":[{\"thought\":true,\"text\":\"先思考一下\"},{\"text\":\"第一段。\"}]}}]}\n\n"
                + "data: {\"candidates\":[{\"content\":{\"parts\":[{\"text\":\"第二段！\"}]},\"finishReason\":\"STOP\"}]}\n\n";
        List<String> gemChunks = new ArrayList<>();
        String[] gemDone = {""};
        String gemFull = AiRouterClient.consumeSseStream(
                new ByteArrayInputStream(geminiSse.getBytes(StandardCharsets.UTF_8)),
                false,
                new AiRouterClient.StreamListener() {
                    @Override public void onDelta(String textChunk) { gemChunks.add(textChunk); }
                    @Override public void onComplete(String fullText) { gemDone[0] = fullText; }
                    @Override public void onError(String err) { fail("Unexpected error: " + err); }
                }
        );
        assertEquals(Arrays.asList("第一段。", "第二段！"), gemChunks);
        assertEquals("第一段。第二段！", gemFull);
        assertEquals("第一段。第二段！", gemDone[0]);

        // 非 SSE 完整 JSON 兜底也兼容
        String plainJson = "{\"choices\":[{\"message\":{\"content\":\"非流式兜底正文\"}}]}";
        List<String> fallbackChunks = new ArrayList<>();
        String fb = AiRouterClient.consumeSseStream(
                new ByteArrayInputStream(plainJson.getBytes(StandardCharsets.UTF_8)),
                true,
                new AiRouterClient.StreamListener() {
                    @Override public void onDelta(String textChunk) { fallbackChunks.add(textChunk); }
                    @Override public void onComplete(String fullText) {}
                    @Override public void onError(String err) { fail(err); }
                }
        );
        assertEquals("非流式兜底正文", fb);
        assertEquals(Collections.singletonList("非流式兜底正文"), fallbackChunks);

        // 验证请求体与 URL 构造
        JSONObject reqBody = AiRouterClient.buildOpenAiStreamingRequestBody(
                "deepseek-chat", "系统提示", new JSONArray(), new JSONArray());
        assertTrue(reqBody.getBoolean("stream"));
        assertEquals(
                "https://generativelanguage.googleapis.com/v1beta/models/gemini-2.5-flash:streamGenerateContent?alt=sse",
                AiRouterClient.buildGeminiStreamingUrl("https://generativelanguage.googleapis.com/v1beta/", "gemini-2.5-flash")
        );
    }

    // ==================== 3. FeedbackController 流式分句器（无 80/160 截断） ====================

    @Test
    public void streamingSentenceSplitterSplitsPunctuationWithoutHardTruncation() {
        FeedbackController.StreamingSentenceSplitter splitter =
                new FeedbackController.StreamingSentenceSplitter();

        // 模拟 SSE 逐字/逐小块流入：到达中文句号即刻吐句抢跑播报
        assertTrue(splitter.append("今天天气").isEmpty());
        assertEquals(Collections.singletonList("今天天气很好。"), splitter.append("很好。明天"));
        assertEquals(Collections.singletonList("明天适合出门吗？"), splitter.append("适合出门吗？\n第三句"));
        assertEquals(Collections.singletonList("第三句，参考 官方文档 说明！"),
                splitter.append("，参考 [官方文档](https://example.org/docs) 说明！尾句"));
        assertEquals("尾句", splitter.flush());

        // 英文小数点、版本号与网址不被错切，英文句号+空格正常切句
        List<String> mixed = FeedbackController.StreamingSentenceSplitter.splitSentences(
                "Version v4.3.9 costs 3.14 USD. Check https://example.org/a.html next! Done.");
        assertEquals(3, mixed.size());
        assertEquals("Version v4.3.9 costs 3.14 USD.", mixed.get(0));
        assertTrue(mixed.get(1).contains("Check") && !mixed.get(1).contains("https://"));
        assertEquals("Done.", mixed.get(2));

        // 彻底取消 80/160 字硬截断：超过 300 字长文完整保留全部句子
        StringBuilder longReply = new StringBuilder();
        for (int i = 1; i <= 12; i++) {
            longReply.append("这是第").append(i).append("条完整的长回复说明，确保不会被八十字或一百六十字硬截断。");
        }
        assertTrue(longReply.length() > 350);
        List<String> allSentences = FeedbackController.StreamingSentenceSplitter.splitSentences(longReply.toString());
        assertEquals(12, allSentences.size());
        assertTrue(allSentences.get(11).contains("第12条"));
    }

    // ==================== 4. LocalUtilityToolPack 国内稳定源 + 结构化 sources ====================

    @Test
    public void webSearchSupportsChinaEnginesStructuredSourcesAndFiltersUnsafeUrls() throws Exception {
        List<LocalUtilityToolPack.SearchEngineEndpoint> cnEndpoints =
                LocalUtilityToolPack.buildSearchEngineEndpoints("test", true);
        assertEquals(5, cnEndpoints.size());
        assertTrue(cnEndpoints.get(0).url.contains("cn.bing.com"));
        assertTrue(cnEndpoints.get(2).url.contains("sogou.com"));
        assertTrue(cnEndpoints.get(3).url.contains("m.baidu.com"));
        assertTrue(cnEndpoints.get(4).url.contains("duckduckgo.com"));

        // 验证 Bing 中文 HTML（含 Base64Url u=a1 跳转解包）与非法链接过滤
        String encodedTarget = Base64.getUrlEncoder().withoutPadding()
                .encodeToString("https://www.zhihu.com/question/12345".getBytes(StandardCharsets.UTF_8));
        String bingHtml = "<ol id='b_results'>"
                + "<li class='b_algo'><h2><a href='https://www.bing.com/ck/a?u=a1" + encodedTarget + "'>知乎技术问答</a></h2>"
                + "<div class='b_caption'><p>详细介绍了移动端语音流式播报方案。</p></div></li>"
                + "<li class='b_algo'><h2><a href='javascript:alert(1)'>恶意链接</a></h2><p>应被过滤</p></li>"
                + "</ol>";
        List<LocalUtilityToolPack.WebDigestItem> bingHits =
                LocalUtilityToolPack.parseSearchResults(bingHtml, "Bing中文", 5);
        assertEquals(1, bingHits.size());
        assertEquals("https://www.zhihu.com/question/12345", bingHits.get(0).url);
        assertEquals("zhihu.com", bingHits.get(0).domain);
        assertEquals("知乎技术问答", bingHits.get(0).title);

        // 验证百度移动 c-result data-log mu 解析
        String baiduHtml = "<div class='c-result' data-log='{\"mu\":\"https://docs.python.org/zh-cn/3/\"}'>"
                + "<h3 class='c-title'>Python 中文文档</h3>"
                + "<div class='c-abstract'>官方中文参考手册与教程。</div></div>"
                + "<div class='c-result' data-log='{\"mu\":\"file:///etc/hosts\"}'>"
                + "<h3 class='c-title'>非法本地路径</h3></div>";
        List<LocalUtilityToolPack.WebDigestItem> baiduHits =
                LocalUtilityToolPack.parseSearchResults(baiduHtml, "百度", 5);
        assertEquals(1, baiduHits.size());
        assertEquals("https://docs.python.org/zh-cn/3/", baiduHits.get(0).url);
        assertEquals("docs.python.org", baiduHits.get(0).domain);

        // 验证搜狗结果解析
        String sogouHtml = "<div class='vrwrap'><h3 class='vr-title'>"
                + "<a data-url='https://developer.android.com/reference/android/media/AudioRecord'>AudioRecord 文档</a></h3>"
                + "<p class='str-text'>Android 原生音频采集接口说明。</p></div>";
        List<LocalUtilityToolPack.WebDigestItem> sogouHits =
                LocalUtilityToolPack.parseSearchResults(sogouHtml, "搜狗", 5);
        assertEquals(1, sogouHits.size());
        assertEquals("developer.android.com", sogouHits.get(0).domain);

        // 端到端国内链路容灾：Bing RSS 503 -> Bing 中文网页命中 -> 输出结构化 sources 数组
        LocalUtilityToolPack.WebDigestResult res = LocalUtilityToolPack.webSearchAndDigest(
                "语音流式播报", 2,
                (url, headers, timeout) -> {
                    if (url.contains("format=rss")) {
                        return new LocalUtilityToolPack.HttpReply(503, url, "text/html", "");
                    }
                    if (url.contains("cn.bing.com/search?q=")) {
                        return new LocalUtilityToolPack.HttpReply(200, url, "text/html", bingHtml);
                    }
                    if (url.contains("sogou.com")) {
                        return new LocalUtilityToolPack.HttpReply(200, url, "text/html", sogouHtml);
                    }
                    return new LocalUtilityToolPack.HttpReply(200, url, "text/html",
                            "<html><title>页面标题</title><article>这是干净的正文摘要内容。</article></html>");
                },
                true
        );
        assertTrue(res.ok);
        JSONObject json = res.toJson();
        JSONArray sources = json.optJSONArray("sources");
        assertNotNull(sources);
        assertEquals(2, sources.length());
        JSONObject s0 = sources.getJSONObject(0);
        assertEquals("知乎技术问答", s0.getString("title"));
        assertEquals("https://www.zhihu.com/question/12345", s0.getString("url"));
        assertEquals("zhihu.com", s0.getString("domain"));
        assertTrue(s0.getString("snippet").contains("干净的正文摘要"));
    }

    // ==================== 5. MarkdownRenderer 链接与 SourceCardsViewBuilder ====================

    @Test
    public void markdownLinksAndSourceCardsFilterUnsafeSchemes() throws Exception {
        String md = "请查看 [Android 文档](https://developer.android.com/guide) 或 "
                + "[坏脚本](javascript:alert(1)) 以及 [本地文件](file:///etc/passwd) 和 "
                + "[内网地址](https://127.0.0.1/secret)。";
        List<MarkdownRenderer.MarkdownLink> links = MarkdownRenderer.extractMarkdownLinks(md);
        assertEquals(1, links.size());
        assertEquals("Android 文档", links.get(0).label);
        assertEquals("https://developer.android.com/guide", links.get(0).url);

        JSONArray rawSources = new JSONArray()
                .put(new JSONObject()
                        .put("title", "官方指南")
                        .put("url", "https://www.example.org/guide")
                        .put("snippet", "结构化摘要"))
                .put(new JSONObject()
                        .put("title", "重复项")
                        .put("url", "https://www.example.org/guide")
                        .put("snippet", "应去重"))
                .put(new JSONObject()
                        .put("title", "明文 HTTP")
                        .put("url", "http://example.org/plain")
                        .put("snippet", "应被安全过滤"))
                .put(new JSONObject()
                        .put("title", "恶意 Intent")
                        .put("url", "intent://evil#Intent;end")
                        .put("snippet", "应被安全过滤"));
        List<SourceCardsViewBuilder.SourceItem> parsed = SourceCardsViewBuilder.parseSources(rawSources);
        assertEquals(1, parsed.size());
        assertEquals("example.org", parsed.get(0).domain);
        assertEquals("官方指南", parsed.get(0).title);
        assertTrue(SourceCardsViewBuilder.isSafeExternalHttpsUrl("https://example.org/a"));
        assertFalse(SourceCardsViewBuilder.isSafeExternalHttpsUrl("http://example.org/a"));
        assertFalse(SourceCardsViewBuilder.isSafeExternalHttpsUrl("javascript:alert(1)"));
        assertFalse(SourceCardsViewBuilder.isSafeExternalHttpsUrl("https://192.168.1.1/admin"));
    }

    // ==================== 6. 抽屉去重验证（无双新建、无双新对话、无双设置） ====================

    @Test
    public void drawerEliminatesDuplicateNewChatButtonsSessionsAndSettings() throws Exception {
        UnifiedSessionDrawerController.RenderOptions embedded =
                UnifiedSessionDrawerController.RenderOptions.embeddedInMainDrawer();
        assertFalse(embedded.showHeader);
        assertFalse(embedded.showUtilities);
        assertTrue(embedded.nestedInParentScroll);

        UnifiedSessionDrawerController.RenderOptions standalone =
                UnifiedSessionDrawerController.RenderOptions.standalone();
        assertTrue(standalone.showHeader);
        assertTrue(standalone.showUtilities);
        assertFalse(standalone.nestedInParentScroll);

        // 搜索过滤与 ID 去重验证
        HarnessV2Contracts.UnifiedSessionItem dup1 = new HarnessV2Contracts.UnifiedSessionItem(
                "local-1", HarnessV2Contracts.SpaceKind.DIRECT_LOCAL, "", "新对话", "", "",
                HarnessV2Contracts.LiveState.REPLIED, false, 0, 2000L);
        HarnessV2Contracts.UnifiedSessionItem dup2 = new HarnessV2Contracts.UnifiedSessionItem(
                "local-1", HarnessV2Contracts.SpaceKind.DIRECT_LOCAL, "", "新对话", "", "",
                HarnessV2Contracts.LiveState.REPLIED, false, 0, 1000L);
        HarnessV2Contracts.UnifiedSessionItem pc = new HarnessV2Contracts.UnifiedSessionItem(
                "codex-9", HarnessV2Contracts.SpaceKind.DIRECT_HOST, "codex", "代码重构", "工作中", "C:/ws",
                HarnessV2Contracts.LiveState.WORKING, false, 0, 3000L);
        List<HarnessV2Contracts.UnifiedSessionItem> deduped =
                UnifiedSessionDrawerController.filterSessionsByQuery(Arrays.asList(dup1, dup2, pc), "");
        assertEquals(2, deduped.size());
        List<HarnessV2Contracts.UnifiedSessionItem> filtered =
                UnifiedSessionDrawerController.filterSessionsByQuery(Arrays.asList(dup1, dup2, pc), "重构");
        assertEquals(1, filtered.size());
        assertEquals("codex-9", filtered.get(0).id);

        // 源码守卫：MainDrawerController 仅有唯一 NEW_CHAT，不再渲染重复旧「以前聊过」，嵌入调用关闭嵌套顶/底栏
        String drawerSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainDrawerController.java");
        assertEquals("MainDrawerController must have exactly one NEW_CHAT icon",
                1, countOccurrences(drawerSrc, "MonoIcons.Icon.NEW_CHAT"));
        assertTrue("MainDrawerController must embed UnifiedSessionDrawerController in embedded mode",
                drawerSrc.contains("RenderOptions.embeddedInMainDrawer()"));
        assertFalse("MainDrawerController must not duplicate old local session list loop",
                drawerSrc.contains("HarnessSessionStore.listSessions("));
        assertFalse("MainDrawerController must not render duplicate 更多设置 label",
                drawerSrc.contains("\"更多设置\""));
        assertFalse("MainDrawerController must remain zero color emoji",
                MonoIcons.containsColorEmoji(drawerSrc));

        // 真实本地会话全文正文检索验证（被标题截断的尾部关键词 1088 必须经 HarnessSessionStore.matchesQuery 搜出）
        java.io.File tmpSessions = Files.createTempDirectory("sm_drawer_body_search").toFile();
        try {
            HarnessSessionStore.SessionMeta localMeta = HarnessSessionStore.ensureActiveSession(tmpSessions);
            HarnessSessionStore.appendTimelineEvent(
                    tmpSessions, localMeta.id, HarnessSessionStore.TYPE_USER, "你",
                    "帮我记个取件码：今晚回宿舍路过菜鸟驿站顺手取一下货架号 5-3-1088", true, null);
            HarnessSessionStore.SessionMeta updated = HarnessSessionStore.getSessionMeta(tmpSessions, localMeta.id);
            assertNotNull(updated);
            HarnessV2Contracts.UnifiedSessionItem localItem = new HarnessV2Contracts.UnifiedSessionItem(
                    updated.id, HarnessV2Contracts.SpaceKind.DIRECT_LOCAL, "", updated.title, "", "",
                    HarnessV2Contracts.LiveState.REPLIED, false, 0, updated.updatedAt);
            List<HarnessV2Contracts.UnifiedSessionItem> bodyHits =
                    UnifiedSessionDrawerController.filterSessionsByQuery(
                            tmpSessions, Arrays.asList(localItem, pc), "1088");
            assertEquals("Local session full-body keyword must match via HarnessSessionStore.matchesQuery",
                    1, bodyHits.size());
            assertEquals(updated.id, bodyHits.get(0).id);
        } finally {
            java.io.File[] children = tmpSessions.listFiles();
            if (children != null) {
                for (java.io.File c : children) {
                    if (c.isDirectory()) {
                        java.io.File[] sub = c.listFiles();
                        if (sub != null) for (java.io.File f : sub) f.delete();
                    }
                    c.delete();
                }
            }
            tmpSessions.delete();
        }
    }

    @Test
    public void planEPlusInformationArchitectureConvergenceAndSlimControllers() throws Exception {
        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        String viewsSrc = readRepoFile("app/src/main/java/io/github/shellmind/MobileRedesignViews.java");

        // 1. + 面板已彻底砍掉第 3 排 5 钮横滑杂烩，保留极简 1 行 2 枚补充胶囊
        assertFalse("Must remove 3rd-row HorizontalScrollView pill clutter from plusSheet",
                mainSrc.contains("HorizontalScrollView toolsScroll"));
        assertFalse("Must remove addPlusQuickToolPill helper",
                mainSrc.contains("addPlusQuickToolPill("));
        assertTrue("Plus sheet must expose standalone local PDF/doc entry",
                mainSrc.contains("手机 PDF/文档（免连电脑）"));
        assertTrue("Plus sheet must expose quick scenes entry",
                mainSrc.contains("一键快捷语"));

        // 2. 相机二合一 + 优雅降级判定
        assertTrue(MainActivity.shouldUseLiveVisionCamera(false, true, true, false));
        assertFalse(MainActivity.shouldUseLiveVisionCamera(true, true, true, false));
        assertFalse(MainActivity.shouldUseLiveVisionCamera(false, false, true, false));
        assertFalse(MainActivity.shouldUseLiveVisionCamera(false, true, false, false));
        assertFalse(MainActivity.shouldUseLiveVisionCamera(false, true, true, true));

        // 3. 百宝箱单一归口「通知摘要与定时」「一键快捷语」
        assertEquals(Arrays.asList("通知摘要与定时", "一键快捷语"),
                Arrays.asList(MobileRedesignViews.TOOLBOX_DAILY_TOOL_TITLES));
        assertTrue(viewsSrc.contains("onOpenNotificationHubAndScheduler()"));
        assertTrue(viewsSrc.contains("onOpenQuickScenes()"));

        // 4. 悬浮球相关入口接回真实一键切换（toggleFloatingCapsuleFromUi，不再错弹隐私设置页）
        assertTrue(mainSrc.contains("btnCapsuleToggle.setOnClickListener(v -> toggleFloatingCapsuleFromUi())"));
        assertTrue(mainSrc.contains("public void onToggleFloatingCapsule() { toggleFloatingCapsuleFromUi(); }"));

        // 5. 3 个独立控制器已成功拆出并由 MainActivity 委托调用
        assertTrue(mainSrc.contains("new NotificationAndScheduleDialogController(this)"));
        assertTrue(mainSrc.contains("new QuickScenesDialogController(this)"));
        assertTrue(mainSrc.contains("new EnhancedShareAndVisualController(this)"));
        assertEquals(2, QuickScenesDialogController.selectQuickStripPreview(
                Arrays.asList(
                        new QuickSceneVault.SceneCard("a", "A", "pA", "cat", "chat", 0, true, 1000L),
                        new QuickSceneVault.SceneCard("b", "B", "pB", "cat", "chat", 1, true, 2000L),
                        new QuickSceneVault.SceneCard("c", "C", "pC", "cat", "chat", 2, true, 3000L)
                ), 2).size());
    }

    // ==================== 7. 隐私黑名单持久化与常见游戏自动隐身 ====================

    @Test
    public void privacyBlacklistPersistenceAndGameAutoStealthWorkTogether() throws Exception {
        Context fakeCtx = new InMemoryPrefsContext();

        // 默认黑名单可读取为 Set<String>
        Set<String> defaults = ConfigManager.getPrivacyBlacklistSet(fakeCtx);
        assertTrue(defaults.contains("com.unionpay"));
        assertTrue(ConfigManager.isPackageBlacklisted(fakeCtx, "com.unionpay"));

        // 通过 Set<String> 接口持久化覆盖并验证前缀通配与精确匹配
        Set<String> custom = new LinkedHashSet<>(Arrays.asList(
                "org.example.mybank",
                "org.example.vault.*",
                "  org.example.mybank  "
        ));
        ConfigManager.setPrivacyBlacklist(fakeCtx, custom);
        Set<String> loaded = ConfigManager.getPrivacyBlacklistSet(fakeCtx);
        assertEquals(2, loaded.size());
        assertTrue(loaded.contains("org.example.mybank"));
        assertTrue(loaded.contains("org.example.vault.*"));
        assertTrue(ConfigManager.isPackageBlacklisted(fakeCtx, "org.example.mybank"));
        assertTrue(ConfigManager.isPackageBlacklisted(fakeCtx, "org.example.vault.pay"));
        assertFalse(ConfigManager.isPackageBlacklisted(fakeCtx, "com.unionpay"));

        // 单项切换开关
        ConfigManager.togglePrivacyBlacklistPackage(fakeCtx, "org.example.added", true);
        assertTrue(ConfigManager.isPackageBlacklisted(fakeCtx, "org.example.added"));
        ConfigManager.togglePrivacyBlacklistPackage(fakeCtx, "org.example.added", false);
        assertFalse(ConfigManager.isPackageBlacklisted(fakeCtx, "org.example.added"));

        // 常见游戏包结构特征识别 + 系统 CATEGORY_GAME 识别 + 用户黑名单命中
        assertTrue(AutoStealthGuard.isLikelyGamePackage("com.demo.tmgp.arena"));
        assertTrue(AutoStealthGuard.isLikelyGamePackage("com.hypergryph.arknights"));
        assertTrue(AutoStealthGuard.isLikelyGamePackage("com.supercell.clashroyale"));
        assertFalse(AutoStealthGuard.isLikelyGamePackage("org.example.notes"));

        AutoStealthGuard.Decision gameByPkg = AutoStealthGuard.evaluate(
                "com.hypergryph.arknights", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "明日方舟", loaded);
        assertTrue(gameByPkg.shouldStealth);
        assertEquals("game", gameByPkg.category);

        AutoStealthGuard.Decision gameBySystemCategory = AutoStealthGuard.evaluateForAutoStealth(
                "org.example.arcade", AutoStealthGuard.CATEGORY_GAME_COMPAT, false,
                "街机", loaded, true, false, "");
        assertTrue(gameBySystemCategory.shouldStealth);
        assertEquals("game", gameBySystemCategory.category);

        AutoStealthGuard.Decision customPrefixHit = AutoStealthGuard.evaluate(
                "org.example.vault.transfer", AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, "保险箱", loaded);
        assertTrue(customPrefixHit.shouldStealth);
        assertEquals("custom", customPrefixHit.category);

        // 清空黑名单后可保存为空集
        ConfigManager.setPrivacyBlacklist(fakeCtx, Collections.emptySet());
        assertTrue(ConfigManager.getPrivacyBlacklistSet(fakeCtx).isEmpty());

        // 零商业包名硬编码守卫依然成立
        String guardSrc = readRepoFile("app/src/main/java/io/github/shellmind/AutoStealthGuard.java")
                .toLowerCase(Locale.ROOT);
        for (String commercial : Arrays.asList("tencent", "alipay", "icbc", "cmb", "ccb", "mihoyo", "netease", "meituan")) {
            assertFalse("AutoStealthGuard must not hardcode commercial token: " + commercial,
                    guardSrc.contains(commercial));
        }
    }

    // ==================== 测试辅助方法 ====================

    private static short[] sineFrame(int samples, double freqHz, double amplitude) {
        short[] pcm = new short[samples];
        for (int i = 0; i < samples; i++) {
            double v = Math.sin(2.0 * Math.PI * freqHz * i / VoiceBargeInController.SAMPLE_RATE_HZ) * amplitude;
            pcm[i] = (short) Math.max(Short.MIN_VALUE, Math.min(Short.MAX_VALUE, Math.round(v)));
        }
        return pcm;
    }

    private static short[] constantFrame(int samples, short value) {
        short[] pcm = new short[samples];
        Arrays.fill(pcm, value);
        return pcm;
    }

    private static int countOccurrences(String text, String sub) {
        int count = 0;
        int idx = 0;
        while ((idx = text.indexOf(sub, idx)) >= 0) {
            count++;
            idx += sub.length();
        }
        return count;
    }

    private static String readRepoFile(String relativePath) throws IOException {
        Path direct = Paths.get(relativePath);
        if (Files.exists(direct)) {
            return new String(Files.readAllBytes(direct), StandardCharsets.UTF_8);
        }
        Path parent = Paths.get("..", relativePath);
        if (Files.exists(parent)) {
            return new String(Files.readAllBytes(parent), StandardCharsets.UTF_8);
        }
        throw new IOException("Cannot locate repo file: " + relativePath);
    }

    /** 纯内存 SharedPreferences 上下文，用于 JVM 单元测试持久化校验。 */
    private static final class InMemoryPrefsContext extends ContextWrapper {
        private final Map<String, InMemorySharedPreferences> stores = new HashMap<>();

        InMemoryPrefsContext() {
            super(null);
        }

        @Override
        public Context getApplicationContext() {
            return this;
        }

        @Override
        public SharedPreferences getSharedPreferences(String name, int mode) {
            return stores.computeIfAbsent(name, k -> new InMemorySharedPreferences());
        }
    }

    private static final class InMemorySharedPreferences implements SharedPreferences {
        private final Map<String, Object> data = new HashMap<>();

        @Override public Map<String, ?> getAll() { return new HashMap<>(data); }
        @Override public String getString(String key, String defValue) {
            Object v = data.get(key);
            return v instanceof String ? (String) v : defValue;
        }
        @Override @SuppressWarnings("unchecked")
        public Set<String> getStringSet(String key, Set<String> defValues) {
            Object v = data.get(key);
            return v instanceof Set ? (Set<String>) v : defValues;
        }
        @Override public int getInt(String key, int defValue) {
            Object v = data.get(key);
            return v instanceof Integer ? (Integer) v : defValue;
        }
        @Override public long getLong(String key, long defValue) {
            Object v = data.get(key);
            return v instanceof Long ? (Long) v : defValue;
        }
        @Override public float getFloat(String key, float defValue) {
            Object v = data.get(key);
            return v instanceof Float ? (Float) v : defValue;
        }
        @Override public boolean getBoolean(String key, boolean defValue) {
            Object v = data.get(key);
            return v instanceof Boolean ? (Boolean) v : defValue;
        }
        @Override public boolean contains(String key) { return data.containsKey(key); }
        @Override public void registerOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
        @Override public void unregisterOnSharedPreferenceChangeListener(OnSharedPreferenceChangeListener listener) {}
        @Override public Editor edit() {
            return new Editor() {
                private final Map<String, Object> staged = new HashMap<>();
                private final Set<String> removed = new HashSet<>();
                private boolean cleared = false;

                @Override public Editor putString(String k, String v) { staged.put(k, v); return this; }
                @Override public Editor putStringSet(String k, Set<String> v) { staged.put(k, v); return this; }
                @Override public Editor putInt(String k, int v) { staged.put(k, v); return this; }
                @Override public Editor putLong(String k, long v) { staged.put(k, v); return this; }
                @Override public Editor putFloat(String k, float v) { staged.put(k, v); return this; }
                @Override public Editor putBoolean(String k, boolean v) { staged.put(k, v); return this; }
                @Override public Editor remove(String k) { removed.add(k); return this; }
                @Override public Editor clear() { cleared = true; return this; }
                @Override public boolean commit() {
                    if (cleared) data.clear();
                    for (String k : removed) data.remove(k);
                    data.putAll(staged);
                    return true;
                }
                @Override public void apply() { commit(); }
            };
        }
    }
}
