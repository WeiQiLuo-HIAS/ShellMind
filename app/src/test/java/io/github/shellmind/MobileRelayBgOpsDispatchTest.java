package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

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
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * 统一加密通道 mobileRelay（RemoteRelayCommandPoller / ExoE2eeStreamClient）
 * 全量 bg_* / mobile_* / mobile_op 后台副屏操控指令分发、参数透传、截图回执与红线安全单测。
 */
public class MobileRelayBgOpsDispatchTest {

    private static final byte[] FIXED_KEY_32 = createKey32();
    private static final String FIXED_KEY_B64 = Base64.getEncoder().encodeToString(FIXED_KEY_32);
    private static final String FIXED_KEY_ID = "7d2b5e91";
    private static final SecureRandom RNG = new SecureRandom();

    private static byte[] createKey32() {
        byte[] b = new byte[32];
        for (int i = 0; i < 32; i++) b[i] = (byte) (0x51 + i);
        return b;
    }

    @After
    public void tearDown() {
        RemoteRelayCommandPoller.resetMobileOpInvokerForTest();
        RemoteRelayCommandPoller.stopQuietly();
        ShellMindAccessibilityService.setLastScreenSensitiveForTest(false);
        AutoStealthGuard.syncManualStealthOverride(false);
    }

    // 1. 全量动作别名规范化与通用封装解析校验
    @Test
    public void allBgAndMobileAliasNormalizeToCanonicalBgOps() throws Exception {
        String[][] cases = {
                {"bg_catalog", "bg_catalog"},
                {"mobile_catalog", "bg_catalog"},
                {"mobile_bg_catalog", "bg_catalog"},
                {"bg_open", "bg_open"},
                {"mobile_open", "bg_open"},
                {"mobile_bg_open", "bg_open"},
                {"bg_search", "bg_search"},
                {"mobile_search", "bg_search"},
                {"mobile_bg_search", "bg_search"},
                {"bg_snapshot", "bg_snapshot"},
                {"mobile_snapshot", "bg_snapshot"},
                {"mobile_bg_snapshot", "bg_snapshot"},
                {"bg_scroll_collect", "bg_scroll_collect"},
                {"mobile_scroll_collect", "bg_scroll_collect"},
                {"mobile_bg_scroll_collect", "bg_scroll_collect"},
                {"bg_action", "bg_act_batch"},
                {"bg_act_batch", "bg_act_batch"},
                {"mobile_act", "bg_act_batch"},
                {"mobile_bg_act_batch", "bg_act_batch"},
                {"bg_close", "bg_close"},
                {"mobile_close", "bg_close"},
                {"mobile_bg_close", "bg_close"},
                {"bg_recipe", "bg_recipe"},
                {"mobile_recipe", "bg_recipe"},
                {"mobile_bg_recipe", "bg_recipe"},
                {"bg_handoff_human", "bg_handoff_human"},
                {"mobile_handoff", "bg_handoff_human"}
        };
        for (String[] pair : cases) {
            assertEquals("RemoteRelayCommandPoller alias mismatch: " + pair[0],
                    pair[1], RemoteRelayCommandPoller.normalizeBgMobileOp(pair[0]));
            assertTrue("isMobileBgDispatchType must accept: " + pair[0],
                    RemoteRelayCommandPoller.isMobileBgDispatchType(pair[0]));
            assertEquals("BgVirtualDisplayManager alias mismatch: " + pair[0],
                    pair[1], BgVirtualDisplayManager.normalizeOp(pair[0]));
        }

        assertTrue(RemoteRelayCommandPoller.isMobileBgDispatchType("mobile_op"));
        assertTrue(RemoteRelayCommandPoller.isMobileBgDispatchType("background_task"));
        assertTrue(RemoteRelayCommandPoller.isMobileBgDispatchType("mobile_action"));
        assertFalse(RemoteRelayCommandPoller.isMobileBgDispatchType("unknown_xyz"));

        // bg_recipe / mobile_recipe 携带业务参数 action=save 时，绝不能被误覆写为 save
        JSONObject recipePayload = new JSONObject().put("action", "save").put("app", "天气");
        assertEquals("bg_recipe",
                RemoteRelayCommandPoller.resolveMobileOpFromCommand("bg_recipe", recipePayload));
        assertEquals("bg_recipe",
                RemoteRelayCommandPoller.resolveMobileOpFromCommand("mobile_recipe", recipePayload));
        assertEquals("bg_recipe",
                RemoteRelayCommandPoller.resolveMobileOpFromCommand("mobile_op",
                        new JSONObject().put("op", "mobile_recipe").put("action", "list")));
    }

    // 2. 分发全部 bg_* / mobile_* / mobile_op 指令：验证动作规范化、参数完整透传（含天气检索）与摘要/结构化/截图回执
    @Test
    public void dispatchAndroidCommandRoutesAllBgOpsPreservesAllArgsAndReturnsSummaryAndScreenshot() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_relay_bg_ops").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            final List<String> observedOps = new ArrayList<>();
            final List<JSONObject> observedArgs = new ArrayList<>();
            final String fakeShotB64 = Base64.getEncoder().encodeToString("weather-jpeg-bytes".getBytes(StandardCharsets.UTF_8));

            RemoteRelayCommandPoller.setMobileOpInvokerForTest((app, normalizedOp, args) -> {
                observedOps.add(normalizedOp);
                observedArgs.add(args);
                JSONObject res = new JSONObject();
                try {
                    res.put("ok", true);
                    res.put("guardState", "normal");
                    res.put("displayId", 7);
                    String pkg = args.optString("packageName", args.optString("app", "com.example.weather"));
                    res.put("packageName", pkg);
                    if ("bg_search".equals(normalizedOp)) {
                        res.put("query", args.optString("query", ""));
                        res.put("pageDigest", new JSONArray()
                                .put("杭州 24°C 多云转晴 [360,210]")
                                .put("明天 18°C~26°C 东南风2级 [360,320]"));
                        res.put("nodes", new JSONArray()
                                .put(new JSONObject().put("text", "杭州 24°C 多云转晴").put("cx", 360).put("cy", 210)));
                    } else if ("bg_open".equals(normalizedOp)) {
                        res.put("pageDigest", new JSONArray().put("天气首页 [360,120]"));
                    } else if ("bg_snapshot".equals(normalizedOp)) {
                        res.put("ocrText", "当前实时温度 24°C 空气质量优");
                        res.put("nodes", new JSONArray().put(new JSONObject().put("text", "24°C")));
                    } else if ("bg_catalog".equals(normalizedOp)) {
                        res.put("savedRecipes", new JSONArray().put(new JSONObject().put("id", "r1").put("displayName", "天气")));
                        res.put("installedApps", new JSONArray().put(new JSONObject().put("app", "天气").put("packageName", "com.example.weather")));
                    } else if ("bg_scroll_collect".equals(normalizedOp)) {
                        res.put("pagesScanned", 3);
                        res.put("uniqueLinesCount", 2);
                        res.put("items", new JSONArray().put("周一 25°C 晴").put("周二 22°C 小雨"));
                        res.put("collectedText", "周一 25°C 晴\n周二 22°C 小雨");
                    } else if ("bg_act_batch".equals(normalizedOp)) {
                        res.put("totalSteps", 2);
                        res.put("succeededSteps", 2);
                        res.put("log", "Step 1 [click_text]: OK\nStep 2 [wait]: OK");
                    } else if ("bg_recipe".equals(normalizedOp)) {
                        res.put("recipe", new JSONObject().put("displayName", "天气").put("pkg", "com.example.weather"));
                    } else if ("bg_close".equals(normalizedOp)) {
                        res.put("displayId", -1);
                    }
                    if (args.optBoolean("includeScreenshot", false)) {
                        // 故意同时塞两份重复字段，验证 normalizeMobileOpOutcome 会规范为唯一 imageJpegB64
                        res.put("imageJpegB64", fakeShotB64);
                        res.put("screenshotJpegB64", fakeShotB64);
                    }
                } catch (Throwable ignored) {}
                return res;
            });

            // 2a. bg_search 天气检索 + includeScreenshot=true + 全部参数透传
            RemoteRelayCommandPoller.ExecutionOutcome searchOut = RemoteRelayCommandPoller.dispatchAndroidCommand(
                    ctx,
                    new RemoteRelayCommandPoller.RelayCommand(
                            "c-weather-search", "bg_search",
                            new JSONObject()
                                    .put("app", "天气")
                                    .put("packageName", "com.example.weather")
                                    .put("query", "杭州明天天气")
                                    .put("goal", "查询杭州明天温度和降雨")
                                    .put("includeScreenshot", true),
                            "2026-12-30T10:00:00Z"));
            assertTrue(searchOut.ok);
            assertEquals("bg_search", observedOps.get(0));
            assertEquals("天气", observedArgs.get(0).getString("app"));
            assertEquals("com.example.weather", observedArgs.get(0).getString("packageName"));
            assertEquals("杭州明天天气", observedArgs.get(0).getString("query"));
            assertEquals("查询杭州明天温度和降雨", observedArgs.get(0).getString("goal"));
            assertTrue(observedArgs.get(0).getBoolean("includeScreenshot"));
            assertTrue("Summary must contain weather digest text",
                    searchOut.result.getString("summary").contains("杭州 24°C 多云转晴"));
            assertEquals(2, searchOut.result.getJSONArray("pageDigest").length());
            assertEquals(fakeShotB64, searchOut.result.getString("imageJpegB64"));
            assertTrue(searchOut.result.getBoolean("screenshotAttached"));
            assertFalse("Duplicate screenshotJpegB64 must be deduplicated in relay result",
                    searchOut.result.has("screenshotJpegB64"));

            // 2b. mobile_search 仅传 goal 不传 query -> 保留 goal 且自动补齐 query
            RemoteRelayCommandPoller.ExecutionOutcome goalOnlyOut = RemoteRelayCommandPoller.dispatchAndroidCommand(
                    ctx,
                    new RemoteRelayCommandPoller.RelayCommand(
                            "c-weather-goal", "mobile_search",
                            new JSONObject().put("app", "天气").put("goal", "北京后天天气"),
                            "2026-12-30T10:00:01Z"));
            assertTrue(goalOnlyOut.ok);
            assertEquals("bg_search", observedOps.get(1));
            assertEquals("北京后天天气", observedArgs.get(1).getString("goal"));
            assertEquals("北京后天天气", observedArgs.get(1).getString("query"));

            // 2c. mobile_open + includeScreenshot=true
            RemoteRelayCommandPoller.ExecutionOutcome openOut = RemoteRelayCommandPoller.dispatchAndroidCommand(
                    ctx,
                    new RemoteRelayCommandPoller.RelayCommand(
                            "c-open", "mobile_open",
                            new JSONObject().put("app", "天气").put("packageName", "com.example.weather").put("includeScreenshot", true),
                            "2026-12-30T10:00:02Z"));
            assertTrue(openOut.ok);
            assertEquals("bg_open", observedOps.get(2));
            assertEquals(fakeShotB64, openOut.result.getString("imageJpegB64"));
            assertTrue(openOut.result.getString("summary").contains("天气首页"));

            // 2d. bg_snapshot + includeScreenshot=true
            RemoteRelayCommandPoller.ExecutionOutcome snapOut = RemoteRelayCommandPoller.dispatchAndroidCommand(
                    ctx,
                    new RemoteRelayCommandPoller.RelayCommand(
                            "c-snap", "bg_snapshot",
                            new JSONObject().put("app", "天气").put("includeScreenshot", true),
                            "2026-12-30T10:00:03Z"));
            assertTrue(snapOut.ok);
            assertEquals("bg_snapshot", observedOps.get(3));
            assertTrue(snapOut.result.getString("summary").contains("实时温度 24°C"));
            assertEquals(fakeShotB64, snapOut.result.getString("imageJpegB64"));

            // 2e. mobile_catalog
            RemoteRelayCommandPoller.ExecutionOutcome catOut = RemoteRelayCommandPoller.dispatchAndroidCommand(
                    ctx,
                    new RemoteRelayCommandPoller.RelayCommand(
                            "c-cat", "mobile_catalog",
                            new JSONObject().put("query", "天气").put("limit", 15),
                            "2026-12-30T10:00:04Z"));
            assertTrue(catOut.ok);
            assertEquals("bg_catalog", observedOps.get(4));
            assertEquals("天气", observedArgs.get(4).getString("query"));
            assertEquals(15, observedArgs.get(4).getInt("limit"));
            assertEquals(1, catOut.result.getJSONArray("installedApps").length());
            assertTrue(catOut.result.getString("summary").contains("天气"));

            // 2f. mobile_scroll_collect（含 maxPages、stopKeywords、includeScreenshot）
            RemoteRelayCommandPoller.ExecutionOutcome scrollOut = RemoteRelayCommandPoller.dispatchAndroidCommand(
                    ctx,
                    new RemoteRelayCommandPoller.RelayCommand(
                            "c-scroll", "mobile_scroll_collect",
                            new JSONObject()
                                    .put("app", "天气")
                                    .put("query", "未来7天预报")
                                    .put("maxPages", 4)
                                    .put("includeScreenshot", true),
                            "2026-12-30T10:00:05Z"));
            assertTrue(scrollOut.ok);
            assertEquals("bg_scroll_collect", observedOps.get(5));
            assertEquals(4, observedArgs.get(5).getInt("maxPages"));
            assertEquals("未来7天预报", observedArgs.get(5).getString("query"));
            assertTrue(scrollOut.result.getString("summary").contains("周一 25°C 晴"));
            assertEquals(fakeShotB64, scrollOut.result.getString("imageJpegB64"));

            // 2g. bg_action / mobile_act（透传 steps 数组）
            JSONArray steps = new JSONArray()
                    .put(new JSONObject().put("op", "click_text").put("target", "未来7天"))
                    .put(new JSONObject().put("op", "wait").put("ms", 300));
            RemoteRelayCommandPoller.ExecutionOutcome actOut = RemoteRelayCommandPoller.dispatchAndroidCommand(
                    ctx,
                    new RemoteRelayCommandPoller.RelayCommand(
                            "c-act", "mobile_act",
                            new JSONObject().put("app", "天气").put("steps", steps),
                            "2026-12-30T10:00:06Z"));
            assertTrue(actOut.ok);
            assertEquals("bg_act_batch", observedOps.get(6));
            assertEquals(2, observedArgs.get(6).getJSONArray("steps").length());
            assertEquals("未来7天", observedArgs.get(6).getJSONArray("steps").getJSONObject(0).getString("target"));

            // 2h. mobile_recipe（保留 action=save 与 recipe 对象）
            RemoteRelayCommandPoller.ExecutionOutcome recipeOut = RemoteRelayCommandPoller.dispatchAndroidCommand(
                    ctx,
                    new RemoteRelayCommandPoller.RelayCommand(
                            "c-recipe", "mobile_recipe",
                            new JSONObject()
                                    .put("action", "save")
                                    .put("app", "天气")
                                    .put("recipe", new JSONObject().put("pkg", "com.example.weather")),
                            "2026-12-30T10:00:07Z"));
            assertTrue(recipeOut.ok);
            assertEquals("bg_recipe", observedOps.get(7));
            assertEquals("save", observedArgs.get(7).getString("action"));
            assertNotNull(observedArgs.get(7).optJSONObject("recipe"));

            // 2i. mobile_close
            RemoteRelayCommandPoller.ExecutionOutcome closeOut = RemoteRelayCommandPoller.dispatchAndroidCommand(
                    ctx,
                    new RemoteRelayCommandPoller.RelayCommand("c-close", "mobile_close", new JSONObject(), "2026-12-30T10:00:08Z"));
            assertTrue(closeOut.ok);
            assertEquals("bg_close", observedOps.get(8));
            assertEquals("后台副屏已关闭", closeOut.result.getString("summary"));

            // 2j. mobile_op 通用封装：顶层参数 + 嵌套 args 完整合并透传，且缺 op 时诚实报错
            RemoteRelayCommandPoller.ExecutionOutcome genericOpOut = RemoteRelayCommandPoller.dispatchAndroidCommand(
                    ctx,
                    new RemoteRelayCommandPoller.RelayCommand(
                            "c-generic-op", "mobile_op",
                            new JSONObject()
                                    .put("op", "mobile_search")
                                    .put("app", "天气")
                                    .put("includeScreenshot", true)
                                    .put("args", new JSONObject()
                                            .put("query", "上海周末天气")
                                            .put("goal", "查上海周末是否下雨")
                                            .put("maxPages", 3)
                                            .put("packageName", "com.example.weather")),
                            "2026-12-30T10:00:09Z"));
            assertTrue(genericOpOut.ok);
            assertEquals("bg_search", observedOps.get(9));
            JSONObject mergedGeneric = observedArgs.get(9);
            assertEquals("天气", mergedGeneric.getString("app"));
            assertEquals("上海周末天气", mergedGeneric.getString("query"));
            assertEquals("查上海周末是否下雨", mergedGeneric.getString("goal"));
            assertEquals(3, mergedGeneric.getInt("maxPages"));
            assertEquals("com.example.weather", mergedGeneric.getString("packageName"));
            assertTrue(mergedGeneric.getBoolean("includeScreenshot"));
            assertEquals(fakeShotB64, genericOpOut.result.getString("imageJpegB64"));

            RemoteRelayCommandPoller.ExecutionOutcome missingOpOut = RemoteRelayCommandPoller.dispatchAndroidCommand(
                    ctx,
                    new RemoteRelayCommandPoller.RelayCommand("c-missing-op", "mobile_op", new JSONObject(), "2026-12-30T10:00:10Z"));
            assertFalse(missingOpOut.ok);
            assertEquals("missing_mobile_op", missingOpOut.error);
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 3. 端到端通过全双工加密实时流 ExoE2eeStreamClient 接收 bg_search / mobile_op 并回传加密结果（含天气截图与安全守卫）
    @Test
    public void e2eeStreamClientExecutesBgSearchAndMobileOpEndToEndWithSafetyGuard() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_ws_bg_relay").toFile();
        final List<JSONObject> serverObserved = new CopyOnWriteArrayList<>();
        final CountDownLatch gotSixFrames = new CountDownLatch(6); // 3 ack + 3 result
        final AtomicInteger invokerHits = new AtomicInteger(0);
        final String shotB64 = Base64.getEncoder().encodeToString("ws-weather-shot".getBytes(StandardCharsets.UTF_8));

        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ConfigManager.setPrivacyBlacklist(ctx, Collections.singleton("com.bank.secret"));

            RemoteRelayCommandPoller.setMobileOpInvokerForTest((app, normalizedOp, args) -> {
                invokerHits.incrementAndGet();
                JSONObject res = new JSONObject();
                try {
                    res.put("ok", true);
                    res.put("guardState", "normal");
                    res.put("packageName", args.optString("packageName", "com.example.weather"));
                    if ("bg_search".equals(normalizedOp)) {
                        res.put("query", args.optString("query", ""));
                        res.put("pageDigest", new JSONArray().put("深圳 27°C 晴 [300,200]"));
                        if (args.optBoolean("includeScreenshot", false)) {
                            res.put("imageJpegB64", shotB64);
                        }
                    } else if ("bg_catalog".equals(normalizedOp)) {
                        res.put("installedApps", new JSONArray()
                                .put(new JSONObject().put("app", "天气").put("packageName", "com.example.weather")));
                        res.put("savedRecipes", new JSONArray());
                    }
                } catch (Throwable ignored) {}
                return res;
            });

            Thread srv = new Thread(() -> {
                try (Socket sock = ss.accept()) {
                    sock.setSoTimeout(5000);
                    BufferedInputStream in = new BufferedInputStream(sock.getInputStream());
                    OutputStream out = sock.getOutputStream();
                    ServerHandshakeCtx hs = acceptWsAndHello(in, out);

                    // 1) 直接发 bg_search 天气查询 + includeScreenshot=true
                    sendServerEncrypted(out, hs, 1L, new JSONObject()
                            .put("type", "relay.command")
                            .put("commandId", "ws-bg-weather-1")
                            .put("commandType", "bg_search")
                            .put("payload", new JSONObject()
                                    .put("app", "天气")
                                    .put("query", "深圳明天天气")
                                    .put("includeScreenshot", true)));

                    // 2) 发通用封装 mobile_op -> mobile_catalog
                    sendServerEncrypted(out, hs, 2L, new JSONObject()
                            .put("type", "relay.command")
                            .put("commandId", "ws-mobile-op-2")
                            .put("commandType", "mobile_op")
                            .put("payload", new JSONObject()
                                    .put("op", "mobile_catalog")
                                    .put("params", new JSONObject().put("query", "天气"))));

                    // 3) 嵌套 args 中藏隐私黑名单包名 -> 必须由安全守卫在执行前直接拦截！
                    sendServerEncrypted(out, hs, 3L, new JSONObject()
                            .put("type", "relay.command")
                            .put("commandId", "ws-blocked-bank-3")
                            .put("commandType", "mobile_op")
                            .put("payload", new JSONObject()
                                    .put("op", "bg_open")
                                    .put("args", new JSONObject().put("packageName", "com.bank.secret"))));

                    while (serverObserved.size() < 6) {
                        ExoE2eeStreamClient.WsFrame f = ExoE2eeStreamClient.readSingleWsFrame(in, 1024 * 1024);
                        if (f == null || f.opcode == ExoE2eeStreamClient.OPCODE_CLOSE) break;
                        if (f.opcode != ExoE2eeStreamClient.OPCODE_TEXT) continue;
                        JSONObject env = new JSONObject(new String(f.payload, StandardCharsets.UTF_8));
                        JSONObject plain = ExoE2eeStreamClient.decryptStreamEnvelope(
                                hs.keys.c2sKey, ExoE2eeStreamClient.DIR_C2S, hs.deviceId, env);
                        if ("relay.ack".equals(plain.optString("type")) || "relay.result".equals(plain.optString("type"))) {
                            serverObserved.add(plain);
                            gotSixFrames.countDown();
                        }
                    }
                    Thread.sleep(150L);
                } catch (Throwable ignored) {}
            }, "sm-test-ws-bg-ops-srv");
            srv.setDaemon(true);
            srv.start();

            ExoE2eeStreamClient.Config cfg = ExoE2eeStreamClient.Config.builder()
                    .baseUrl("http://127.0.0.1:" + port)
                    .deviceId("shellmind-ws-bg-dev")
                    .keyId(FIXED_KEY_ID)
                    .e2eeKeyB64(FIXED_KEY_B64)
                    .autoReconnect(false)
                    .build();

            ExoE2eeStreamClient client = new ExoE2eeStreamClient(
                    cfg,
                    new ExoE2eeStreamClient.StreamListener() {},
                    cmd -> RemoteRelayCommandPoller.dispatchAndroidCommand(ctx, cmd),
                    () -> true,
                    ms -> {});
            client.start();
            try {
                assertTrue("All 3 relay.ack and 3 relay.result frames must arrive",
                        gotSixFrames.await(5, TimeUnit.SECONDS));

                JSONObject weatherRes = findFrame(serverObserved, "relay.result", "ws-bg-weather-1");
                assertNotNull(weatherRes);
                assertTrue(weatherRes.getBoolean("ok"));
                JSONObject wBody = weatherRes.getJSONObject("result");
                assertEquals("bg_search", wBody.getString("op"));
                assertEquals("深圳明天天气", wBody.getString("query"));
                assertTrue(wBody.getString("summary").contains("深圳 27°C 晴"));
                assertEquals(shotB64, wBody.getString("imageJpegB64"));

                JSONObject catRes = findFrame(serverObserved, "relay.result", "ws-mobile-op-2");
                assertNotNull(catRes);
                assertTrue(catRes.getBoolean("ok"));
                JSONObject cBody = catRes.getJSONObject("result");
                assertEquals("bg_catalog", cBody.getString("op"));
                assertEquals(1, cBody.getJSONArray("installedApps").length());
                assertTrue(cBody.getString("summary").contains("天气"));

                JSONObject bankRes = findFrame(serverObserved, "relay.result", "ws-blocked-bank-3");
                assertNotNull(bankRes);
                assertFalse("Blacklisted package inside nested args must be blocked", bankRes.getBoolean("ok"));
                assertTrue(bankRes.optBoolean("blockedBySafetyGuard", false));
                assertFalse(bankRes.has("result"));

                assertEquals("Blocked bank op must never invoke BgVirtualDisplayManager", 2, invokerHits.get());
            } finally {
                client.close();
            }
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 4. 端到端通过 HTTP 长轮询 RemoteRelayCommandPoller 拉取并分发 bg_open / bg_search / bg_snapshot / bg_catalog / mobile_op
    @Test
    public void httpRelayPollerDispatchesAllBgOpsAndReportsStructuredSummaryAndScreenshot() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_http_bg_relay").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            final List<JSONObject> acks = new CopyOnWriteArrayList<>();
            final List<JSONObject> results = new CopyOnWriteArrayList<>();
            final String shotB64 = Base64.getEncoder().encodeToString("http-weather-shot".getBytes(StandardCharsets.UTF_8));

            RemoteRelayCommandPoller.setMobileOpInvokerForTest((app, normalizedOp, args) -> {
                JSONObject res = new JSONObject();
                try {
                    res.put("ok", true);
                    res.put("guardState", "normal");
                    res.put("packageName", args.optString("packageName", "com.example.weather"));
                    if ("bg_open".equals(normalizedOp)) {
                        res.put("pageDigest", new JSONArray().put("天气主界面 [360,180]"));
                    } else if ("bg_search".equals(normalizedOp)) {
                        res.put("query", args.optString("query", ""));
                        res.put("pageDigest", new JSONArray().put("南京 21°C 多云 [360,240]"));
                    } else if ("bg_snapshot".equals(normalizedOp)) {
                        res.put("ocrText", "湿度 55% 空气良");
                    } else if ("bg_catalog".equals(normalizedOp)) {
                        res.put("installedApps", new JSONArray()
                                .put(new JSONObject().put("app", "天气").put("packageName", "com.example.weather")));
                        res.put("savedRecipes", new JSONArray());
                    }
                    if (args.optBoolean("includeScreenshot", false)) {
                        res.put("imageJpegB64", shotB64);
                    }
                } catch (Throwable ignored) {}
                return res;
            });

            RemoteRelayCommandPoller poller = new RemoteRelayCommandPoller(
                    new RemoteRelayCommandPoller.RuntimeConditionProvider() {
                        @Override public boolean isPairedAndEnabled() { return true; }
                        @Override public boolean isNetworkAvailable() { return true; }
                        @Override public String getDeviceId() { return "shellmind-http-bg-dev"; }
                    },
                    new RemoteRelayCommandPoller.RelayTransport() {
                        @Override
                        public ExoRemoteClient.EngineJsonResponse pull(String deviceId, int waitMs) {
                            JSONArray cmds = new JSONArray();
                            try {
                                cmds.put(new JSONObject()
                                        .put("commandId", "http-open-1")
                                        .put("commandType", "bg_open")
                                        .put("payload", new JSONObject().put("app", "天气")));
                                cmds.put(new JSONObject()
                                        .put("commandId", "http-search-2")
                                        .put("commandType", "bg_search")
                                        .put("payload", new JSONObject()
                                                .put("app", "天气")
                                                .put("query", "南京明天天气")
                                                .put("includeScreenshot", true)));
                                cmds.put(new JSONObject()
                                        .put("commandId", "http-snap-3")
                                        .put("commandType", "bg_snapshot")
                                        .put("payload", new JSONObject().put("includeScreenshot", true)));
                                cmds.put(new JSONObject()
                                        .put("commandId", "http-cat-4")
                                        .put("commandType", "bg_catalog")
                                        .put("payload", new JSONObject().put("query", "天气")));
                                cmds.put(new JSONObject()
                                        .put("commandId", "http-mobop-5")
                                        .put("commandType", "mobile_op")
                                        .put("payload", new JSONObject()
                                                .put("op", "mobile_search")
                                                .put("app", "天气")
                                                .put("goal", "南京后天天气")
                                                .put("includeScreenshot", true)));
                            } catch (Throwable ignored) {}
                            JSONObject data = new JSONObject();
                            try { data.put("ok", true).put("commands", cmds); } catch (Throwable ignored) {}
                            return new ExoRemoteClient.EngineJsonResponse(true, 200, data, "REMOTE", "frp", true, "");
                        }

                        @Override
                        public ExoRemoteClient.EngineJsonResponse ackCommand(JSONObject ackBody) {
                            acks.add(ackBody);
                            return new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(), "REMOTE", "frp", true, "");
                        }

                        @Override
                        public ExoRemoteClient.EngineJsonResponse reportResult(JSONObject resultBody) {
                            results.add(resultBody);
                            return new ExoRemoteClient.EngineJsonResponse(true, 200, new JSONObject(), "REMOTE", "frp", true, "");
                        }
                    },
                    cmd -> RemoteRelayCommandPoller.dispatchAndroidCommand(ctx, cmd),
                    ms -> {},
                    25_000);

            assertTrue(poller.pollAndProcessOnce());
            assertEquals(5, acks.size());
            assertEquals(5, results.size());

            JSONObject searchRes = findByCommandId(results, "http-search-2");
            assertNotNull(searchRes);
            assertTrue(searchRes.getBoolean("ok"));
            assertEquals("南京明天天气", searchRes.getJSONObject("result").getString("query"));
            assertTrue(searchRes.getJSONObject("result").getString("summary").contains("南京 21°C 多云"));
            assertEquals(shotB64, searchRes.getJSONObject("result").getString("imageJpegB64"));

            JSONObject snapRes = findByCommandId(results, "http-snap-3");
            assertNotNull(snapRes);
            assertTrue(snapRes.getBoolean("ok"));
            assertTrue(snapRes.getJSONObject("result").getString("summary").contains("湿度 55%"));
            assertEquals(shotB64, snapRes.getJSONObject("result").getString("imageJpegB64"));

            JSONObject mobOpRes = findByCommandId(results, "http-mobop-5");
            assertNotNull(mobOpRes);
            assertTrue(mobOpRes.getBoolean("ok"));
            assertEquals("bg_search", mobOpRes.getJSONObject("result").getString("op"));
            assertEquals("南京后天天气", mobOpRes.getJSONObject("result").getString("query"));
            assertEquals(shotB64, mobOpRes.getJSONObject("result").getString("imageJpegB64"));
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    private static JSONObject findByCommandId(List<JSONObject> list, String commandId) {
        for (JSONObject o : list) {
            if (commandId.equals(o.optString("commandId", ""))) return o;
        }
        return null;
    }

    // ==================== 辅助方法 ====================

    private static JSONObject findFrame(List<JSONObject> frames, String type, String cmdId) {
        for (JSONObject f : frames) {
            if (type.equals(f.optString("type")) && cmdId.equals(f.optString("commandId"))) {
                return f;
            }
        }
        return null;
    }

    private static final class ServerHandshakeCtx {
        final String deviceId;
        final ExoE2eeStreamClient.SessionKeys keys;
        ServerHandshakeCtx(String deviceId, ExoE2eeStreamClient.SessionKeys keys) {
            this.deviceId = deviceId;
            this.keys = keys;
        }
    }

    private static ServerHandshakeCtx acceptWsAndHello(BufferedInputStream in, OutputStream out) throws Exception {
        ByteArrayOutputStream hdr = new ByteArrayOutputStream(512);
        int st = 0;
        while (true) {
            int b = in.read();
            if (b < 0) throw new IllegalStateException("eof_in_upgrade");
            hdr.write(b);
            if (st == 0 && b == '\r') st = 1;
            else if (st == 1 && b == '\n') st = 2;
            else if (st == 2 && b == '\r') st = 3;
            else if (st == 3 && b == '\n') break;
            else st = (b == '\r') ? 1 : 0;
        }
        String[] lines = new String(hdr.toByteArray(), StandardCharsets.ISO_8859_1).split("\r\n");
        Map<String, String> headers = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int idx = lines[i].indexOf(':');
            if (idx <= 0) continue;
            headers.put(lines[i].substring(0, idx).trim().toLowerCase(Locale.ROOT),
                    lines[i].substring(idx + 1).trim());
        }
        String accept = ExoE2eeStreamClient.computeWebSocketAccept(headers.getOrDefault("sec-websocket-key", ""));
        String resp = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(resp.getBytes(StandardCharsets.US_ASCII));
        out.flush();

        ExoE2eeStreamClient.WsFrame helloFrame = ExoE2eeStreamClient.readSingleWsFrame(in, 65536);
        JSONObject hello = new JSONObject(new String(helloFrame.payload, StandardCharsets.UTF_8));
        String deviceId = hello.getString("deviceId");
        String clientNonceB64 = hello.getString("clientNonceB64");
        byte[] sNonce = new byte[16];
        RNG.nextBytes(sNonce);
        String serverNonceB64 = Base64.getEncoder().encodeToString(sNonce);
        ExoE2eeStreamClient.SessionKeys keys = ExoE2eeStreamClient.deriveSessionKeys(
                FIXED_KEY_32, clientNonceB64, serverNonceB64);
        String authTagB64 = ExoE2eeStreamClient.computeServerHelloAuthTagB64(
                keys.s2cKey, clientNonceB64, serverNonceB64, deviceId);
        JSONObject helloOk = new JSONObject()
                .put("type", "hello_ok")
                .put("v", 1)
                .put("sessionId", "sess-bg-ops-1")
                .put("serverNonceB64", serverNonceB64)
                .put("authTagB64", authTagB64)
                .put("resumedCount", 0)
                .put("latestSeq", 0L);
        ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_TEXT,
                helloOk.toString().getBytes(StandardCharsets.UTF_8), false);
        return new ServerHandshakeCtx(deviceId, keys);
    }

    private static void sendServerEncrypted(OutputStream out, ServerHandshakeCtx hs, long seq, JSONObject plain) throws Exception {
        JSONObject env = ExoE2eeStreamClient.encryptStreamEnvelope(
                hs.keys.s2cKey, ExoE2eeStreamClient.DIR_S2C, seq, hs.deviceId, plain, null);
        ExoE2eeStreamClient.writeWsFrame(out, ExoE2eeStreamClient.OPCODE_TEXT,
                env.toString().getBytes(StandardCharsets.UTF_8), false);
    }

    private static Context createInMemoryContext(File filesDir, Map<String, Object> spStore) {
        SharedPreferences sp = createInMemoryPrefs(spStore);
        return new ContextWrapper(null) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return sp; }
            @Override public File getFilesDir() { return filesDir; }
            @Override public File getCacheDir() { return filesDir; }
            @Override public Object getSystemService(String name) { return null; }
            @Override public String getPackageName() { return "io.github.shellmind"; }
        };
    }

    @SuppressWarnings("unchecked")
    private static SharedPreferences createInMemoryPrefs(Map<String, Object> store) {
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},
                (proxy, method, args) -> {
                    String m = method.getName();
                    if (m.startsWith("put") && args != null && args.length == 2) {
                        if (args[1] == null) store.remove(args[0]);
                        else store.put((String) args[0], args[1]);
                        return proxy;
                    }
                    if ("remove".equals(m) && args != null && args.length == 1) {
                        store.remove(args[0]);
                        return proxy;
                    }
                    if ("clear".equals(m)) {
                        store.clear();
                        return proxy;
                    }
                    if ("commit".equals(m)) return true;
                    return null;
                });
        return (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String m = method.getName();
                    if ("edit".equals(m)) return editor;
                    if ("getAll".equals(m)) return new ConcurrentHashMap<>(store);
                    if ("contains".equals(m)) return store.containsKey(args[0]);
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
                        return v instanceof Number ? ((Number) v).intValue() : args[1];
                    }
                    if ("getLong".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof Number ? ((Number) v).longValue() : args[1];
                    }
                    if ("getFloat".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof Number ? ((Number) v).floatValue() : args[1];
                    }
                    if ("getStringSet".equals(m)) {
                        Object v = store.get(args[0]);
                        return v instanceof Set ? v : args[1];
                    }
                    return null;
                });
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursively(c);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
