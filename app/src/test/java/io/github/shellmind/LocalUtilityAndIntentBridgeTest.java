package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.RandomAccessFile;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.HashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.zip.DeflaterOutputStream;

import static io.github.shellmind.LocalUtilityToolPack.*;
import static io.github.shellmind.HarnessV2Contracts.*;
import static io.github.shellmind.NaturalIntentBridge.*;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

/**
 * Contract unit tests for Framework F3:
 * {@link LocalUtilityToolPack} and {@link NaturalIntentBridge}.
 */
public class LocalUtilityAndIntentBridgeTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Test
    public void exportOpenAiToolSchemas_containsFourValidToolsWithoutSlashCommandSyntax() throws Exception {
        JSONArray schemas = LocalUtilityToolPack.exportOpenAiToolSchemas();
        assertEquals(4, schemas.length());

        Set<String> foundNames = new HashSet<>();
        for (int i = 0; i < schemas.length(); i++) {
            JSONObject tool = schemas.getJSONObject(i);
            assertEquals("function", tool.getString("type"));

            JSONObject fn = tool.getJSONObject("function");
            String name = fn.getString("name");
            String description = fn.getString("description");
            assertFalse(name.trim().isEmpty());
            assertFalse(description.trim().isEmpty());
            assertFalse("Tool description must not require slash commands", description.contains("/"));

            JSONObject params = fn.getJSONObject("parameters");
            assertEquals("object", params.getString("type"));
            assertTrue(params.getJSONObject("properties").length() > 0);
            assertTrue(params.getJSONArray("required").length() > 0);

            foundNames.add(name);
        }

        assertTrue(foundNames.contains(LocalUtilityToolPack.TOOL_WEB_SEARCH_AND_DIGEST));
        assertTrue(foundNames.contains(LocalUtilityToolPack.TOOL_READ_LOCAL_DOCUMENT));
        assertTrue(foundNames.contains(LocalUtilityToolPack.TOOL_DELEGATE_TO_DESKTOP_SESSION));
        assertTrue(foundNames.contains(LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP));
    }

    @Test
    public void readLocalDocument_readsUtf8MarkdownAndRespectsTruncationBudget() throws Exception {
        File mdFile = tempFolder.newFile("experiment-notes.md");
        String content = "# 阶段纪要\n第一行：确认手机本地工具直读无需无障碍点击。\n第二行：保留纯净摘要输出。";
        try (FileOutputStream fos = new FileOutputStream(mdFile)) {
            fos.write(content.getBytes(StandardCharsets.UTF_8));
        }

        LocalUtilityToolPack.DocumentReadResult full = LocalUtilityToolPack.readLocalDocument(mdFile, 4096);
        assertTrue(full.ok);
        assertEquals("md", full.format);
        assertFalse(full.truncated);
        assertEquals(content, full.excerpt);
        assertEquals("", full.failureReason);

        File longFile = tempFolder.newFile("long-log.txt");
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 20; i++) {
            sb.append("日志条目-").append(i).append("-用于验证截断护栏\n");
        }
        try (FileOutputStream fos = new FileOutputStream(longFile)) {
            fos.write(sb.toString().getBytes(StandardCharsets.UTF_8));
        }
        LocalUtilityToolPack.DocumentReadResult capped = LocalUtilityToolPack.readLocalDocument(longFile, 64);
        assertTrue(capped.ok);
        assertEquals("txt", capped.format);
        assertTrue(capped.truncated);
        assertEquals(64, capped.excerpt.length());

        File missing = new File(tempFolder.getRoot(), "does-not-exist.txt");
        LocalUtilityToolPack.DocumentReadResult missingRes = LocalUtilityToolPack.readLocalDocument(missing, 1000);
        assertFalse(missingRes.ok);
        assertFalse(missingRes.failureReason.isEmpty());
    }

    @Test
    public void fetchReturnCatchup_parsesCanonicalJsonAndCapsAtThreeBullets() throws Exception {
        final AtomicReference<String> capturedRoute = new AtomicReference<>();
        final AtomicReference<Map<String, String>> capturedParams = new AtomicReference<>();

        LocalUtilityToolPack.DesktopTransportPort mockTransport = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                return LocalUtilityToolPack.TransportReply.failure(405, "unexpected post");
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(
                    String route, Map<String, String> queryParams, int timeoutMs) {
                capturedRoute.set(route);
                capturedParams.set(queryParams);
                try {
                    JSONObject json = new JSONObject();
                    json.put("roomId", "room_alpha");
                    json.put("sinceMessageId", "msg_10");
                    json.put("source", "deterministic");
                    JSONArray bullets = new JSONArray();
                    for (int i = 1; i <= 4; i++) {
                        JSONObject b = new JSONObject();
                        b.put("kind", i == 2 ? "decision" : "update");
                        b.put("text", "进展摘要第 " + i + " 句");
                        b.put("targetMessageId", "msg_1" + i);
                        b.put("targetVersionId", "v" + i);
                        b.put("threadId", "thr_" + i);
                        bullets.put(b);
                    }
                    json.put("bullets", bullets);
                    return LocalUtilityToolPack.TransportReply.success(200, json);
                } catch (Exception e) {
                    throw new AssertionError("Failed to build catchup JSON fixture", e);
                }
            }
        };

        HarnessV2Contracts.CatchupBrief brief = LocalUtilityToolPack.fetchReturnCatchup(
                "room_alpha", "msg_10", mockTransport
        );

        assertEquals(HarnessV2Contracts.ROUTE_ROOM_CATCHUP, capturedRoute.get());
        assertNotNull(capturedParams.get());
        assertEquals("room_alpha", capturedParams.get().get("roomId"));
        assertEquals("msg_10", capturedParams.get().get("sinceMessageId"));

        assertEquals("room_alpha", brief.roomId);
        assertEquals("msg_10", brief.sinceMessageId);
        assertEquals(3, brief.bullets.size());
        assertEquals("进展摘要第 1 句", brief.bullets.get(0).text);
        assertEquals("v2", brief.bullets.get(1).targetVersionId);
    }

    @Test
    public void delegateToDesktopSession_usesCanonicalRouteAndPreservesVersionLock() throws Exception {
        final AtomicReference<String> capturedRoute = new AtomicReference<>();
        final AtomicReference<JSONObject> capturedPayload = new AtomicReference<>();

        LocalUtilityToolPack.DesktopTransportPort mockTransport = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                capturedRoute.set(route);
                capturedPayload.set(payload);
                try {
                    JSONObject resp = new JSONObject();
                    resp.put("ok", true);
                    resp.put("requestId", "req_901");
                    resp.put("targetHostId", "antigravity");
                    resp.put("targetSessionId", "sess_agy_1");
                    resp.put("status", "accepted");
                    resp.put("liveState", "working");
                    resp.put("replyPreview", "电脑端反重力已收到，正在处理第 2 版修改。");
                    return LocalUtilityToolPack.TransportReply.success(200, resp);
                } catch (Exception e) {
                    throw new AssertionError("Failed to build delegate JSON fixture", e);
                }
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(
                    String route, Map<String, String> queryParams, int timeoutMs) throws IOException {
                throw new IOException("unused");
            }
        };

        LocalUtilityToolPack.DelegateRequest req = new LocalUtilityToolPack.DelegateRequest(
                "antigravity",
                "sess_agy_1",
                "D:/projects/ShellMind",
                "把刚才讨论好的第 2 版方案发给电脑反重力直接落地",
                "msg_v2",
                "v2",
                "",
                Collections.emptyList(),
                false,
                10_000
        );

        LocalUtilityToolPack.DelegateResult result = LocalUtilityToolPack.delegateToDesktopSession(req, mockTransport);

        assertEquals(HarnessV2Contracts.ROUTE_MOBILE_DELEGATE, capturedRoute.get());
        assertNotNull(capturedPayload.get());
        assertEquals("v2", capturedPayload.get().getString("refVersionId"));
        assertTrue(capturedPayload.get().getBoolean("versionLock"));
        assertFalse(capturedPayload.get().getString("idempotencyKey").isEmpty());

        assertTrue(result.ok);
        assertEquals("req_901", result.requestId);
        assertEquals(HarnessV2Contracts.LiveState.WORKING, result.liveState);
    }

    @Test
    public void buildVersionLockedReplyPayload_locksRefVersionAndRequiresNoSlashCommand() throws Exception {
        String naturalReply = "第2版这个排布更顺眼，就按这一版继续改，不用再重做";
        JSONObject payload = NaturalIntentBridge.buildVersionLockedReplyPayload(
                naturalReply, "msg_002", "v2"
        );

        assertEquals(HarnessV2Contracts.PROTOCOL, payload.getString("protocol"));
        assertEquals(naturalReply, payload.getString("text"));
        assertFalse(payload.getString("text").startsWith("/"));
        assertEquals("msg_002", payload.getString("refMessageId"));
        assertEquals("v2", payload.getString("refVersionId"));
        assertTrue(payload.getBoolean("versionLock"));
        assertTrue(payload.getBoolean("strictVersionBinding"));
        assertFalse(payload.getBoolean("slashCommandSyntax"));
    }

    @Test
    public void naturalIntentBridge_keepsIdleRepliesCleanAndBuildsCardsOnDemand() {
        HarnessV2Contracts.UnifiedSessionItem agySession = new HarnessV2Contracts.UnifiedSessionItem(
                "sess_agy_main",
                HarnessV2Contracts.SpaceKind.DIRECT_HOST,
                "antigravity",
                "ShellMind 主架构重构",
                "工作中",
                "D:/workspace/ShellMind",
                HarnessV2Contracts.LiveState.WORKING,
                false,
                0,
                1_700_000_000_000L
        );
        List<HarnessV2Contracts.UnifiedSessionItem> sessions = Collections.singletonList(agySession);

        // Ordinary short reply -> zero cards, screen remains clean.
        List<HarnessV2Contracts.ContextualActionCard> idleCards = NaturalIntentBridge.buildContextualCards(
                "好的，明白了，我们继续聊。", "", sessions
        );
        assertTrue(idleCards.isEmpty());

        // Actionable reply with version lock and snapshot hint -> contextual cards appear on demand.
        List<HarnessV2Contracts.ContextualActionCard> cards = NaturalIntentBridge.buildContextualCards(
                "已整理好修改方案并保留改前快照，可以直接发给电脑反重力落地。",
                "v2",
                sessions
        );
        assertEquals(3, cards.size());
        assertEquals(NaturalIntentBridge.CARD_KIND_DELEGATE_DESKTOP, cards.get(0).kind);
        assertEquals("antigravity", cards.get(0).targetHostId);
        assertEquals("sess_agy_main", cards.get(0).targetSessionId);
        assertEquals("v2", cards.get(0).refVersionId);
        assertEquals(NaturalIntentBridge.CARD_KIND_COMPARE_VERSIONS, cards.get(1).kind);
        assertEquals("v2", cards.get(1).refVersionId);
        assertEquals(NaturalIntentBridge.CARD_KIND_RESTORE_SNAPSHOT, cards.get(2).kind);

        // Plain-language routing hint remains advisory and requires no slash commands.
        NaturalIntentBridge.IntentAnalysis analysis = NaturalIntentBridge.analyzeUserUtterance(
                "帮我把这段整理发给电脑上的反重力继续改",
                true,
                sessions
        );
        assertTrue(analysis.advisoryOnly);
        assertEquals(NaturalIntentBridge.IntentRouteHint.CROSS_DEVICE_ASSIST, analysis.routeHint);
        assertEquals("antigravity", analysis.suggestedHostId);
        assertEquals("sess_agy_main", analysis.suggestedSessionId);
        assertEquals(LocalUtilityToolPack.TOOL_DELEGATE_TO_DESKTOP_SESSION, analysis.suggestedToolName);
    }

    private static HttpReply page(String url, String html) { return new HttpReply(200, url, "text/html", html); }

    @Test public void searchRateLimitUsesAlternateRssAndCleansArticle() {
        List<String> urls = Collections.synchronizedList(new ArrayList<>());
        WebDigestResult r = webSearchAndDigest("中文 & A", 1, (url, headers, timeout) -> {
            urls.add(url);
            assertTrue(timeout > 0 && timeout <= DEFAULT_WEB_TIMEOUT_MS);
            if (url.contains("duckduckgo")) return new HttpReply(429, url, "", "");
            if (url.contains("bing.com")) return new HttpReply(200, url, "application/rss+xml",
                    "<rss><channel><item><title>Search &amp; Test</title><link>https://example.org/a</link>"
                            + "<description>搜索片段</description></item></channel></rss>");
            return page(url, "<nav>导航</nav><main>旁白<article><style>bad</style><script>bad()</script>"
                    + "<nav>多余</nav><p>正文&nbsp;&amp; &#x4E2D;&#25991;</p><footer>尾</footer></article></main>");
        });
        assertTrue(r.ok && r.degraded);
        assertTrue(r.failureReason.contains("429"));
        assertEquals(3, urls.size());
        assertTrue(urls.get(0).contains("%26"));
        assertEquals("Search & Test", r.items.get(0).title);
        assertEquals("Bing", r.items.get(0).source);
        assertEquals("正文 & 中文", r.items.get(0).excerpt);
    }

    @Test public void searchUnwrapsRedirectDeduplicatesAndUsesSnippetOnPageTimeout() {
        AtomicInteger calls = new AtomicInteger();
        WebDigestResult r = webSearchAndDigest("topic", 1, (url, h, ms) -> {
            calls.incrementAndGet();
            if (!url.contains("duckduckgo")) {
                assertEquals("https://example.org/p", url);
                throw new SocketTimeoutException();
            }
            return page(url, "<a class='result__a' href='file:///etc/blocked'>skip</a>"
                    + "<a href='//duckduckgo.com/l/?uddg=https%3A%2F%2Fexample.org%2Fp' class='result__a'>hit</a>"
                    + "<a class='result__snippet'>有用的 <b>摘要</b></a>");
        });
        assertEquals(2, calls.get());
        assertTrue(r.ok && r.degraded && r.failureReason.contains("超时"));
        assertEquals("有用的 摘要", r.items.get(0).excerpt);
        assertEquals("DuckDuckGo", r.items.get(0).source);
    }

    @Test public void unavailableSourcesNeverFabricatePageAndLocalUrlsNeverLeaveDevice() {
        WebDigestResult r = webSearchAndDigest("x", 4, (url, h, ms) -> {
            if (url.contains("duckduckgo")) throw new SocketTimeoutException();
            return new HttpReply(503, url, "text/html", "<b>Service error</b>");
        });
        assertFalse(r.ok);
        assertTrue(r.items.isEmpty() && r.failureReason.contains("503") && r.failureReason.contains("超时"));
        for (String url : Arrays.asList("https://127.0.0.1/a", "https://a.local/", "http://example.org/")) {
            assertFalse(webSearchAndDigest(url, 1, (u, headers, ms) -> { throw new AssertionError(); }).ok);
        }
    }

    @Test public void searchCanonicalJsonSkipsUnsafeTargetsAndCoalescesFragmentVariants() {
        AtomicInteger pages = new AtomicInteger();
        WebDigestResult r = webSearchAndDigest("topic", 2, (url, h, ms) -> {
            if (url.contains("duckduckgo")) return new HttpReply(200, url, "application/json",
                    "{\"items\":[{\"url\":\"https://192.168.0.1/\"},{\"url\":\"https://example.org/#a\"},"
                            + "{\"url\":\"https://example.org/#b\"},{\"url\":\"https://example.org/next\"}]}");
            pages.incrementAndGet();
            return page(url, "<title>Readable</title><nav>no</nav><main>" + "a".repeat(900) + "</main>");
        });
        assertTrue(r.ok);
        assertFalse(r.degraded);
        assertEquals(2, pages.get());
        assertEquals(600, r.items.get(0).excerpt.length());
        assertEquals("Readable", r.items.get(0).title);
    }

    private File sample(String name, byte[] bytes) throws Exception {
        File f = tempFolder.newFile(name);
        Files.write(f.toPath(), bytes);
        return f;
    }

    @Test public void encodedDocumentsHandleBomUtf16LateGbAndMalformedUnicode() throws Exception {
        String data = "文档正文\n摘要𠀀";
        for (String encoding : Arrays.asList("UTF-8", "UTF-16LE", "UTF-16BE", "UTF-32LE", "UTF-32BE")) {
            File f = sample(encoding + ".md", ("\ufeff" + data).getBytes(Charset.forName(encoding)));
            DocumentReadResult r = readLocalDocument(f, 200);
            assertTrue(encoding, r.ok);
            assertEquals(data, r.excerpt);
            assertEquals(data.length(), r.totalChars);
        }
        String late = "a".repeat(8192) + "普通中文测试";
        assertEquals(late, readLocalDocument(sample("chinese.txt", late.getBytes("GB18030")), 20000).excerpt);
        assertEquals("abc中文", readLocalDocument(sample("wide.txt", "abc中文".getBytes("UTF-16LE")), 64).excerpt);
        assertFalse(readLocalDocument(sample("invalid.txt", new byte[]{-1, -2, 65}), 64).ok);
        assertEquals("A", readLocalDocument(sample("emoji.txt", "A😀B".getBytes(StandardCharsets.UTF_8)), 2).excerpt);
    }

    @Test public void structuredDocumentsSampleWithoutMaterializingWholeTree() throws Exception {
        String json = "{\"name\":\"" + "x".repeat(200000) + "\",\"nested\":{\"last_key\":3}}";
        DocumentReadResult keys = readLocalDocument(sample("data.json", json.getBytes(StandardCharsets.UTF_8)), 96);
        assertTrue(keys.ok && keys.truncated && keys.excerpt.contains("last_key"));
        assertEquals(json.length(), keys.totalChars);
        assertTrue(keys.excerpt.length() <= 96);
        String csv = "姓名,城市\r\n\"李\n明\",上海\r\n" + "张三,成都\r\n".repeat(10000);
        DocumentReadResult rows = readLocalDocument(sample("rows.csv", csv.getBytes(StandardCharsets.UTF_8)), 120);
        assertTrue(rows.truncated && rows.excerpt.contains("姓名,城市") && rows.excerpt.contains("样本"));
        assertTrue(rows.excerpt.contains("\"李\n明\",上海") && rows.excerpt.length() <= 120);
    }

    @Test public void exactTextLimitAndBothOverLimitFiles() throws Exception {
        File text = tempFolder.newFile("limit.txt");
        try (FileOutputStream out = new FileOutputStream(text)) {
            byte[] buffer = new byte[65536];
            Arrays.fill(buffer, (byte) 'x');
            for (long n = 0; n < MAX_TEXT_FILE_BYTES; n += buffer.length) out.write(buffer);
        }
        assertEquals(MAX_TEXT_FILE_BYTES, readLocalDocument(text, 64).totalChars);
        try (RandomAccessFile f = new RandomAccessFile(text, "rw")) { f.setLength(MAX_TEXT_FILE_BYTES + 1); }
        assertTrue(readLocalDocument(text, 64).failureReason.contains("10MB"));
        File pdf = tempFolder.newFile("limit.pdf");
        try (RandomAccessFile f = new RandomAccessFile(pdf, "rw")) { f.setLength(MAX_PDF_FILE_BYTES + 1); }
        assertTrue(readLocalDocument(pdf, 64).failureReason.contains("25MB"));
    }

    private File makePdf() throws Exception {
        ByteArrayOutputStream compressed = new ByteArrayOutputStream();
        try (DeflaterOutputStream zip = new DeflaterOutputStream(compressed)) {
            zip.write("BT /F1 12 Tf 20 20 Td (Hello \\(local\\)) Tj [(image) -10 (less)] TJ ET".getBytes(StandardCharsets.US_ASCII));
        }
        String[] body = {"<< /Type /Catalog /Pages 2 0 R >>", "<< /Type /Pages /Count 1 /Kids [3 0 R] >>",
                "<< /Type /Page /Parent 2 0 R /MediaBox [0 0 100 100] /Resources << /Font << /F1 4 0 R >> >> /Contents 5 0 R >>",
                "<< /Type /Font /Subtype /Type1 /BaseFont /Helvetica >>",
                "<< /Length " + compressed.size() + " /Filter /FlateDecode >>\nstream\n"
                        + compressed.toString("ISO-8859-1") + "\nendstream"};
        StringBuilder file = new StringBuilder("%PDF-1.4\n"), offsets = new StringBuilder("xref\n0 6\n0000000000 65535 f \n");
        for (int i = 0; i < body.length; i++) {
            offsets.append(String.format(java.util.Locale.ROOT, "%010d 00000 n \n", file.length()));
            file.append(i + 1).append(" 0 obj\n").append(body[i]).append("\nendobj\n");
        }
        int xref = file.length();
        file.append(offsets).append("trailer\n<< /Size 6 /Root 1 0 R >>\nstartxref\n").append(xref).append("\n%%EOF\n");
        return sample("actual.pdf", file.toString().getBytes(StandardCharsets.ISO_8859_1));
    }

    @Test public void compressedRealPdfStreamReadOnJvmWithoutRenderer() throws Exception {
        DocumentReadResult pdf = readLocalDocument(makePdf(), 200);
        assertTrue(pdf.failureReason, pdf.ok);
        assertEquals("Hello (local)\nimageless", pdf.excerpt);
    }

    @Test public void mixedPdfUsesOcrOnlyForEmptyPagesAndReportsIncompletePages() throws Exception {
        List<Integer> scanned = new ArrayList<>();
        DocumentReadResult r = readPdfPages(tempFolder.newFile("mixed.pdf"), 300, new PdfPages() {
            public int count() { return 3; }
            public String text(int page) { return page == 0 ? "原生文字" : ""; }
            public String ocr(int page, int timeout) {
                assertTrue(timeout <= 6500 && timeout > 0);
                scanned.add(page);
                return page == 1 ? "本地识别" : "";
            }
        });
        assertTrue(r.ok && r.truncated);
        assertEquals(Arrays.asList(1, 2), scanned);
        assertTrue(r.excerpt.contains("原生文字") && r.excerpt.contains("第 2 页\n本地识别"));
        assertTrue(r.failureReason.contains("1 页"));
    }

    @Test public void mixedScanKeepsTheFirstReadAndReturnsTheRealAlternativeWithPageAndOffset() throws Exception {
        AtomicInteger repeats = new AtomicInteger();
        DocumentReadResult r = readPdfPages(tempFolder.newFile("scan-zero.pdf"), 300, new PdfPages() {
            public int count() { return 2; }
            public String text(int page) { return page == 0 ? "PAPER 01489" : ""; }
            public String ocr(int page, int timeout) {
                assertEquals(1, page);
                return "离线识别\nSCAN O1489\nLOCAL PAPER";
            }
            public String secondOcr(int page, int timeout) {
                repeats.incrementAndGet();
                assertTrue(timeout > 0 && timeout <= 1500);
                return "离线识别\nSCAN 01489\nLOCAL PAPER";
            }
        });
        assertEquals(1, repeats.get());
        assertTrue(r.ok && !r.truncated && r.reviewRequired);
        assertEquals(Collections.singletonList(2), r.ocrPages);
        assertEquals("第 1 页\nPAPER 01489\n\n第 2 页\n离线识别\nSCAN O1489\nLOCAL PAPER", r.excerpt);
        assertTrue(r.failureReason.isEmpty());
        assertEquals(1, r.ocrReview.size());
        OcrReadingReview hint = r.ocrReview.get(0);
        assertEquals(2, hint.page);
        assertEquals(r.excerpt.indexOf("O1489"), hint.offset);
        assertEquals("O1489", hint.observed);
        assertEquals("01489", hint.alternative);
        assertTrue(r.ocrWarning.contains("第 2 页") && r.ocrWarning.contains("01489"));
        assertTrue(r.ocrWarning.contains("第 1 位初读为字母 O，复读为数字 0"));
        assertTrue(r.ocrWarning.contains("编号尚未核实"));
        JSONObject json = r.toJson();
        assertTrue(json.getBoolean("reviewRequired"));
        assertEquals(2, json.getJSONArray("ocrPages").getInt(0));
        assertEquals("01489", json.getJSONArray("ocrReview").getJSONObject(0).getString("alternative"));
        assertEquals(1, json.getJSONArray("ocrReview").getJSONObject(0).getInt("position"));
        assertEquals("字母 O", json.getJSONArray("ocrReview").getJSONObject(0).getString("observedCharacterName"));
        assertEquals("数字 0", json.getJSONArray("ocrReview").getJSONObject(0).getString("alternativeCharacterName"));
    }

    private DocumentReadResult scanPair(String primary, String secondary, int maxChars) throws Exception {
        return readPdfPages(tempFolder.newFile(), maxChars, new PdfPages() {
            public int count() { return 1; }
            public String text(int page) { return ""; }
            public String ocr(int page, int timeout) { return primary; }
            public String secondOcr(int page, int timeout) throws IOException {
                if (secondary == null) throw new IOException("unavailable");
                return secondary;
            }
        });
    }

    @Test public void neverConvertALetterOrBorrowAnUnrelatedNumber() throws Exception {
        for (String second : Arrays.asList("SCAN O1489", "NOTE 01489", "SCAN 02489", "OTHER\nSCAN 01489", null)) {
            DocumentReadResult r = scanPair("SCAN O1489", second, 100);
            assertTrue(r.ok && r.reviewRequired);
            assertEquals("SCAN O1489", r.excerpt);
            assertEquals("", r.ocrReview.get(0).alternative);
            assertFalse(r.ocrWarning.contains("01489"));
            assertTrue(r.ocrWarning.contains("第 1 位读作字母 O") && !r.ocrWarning.contains("复读为"));
            assertEquals("", r.ocrReview.get(0).alternativeCharacterName);
        }
        DocumentReadResult reverse = scanPair("SCAN 01489", "SCAN O1489", 100);
        assertEquals("O1489", reverse.ocrReview.get(0).alternative);
        assertEquals("SCAN 01489", reverse.excerpt);
        assertTrue(reverse.ocrWarning.contains("初读为数字 0，复读为字母 O"));
        DocumentReadResult stable = scanPair("SCAN 90731", "SCAN 90731", 100);
        assertTrue(stable.ok && !stable.reviewRequired && stable.ocrWarning.isEmpty());
        assertEquals(Collections.singletonList(1), stable.ocrPages);
    }

    @Test public void disputedPositionIsInTheTokenNotThePageOrTheFirstZero() throws Exception {
        DocumentReadResult r = scanPair("文档 🔎 700o8", "文档 🔎 70008", 100);
        assertEquals(4, r.ocrReview.get(0).position);
        assertTrue(r.ocrWarning.contains("第 4 位初读为小写字母 o，复读为数字 0"));
        assertEquals("文档 🔎 700o8", r.excerpt);
        DocumentReadResult two = scanPair("70O8o", "70080", 100);
        assertEquals(3, two.ocrReview.get(0).position);
        assertEquals("70080", two.ocrReview.get(0).alternative);
        assertEquals("70O8o", two.excerpt);
    }

    @Test public void singleLetterDoesNotSuggestASecondReadOrAnotherIdentifier() throws Exception {
        DocumentReadResult mixed = scanPair("SCAN 70o", null, 100);
        assertTrue(mixed.ocrWarning.contains("第 3 位读作小写字母 o，可能与数字 0 混淆"));
        assertTrue(mixed.ocrWarning.contains("编号尚未核实"));
        assertEquals("", mixed.ocrReview.get(0).alternativeCharacterName);
        assertFalse(mixed.ocrWarning.contains("700") || mixed.ocrWarning.contains("复读"));
    }

    @Test public void scanWarningsNeverLeakOutsideAnExcerptOrFromTextPages() throws Exception {
        DocumentReadResult clipped = scanPair("🔎 O1489 SECRET O3552", "🔎 01489 SECRET 03552", 8);
        assertTrue(clipped.truncated);
        assertEquals("🔎 O1489", clipped.excerpt);
        assertEquals(3, clipped.ocrReview.get(0).offset);
        assertFalse(clipped.toJson().toString().contains("3552"));
        assertFalse(scanPair("SCAN O1489", "SCAN 01489", 8).reviewRequired);
        assertFalse(scanPair("HO1489X  NONE OO", "H01489X  NONE OO", 100).reviewRequired);
        DocumentReadResult nativeOnly = readPdfPages(tempFolder.newFile(), 100, new PdfPages() {
            public int count() { return 1; }
            public String text(int page) { return "SCAN O1489"; }
            public String ocr(int page, int timeout) { throw new AssertionError("text is already present"); }
        });
        assertTrue(nativeOnly.ocrPages.isEmpty() && nativeOnly.ocrReview.isEmpty());
        assertFalse(nativeOnly.reviewRequired);
    }

    @Test public void repeatReadsAreBoundedWithoutDroppingLaterPrimaryText() throws Exception {
        AtomicInteger repeats = new AtomicInteger();
        DocumentReadResult r = readPdfPages(tempFolder.newFile(), 5000, new PdfPages() {
            public int count() { return 12; }
            public String text(int page) { return ""; }
            public String ocr(int page, int timeout) { return "O1489"; }
            public String secondOcr(int page, int timeout) { repeats.incrementAndGet(); return "01489"; }
        });
        assertEquals(4, repeats.get());
        assertEquals(8, r.ocrReview.size());
        assertEquals(12, r.ocrPages.size());
        assertTrue(r.excerpt.endsWith("第 12 页\nO1489"));
        assertTrue(r.ok && !r.truncated);
    }

    private static JSONObject obj(Object... pairs) {
        try {
            JSONObject out = new JSONObject();
            for (int i = 0; i < pairs.length; i += 2) out.put((String) pairs[i], pairs[i + 1]);
            return out;
        } catch (Exception malformed) { throw new AssertionError(malformed); }
    }
    private static final class Journal implements Values {
        final Map<String, String> data = new HashMap<>();
        boolean writable = true;
        public String read(String k) { return data.getOrDefault(k, ""); }
        public boolean write(String k, String v) { if (writable) data.put(k, v); return writable; }
    }
    private static class Port implements DesktopTransportPort {
        final UtilityState state;
        Port() { this(new Journal()); }
        Port(Journal values) { state = new UtilityState("test-computer", values); }
        public UtilityState state() { return state; }
        public TransportReply postJson(String route, JSONObject data, int timeout) throws IOException {
            throw new AssertionError("unexpected write " + route);
        }
        public TransportReply getJson(String route, Map<String,String> params, int timeout) throws IOException {
            throw new AssertionError("unexpected query " + route);
        }
    }
    private static DelegateRequest request(String key, String instruction, boolean wait, String... attachments) {
        return new DelegateRequest("codex", "original-1", "D:/example", instruction, "", "",
                key, Arrays.asList(attachments), wait, 3000);
    }
    private static JSONObject receipt(String id, String state) {
        return obj("ok", true, "hostId", "codex", "sessionId", "original-1", "conversationId", "original-1",
                "workspaceDir", "D:/example", "requestId", id, "deliveryId", "delivery-1", "state", state,
                "deliveryStatus", "sent_live", "completed", "replied".equals(state), "partial", false);
    }

    @Test public void timeoutAfterSendRestartsWithReadOnlyOriginalLookupAndRefusesChangedBody() {
        Journal journal = new Journal();
        DelegateRequest req = request("retry-123", "secret text", false);
        AtomicInteger posts = new AtomicInteger();
        Port first = new Port(journal) {
            public TransportReply postJson(String route, JSONObject data, int timeout) throws IOException {
                posts.incrementAndGet();
                throw new SocketTimeoutException();
            }
        };
        assertEquals("unknown", delegateToDesktopSession(req, first).status);
        assertFalse(journal.data.toString().contains("secret text"));
        Port restarted = new Port(journal) {
            public TransportReply getJson(String route, Map<String,String> query, int timeout) {
                assertEquals(ROUTE_MOBILE_DELEGATE, route);
                assertEquals("receipt", query.get("action"));
                assertEquals("retry-123", query.get("requestId"));
                return TransportReply.success(200, obj("data", obj("receipt",
                        obj("requestId", "retry-123", "status", "replied", "reply", "确认完成", "readConfirmed", true))));
            }
        };
        DelegateResult result = delegateToDesktopSession(req, restarted);
        assertTrue(result.ok && result.readConfirmed);
        assertEquals("确认完成", result.replyPreview);
        assertEquals("conflict", delegateToDesktopSession(request("retry-123", "changed", false), restarted).status);
        assertEquals(1, posts.get());
        journal.writable = false;
        assertFalse(delegateToDesktopSession(request("another", "more", false), restarted).ok);
    }

    @Test public void asyncPollOnlyUsesOriginalReceiptAndNeverTreatsAcceptedAsRead() throws Exception {
        AtomicInteger posts = new AtomicInteger(), reads = new AtomicInteger();
        Port port = new Port() {
            public TransportReply postJson(String route, JSONObject data, int timeout) {
                posts.incrementAndGet();
                return TransportReply.success(202, obj("requestId", "assigned", "status", "accepted"));
            }
            public TransportReply getJson(String route, Map<String,String> query, int timeout) {
                assertEquals("assigned", query.get("requestId"));
                assertEquals("wait-for-it", query.get("idempotencyKey"));
                if (reads.incrementAndGet() == 1) return TransportReply.success(200, obj("requestId", "assigned", "status", "working"));
                return TransportReply.success(200, obj("requestId", "assigned", "status", "replied", "replyPreview", "完成"));
            }
        };
        DelegateRequest req = request("wait-for-it", "statement", true);
        DelegateResult result = delegateAsync(req, port, Runnable::run).get();
        assertEquals("完成", result.replyPreview);
        assertFalse(result.readConfirmed);
        assertEquals(LiveState.REPLIED, result.liveState);
        assertEquals("完成", delegateToDesktopSession(req, port).replyPreview);
        assertEquals(1, posts.get());
        assertEquals(2, reads.get());
    }

    @Test public void wrongRecipientOrReceiptIdIsNeverReportedAsSuccess() {
        Port port = new Port() {
            public TransportReply postJson(String route, JSONObject data, int timeout) {
                return TransportReply.success(200, obj("requestId", "k1", "targetSessionId", "other", "status", "replied"));
            }
            public TransportReply getJson(String route, Map<String,String> params, int timeout) {
                return TransportReply.success(200, obj("requestId", "wrong", "status", "replied"));
            }
        };
        DelegateRequest req = request("k1", "safe", false);
        assertFalse(delegateToDesktopSession(req, port).ok);
        assertFalse(lookupDelegateReceipt(req, port).ok);
    }

    @Test public void encryptedAdapterRequiresPairAndNeverDowngradesLockedRequestToChat() {
        try { pairedDesktop(null, null, Collections.emptyList()); throw new AssertionError(); }
        catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("配对")); }
        Port port = new Port() {
            public boolean originalChat() { return true; }
            public TransportReply postJson(String route, JSONObject data, int timeout) {
                assertEquals(ROUTE_MOBILE_DELEGATE, route);
                assertTrue(data.optBoolean("strictVersionBinding"));
                assertEquals("ref-v2", data.optString("refVersionId"));
                return TransportReply.failure(404, "missing");
            }
        };
        DelegateRequest req = new DelegateRequest("codex", "session", "D:/project", "edit", "m-1", "ref-v2",
                "stable", Collections.emptyList(), false, 1000);
        assertEquals("rejected", delegateToDesktopSession(req, port).status);
    }

    @Test public void originalChatUploadsBoundChunksBeforeDispatchAndChecksFinalReceipt() throws Exception {
        String uri = "content://selected/private";
        byte[] pdf = ("%PDF-1.4\n" + "a".repeat(300000) + "\n%%EOF\n").getBytes(StandardCharsets.US_ASCII);
        ByteArrayOutputStream received = new ByteArrayOutputStream();
        AtomicReference<String> upload = new AtomicReference<>();
        AtomicInteger chunks = new AtomicInteger(), posts = new AtomicInteger(), polls = new AtomicInteger();
        Journal journal = new Journal();
        Port port = new Port(journal) {
            public boolean originalChat() { return true; }
            public ConversationMaterials.Item copySelected(String selected, int left) throws Exception {
                assertEquals(uri, selected);
                return ConversationMaterials.Item.copy(tempFolder.getRoot(), "attachment.pdf", "application/pdf",
                        new ByteArrayInputStream(pdf), left);
            }
            public TransportReply postJson(String route, JSONObject data, int timeout) {
                assertEquals("bound", data.optString("requestId"));
                assertEquals("original-1", data.optString("sessionId"));
                assertEquals("D:/example", data.optString("workspaceDir"));
                assertFalse(data.toString().contains("private"));
                if (ConversationMaterials.PATH.equals(route)) {
                    chunks.incrementAndGet();
                    assertEquals("codex", data.optString("hostId"));
                    assertEquals(received.size(), data.optInt("offset"));
                    byte[] chunk = Base64.getDecoder().decode(data.optString("dataB64"));
                    received.write(chunk, 0, chunk.length);
                    upload.compareAndSet(null, data.optString("uploadId"));
                    assertEquals(upload.get(), data.optString("uploadId"));
                    return TransportReply.success(200, obj("ok", true, "sha256", data.optString("sha256"),
                            "uploadId", upload.get(), "offset", data.optInt("offset"), "nextOffset", received.size(),
                            "complete", received.size() == pdf.length));
                }
                assertEquals(RemoteCodexChat.CHAT, route);
                assertEquals("codex", data.optString("targetHostId"));
                if ("receipt".equals(data.optString("action"))) {
                    polls.incrementAndGet();
                    assertFalse(data.has("text"));
                    assertEquals("delivery-1", data.optString("deliveryId"));
                    return TransportReply.success(200, add(receipt("bound", "replied"), "reply", "已复核"));
                }
                posts.incrementAndGet();
                assertEquals(upload.get(), data.optString("uploadId"));
                assertEquals("existing", data.optString("mode"));
                assertFalse(data.has("attachmentUris"));
                assertEquals(pdf.length, data.optJSONArray("attachments").optJSONObject(0).optInt("size"));
                JSONObject r = add(receipt("bound", "queued"), "uploadId", upload.get());
                return TransportReply.success(200, add(add(r, "attachmentsAccepted", true), "acceptedAttachmentCount", 1));
            }
        };
        DelegateRequest req = request("bound", "核对测试附件", true, uri);
        DelegateResult result = delegateToDesktopSession(req, port);
        assertTrue(result.failureReason, result.ok);
        assertEquals("已复核", result.replyPreview);
        assertEquals("delivery-1", result.deliveryId);
        assertTrue(Arrays.equals(received.toByteArray(), pdf));
        assertEquals(2, chunks.get());
        assertEquals(1, posts.get());
        assertEquals(1, polls.get());
        assertFalse(journal.data.toString().contains("attachment.pdf"));
        assertEquals(0, tempFolder.getRoot().list().length);
    }

    private static JSONObject add(JSONObject o, String k, Object v) {
        try { return o.put(k, v); } catch (Exception e) { throw new AssertionError(e); }
    }

    @Test public void wrongChunkDigestBlocksDispatchAndRetainsOriginalUploadId() {
        AtomicReference<String> id = new AtomicReference<>();
        AtomicInteger chunks = new AtomicInteger();
        Port port = new Port() {
            public ConversationMaterials.Item copySelected(String uri, int bytes) throws Exception {
                return ConversationMaterials.Item.copy(tempFolder.getRoot(), "sample.txt", "text/plain",
                        new ByteArrayInputStream("abc".getBytes(StandardCharsets.UTF_8)), bytes);
            }
            public TransportReply postJson(String route, JSONObject data, int timeout) {
                assertEquals("/api/exoskeleton/mobile/material", route);
                chunks.incrementAndGet();
                id.compareAndSet(null, data.optString("uploadId"));
                assertEquals(id.get(), data.optString("uploadId"));
                return TransportReply.success(200, obj("ok", true, "uploadId", id.get(), "offset", 0,
                        "nextOffset", 3, "complete", true, "sha256", "different"));
            }
        };
        DelegateRequest req = request("bad", "检查", false, "content://selected/1");
        assertFalse(delegateToDesktopSession(req, port).ok);
        assertFalse(delegateToDesktopSession(req, port).ok);
        assertEquals(2, chunks.get());
    }

    @Test public void catchupReadsPersistentCursorAndCachesOnlyCurrentRoom() {
        Journal journal = new Journal();
        new UtilityState("test-computer", journal).markRead("room", "m1");
        AtomicInteger calls = new AtomicInteger();
        Port p = new Port(journal) {
            public TransportReply getJson(String route, Map<String,String> params, int timeout) {
                calls.incrementAndGet();
                assertEquals("m1", params.get("sinceMessageId"));
                assertEquals("false", params.get("useFlash"));
                JSONObject line = obj("text", "已完成。其他内容", "targetMessageId", "m2");
                return TransportReply.success(200, obj("data", obj("catchup", obj("roomId", "room",
                        "sinceMessageId", "m1", "bullets", new JSONArray().put(line)))));
            }
        };
        assertEquals("已完成。", fetchReturnCatchup("room", "", p).bullets.get(0).text);
        assertEquals("m2", fetchReturnCatchup("room", "", p).bullets.get(0).targetMessageId);
        assertEquals("m1", p.state.cursor("room"));
        assertEquals("", p.state.cursor("elsewhere"));
        assertEquals(1, calls.get());
        p.state.setTimeline("room", Collections.emptyList());
        fetchReturnCatchup("room", "", p);
        assertEquals(2, calls.get());
    }

    private static DualSpeedMessage message(String id, String text, String thread) {
        return DualSpeedMessage.fromJson(obj("roomId", "room", "id", id, "text", text,
                "threadId", thread, "refVersionId", "v-" + id));
    }

    @Test public void briefKeepsTheNewArrangementAndWarningsAcrossSentences() {
        UtilityState s = new UtilityState();
        s.setTimeline("room", Arrays.asList(
                message("b1", "集合时间改了。周四 18:00 在南门见。", "trip"),
                message("b2", "页面已交付。暂不能发布，等客户复查。", "print"),
                message("b3", "小陈负责拿钥匙。", "trip"),
                message("b4", "要不要改到周五？", "trip"),
                message("b5", "收到，谢谢大家！", "")));
        CatchupBrief b = fetchReturnCatchup("room", "", null, s);
        assertEquals(3, b.bullets.size());
        assertEquals("集合时间改了，周四 18:00 在南门见。", b.bullets.get(0).text);
        assertEquals("decision", b.bullets.get(0).kind);
        assertEquals("v-b1", b.bullets.get(0).targetVersionId);
        assertEquals("trip", b.bullets.get(0).threadId);
        assertEquals("blocker", b.bullets.get(1).kind);
        assertTrue(b.bullets.get(1).text.contains("暂不能发布"));
        assertEquals("b3", b.bullets.get(2).targetMessageId);
    }

    @Test public void briefSeparatesQuestionsAndCorrectionsInDifferentThreads() {
        UtilityState s = new UtilityState();
        for (String text : Arrays.asList("建议改用第二版。", "他说的原话是“已决定打印”。",
                "要不要取消演示？", "尚未决定采用哪份。")) {
            s.setTimeline("room", Collections.singletonList(message("one", text, "")));
            CatchupBrief b = fetchReturnCatchup("room", "", null, s);
            assertEquals(1, b.bullets.size());
            assertFalse("decision".equals(b.bullets.get(0).kind));
        }
        s.setTimeline("room", Arrays.asList(message("x", "已决定发布。", "a"),
                message("y", "已决定内部试用。", "b"), message("z", "刚才的决定撤回。新的时间还没定。", "a")));
        CatchupBrief b = fetchReturnCatchup("room", "", null, s);
        assertEquals(2, b.bullets.size());
        assertEquals("z", b.bullets.get(0).targetMessageId);
        assertEquals("y", b.bullets.get(1).targetMessageId);
    }

    @Test public void longBriefPrefersLaterCorrectionAndRespectsCodePoints() {
        UtilityState s = new UtilityState();
        s.setTimeline("room", Arrays.asList(
                message("m", "上月的安排".repeat(40) + "。更正，暂缓执行，等新通知。", ""),
                message("n", "𠀀".repeat(100), "")));
        CatchupBrief b = fetchReturnCatchup("room", "", null, s);
        assertTrue(b.bullets.get(0).text.contains("暂缓执行"));
        assertEquals("𠀀".repeat(79) + "…", b.bullets.get(1).text);
    }

    @Test public void offlineBriefOrdersThreeRealAnchorsAndNeverConfusesWrongRoomOrExpiredCursor() {
        Port port = new Port() {
            public TransportReply getJson(String path, Map<String,String> params, int ms) {
                return TransportReply.success(200, obj("catchup", obj("roomId", "wrong", "bullets",
                        new JSONArray().put(obj("text", "cross-room")))));
            }
        };
        UtilityState state = port.state();
        state.markRead("room", "seen");
        state.setTimeline("room", Arrays.asList(message("before", "决定过期", ""), message("seen", "确认", ""),
                message("m1", "已提交测试版", ""), message("m2", "旧分歧", "discussion"),
                message("m3", "决定改为蓝色。无需重复", ""), message("m4", "等待确认", "discussion"),
                message("m5", "状态更新", "")));
        CatchupBrief b = fetchReturnCatchup("room", "", port);
        assertEquals("offline_deterministic", b.source);
        assertEquals(3, b.bullets.size());
        assertEquals("m3", b.bullets.get(0).targetMessageId);
        assertEquals("v-m3", b.bullets.get(0).targetVersionId);
        assertEquals("m4", b.bullets.get(1).targetMessageId);
        assertEquals("discussion", b.bullets.get(1).threadId);
        assertEquals("m1", b.bullets.get(2).targetMessageId);
        assertTrue(fetchReturnCatchup("room", "gone", null, state).bullets.isEmpty());
        assertEquals("seen", state.cursor("room"));
    }

    private static UnifiedSessionItem session(String id, String host, String project, boolean needsHuman, long at,
                                              LiveState live) {
        return new UnifiedSessionItem(id, SpaceKind.DIRECT_HOST, host, project + " 开发", "", "C:/work/" + project,
                live, needsHuman, 0, at);
    }

    @Test public void rankingUsesExplicitProjectBeforeNeedsHumanAndRecencyWithoutGuessingAmbiguousTarget() {
        List<UnifiedSessionItem> targets = Arrays.asList(
                session("unrelated", "antigravity", "Beta", true, 3000, LiveState.WORKING),
                session("newer", "codex", "Alpha", false, 2000, LiveState.WORKING),
                session("needs-human", "codex", "Beta", true, 1000, LiveState.WAITING),
                session("tiny", "codex", "A", false, 0, LiveState.WAITING));
        IntentAnalysis a = analyzeUserUtterance("把 Beta 交给电脑上的 Codex 继续", true, targets);
        assertEquals("needs-human", a.suggestedSessionId);
        assertEquals("codex", a.suggestedHostId);
        assertEquals("newer", analyzeUserUtterance("交给电脑上的 Codex 处理 Alpha", true, targets).suggestedSessionId);
        IntentAnalysis unsure = analyzeUserUtterance("发给电脑上的 Codex", true, targets);
        assertTrue(unsure.requiresTargetSelection);
        assertEquals("needs-human", unsure.candidateSessionIds.get(0));
        assertEquals("", unsure.suggestedSessionId);
        assertEquals("", unsure.suggestedToolName);
        assertEquals(IntentRouteHint.LOCAL_ONLY, analyzeUserUtterance("随便聊聊", true, targets).routeHint);
        assertEquals(TOOL_WEB_SEARCH_AND_DIGEST, analyzeUserUtterance("联网查一下 Codex 是什么", true, targets).suggestedToolName);
    }

    @Test public void previousConversationCarriesOnlyItsOwnVersionAndOfflineHintDoesNotClaimQueued() {
        List<UnifiedSessionItem> targets = Arrays.asList(session("offline", "codex", "Alpha", true, 200, LiveState.OFFLINE),
                session("online", "antigravity", "Beta", false, 1, LiveState.WORKING));
        LocalViewState previous = new LocalViewState("offline", 0, "", "m1", "v2", null);
        IntentAnalysis original = analyzeUserUtterance("继续刚才那个项目的上一版", true, targets, AccessMode.STANDARD, previous);
        assertEquals("offline", original.suggestedSessionId);
        assertEquals("v2", original.refVersionId);
        assertEquals("m1", original.refMessageId);
        assertFalse(original.desktopReachable);
        assertTrue(original.humanFallbackNote.contains("草稿"));
        assertFalse(original.humanFallbackNote.contains("已排队"));
        assertEquals("", original.suggestedToolName);
        IntentAnalysis other = analyzeUserUtterance("把刚才的发给反重力继续", true, targets, AccessMode.STANDARD, previous);
        assertEquals("online", other.suggestedSessionId);
        assertEquals("", other.refVersionId);
        assertTrue(buildContextualCards("这份修改方案交给电脑上的 Codex", "", targets).isEmpty());
    }

    @Test public void privacyOverridesFullAccessWhileSensitiveActionStillFlagged() {
        String text = "只在本地，别传到网上，删除文件并清空";
        IntentAnalysis standard = analyzeUserUtterance(text, true, null, AccessMode.STANDARD, null);
        IntentAnalysis full = analyzeUserUtterance(text, true, null, AccessMode.FULL_ACCESS, null);
        assertTrue(standard.requiresInlineApproval);
        assertFalse(full.requiresInlineApproval);
        assertTrue(full.sensitiveActionDetected && full.advisoryOnly && full.explicitLocalOnly);
        assertEquals(IntentRouteHint.LOCAL_ONLY, full.routeHint);
        assertFalse(full.requiresDesktopOnline);
        assertEquals("", full.suggestedToolName);
        assertEquals(TOOL_READ_LOCAL_DOCUMENT, analyzeUserUtterance("不要联网，读一下这个文件 report.pdf",
                true, null, AccessMode.FULL_ACCESS, null).suggestedToolName);
    }

    @Test public void structuredCardsValidateReferencesRetargetAndConsumeOnlyOnce() {
        List<UnifiedSessionItem> targets = Arrays.asList(session("one", "codex", "Alpha", true, 12, LiveState.WORKING),
                session("two", "antigravity", "Beta", false, 13, LiveState.WAITING));
        JSONArray actions = new JSONArray().put(obj("kind", "unsupported"))
                .put(obj("kind", CARD_KIND_OPEN_FILE, "fileRef", "file:///personal"))
                .put(obj("kind", CARD_KIND_COMPARE_VERSIONS, "refVersionId", "v4"))
                .put(obj("kind", CARD_KIND_RESTORE_SNAPSHOT, "snapshotId", "snap", "refMessageId", "other"))
                .put(obj("kind", CARD_KIND_OPEN_FILE, "attachmentId", "media_1", "name", "report.pdf"))
                .put(obj("kind", CARD_KIND_DELEGATE_DESKTOP));
        CardTray tray = buildCardTray("已备份，可以发给电脑。", "message", "v2", targets, actions);
        assertEquals(2, tray.visible().size());
        String fileId = tray.visible().get(0).cardId;
        JSONObject open = tray.consume(fileId);
        assertEquals("media_1", open.optString("fileRef"));
        assertEquals("message", open.optString("refMessageId"));
        assertEquals("v2", open.optString("refVersionId"));
        assertTrue(tray.consume(fileId) == null);
        String desktop = tray.visible().get(0).cardId;
        assertTrue(tray.consume(desktop) == null);
        assertFalse(tray.selectTarget(desktop, "codex", "two"));
        assertTrue(tray.selectTarget(desktop, "antigravity", "two"));
        JSONObject send = tray.consume(desktop);
        assertEquals("two", send.optString("targetSessionId"));
        assertTrue(send.optBoolean("strictVersionBinding"));
        assertTrue(tray.visible().isEmpty());
        assertTrue(buildCardTray("已备份，可以发给电脑。", "msg", "v2", targets, new JSONArray()).visible().isEmpty());
    }

    @Test public void stableMessageAndAttachmentReferencesNeverContainLocalFilePaths() {
        JSONObject reply = buildVersionLockedReplyPayload("按这版", "m2", "v2", "client-42",
                "回复摘要\n" + "长".repeat(250), Arrays.asList("a1", "a2"));
        assertEquals("client-42", reply.optString("idempotencyKey"));
        assertEquals("client-42", reply.optString("requestId"));
        assertEquals(160, reply.optString("refPreview").length());
        assertEquals("a2", reply.optJSONArray("attachments").optJSONObject(1).optString("attachmentId"));
        try {
            buildVersionLockedReplyPayload("x", "", "", "client-42", "", Collections.singletonList("content://private"));
            throw new AssertionError();
        } catch (IllegalArgumentException expected) { assertTrue(expected.getMessage().contains("附件")); }
    }

    @Test public void conflictingOuterEnvelopeCannotOverrideRoomOrReceipt() {
        Port port = new Port() {
            public TransportReply postJson(String route, JSONObject data, int timeout) {
                return TransportReply.success(200, obj("targetSessionId", "wrong", "data",
                        obj("requestId", "envelope", "status", "accepted", "targetSessionId", "original-1")));
            }
            public TransportReply getJson(String path, Map<String,String> params, int timeout) {
                return TransportReply.success(200, obj("roomId", "other", "data",
                        obj("catchup", obj("bullets", new JSONArray().put(obj("text", "wrong room"))))));
            }
        };
        assertFalse(delegateToDesktopSession(request("envelope", "test", false), port).ok);
        assertTrue(fetchReturnCatchup("room", "", port).bullets.isEmpty());
    }

    @Test public void sameTitleAndWorkspaceNeverPreselectOneClickTarget() {
        List<UnifiedSessionItem> sessions = Arrays.asList(
                session("one", "codex", "Alpha", true, 15, LiveState.WORKING),
                session("two", "codex", "Alpha", false, 17, LiveState.WAITING));
        String text = "发给电脑上的 Codex 处理 Alpha";
        assertTrue(analyzeUserUtterance(text, true, sessions).requiresTargetSelection);
        assertTrue(buildContextualCards(text, "", sessions).isEmpty());
    }

    private static UnifiedSessionItem luna(String id, String title, String project) {
        return new UnifiedSessionItem(id, SpaceKind.DIRECT_HOST, "codex", title, "", project,
                LiveState.WAITING, false, 0, 1700000000000L);
    }

    private static UnifiedSessionItem room(String id, String name) {
        return new UnifiedSessionItem(id, SpaceKind.PROJECT_ROOM, "", name, "", "",
                LiveState.WAITING, false, 0, 1700000000000L);
    }

    @Test public void lunaOriginalSameTitleOffersOnlyRelevantReadableChoicesAndNoAutoSelection() {
        List<UnifiedSessionItem> sessions = Arrays.asList(
                luna("sess-doc", "ChemSmith design", "D:/work/chemsmith"),
                luna("sess-other", "ChemSmith design", "D:/archive/chemsmith"),
                session("sess-phone", "antigravity", "Phone notes", true, 1800000000000L, LiveState.WAITING));
        for (String text : Arrays.asList("把这份文档交给电脑里的 ChemSmith design 原会话继续处理",
                "交给电脑里的 ChemSmith design 继续处理")) {
            IntentAnalysis a = analyzeUserUtterance(text, true, sessions);
            assertTrue(a.requiresTargetSelection && a.suggestedSessionId.isEmpty() && a.suggestedToolName.isEmpty());
            assertEquals(Arrays.asList("sess-doc", "sess-other"), a.candidateSessionIds);
            assertEquals(2, a.candidateSummaries.size());
            assertTrue(a.humanFallbackNote.contains("work/chemsmith"));
            assertTrue(a.humanFallbackNote.contains("archive/chemsmith"));
            assertFalse(a.humanFallbackNote.contains("Phone notes") || a.humanFallbackNote.contains("D:/"));
            for (SessionCandidate choice : a.candidateSummaries) {
                assertEquals("ChemSmith design", choice.title);
                assertEquals("Codex", choice.hostLabel);
                assertTrue(choice.timeLabel.startsWith("2023-"));
                assertTrue(choice.displayLabel.contains(choice.projectLabel));
            }
        }
        assertEquals("sess-other", analyzeUserUtterance("交给电脑里的 archive/chemsmith 继续处理", true, sessions).suggestedSessionId);
        assertEquals(TOOL_READ_LOCAL_DOCUMENT,
                analyzeUserUtterance("只在手机里读这份本地文档，不要联网", true, sessions).suggestedToolName);
    }

    @Test public void lunaRedactsHomeFoldersAndDoesNotGuessTwoSessionsFromSameProject() {
        String path = "C:\\Users\\PrivateName\\work\\Alpha";
        List<UnifiedSessionItem> sessions = Arrays.asList(luna("s-1", path, path), luna("s-2", path, path));
        IntentAnalysis a = analyzeUserUtterance("交给电脑原会话继续处理 Alpha", true, sessions);
        assertTrue(a.requiresTargetSelection);
        assertEquals(2, a.candidateSummaries.size());
        assertFalse(a.humanFallbackNote.contains("PrivateName") || a.humanFallbackNote.contains("C:"));
        assertEquals("work/Alpha", a.candidateSummaries.get(0).projectLabel);
        assertFalse(a.candidateSummaries.get(0).sessionId.equals(a.candidateSummaries.get(1).sessionId));
    }

    @Test public void lunaGroupPhrasesAskForRoomWithoutInvokingAnyTransport() {
        List<UnifiedSessionItem> desktopOnly = Collections.singletonList(luna("s-1", "Phone notes", "D:/phone"));
        Port unused = new Port();
        for (String phrase : Arrays.asList("回到群聊看看刚才未读消息", "看看大家都聊了什么", "我离开期间群里有新消息吗",
                "我不在的时候，大家讨论了些什么", "帮我看一下未读的消息", "群聊未读", "回到群聊看看")) {
            IntentAnalysis a = analyzeUserUtterance(phrase, true, desktopOnly);
            assertEquals(phrase, IntentRouteHint.LOCAL_WITH_TOOLS, a.routeHint);
            assertEquals(phrase, TOOL_FETCH_RETURN_CATCHUP, a.suggestedToolName);
            assertTrue(a.requiresRoomSelection && a.suggestedSessionId.isEmpty());
            assertTrue(a.humanFallbackNote.contains("选择"));
            assertEquals("room_required", fetchSuggestedCatchup(a, unused, null).source);
        }
    }

    @Test public void lunaOnlyCurrentOrNamedRoomCanBeReadAndOfflineNeverCallsTheLivePort() {
        List<UnifiedSessionItem> sessions = Arrays.asList(room("room", "设计群"), room("other", "销售群"));
        LocalViewState current = new LocalViewState("room", 0, "", "irrelevant", "stale", null);
        Port unused = new Port();
        unused.state().setTimeline("room", Arrays.asList(message("m1", "旧消息", ""), message("m2", "新进展", "")));
        unused.state().markRead("room", "m1");
        for (String phrase : Arrays.asList("只用手机缓存看未读消息", "断网了，看看大家都聊了什么",
                "仅本机，回到群聊看看刚才未读消息", "不要联网，看看群里未读消息")) {
            IntentAnalysis a = analyzeUserUtterance(phrase, true, sessions, AccessMode.FULL_ACCESS, current);
            assertTrue(phrase, a.useCachedMessagesOnly && !a.requiresDesktopOnline);
            assertEquals(phrase, "room", a.suggestedRoomId);
            assertEquals("", a.refMessageId);
            assertEquals("m2", fetchSuggestedCatchup(a, unused, null).bullets.get(0).targetMessageId);
            assertEquals("m1", unused.state().cursor("room"));
        }
        IntentAnalysis offline = analyzeUserUtterance("看看销售群未读消息", false, sessions, AccessMode.STANDARD, current);
        assertEquals("other", offline.suggestedRoomId);
        assertTrue(offline.useCachedMessagesOnly && !offline.explicitLocalOnly);
        assertTrue(offline.humanFallbackNote.contains("离线"));
        assertTrue(fetchSuggestedCatchup(offline, unused, null).bullets.isEmpty());
        assertTrue(analyzeUserUtterance("看看陌生群未读消息", true, sessions, AccessMode.STANDARD, current).requiresRoomSelection);
        assertTrue(analyzeUserUtterance("看看设计群未读消息", true,
                Arrays.asList(room("a", "设计群"), room("b", "设计群")), AccessMode.STANDARD, current).requiresRoomSelection);
    }

    @Test public void lunaGroupWriteDoesNotMasqueradeAsReadOrDesktopDelegation() {
        for (String text : Arrays.asList("帮我把未读消息转发到群里", "在群里回复大家说我刚回来",
                "给设计群发一条消息说我离开期间请等我", "把进展总结发给大家")) {
            IntentAnalysis a = analyzeUserUtterance(text, true, Collections.singletonList(room("room", "设计群")));
            assertEquals(text, "", a.suggestedToolName);
            assertTrue(a.suggestedSessionId.isEmpty() && a.suggestedRoomId.isEmpty());
            assertTrue(a.humanFallbackNote.contains("未发送"));
            assertEquals("not_catchup", fetchSuggestedCatchup(a, new Port(), null).source);
        }
    }

    @Test public void lunaBareArticleOnlyWorksAsDirectUrlNeverAsSearchEngineHit() {
        HttpPort fake = (url, h, ms) -> page(url, "<html><title>synthetic</title><body>手机资料摘要</body></html>");
        WebDigestResult search = webSearchAndDigest("synthetic chemistry", 3, fake);
        assertFalse(search.ok);
        assertTrue(search.degraded && search.items.isEmpty());
        assertTrue(search.failureReason.contains("搜索结果链接") && search.failureReason.contains("HTTPS"));
        assertFalse(search.failureReason.contains("手机资料摘要"));
        WebDigestResult direct = webSearchAndDigest("https://example.org/article", 1, fake);
        assertTrue(direct.ok);
        assertEquals("https://example.org/article", direct.items.get(0).url);
        assertTrue(direct.items.get(0).excerpt.contains("手机资料摘要"));
    }

    @Test public void lunaReceiptDisconnectKeepsHistoricalFactsAndLaterLookupCanRecover() {
        AtomicInteger writes = new AtomicInteger(), reads = new AtomicInteger();
        Journal journal = new Journal();
        Port p = new Port(journal) {
            public TransportReply postJson(String route, JSONObject data, int timeout) {
                writes.incrementAndGet();
                return TransportReply.success(200, obj("requestId", "retry-delegate", "deliveryId", "d-1",
                        "status", "accepted", "replyPreview", "原回复", "readConfirmed", false));
            }
            public TransportReply getJson(String route, Map<String,String> params, int timeout) {
                assertEquals("retry-delegate", params.get("requestId"));
                assertEquals("d-1", params.get("deliveryId"));
                if (reads.incrementAndGet() == 1) return TransportReply.failure(503, "offline");
                return TransportReply.success(200, obj("requestId", "retry-delegate", "deliveryId", "d-1",
                        "status", "done", "readConfirmed", true));
            }
        };
        DelegateRequest req = request("retry-delegate", "交付合成文档", false);
        DelegateResult initial = delegateToDesktopSession(req, p);
        assertTrue(initial.ok && initial.receiptFresh && initial.lastVerifiedAtMs > 0);
        DelegateResult stale = lookupDelegateReceipt(req, p);
        assertFalse(stale.ok || stale.receiptFresh || stale.readConfirmed);
        assertTrue(stale.receiptRefreshFailed && stale.toJson().optBoolean("receiptRefreshFailed"));
        assertEquals(initial.lastVerifiedAtMs, stale.lastVerifiedAtMs);
        assertEquals("accepted", stale.status);
        assertEquals("d-1", stale.deliveryId);
        assertEquals("原回复", stale.replyPreview);
        assertTrue(stale.failureReason.contains("上次已受理") && stale.failureReason.contains("本次查询未更新")
                && stale.failureReason.contains("只读") && stale.failureReason.contains("不要重发"));
        assertFalse(delegateToDesktopSession(req, p).receiptFresh);
        DelegateResult recovered = lookupDelegateReceipt(req, p);
        assertTrue(recovered.ok && recovered.receiptFresh && recovered.readConfirmed);
        assertFalse(recovered.receiptRefreshFailed);
        assertEquals("done", recovered.status);
        Port restarted = new Port(journal) {
            public TransportReply getJson(String route, Map<String,String> query, int timeout) throws IOException {
                throw new SocketTimeoutException();
            }
        };
        DelegateResult restored = lookupDelegateReceipt(req, restarted);
        assertFalse(restored.ok || restored.receiptFresh);
        assertTrue(restored.readConfirmed && restored.receiptRefreshFailed);
        assertEquals(recovered.lastVerifiedAtMs, restored.lastVerifiedAtMs);
        assertEquals("d-1", restored.deliveryId);
        assertEquals("done", restored.status);
        assertEquals(1, writes.get());
        assertEquals(2, reads.get());
    }

    @Test public void lunaWaitForReplyRejectsMismatchedNewReceiptWhileKeepingAcceptedEvidence() {
        Port port = new Port() {
            public TransportReply postJson(String route, JSONObject body, int timeout) {
                return TransportReply.success(200, obj("requestId", "good", "deliveryId", "d", "status", "accepted"));
            }
            public TransportReply getJson(String route, Map<String,String> query, int timeout) {
                return TransportReply.success(200, obj("requestId", "other", "deliveryId", "d", "status", "done",
                        "readConfirmed", true, "reply", "不能串号"));
            }
        };
        DelegateResult r = delegateToDesktopSession(request("good", "等待", true), port);
        assertTrue(r.receiptRefreshFailed && r.failureReason.contains("本次查询未更新"));
        assertFalse(r.ok || r.readConfirmed || r.receiptFresh);
        assertEquals("accepted", r.status);
        assertEquals("good", r.requestId);
        assertEquals("", r.replyPreview);
    }

    @Test public void lunaAttachmentFailuresNameSafeStageWithoutPublishingProviderPaths() {
        String privateUri = "content://synthetic/private";
        Port copyError = new Port() {
            public ConversationMaterials.Item copySelected(String raw, int remaining) throws Exception {
                throw new IOException("bad path D:/private/personal.txt, " + raw);
            }
        };
        DelegateResult unknown = delegateToDesktopSession(request("copy", "测试", false, privateUri), copyError);
        assertTrue(unknown.failureReason.contains("复制") && unknown.failureReason.contains("重新选择"));
        assertFalse(unknown.failureReason.contains("private") || unknown.failureReason.contains("D:/"));
        assertTrue(delegateToDesktopSession(request("empty", "测试", false, ""), copyError).failureReason.contains("选定"));
        byte[] oversized = new byte[ConversationMaterials.TEXT + 1];
        Port tooLarge = new Port() {
            public ConversationMaterials.Item copySelected(String uri, int remaining) throws Exception {
                return ConversationMaterials.Item.copy(tempFolder.getRoot(), "private.txt", "text/plain",
                        new ByteArrayInputStream(oversized), remaining);
            }
        };
        DelegateResult limit = delegateToDesktopSession(request("limit", "测试", false, privateUri), tooLarge);
        assertTrue(limit.failureReason.contains("超限") && limit.failureReason.contains("未投递"));
        assertFalse(limit.failureReason.contains("private"));
        Port invalidAcknowledgment = new Port() {
            public ConversationMaterials.Item copySelected(String uri, int left) throws Exception {
                return ConversationMaterials.Item.copy(tempFolder.getRoot(), "sample.txt", "text/plain",
                        new ByteArrayInputStream(new byte[]{65}), left);
            }
            public TransportReply postJson(String route, JSONObject data, int timeout) {
                assertEquals(ConversationMaterials.PATH, route);
                return TransportReply.failure(503, "D:/private/failed.txt");
            }
        };
        DelegateResult missingAck = delegateToDesktopSession(request("upload", "测试", false, privateUri), invalidAcknowledgment);
        assertTrue(missingAck.failureReason.contains("上传未核对") && missingAck.failureReason.contains("原编号"));
        assertFalse(missingAck.failureReason.contains("private"));
        assertEquals(0, tempFolder.getRoot().list().length);
    }

    @Test public void lunaRepeatedSearchUrlsAreSuccessAndActualEmptyResultsHaveDistinctMessages() {
        String single = "{\"items\":[{\"title\":\"Result\",\"url\":\"https://example.test/x\",\"snippet\":\"synthetic result\"}]}";
        HttpPort duplicate = (url, h, t) -> new HttpReply(200, url, "application/json", single);
        WebDigestResult merged = webSearchAndDigest("synthetic", 3, duplicate);
        assertTrue(merged.ok);
        assertFalse(merged.degraded);
        assertEquals(1, merged.items.size());
        assertEquals("synthetic result", merged.items.get(0).excerpt);
        assertEquals("", merged.failureReason);
        WebDigestResult partial = webSearchAndDigest("synthetic", 3, (url, h, t) ->
                new HttpReply(200, url, "application/json", url.contains("bing.com") ? "{\"items\":[]}" : single));
        assertTrue(partial.ok && partial.degraded && partial.failureReason.contains("已保留 1 条结果"));
        assertTrue(partial.failureReason.contains("Bing"));
        WebDigestResult none = webSearchAndDigest("synthetic", 3, (url, h, t) ->
                new HttpReply(200, url, "application/json", "{\"items\":[]}"));
        assertFalse(none.ok);
        assertTrue(none.degraded && none.failureReason.contains("没有找到可读结果"));
    }

    @Test public void lunaBareGroupNavigationIsLocalAndPickerShowsOnlyExistingRooms() {
        List<UnifiedSessionItem> spaces = Arrays.asList(luna("desk", "Phone notes", "D:/private"),
                room("design", "设计群"), room("review", "验收群"));
        IntentAnalysis navigation = analyzeUserUtterance("回到群聊", true, spaces);
        assertEquals(IntentRouteHint.LOCAL_ONLY, navigation.routeHint);
        assertTrue(navigation.requiresRoomSelection && navigation.suggestedToolName.isEmpty());
        assertFalse(navigation.requiresTargetSelection);
        assertEquals(2, navigation.candidateRooms.size());
        assertEquals("design", navigation.candidateRooms.get(0).roomId);
        assertTrue(navigation.humanFallbackNote.contains("设计群") && navigation.humanFallbackNote.contains("验收群"));
        assertFalse(navigation.humanFallbackNote.contains("Phone notes"));
        assertEquals("not_catchup", fetchSuggestedCatchup(navigation, new Port(), null).source);
        IntentAnalysis unread = analyzeUserUtterance("从未读进入群聊并复核同名候选", true, spaces);
        assertEquals(TOOL_FETCH_RETURN_CATCHUP, unread.suggestedToolName);
        assertTrue(unread.requiresRoomSelection && !unread.requiresTargetSelection);
        assertEquals(2, unread.candidateRooms.size());
        assertEquals("room_required", fetchSuggestedCatchup(unread, new Port(), null).source);
        IntentAnalysis back = analyzeUserUtterance("回到群聊", true, spaces, AccessMode.STANDARD,
                new LocalViewState("review", 0, "", "", "", null));
        assertEquals("review", back.suggestedRoomId);
        assertFalse(back.requiresRoomSelection);
        assertTrue(back.suggestedToolName.isEmpty());
    }
}
