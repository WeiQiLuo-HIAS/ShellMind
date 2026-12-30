package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * ShellMind v4.3.2 紧急冲刺专项单元测试：
 * - P0：云端更新弱网自动重试 2 次 + 断点续传、公网优先平滑回退同密钥 LAN E2EE（绝不发明文）、
 *       自动发现新版静默检查节流与轨道 A 自动静默安装决策、更新入口主次反转守卫；
 * - P1：Antigravity / Codex / DSH 无 workspaceDir（空字符串）独立会话完整单会话遥控链路；
 * - P2：公网 E2EE 拉取近期电脑文件 + 加密下载文件 + 全类型文档 MIME 映射。
 */
public class CloudUpdateAndRemoteSession432Test {

    private static final String TEST_KEY_ID = "a1b2c3d4";
    private static final byte[] TEST_KEY_32 = new byte[32];
    static {
        for (int i = 0; i < 32; i++) TEST_KEY_32[i] = (byte) (0x21 + i);
    }
    private static final String TEST_KEY_B64 = ExoE2eeCrypto.encodeBase64(TEST_KEY_32);

    private interface MiniHttpHandler {
        MiniHttpResponse handle(String method, String path, String body) throws Exception;
    }

    private static final class MiniHttpResponse {
        final int status;
        final String body;
        MiniHttpResponse(int status, String body) {
            this.status = status;
            this.body = body != null ? body : "";
        }
    }

    private static final class MiniHttpServer implements AutoCloseable {
        final ServerSocket server;
        final AtomicBoolean running = new AtomicBoolean(true);
        final Thread worker;

        MiniHttpServer(MiniHttpHandler handler) throws IOException {
            this.server = new ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"));
            this.worker = new Thread(() -> {
                while (running.get()) {
                    try (Socket s = server.accept()) {
                        s.setSoTimeout(5000);
                        BufferedInputStream in = new BufferedInputStream(s.getInputStream());
                        String reqLine = readAsciiLine(in);
                        if (reqLine == null || reqLine.isEmpty()) continue;
                        String[] parts = reqLine.split(" ");
                        String method = parts.length > 0 ? parts[0] : "GET";
                        String path = parts.length > 1 ? parts[1] : "/";
                        int contentLen = 0;
                        String line;
                        while ((line = readAsciiLine(in)) != null && !line.isEmpty()) {
                            int idx = line.indexOf(':');
                            if (idx > 0 && "content-length".equals(line.substring(0, idx).trim().toLowerCase(Locale.ROOT))) {
                                contentLen = Integer.parseInt(line.substring(idx + 1).trim());
                            }
                        }
                        byte[] bodyBytes = new byte[contentLen];
                        int read = 0;
                        while (read < contentLen) {
                            int n = in.read(bodyBytes, read, contentLen - read);
                            if (n <= 0) break;
                            read += n;
                        }
                        MiniHttpResponse resp;
                        try {
                            resp = handler.handle(method, path, new String(bodyBytes, 0, read, StandardCharsets.UTF_8));
                        } catch (Throwable t) {
                            resp = new MiniHttpResponse(500, "{\"error\":\"" + String.valueOf(t.getMessage()).replace("\"", "'") + "\"}");
                        }
                        byte[] respBytes = resp.body.getBytes(StandardCharsets.UTF_8);
                        String head = "HTTP/1.1 " + resp.status + " OK\r\n"
                                + "Content-Type: application/json; charset=utf-8\r\n"
                                + "Content-Length: " + respBytes.length + "\r\n"
                                + "Connection: close\r\n\r\n";
                        OutputStream out = s.getOutputStream();
                        out.write(head.getBytes(StandardCharsets.US_ASCII));
                        out.write(respBytes);
                        out.flush();
                    } catch (Throwable ignored) {
                        if (!running.get()) break;
                    }
                }
            }, "sm-test-mini-http");
            this.worker.setDaemon(true);
            this.worker.start();
        }

        int port() {
            return server.getLocalPort();
        }

        @Override
        public void close() {
            running.set(false);
            try { server.close(); } catch (Throwable ignored) {}
        }

        private static String readAsciiLine(InputStream in) throws IOException {
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            int b;
            while ((b = in.read()) != -1) {
                if (b == '\n') break;
                if (b != '\r') bos.write(b);
            }
            if (b == -1 && bos.size() == 0) return null;
            return new String(bos.toByteArray(), StandardCharsets.ISO_8859_1);
        }
    }

    private static File resolveRepoRoot() {
        File[] candidates = {
                new File("."),
                new File(".."),
                new File("../..")
        };
        for (File c : candidates) {
            if (new File(c, "app/src/main/java/io/github/shellmind/MainActivity.java").isFile()) {
                return c;
            }
        }
        fail("Cannot locate ShellMind repository root");
        return new File(".");
    }

    private static String readRepoFile(String relPath) throws Exception {
        File f = new File(resolveRepoRoot(), relPath);
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    // ==================== P0: 弱网分块自动重试 2 次 + 断点续传 ====================

    @Test
    public void pairedUpdateChunkDownloadRetriesTwiceOnTransientErrorAndSucceeds() throws Exception {
        File root = Files.createTempDirectory("sm-retry-ok").toFile();
        try {
            byte[] bytes = new byte[PairedUpdate.BLOCK + 4096];
            for (int i = 0; i < bytes.length; i++) bytes[i] = (byte) ((i * 17) ^ 0x5A);
            File src = new File(root, "src.bin");
            Files.write(src.toPath(), bytes);
            String digest = AppSelfUpdater.computeFileSha256Hex(src);

            JSONObject meta = new JSONObject()
                    .put("ok", true)
                    .put("packageName", BuildConfig.APPLICATION_ID)
                    .put("versionName", "9.9.1")
                    .put("versionCode", 991)
                    .put("sha256", digest)
                    .put("size", bytes.length);
            PairedUpdate.Manifest manifest = new PairedUpdate.Manifest(meta);

            AtomicInteger secondChunkAttempts = new AtomicInteger();
            PairedUpdate.Transport transport = body -> {
                int off = body.getInt("offset");
                int len = body.getInt("length");
                if (off == PairedUpdate.BLOCK) {
                    int attempt = secondChunkAttempts.incrementAndGet();
                    if (attempt <= 2) {
                        throw new IOException("5g_weak_network_timeout_" + attempt);
                    }
                }
                return new JSONObject()
                        .put("ok", true)
                        .put("sha256", digest)
                        .put("offset", off)
                        .put("dataB64", Base64.getEncoder().encodeToString(Arrays.copyOfRange(bytes, off, off + len)));
            };

            File apk = PairedUpdate.downloadWithRetry(root, manifest, transport, done -> {}, 2, 0L);
            assertEquals(3, secondChunkAttempts.get());
            assertArrayEquals(bytes, Files.readAllBytes(apk.toPath()));
            assertTrue(apk.delete());
            assertTrue(src.delete());
        } finally {
            File[] files = root.listFiles();
            if (files != null) {
                for (File f : files) f.delete();
            }
            root.delete();
        }
    }

    @Test
    public void pairedUpdateDoesNotBlindlyRetryTerminalErrors() {
        assertFalse(PairedUpdate.isRetryableChunkError(new IllegalStateException("电脑版已换包，请查看最新汇报。")));
        assertFalse(PairedUpdate.isRetryableChunkError(new IllegalStateException("已暂停。")));
        assertFalse(PairedUpdate.isRetryableChunkError(new IllegalStateException("原电脑或配对已变化，已停止更新。")));
        assertFalse(PairedUpdate.isRetryableChunkError(new IllegalStateException("手机存储空间不足，清理后可继续下载。")));
        assertTrue(PairedUpdate.isRetryableChunkError(new IOException("Read timed out")));
        assertTrue(PairedUpdate.isRetryableChunkError(new IllegalStateException("未收到电脑更新回包。请核对连接后重试，已下载的部分可续传。")));
    }

    // ==================== P0: 公网波动自动回退同密钥 LAN E2EE（绝不发明文） ====================

    @Test
    public void pairedE2eeFallsBackFromUnreachableRemoteToEncryptedLanWithoutPlaintext() throws Exception {
        AtomicInteger plainHits = new AtomicInteger();
        AtomicInteger e2eeHits = new AtomicInteger();
        ExoRemoteClient.testCellularOnlyOverride = false;
        try (MiniHttpServer lanServer = new MiniHttpServer((method, path, body) -> {
            if (!ExoE2eeCrypto.E2EE_ENDPOINT_PATH.equals(path)) {
                plainHits.incrementAndGet();
                return new MiniHttpResponse(426, "{\"error\":\"plaintext_forbidden\"}");
            }
            e2eeHits.incrementAndGet();
            JSONObject reqEnv = new JSONObject(body);
            JSONObject inner = ExoE2eeCrypto.decryptRequestEnvelopeForVerify(
                    TEST_KEY_32, TEST_KEY_ID, reqEnv, System.currentTimeMillis(), 300_000L);
            assertEquals("POST", inner.getString("method"));
            assertEquals(PairedUpdate.PATH, inner.getString("path"));
            JSONObject replyData = new JSONObject()
                    .put("ok", true)
                    .put("packageName", BuildConfig.APPLICATION_ID)
                    .put("versionCode", 99)
                    .put("versionName", "9.9.0")
                    .put("size", 1024)
                    .put("sha256", "a".repeat(64));
            JSONObject respEnv = ExoE2eeCrypto.encryptResponseEnvelopeDeterministic(
                    TEST_KEY_32, TEST_KEY_ID, 200, replyData,
                    ExoE2eeCrypto.generateRandomIv12(), System.currentTimeMillis(), reqEnv.getString("nonce"));
            return new MiniHttpResponse(200, respEnv.toString());
        })) {
            String lanOrigin = "http://shellmind-fixture.internal:" + lanServer.port();
            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "pc-e2ee-test", "LabPC", "",
                    Collections.singletonList(lanOrigin),
                    Collections.singletonList("http://shellmind-fixture.internal:1"),
                    "tok-secret", TEST_KEY_B64, TEST_KEY_ID, "auto");

            assertTrue(PairedUpdate.hasEncryptedUpdateChannel(host));
            ExoRemoteClient.EngineJsonResponse resp = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                    null, host, "POST", PairedUpdate.PATH, new JSONObject().put("action", "check"), 8000, true);

            assertTrue("Expected LAN E2EE fallback to succeed: " + resp.error, resp.ok);
            assertTrue("Must remain end-to-end encrypted", resp.encrypted);
            assertEquals(ExoHostProfileStore.CHANNEL_LAN, resp.channelUsed);
            assertEquals(0, plainHits.get());
            assertEquals(1, e2eeHits.get());
            assertEquals(99, resp.data.getInt("versionCode"));

            ExoHostProfileStore.HostProfile noE2eeHost = new ExoHostProfileStore.HostProfile(
                    "pc-no-e2ee", "LabPC", "",
                    Collections.singletonList(lanOrigin),
                    Collections.emptyList(),
                    "tok-secret", "", "", "auto");
            assertFalse(PairedUpdate.hasEncryptedUpdateChannel(noE2eeHost));
            ExoRemoteClient.EngineJsonResponse blocked = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                    null, noE2eeHost, "POST", PairedUpdate.PATH, new JSONObject().put("action", "check"), 5000, true);
            assertFalse(blocked.ok);
            assertEquals("e2ee_required", blocked.error);
        } finally {
            ExoRemoteClient.testCellularOnlyOverride = null;
        }
    }

    @Test
    public void autoSilentInstallDecisionAndUiUpdatePriorityMatchSpec() throws Exception {
        PairedSilentInstaller.RouteDecision trackA =
                PairedSilentInstaller.decideTrack(true, true, 35, true, false);
        assertTrue(PairedUpdate.shouldAutoTriggerSilentInstall(trackA));

        PairedSilentInstaller.RouteDecision trackB =
                PairedSilentInstaller.decideTrack(false, false, 35, true, false);
        assertFalse(PairedUpdate.shouldAutoTriggerSilentInstall(trackB));

        PairedUpdate.Manifest newer = new PairedUpdate.Manifest(new JSONObject()
                .put("ok", true)
                .put("packageName", BuildConfig.APPLICATION_ID)
                .put("versionName", "4.9.0")
                .put("versionCode", 99)
                .put("size", 10485760)
                .put("sha256", "b".repeat(64)));
        assertFalse("Normal users must not see paired dev update banner by default",
                MobileRedesignViews.shouldShowPairedUpdateBanner(false, newer));
        assertTrue("Developer mode must unlock paired dev update banner when newer build exists",
                MobileRedesignViews.shouldShowPairedUpdateBanner(true, newer));
        assertEquals("电脑有新测试版 v4.9.0 · 点此直接升级",
                MobileRedesignViews.buildPairedUpdateBannerTitle(newer));

        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        String viewsSrc = readRepoFile("app/src/main/java/io/github/shellmind/MobileRedesignViews.java");
        assertTrue(mainSrc.contains("ProductTruthRegistry.BTN_CHECK_RELEASE_UPDATE"));
        assertTrue(mainSrc.contains("开发者专属 · 从电脑安装测试版"));
        assertTrue(viewsSrc.contains("从电脑安装测试版"));
        assertTrue(viewsSrc.contains("renderPairedUpdateBanner"));
        assertTrue(viewsSrc.contains("shouldShowPairedUpdateBanner("));
    }

    // ==================== P1: 无 workspaceDir 会话完整单会话遥控 ====================

    @Test
    public void standaloneSessionsWithoutWorkspaceAreSelectableAndSendableAcrossAllHosts() throws Exception {
        for (String host : new String[]{"antigravity", "codex", "dsh"}) {
            JSONObject payload = new JSONObject()
                    .put("hostId", host)
                    .put("receiptSupported", true)
                    .put("sessions", new JSONArray()
                            .put(new JSONObject()
                                    .put("id", "sess-no-ws-1")
                                    .put("sessionId", "sess-no-ws-1")
                                    .put("hostId", host)
                                    .put("workspaceDir", "")
                                    .put("title", "全局无项目会话")));

            List<RemoteCodexChat.Target> list = RemoteCodexChat.targets(payload, host);
            assertEquals(1, list.size());
            RemoteCodexChat.Target t = list.get(0);
            assertTrue("Session without workspaceDir must be ready for " + host, t.ready());
            assertEquals("", t.workspace);
            assertTrue(t.label().contains("独立对话"));
            assertFalse(t.label().contains("sess-no-ws-1"));
            assertFalse(t.label().contains("缺少项目"));

            RemoteConversationState state = new RemoteConversationState();
            state.switchHost(host);
            state.choose(t);
            state.edit("帮我查一下今天的日志");
            assertTrue(state.submit(t));

            JSONObject hist = RemoteCodexChat.historyBody(t, "");
            assertEquals("", hist.getString("workspaceDir"));
            assertEquals(host, hist.getString("targetHostId"));
            assertEquals("sess-no-ws-1", hist.getString("sessionId"));

            RemoteCodexChat.Receipt pending = RemoteCodexChat.Receipt.pending("req-1", "");
            String scope = "codex".equals(host) ? "" : "c".repeat(64);
            JSONObject sendReq = RemoteCodexChat.body(t, pending, "继续执行", scope);
            assertEquals("", sendReq.getString("workspaceDir"));
            assertEquals("existing", sendReq.getString("mode"));
            assertEquals("继续执行", sendReq.getString("text"));

            JSONObject replyFrame = new JSONObject()
                    .put("ok", true)
                    .put("receiptSupported", true)
                    .put("hostId", host)
                    .put("sessionId", "sess-no-ws-1")
                    .put("conversationId", "sess-no-ws-1")
                    .put("requestId", "req-1")
                    .put("deliveryId", "SD-99")
                    .put("deliveryStatus", "delivered")
                    .put("state", "replied")
                    .put("completed", true)
                    .put("partial", false)
                    .put("reply", "已收到并完成");
            RemoteCodexChat.Receipt done = RemoteCodexChat.read(t, pending, replyFrame);
            assertTrue(done.completed);
            assertEquals("已收到并完成", done.reply);
            assertTrue(RemoteCodexChat.proof(t, pending, replyFrame, done));

            JSONObject chatBody = ExoRemoteClient.engineChatBody(host, "sess-no-ws-1", "", "语音消息", "req-v1");
            assertEquals(host, chatBody.getString("targetHostId"));
            assertEquals("sess-no-ws-1", chatBody.getString("sessionId"));
            assertEquals("", chatBody.getString("workspaceDir"));
            assertEquals("existing", chatBody.getString("mode"));
        }
    }

    // ==================== P2: 公网 E2EE 拉取与下载电脑文件 + MIME 映射 ====================

    @Test
    public void publicE2eeDesktopFilesListDownloadAndMimeResolutionWorkEndToEnd() throws Exception {
        byte[] sampleMd = "# 实验总结\n合成路线已收敛。".getBytes(StandardCharsets.UTF_8);
        ExoRemoteClient.testCellularOnlyOverride = true;
        try (MiniHttpServer remoteServer = new MiniHttpServer((method, path, body) -> {
            if (!ExoE2eeCrypto.E2EE_ENDPOINT_PATH.equals(path)) {
                return new MiniHttpResponse(426, "{\"error\":\"e2ee_required\"}");
            }
            JSONObject reqEnv = new JSONObject(body);
            JSONObject inner = ExoE2eeCrypto.decryptRequestEnvelopeForVerify(
                    TEST_KEY_32, TEST_KEY_ID, reqEnv, System.currentTimeMillis(), 300_000L);
            String innerPath = inner.getString("path");
            JSONObject data;
            if ("/api/exoskeleton/mobile/files/recent".equals(innerPath)) {
                data = new JSONObject().put("ok", true).put("files", new JSONArray()
                        .put(new JSONObject()
                                .put("fileId", "f-md-1")
                                .put("name", "summary.md")
                                .put("ext", ".md")
                                .put("mime", "text/markdown")
                                .put("size", sampleMd.length)
                                .put("folderLabel", "桌面文档")
                                .put("isImage", false)
                                .put("isPdf", false)));
            } else if ("/api/exoskeleton/mobile/files/download".equals(innerPath)) {
                data = new JSONObject()
                        .put("ok", true)
                        .put("fileId", "f-md-1")
                        .put("name", "summary.md")
                        .put("mime", "text/markdown")
                        .put("isImage", false)
                        .put("isPdf", false)
                        .put("dataB64", Base64.getEncoder().encodeToString(sampleMd));
            } else {
                data = new JSONObject().put("ok", false).put("error", "unexpected_path");
            }
            JSONObject respEnv = ExoE2eeCrypto.encryptResponseEnvelopeDeterministic(
                    TEST_KEY_32, TEST_KEY_ID, 200, data,
                    ExoE2eeCrypto.generateRandomIv12(), System.currentTimeMillis(), reqEnv.getString("nonce"));
            return new MiniHttpResponse(200, respEnv.toString());
        })) {
            String remoteOrigin = "http://shellmind-fixture.internal:" + remoteServer.port();
            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "pc-5g-files", "LabPC", "",
                    Collections.emptyList(),
                    Collections.singletonList(remoteOrigin),
                    "tok-files", TEST_KEY_B64, TEST_KEY_ID, "auto");

            ExoRemoteClient.DesktopFileListResult listRes =
                    ExoRemoteClient.listDesktopRecentFiles(null, host, "", "");
            assertTrue("Expected remote file list ok: " + listRes.error, listRes.ok);
            assertTrue(listRes.encrypted);
            assertEquals(1, listRes.files.size());
            assertEquals("summary.md", listRes.files.get(0).name);

            ExoRemoteClient.DesktopFileDownloadResult dlRes =
                    ExoRemoteClient.downloadDesktopFile(null, host, "f-md-1");
            assertTrue("Expected remote file download ok: " + dlRes.error, dlRes.ok);
            assertArrayEquals(sampleMd, dlRes.bytes);

            assertEquals("application/pdf", CameraCaptureProvider.inferMimeForName("report.pdf"));
            assertEquals("text/markdown", CameraCaptureProvider.inferMimeForName("notes.md"));
            assertEquals("image/png", CameraCaptureProvider.inferMimeForName("scheme.png"));
            assertEquals("application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                    CameraCaptureProvider.inferMimeForName("thesis.docx"));
            assertEquals("application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                    CameraCaptureProvider.inferMimeForName("data.xlsx"));
            assertEquals("application/xml", CameraCaptureProvider.inferMimeForName("reaction.cdxml"));
        } finally {
            ExoRemoteClient.testCellularOnlyOverride = null;
        }
    }
}
