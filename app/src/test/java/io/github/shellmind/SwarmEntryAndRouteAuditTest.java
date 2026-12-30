package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.io.IOException;
import java.lang.reflect.Proxy;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * W2 专项纯 JVM 审计单测：
 * 1. 首页“多找几个脑子想想 / 匿名讨论 / 发起自由议题”自然语言意图识别（正反例与隐私优先）；
 * 2. 组合扩展工具 start_multi_brain_topic 工具声明（无项目可选）、离线诚实降级与在线建群发首帖/扩展路由；
 * 3. 三大安全防线：
 *    - 指定群发帖超时或未确认绝不另建新群，原样保留 requestId；
 *    - 后端未明确支持匿名隔离（anonymousSupported != true）时严禁只贴匿名标题发真群；
 *    - 指定 preferred_models 找不到在线匹配成员时严禁静默退化为全群广播；
 * 4. 4-Tab 文案真值零漂移、温和收敛重复入口与零彩色 emoji / 零商业包名 / 零裸 AlertDialog.Builder 硬门禁。
 */
public class SwarmEntryAndRouteAuditTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Before
    public void setUp() {
        ExecutionGuard.resetForTest();
        AccessPolicyManager.clearTransientApprovals();
    }

    @After
    public void tearDown() {
        AccessPolicyManager.clearTransientApprovals();
        ExecutionGuard.resetForTest();
    }

    private static File resolveRepoRoot() {
        File[] candidates = {new File("."), new File(".."), new File("../..")};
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
        assertTrue("Expected file to exist: " + f.getAbsolutePath(), f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static int countOccurrences(String haystack, String needle) {
        int count = 0;
        int idx = 0;
        while ((idx = haystack.indexOf(needle, idx)) >= 0) {
            count++;
            idx += needle.length();
        }
        return count;
    }

    private static Context createInMemoryContext(File baseDir) {
        final Map<String, Map<String, Object>> storeByName = new ConcurrentHashMap<>();
        return new ContextWrapper(null) {
            @Override
            public Context getApplicationContext() {
                return this;
            }

            @Override
            public String getPackageName() {
                return "io.github.shellmind";
            }

            @Override
            public File getFilesDir() {
                return baseDir;
            }

            @Override
            public File getCacheDir() {
                return baseDir;
            }

            @Override
            public SharedPreferences getSharedPreferences(String name, int mode) {
                Map<String, Object> backing = storeByName.computeIfAbsent(name, k -> new ConcurrentHashMap<>());
                return (SharedPreferences) Proxy.newProxyInstance(
                        SharedPreferences.class.getClassLoader(),
                        new Class<?>[]{SharedPreferences.class},
                        (proxy, method, args) -> {
                            String m = method.getName();
                            if ("getString".equals(m)) {
                                Object v = backing.get(args[0]);
                                return v instanceof String ? v : args[1];
                            }
                            if ("getLong".equals(m)) {
                                Object v = backing.get(args[0]);
                                return v instanceof Long ? v : args[1];
                            }
                            if ("getInt".equals(m)) {
                                Object v = backing.get(args[0]);
                                return v instanceof Integer ? v : args[1];
                            }
                            if ("getBoolean".equals(m)) {
                                Object v = backing.get(args[0]);
                                return v instanceof Boolean ? v : args[1];
                            }
                            if ("contains".equals(m)) return backing.containsKey(args[0]);
                            if ("getAll".equals(m)) return new HashMap<>(backing);
                            if ("edit".equals(m)) {
                                Map<String, Object> staged = new HashMap<>();
                                Set<String> removed = new HashSet<>();
                                final boolean[] cleared = {false};
                                return Proxy.newProxyInstance(
                                        SharedPreferences.Editor.class.getClassLoader(),
                                        new Class<?>[]{SharedPreferences.Editor.class},
                                        (ep, em, ea) -> {
                                            String emName = em.getName();
                                            if ("putString".equals(emName) || "putLong".equals(emName)
                                                    || "putInt".equals(emName) || "putBoolean".equals(emName)) {
                                                if (ea[1] == null) removed.add((String) ea[0]);
                                                else staged.put((String) ea[0], ea[1]);
                                                return ep;
                                            }
                                            if ("remove".equals(emName)) {
                                                removed.add((String) ea[0]);
                                                staged.remove(ea[0]);
                                                return ep;
                                            }
                                            if ("clear".equals(emName)) {
                                                cleared[0] = true;
                                                staged.clear();
                                                return ep;
                                            }
                                            if ("commit".equals(emName) || "apply".equals(emName)) {
                                                if (cleared[0]) backing.clear();
                                                for (String k : removed) backing.remove(k);
                                                backing.putAll(staged);
                                                return "commit".equals(emName) ? Boolean.TRUE : null;
                                            }
                                            return ep;
                                        });
                            }
                            return null;
                        });
            }
        };
    }

    private static JSONObject makeParticipant(String id, String name, String hostId, boolean canSend) throws Exception {
        return new JSONObject()
                .put("id", id)
                .put("name", name)
                .put("hostId", hostId)
                .put("canSend", canSend)
                .put("active", true);
    }

    // ==================== 1. 自然语言多脑/匿名/自由议题意图识别 ====================

    @Test
    public void naturalIntentBridgeRecognizesMultiBrainDiscussionWithoutFalsePositives() {
        List<String> positives = Arrays.asList(
                "多找几个脑子想想，这个实验方案怎么改更稳",
                "叫几个AI一起讨论一下这个选题",
                "匿名讨论一下这两个方案哪个更好",
                "开个自由帖讨论下周末安排",
                "发起自由议题：怎么降低手机耗电",
                "拉几个助手匿名盲评一下这份简历",
                "多脑讨论一下要不要重构这部分",
                "帮我找几个人看看这份方案，明早给我一个建议",
                "请几个人分别看看这版"
        );
        for (String text : positives) {
            assertTrue("Expected multi-brain match: " + text,
                    NaturalIntentBridge.requestsMultiBrainDiscussion(text));

            NaturalIntentBridge.IntentAnalysis online =
                    NaturalIntentBridge.analyzeUserUtterance(text, true, Collections.emptyList());
            assertEquals(text, NaturalIntentBridge.IntentRouteHint.CROSS_DEVICE_ASSIST, online.routeHint);
            assertTrue(text, online.requiresDesktopOnline);
            assertTrue(text, online.desktopReachable);
            assertFalse("Project-free topic must not force target session selection: " + text,
                    online.requiresTargetSelection);
            assertEquals(text, LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC, online.suggestedToolName);

            NaturalIntentBridge.IntentAnalysis offline =
                    NaturalIntentBridge.analyzeUserUtterance(text, false, Collections.emptyList());
            assertFalse(text, offline.desktopReachable);
            assertEquals(text, LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC, offline.suggestedToolName);
            assertTrue(text, offline.humanFallbackNote.contains("仅手机单脑在线"));
        }

        assertTrue(NaturalIntentBridge.isAnonymousDiscussionHint("匿名讨论一下这个方案"));
        assertFalse("blind review hint must stay decoupled from anonymous",
                NaturalIntentBridge.isAnonymousDiscussionHint("找几个助手盲评一下"));
        assertTrue(NaturalIntentBridge.isBlindFirstRoundHint("找几个助手盲评一下"));
        assertTrue(NaturalIntentBridge.isBlindFirstRoundHint("请几个人分别看看这版"));
        assertFalse(NaturalIntentBridge.isAnonymousDiscussionHint("多找几个脑子想想"));
        assertFalse(NaturalIntentBridge.isBlindFirstRoundHint("多找几个脑子想想"));

        // 显式隐私约束优先，绝不路由到电脑
        NaturalIntentBridge.IntentAnalysis localOnly = NaturalIntentBridge.analyzeUserUtterance(
                "只在本地，不要联网，多找几个脑子想想这个问题", true, Collections.emptyList());
        assertTrue(localOnly.explicitLocalOnly);
        assertEquals(NaturalIntentBridge.IntentRouteHint.LOCAL_ONLY, localOnly.routeHint);
        assertFalse(localOnly.requiresDesktopOnline);
        assertEquals("", localOnly.suggestedToolName);

        // 普通问答、概念提问、群未读与群发言绝不误伤
        List<String> negatives = Arrays.asList(
                "",
                "随便聊聊",
                "今天晚饭吃什么好呢",
                "帮我看看这份方案写得怎么样",
                "帮我解释一下递归和动态规划的区别",
                "联网查一下 Codex 是什么",
                "回到群聊看看刚才未读消息",
                "我不在的时候，大家讨论了些什么",
                "在群里回复大家说我刚回来",
                "给设计群发一条消息说我离开期间请等我",
                "什么是匿名讨论？",
                "多模型讨论是什么意思"
        );
        for (String text : negatives) {
            assertFalse("Ordinary chat must NOT match multi-brain discussion: " + text,
                    NaturalIntentBridge.requestsMultiBrainDiscussion(text));
        }
    }

    // ==================== 2. 工具声明与离线/在线免项目组合链路 ====================

    @Test
    public void aiRouterExposesStartMultiBrainTopicToolSupportingProjectFreeCalls() throws Exception {
        Context ctx = createInMemoryContext(tempFolder.newFolder("w2_tools"));

        // 保留既有 4 工具契约不变
        assertEquals(4, LocalUtilityToolPack.exportOpenAiToolSchemas().length());

        // AiRouterClient 正式声明 start_multi_brain_topic（Gemini + OpenAI 均可见）
        JSONArray geminiDecls = AiRouterClient.buildToolDeclarations(ctx, false);
        JSONObject foundGemini = null;
        for (int i = 0; i < geminiDecls.length(); i++) {
            JSONObject d = geminiDecls.getJSONObject(i);
            if (LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC.equals(d.optString("name"))) {
                foundGemini = d;
                break;
            }
        }
        assertNotNull("start_multi_brain_topic must be declared in AiRouterClient", foundGemini);
        JSONObject params = foundGemini.getJSONObject("parameters");
        JSONObject props = params.getJSONObject("properties");
        assertTrue(props.has("question"));
        assertTrue(props.has("anonymous"));
        assertTrue(props.has("blind_first_round"));
        assertTrue(props.has("preferred_models"));
        assertTrue(props.has("workspace_dir"));
        assertTrue(props.has("preset"));
        JSONArray required = params.getJSONArray("required");
        assertEquals(1, required.length());
        assertEquals("question", required.getString(0));

        JSONObject oaiBody = AiRouterClient.buildOpenAiRequestBody(
                "deepseek-chat", "sys", new JSONArray(), geminiDecls);
        JSONArray oaiTools = oaiBody.getJSONArray("tools");
        boolean foundOai = false;
        for (int i = 0; i < oaiTools.length(); i++) {
            if (LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC.equals(
                    oaiTools.getJSONObject(i).getJSONObject("function").getString("name"))) {
                foundOai = true;
                break;
            }
        }
        assertTrue("start_multi_brain_topic must convert cleanly into OpenAI tool schema", foundOai);
    }

    @Test
    public void startMultiBrainTopicOfflineHonestDegradeAndOnlineProjectFreeFlow() throws Exception {
        Context ctx = createInMemoryContext(tempFolder.newFolder("w2_exec"));

        // 1. 电脑离线/未配对：经 CommandCoordinator 走诚实单脑降级，绝不编造 roomId
        String offlineRaw = CommandCoordinator.executeLocalUtilityTool(
                ctx, null, LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC,
                new JSONObject().put("question", "多找几个脑子想想新功能优先级"),
                null, null);
        JSONObject offlineJson = new JSONObject(offlineRaw);
        assertFalse(offlineJson.getBoolean("ok"));
        assertTrue(offlineJson.getBoolean("offline"));
        assertEquals("offline_single_brain", offlineJson.getString("status"));
        assertEquals("", offlineJson.getString("roomId"));
        assertEquals("", offlineJson.getString("topicId"));
        assertTrue(offlineJson.getString("message").contains("仅手机单脑在线"));
        assertTrue(offlineJson.getString("nextStepHint").contains("待讨论议题"));

        // 2. 显式仅本地隐私拦截：绝不触碰远端端口
        ExecutionGuard.ExecutionContext localTurn = ExecutionGuard.beginTurn(true);
        ExecutionGuard.bindThreadTurn(localTurn);
        try {
            AtomicInteger remoteCalls = new AtomicInteger(0);
            LocalUtilityToolPack.DesktopTransportPort failIfCalled = new LocalUtilityToolPack.DesktopTransportPort() {
                @Override
                public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                    remoteCalls.incrementAndGet();
                    throw new AssertionError("Should never touch remote port under localOnly");
                }

                @Override
                public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                    throw new AssertionError("Should never touch remote port under localOnly");
                }
            };
            String blockedRaw = CommandCoordinator.executeLocalUtilityTool(
                    ctx, null, LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC,
                    new JSONObject().put("question", "多找几个脑子想想保密方案"),
                    null, failIfCalled);
            JSONObject blockedJson = new JSONObject(blockedRaw);
            assertFalse(blockedJson.getBoolean("ok"));
            assertTrue(blockedJson.getBoolean("blockedPrivacy"));
            assertEquals(0, remoteCalls.get());
        } finally {
            ExecutionGuard.unbindThreadTurn();
            ExecutionGuard.clearTurnIfMatches(localTurn);
        }

        // 3. 在线免项目（老核心 404 兼容降级 /api/exoskeleton/mobile/room 建群 + 落盘首帖）
        final List<JSONObject> recordedPayloads = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort onlinePort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                if (LocalUtilityToolPack.ROUTE_THOUGHT.equals(route)) {
                    return LocalUtilityToolPack.TransportReply.failure(404, "legacy core without thought route");
                }
                assertEquals(LocalUtilityToolPack.ROUTE_MOBILE_ROOM, route);
                recordedPayloads.add(payload);
                String act = payload.optString("action");
                try {
                    if ("history".equals(act)) {
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("workspaceDir", "@all")
                                .put("participants", new JSONArray()
                                        .put(makeParticipant("p-codex", "Codex 主会话", "codex", true))
                                        .put(makeParticipant("p-agy", "反重力助手", "antigravity", true))));
                    }
                    if ("create_group".equals(act)) {
                        assertEquals(2, payload.getJSONArray("memberIds").length());
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("workspaceDir", "group-ab12cd34")
                                .put("group", new JSONObject()
                                        .put("id", "group-ab12cd34")
                                        .put("title", payload.getString("title"))
                                        .put("members", new JSONArray()
                                                .put(new JSONObject().put("id", "p-codex"))
                                                .put(new JSONObject().put("id", "p-agy")))));
                    }
                    if ("send".equals(act)) {
                        assertEquals("group-ab12cd34", payload.getString("workspaceDir"));
                        assertTrue(payload.getBoolean("broadcast"));
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("workspaceDir", "group-ab12cd34")
                                .put("message", new JSONObject().put("id", "room-msg-101")));
                    }
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                return LocalUtilityToolPack.TransportReply.failure(400, "unexpected action: " + act);
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                return LocalUtilityToolPack.TransportReply.failure(405, "unused");
            }
        };

        String onlineRaw = CommandCoordinator.executeLocalUtilityTool(
                ctx, null, LocalUtilityToolPack.TOOL_START_MULTI_BRAIN_TOPIC,
                new JSONObject().put("question", "多找几个脑子想想周末自驾路线怎么排"),
                null, onlinePort);
        JSONObject onlineJson = new JSONObject(onlineRaw);
        assertTrue(onlineJson.getBoolean("ok"));
        assertFalse(onlineJson.getBoolean("offline"));
        assertEquals("created_and_posted", onlineJson.getString("status"));
        assertEquals("group-ab12cd34", onlineJson.getString("roomId"));
        assertEquals("group-ab12cd34", onlineJson.getString("topicId"));
        assertEquals("room-msg-101", onlineJson.getString("firstMessageId"));
        assertTrue(onlineJson.getBoolean("projectFree"));
        assertTrue(onlineJson.getString("openEntry").contains(ProductTruthRegistry.NAV_TAB_ROOMS));
        assertEquals(3, recordedPayloads.size());

        // 4. 当房间路由返回 404 时，免项目非匿名请求兼容远端 /api/exoskeleton/surface/assemble
        final List<String> fallbackRoutes = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort surfaceOnlyPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                fallbackRoutes.add(route);
                if (LocalUtilityToolPack.ROUTE_SURFACE_ASSEMBLE.equals(route)) {
                    try {
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("topicId", "surf-topic-9")
                                .put("scopeKey", "global"));
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
                return LocalUtilityToolPack.TransportReply.failure(404, "not found");
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                return LocalUtilityToolPack.TransportReply.failure(405, "unused");
            }
        };
        LocalUtilityToolPack.MultiBrainTopicResult surfaceRes = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "发起自由议题：整理下周研究计划", false, Collections.emptyList(), "", "req_surf_01", 8000),
                surfaceOnlyPort);
        assertTrue(surfaceRes.ok);
        assertEquals("surface_assembled", surfaceRes.status);
        assertEquals("surf-topic-9", surfaceRes.topicId);
        assertEquals(LocalUtilityToolPack.ROUTE_SURFACE_ASSEMBLE, surfaceRes.routeUsed);
        assertTrue(fallbackRoutes.contains(LocalUtilityToolPack.ROUTE_SURFACE_ASSEMBLE));
    }

    // ==================== 3. 三大紧急复核硬核防线 ====================

    @Test
    public void explicitExistingRoomTimeoutOrUnconfirmedNeverCreatesNewGroupAndPreservesRequestId() throws Exception {
        final List<String> calledActions = new ArrayList<>();
        final List<String> calledRoutes = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort timeoutOnSendPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) throws IOException {
                if (LocalUtilityToolPack.ROUTE_THOUGHT.equals(route)) {
                    return LocalUtilityToolPack.TransportReply.failure(404, "legacy core");
                }
                calledRoutes.add(route);
                String act = payload.optString("action");
                calledActions.add(act);
                if ("history".equals(act)) {
                    try {
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("workspaceDir", "C:/work/project-alpha")
                                .put("participants", new JSONArray()
                                        .put(makeParticipant("p-codex", "Codex", "codex", true))));
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
                if ("send".equals(act)) {
                    throw new SocketTimeoutException("read timed out after send");
                }
                throw new AssertionError("Must NEVER fall back to create_group or another write: " + route + " " + act);
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };

        LocalUtilityToolPack.MultiBrainTopicRequest req = new LocalUtilityToolPack.MultiBrainTopicRequest(
                "把这版方案发进项目群大家一起看",
                false,
                Collections.emptyList(),
                "C:/work/project-alpha",
                "req_keep_7788",
                5000
        );
        LocalUtilityToolPack.MultiBrainTopicResult res =
                LocalUtilityToolPack.startMultiBrainTopic(req, timeoutOnSendPort);

        assertFalse(res.ok);
        assertFalse(res.offline);
        assertEquals("outcome_unknown", res.status);
        assertEquals("req_keep_7788_post", res.requestId);
        assertEquals("C:/work/project-alpha", res.roomId);
        assertTrue(res.message.contains("req_keep_7788_post"));
        assertTrue(res.message.contains("未另建新群"));
        assertTrue(res.message.contains("刷新核对"));
        assertEquals(Arrays.asList("history", "send"), calledActions);
        assertFalse(calledActions.contains("create_group"));
        assertFalse(calledRoutes.contains(LocalUtilityToolPack.ROUTE_SURFACE_ASSEMBLE));

        // 同样验证 503 非成功回包时也绝不另建新群
        final List<String> actionsOn503 = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort http503Port = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                if (LocalUtilityToolPack.ROUTE_THOUGHT.equals(route)) {
                    return LocalUtilityToolPack.TransportReply.failure(404, "legacy core");
                }
                String act = payload.optString("action");
                actionsOn503.add(act);
                if ("history".equals(act)) {
                    try {
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("workspaceDir", "group-exist-1")
                                .put("participants", new JSONArray()
                                        .put(makeParticipant("p-1", "DSH", "dsh", true))));
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
                if ("send".equals(act)) {
                    return LocalUtilityToolPack.TransportReply.failure(503, "gateway timeout");
                }
                throw new AssertionError("Must NEVER create a second group on 503: " + act);
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };
        LocalUtilityToolPack.MultiBrainTopicResult res503 = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "复核这个改动", false, Collections.emptyList(), "group-exist-1", "req_503_99", 5000),
                http503Port);
        assertFalse(res503.ok);
        assertEquals("outcome_unknown", res503.status);
        assertEquals("req_503_99_post", res503.requestId);
        assertEquals(Arrays.asList("history", "send"), actionsOn503);
    }

    @Test
    public void anonymousRequestBlockedWhenBackendLacksAnonymousIsolation() throws Exception {
        // 1. 新核心 /api/exoskeleton/thought 返回 anonymousSupported=false -> 严拒且绝不降级真群
        final List<String> thoughtBlockedCalls = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort thoughtNoAnon = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                thoughtBlockedCalls.add(route + ":" + payload.optString("action"));
                assertEquals(LocalUtilityToolPack.ROUTE_THOUGHT, route);
                try {
                    return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                            .put("ok", true)
                            .put("topicId", "th_ignored")
                            .put("anonymous", true)
                            .put("anonymousSupported", false));
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };
        LocalUtilityToolPack.MultiBrainTopicResult blockedNew = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "匿名讨论一下这份薪资方案", true, Collections.emptyList(), "", "req_anon_01", 5000),
                thoughtNoAnon);
        assertFalse(blockedNew.ok);
        assertFalse(blockedNew.offline);
        assertEquals("anonymous_unsupported", blockedNew.status);
        assertTrue(blockedNew.anonymous);
        assertTrue(blockedNew.message.contains("暂未开启匿名通道"));
        assertTrue(blockedNew.message.contains("以免暴露身份"));
        assertEquals(Collections.singletonList(LocalUtilityToolPack.ROUTE_THOUGHT + ":create"), thoughtBlockedCalls);

        // 2. 老核心 /api/exoskeleton/thought 返回 404 时，匿名请求严禁降级发往 /api/exoskeleton/mobile/room 真群
        final List<String> legacyAnonCalls = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort legacy404Backend = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                legacyAnonCalls.add(route + ":" + payload.optString("action"));
                if (LocalUtilityToolPack.ROUTE_THOUGHT.equals(route)) {
                    return LocalUtilityToolPack.TransportReply.failure(404, "not found");
                }
                throw new AssertionError("Anonymous request must NEVER fall back to legacy room: " + route);
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };
        LocalUtilityToolPack.MultiBrainTopicResult blockedLegacy = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "匿名讨论一下团队分工", true, Collections.emptyList(), "", "req_anon_legacy", 5000),
                legacy404Backend);
        assertFalse(blockedLegacy.ok);
        assertEquals("anonymous_unsupported", blockedLegacy.status);
        assertEquals(Collections.singletonList(LocalUtilityToolPack.ROUTE_THOUGHT + ":create"), legacyAnonCalls);

        // 3. 新核心明确支持匿名（anonymousSupported == true）时才放行，且 anonymous 与 blindFirstRound 完全解耦
        final List<JSONObject> anonWrites = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort anonEnabledBackend = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                assertEquals(LocalUtilityToolPack.ROUTE_THOUGHT, route);
                anonWrites.add(payload);
                assertEquals("create", payload.optString("action"));
                assertTrue(payload.optBoolean("anonymous", false));
                assertFalse("anonymous=true alone must NOT force blindFirstRound=true",
                        payload.optBoolean("blindFirstRound", true));
                try {
                    return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                            .put("ok", true)
                            .put("topicId", "topic-anon-77")
                            .put("roomId", "group-anon-77")
                            .put("title", payload.getString("title"))
                            .put("status", "open")
                            .put("anonymous", true)
                            .put("anonymousSupported", true)
                            .put("openUrl", "/thought/topic-anon-77"));
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };
        LocalUtilityToolPack.MultiBrainTopicResult allowed = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "匿名讨论一下这两个 UI 方案", true, Collections.emptyList(), "", "req_anon_02", 5000),
                anonEnabledBackend);
        assertTrue(allowed.ok);
        assertEquals("open", allowed.status);
        assertEquals("topic-anon-77", allowed.topicId);
        assertEquals("group-anon-77", allowed.roomId);
        assertEquals("/thought/topic-anon-77", allowed.openUrl);
        assertEquals(LocalUtilityToolPack.ROUTE_THOUGHT, allowed.routeUsed);
        assertEquals(1, anonWrites.size());

        // 4. 反向解耦验证：anonymous=false + blindFirstRound=true 独立透传，互不绑死
        JSONObject blindOnlyPayload = new LocalUtilityToolPack.MultiBrainTopicRequest(
                "请几个人分别看看这版", false, Collections.emptyList(), "", "req_blind_only", 5000, "", true)
                .toThoughtCreatePayload(Collections.emptyList(), false);
        assertFalse(blindOnlyPayload.getBoolean("anonymous"));
        assertTrue(blindOnlyPayload.getBoolean("blindFirstRound"));
    }

    @Test
    public void unmatchedPreferredModelsNeverSilentlyDegradeToBroadcast() throws Exception {
        // 1. 老核心降级路径：找不到匹配模型时必须阻断并列出当前在线成员，严禁建群或广播
        final AtomicInteger writeCount = new AtomicInteger(0);
        LocalUtilityToolPack.DesktopTransportPort twoHostsPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                if (LocalUtilityToolPack.ROUTE_THOUGHT.equals(route)) {
                    return LocalUtilityToolPack.TransportReply.failure(404, "legacy core");
                }
                String act = payload.optString("action");
                if ("history".equals(act)) {
                    try {
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("workspaceDir", "@all")
                                .put("participants", new JSONArray()
                                        .put(makeParticipant("p-codex", "Codex 助手", "codex", true))
                                        .put(makeParticipant("p-dsh", "DSH 工作台", "dsh", true))));
                    } catch (Exception e) {
                        throw new AssertionError(e);
                    }
                }
                writeCount.incrementAndGet();
                throw new AssertionError("Unmatched preferred_models must NEVER broadcast or create group: " + act);
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };

        LocalUtilityToolPack.MultiBrainTopicResult unmatched = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "请 Claude 和 Gemini 一起评审这段架构",
                        false,
                        Arrays.asList("claude", "gemini"),
                        "",
                        "req_model_miss",
                        5000),
                twoHostsPort);

        assertFalse(unmatched.ok);
        assertFalse(unmatched.offline);
        assertEquals("preferred_models_unmatched", unmatched.status);
        assertEquals(0, writeCount.get());
        assertEquals(2, unmatched.availableMembers.size());
        assertTrue(unmatched.message.contains("未转为全群广播"));
        assertTrue(unmatched.message.contains("Codex"));
        assertTrue(unmatched.message.contains("DSH"));

        // 2. 老核心降级路径：指定模型命中时仅定向发给匹配成员，且 send payload 中绝不带 broadcast=true
        final List<JSONObject> sendPayloads = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort targetedPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                if (LocalUtilityToolPack.ROUTE_THOUGHT.equals(route)) {
                    return LocalUtilityToolPack.TransportReply.failure(404, "legacy core");
                }
                String act = payload.optString("action");
                try {
                    if ("history".equals(act)) {
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("workspaceDir", "@all")
                                .put("participants", new JSONArray()
                                        .put(makeParticipant("p-codex", "Codex 助手", "codex", true))
                                        .put(makeParticipant("p-dsh", "DSH 工作台", "dsh", true))));
                    }
                    if ("create_group".equals(act)) {
                        JSONArray ids = payload.getJSONArray("memberIds");
                        assertEquals(1, ids.length());
                        assertEquals("p-codex", ids.getString(0));
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("workspaceDir", "group-targeted-1")
                                .put("group", new JSONObject()
                                        .put("id", "group-targeted-1")
                                        .put("title", payload.getString("title"))
                                        .put("members", new JSONArray().put(new JSONObject().put("id", "p-codex")))));
                    }
                    if ("send".equals(act)) {
                        sendPayloads.add(payload);
                        assertFalse("Targeted preferred_models send must NEVER set broadcast=true",
                                payload.optBoolean("broadcast", false));
                        JSONArray targets = payload.getJSONArray("targets");
                        assertEquals(1, targets.length());
                        assertEquals("p-codex", targets.getString(0));
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("workspaceDir", "group-targeted-1")
                                .put("message", new JSONObject().put("id", "room-msg-targeted")));
                    }
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                return LocalUtilityToolPack.TransportReply.failure(400, "unexpected");
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };

        LocalUtilityToolPack.MultiBrainTopicResult matched = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "让 Codex 看看这个设计", false, Collections.singletonList("codex"), "", "req_model_hit", 5000),
                targetedPort);
        assertTrue(matched.ok);
        assertEquals(Collections.singletonList("p-codex"), matched.invitedMemberIds);
        assertEquals(1, sendPayloads.size());
    }

    // ==================== 4. 统一议题主路由 POST /api/exoskeleton/thought 全协议单测 ====================

    @Test
    public void thoughtPrimaryRouteModelsMatchCreateAndNoSilentRunWhenRosterOmitted() throws Exception {
        // 1. 指定 preferredModels：先调 action="models" 匹配具体 { host, model, effort }，再调 action="create"
        final List<JSONObject> calls = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort thoughtPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                assertEquals(LocalUtilityToolPack.ROUTE_THOUGHT, route);
                calls.add(payload);
                String act = payload.optString("action");
                try {
                    if ("models".equals(act)) {
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("models", new JSONArray()
                                        .put(new JSONObject().put("host", "codex").put("model", "gpt-5.4").put("effort", "high").put("label", "Codex · GPT-5.4"))
                                        .put(new JSONObject().put("host", "antigravity").put("model", "gemini-2.5-pro").put("effort", "medium").put("label", "反重力 · Gemini 2.5 Pro"))));
                    }
                    if ("create".equals(act)) {
                        assertEquals("req_thought_m1", payload.getString("requestId"));
                        assertEquals("mobile_assistant", payload.getJSONObject("origin").getString("clientKind"));
                        assertTrue(payload.getBoolean("autoRun"));
                        JSONArray parts = payload.getJSONArray("participants");
                        assertEquals(1, parts.length());
                        assertEquals("codex", parts.getJSONObject(0).getString("host"));
                        assertEquals("gpt-5.4", parts.getJSONObject(0).getString("model"));
                        assertEquals("high", parts.getJSONObject(0).getString("effort"));
                        assertFalse("participants must omit perspective when user did not specify one",
                                parts.getJSONObject(0).has("perspective"));
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("topicId", "th_001")
                                .put("title", payload.getString("title"))
                                .put("status", "running")
                                .put("anonymous", false)
                                .put("anonymousSupported", true)
                                .put("participants", new JSONArray().put(new JSONObject().put("label", "Codex · GPT-5.4")))
                                .put("openUrl", "/thought/th_001"));
                    }
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                return LocalUtilityToolPack.TransportReply.failure(400, "unexpected: " + act);
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };

        LocalUtilityToolPack.MultiBrainTopicResult matched = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "请 Codex 评估一下这个方案的稳定性", false, Collections.singletonList("codex"), "", "req_thought_m1", 5000),
                thoughtPort);
        assertTrue(matched.ok);
        assertEquals("th_001", matched.topicId);
        assertEquals("/thought/th_001", matched.openUrl);
        assertEquals(LocalUtilityToolPack.ROUTE_THOUGHT, matched.routeUsed);
        assertEquals(Collections.singletonList("Codex · GPT-5.4"), matched.invitedMemberIds);
        assertEquals(2, calls.size());

        // 1b. participants 绝不把模型名/宿主名塞进 perspective，仅在明确给出视角时输出
        LocalUtilityToolPack.ThoughtModelOption sampleOpt =
                new LocalUtilityToolPack.ThoughtModelOption("codex", "gpt-5.4", "high", "Codex · GPT-5.4");
        assertFalse(sampleOpt.toParticipantJson("").has("perspective"));
        assertFalse(sampleOpt.toParticipantJson("gpt-5.4").has("perspective"));
        assertFalse(sampleOpt.toParticipantJson("codex").has("perspective"));
        assertFalse(sampleOpt.toParticipantJson("Codex · GPT-5.4").has("perspective"));
        assertEquals("安全审慎视角", sampleOpt.toParticipantJson("安全审慎视角").getString("perspective"));

        // 2. 未指定 preferredModels（缺阵容）：直接 action="create"，不传 participants，autoRun=false（后端先开帖、不暗中调模型）
        final List<JSONObject> openOnlyCalls = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort openOnlyPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                assertEquals(LocalUtilityToolPack.ROUTE_THOUGHT, route);
                openOnlyCalls.add(payload);
                assertEquals("create", payload.optString("action"));
                assertFalse("Missing roster must keep autoRun=false", payload.optBoolean("autoRun", true));
                assertFalse("Missing roster must omit participants", payload.has("participants"));
                try {
                    return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                            .put("ok", true)
                            .put("topicId", "th_open_02")
                            .put("title", payload.getString("title"))
                            .put("status", "draft")
                            .put("anonymous", false)
                            .put("anonymousSupported", true)
                            .put("openUrl", "/thought/th_open_02"));
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };
        LocalUtilityToolPack.MultiBrainTopicResult opened = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "多找几个脑子想想下季度研究方向", false, Collections.emptyList(), "", "req_thought_open", 5000),
                openOnlyPort);
        assertTrue(opened.ok);
        assertEquals("th_open_02", opened.topicId);
        assertEquals("draft", opened.status);
        assertEquals(1, openOnlyCalls.size());
    }

    @Test
    public void thoughtPrimaryRouteUnmatchedModelsTimeoutAndAnonymousErrorNeverFallback() throws Exception {
        // 1. models 返回无匹配项 -> 严拒不发 create、不降级老核心
        final List<String> modelMissCalls = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort missPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                modelMissCalls.add(route + ":" + payload.optString("action"));
                assertEquals(LocalUtilityToolPack.ROUTE_THOUGHT, route);
                assertEquals("models", payload.optString("action"));
                try {
                    return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                            .put("ok", true)
                            .put("models", new JSONArray()
                                    .put(new JSONObject().put("host", "codex").put("model", "gpt-5.4").put("effort", "medium").put("label", "Codex"))));
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };
        LocalUtilityToolPack.MultiBrainTopicResult missRes = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "找 Claude 评审一下", false, Collections.singletonList("claude"), "", "req_th_miss", 5000),
                missPort);
        assertFalse(missRes.ok);
        assertEquals("preferred_models_unmatched", missRes.status);
        assertEquals(Collections.singletonList("Codex"), missRes.availableMembers);
        assertEquals(Collections.singletonList(LocalUtilityToolPack.ROUTE_THOUGHT + ":models"), modelMissCalls);

        // 2. action="create" 超时 -> 绝不重开、绝不降级老核心，返回 outcome_unknown 并原样保留 requestId
        final List<String> timeoutCalls = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort timeoutPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) throws IOException {
                timeoutCalls.add(route + ":" + payload.optString("action"));
                throw new SocketTimeoutException("thought create timed out");
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };
        LocalUtilityToolPack.MultiBrainTopicResult timeoutRes = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "多找几个脑子想想接口方案", false, Collections.emptyList(), "", "req_th_timeout_88", 5000),
                timeoutPort);
        assertFalse(timeoutRes.ok);
        assertFalse(timeoutRes.offline);
        assertEquals("outcome_unknown", timeoutRes.status);
        assertEquals("req_th_timeout_88", timeoutRes.requestId);
        assertTrue(timeoutRes.message.contains("req_th_timeout_88"));
        assertTrue(timeoutRes.message.contains("未另建新帖"));
        assertEquals(Collections.singletonList(LocalUtilityToolPack.ROUTE_THOUGHT + ":create"), timeoutCalls);

        // 3. action="create" 返回 400 anonymous_unsupported -> 严拒绝不降级发真群
        final List<String> anonErrCalls = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort anonErrPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                anonErrCalls.add(route + ":" + payload.optString("action"));
                try {
                    return new LocalUtilityToolPack.TransportReply(
                            false, 400,
                            new JSONObject().put("ok", false).put("reason", "anonymous_unsupported").put("error", "匿名通道未开启"),
                            "", "anonymous_unsupported");
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };
        LocalUtilityToolPack.MultiBrainTopicResult anonErrRes = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "匿名讨论一下方案优劣", true, Collections.emptyList(), "", "req_th_anon400", 5000),
                anonErrPort);
        assertFalse(anonErrRes.ok);
        assertEquals("anonymous_unsupported", anonErrRes.status);
        assertEquals(Collections.singletonList(LocalUtilityToolPack.ROUTE_THOUGHT + ":create"), anonErrCalls);
    }

    @Test
    public void thoughtListReadAndPostHelpersFollowUnifiedProtocol() throws Exception {
        // 离线诚实降级
        assertTrue(LocalUtilityToolPack.listThoughtTopics("", null).offline);
        assertTrue(LocalUtilityToolPack.readThoughtTopic("th_01", null).offline);
        assertTrue(LocalUtilityToolPack.postThoughtReply("th_01", "补充一条背景", false, "req_p_off", null).offline);

        // 在线 list / read / post
        LocalUtilityToolPack.DesktopTransportPort helperPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) throws IOException {
                assertEquals(LocalUtilityToolPack.ROUTE_THOUGHT, route);
                String act = payload.optString("action");
                try {
                    if ("list".equals(act)) {
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("topics", new JSONArray()
                                        .put(new JSONObject().put("topicId", "th_01").put("title", "自由议题：电池续航"))));
                    }
                    if ("read".equals(act)) {
                        assertEquals("th_01", payload.getString("topicId"));
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("topic", new JSONObject().put("topicId", "th_01").put("status", "concluded"))
                                .put("floors", new JSONArray().put(new JSONObject().put("id", "fl_1").put("text", "首楼观点")))
                                .put("pendingVerifications", new JSONArray())
                                .put("conclusion", new JSONObject().put("summary", "建议先降采样再压后台唤醒")));
                    }
                    if ("post".equals(act)) {
                        if ("req_post_timeout".equals(payload.optString("requestId"))) {
                            throw new SocketTimeoutException("post timed out");
                        }
                        if (payload.optBoolean("anonymous", false)) {
                            return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                    .put("ok", true)
                                    .put("anonymousSupported", false));
                        }
                        assertEquals("th_01", payload.getString("topicId"));
                        assertEquals("req_post_ok", payload.getString("requestId"));
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("floorId", "fl_2"));
                    }
                } catch (IOException io) {
                    throw io;
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                return LocalUtilityToolPack.TransportReply.failure(400, "unexpected");
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };

        LocalUtilityToolPack.ThoughtListResult listRes = LocalUtilityToolPack.listThoughtTopics("", helperPort);
        assertTrue(listRes.ok);
        assertEquals(1, listRes.topics.size());
        assertEquals("th_01", listRes.topics.get(0).getString("topicId"));

        LocalUtilityToolPack.ThoughtDetailResult detailRes = LocalUtilityToolPack.readThoughtTopic("th_01", helperPort);
        assertTrue(detailRes.ok);
        assertEquals(1, detailRes.floors.length());
        assertNotNull(detailRes.conclusion);
        assertTrue(detailRes.toJson().toString().contains("建议先降采样"));

        LocalUtilityToolPack.ThoughtPostResult postOk = LocalUtilityToolPack.postThoughtReply(
                "th_01", "补充一条实测数据", false, "req_post_ok", helperPort);
        assertTrue(postOk.ok);
        assertEquals("fl_2", postOk.floorId);
        assertEquals("req_post_ok", postOk.requestId);

        LocalUtilityToolPack.ThoughtPostResult postTimeout = LocalUtilityToolPack.postThoughtReply(
                "th_01", "这条可能超时", false, "req_post_timeout", helperPort);
        assertFalse(postTimeout.ok);
        assertEquals("outcome_unknown", postTimeout.status);
        assertEquals("req_post_timeout", postTimeout.requestId);

        LocalUtilityToolPack.ThoughtPostResult postAnonBlocked = LocalUtilityToolPack.postThoughtReply(
                "th_01", "匿名补充", true, "req_post_anon", helperPort);
        assertFalse(postAnonBlocked.ok);
        assertEquals("anonymous_unsupported", postAnonBlocked.status);
    }

    @Test
    public void thoughtPresetPairRethinkAndConclusionStaleContract() throws Exception {
        // 1. preset="pair"：携带 preset="pair", autoRun=true, blindFirstRound=true；成功正常返回，后端拒绝则诚实回报绝不谎报已启动
        final List<JSONObject> pairSent = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort pairOkPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                assertEquals(LocalUtilityToolPack.ROUTE_THOUGHT, route);
                pairSent.add(payload);
                assertEquals("create", payload.optString("action"));
                assertEquals("pair", payload.optString("preset"));
                assertTrue(payload.optBoolean("autoRun", false));
                assertTrue(payload.optBoolean("blindFirstRound", false));
                assertFalse("preset=pair does not require pre-filled participants", payload.has("participants"));
                try {
                    return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                            .put("ok", true)
                            .put("topicId", "th_pair_10")
                            .put("title", payload.getString("title"))
                            .put("status", "running")
                            .put("anonymous", false)
                            .put("openUrl", "/thought/th_pair_10"));
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };
        LocalUtilityToolPack.MultiBrainTopicResult pairOk = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "快速双脑对比这两套存储方案", false, Collections.emptyList(), "", "req_pair_ok", 5000, "pair"),
                pairOkPort);
        assertTrue(pairOk.ok);
        assertEquals("th_pair_10", pairOk.topicId);
        assertEquals("running", pairOk.status);
        assertEquals(1, pairSent.size());

        // 后端未满足双脑条件（返回 400）-> 诚实返回 failed，绝不降级也绝不谎报已启动
        final List<String> pairFailRoutes = new ArrayList<>();
        LocalUtilityToolPack.DesktopTransportPort pairInsufficientPort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                pairFailRoutes.add(route);
                try {
                    return new LocalUtilityToolPack.TransportReply(
                            false, 400,
                            new JSONObject().put("ok", false).put("error", "当前可用模型不足 2 个，无法一键启动双脑"),
                            "", "insufficient_models");
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };
        LocalUtilityToolPack.MultiBrainTopicResult pairFailed = LocalUtilityToolPack.startMultiBrainTopic(
                new LocalUtilityToolPack.MultiBrainTopicRequest(
                        "一键双脑看看", false, Collections.emptyList(), "", "req_pair_fail", 5000, "pair"),
                pairInsufficientPort);
        assertFalse(pairFailed.ok);
        assertEquals("failed", pairFailed.status);
        assertTrue(pairFailed.message.contains("不足 2 个"));
        assertEquals(Collections.singletonList(LocalUtilityToolPack.ROUTE_THOUGHT), pairFailRoutes);

        // 2. conclusion.stale 解析 + rethinkThoughtTopic 契约（在线成功 / 超时留原号 / 4xx 诚实失败 / 离线降级）
        assertTrue(LocalUtilityToolPack.rethinkThoughtTopic("th_pair_10", "req_rt_off", null).offline);

        LocalUtilityToolPack.DesktopTransportPort statePort = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) throws IOException {
                assertEquals(LocalUtilityToolPack.ROUTE_THOUGHT, route);
                String act = payload.optString("action");
                try {
                    if ("read".equals(act)) {
                        boolean staleFlag = "th_stale".equals(payload.optString("topicId"));
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("topic", new JSONObject().put("topicId", payload.optString("topicId")))
                                .put("floors", new JSONArray())
                                .put("pendingVerifications", new JSONArray())
                                .put("conclusion", new JSONObject().put("summary", "旧结论").put("stale", staleFlag)));
                    }
                    if ("rethink".equals(act)) {
                        String rid = payload.optString("requestId");
                        if ("req_rt_timeout".equals(rid)) {
                            throw new SocketTimeoutException("rethink timed out");
                        }
                        if ("req_rt_409".equals(rid)) {
                            return new LocalUtilityToolPack.TransportReply(
                                    false, 409,
                                    new JSONObject().put("ok", false).put("error", "当前轮次尚未结束"),
                                    "", "conflict");
                        }
                        assertEquals("th_stale", payload.getString("topicId"));
                        return LocalUtilityToolPack.TransportReply.success(200, new JSONObject()
                                .put("ok", true)
                                .put("status", "running")
                                .put("roundId", "round_2"));
                    }
                } catch (IOException io) {
                    throw io;
                } catch (Exception e) {
                    throw new AssertionError(e);
                }
                return LocalUtilityToolPack.TransportReply.failure(400, "unexpected");
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                throw new AssertionError("unused");
            }
        };

        LocalUtilityToolPack.ThoughtDetailResult staleDetail =
                LocalUtilityToolPack.readThoughtTopic("th_stale", statePort);
        assertTrue(staleDetail.ok);
        assertTrue(staleDetail.conclusionStale);
        assertTrue(staleDetail.toJson().getBoolean("conclusionStale"));

        LocalUtilityToolPack.ThoughtDetailResult freshDetail =
                LocalUtilityToolPack.readThoughtTopic("th_fresh", statePort);
        assertTrue(freshDetail.ok);
        assertFalse(freshDetail.conclusionStale);
        assertFalse(freshDetail.toJson().getBoolean("conclusionStale"));

        LocalUtilityToolPack.ThoughtPostResult rtOk =
                LocalUtilityToolPack.rethinkThoughtTopic("th_stale", "req_rt_ok", statePort);
        assertTrue(rtOk.ok);
        assertEquals("running", rtOk.status);
        assertEquals("round_2", rtOk.floorId);
        assertEquals("req_rt_ok", rtOk.requestId);

        LocalUtilityToolPack.ThoughtPostResult rtTimeout =
                LocalUtilityToolPack.rethinkThoughtTopic("th_stale", "req_rt_timeout", statePort);
        assertFalse(rtTimeout.ok);
        assertEquals("outcome_unknown", rtTimeout.status);
        assertEquals("req_rt_timeout", rtTimeout.requestId);

        LocalUtilityToolPack.ThoughtPostResult rt409 =
                LocalUtilityToolPack.rethinkThoughtTopic("th_stale", "req_rt_409", statePort);
        assertFalse(rt409.ok);
        assertEquals("failed", rt409.status);
        assertTrue(rt409.message.contains("当前轮次尚未结束"));
    }

    // ==================== 5. 4-Tab 文案纠偏、目录可达与硬门禁审计 ====================

    @Test
    public void featureCatalogProductTruthFourTabAlignmentAndHardGates() throws Exception {
        // 1. FeatureActionCatalog 支持免密钥/冷启动查找多脑讨论入口，不误伤普通长对话
        List<FeatureActionCatalog.ActionEntry> drawerHits = FeatureActionCatalog.searchForDrawer("匿名讨论", 4);
        assertFalse(drawerHits.isEmpty());
        assertEquals(FeatureActionCatalog.ACTION_MULTI_BRAIN_TOPIC, drawerHits.get(0).id);
        assertEquals(FeatureActionCatalog.ACTION_MULTI_BRAIN_TOPIC,
                FeatureActionCatalog.matchDirectIntent("发起自由议题").id);
        assertEquals(FeatureActionCatalog.ACTION_MULTI_BRAIN_TOPIC,
                FeatureActionCatalog.matchDirectIntent("多找几个脑子想想").id);
        assertNull(FeatureActionCatalog.matchDirectIntent("今天中午帮我推荐三道清淡的家常菜做法"));

        // 2. ProductTruthRegistry 与 AiRouterClient 已彻底清除旧顶栏 6 胶囊路径漂移
        assertFalse(ProductTruthRegistry.PATH_DESKTOP_REPORTS.contains("顶部标签条"));
        assertFalse(ProductTruthRegistry.PATH_PROJECT_ROOM.contains("顶部标签条"));
        assertFalse(ProductTruthRegistry.PATH_CROSS_HOST_HISTORY.contains("顶部标签条"));
        assertTrue(ProductTruthRegistry.PATH_DESKTOP_REPORTS.contains(ProductTruthRegistry.NAV_TAB_TOOLBOX));
        assertTrue(ProductTruthRegistry.PATH_PROJECT_ROOM.contains(ProductTruthRegistry.NAV_TAB_ROOMS));
        assertTrue(ProductTruthRegistry.PATH_CROSS_HOST_HISTORY.contains(ProductTruthRegistry.NAV_TAB_ROOMS));
        assertTrue(ProductTruthRegistry.PATH_CROSS_HOST_HISTORY.contains(ProductTruthRegistry.TOP_SWITCH_HELPER));

        String brief = AiRouterClient.buildDeviceCapabilitiesBrief(
                ConnectionStateEngine.evaluate(ConnectionStateEngine.RawInputs.builder().build()),
                false, false, false, true, "mlkit");
        assertFalse("Capabilities brief must not claim removed top tab strip", brief.contains("顶部标签条"));
        assertTrue(brief.contains(ProductTruthRegistry.NAV_TAB_ROOMS));
        assertTrue(brief.contains(ProductTruthRegistry.TOP_SWITCH_HELPER));

        // 3. 温和收敛验证：AgentHostSwitcherDialog 去掉顶部重复的 3 按钮大条，但保留项目群聊唯一入口可达
        String switcherSrc = readRepoFile("app/src/main/java/io/github/shellmind/AgentHostSwitcherDialog.java");
        assertFalse("AgentHostSwitcherDialog should not duplicate 3-button remote session bar at top",
                switcherSrc.contains("buildQuickRemoteSessionBar("));
        assertTrue("AgentHostSwitcherDialog must keep projectRoomButton accessible",
                switcherSrc.contains("projectRoomButton("));

        // 4. 硬门禁：所有修改文件零彩色 emoji、零商业包名硬编码、零裸 new AlertDialog.Builder(
        List<String> touchedFiles = Arrays.asList(
                "app/src/main/java/io/github/shellmind/NaturalIntentBridge.java",
                "app/src/main/java/io/github/shellmind/AiRouterClient.java",
                "app/src/main/java/io/github/shellmind/CommandCoordinator.java",
                "app/src/main/java/io/github/shellmind/LocalUtilityToolPack.java",
                "app/src/main/java/io/github/shellmind/FeatureActionCatalog.java",
                "app/src/main/java/io/github/shellmind/ProductTruthRegistry.java",
                "app/src/main/java/io/github/shellmind/AgentHostSwitcherDialog.java",
                "app/src/main/java/io/github/shellmind/MobileRedesignViews.java",
                "app/src/main/java/io/github/shellmind/MainActivity.java"
        );
        List<String> bannedCommercialPkgs = Arrays.asList(
                "com.tencent.mm", "com.eg.android.AlipayGphone", "com.taobao.taobao",
                "com.xingin.xhs", "com.ss.android.ugc.aweme", "com.sankuai.meituan"
        );
        List<String> fullEmojiGuardedFiles = Arrays.asList(
                "app/src/main/java/io/github/shellmind/NaturalIntentBridge.java",
                "app/src/main/java/io/github/shellmind/LocalUtilityToolPack.java",
                "app/src/main/java/io/github/shellmind/FeatureActionCatalog.java",
                "app/src/main/java/io/github/shellmind/ProductTruthRegistry.java",
                "app/src/main/java/io/github/shellmind/AgentHostSwitcherDialog.java",
                "app/src/main/java/io/github/shellmind/MobileRedesignViews.java"
        );
        for (String rel : fullEmojiGuardedFiles) {
            assertFalse("Zero color emoji in " + rel, MonoIcons.containsColorEmoji(readRepoFile(rel)));
        }
        // 对 AiRouterClient / CommandCoordinator / MainActivity 本轮新增或改写的出口与界面段落逐项检查零彩色 emoji
        assertFalse(MonoIcons.containsColorEmoji(brief));
        assertFalse(MonoIcons.containsColorEmoji(LocalUtilityToolPack.exportMultiBrainTopicToolSchema().toString()));
        assertFalse(MonoIcons.containsColorEmoji(CommandCoordinator.formatMultiBrainTopicReplyMarkdown(
                LocalUtilityToolPack.startMultiBrainTopic(
                        new LocalUtilityToolPack.MultiBrainTopicRequest(
                                "测试多脑议题", false, Collections.emptyList(), "", "req_emoji_chk", 3000),
                        null))));
        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        int topicMethodStart = mainSrc.indexOf("public void onMultiBrainTopicReady(");
        int topicMethodEnd = mainSrc.indexOf("public void onBusyStateChanged(", topicMethodStart);
        assertTrue("MainActivity must wire onMultiBrainTopicReady and showMultiBrainTopicEntryDialog",
                topicMethodStart > 0 && topicMethodEnd > topicMethodStart);
        assertFalse("New MainActivity multi-brain entry code must contain zero color emoji",
                MonoIcons.containsColorEmoji(mainSrc.substring(topicMethodStart, topicMethodEnd)));

        for (String rel : touchedFiles) {
            String src = readRepoFile(rel);
            if (!rel.endsWith("MainActivity.java")) {
                assertEquals("Raw AlertDialog.Builder forbidden in " + rel,
                        0, countOccurrences(src, "new AlertDialog.Builder("));
            } else {
                assertEquals("MainActivity may only construct AlertDialog.Builder inside createThemedDialogBuilder",
                        1, countOccurrences(src, "new AlertDialog.Builder("));
            }
            for (String banned : bannedCommercialPkgs) {
                assertFalse("Commercial package forbidden in " + rel + ": " + banned, src.contains(banned));
            }
        }

        // 本测试文件自身亦保持零彩色 emoji
        String selfTestSrc = readRepoFile("app/src/test/java/io/github/shellmind/SwarmEntryAndRouteAuditTest.java");
        assertFalse("SwarmEntryAndRouteAuditTest itself must contain zero color emoji",
                MonoIcons.containsColorEmoji(selfTestSrc));
    }
}
