package io.github.shellmind;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.BufferedInputStream;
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
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.Assert.*;

/**
 * 富媒体离线精排钩子 + 电脑推送成品（/api/exoskeleton/mobile/previews 与 preview.updated 实时流）合流接线单测：
 * 1. MarkdownRenderer.setRichVisualPreviewHook + RichContentViewerDialog.installGlobalHook 四类分发验证；
 * 2. ExoStreamHub 通过真实 E2EE WebSocket 环路解析 decision.sync 包裹的 preview.updated / preview.registered 与 preview.switched；
 * 3. ExoMobileFilesClient.parsePushedPreviewsJson 完整解析画廊 HTML / 多图图集 / PDF / 缺失字段回填与错误容错；
 * 4. PushedPreviewLauncher 真实工作区判定与最新版本优选；
 * 5. 四处入口源码接线（RemoteConversationPane / ProjectRoomDialog / DesktopReportActivity / DesktopFilesBrowserDialog）与零彩色 Emoji 守卫。
 */
public class RichPreviewAndPushWiringTest {

    private static final byte[] TEST_KEY_32 = new byte[]{
            11, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26,
            27, 28, 29, 30, 31, 32, 33, 34, 35, 36, 37, 38, 39, 40, 41, 42
    };
    private static final String TEST_KEY_B64 = Base64.getEncoder().encodeToString(TEST_KEY_32);
    private static final String TEST_KEY_ID = "a1b2c3d4";

    @After
    public void tearDown() {
        MarkdownRenderer.setRichVisualPreviewHook(null);
    }

    private static File resolveRepoRoot() {
        File[] candidates = {
                new File("."),
                new File(".."),
                new File("../..")
        };
        for (File c : candidates) {
            if (new File(c, "README.md").isFile()
                    && new File(c, "app/src/main/java/io/github/shellmind/MainActivity.java").isFile()) {
                return c;
            }
        }
        fail("Cannot locate ShellMind repository root");
        return new File(".");
    }

    private static String readRepoFile(String relPath) throws Exception {
        File f = new File(resolveRepoRoot(), relPath);
        assertTrue("Expected file to exist: " + f.getAbsolutePath(), f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    // ==================== 1. MarkdownRenderer.setRichVisualPreviewHook + RichContentViewerDialog ====================

    @Test
    public void markdownRichVisualPreviewHookDispatchesAllFourKindsAndGlobalInstallerHandlesGracefully() {
        Context stubCtx = new android.content.ContextWrapper(null);

        // 未注册 hook 时安全返回 false
        MarkdownRenderer.setRichVisualPreviewHook(null);
        assertFalse(MarkdownRenderer.dispatchVisualPreview(
                stubCtx, MarkdownRenderer.VisualPreviewKind.LATEX_DISPLAY, "E=mc^2", ThemeManager.lightPalette()));

        // 注册自定义记录 hook，验证 4 类预览类型均精准透传
        List<String> dispatched = new ArrayList<>();
        MarkdownRenderer.setRichVisualPreviewHook((ctx, kind, source, theme) -> {
            dispatched.add(kind.name() + "|" + source + "|" + (theme != null && theme.isDark));
            return true;
        });
        assertTrue(MarkdownRenderer.dispatchVisualPreview(
                stubCtx, MarkdownRenderer.VisualPreviewKind.LATEX_DISPLAY, "\\frac{1}{2}", ThemeManager.lightPalette()));
        assertTrue(MarkdownRenderer.dispatchVisualPreview(
                stubCtx, MarkdownRenderer.VisualPreviewKind.MERMAID, "graph TD; A-->B", ThemeManager.darkPalette()));
        assertTrue(MarkdownRenderer.dispatchVisualPreview(
                stubCtx, MarkdownRenderer.VisualPreviewKind.SVG, "<svg></svg>", ThemeManager.lightPalette()));
        assertTrue(MarkdownRenderer.dispatchVisualPreview(
                stubCtx, MarkdownRenderer.VisualPreviewKind.HTML, "<h1>ok</h1>", ThemeManager.darkPalette()));
        assertEquals(Arrays.asList(
                "LATEX_DISPLAY|\\frac{1}{2}|false",
                "MERMAID|graph TD; A-->B|true",
                "SVG|<svg></svg>|false",
                "HTML|<h1>ok</h1>|true"
        ), dispatched);

        // 调用生产全局挂接器：纯 JVM 环境下（Looper.getMainLooper() == null）全部 4 类均接管返回 true 且无异常
        RichContentViewerDialog.installGlobalHook();
        assertNotNull(MarkdownRenderer.getRichVisualPreviewHook());
        for (MarkdownRenderer.VisualPreviewKind kind : MarkdownRenderer.VisualPreviewKind.values()) {
            assertTrue("Global hook must accept " + kind,
                    MarkdownRenderer.dispatchVisualPreview(stubCtx, kind, "sample", ThemeManager.lightPalette()));
        }
        assertFalse(MarkdownRenderer.dispatchVisualPreview(stubCtx, null, "sample", ThemeManager.lightPalette()));
        assertFalse(MarkdownRenderer.dispatchVisualPreview(stubCtx, MarkdownRenderer.VisualPreviewKind.HTML, null, ThemeManager.lightPalette()));
    }

    // ==================== 2. ExoMobileFilesClient.parsePushedPreviewsJson ====================

    @Test
    public void parsePushedPreviewsJsonHandlesHtmlGalleryMultiImagesPdfAndFallbacks() throws Exception {
        JSONObject payload = new JSONObject()
                .put("ok", true)
                .put("previews", new JSONArray()
                        .put(new JSONObject()
                                .put("versionId", "pv-nmr-v3")
                                .put("label", "NMR 氢谱交互画廊 v3")
                                .put("kind", "html")
                                .put("workspaceDir", "D:\\work\\nmr-engine")
                                .put("registeredAt", "2026-12-29T15:00:00Z")
                                .put("isCurrent", true)
                                .put("isApproved", true)
                                .put("primaryFileId", "pv-file-html-3")
                                .put("primaryName", "nmr_gallery.html")
                                .put("primaryMime", "text/html")
                                .put("primarySize", 2457600L)
                                .put("isHtml", true)
                                .put("files", new JSONArray()
                                        .put(new JSONObject()
                                                .put("fileId", "pv-file-html-3")
                                                .put("name", "nmr_gallery.html")
                                                .put("label", "主画廊")
                                                .put("mime", "text/html")
                                                .put("size", 2457600L)
                                                .put("isHtml", true))))
                        .put(new JSONObject()
                                .put("versionId", "pv-fig-set-2")
                                .put("label", "谱图对比图集")
                                .put("kind", "images")
                                .put("workspaceDir", "D:/work/nmr-engine")
                                .put("workspaceName", "nmr-engine")
                                .put("isCurrent", false)
                                // 故意省略顶层 primaryFileId/primaryName，验证自动从 files[0] 回填
                                .put("files", new JSONArray()
                                        .put(new JSONObject()
                                                .put("fileId", "pv-img-1")
                                                .put("name", "fig1.png")
                                                .put("label", "1H-NMR")
                                                .put("mime", "image/png")
                                                .put("size", 180000L)
                                                .put("isImage", true))
                                        .put(new JSONObject()
                                                .put("fileId", "pv-img-2")
                                                .put("name", "fig2.png")
                                                .put("label", "13C-NMR")
                                                .put("mime", "image/png")
                                                .put("size", 210000L)
                                                .put("isImage", true))))
                        .put(new JSONObject()
                                .put("versionId", "pv-report-pdf")
                                .put("label", "核磁解析报告")
                                .put("kind", "pdf")
                                .put("workspaceDir", "D:/work/chem-paper")
                                .put("primaryFileId", "pv-pdf-1")
                                .put("primaryName", "report.pdf")
                                .put("primaryMime", "application/pdf")
                                .put("isPdf", true)));

        ExoMobileFilesClient.PushedPreviewsResult res =
                ExoMobileFilesClient.parsePushedPreviewsJson(payload, "lan", true, "");
        assertTrue(res.ok);
        assertTrue(res.encrypted);
        assertEquals("lan", res.channelUsed);
        assertEquals(3, res.items.size());

        ExoMobileFilesClient.PushedPreviewItem htmlItem = res.items.get(0);
        assertEquals("pv-nmr-v3", htmlItem.versionId);
        assertEquals("nmr-engine", htmlItem.workspaceName);
        assertTrue(htmlItem.isCurrent);
        assertTrue(htmlItem.isApproved);
        assertTrue(htmlItem.isHtml);
        assertEquals("交互画廊", htmlItem.kindBadgeLabel());
        assertEquals("pv-file-html-3", htmlItem.primaryFileId);

        ExoMobileFilesClient.PushedPreviewItem galleryItem = res.items.get(1);
        assertTrue(galleryItem.isImage);
        assertEquals(2, galleryItem.files.size());
        assertEquals("pv-img-1", galleryItem.primaryFileId);
        assertEquals("fig1.png", galleryItem.primaryName);
        assertEquals("图集 · 2 张", galleryItem.kindBadgeLabel());

        ExoMobileFilesClient.PushedPreviewItem pdfItem = res.items.get(2);
        assertTrue(pdfItem.isPdf);
        assertEquals("chem-paper", pdfItem.workspaceName);
        assertEquals("PDF", pdfItem.kindBadgeLabel());

        // 优选最新条目（isCurrent == true）
        assertEquals("pv-nmr-v3", PushedPreviewLauncher.pickLatestItem(res.items).versionId);

        // 真实工作区判定
        assertTrue(PushedPreviewLauncher.isRealWorkspaceDir("D:\\work\\nmr-engine"));
        assertFalse(PushedPreviewLauncher.isRealWorkspaceDir("@all"));
        assertFalse(PushedPreviewLauncher.isRealWorkspaceDir("group-topic-123"));
        assertFalse(PushedPreviewLauncher.isRealWorkspaceDir("thought-abc"));
        assertFalse(PushedPreviewLauncher.isRealWorkspaceDir(""));

        // 错误容错
        ExoMobileFilesClient.PushedPreviewsResult errRes = ExoMobileFilesClient.parsePushedPreviewsJson(
                new JSONObject().put("ok", false).put("error", "preview_disabled"), "lan", true, "fallback");
        assertFalse(errRes.ok);
        assertEquals("preview_disabled", errRes.error);
        assertTrue(errRes.items.isEmpty());
    }

    // ==================== 3. ExoStreamHub 解析 decision.sync 包裹的 preview.updated / switched ====================

    @Test
    public void exoStreamHubDispatchesPreviewUpdatedAndSwitchedFramesOverE2eeStream() throws Exception {
        final CountDownLatch connectedLatch = new CountDownLatch(1);
        final CountDownLatch previewLatch = new CountDownLatch(3);
        final List<String> receivedEvents = new CopyOnWriteArrayList<>();

        try (ServerSocket server = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            final int port = server.getLocalPort();
            final AtomicBoolean serverStop = new AtomicBoolean(false);
            Thread srvThread = new Thread(() -> {
                long s2cSeq = 0L;
                while (!serverStop.get() && !server.isClosed()) {
                    try (Socket sock = server.accept()) {
                        BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
                        OutputStream out = sock.getOutputStream();
                        String hdr = readHttpHeaderBlock(in);
                        writeWs101Response(out, extractHeader(hdr, "Sec-WebSocket-Key"));

                        ExoE2eeStreamClient.WsFrame hf = ExoE2eeStreamClient.readSingleWsFrame(in, 65536);
                        JSONObject hello = new JSONObject(new String(hf.payload, StandardCharsets.UTF_8));
                        String cNonce = hello.getString("clientNonceB64");
                        String devId = hello.getString("deviceId");
                        String sNonce = Base64.getEncoder().encodeToString(new byte[]{
                                9, 8, 7, 6, 5, 4, 3, 2, 1, 2, 3, 4, 5, 6, 7, 8
                        });
                        ExoE2eeStreamClient.SessionKeys keys = ExoE2eeStreamClient.deriveSessionKeys(TEST_KEY_32, cNonce, sNonce);
                        String sTag = ExoE2eeStreamClient.computeServerHelloAuthTagB64(keys.s2cKey, cNonce, sNonce, devId);
                        ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_TEXT,
                                new JSONObject().put("type", "hello_ok").put("v", 1)
                                        .put("serverNonceB64", sNonce).put("sessionId", "sess-pv-1")
                                        .put("latestSeq", s2cSeq).put("authTagB64", sTag)
                                        .toString().getBytes(StandardCharsets.UTF_8), false);

                        // 1) decision.sync 包裹的 preview.updated
                        sendS2c(out, keys.s2cKey, ++s2cSeq, devId, new JSONObject()
                                .put("type", "decision.sync")
                                .put("eventName", "preview.updated")
                                .put("workspaceDir", "D:/work/nmr-engine")
                                .put("versionId", "pv-101")
                                .put("label", "氢谱交互画廊")
                                .put("kind", "html"));
                        // 2) decision.sync + data 嵌套包裹的 preview.registered
                        sendS2c(out, keys.s2cKey, ++s2cSeq, devId, new JSONObject()
                                .put("type", "decision.sync")
                                .put("action", "preview.registered")
                                .put("data", new JSONObject()
                                        .put("workspaceDir", "D:/work/nmr-engine")
                                        .put("versionId", "pv-102")
                                        .put("title", "二维核磁谱图集")
                                        .put("kind", "images")));
                        // 3) 顶层直接下发的 preview.switched
                        sendS2c(out, keys.s2cKey, ++s2cSeq, devId, new JSONObject()
                                .put("type", "preview.switched")
                                .put("workspaceDir", "D:/work/chem-paper")
                                .put("versionId", "pv-201")
                                .put("label", "实验报告 PDF")
                                .put("kind", "pdf"));

                        Thread.sleep(800);
                    } catch (Throwable ignored) {
                        if (serverStop.get()) break;
                    }
                }
            }, "test-preview-stream-srv");
            srvThread.setDaemon(true);
            srvThread.start();

            ExoStreamHub.Engine engine = new ExoStreamHub.Engine(null, null, new ExoStreamHub.UiObserver() {
                @Override
                public void onTransportModeChanged(ExoStreamHub.TransportMode mode, String channelUsed, boolean fullDuplex) {
                    if (fullDuplex) connectedLatch.countDown();
                }
            });
            engine.addPreviewUpdateListener((ws, verId, label, kind) -> {
                receivedEvents.add(ws + "|" + verId + "|" + label + "|" + kind);
                previewLatch.countDown();
            });

            ExoStreamHub.StreamEndpointSelection sel = new ExoStreamHub.StreamEndpointSelection(
                    "http://127.0.0.1:" + port, ExoHostProfileStore.CHANNEL_LAN, "lan",
                    "host-pv-1", "我的电脑", TEST_KEY_ID, TEST_KEY_B64, "tok-pv", "dev-pv-1");
            engine.syncToSelection(sel);
            try {
                assertTrue("WS stream must connect", connectedLatch.await(5, TimeUnit.SECONDS));
                assertTrue("All 3 preview update frames must be dispatched", previewLatch.await(5, TimeUnit.SECONDS));
                assertTrue(receivedEvents.contains("D:/work/nmr-engine|pv-101|氢谱交互画廊|html"));
                assertTrue(receivedEvents.contains("D:/work/nmr-engine|pv-102|二维核磁谱图集|images"));
                assertTrue(receivedEvents.contains("D:/work/chem-paper|pv-201|实验报告 PDF|pdf"));
            } finally {
                serverStop.set(true);
                engine.stopAndFallback(false);
            }
        }
    }

    // ==================== 4. 四处入口接线、全局钩子安装与零彩色 Emoji 守卫 ====================

    @Test
    public void fourEntryPointsAndGlobalHooksAreWiredWithZeroColorEmoji() throws Exception {
        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        String replySrc = readRepoFile("app/src/main/java/io/github/shellmind/TurnReplyActivity.java");
        String reportSrc = readRepoFile("app/src/main/java/io/github/shellmind/DesktopReportActivity.java");
        String paneSrc = readRepoFile("app/src/main/java/io/github/shellmind/RemoteConversationPane.java");
        String roomSrc = readRepoFile("app/src/main/java/io/github/shellmind/ProjectRoomDialog.java");
        String filesSrc = readRepoFile("app/src/main/java/io/github/shellmind/DesktopFilesBrowserDialog.java");
        String launcherSrc = readRepoFile("app/src/main/java/io/github/shellmind/PushedPreviewLauncher.java");
        String viewerSrc = readRepoFile("app/src/main/java/io/github/shellmind/RichContentViewerDialog.java");

        // 1. 三大 Activity 均安装全局离线精排钩子
        assertTrue(mainSrc.contains("RichContentViewerDialog.installGlobalHook()"));
        assertTrue(replySrc.contains("RichContentViewerDialog.installGlobalHook()"));
        assertTrue(reportSrc.contains("RichContentViewerDialog.installGlobalHook()"));
        assertTrue(viewerSrc.contains("MarkdownRenderer.setRichVisualPreviewHook("));

        // 2. 四处入口全部接通电脑推送成品
        assertTrue(paneSrc.contains("ExoStreamHub.addPreviewUpdateListener("));
        assertTrue(paneSrc.contains("ExoStreamHub.removePreviewUpdateListener("));
        assertTrue(paneSrc.contains("ExoMobileFilesClient.fetchPushedPreviews("));
        assertTrue(paneSrc.contains("PushedPreviewLauncher.bindInlinePreviewStrip("));

        assertTrue(roomSrc.contains("ExoStreamHub.addPreviewUpdateListener("));
        assertTrue(roomSrc.contains("ExoStreamHub.removePreviewUpdateListener("));
        assertTrue(roomSrc.contains("ExoMobileFilesClient.fetchPushedPreviews("));
        assertTrue(roomSrc.contains("PushedPreviewLauncher.bindInlinePreviewStrip("));

        assertTrue(reportSrc.contains("ExoMobileFilesClient.fetchPushedPreviews("));
        assertTrue(reportSrc.contains("查看推送成品"));
        assertTrue(reportSrc.contains("PushedPreviewLauncher.openPushedPreview("));

        assertTrue(filesSrc.contains("\"电脑推送\""));
        assertTrue(filesSrc.contains("ExoMobileFilesClient.fetchPushedPreviews("));
        assertTrue(filesSrc.contains("PushedPreviewLauncher.openPushedPreview("));

        // 3. 零裸 AlertDialog.Builder 与零彩色 Emoji 守卫
        assertFalse(launcherSrc.contains("new AlertDialog.Builder("));
        assertFalse(MonoIcons.containsColorEmoji(launcherSrc));
        assertFalse(MonoIcons.containsColorEmoji(filesSrc));
        assertFalse(MonoIcons.containsColorEmoji(reportSrc));

        // 4. HTML 画廊采用内存虚拟流托管（彻底解除 WebView loadDataWithBaseURL 2 MB 硬上限）并严格锁死域名与路径
        assertFalse("Must not use loadDataWithBaseURL which silently blanks >2MB HTML galleries",
                viewerSrc.contains("loadDataWithBaseURL("));
        assertTrue(viewerSrc.contains("HTML_PREVIEW_VIRTUAL_URL"));
        assertTrue(RichContentViewerDialog.isHtmlPreviewEntryUrl("https://shellmind.local/__preview__/index.html"));
        assertTrue(RichContentViewerDialog.isHtmlPreviewEntryUrl("https://shellmind.local/__preview__/index.html#sec2"));
        assertFalse(RichContentViewerDialog.isHtmlPreviewEntryUrl("http://shellmind.local/__preview__/index.html"));
        assertFalse(RichContentViewerDialog.isHtmlPreviewEntryUrl("https://evil.example/__preview__/index.html"));
        assertFalse(RichContentViewerDialog.isHtmlPreviewEntryUrl("https://shellmind.local/other.html"));
        assertTrue(RichContentViewerDialog.isImagePreviewEntryUrl("https://shellmind.local/__preview__/image"));
        assertFalse(RichContentViewerDialog.isImagePreviewEntryUrl("https://evil.example/__preview__/image"));
        assertTrue(RichContentViewerDialog.isDataImageUrl("data:image/png;base64,iVBORw0KGgo="));
        assertFalse(RichContentViewerDialog.isDataImageUrl("https://evil.example/a.png"));

        // 5. 大体积 4MB HTML 画廊零主线程阻塞守卫（直接字节流透传 + 折叠超大内联图片防 ANR / Binder 超限）
        StringBuilder hugeHtml = new StringBuilder(4_200_000);
        hugeHtml.append("<!DOCTYPE html><html><body><img src=\"data:image/png;base64,");
        for (int i = 0; i < 400_000; i++) hugeHtml.append("AAAA");
        hugeHtml.append("\"><p>tail</p></body></html>");
        byte[] rawBytes = hugeHtml.toString().getBytes(StandardCharsets.UTF_8);
        byte[] prepared = RichContentViewerDialog.prepareHtmlBytes(rawBytes, null);
        assertSame("Complete HTML document bytes must pass through zero-copy without full string decode",
                rawBytes, prepared);
        String excerpt = RichContentViewerDialog.buildBoundedSourceExcerpt("", rawBytes, 32 * 1024);
        assertTrue(excerpt.contains("[已省略内联图片数据]"));
        assertTrue("Excerpt must stay bounded well below Binder 1MB limit", excerpt.length() <= 40 * 1024);
    }

    // ==================== E2EE WS 测试辅助 ====================

    private static void sendS2c(OutputStream out, byte[] s2cKey, long seq, String deviceId, JSONObject plain) throws Exception {
        JSONObject env = ExoE2eeStreamClient.encryptStreamRawBytes(
                s2cKey, ExoE2eeStreamClient.DIR_S2C, seq, deviceId,
                plain.toString().getBytes(StandardCharsets.UTF_8), null);
        ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_TEXT,
                env.toString().getBytes(StandardCharsets.UTF_8), false);
    }

    private static String readHttpHeaderBlock(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        int b;
        int matched = 0;
        while ((b = in.read()) != -1) {
            bos.write(b);
            if ((matched == 0 || matched == 2) && b == '\r') matched++;
            else if ((matched == 1 || matched == 3) && b == '\n') matched++;
            else matched = (b == '\r') ? 1 : 0;
            if (matched == 4) break;
        }
        return bos.toString(StandardCharsets.UTF_8.name());
    }

    private static String extractHeader(String block, String name) {
        for (String line : block.split("\r\n")) {
            int idx = line.indexOf(':');
            if (idx > 0 && line.substring(0, idx).trim().equalsIgnoreCase(name)) {
                return line.substring(idx + 1).trim();
            }
        }
        return "";
    }

    private static void writeWs101Response(OutputStream out, String clientKey) throws Exception {
        MessageDigest sha1 = MessageDigest.getInstance("SHA-1");
        String accept = Base64.getEncoder().encodeToString(
                sha1.digest((clientKey + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11").getBytes(StandardCharsets.UTF_8)));
        String resp = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.UTF_8));
        out.flush();
    }
}
