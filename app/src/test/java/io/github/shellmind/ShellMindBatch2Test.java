package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * Pure-JVM unit tests for ShellMind Joint Development Batch 2:
 * 1. Direction A (/companion/pair/request + approve/reject + /companion/pair/status one-time delivery + 60s expiry + rate limit & queue cap);
 * 2. Phone 6-digit timed pair code (5-minute TTL + 5-failure auto-rotation circuit breaker);
 * 3. Direction B (requestDesktopPairApproval + pairWithDesktopCode + never writing 6-digit code into token);
 * 4. UDP :8954 self-echo fix (ignore FIND_HUB, tag role="mobile-companion", parseHubDiscoveryReply strict desktop filter) + hotspot guidance + zero zxing dead code;
 * 5. Separated USB & wireless candidate persistence + 1s candidate degrade + single-source probeLiveConnectionWithAutoHeal preserving statePayload + stealth 0-traffic guard;
 * 6. Full-equivalence reverse relay across all 6 business routes (/remote/command, /remote/approve, /remote/mobile/artifact, /remote/dialogue, /remote/replies, /remote/state).
 */
public class ShellMindBatch2Test {

    @Test
    public void directionAPairRequestApproveRejectExpireAndRateLimitsWork() throws Exception {
        final AtomicLong fakeNow = new AtomicLong(1_700_000_000_000L);
        final AtomicReference<String> savedUrl = new AtomicReference<>("");
        final AtomicReference<JSONArray> savedUrls = new AtomicReference<>(new JSONArray());
        final AtomicReference<String> savedToken = new AtomicReference<>("");
        final AtomicReference<String> savedDesktop = new AtomicReference<>("");
        final List<MobileCompanionServer.IncomingPairRequest> incoming =
                Collections.synchronizedList(new ArrayList<>());

        MobileCompanionServer.ConfigBridge bridge = new MobileCompanionServer.ConfigBridge() {
            @Override public String getPairCode() { return "456789"; }
            @Override public String getHubToken() { return savedToken.get(); }
            @Override public void savePairing(String hubUrl, String hubToken, String desktopName) {
                savedUrl.set(hubUrl);
                savedToken.set(hubToken);
                savedDesktop.set(desktopName);
            }
            @Override public void savePairingWithCandidates(
                    String hubUrl, JSONArray hubUrls, int lanPort, String hubToken, String desktopName) {
                savedUrl.set(hubUrl);
                savedUrls.set(hubUrls != null ? hubUrls : new JSONArray());
                savedToken.set(hubToken);
                savedDesktop.set(desktopName);
            }
            @Override public void onIncomingPairRequest(MobileCompanionServer.IncomingPairRequest req) {
                incoming.add(req);
            }
            @Override public String getDeviceId() { return "dev_b2_dirA"; }
            @Override public String getDeviceName() { return "PhoneB2"; }
            @Override public JSONArray getCapabilities() { return new JSONArray().put("reverse_companion"); }
            @Override public boolean isVirtualDisplayReady() { return true; }
            @Override public JSONObject executeMobileOp(String op, JSONObject params) { return new JSONObject(); }
        };

        MobileCompanionServer server = new MobileCompanionServer(0, false, bridge);
        server.setClockForTest(fakeNow::get);
        server.start();
        try {
            String base = "http://127.0.0.1:" + server.getPort();

            // 1. Submit request -> pending + callback fired
            JSONObject req1 = new JSONObject()
                    .put("requestId", "req-dir-a-1")
                    .put("pcDeviceId", "pc-001")
                    .put("desktopName", "DSH 外骨骼工作台")
                    .put("verifyCode", "4829")
                    .put("hubUrl", "http://192.168.43.100:8952/api/workbench-v2")
                    .put("hubUrls", new JSONArray()
                            .put("http://192.168.43.100:8952/api/workbench-v2")
                            .put("http://127.0.0.1:8952/api/workbench-v2"))
                    .put("lanPort", 8952)
                    .put("hubToken", "0123456789abcdef0123456789abcdef");

            HttpResp post1 = httpCall("POST", base + "/companion/pair/request", null, req1.toString());
            assertEquals(200, post1.code);
            JSONObject post1Json = new JSONObject(post1.body);
            assertTrue(post1Json.getBoolean("ok"));
            assertEquals("pending", post1Json.getString("status"));
            assertEquals("req-dir-a-1", post1Json.getString("requestId"));
            assertEquals("4829", post1Json.getString("verifyCode"));
            assertEquals("dev_b2_dirA", post1Json.getString("deviceId"));
            assertEquals("PhoneB2", post1Json.getString("deviceName"));
            assertEquals(1, incoming.size());

            // Status while pending
            HttpResp stPending = httpCall("GET", base + "/companion/pair/status?requestId=req-dir-a-1", null, null);
            assertEquals(200, stPending.code);
            assertEquals("pending", new JSONObject(stPending.body).getString("status"));

            // Owner taps Approve -> writes token & urls, status returns approved ONCE then expired
            assertTrue(server.approvePairRequest("req-dir-a-1"));
            assertEquals("0123456789abcdef0123456789abcdef", savedToken.get());
            assertEquals("DSH 外骨骼工作台", savedDesktop.get());
            assertEquals(2, savedUrls.get().length());

            HttpResp stApproved = httpCall("GET", base + "/companion/pair/status?requestId=req-dir-a-1", null, null);
            assertEquals(200, stApproved.code);
            JSONObject approvedJson = new JSONObject(stApproved.body);
            assertTrue(approvedJson.getBoolean("ok"));
            assertEquals("approved", approvedJson.getString("status"));
            assertEquals("dev_b2_dirA", approvedJson.getString("deviceId"));
            assertEquals("PhoneB2", approvedJson.getString("deviceName"));
            assertEquals(server.getPort(), approvedJson.getInt("companionPort"));

            // Second poll for same requestId must NOT replay approved
            HttpResp stReplay = httpCall("GET", base + "/companion/pair/status?requestId=req-dir-a-1", null, null);
            assertEquals(200, stReplay.code);
            assertEquals("expired", new JSONObject(stReplay.body).getString("status"));

            // 2. Reject flow
            JSONObject req2 = new JSONObject()
                    .put("requestId", "req-dir-a-2")
                    .put("desktopName", "WorkPC")
                    .put("verifyCode", "7312")
                    .put("hubToken", "fedcba9876543210fedcba9876543210");
            assertEquals(200, httpCall("POST", base + "/companion/pair/request", null, req2.toString()).code);
            assertTrue(server.rejectPairRequest("req-dir-a-2"));
            HttpResp stRej = httpCall("GET", base + "/companion/pair/status?requestId=req-dir-a-2", null, null);
            assertEquals(200, stRej.code);
            assertEquals("rejected", new JSONObject(stRej.body).getString("status"));

            // 3. 60-second expiry flow
            JSONObject req3 = new JSONObject()
                    .put("requestId", "req-dir-a-3")
                    .put("desktopName", "TimeoutPC")
                    .put("verifyCode", "9012")
                    .put("hubToken", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
            assertEquals(200, httpCall("POST", base + "/companion/pair/request", null, req3.toString()).code);
            fakeNow.addAndGet(MobileCompanionServer.PAIR_REQUEST_TTL_MS + 1000L);
            assertFalse("Approving expired request must fail", server.approvePairRequest("req-dir-a-3"));
            HttpResp stExp = httpCall("GET", base + "/companion/pair/status?requestId=req-dir-a-3", null, null);
            assertEquals(200, stExp.code);
            assertEquals("expired", new JSONObject(stExp.body).getString("status"));

            // 4. Pending queue cap (max 3 active pending) & per-IP rate limit (<= 5/min)
            fakeNow.addAndGet(120_000L); // fresh rate-limit window
            assertEquals(200, httpCall("POST", base + "/companion/pair/request", null,
                    new JSONObject().put("requestId", "cap-1").put("desktopName", "P1").toString()).code);
            assertEquals(200, httpCall("POST", base + "/companion/pair/request", null,
                    new JSONObject().put("requestId", "cap-2").put("desktopName", "P2").toString()).code);
            assertEquals(200, httpCall("POST", base + "/companion/pair/request", null,
                    new JSONObject().put("requestId", "cap-3").put("desktopName", "P3").toString()).code);
            // 4th concurrent pending -> 429 too_many_pending_requests
            HttpResp cap4 = httpCall("POST", base + "/companion/pair/request", null,
                    new JSONObject().put("requestId", "cap-4").put("desktopName", "P4").toString());
            assertEquals(429, cap4.code);
            assertEquals("too_many_pending_requests", new JSONObject(cap4.body).getString("error"));

            // Reject 2 to free queue slots, then hit per-IP 5/min limit
            assertTrue(server.rejectPairRequest("cap-1"));
            assertTrue(server.rejectPairRequest("cap-2"));
            // 5th hit in this minute window succeeds
            assertEquals(200, httpCall("POST", base + "/companion/pair/request", null,
                    new JSONObject().put("requestId", "cap-5").put("desktopName", "P5").toString()).code);
            // 6th hit in this minute window -> 429 rate_limited
            HttpResp rate6 = httpCall("POST", base + "/companion/pair/request", null,
                    new JSONObject().put("requestId", "cap-6").put("desktopName", "P6").toString());
            assertEquals(429, rate6.code);
            assertEquals("rate_limited", new JSONObject(rate6.body).getString("error"));
        } finally {
            server.stop();
        }
    }

    @Test
    public void phoneSixDigitPairCodeExpiresAfterFiveMinutesAndRotatesAfterFiveFailures() throws Exception {
        Context ctx = createInMemoryPrefsContext();
        long t0 = 1_700_000_000_000L;
        String code1 = ConfigManager.getOrCreateHubPairCode(ctx, t0);
        assertTrue(code1.matches("^[1-9]\\d{5}$"));
        assertEquals(ConfigManager.PAIR_CODE_TTL_MS, ConfigManager.getHubPairCodeRemainingMs(ctx, t0));

        // Still valid at +4m59s
        assertEquals(code1, ConfigManager.getOrCreateHubPairCode(ctx, t0 + ConfigManager.PAIR_CODE_TTL_MS - 1000L));
        ConfigManager.PairCodeVerifyResult okRes =
                ConfigManager.verifyCompanionPairCode(ctx, code1, t0 + 60_000L);
        assertTrue(okRes.ok);
        assertFalse(okRes.expired);
        assertFalse(okRes.rotated);

        // 4 consecutive wrong attempts do not rotate yet
        for (int i = 1; i <= 4; i++) {
            ConfigManager.PairCodeVerifyResult fail =
                    ConfigManager.verifyCompanionPairCode(ctx, "00000" + i, t0 + 70_000L + i * 100L);
            assertFalse(fail.ok);
            assertFalse(fail.rotated);
            assertEquals(5 - i, fail.remainingAttempts);
            assertEquals(code1, ConfigManager.getOrCreateHubPairCode(ctx, t0 + 70_000L + i * 100L));
        }

        // 5th wrong attempt rotates code immediately!
        ConfigManager.PairCodeVerifyResult fail5 =
                ConfigManager.verifyCompanionPairCode(ctx, "000005", t0 + 80_000L);
        assertFalse(fail5.ok);
        assertTrue(fail5.rotated);
        assertEquals(0, fail5.remainingAttempts);
        assertEquals("pairing_code_rotated_too_many_attempts", fail5.error);

        String code2 = ConfigManager.getOrCreateHubPairCode(ctx, t0 + 81_000L);
        assertTrue(code2.matches("^[1-9]\\d{5}$"));
        assertNotEquals("Code must rotate after 5 failures", code1, code2);
        assertEquals(0, ConfigManager.getHubPairCodeFailureCount(ctx));

        // 5-minute TTL expiry rotates automatically on verify AND getOrCreate
        long afterExpiry = t0 + 80_000L + ConfigManager.PAIR_CODE_TTL_MS + 1L;
        ConfigManager.PairCodeVerifyResult expRes =
                ConfigManager.verifyCompanionPairCode(ctx, code2, afterExpiry);
        assertFalse(expRes.ok);
        assertTrue(expRes.expired);
        assertTrue(expRes.rotated);
        assertEquals("pairing_code_expired", expRes.error);

        String code3 = ConfigManager.getOrCreateHubPairCode(ctx, afterExpiry + 1000L);
        assertNotEquals("Code must rotate after 5-minute TTL expiry", code2, code3);
    }

    @Test
    public void directionBApprovalAndSixDigitCodeExchangeRealTokenWithoutTokenPollution() throws Exception {
        Context ctx = createInMemoryPrefsContext();
        final AtomicInteger statusPollCount = new AtomicInteger(0);
        final List<JSONObject> capturedReqs = Collections.synchronizedList(new ArrayList<>());
        final String realDesktopToken = "abcdef0123456789abcdef0123456789";

        try (ServerSocket desktop = new ServerSocket(0, 10, InetAddress.getByName("127.0.0.1"))) {
            final int port = desktop.getLocalPort();
            final String desktopBase = "http://127.0.0.1:" + port + "/api/workbench-v2";

            Thread srvThread = new Thread(() -> {
                while (!desktop.isClosed()) {
                    try (Socket sock = desktop.accept()) {
                        HttpReq req = readHttpReq(sock);
                        if (req == null) continue;
                        if (req.body != null && req.body.trim().startsWith("{")) {
                            capturedReqs.add(new JSONObject(req.body));
                        }
                        if (req.requestLine.startsWith("POST /api/workbench-v2/remote/mobile/pair/request")) {
                            JSONObject b = new JSONObject(req.body);
                            writeJson(sock, 200, new JSONObject()
                                    .put("ok", true)
                                    .put("status", "pending")
                                    .put("requestId", b.getString("requestId"))
                                    .put("verifyCode", b.getString("verifyCode"))
                                    .toString());
                        } else if (req.requestLine.startsWith("GET /api/workbench-v2/remote/mobile/pair/status")) {
                            int n = statusPollCount.incrementAndGet();
                            if (n == 1) {
                                writeJson(sock, 200, new JSONObject()
                                        .put("ok", true)
                                        .put("status", "pending")
                                        .toString());
                            } else {
                                writeJson(sock, 200, new JSONObject()
                                        .put("ok", true)
                                        .put("status", "approved")
                                        .put("hubToken", realDesktopToken)
                                        .put("desktopName", "My-Exo-Desktop")
                                        .put("hubUrl", desktopBase)
                                        .put("hubUrls", new JSONArray()
                                                .put("http://192.168.1.88:8952/api/workbench-v2")
                                                .put(desktopBase))
                                        .toString());
                            }
                        } else if (req.requestLine.startsWith("POST /api/workbench-v2/remote/mobile/pair/code")) {
                            JSONObject b = new JSONObject(req.body);
                            String code = b.optString("pairingCode", "");
                            if ("654321".equals(code)) {
                                writeJson(sock, 200, new JSONObject()
                                        .put("ok", true)
                                        .put("hubToken", "99998888777766665555444433332222")
                                        .put("desktopName", "Code-Paired-PC")
                                        .put("hubUrls", new JSONArray()
                                                .put("http://192.168.50.77:8952/api/workbench-v2"))
                                        .toString());
                            } else if ("111111".equals(code)) {
                                // Simulate buggy server echoing 6-digit code instead of real token -> must be rejected!
                                writeJson(sock, 200, new JSONObject()
                                        .put("ok", true)
                                        .put("hubToken", "111111")
                                        .toString());
                            } else {
                                writeJson(sock, 403, new JSONObject()
                                        .put("ok", false)
                                        .put("error", "invalid_pairing_code")
                                        .toString());
                            }
                        }
                    } catch (Throwable ignored) {
                        if (desktop.isClosed()) break;
                    }
                }
            }, "test-dir-b-desktop");
            srvThread.setDaemon(true);
            srvThread.start();

            // 1. Direction B approval flow (pending -> approved)
            final AtomicReference<String> shownCode = new AtomicReference<>("");
            ExoRemoteClient.DesktopPairResult approvalRes = ExoRemoteClient.requestDesktopPairApproval(
                    ctx, desktopBase, "3741", new AtomicBoolean(false), shownCode::set, 30L, 4000L);
            assertTrue("Expected Direction B approval to succeed: " + approvalRes.error, approvalRes.ok);
            assertEquals("approved", approvalRes.status);
            assertEquals("3741", shownCode.get());
            assertEquals(realDesktopToken, ConfigManager.getHubToken(ctx));
            assertEquals("My-Exo-Desktop", ConfigManager.getHubDesktopName(ctx));
            assertTrue(ConfigManager.getHubLastOnlineAt(ctx) > 0L);
            assertTrue(ConfigManager.getWirelessHubCandidates(ctx)
                    .contains("http://192.168.1.88:8952/api/workbench-v2"));
            assertTrue(ConfigManager.getUsbHubCandidates(ctx).contains(desktopBase));

            // Verify request payload fields
            JSONObject initReq = capturedReqs.get(0);
            assertFalse(initReq.getString("requestId").isEmpty());
            assertEquals("3741", initReq.getString("verifyCode"));
            assertTrue(initReq.has("deviceId"));
            assertTrue(initReq.has("deviceName"));
            assertTrue(initReq.has("companionPort"));
            assertTrue(initReq.has("companionUrls"));

            // 2. Direction B 6-digit code with wrong code must NEVER overwrite saved token
            ConfigManager.clearExoPairing(ctx);
            ExoRemoteClient.DesktopPairResult badCode = ExoRemoteClient.pairWithDesktopCode(ctx, desktopBase, "999999");
            assertFalse(badCode.ok);
            assertEquals("invalid_pairing_code", badCode.error);
            assertEquals("", ConfigManager.getHubToken(ctx));

            // 3. Buggy server echoing 6-digit code as token must NEVER pollute hub_token
            ExoRemoteClient.DesktopPairResult echoCode = ExoRemoteClient.pairWithDesktopCode(ctx, desktopBase, "111111");
            assertFalse(echoCode.ok);
            assertEquals("", ConfigManager.getHubToken(ctx));

            // 4. Valid 6-digit code exchanges real 32-char token & saves wireless hubUrls
            ExoRemoteClient.DesktopPairResult goodCode = ExoRemoteClient.pairWithDesktopCode(ctx, desktopBase, "654321");
            assertTrue(goodCode.ok);
            assertEquals("99998888777766665555444433332222", ConfigManager.getHubToken(ctx));
            assertNotEquals("654321", ConfigManager.getHubToken(ctx));
            assertEquals("Code-Paired-PC", ConfigManager.getHubDesktopName(ctx));
            assertTrue(ConfigManager.getWirelessHubCandidates(ctx)
                    .contains("http://192.168.50.77:8952/api/workbench-v2"));

            // 5. Cancellation flag stops approval polling immediately
            statusPollCount.set(0);
            AtomicBoolean cancel = new AtomicBoolean(true);
            ExoRemoteClient.DesktopPairResult cancelled = ExoRemoteClient.requestDesktopPairApproval(
                    ctx, desktopBase, "5566", cancel, null, 50L, 4000L);
            assertFalse(cancelled.ok);
            assertEquals("cancelled", cancelled.status);
        }
    }

    @Test
    public void udpSelfEchoEliminatedHotspotGuidanceAndUiDeadEndsRemoved() throws Exception {
        // 1. MobileCompanionServer UDP :8954 ignores FIND_HUB & discover_hub, responds only to desktop-find-mobile probes
        assertTrue(MobileCompanionServer.shouldRespondToUdpDiscovery("DSH_EXOSKELETON_DISCOVER"));
        assertTrue(MobileCompanionServer.shouldRespondToUdpDiscovery("SHELLMIND_DISCOVER"));
        assertFalse(MobileCompanionServer.shouldRespondToUdpDiscovery("DSH_EXOSKELETON_FIND_HUB"));
        assertFalse(MobileCompanionServer.shouldRespondToUdpDiscovery("{\"op\":\"discover_hub\"}"));

        MobileCompanionServer.ConfigBridge bridge = new MobileCompanionServer.ConfigBridge() {
            @Override public String getPairCode() { return "123456"; }
            @Override public String getHubToken() { return ""; }
            @Override public void savePairing(String hubUrl, String hubToken, String desktopName) {}
            @Override public String getDeviceId() { return "phone-self-id"; }
            @Override public String getDeviceName() { return "PixelTest"; }
            @Override public JSONArray getCapabilities() { return new JSONArray(); }
            @Override public boolean isVirtualDisplayReady() { return false; }
            @Override public JSONObject executeMobileOp(String op, JSONObject params) { return new JSONObject(); }
        };
        MobileCompanionServer srv = new MobileCompanionServer(0, false, bridge);
        srv.start();
        try {
            JSONObject udpReply = srv.buildUdpDiscoveryReplyJson();
            assertEquals("mobile-companion", udpReply.getString("role"));
            assertEquals("phone-self-id", udpReply.getString("deviceId"));
            assertEquals(srv.getPort(), udpReply.getInt("port"));

            // Phone searching for desktop MUST reject mobile-companion UDP replies (self-echo eliminated!)
            List<String> fromSelf = ExoRemoteClient.parseHubDiscoveryReply(
                    udpReply.toString(), "192.168.43.1", "phone-self-id");
            assertTrue("Must ignore mobile-companion role reply", fromSelf.isEmpty());
        } finally {
            srv.stop();
        }

        // Rejects another phone with role="mobile-companion" AND legacy unhinted mobile reply
        String otherPhone = "{\"service\":\"dsh-exoskeleton\",\"role\":\"mobile-companion\",\"port\":8953,\"deviceId\":\"other-phone\",\"urls\":[\"http://192.168.1.9:8953\"]}";
        assertTrue(ExoRemoteClient.parseHubDiscoveryReply(otherPhone, "192.168.1.9", "phone-self-id").isEmpty());

        String legacyMobileNoRole = "{\"service\":\"dsh-exoskeleton\",\"port\":8953,\"mcpPath\":\"/mcp\",\"deviceId\":\"phone-self-id\",\"urls\":[\"http://192.168.1.9:8953\"]}";
        assertTrue(ExoRemoteClient.parseHubDiscoveryReply(legacyMobileNoRole, "192.168.1.9", "phone-self-id").isEmpty());

        // Accepts desktop with role="desktop-hub"
        String desktopReply = "{\"role\":\"desktop-hub\",\"hubPort\":8952,\"apiBase\":\"http://192.168.43.25:8952/api/workbench-v2\",\"deviceId\":\"pc-999\"}";
        List<String> desktopUrls = ExoRemoteClient.parseHubDiscoveryReply(desktopReply, "192.168.43.25", "phone-self-id");
        assertTrue(desktopUrls.contains("http://192.168.43.25:8952/api/workbench-v2"));

        // Backwards compatible with legacy desktop without role field when hubPort/apiBase/lanPort present
        String legacyDesktop = "{\"hubPort\":8955,\"apiBase\":\"http://192.168.1.50:8955/api/workbench-v2\"}";
        List<String> legacyUrls = ExoRemoteClient.parseHubDiscoveryReply(legacyDesktop, "192.168.1.50", "phone-self-id");
        assertTrue(legacyUrls.contains("http://192.168.1.50:8955/api/workbench-v2"));

        // Hotspot guidance exact wording check
        String hotspotTip = ExoRemoteClient.buildScanNotFoundGuidance(true);
        assertTrue(hotspotTip.contains("Windows 防火墙"));
        assertTrue(hotspotTip.contains("查找手机"));
        assertTrue(hotspotTip.contains("专用网络"));

        // Verify MainActivity.java has zero zxing dead code and exposes clean zero-friction UI entries
        File mainAct = new File("src/main/java/io/github/shellmind/MainActivity.java");
        if (!mainAct.exists()) {
            mainAct = new File("app/src/main/java/io/github/shellmind/MainActivity.java");
        }
        assertTrue(mainAct.exists());
        String src = new String(Files.readAllBytes(mainAct.toPath()), StandardCharsets.UTF_8);
        assertFalse("Dead zxing Intent must be completely removed", src.contains("com.google.zxing.client.android.SCAN"));
        assertTrue(src.contains("🔗 请求电脑弹窗确认连接（推荐 · 1 步搞定）"));
        assertTrue(src.contains("🔢 输入电脑的 6 位限时配对码"));
        assertTrue(src.contains("🔧 高级手动设置（开发者用）"));
        assertTrue(src.contains("是否允许？"));
    }

    @Test
    public void separatedUsbWirelessCandidatesSingleSourceProbeAndStealthZeroTraffic() throws Exception {
        Context ctx = createInMemoryPrefsContext();

        // 1. Save wireless candidate, then plug USB 127.0.0.1 -> wireless candidate MUST NOT be erased!
        ExoRemoteClient.mergeAndSaveCandidateUrls(ctx,
                Collections.singletonList("http://192.168.43.88:8952/api/workbench-v2"));
        ConfigManager.saveHubConfig(ctx, "http://127.0.0.1:8952/api/workbench-v2", "tok_sep_1", "", "Desk");

        List<String> wireless = ConfigManager.getWirelessHubCandidates(ctx);
        List<String> usb = ConfigManager.getUsbHubCandidates(ctx);
        assertTrue("Wireless candidate must survive USB save",
                wireless.contains("http://192.168.43.88:8952/api/workbench-v2"));
        assertTrue("USB candidate must be recorded in USB bucket",
                usb.contains("http://127.0.0.1:8952/api/workbench-v2"));

        // 2. Single-source probeLiveConnectionWithAutoHeal degrades from dead primary to live candidate AND preserves statePayload
        int deadPort;
        try (ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            deadPort = tmp.getLocalPort();
        }
        try (ServerSocket liveDesktop = new ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))) {
            final AtomicInteger hitCount = new AtomicInteger(0);
            Thread t = new Thread(() -> {
                while (!liveDesktop.isClosed()) {
                    try (Socket sock = liveDesktop.accept()) {
                        HttpReq req = readHttpReq(sock);
                        if (req == null) continue;
                        hitCount.incrementAndGet();
                        writeJson(sock, 200, new JSONObject()
                                .put("latestSeq", 55)
                                .put("desktopName", "SingleSource-PC")
                                .put("board", new JSONObject()
                                        .put("workspaceName", "ProjB2")
                                        .put("inProgress", 2)
                                        .put("done", 7))
                                .toString());
                    } catch (Throwable ignored) {
                        if (liveDesktop.isClosed()) break;
                    }
                }
            }, "test-single-source");
            t.setDaemon(true);
            t.start();

            String deadUrl = "http://127.0.0.1:" + deadPort + "/api/workbench-v2";
            String liveUrl = "http://127.0.0.1:" + liveDesktop.getLocalPort() + "/api/workbench-v2";
            ConfigManager.clearExoPairing(ctx);
            ConfigManager.mergeHubCandidatesSeparated(ctx, Arrays.asList(liveUrl));
            ConfigManager.saveHubConfig(ctx, deadUrl, "tok_single_1", "", "");

            ExoRemoteClient.LiveConnectionProbe live = ExoRemoteClient.probeLiveConnectionWithAutoHeal(ctx);
            assertEquals("ONLINE", live.status);
            assertEquals(liveUrl, live.hubUrl);
            assertEquals("SingleSource-PC", live.desktopName);
            assertNotNull("probeStatus must be preserved (single-source truth)", live.probeStatus);
            assertNotNull("statePayload must NOT be dropped", live.statePayload);
            assertEquals(55L, ExoRemoteClient.extractStateLatestSeq(live.statePayload, 0L));
            assertEquals("SingleSource-PC", ConfigManager.getHubDesktopName(ctx));
            assertTrue(ConfigManager.getHubLastOnlineAt(ctx) > 0L);
            assertEquals("Only a single live state fetch should be needed", 1, hitCount.get());

            // 3. Stealth mode -> ZERO network requests!
            ConfigManager.setCleanShieldStealthActive(ctx, true);
            ExoRemoteClient.LiveConnectionProbe stealthProbe = ExoRemoteClient.probeLiveConnectionWithAutoHeal(ctx);
            assertEquals("OFFLINE", stealthProbe.status);
            assertTrue(stealthProbe.summary.contains("隐身模式"));
            ExoRemoteClient.ProbeStatus stealthState = ExoRemoteClient.probeAndFetchState(ctx, false);
            assertFalse(stealthState.reachable);
            assertEquals("Stealth mode must trigger 0 network hits", 1, hitCount.get());
            ConfigManager.setCleanShieldStealthActive(ctx, false);
        }

        // Last online formatting sanity check
        long now = 1_700_000_000_000L;
        assertEquals("", MainActivity.formatLastOnlineLabel(0L, now));
        assertEquals("上次在线 刚刚", MainActivity.formatLastOnlineLabel(now - 10_000L, now));
        assertEquals("上次在线 5 分钟前", MainActivity.formatLastOnlineLabel(now - 5 * 60_000L, now));
    }

    @Test
    public void fullEquivalenceReverseRelaySupportsAllSixBusinessRoutesWithZeroFieldLoss() throws Exception {
        Context ctx = createInMemoryPrefsContext();
        final String token = "tok_rev_all_6_routes_000011112222";
        final List<JSONObject> observedPayloads = Collections.synchronizedList(new ArrayList<>());

        MobileCompanionServer.ConfigBridge bridge = new MobileCompanionServer.ConfigBridge() {
            @Override public String getPairCode() { return "654321"; }
            @Override public String getHubToken() { return token; }
            @Override public void savePairing(String hubUrl, String hubToken, String desktopName) {}
            @Override public String getDeviceId() { return "dev_rev6"; }
            @Override public String getDeviceName() { return "PhoneRev6"; }
            @Override public JSONArray getCapabilities() { return new JSONArray(); }
            @Override public boolean isVirtualDisplayReady() { return true; }
            @Override public JSONObject executeMobileOp(String op, JSONObject params) { return new JSONObject(); }
        };

        MobileCompanionServer companion = new MobileCompanionServer(0, false, bridge);
        companion.start();

        // Pick a closed port to simulate hotspot + Windows Public firewall blocking direct phone->PC
        int blockedPort;
        try (ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            blockedPort = tmp.getLocalPort();
        }
        String blockedHubUrl = "http://127.0.0.1:" + blockedPort + "/api/workbench-v2";
        ConfigManager.saveHubConfig(ctx, blockedHubUrl, token, "C:/proj/exo", "Firewalled-PC");

        final AtomicBoolean pollerRun = new AtomicBoolean(true);
        String compBase = "http://127.0.0.1:" + companion.getPort();
        Thread desktopRelayPoller = new Thread(() -> {
            while (pollerRun.get() && companion.isAlive()) {
                try {
                    HttpResp outbox = httpCall("GET", compBase + "/companion/outbox", token, null);
                    JSONArray reqs = new JSONObject(outbox.body).optJSONArray("requests");
                    if (reqs != null) {
                        for (int i = 0; i < reqs.length(); i++) {
                            JSONObject item = reqs.getJSONObject(i);
                            String reqId = item.getString("reqId");
                            JSONObject payload = item.getJSONObject("payload");
                            observedPayloads.add(payload);
                            String p = payload.optString("path", "");
                            JSONObject data = new JSONObject().put("ok", true);
                            if (p.startsWith("/remote/command")) {
                                data.put("reply", "命令经反向中继已执行")
                                        .put("pending", false)
                                        .put("model", "pro-rev")
                                        .put("tier", "l3_main")
                                        .put("sessionScope", "life")
                                        .put("requestId", payload.optString("requestId", ""))
                                        .put("echoWorkspace", payload.optString("workspaceDir", ""));
                            } else if (p.startsWith("/remote/approve")) {
                                data.put("approvalId", payload.optString("approvalId", ""))
                                        .put("decision", payload.optString("decision", ""))
                                        .put("found", true)
                                        .put("expired", false);
                            } else if (p.startsWith("/remote/mobile/artifact")) {
                                data.put("artifactPath", "/tmp/rev_photo.jpg")
                                        .put("coordinatorWoken", true)
                                        .put("echoWakeText", payload.optString("wakeText", ""));
                            } else if (p.startsWith("/remote/dialogue")) {
                                data.put("messages", new JSONArray()
                                        .put(new JSONObject().put("actor", "coordinator").put("message", "收到反向对话")))
                                        .put("delivered", true);
                            } else if (p.startsWith("/remote/replies")) {
                                data.put("item", new JSONObject()
                                        .put("requestId", payload.optString("requestId", ""))
                                        .put("status", "done")
                                        .put("reply", "异步回执经反向中继送达")
                                        .put("stepReached", "已完成"));
                            } else if (p.startsWith("/remote/state")) {
                                data.put("latestSeq", 99)
                                        .put("desktopName", "ReverseRelay-Desktop")
                                        .put("board", new JSONObject()
                                                .put("workspaceName", "ExoRevWS")
                                                .put("backlog", 1)
                                                .put("inProgress", 3)
                                                .put("done", 12))
                                        .put("pendingApprovals", new JSONArray()
                                                .put(new JSONObject()
                                                        .put("approvalId", "apr-rev-1")
                                                        .put("summary", "run deploy")
                                                        .put("status", "pending")))
                                        .put("events", new JSONArray()
                                                .put(new JSONObject().put("kind", "ticket.done").put("summary", "ok")));
                            }
                            JSONObject inboxBody = new JSONObject()
                                    .put("reqId", reqId)
                                    .put("ok", true)
                                    .put("status", 200)
                                    .put("data", data);
                            httpCall("POST", compBase + "/companion/inbox", token, inboxBody.toString());
                        }
                    }
                    Thread.sleep(25);
                } catch (Throwable ignored) {}
            }
        }, "test-rev-6-routes-poller");
        desktopRelayPoller.setDaemon(true);
        desktopRelayPoller.start();

        try {
            // Route 1: /remote/command
            ExoRemoteClient.DelegateResult cmdRes = ExoRemoteClient.delegatePromptToExo(
                    ctx, "查下当前任务进度", false, "sess_r1", "测试会话");
            assertTrue("Route 1 (/remote/command) must succeed via reverse relay", cmdRes.accepted);
            assertEquals("命令经反向中继已执行", cmdRes.replyMarkdown);
            assertEquals("pro-rev", cmdRes.desktopModel);
            assertEquals("l3_main", cmdRes.tierUsed);

            // Route 2: /remote/approve
            JSONObject aprRes = ExoRemoteClient.approveRemoteAction(ctx, "apr-rev-1", true);
            assertTrue("Route 2 (/remote/approve) must succeed via reverse relay", aprRes.optBoolean("ok", false));
            assertTrue(aprRes.optBoolean("viaReverseRelay", false));
            assertEquals("apr-rev-1", aprRes.optString("approvalId", ""));
            assertEquals("approve", aprRes.optString("decision", ""));
            assertTrue(aprRes.optBoolean("found", false));

            // Route 3: /remote/mobile/artifact
            ExoRemoteClient.PhotoUploadWakeResult artRes = ExoRemoteClient.uploadPhotoAndWakeCoordinator(
                    ctx, "ZmFrZS1pbWc=", "现场草图", "帮我看下这张图");
            assertTrue("Route 3 (/remote/mobile/artifact) upload must succeed via reverse relay", artRes.uploadOk);
            assertTrue("Route 3 coordinatorWoken must survive reverse relay", artRes.coordinatorWoken);
            assertEquals("/tmp/rev_photo.jpg", artRes.artifactResp.optString("artifactPath", ""));
            assertEquals("帮我看下这张图", artRes.artifactResp.optString("echoWakeText", ""));

            // Route 4: /remote/dialogue (POST & GET)
            JSONObject dlgPost = ExoRemoteClient.sendRoleDialogue(ctx, "@coordinator", "汇报进度", "", false);
            assertTrue("Route 4 POST (/remote/dialogue) must succeed via reverse relay", dlgPost.optBoolean("ok", false));
            assertTrue(dlgPost.optBoolean("delivered", false));
            assertEquals(1, dlgPost.getJSONArray("messages").length());

            JSONObject dlgGet = ExoRemoteClient.fetchRoleDialogue(ctx, "@coordinator", "", 20);
            assertTrue("Route 4 GET (/remote/dialogue) must succeed via reverse relay", dlgGet.optBoolean("ok", false));
            assertEquals("收到反向对话", dlgGet.getJSONArray("messages").getJSONObject(0).getString("message"));

            // Route 5: /remote/replies
            JSONObject repRes = ExoRemoteClient.fetchRemoteReply(ctx, "req-async-55");
            assertTrue("Route 5 (/remote/replies) must succeed via reverse relay", repRes.optBoolean("ok", false));
            assertEquals("异步回执经反向中继送达", repRes.getJSONObject("item").getString("reply"));
            assertEquals("已完成", repRes.getJSONObject("item").getString("stepReached"));

            // Route 6: /remote/state (both probeAndFetchState & probeLiveConnectionWithAutoHeal)
            ExoRemoteClient.ProbeStatus stRes = ExoRemoteClient.probeAndFetchState(ctx, true);
            assertTrue("Route 6 (/remote/state) must succeed via reverse relay", stRes.authorized);
            assertNotNull(stRes.statePayload);
            assertEquals(99L, ExoRemoteClient.extractStateLatestSeq(stRes.statePayload, 0L));
            ExoRemoteClient.RemoteStateSnapshot snap = ExoRemoteClient.parseRemoteState(stRes.statePayload);
            assertEquals("ExoRevWS", snap.workspaceName);
            assertEquals(3, snap.inProgress);
            assertEquals(1, snap.pendingApprovals.size());
            assertEquals("apr-rev-1", snap.pendingApprovals.get(0).getString("approvalId"));

            ExoRemoteClient.LiveConnectionProbe liveRev = ExoRemoteClient.probeLiveConnectionWithAutoHeal(ctx);
            assertEquals("ONLINE", liveRev.status);
            assertTrue(liveRev.viaReverseRelay);
            assertEquals("ReverseRelay-Desktop", liveRev.desktopName);
            assertNotNull(liveRev.statePayload);
        } finally {
            pollerRun.set(false);
            companion.stop();
        }
    }

    // ==================== Test Utilities ====================

    private static final class HttpReq {
        final String requestLine;
        final String body;
        HttpReq(String requestLine, String body) {
            this.requestLine = requestLine;
            this.body = body;
        }
    }

    private static HttpReq readHttpReq(Socket sock) throws Exception {
        sock.setSoTimeout(3000);
        InputStream is = sock.getInputStream();
        ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
        int p3 = 0, p2 = 0, p1 = 0, b;
        while ((b = is.read()) != -1) {
            hdrBuf.write(b);
            if (p3 == '\r' && p2 == '\n' && p1 == '\r' && b == '\n') break;
            p3 = p2;
            p2 = p1;
            p1 = b;
        }
        String rawHeaders = new String(hdrBuf.toByteArray(), StandardCharsets.US_ASCII);
        String[] lines = rawHeaders.split("\\r\\n");
        if (lines.length == 0 || lines[0].trim().isEmpty()) return null;
        int contentLen = 0;
        for (int i = 1; i < lines.length; i++) {
            String low = lines[i].toLowerCase(Locale.ROOT);
            if (low.startsWith("content-length:")) {
                contentLen = Integer.parseInt(lines[i].substring("content-length:".length()).trim());
            }
        }
        String body = "";
        if (contentLen > 0) {
            byte[] buf = new byte[contentLen];
            int total = 0;
            while (total < contentLen) {
                int n = is.read(buf, total, contentLen - total);
                if (n < 0) break;
                total += n;
            }
            body = new String(buf, 0, total, StandardCharsets.UTF_8);
        }
        return new HttpReq(lines[0], body);
    }

    private static void writeJson(Socket sock, int status, String json) throws Exception {
        byte[] respBytes = json.getBytes(StandardCharsets.UTF_8);
        String reason = status == 200 ? "OK" : (status == 403 ? "Forbidden" : "Error");
        String hdr = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: application/json; charset=UTF-8\r\n"
                + "Content-Length: " + respBytes.length + "\r\n"
                + "Connection: close\r\n\r\n";
        OutputStream os = sock.getOutputStream();
        os.write(hdr.getBytes(StandardCharsets.US_ASCII));
        os.write(respBytes);
        os.flush();
    }

    private static final class HttpResp {
        final int code;
        final String body;
        HttpResp(int code, String body) {
            this.code = code;
            this.body = body;
        }
    }

    private static HttpResp httpCall(String method, String urlStr, String bearer, String body) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(urlStr).openConnection();
        try {
            conn.setRequestMethod(method);
            conn.setConnectTimeout(2000);
            conn.setReadTimeout(4000);
            if (bearer != null && !bearer.isEmpty()) {
                conn.setRequestProperty("Authorization", "Bearer " + bearer);
            }
            if (body != null) {
                conn.setDoOutput(true);
                conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
                try (OutputStream os = conn.getOutputStream()) {
                    os.write(body.getBytes(StandardCharsets.UTF_8));
                }
            }
            int code = conn.getResponseCode();
            InputStream is = code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream();
            StringBuilder sb = new StringBuilder();
            if (is != null) {
                try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = br.readLine()) != null) sb.append(line);
                }
            }
            return new HttpResp(code, sb.toString());
        } finally {
            conn.disconnect();
        }
    }

    private static Context createInMemoryPrefsContext() {
        final Map<String, Object> store = new ConcurrentHashMap<>();
        final SharedPreferences sp = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("getString".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof String ? (String) v : (String) args[1];
                    } else if ("getBoolean".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Boolean ? (Boolean) v : (Boolean) args[1];
                    } else if ("getInt".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Integer ? (Integer) v : (Integer) args[1];
                    } else if ("getLong".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Long ? (Long) v : (Long) args[1];
                    } else if ("getFloat".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Float ? (Float) v : (Float) args[1];
                    } else if ("getStringSet".equals(name)) {
                        Object v = store.get(args[0]);
                        return v instanceof Set ? (Set<?>) v : (Set<?>) args[1];
                    } else if ("contains".equals(name)) {
                        return store.containsKey(args[0]);
                    } else if ("getAll".equals(name)) {
                        return new HashMap<>(store);
                    } else if ("edit".equals(name)) {
                        final Map<String, Object> pending = new HashMap<>();
                        final Set<String> removals = new HashSet<>();
                        final boolean[] clearAll = {false};
                        return Proxy.newProxyInstance(
                                SharedPreferences.Editor.class.getClassLoader(),
                                new Class<?>[]{SharedPreferences.Editor.class},
                                (edProxy, edMethod, edArgs) -> {
                                    String en = edMethod.getName();
                                    if (en.startsWith("put") && edArgs != null && edArgs.length == 2) {
                                        if (edArgs[1] == null) {
                                            removals.add((String) edArgs[0]);
                                            pending.remove(edArgs[0]);
                                        } else {
                                            pending.put((String) edArgs[0], edArgs[1]);
                                            removals.remove(edArgs[0]);
                                        }
                                        return edProxy;
                                    } else if ("remove".equals(en) && edArgs != null && edArgs.length == 1) {
                                        removals.add((String) edArgs[0]);
                                        pending.remove(edArgs[0]);
                                        return edProxy;
                                    } else if ("clear".equals(en)) {
                                        clearAll[0] = true;
                                        pending.clear();
                                        removals.clear();
                                        return edProxy;
                                    } else if ("apply".equals(en) || "commit".equals(en)) {
                                        if (clearAll[0]) store.clear();
                                        for (String k : removals) store.remove(k);
                                        store.putAll(pending);
                                        return "commit".equals(en) ? Boolean.TRUE : null;
                                    }
                                    return edProxy;
                                });
                    }
                    return null;
                });

        return new ContextWrapper(null) {
            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                return sp;
            }
            @Override
            public Context getApplicationContext() {
                return this;
            }
            @Override
            public Object getSystemService(String name) {
                return null;
            }
        };
    }
}
