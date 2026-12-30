package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.SocketTimeoutException;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

import static org.junit.Assert.*;

/**
 * Pure-JVM unit tests covering the 5 real-device fixes:
 * 1. DeepSeek thinking model reasoning_content round-trip, orphan tool_calls/tool sanitization, and sanitized HTTP 400 detail;
 * 2. Per-turn tool-loop failure rollback so one HTTP 400 never poisons the session;
 * 3. bg_app_session tool audit honors real ok flag and surfaces readable failure reasons;
 * 4. Physical isolation of ephemeral USB 127.0.0.1 tunnel from persistent LAN hubUrl + failover gating on 4xx/4G/offline + plain socket error messages;
 * 5. Built-in offline SelfExplainGuide fallback for background-screen wakeup/activation questions.
 */
public class ShellMindFiveFixesTest {

    @Test
    public void deepSeekThinkingToolCallPreservesReasoningContentInActiveTurnAndSkipsNonThinking() throws Exception {
        JSONArray history = new JSONArray();
        // Completed earlier user turn with thought + tool call + response + final answer
        history.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("text", "刚才查一下设置"))));
        history.put(new JSONObject().put("role", "model")
                .put("parts", new JSONArray()
                        .put(new JSONObject().put("thought", true).put("text", "旧轮次的思考过程"))
                        .put(new JSONObject().put("functionCall", new JSONObject()
                                .put("id", "call_old_1")
                                .put("name", "inspect_self_diagnostics")
                                .put("args", new JSONObject())))));
        history.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("functionResponse", new JSONObject()
                        .put("id", "call_old_1")
                        .put("name", "inspect_self_diagnostics")
                        .put("response", new JSONObject().put("output", "ok"))))));
        history.put(new JSONObject().put("role", "model")
                .put("parts", new JSONArray().put(new JSONObject().put("text", "已经查好了"))));

        // Active user turn with 2-step thinking tool chain
        history.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("text", "帮我在后台打开应用查一下"))));
        history.put(new JSONObject().put("role", "model")
                .put("parts", new JSONArray()
                        .put(new JSONObject().put("thought", true).put("text", "先尝试通过后台副屏打开目标应用"))
                        .put(new JSONObject().put("functionCall", new JSONObject()
                                .put("id", "call_active_1")
                                .put("name", "bg_app_session")
                                .put("args", new JSONObject().put("op", "open").put("app", "测试应用"))))));
        history.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("functionResponse", new JSONObject()
                        .put("id", "call_active_1")
                        .put("name", "bg_app_session")
                        .put("response", new JSONObject().put("output", "{\"ok\":false,\"virtualDisplayReady\":false}"))))));
        history.put(new JSONObject().put("role", "model")
                .put("parts", new JSONArray()
                        .put(new JSONObject().put("thought", true).put("text", "副屏未激活，先查一次自检状态确认"))
                        .put(new JSONObject().put("functionCall", new JSONObject()
                                .put("id", "call_active_2")
                                .put("name", "inspect_self_diagnostics")
                                .put("args", new JSONObject())))));
        history.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("functionResponse", new JSONObject()
                        .put("id", "call_active_2")
                        .put("name", "inspect_self_diagnostics")
                        .put("response", new JSONObject().put("output", "{\"bgReady\":false}"))))));

        JSONObject body = AiRouterClient.buildOpenAiRequestBody("deepseek-reasoner", "sys", history, new JSONArray());
        JSONArray msgs = body.getJSONArray("messages");
        // system(0), user(1), old assistant tool(2), old tool(3), old assistant text(4),
        // active user(5), active assistant tool 1(6), active tool 1(7), active assistant tool 2(8), active tool 2(9)
        assertEquals(10, msgs.length());

        JSONObject oldAssistantTool = msgs.getJSONObject(2);
        assertTrue(oldAssistantTool.has("tool_calls"));
        assertFalse("Old completed turn should omit reasoning_content to save tokens",
                oldAssistantTool.has("reasoning_content"));

        JSONObject activeAssistant1 = msgs.getJSONObject(6);
        assertTrue(activeAssistant1.has("tool_calls"));
        assertEquals("先尝试通过后台副屏打开目标应用", activeAssistant1.optString("reasoning_content"));

        JSONObject activeAssistant2 = msgs.getJSONObject(8);
        assertTrue(activeAssistant2.has("tool_calls"));
        assertEquals("副屏未激活，先查一次自检状态确认", activeAssistant2.optString("reasoning_content"));

        // Non-thinking model history (no thought parts) MUST NOT get polluted with reasoning_content
        JSONArray normalHist = new JSONArray();
        normalHist.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("text", "查状态"))));
        normalHist.put(new JSONObject().put("role", "model")
                .put("parts", new JSONArray().put(new JSONObject().put("functionCall", new JSONObject()
                        .put("id", "call_plain_1")
                        .put("name", "inspect_self_diagnostics")
                        .put("args", new JSONObject())))));
        normalHist.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("functionResponse", new JSONObject()
                        .put("id", "call_plain_1")
                        .put("name", "inspect_self_diagnostics")
                        .put("response", new JSONObject().put("output", "ok"))))));
        JSONObject plainBody = AiRouterClient.buildOpenAiRequestBody("deepseek-chat", "sys", normalHist, new JSONArray());
        JSONObject plainAssistant = plainBody.getJSONArray("messages").getJSONObject(2);
        assertTrue(plainAssistant.has("tool_calls"));
        assertFalse("Non-thinking model must never receive reasoning_content",
                plainAssistant.has("reasoning_content"));
    }

    @Test
    public void openAiSanitizerStripsOrphanToolCallsPartialPairsAndOrphanTools() throws Exception {
        JSONArray dirty = new JSONArray();
        // 1. Orphan tool response before any assistant tool call
        dirty.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("functionResponse", new JSONObject()
                        .put("id", "ghost_0")
                        .put("name", "bg_app_session")
                        .put("response", new JSONObject().put("output", "stale"))))));
        // 2. Normal user prompt followed by dangling tool_calls with no response
        dirty.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("text", "第一句提问"))));
        dirty.put(new JSONObject().put("role", "model")
                .put("parts", new JSONArray()
                        .put(new JSONObject().put("thought", true).put("text", "准备调工具"))
                        .put(new JSONObject().put("functionCall", new JSONObject()
                                .put("id", "orphan_call_1")
                                .put("name", "bg_app_session")
                                .put("args", new JSONObject())))));
        // 3. Another assistant with BOTH text and partial tool_calls (2 calls, only 1 response)
        dirty.put(new JSONObject().put("role", "model")
                .put("parts", new JSONArray()
                        .put(new JSONObject().put("text", "我先查两个地方"))
                        .put(new JSONObject().put("functionCall", new JSONObject()
                                .put("id", "partial_a").put("name", "tool_a").put("args", new JSONObject())))
                        .put(new JSONObject().put("functionCall", new JSONObject()
                                .put("id", "partial_b").put("name", "tool_b").put("args", new JSONObject())))));
        dirty.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("functionResponse", new JSONObject()
                        .put("id", "partial_a")
                        .put("name", "tool_a")
                        .put("response", new JSONObject().put("output", "half"))))));
        // 4. Clean follow-up user question
        dirty.put(new JSONObject().put("role", "user")
                .put("parts", new JSONArray().put(new JSONObject().put("text", "现在能正常聊天吗"))));

        JSONObject body = AiRouterClient.buildOpenAiRequestBody("deepseek-reasoner", "sys", dirty, new JSONArray());
        JSONArray msgs = body.getJSONArray("messages");

        // Expect: system + user("第一句提问") + assistant("我先查两个地方", stripped of tool_calls) + user("现在能正常聊天吗")
        assertEquals(4, msgs.length());
        assertEquals("system", msgs.getJSONObject(0).getString("role"));
        assertEquals("user", msgs.getJSONObject(1).getString("role"));
        assertEquals("第一句提问", msgs.getJSONObject(1).getString("content"));
        assertEquals("assistant", msgs.getJSONObject(2).getString("role"));
        assertEquals("我先查两个地方", msgs.getJSONObject(2).getString("content"));
        assertFalse(msgs.getJSONObject(2).has("tool_calls"));
        assertFalse(msgs.getJSONObject(2).has("reasoning_content"));
        assertEquals("user", msgs.getJSONObject(3).getString("role"));
        assertEquals("现在能正常聊天吗", msgs.getJSONObject(3).getString("content"));
    }

    @Test
    public void humanizeApiErrorShowsSanitizedHttp400ReasonWithoutLeakingKeys() {
        String deepSeek400 = "OpenAI-API HTTP 400: {\"error\":{\"message\":"
                + "\"Missing reasoning_content field in the assistant message at message index 2.\","
                + "\"type\":\"invalid_request_error\"}}";
        String msg = AiRouterClient.humanizeApiError(new RuntimeException(deepSeek400));
        assertTrue("Expected plain Chinese 400 guidance, got: " + msg,
                msg.contains("当前请求参数或附件格式不被该模型支持"));
        assertFalse("Must not leak raw HTTP 400 or English stack to user: " + msg,
                msg.contains("HTTP 400") || msg.contains("Missing reasoning_content"));
        assertFalse("Must not contain raw JSON braces", msg.contains("{") || msg.contains("}"));

        // Secret redaction + length cap (<= 120 chars detail)
        String fakeKey = "sk-" + "demo987654";
        String secret400 = "HTTP 400: {\"error\":{\"message\":\"Invalid parameter for Bearer tok_demo_987654 "
                + "and key " + fakeKey + " api_key=DEMO_SECRET_VAL "
                + "with extra diagnostic text repeated to exceed one hundred and twenty characters easily for truncation testing.\"}}";
        String redacted = AiRouterClient.humanizeApiError(new RuntimeException(secret400));
        assertFalse("Must redact sk- key", redacted.contains(fakeKey));
        assertFalse("Must redact Bearer token", redacted.contains("tok_demo_987654"));
        assertFalse("Must redact api_key value", redacted.contains("DEMO_SECRET_VAL"));
        String summaryOnly = AiRouterClient.extractConciseHttpErrorSummary(secret400, 120);
        assertFalse("Summary helper must redact sk- key", summaryOnly.contains(fakeKey));
        assertFalse("Summary helper must redact Bearer token", summaryOnly.contains("tok_demo_987654"));
        assertFalse("Summary helper must redact api_key value", summaryOnly.contains("DEMO_SECRET_VAL"));
        assertTrue("Extracted summary must be <= 120 chars, actual=" + summaryOnly.length(),
                summaryOnly.length() <= 120);
    }

    @Test
    public void turnFailureRollbackClearsDanglingToolChainAndPreservesUserPrompt() throws Exception {
        CommandCoordinator.clearSessionHistory();
        try {
            // Prior completed turn
            CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", "你好"))));
            CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                    .put("role", "model")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", "你好，有什么可以帮你？"))));

            // Current user turn recorded before entering stepGuard loop
            CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", "用后台副屏帮我查一下"))));
            int turnBaseHistoryLen = CommandCoordinator.snapshotHistory().length();
            assertEquals(3, turnBaseHistoryLen);

            // Simulate step 1 model functionCall + user functionResponse, followed by step 2 HTTP 400 before any reply
            CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                    .put("role", "model")
                    .put("parts", new JSONArray()
                            .put(new JSONObject().put("thought", true).put("text", "调用副屏"))
                            .put(new JSONObject().put("functionCall", new JSONObject()
                                    .put("id", "call_fail_1")
                                    .put("name", "bg_app_session")
                                    .put("args", new JSONObject().put("op", "open"))))));
            CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("functionResponse", new JSONObject()
                            .put("id", "call_fail_1")
                            .put("name", "bg_app_session")
                            .put("response", new JSONObject().put("output", "{\"ok\":false}"))))));
            assertEquals(5, CommandCoordinator.snapshotHistory().length());

            // Roll back on failure when !emittedAssistantReply
            CommandCoordinator.rollbackSessionHistoryTo(turnBaseHistoryLen);
            JSONArray afterRollback = CommandCoordinator.snapshotHistory();
            assertEquals(3, afterRollback.length());
            assertEquals("user", afterRollback.getJSONObject(2).getString("role"));
            assertEquals("用后台副屏帮我查一下",
                    afterRollback.getJSONObject(2).getJSONArray("parts").getJSONObject(0).getString("text"));

            // Next plain-text turn builds a completely clean request with zero dangling tool_calls
            CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", "我要怎么唤醒副屏？"))));
            JSONObject nextReq = AiRouterClient.buildOpenAiRequestBody(
                    "deepseek-reasoner", "sys", CommandCoordinator.snapshotHistory(), new JSONArray());
            JSONArray msgs = nextReq.getJSONArray("messages");
            for (int i = 0; i < msgs.length(); i++) {
                JSONObject m = msgs.getJSONObject(i);
                assertFalse("Next turn must not carry rolled-back tool_calls", m.has("tool_calls"));
                assertNotEquals("Next turn must not carry rolled-back tool message", "tool", m.optString("role"));
            }
        } finally {
            CommandCoordinator.clearSessionHistory();
        }
    }

    @Test
    public void bgAppSessionAuditUsesRealOkFlagAndReadableFailureDetails() throws Exception {
        // 1. Virtual display not activated (raw message has technical uid=2000)
        JSONObject notReady = new JSONObject()
                .put("ok", false)
                .put("virtualDisplayReady", false)
                .put("message", "当前未唤醒 uid=2000 权限共享或系统限制虚拟副屏");
        CommandCoordinator.BgToolAuditSummary s1 = CommandCoordinator.summarizeBgToolAudit("open", notReady);
        assertFalse("Must NOT mark failed bg_app_session as approved/green", s1.ok);
        assertTrue("Expected plain activation hint, got: " + s1.detail,
                s1.detail.contains("后台副屏尚未启动") && s1.detail.contains(ProductTruthRegistry.SETTINGS_BG_DISPLAY));
        assertFalse("Must not leak uid=2000 jargon to audit UI", s1.detail.contains("uid=2000"));

        // 2. Machine error code with human message
        JSONObject notFound = new JSONObject()
                .put("ok", false)
                .put("error", "app_not_found")
                .put("message", "未在本机找到应用: 某地图");
        CommandCoordinator.BgToolAuditSummary s2 = CommandCoordinator.summarizeBgToolAudit("open", notFound);
        assertFalse(s2.ok);
        assertEquals("未在本机找到应用: 某地图", s2.detail);

        // 3. Explicit readable error / hint
        JSONObject hintOnly = new JSONObject()
                .put("ok", false)
                .put("hint", "请先打开无线调试开关");
        CommandCoordinator.BgToolAuditSummary s3 = CommandCoordinator.summarizeBgToolAudit("bg_snapshot", hintOnly);
        assertFalse(s3.ok);
        assertEquals("请先打开无线调试开关", s3.detail);

        // 4. Empty failure object falls back to default activation hint
        CommandCoordinator.BgToolAuditSummary s4 = CommandCoordinator.summarizeBgToolAudit("open", new JSONObject().put("ok", false));
        assertFalse(s4.ok);
        assertTrue(s4.detail.contains("后台副屏尚未启动"));

        // 5. Real success keeps approved=true
        JSONObject okRes = new JSONObject().put("ok", true).put("package", "com.example.app");
        CommandCoordinator.BgToolAuditSummary s5 = CommandCoordinator.summarizeBgToolAudit("open", okRes);
        assertTrue(s5.ok);
        assertEquals("后台小屏幕 [open]", s5.title);
    }

    @Test
    public void usbLoopbackIsIsolatedFromPersistentLanHubUrlAndAutoClearedWhenDead() throws Exception {
        Context ctx = createInMemoryPrefsContext();
        ConfigManager.clearExoPairing(ctx);
        try {
            String lanUrl = "http://192.168.1.88:8952/api/workbench-v2";
            ConfigManager.setHubUrl(ctx, lanUrl);
            assertEquals(lanUrl, ConfigManager.getHubUrl(ctx));
            assertEquals("", ConfigManager.getEphemeralUsbHubUrl());

            // Saving 127.0.0.1 / localhost / ::1 MUST NOT overwrite persistent LAN hubUrl
            ConfigManager.setHubUrl(ctx, "http://127.0.0.1:8952/api/workbench-v2");
            assertEquals("Persistent LAN hubUrl must remain intact", lanUrl, ConfigManager.getHubUrl(ctx));
            assertEquals("http://127.0.0.1:8952/api/workbench-v2", ConfigManager.getEphemeralUsbHubUrl());

            ConfigManager.saveHubConfig(ctx, "http://localhost:8955/api/workbench-v2", "tok_lan_usb", "", "MyPC");
            assertEquals("saveHubConfig with localhost must not pollute persistent LAN hubUrl",
                    lanUrl, ConfigManager.getHubUrl(ctx));
            assertEquals("http://localhost:8955/api/workbench-v2", ConfigManager.getEphemeralUsbHubUrl());

            ConfigManager.applyConfigPatch(ctx, new JSONObject().put("hub_url", "http://[::1]:8956/api/workbench-v2"));
            assertEquals("applyConfigPatch with ::1 must not pollute persistent LAN hubUrl",
                    lanUrl, ConfigManager.getHubUrl(ctx));
            assertEquals("http://[::1]:8956/api/workbench-v2", ConfigManager.getEphemeralUsbHubUrl());

            // Legacy persisted 127.0.0.1 residue in SharedPreferences is auto-cleaned on getHubUrl()
            ConfigManager.prefs(ctx).edit().putString("hub_url", "http://127.0.0.1:8952/api/workbench-v2").apply();
            assertEquals("Legacy persisted loopback must be cleaned and return empty", "", ConfigManager.getHubUrl(ctx));
            assertEquals("SharedPreferences hub_url must be cleared", "",
                    ConfigManager.prefs(ctx).getString("hub_url", "non-empty"));

            // Dead ephemeral USB tunnel auto-clears on probe failure
            int deadPort;
            try (ServerSocket tmp = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
                deadPort = tmp.getLocalPort();
            }
            ConfigManager.setHubUrl(ctx, lanUrl);
            ConfigManager.setEphemeralUsbHubUrl("http://127.0.0.1:" + deadPort + "/api/workbench-v2");
            assertFalse(ConfigManager.getEphemeralUsbHubUrl().isEmpty());

            ExoRemoteClient.testCellularOnlyOverride = Boolean.TRUE;
            try {
                ExoRemoteClient.probeAndFetchState(ctx, false);
            } finally {
                ExoRemoteClient.testCellularOnlyOverride = null;
            }
            assertEquals("Dead ephemeral USB URL must be cleared automatically after connection failure",
                    "", ConfigManager.getEphemeralUsbHubUrl());
            assertEquals("Persistent LAN hubUrl must still survive", lanUrl, ConfigManager.getHubUrl(ctx));
        } finally {
            ConfigManager.clearExoPairing(ctx);
        }
    }

    @Test
    public void desktopFailoverRejects4xxAndCellularOfflineAndSimplifiesRawSocketErrors() {
        // 1. isRetriableByDesktopFailover strictly rejects 400/401/403/404/invalid_argument/reasoning_content
        assertFalse(CommandCoordinator.isRetriableByDesktopFailover(
                new RuntimeException("OpenAI-API HTTP 400: Missing reasoning_content field")));
        assertFalse(CommandCoordinator.isRetriableByDesktopFailover(
                new RuntimeException("HTTP 400: INVALID_ARGUMENT")));
        assertFalse(CommandCoordinator.isRetriableByDesktopFailover(
                new RuntimeException("HTTP 401: Incorrect API key provided")));
        assertFalse(CommandCoordinator.isRetriableByDesktopFailover(
                new RuntimeException("HTTP 403: PERMISSION_DENIED")));
        assertFalse(CommandCoordinator.isRetriableByDesktopFailover(
                new RuntimeException("HTTP 404: NOT_FOUND")));
        assertFalse(CommandCoordinator.isRetriableByDesktopFailover(
                new AiRouterClient.UnsupportedModalityException("image", "unsupported")));

        // Retriable transport / rate limit / 5xx errors return true
        assertTrue(CommandCoordinator.isRetriableByDesktopFailover(new SocketTimeoutException("Read timed out")));
        assertTrue(CommandCoordinator.isRetriableByDesktopFailover(new IOException("Connection reset")));
        assertTrue(CommandCoordinator.isRetriableByDesktopFailover(new RuntimeException("HTTP 429: rate limit")));
        assertTrue(CommandCoordinator.isRetriableByDesktopFailover(new RuntimeException("HTTP 502: Bad Gateway")));
        assertTrue(CommandCoordinator.isRetriableByDesktopFailover(new RuntimeException("HTTP 503: UNAVAILABLE")));

        // 2. Pure 4G cellular without USB tunnel or recent contact skips failover silently
        assertFalse("Pure 4G with LAN IP only must skip desktop failover",
                CommandCoordinator.shouldAttemptDesktopFailoverNow(
                        true, "", "http://192.168.1.20:8952/api/workbench-v2", false, false));
        assertFalse("Confirmed offline desktop must skip desktop failover",
                CommandCoordinator.shouldAttemptDesktopFailoverNow(
                        false, "", "http://192.168.1.20:8952/api/workbench-v2", false, true));
        assertTrue("Pure 4G with active ephemeral USB tunnel may attempt failover",
                CommandCoordinator.shouldAttemptDesktopFailoverNow(
                        true, "http://127.0.0.1:8952/api/workbench-v2", "", false, false));
        assertTrue("Wi-Fi LAN online desktop may attempt failover",
                CommandCoordinator.shouldAttemptDesktopFailoverNow(
                        false, "", "http://192.168.1.20:8952/api/workbench-v2", false, false));

        // 3. simplifyFailoverReason strips raw English socket / 127.0.0.1 / ECONNREFUSED exceptions
        String[] rawErrors = {
                "Failed to connect to /127.0.0.1:8952",
                "电脑工作台连接失败: failed to connect to /127.0.0.1 (port 8952) from /127.0.0.1: connect failed: ECONNREFUSED",
                "java.net.SocketTimeoutException: Read timed out",
                "java.net.ConnectException: Network is unreachable"
        };
        for (String raw : rawErrors) {
            String plain = CommandCoordinator.simplifyFailoverReason(raw);
            String low = plain.toLowerCase(Locale.ROOT);
            assertFalse("Must not leak raw Failed to connect: " + plain, low.contains("failed to connect"));
            assertFalse("Must not leak 127.0.0.1: " + plain, low.contains("127.0.0.1"));
            assertFalse("Must not leak ECONNREFUSED: " + plain, low.contains("econnrefused"));
            assertFalse("Must not leak java.net: " + plain, low.contains("java.net"));
        }
    }

    @Test
    public void offlineSelfExplainGuideMatchesBgScreenWakeupAndAppendsToErrorNotice() {
        String[] queries = {
                "副屏为什么没唤醒，我要怎么唤醒",
                "我要怎么唤醒副屏？",
                "小屏怎么激活"
        };
        for (String q : queries) {
            assertTrue("Expected guide match for: " + q, SelfExplainGuide.isSoftwareGuideQuestion(q));
            String reply = SelfExplainGuide.tryBuildOfflineGuideReply(q);
            assertNotNull("Expected offline reply for: " + q, reply);
            assertTrue("Reply must guide activation entry: " + reply,
                    reply.contains("设置") && reply.contains(ProductTruthRegistry.SETTINGS_BG_DISPLAY));
            assertTrue("Reply must include 6-digit pairing step: " + reply,
                    reply.contains("前往无线调试并点出 6 位码"));
            assertFalse("Reply must not contain exclamation marks", reply.contains("!") || reply.contains("！"));
        }

        // Error notice combines human error + zero-traffic offline guide when user asked a software guide question
        String guide = SelfExplainGuide.tryBuildOfflineGuideReply("我要怎么唤醒副屏？");
        String notice = CommandCoordinator.buildErrorNoticeWithOfflineGuide(
                "网络连接超时或无法连上模型服务器，请检查手机网络或代理设置后重试。", "", guide);
        assertTrue(notice.contains("网络连接超时"));
        assertTrue(notice.contains("本机离线操作指引"));
        assertTrue(notice.contains("前往无线调试并点出 6 位码"));

        // Non-guide prompt must not get an offline guide appended
        assertNull(SelfExplainGuide.tryBuildOfflineGuideReply("今天天气怎么样"));
        String plainNotice = CommandCoordinator.buildErrorNoticeWithOfflineGuide("请求失败", "", null);
        assertFalse(plainNotice.contains("本机离线操作指引"));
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
