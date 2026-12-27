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
import java.io.FileOutputStream;
import java.lang.reflect.Proxy;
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
import java.util.concurrent.atomic.AtomicReference;

import io.github.shellmind.HarnessV2Contracts.AccessMode;
import io.github.shellmind.HarnessV2Contracts.ApprovalDecision;
import io.github.shellmind.HarnessV2Contracts.CatchupBrief;
import io.github.shellmind.HarnessV2Contracts.DualSpeedMessage;
import io.github.shellmind.HarnessV2Contracts.InlineApprovalRequest;
import io.github.shellmind.HarnessV2Contracts.LiveState;
import io.github.shellmind.HarnessV2Contracts.LocalViewState;
import io.github.shellmind.HarnessV2Contracts.MessageVisibility;
import io.github.shellmind.HarnessV2Contracts.SpaceKind;
import io.github.shellmind.HarnessV2Contracts.UnifiedSessionItem;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

/**
 * Harness v2 正式主入口接线端到端 JVM 单元测试（覆盖 F2 / F3 / F4 全部接线路径）：
 * 1. F2：AccessPolicyManager 标准档 vs FULL_ACCESS 档在 CommandCoordinator 中的真实分支、单次消费与回合清理，
 *        以及 BgDisplayRecoveryEngine 在副屏失败路径的诊断透传与大白话权限切换标签；
 * 2. F3：LocalUtilityToolPack 4 类实用工具在 AiRouterClient 中的正式声明与通过 CommandCoordinator 统一分发，
 *        以及 NaturalIntentBridge 自然语言意图桥与多候选歧义保留；
 * 3. F4：UnifiedHarnessShellController + UnifiedSessionDrawerController + DualSpeedGroupTimelineView
 *        的生命周期（selectSpace / handleBackPress / release）、版本锁定引用、逐人签收与审批回执联调。
 */
public class HarnessV2LiveWiringTest {

    @Rule
    public final TemporaryFolder tempFolder = new TemporaryFolder();

    @Before
    public void setUp() {
        ExecutionGuard.resetForTest();
        AccessPolicyManager.clearTransientApprovals();
        CommandCoordinator.updateUnifiedSessionsSnapshot(Collections.emptyList(), null);
    }

    @After
    public void tearDown() {
        AccessPolicyManager.clearTransientApprovals();
        ExecutionGuard.resetForTest();
        CommandCoordinator.updateUnifiedSessionsSnapshot(Collections.emptyList(), null);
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
                return createMemoryPrefs(backing);
            }
        };
    }

    private static SharedPreferences createMemoryPrefs(Map<String, Object> map) {
        return (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String m = method.getName();
                    if ("getString".equals(m)) {
                        Object v = map.get(args[0]);
                        return v instanceof String ? v : args[1];
                    }
                    if ("getLong".equals(m)) {
                        Object v = map.get(args[0]);
                        return v instanceof Long ? v : args[1];
                    }
                    if ("getInt".equals(m)) {
                        Object v = map.get(args[0]);
                        return v instanceof Integer ? v : args[1];
                    }
                    if ("getBoolean".equals(m)) {
                        Object v = map.get(args[0]);
                        return v instanceof Boolean ? v : args[1];
                    }
                    if ("contains".equals(m)) {
                        return map.containsKey(args[0]);
                    }
                    if ("getAll".equals(m)) {
                        return new HashMap<>(map);
                    }
                    if ("edit".equals(m)) {
                        Map<String, Object> staged = new HashMap<>();
                        Set<String> removed = new HashSet<>();
                        final boolean[] cleared = {false};
                        return Proxy.newProxyInstance(
                                SharedPreferences.Editor.class.getClassLoader(),
                                new Class<?>[]{SharedPreferences.Editor.class},
                                (ep, em, ea) -> {
                                    String name = em.getName();
                                    if ("putString".equals(name) || "putLong".equals(name)
                                            || "putInt".equals(name) || "putBoolean".equals(name)) {
                                        if (ea[1] == null) removed.add((String) ea[0]);
                                        else staged.put((String) ea[0], ea[1]);
                                        return ep;
                                    }
                                    if ("remove".equals(name)) {
                                        removed.add((String) ea[0]);
                                        staged.remove(ea[0]);
                                        return ep;
                                    }
                                    if ("clear".equals(name)) {
                                        cleared[0] = true;
                                        staged.clear();
                                        return ep;
                                    }
                                    if ("commit".equals(name) || "apply".equals(name)) {
                                        if (cleared[0]) map.clear();
                                        for (String k : removed) map.remove(k);
                                        map.putAll(staged);
                                        return "commit".equals(name) ? Boolean.TRUE : null;
                                    }
                                    return ep;
                                });
                    }
                    return null;
                });
    }

    private static CommandCoordinator.UiSink recordingSink(
            ApprovalDecision decisionToReturn,
            AtomicInteger promptCalls,
            AtomicReference<InlineApprovalRequest> capturedReq
    ) {
        return new CommandCoordinator.UiSink() {
            @Override public void onUserTurn(String text) {}
            @Override public void onFastReflexHit(FastNluEngine.FastResult result) {}
            @Override public void onSystemNote(String note) {}
            @Override public void onThought(String thought) {}
            @Override public void onAssistantMessage(String markdown, String modelTag) {}
            @Override public void onToolAudit(boolean approved, String title, String detail) {}
            @Override public void onThemeUpdated() {}
            @Override public void onConfigUpdated() {}
            @Override public boolean requestHighRiskApproval(String purpose, String cmd, String expectedChange) {
                return decisionToReturn == ApprovalDecision.ALLOW_ONCE;
            }
            @Override public void onBusyStateChanged(boolean busy) {}
            @Override
            public ApprovalDecision requestInlinePolicyApproval(
                    InlineApprovalRequest request, String purpose, String expectedChange) {
                promptCalls.incrementAndGet();
                capturedReq.set(request);
                return decisionToReturn;
            }
        };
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

    // ==================== 1. F2 权限双档 + 一次性消费 + 副屏诊断接线 ====================

    @Test
    public void f2_accessPolicy_standardVsFullAccessInCommandCoordinatorAndSingleUseConsumption() throws Exception {
        Context ctx = createInMemoryContext(tempFolder.newFolder("f2_ctx"));
        assertEquals(AccessMode.STANDARD, AccessPolicyManager.getAccessMode(ctx));
        assertFalse(AccessPolicyManager.isFullAccessEnabled(ctx));

        // 大白话权限档位标签绝不暴露内部英文枚举
        String stdLabel = MainActivity.formatAccessModePlainLabel(AccessMode.STANDARD);
        String fullLabel = MainActivity.formatAccessModePlainLabel(AccessMode.FULL_ACCESS);
        assertEquals("标准模式（高危先问我）", stdLabel);
        assertEquals("完全访问（免逐条确认）", fullLabel);
        assertFalse(stdLabel.contains("STANDARD"));
        assertFalse(fullLabel.contains("FULL_ACCESS"));

        ExecutionGuard.ExecutionContext turn = ExecutionGuard.beginTurn(false);
        ExecutionGuard.bindThreadTurn(turn);
        try {
            AtomicInteger promptCount = new AtomicInteger(0);
            AtomicReference<InlineApprovalRequest> captured = new AtomicReference<>();

            // 1. 标准模式：普通只读命令直接放行，不弹窗
            CommandCoordinator.LocalActionPolicyGate readGate =
                    CommandCoordinator.evaluateAndAuthorizeLocalAction(
                            ctx,
                            recordingSink(ApprovalDecision.ALLOW_ONCE, promptCount, captured),
                            "run_shell",
                            "getprop ro.product.model",
                            false,
                            "读取机型",
                            "只读查询");
            assertTrue(readGate.allowed);
            assertEquals(0, promptCount.get());

            // 2. 标准模式：高危命令走行内审批 -> 拒绝时不放行且不可消费
            CommandCoordinator.LocalActionPolicyGate deniedGate =
                    CommandCoordinator.evaluateAndAuthorizeLocalAction(
                            ctx,
                            recordingSink(ApprovalDecision.DENY, promptCount, captured),
                            "run_shell",
                            "settings put system screen_brightness 120",
                            false,
                            "修改屏幕亮度",
                            "系统设置写入");
            assertFalse(deniedGate.allowed);
            assertFalse(deniedGate.consumedApproval);
            assertEquals(1, promptCount.get());
            assertNotNull(captured.get());
            assertFalse(AccessPolicyManager.consumeApprovedOnce(
                    deniedGate.approvalId, "run_shell", "settings put system screen_brightness 120", false));

            // 3. 标准模式：高危命令点选「允许本次」-> 绑定原工具与原命令一次性消费，二次重放失败
            CommandCoordinator.LocalActionPolicyGate allowedGate =
                    CommandCoordinator.evaluateAndAuthorizeLocalAction(
                            ctx,
                            recordingSink(ApprovalDecision.ALLOW_ONCE, promptCount, captured),
                            "run_shell",
                            "settings put system screen_brightness 160",
                            false,
                            "修改屏幕亮度",
                            "系统设置写入");
            assertTrue(allowedGate.allowed);
            assertTrue(allowedGate.consumedApproval);
            assertEquals(2, promptCount.get());
            assertFalse("Same approvalId must not be consumed twice",
                    AccessPolicyManager.consumeApprovedOnce(
                            allowedGate.approvalId, "run_shell", "settings put system screen_brightness 160", false));

            // 4. 切换为完全访问（DSH 同款）：同类高危系统操作直接放行且不再弹窗
            assertTrue(AccessPolicyManager.trySetAccessMode(ctx, AccessMode.FULL_ACCESS));
            assertTrue(AccessPolicyManager.isFullAccessEnabled(ctx));
            int beforeFullPrompts = promptCount.get();
            CommandCoordinator.LocalActionPolicyGate fullGate =
                    CommandCoordinator.evaluateAndAuthorizeLocalAction(
                            ctx,
                            recordingSink(ApprovalDecision.DENY, promptCount, captured),
                            "run_shell",
                            "settings put system screen_brightness 200",
                            false,
                            "修改屏幕亮度",
                            "系统设置写入");
            assertTrue("FULL_ACCESS must directly allow local settings command without prompting", fullGate.allowed);
            assertEquals(beforeFullPrompts, promptCount.get());

            // 5. 隐私红线最高优：即使完全访问开启，显式仅本机约束仍阻断可能外发工具
            CommandCoordinator.LocalActionPolicyGate privacyGate =
                    CommandCoordinator.evaluateAndAuthorizeLocalAction(
                            ctx,
                            recordingSink(ApprovalDecision.ALLOW_ONCE, promptCount, captured),
                            LocalUtilityToolPack.TOOL_WEB_SEARCH_AND_DIGEST,
                            "https://example.com",
                            true,
                            "联网查询",
                            "读取网页");
            assertFalse(privacyGate.allowed);
            assertEquals(AccessPolicyManager.PolicyVerdict.BLOCKED_PRIVACY, privacyGate.verdict);
        } finally {
            AccessPolicyManager.clearTransientApprovals();
            ExecutionGuard.unbindThreadTurn();
            ExecutionGuard.clearTurnIfMatches(turn);
        }

        // 回合清理后，残余审批已彻底清空
        AccessPolicyManager.DecisionResult pending = AccessPolicyManager.evaluateAction(
                AccessMode.STANDARD, "run_shell", "rm -rf /sdcard/tmp_a", true, false);
        assertNotNull(pending.request);
        AccessPolicyManager.recordInlineDecision(pending.request.approvalId, ApprovalDecision.ALLOW_ONCE);
        AccessPolicyManager.clearTransientApprovals();
        assertNull(AccessPolicyManager.getRecordedDecision(pending.request.approvalId));
        assertFalse(AccessPolicyManager.consumeApprovedOnce(
                pending.request.approvalId, "run_shell", "rm -rf /sdcard/tmp_a", false));
    }

    @Test
    public void f2_bgDisplayRecoveryEngine_wiresDiagnosticIntoVirtualDisplayAndRelayAndControl() throws Exception {
        Context ctx = createInMemoryContext(tempFolder.newFolder("f2_bg"));
        JSONObject out = new JSONObject();
        int recoveredDid = BgVirtualDisplayManager.recoverBgDisplayOrAttachDiagnostic(
                ctx, "com.example.reader", out);
        assertTrue(recoveredDid <= 0);
        assertFalse(out.optBoolean("mainDisplayTouched", true));
        assertTrue(out.optString("recoveryDiagnostic", "").contains("后台副屏本地诊断"));
        assertTrue(out.optString("message", "").contains("后台副屏本地诊断"));

        String vdmSrc = readRepoFile("app/src/main/java/io/github/shellmind/BgVirtualDisplayManager.java");
        String relaySrc = readRepoFile("app/src/main/java/io/github/shellmind/BgBrowserRelayController.java");
        String coordSrc = readRepoFile("app/src/main/java/io/github/shellmind/CommandCoordinator.java");
        assertTrue(vdmSrc.contains("BgDisplayRecoveryEngine.recoverOnDevice"));
        assertTrue(vdmSrc.contains("BgDisplayRecoveryEngine.buildLocalFailureDiagnostic"));
        assertTrue(relaySrc.contains("BgDisplayRecoveryEngine.recoverOnDevice"));
        assertTrue(relaySrc.contains("BgDisplayRecoveryEngine.buildLocalFailureDiagnostic"));
        assertTrue(coordSrc.contains("BgDisplayRecoveryEngine.recoverOnDevice"));
        assertTrue(coordSrc.contains("BgDisplayRecoveryEngine.buildLocalFailureDiagnostic"));
    }

    // ==================== 2. F3 实用工具声明、统一分发与自然语言意图桥 ====================

    @Test
    public void f3_aiRouterDeclaresAllFourLocalUtilityToolsAndCommandCoordinatorDispatchesThem() throws Exception {
        Context ctx = createInMemoryContext(tempFolder.newFolder("f3_ctx"));

        // 1. AiRouterClient 声明检查（Gemini 格式 + OpenAI 转换格式均包含全部 4 个 F3 工具）
        JSONArray geminiDecls = AiRouterClient.buildToolDeclarations(ctx, false);
        Set<String> declaredNames = new HashSet<>();
        for (int i = 0; i < geminiDecls.length(); i++) {
            declaredNames.add(geminiDecls.getJSONObject(i).getString("name"));
        }
        assertTrue(declaredNames.contains(LocalUtilityToolPack.TOOL_WEB_SEARCH_AND_DIGEST));
        assertTrue(declaredNames.contains(LocalUtilityToolPack.TOOL_READ_LOCAL_DOCUMENT));
        assertTrue(declaredNames.contains(LocalUtilityToolPack.TOOL_DELEGATE_TO_DESKTOP_SESSION));
        assertTrue(declaredNames.contains(LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP));

        JSONObject oaiBody = AiRouterClient.buildOpenAiRequestBody(
                "deepseek-chat", "sys", new JSONArray(), geminiDecls);
        JSONArray oaiTools = oaiBody.getJSONArray("tools");
        Set<String> oaiNames = new HashSet<>();
        for (int i = 0; i < oaiTools.length(); i++) {
            oaiNames.add(oaiTools.getJSONObject(i).getJSONObject("function").getString("name"));
        }
        assertTrue(oaiNames.containsAll(LocalUtilityToolPack.TOOL_NAMES));

        // 2. 工具 1：联网直查（正常返回 + localOnly 隐私拦截）
        LocalUtilityToolPack.HttpPort fakeHttp = (url, headers, timeoutMs) -> {
            if (url.contains("duckduckgo") || url.contains("bing")) {
                return new LocalUtilityToolPack.HttpReply(
                        200, url, "application/json",
                        "{\"items\":[{\"title\":\"ShellMind 发布说明\",\"url\":\"https://example.org/release\",\"excerpt\":\"本地多模态与副屏恢复\"}]}");
            }
            return new LocalUtilityToolPack.HttpReply(
                    200, url, "text/html; charset=utf-8",
                    "<html><head><title>ShellMind 发布说明</title></head><body><article>支持离线文档与三句速览。</article></body></html>");
        };
        String webRaw = CommandCoordinator.executeLocalUtilityTool(
                ctx, null, LocalUtilityToolPack.TOOL_WEB_SEARCH_AND_DIGEST,
                new JSONObject().put("query", "ShellMind 发布说明").put("max_results", 2),
                fakeHttp, null);
        JSONObject webJson = new JSONObject(webRaw);
        assertTrue(webJson.getBoolean("ok"));
        assertEquals(1, webJson.getJSONArray("items").length());
        assertTrue(webJson.getJSONArray("items").getJSONObject(0).getString("excerpt").contains("三句速览"));

        ExecutionGuard.ExecutionContext localOnlyTurn = ExecutionGuard.beginTurn(true);
        ExecutionGuard.bindThreadTurn(localOnlyTurn);
        try {
            String blockedWeb = CommandCoordinator.executeLocalUtilityTool(
                    ctx, null, LocalUtilityToolPack.TOOL_WEB_SEARCH_AND_DIGEST,
                    new JSONObject().put("query", "最新天气"), fakeHttp, null);
            JSONObject blockedJson = new JSONObject(blockedWeb);
            assertFalse(blockedJson.getBoolean("ok"));
            assertTrue(blockedJson.optBoolean("blockedPrivacy", false));
        } finally {
            ExecutionGuard.unbindThreadTurn();
            ExecutionGuard.clearTurnIfMatches(localOnlyTurn);
        }

        // 3. 工具 2：本机文档读取（原样保留原文数字并透传 ocrWarning / ocrReview 结构字段）
        File sampleDoc = tempFolder.newFile("lab-report.txt");
        String originalContent = "编号 01489 实测数值 99.6%，禁止擅自篡改数字。";
        try (FileOutputStream fos = new FileOutputStream(sampleDoc)) {
            fos.write(originalContent.getBytes(StandardCharsets.UTF_8));
        }
        String docRaw = CommandCoordinator.executeLocalUtilityTool(
                ctx, null, LocalUtilityToolPack.TOOL_READ_LOCAL_DOCUMENT,
                new JSONObject().put("file_path", sampleDoc.getAbsolutePath()).put("max_chars", 2000),
                null, null);
        JSONObject docJson = new JSONObject(docRaw);
        assertTrue(docJson.getBoolean("ok"));
        assertEquals(originalContent, docJson.getString("excerpt"));
        assertTrue(docJson.has("ocrWarning"));
        assertTrue(docJson.has("ocrReview"));
        assertTrue(docJson.has("reviewRequired"));

        // 4. 工具 3：群聊三句速览（支持标准名 fetch_return_catchup 与别名 request_room_catchup）
        String roomId = "room-project-beta";
        CommandCoordinator.getSharedUtilityState().setTimeline(roomId, Arrays.asList(
                new DualSpeedMessage("m1", roomId, SpaceKind.PROJECT_ROOM, "assistant", "阿棠", "s1",
                        "集合地点已决定改为北门大厅。", "2026-12-26T09:00:00Z",
                        MessageVisibility.MAIN, "t1", "", "v2", LiveState.REPLIED, "room", Collections.emptyList()),
                new DualSpeedMessage("m2", roomId, SpaceKind.PROJECT_ROOM, "assistant", "小程", "s2",
                        "接口验收阻塞，需等待测试账号开通。", "2026-12-26T09:05:00Z",
                        MessageVisibility.MAIN, "t2", "", "", LiveState.WAITING, "room", Collections.emptyList())
        ));
        String catchupRaw = CommandCoordinator.executeLocalUtilityTool(
                ctx, null, "request_room_catchup",
                new JSONObject().put("room_id", roomId),
                null, null);
        JSONObject catchupJson = new JSONObject(catchupRaw);
        assertTrue(catchupJson.getBoolean("ok"));
        assertEquals(roomId, catchupJson.getString("roomId"));
        assertEquals(2, catchupJson.getJSONArray("bullets").length());

        // 5. 工具 4：跨端会话委派（版本锁定与真实回执透传）
        LocalUtilityToolPack.DesktopTransportPort fakeDesktop = new LocalUtilityToolPack.DesktopTransportPort() {
            @Override
            public LocalUtilityToolPack.TransportReply postJson(String route, JSONObject payload, int timeoutMs) {
                JSONObject reply = new JSONObject();
                try {
                    reply.put("ok", true)
                            .put("requestId", payload.optString("requestId", "dlg_req_1"))
                            .put("idempotencyKey", payload.optString("idempotencyKey", "dlg_req_1"))
                            .put("targetHostId", payload.optString("targetHostId"))
                            .put("targetSessionId", payload.optString("targetSessionId"))
                            .put("refVersionId", payload.optString("refVersionId"))
                            .put("status", "accepted")
                            .put("deliveryId", "del_9001")
                            .put("readConfirmed", true)
                            .put("replyPreview", "电脑端已收到并锁定 v2");
                } catch (Exception ignored) {}
                return LocalUtilityToolPack.TransportReply.success(200, reply);
            }

            @Override
            public LocalUtilityToolPack.TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) {
                return LocalUtilityToolPack.TransportReply.failure(404, "not_called");
            }
        };
        String delRaw = CommandCoordinator.executeLocalUtilityTool(
                ctx, null, LocalUtilityToolPack.TOOL_DELEGATE_TO_DESKTOP_SESSION,
                new JSONObject()
                        .put("target_host_id", "codex")
                        .put("target_session_id", "sess_main_01")
                        .put("workspace_dir", "C:/work/alpha")
                        .put("instruction", "按第二版方案跑一遍回归测试")
                        .put("ref_version_id", "v2")
                        .put("idempotency_key", "dlg_req_001"),
                null, fakeDesktop);
        JSONObject delJson = new JSONObject(delRaw);
        assertTrue(delJson.getBoolean("ok"));
        assertEquals("accepted", delJson.getString("status"));
        assertEquals("del_9001", delJson.getString("deliveryId"));
        assertTrue(delJson.getBoolean("readConfirmed"));
        assertTrue(delJson.getBoolean("receiptFresh"));
    }

    @Test
    public void f3_naturalIntentBridge_preservesAmbiguousCandidatesWithoutBlindGuessing() throws Exception {
        Context ctx = createInMemoryContext(tempFolder.newFolder("f3_intent"));

        List<UnifiedSessionItem> sessions = Arrays.asList(
                new UnifiedSessionItem("codex-a", SpaceKind.DIRECT_HOST, "codex",
                        "论文修改", "主分支", "C:/lab/project-alpha", LiveState.REPLIED, false, 0, 2000L),
                new UnifiedSessionItem("codex-b", SpaceKind.DIRECT_HOST, "codex",
                        "论文修改", "附录整理", "C:/lab/project-beta", LiveState.REPLIED, false, 0, 1000L),
                new UnifiedSessionItem("@all", SpaceKind.GLOBAL_ROOM, "",
                        "全员大群", "", "@all", LiveState.REPLIED, false, 3, 3000L),
                new UnifiedSessionItem("C:/lab/project-alpha", SpaceKind.PROJECT_ROOM, "",
                        "核磁项目群", "", "C:/lab/project-alpha", LiveState.REPLIED, false, 2, 2500L)
        );

        // 1. 两个同名电脑会话 -> 必须保留歧义候选供点选，绝不盲猜发给第一个
        NaturalIntentBridge.IntentAnalysis desktopAmbiguous = CommandCoordinator.analyzeNaturalIntentForTurn(
                ctx, "把这段改完发给电脑里的论文修改会话", true, sessions, null);
        assertTrue(desktopAmbiguous.requiresTargetSelection);
        assertTrue(CommandCoordinator.hasAmbiguousIntentCandidates(desktopAmbiguous));
        assertEquals("", desktopAmbiguous.suggestedSessionId);
        assertEquals(2, desktopAmbiguous.candidateSummaries.size());
        assertTrue(desktopAmbiguous.candidateSummaries.get(0).displayLabel.contains("project-alpha"));
        assertTrue(desktopAmbiguous.candidateSummaries.get(1).displayLabel.contains("project-beta"));

        // 2. 未指明具体群聊看未读 -> 保留群候选供点选
        NaturalIntentBridge.IntentAnalysis roomAmbiguous = CommandCoordinator.analyzeNaturalIntentForTurn(
                ctx, "看看群聊刚才错过了什么未读消息", true, sessions, null);
        assertEquals(LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP, roomAmbiguous.suggestedToolName);
        assertTrue(roomAmbiguous.requiresRoomSelection);
        assertTrue(CommandCoordinator.hasAmbiguousIntentCandidates(roomAmbiguous));
        assertEquals(2, roomAmbiguous.candidateRooms.size());

        // 3. 明确指明群名且离线 -> 走本地缓存三句速览
        NaturalIntentBridge.IntentAnalysis offlineNamedRoom = CommandCoordinator.analyzeNaturalIntentForTurn(
                ctx, "电脑离线了，只看本机缓存帮我速览一下核磁项目群的未读消息", false, sessions, null);
        assertEquals(LocalUtilityToolPack.TOOL_FETCH_RETURN_CATCHUP, offlineNamedRoom.suggestedToolName);
        assertFalse(offlineNamedRoom.requiresRoomSelection);
        assertEquals("C:/lab/project-alpha", offlineNamedRoom.suggestedRoomId);
        assertTrue(offlineNamedRoom.useCachedMessagesOnly);
    }

    // ==================== 3. F4 统一画布/侧栏生命周期、版本锁定与群聊审批回执联调 ====================

    @Test
    public void f4_unifiedShellDrawerAndGroupTimelineLifecycleVersionLockAndReceipts() throws Exception {
        Context ctx = createInMemoryContext(tempFolder.newFolder("f4_ctx"));
        UnifiedHarnessShellController.LocalViewStateStore store =
                new UnifiedHarnessShellController.LocalViewStateStore(ctx);

        final List<String> events = new ArrayList<>();
        UnifiedHarnessShellController shell = new UnifiedHarnessShellController(
                store,
                new UnifiedHarnessShellController.ShellHostCallbacks() {
                    @Override
                    public void onSelectSpace(UnifiedSessionItem item, LocalViewState restoredState) {
                        events.add("select:" + item.id + ":" + restoredState.draftText + ":" + restoredState.scrollOffsetPx);
                    }
                    @Override public void onOpenDrawerRequested() { events.add("drawer:open"); }
                    @Override public void onCloseDrawerRequested() { events.add("drawer:close"); }
                    @Override
                    public void onSendMessageWithVersionLock(
                            String spaceId, String text, String refMessageId, String refVersionId, String threadId) {
                        events.add("send:" + spaceId + ":" + refMessageId + ":" + refVersionId + ":" + text);
                    }
                    @Override public void onRequestOfflineCatchup(String spaceId, String sinceMessageId) {}
                    @Override
                    public void onRespondInlineApproval(String spaceId, String approvalId, ApprovalDecision decision) {
                        AccessPolicyManager.recordInlineDecision(approvalId, decision);
                        events.add("approve:" + approvalId + ":" + decision.wire);
                    }
                    @Override public void onJumpToCrossSessionToast(String targetSpaceId) {}
                });

        UnifiedSessionItem localItem = new UnifiedSessionItem(
                "local-1", SpaceKind.DIRECT_LOCAL, "", "日常随身问答", "", "",
                LiveState.REPLIED, false, 0, 1000L);
        UnifiedSessionItem desktopItem = new UnifiedSessionItem(
                "codex-1", SpaceKind.DIRECT_HOST, "codex", "后端修复", "", "C:/repo/api",
                LiveState.WORKING, false, 0, 2000L);
        UnifiedSessionItem roomItem = new UnifiedSessionItem(
                "C:/repo/api", SpaceKind.PROJECT_ROOM, "", "API 项目群", "", "C:/repo/api",
                LiveState.WAITING, true, 2, 3000L);

        // 1. 统一侧栏三端收口与优先级置顶（needsHuman -> WORKING -> recent）
        UnifiedSessionDrawerController.DrawerPartition partition =
                UnifiedSessionDrawerController.partitionSessions(
                        Arrays.asList(localItem, desktopItem, roomItem),
                        UnifiedSessionDrawerController.FilterTab.ALL,
                        Collections.singletonList("local-1"));
        assertEquals(3, partition.pinnedAndRecent.size());
        assertEquals("C:/repo/api", partition.pinnedAndRecent.get(0).id);
        assertEquals("codex-1", partition.pinnedAndRecent.get(1).id);
        assertEquals("local-1", partition.pinnedAndRecent.get(2).id);

        // 2. 切换会话保存/恢复草稿、滚动位、版本锁定与讨论串展开状态
        shell.selectSpace(localItem);
        shell.updateCurrentLocalDraftAndScroll(420, "本地未发草稿", "", "");
        shell.selectSpace(roomItem);
        shell.setThreadExpanded("thread-route", true);
        shell.startReply("thread-route", "msg-v2", "v2");
        shell.updateCurrentLocalDraftAndScroll(180, "同意第二版方案", "msg-v2", "v2");

        // 切回 local-1 -> 原本地草稿与滚动位完好恢复
        LocalViewState restoredLocal = shell.selectSpace(localItem);
        assertEquals("本地未发草稿", restoredLocal.draftText);
        assertEquals(420, restoredLocal.scrollOffsetPx);

        // 切回群聊 -> 版本锁定引用 v2、草稿与展开讨论串完好恢复
        LocalViewState restoredRoom = shell.selectSpace(roomItem);
        assertEquals("同意第二版方案", restoredRoom.draftText);
        assertEquals("msg-v2", restoredRoom.replyRefMessageId);
        assertEquals("v2", restoredRoom.replyRefVersionId);
        assertTrue(restoredRoom.expandedThreadIds.contains("thread-route"));

        // 3. handleBackPress 层次化消费：先关侧栏 -> 再收起讨论串 -> 绝不清空当前会话
        shell.setDrawerOpen(true);
        assertTrue(shell.handleBackPress());
        assertFalse(shell.isDrawerOpen());
        assertTrue(shell.handleBackPress());
        assertTrue(shell.getExpandedThreadIds().isEmpty());
        assertFalse(shell.handleBackPress());
        assertEquals("C:/repo/api", shell.getActiveSession().id);

        // 4. 群聊版本锁定发送 + 原始消息逐人签收映射
        ProjectRoomClient.Project proj = new ProjectRoomClient.Project(
                new JSONObject().put("workspaceDir", "C:/repo/api").put("title", "API 项目群"));
        JSONObject rawV2 = new JSONObject()
                .put("id", "msg-v2")
                .put("from", "阿棠")
                .put("fromId", "a1")
                .put("text", "第二版接口草案")
                .put("refVersionId", "v2")
                .put("targets", new JSONArray()
                        .put(new JSONObject().put("id", "a1").put("name", "阿棠").put("status", "已回复").put("readConfirmed", true))
                        .put(new JSONObject().put("id", "a2").put("name", "小程").put("status", "已投递").put("readConfirmed", false)));
        JSONObject rawV4 = new JSONObject()
                .put("id", "msg-v4")
                .put("from", "小程")
                .put("fromId", "a2")
                .put("text", "第四版接口草案")
                .put("refVersionId", "v4");
        JSONObject pageJson = new JSONObject()
                .put("ok", true)
                .put("workspaceDir", "C:/repo/api")
                .put("participants", new JSONArray()
                        .put(new JSONObject().put("id", "a1").put("name", "阿棠").put("canSend", true).put("active", true))
                        .put(new JSONObject().put("id", "a2").put("name", "小程").put("canSend", true).put("active", true)))
                .put("messages", new JSONArray().put(rawV2).put(rawV4));
        ProjectRoomClient.Feed feed = new ProjectRoomClient.Feed();
        feed.merge(new ProjectRoomClient.Page(proj, pageJson), false);

        // 即使 v4 已到来，按 v2 构造的群发送 Draft 依然严格锁定 refVersionId=v2
        ProjectRoomClient.Draft lockedDraft = new ProjectRoomClient.Draft(
                proj, "按第二版推进", "msg-v2", "v2", Collections.singletonList("a1"), feed);
        JSONObject draftBody = lockedDraft.body();
        assertEquals("msg-v2", draftBody.getString("replyTo"));
        assertEquals("msg-v2", draftBody.getString("refMessageId"));
        assertEquals("v2", draftBody.getString("refVersionId"));
        // 严格遵守桌面 project-room.mjs 白名单，绝不发送未收录的 versionLock / strictVersionBinding 触发 400
        assertFalse(draftBody.has("versionLock"));
        assertFalse(draftBody.has("strictVersionBinding"));

        // 逐人签收索引与双速度时间线联动
        List<DualSpeedMessage> dualMsgs = feed.toDualSpeedMessages("C:/repo/api", SpaceKind.PROJECT_ROOM);
        Map<String, DualSpeedGroupTimelineView.MessageReceipts> receipts =
                DualSpeedGroupTimelineView.receiptIndex(
                        "C:/repo/api", SpaceKind.PROJECT_ROOM, dualMsgs, feed.toAuthorizedRoomMessagesJson());
        assertTrue(receipts.containsKey("msg-v2"));
        assertEquals("已读 1/2", receipts.get("msg-v2").countLabel());

        // 5. 行内审批回执联调（AccessPolicyManager + ApprovalLedger）
        AccessPolicyManager.DecisionResult res = AccessPolicyManager.evaluateAction(
                AccessMode.STANDARD, "run_shell", "rm -rf /sdcard/tmp_demo", true, false);
        assertTrue(res.needsInlineApproval());
        String aid = res.request.approvalId;
        DualSpeedGroupTimelineView.ApprovalLedger ledger = new DualSpeedGroupTimelineView.ApprovalLedger();
        assertTrue(ledger.submit(aid, ApprovalDecision.ALLOW_ONCE));
        assertEquals("等待处理回执", ledger.receipt(aid));
        shell.dispatchInlineApproval(aid, ApprovalDecision.ALLOW_ONCE);
        assertEquals(ApprovalDecision.ALLOW_ONCE, AccessPolicyManager.getRecordedDecision(aid));
        ledger.confirm(aid, ApprovalDecision.ALLOW_ONCE);
        assertEquals("已允许本次", ledger.receipt(aid));
        assertTrue(AccessPolicyManager.consumeApprovedOnce(aid, "run_shell", "rm -rf /sdcard/tmp_demo", false));

        // 6. release() 持久化状态不丢失且安全退出
        shell.release();
        assertEquals("C:/repo/api", store.loadLastActiveSpaceId());
        assertEquals("本地未发草稿", store.loadViewState("local-1").draftText);
    }

    @Test
    public void mainActivityDrawerAndRoomSourceWireF2F3F4WithoutColorEmoji() throws Exception {
        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        String drawerSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainDrawerController.java");
        String roomSrc = readRepoFile("app/src/main/java/io/github/shellmind/ProjectRoomDialog.java");
        String viewsSrc = readRepoFile("app/src/main/java/io/github/shellmind/MobileRedesignViews.java");

        // MainActivity 正式接线锚点
        assertTrue(mainSrc.contains("UnifiedHarnessShellController"));
        assertTrue(mainSrc.contains("UnifiedSessionDrawerController"));
        assertTrue(mainSrc.contains("harnessShellController.handleBackPress()"));
        assertTrue(mainSrc.contains("harnessShellController.release()"));
        assertTrue(mainSrc.contains("AccessPolicyManager.getAccessMode"));
        assertTrue(mainSrc.contains("AccessPolicyManager.trySetAccessMode"));
        assertTrue(mainSrc.contains("标准模式（高危先问我）"));
        assertTrue(mainSrc.contains("完全访问（免逐条确认）"));
        assertTrue(mainSrc.contains("LocalUtilityToolPack.readLocalDocument"));

        // 统一侧栏与双速度群聊正式接线锚点（含防递归弹窗守卫）
        assertTrue(drawerSrc.contains("unifiedSessionDrawerController.renderDrawerInto("));
        assertTrue(mainSrc.contains("runInsideRoomDialogSpaceSync("));
        assertTrue(mainSrc.contains("if (syncingSpaceFromRoomDialog)"));
        assertTrue(roomSrc.contains("runInsideRoomDialogSpaceSync("));
        assertTrue(roomSrc.contains("DualSpeedGroupTimelineView"));
        assertTrue(roomSrc.contains("LocalUtilityToolPack.fetchReturnCatchup"));
        assertTrue(roomSrc.contains("AccessPolicyManager.recordInlineDecision"));
        assertTrue(roomSrc.contains("setApprovalReceipt("));

        // 群聊草稿上限对齐桌面端 6000 字符
        String clientSrc = readRepoFile("app/src/main/java/io/github/shellmind/ProjectRoomClient.java");
        assertTrue(clientSrc.contains("this.text.length() > 6000"));

        // 零彩色 Emoji 守卫
        assertFalse(MonoIcons.containsColorEmoji(viewsSrc));
        assertFalse(MonoIcons.containsColorEmoji(roomSrc));
    }
}
