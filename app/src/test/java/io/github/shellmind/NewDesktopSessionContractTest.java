package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

import static org.junit.Assert.*;

/**
 * 手机端直接新建电脑 AI 会话契约 + 裸路径摘要过滤纯 JVM 单元测试：
 * 1. RemoteCodexChat.parseCreateCatalog（多宿主/模型/项目、宿主排序、旧版电脑 legacyServer 降级、空输入兜底）；
 * 2. RemoteCodexChat.buildCreateRequestBody（必填校验、可选字段过滤）；
 * 3. RemoteCodexChat.parseCreatedDesktopSession（antigravity / dsh 解析、同步 reply、非法 ID / hostId / requestId / ok:false 拦截）；
 * 4. MobileRedesignViews.resolveDirectTargetMessagePreview 对 Windows / POSIX 裸磁盘路径摘要的过滤；
 * 5. 新建后分桶置顶 + 初始消息缓存与服务端正式历史平滑合并零重影；
 * 6. 源码守卫：零彩色 Emoji、无已废弃黑话，且 MainActivity / RemoteConversationPane 接线完整。
 */
public class NewDesktopSessionContractTest {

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
        assertTrue("Expected file to exist: " + f.getAbsolutePath(), f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    // ==================== 1. parseCreateCatalog ====================

    @Test
    public void parseCreateCatalogParsesHostsModelsWorkspacesAndSortsHosts() throws Exception {
        JSONObject payload = new JSONObject()
                .put("ok", true)
                .put("groups", new JSONArray()
                        .put(new JSONObject()
                                .put("hostId", "claude")
                                .put("hostName", "Claude Desktop")
                                .put("callable", true)
                                .put("supportsCreateLive", false)
                                .put("createUnavailableReason", "当前未启用远程创建"))
                        .put(new JSONObject()
                                .put("hostId", "codex")
                                .put("hostName", "Codex CLI")
                                .put("callable", true)
                                .put("supportsCreateLive", false)
                                .put("createUnavailableReason", "Codex 暂不支持远程空会话创建"))
                        .put(new JSONObject()
                                .put("hostId", "dsh")
                                .put("hostName", "DSH Workbench")
                                .put("callable", true)
                                .put("supportsCreateLive", true)
                                .put("models", new JSONArray()
                                        .put(new JSONObject()
                                                .put("id", "gpt-5.4")
                                                .put("label", "GPT-5.4")
                                                .put("provider", "openai"))
                                        .put(new JSONObject()
                                                .put("id", "claude-sonnet-4")
                                                .put("label", "Claude Sonnet 4")
                                                .put("provider", "anthropic"))
                                        // 重复项应自动去重
                                        .put(new JSONObject()
                                                .put("id", "gpt-5.4")
                                                .put("label", "GPT-5.4")
                                                .put("provider", "openai"))))
                        .put(new JSONObject()
                                .put("hostId", "gemini-cli")
                                .put("hostName", "Gemini CLI")
                                .put("callable", false)
                                .put("supportsCreateLive", false))
                        .put(new JSONObject()
                                .put("hostId", "antigravity")
                                .put("hostName", "Antigravity IDE")
                                .put("callable", true)
                                .put("supportsCreateLive", true)
                                .put("models", new JSONArray()
                                        .put(new JSONObject()
                                                .put("id", "gemini-2.5-pro")
                                                .put("label", "Gemini 2.5 Pro")
                                                .put("provider", "google")))))
                .put("workspaces", new JSONArray()
                        .put(new JSONObject()
                                .put("workspaceDir", "")
                                .put("name", "空路径应被过滤"))
                        .put(new JSONObject()
                                .put("workspaceDir", "D:\\work\\ShellMind")
                                .put("name", "ShellMind")
                                .put("active", true))
                        .put(new JSONObject()
                                .put("workspaceDir", "/Users/alice/projects/chem-engine/")
                                .put("name", "")
                                .put("active", false)));

        RemoteCodexChat.DesktopCatalogSnapshot snap = RemoteCodexChat.parseCreateCatalog(payload);
        assertFalse(snap.legacyServer);
        assertTrue(snap.hasAnyCreatableHost());

        // 排序：antigravity -> dsh -> codex -> 其余按原序 (claude, gemini-cli)
        assertEquals(5, snap.hosts.size());
        assertEquals("antigravity", snap.hosts.get(0).hostId);
        assertEquals("反重力", snap.hosts.get(0).displayName());
        assertTrue(snap.hosts.get(0).supportsCreateLive);
        assertEquals(1, snap.hosts.get(0).models.size());
        assertEquals("gemini-2.5-pro", snap.hosts.get(0).models.get(0).id);

        assertEquals("dsh", snap.hosts.get(1).hostId);
        assertEquals("DSH", snap.hosts.get(1).displayName());
        assertTrue(snap.hosts.get(1).supportsCreateLive);
        assertEquals(2, snap.hosts.get(1).models.size());
        assertEquals("openai", snap.hosts.get(1).models.get(0).provider);

        assertEquals("codex", snap.hosts.get(2).hostId);
        assertEquals("Codex", snap.hosts.get(2).displayName());
        assertFalse(snap.hosts.get(2).supportsCreateLive);
        assertEquals("Codex 暂不支持远程空会话创建", snap.hosts.get(2).createUnavailableReason);

        assertEquals("claude", snap.hosts.get(3).hostId);
        assertEquals("Claude Desktop", snap.hosts.get(3).displayName());
        assertEquals("gemini-cli", snap.hosts.get(4).hostId);
        assertEquals("Gemini CLI", snap.hosts.get(4).displayName());

        // 项目列表：空 workspaceDir 被过滤，name 为空从路径最后一段兜底
        assertEquals(2, snap.workspaces.size());
        assertEquals("D:\\work\\ShellMind", snap.workspaces.get(0).workspaceDir);
        assertEquals("ShellMind", snap.workspaces.get(0).name);
        assertTrue(snap.workspaces.get(0).active);

        assertEquals("/Users/alice/projects/chem-engine/", snap.workspaces.get(1).workspaceDir);
        assertEquals("chem-engine", snap.workspaces.get(1).name);
        assertFalse(snap.workspaces.get(1).active);

        // 弹窗默认选择逻辑：若 preferred 为不可用宿主，应自动退选第一个可用宿主
        RemoteCodexChat.CreatableHost defHost = NewDesktopSessionDialog.selectDefaultHost(snap.hosts, "codex");
        assertNotNull(defHost);
        assertEquals("antigravity", defHost.hostId);

        RemoteCodexChat.CreatableHost prefDsh = NewDesktopSessionDialog.selectDefaultHost(snap.hosts, "dsh");
        assertNotNull(prefDsh);
        assertEquals("dsh", prefDsh.hostId);

        assertEquals("D:\\work\\ShellMind",
                NewDesktopSessionDialog.resolveInitialWorkspaceDir(snap.workspaces, "d:/work/shellmind/"));
        assertEquals("",
                NewDesktopSessionDialog.resolveInitialWorkspaceDir(snap.workspaces, "C:/not-exist"));
    }

    @Test
    public void parseCreateCatalogDetectsLegacyServerAndHandlesEmptySafely() throws Exception {
        // 旧版电脑：有 groups 但没有任何一项带 supportsCreateLive 键
        JSONObject legacyPayload = new JSONObject()
                .put("ok", true)
                .put("groups", new JSONArray()
                        .put(new JSONObject()
                                .put("hostId", "antigravity")
                                .put("hostName", "Antigravity")
                                .put("callable", true))
                        .put(new JSONObject()
                                .put("hostId", "codex")
                                .put("hostName", "Codex")
                                .put("callable", true)));
        RemoteCodexChat.DesktopCatalogSnapshot legacySnap = RemoteCodexChat.parseCreateCatalog(legacyPayload);
        assertTrue("Groups missing supportsCreateLive must be detected as legacyServer", legacySnap.legacyServer);
        assertFalse(legacySnap.hasAnyCreatableHost());
        assertEquals(2, legacySnap.hosts.size());

        // 空输入安全兜底
        RemoteCodexChat.DesktopCatalogSnapshot nullSnap = RemoteCodexChat.parseCreateCatalog(null);
        assertFalse(nullSnap.legacyServer);
        assertTrue(nullSnap.hosts.isEmpty());
        assertTrue(nullSnap.workspaces.isEmpty());

        RemoteCodexChat.DesktopCatalogSnapshot emptySnap = RemoteCodexChat.parseCreateCatalog(new JSONObject());
        assertFalse(emptySnap.legacyServer);
        assertTrue(emptySnap.hosts.isEmpty());
        assertTrue(emptySnap.workspaces.isEmpty());
    }

    // ==================== 2. buildCreateRequestBody ====================

    @Test
    public void buildCreateRequestBodyFiltersOptionalFieldsAndValidatesRequired() {
        JSONObject minimal = RemoteCodexChat.buildCreateRequestBody(
                "  Antigravity ", "  帮我查一下单测报错  ", "", null, "   ", null, "");
        assertEquals("antigravity", minimal.optString("hostId"));
        assertEquals("帮我查一下单测报错", minimal.optString("text"));
        assertFalse(minimal.has("title"));
        assertFalse(minimal.has("workspaceDir"));
        assertFalse(minimal.has("model"));
        assertFalse(minimal.has("provider"));
        assertFalse(minimal.has("requestId"));

        JSONObject full = RemoteCodexChat.buildCreateRequestBody(
                "dsh", "写一个解析函数", "解析工具", "D:\\work\\ShellMind", "gpt-5.4", "openai", "req-001");
        assertEquals("dsh", full.optString("hostId"));
        assertEquals("写一个解析函数", full.optString("text"));
        assertEquals("解析工具", full.optString("title"));
        assertEquals("D:\\work\\ShellMind", full.optString("workspaceDir"));
        assertEquals("gpt-5.4", full.optString("model"));
        assertEquals("openai", full.optString("provider"));
        assertEquals("req-001", full.optString("requestId"));

        try {
            RemoteCodexChat.buildCreateRequestBody("", "你好", "", "", "", "", "");
            fail("Blank hostId must fail validation");
        } catch (IllegalArgumentException expected) {
            assertFalse(expected.getMessage().isEmpty());
        }
        try {
            RemoteCodexChat.buildCreateRequestBody("dsh", "   ", "", "", "", "", "");
            fail("Blank text must fail validation");
        } catch (IllegalArgumentException expected) {
            assertFalse(expected.getMessage().isEmpty());
        }
    }

    // ==================== 3. parseCreatedDesktopSession ====================

    @Test
    public void parseCreatedDesktopSessionParsesAntigravityAndDshAndRejectsInvalidResponses() throws Exception {
        // 1. Antigravity 异步开启成功（未同步回复）
        JSONObject agResp = new JSONObject()
                .put("ok", true)
                .put("hostId", "antigravity")
                .put("sessionId", "conv-ag-987654")
                .put("workspaceDir", "D:\\work\\ShellMind")
                .put("title", "修复手机端构建")
                .put("runState", "running")
                .put("deliveryId", "del-ag-1")
                .put("requestId", "req-ag-1")
                .put("completed", false)
                .put("idempotent", false);
        RemoteCodexChat.CreatedDesktopSession ag =
                RemoteCodexChat.parseCreatedDesktopSession(agResp, "antigravity", "req-ag-1");
        assertNotNull(ag.target);
        assertTrue(ag.target.ready());
        assertEquals("antigravity", ag.target.hostId);
        assertEquals("conv-ag-987654", ag.target.session);
        assertEquals("修复手机端构建", ag.target.title);
        assertEquals("", ag.target.summary);
        assertEquals("", ag.reply);
        assertFalse(ag.completed);
        assertEquals("del-ag-1", ag.deliveryId);
        assertEquals("req-ag-1", ag.requestId);

        // 2. DSH 同步返回 reply，且回退 conversationId
        JSONObject dshResp = new JSONObject()
                .put("ok", true)
                .put("hostId", "DSH")
                .put("conversationId", "dsh-sess-2026")
                .put("workspaceDir", "D:\\work\\ShellMind")
                .put("title", "DSH 快速答疑")
                .put("reply", "已经定位到问题并给出修改方案。")
                .put("deliveryId", "del-dsh-2")
                .put("requestId", "req-dsh-2")
                .put("completed", true)
                .put("idempotent", true)
                .put("notice", "已同步开启");
        RemoteCodexChat.CreatedDesktopSession dsh =
                RemoteCodexChat.parseCreatedDesktopSession(dshResp, "dsh", "req-dsh-2");
        assertEquals("dsh", dsh.target.hostId);
        assertEquals("dsh-sess-2026", dsh.target.session);
        assertEquals("已经定位到问题并给出修改方案。", dsh.reply);
        assertEquals("已经定位到问题并给出修改方案。", dsh.target.summary);
        assertTrue(dsh.completed);
        assertTrue(dsh.idempotent);
        assertEquals("已同步开启", dsh.notice);

        // 3. 拦截 ws: / strm_ 非法 sessionId
        assertInvalidCreatePayload(
                new JSONObject().put("ok", true).put("hostId", "dsh").put("sessionId", "ws:bad-1"),
                "dsh", "req-1");
        assertInvalidCreatePayload(
                new JSONObject().put("ok", true).put("hostId", "dsh").put("sessionId", "strm_12345"),
                "dsh", "req-1");
        assertInvalidCreatePayload(
                new JSONObject().put("ok", true).put("hostId", "dsh").put("sessionId", ""),
                "dsh", "req-1");

        // 4. 拦截 hostId 不一致
        assertInvalidCreatePayload(
                new JSONObject().put("ok", true).put("hostId", "codex").put("sessionId", "s-1"),
                "antigravity", "req-1");

        // 5. 拦截 requestId 不一致
        assertInvalidCreatePayload(
                new JSONObject().put("ok", true).put("hostId", "dsh").put("sessionId", "s-1").put("requestId", "req-other"),
                "dsh", "req-expected");

        // 6. 拦截 ok:false 与 null，并透传服务端 error
        try {
            RemoteCodexChat.parseCreatedDesktopSession(
                    new JSONObject().put("ok", false).put("error", "反重力窗口当前未登录"),
                    "antigravity", "req-1");
            fail("ok:false must throw");
        } catch (IllegalStateException expected) {
            assertEquals("反重力窗口当前未登录", expected.getMessage());
        }
        assertInvalidCreatePayload(null, "dsh", "req-1");
    }

    private static void assertInvalidCreatePayload(JSONObject payload, String hostId, String requestId) {
        try {
            RemoteCodexChat.parseCreatedDesktopSession(payload, hostId, requestId);
            fail("Expected invalid create payload to be rejected: " + payload);
        } catch (IllegalStateException expected) {
            assertNotNull(expected.getMessage());
            assertFalse(expected.getMessage().isEmpty());
        }
    }

    // ==================== 4. 裸路径摘要过滤 ====================

    @Test
    public void resolveDirectTargetMessagePreviewSkipsBareDiskPathsAndKeepsRealMessages() {
        // Windows 裸路径（普通、正斜杠、引号包裹）
        RemoteCodexChat.Target winPathIdle = new RemoteCodexChat.Target(
                "antigravity", "s-1", "E:\\360MoveData\\Users\\hp\\Desktop", "桌面整理",
                "idle", "2026-12-30T10:00:00Z", "Desktop", "E:\\360MoveData\\Users\\hp\\Desktop");
        assertEquals("", MobileRedesignViews.resolveDirectTargetMessagePreview(winPathIdle));

        RemoteCodexChat.Target winQuotedRunning = new RemoteCodexChat.Target(
                "dsh", "s-2", "C:\\Work\\ShellMind", "调试任务",
                "running", "2026-12-30T10:00:00Z", "ShellMind", "\"E:\\360MoveData\\Users\\hp\\Desktop\\report.pdf\"");
        assertEquals("正在回复中…", MobileRedesignViews.resolveDirectTargetMessagePreview(winQuotedRunning));

        RemoteCodexChat.Target winQuotedSpaces = new RemoteCodexChat.Target(
                "dsh", "s-3", "", "文件核对",
                "waiting", "2026-12-30T10:00:00Z", "", "'C:\\Program Files\\Demo App\\run.exe'");
        assertEquals("等待你确认下一步", MobileRedesignViews.resolveDirectTargetMessagePreview(winQuotedSpaces));

        // POSIX 裸路径（/Users /home /var /tmp /mnt /opt 及反引号包裹）
        for (String posixPath : Arrays.asList(
                "/Users/alice/projects/demo",
                "/home/dev/workspace/app.py",
                "/var/log/exoskeleton.log",
                "/tmp/output.json",
                "/mnt/data/chem/sample.cdxml",
                "`/opt/exoskeleton/bin/run`")) {
            RemoteCodexChat.Target t = new RemoteCodexChat.Target(
                    "codex", "s-posix", "", "任务标题", "idle", "", "", posixPath);
            assertEquals("Bare POSIX path should be skipped: " + posixPath,
                    "", MobileRedesignViews.resolveDirectTargetMessagePreview(t));
        }

        // 正常聊天摘要（含带路径的自然句子）必须完整保留
        RemoteCodexChat.Target sentenceWithPath = new RemoteCodexChat.Target(
                "antigravity", "s-ok-1", "D:\\work\\ShellMind", "修单测",
                "idle", "", "ShellMind", "已修改 D:\\work\\ShellMind\\RemoteCodexChat.java 并跑通全部测试");
        assertEquals("已修改 D:\\work\\ShellMind\\RemoteCodexChat.java 并跑通全部测试",
                MobileRedesignViews.resolveDirectTargetMessagePreview(sentenceWithPath));

        RemoteCodexChat.Target normalReply = new RemoteCodexChat.Target(
                "dsh", "s-ok-2", "", "路线咨询",
                "idle", "", "", "建议优先采用方案一，改动更小也更稳定。");
        assertEquals("建议优先采用方案一，改动更小也更稳定。",
                MobileRedesignViews.resolveDirectTargetMessagePreview(normalReply));

        // 统一消息卡片副标题也要兜底过滤历史缓存残留的裸路径
        RecentSpacesStore.SpaceEntry legacyCached = RecentSpacesStore.SpaceEntry.builder(
                        "direct:pc:antigravity:s-1", RecentSpacesStore.SpaceKind.DIRECT_HOST)
                .title("桌面整理")
                .subtitle("E:\\360MoveData\\Users\\hp\\Desktop")
                .build();
        assertEquals("随时继续对话", MobileRedesignViews.formatUnifiedCardSubtitle(legacyCached, "桌面整理"));
    }

    // ==================== 5. 分桶插入与初始消息缓存零重影 ====================

    @Test
    public void prependBucketPreservesExistingAndSeededMessagesGraduateCleanly() throws Exception {
        RemoteCodexChat.Target old1 = new RemoteCodexChat.Target(
                "antigravity", "ag-old-1", "D:\\work\\A", "旧对话 1", "idle", "2026-12-29T10:00:00Z", "A", "旧消息");
        RemoteCodexChat.Target old2 = new RemoteCodexChat.Target(
                "antigravity", "ag-old-2", "D:\\work\\B", "旧对话 2", "idle", "2026-12-28T10:00:00Z", "B", "更早消息");
        RemoteCodexChat.Target createdTarget = new RemoteCodexChat.Target(
                "antigravity", "ag-new-1", "D:\\work\\A", "新建对话", "running", "2026-12-30T12:00:00Z", "A", "");

        List<RemoteCodexChat.Target> merged =
                RemoteCodexChat.prependTargetToBucket(Arrays.asList(old1, old2), createdTarget);
        assertEquals(3, merged.size());
        assertEquals("ag-new-1", merged.get(0).session);
        assertEquals("ag-old-1", merged.get(1).session);
        assertEquals("ag-old-2", merged.get(2).session);

        // 写入初始消息缓存（含开场白与同步 reply）
        RemoteCodexChat.CreatedDesktopSession created = RemoteCodexChat.parseCreatedDesktopSession(
                new JSONObject()
                        .put("ok", true)
                        .put("hostId", "dsh")
                        .put("sessionId", "dsh-new-9")
                        .put("workspaceDir", "D:\\work\\ShellMind")
                        .put("title", "测试同步回复")
                        .put("reply", "你好，已为你开启新对话。")
                        .put("requestId", "req-seed-1")
                        .put("deliveryId", "del-seed-1")
                        .put("completed", true),
                "dsh", "req-seed-1");

        RemoteConversationState state = new RemoteConversationState();
        state.seedCreatedDesktopSession(created, "帮我看看今天的工作清单");
        List<RemoteCodexChat.Message> cached = state.getBestCachedMessages(created.target.key());
        assertEquals(2, cached.size());
        assertEquals("user", cached.get(0).role);
        assertEquals("帮我看看今天的工作清单", cached.get(0).text);
        assertTrue(cached.get(0).pendingSync);
        assertEquals("assistant", cached.get(1).role);
        assertEquals("你好，已为你开启新对话。", cached.get(1).text);
        assertTrue(cached.get(1).pendingSync);

        // 随后服务端正式历史到达，mergeServerPage 必须自动替换 pendingSync 种子，绝不产生双气泡
        LinkedHashMap<String, RemoteCodexChat.Message> store = new LinkedHashMap<>();
        for (RemoteCodexChat.Message m : cached) {
            store.put(m.id, m);
        }
        List<RemoteCodexChat.Message> serverPage = Arrays.asList(
                new RemoteCodexChat.Message("srv-u-1", "user", "user", "帮我看看今天的工作清单", "DSH", "req-seed-1", "del-seed-1"),
                new RemoteCodexChat.Message("srv-a-1", "assistant", "final_answer", "你好，已为你开启新对话。", "DSH"));
        RemoteConversationState.mergeServerPage(store, serverPage, false, true);
        assertEquals(2, store.size());
        assertTrue(store.containsKey("srv-u-1"));
        assertTrue(store.containsKey("srv-a-1"));
    }

    // ==================== 6. 源码守卫（零彩色 Emoji & 多入口接线到位） ====================

    @Test
    public void sourceGuardsVerifyZeroColorEmojiAndCompleteMultiEntryWiring() throws Exception {
        String dialogSrc = readRepoFile("app/src/main/java/io/github/shellmind/NewDesktopSessionDialog.java");
        String remoteChatSrc = readRepoFile("app/src/main/java/io/github/shellmind/RemoteCodexChat.java");
        String viewsSrc = readRepoFile("app/src/main/java/io/github/shellmind/MobileRedesignViews.java");
        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        String paneSrc = readRepoFile("app/src/main/java/io/github/shellmind/RemoteConversationPane.java");

        // 零彩色 Emoji 守卫
        assertFalse("NewDesktopSessionDialog must contain zero color emoji", MonoIcons.containsColorEmoji(dialogSrc));
        assertFalse("RemoteCodexChat must contain zero color emoji", MonoIcons.containsColorEmoji(remoteChatSrc));
        assertFalse("MobileRedesignViews must contain zero color emoji", MonoIcons.containsColorEmoji(viewsSrc));

        // 禁出现已废弃旧黑话
        for (String deprecated : ProductTruthRegistry.DEPRECATED_USER_FACING_TERMS) {
            assertFalse("Deprecated term in NewDesktopSessionDialog: " + deprecated,
                    dialogSrc.contains(deprecated));
        }

        // 协议与弹窗关键契约
        assertTrue(remoteChatSrc.contains("static final String CREATE = \"/api/exoskeleton/mobile/sessions/create\";"));
        assertTrue(remoteChatSrc.contains("DesktopCatalogSnapshot fetchCreateCatalog()"));
        assertTrue(remoteChatSrc.contains("CreatedDesktopSession createDesktopSession("));
        assertTrue(dialogSrc.contains("static void show("));
        assertTrue(dialogSrc.contains("新建电脑 AI 对话"));
        assertTrue(dialogSrc.contains("开启电脑新对话"));

        // MainActivity 接线：首页新建菜单置顶、独立新建流程、全局抽屉已连电脑时弹新建菜单
        assertTrue(mainSrc.contains("{\"new_desktop\", \"新建电脑 AI 对话\""));
        assertTrue(mainSrc.contains("{\"new_local\", \"新建随身助理对话\""));
        assertTrue(mainSrc.contains("void openNewDesktopSessionFlow("));
        assertTrue(mainSrc.contains("NewDesktopSessionDialog.show("));
        assertTrue(mainSrc.contains("st.seedCreatedDesktopSession(created, initialPrompt);"));
        assertTrue(mainSrc.contains("if (hasPairedConnectedDesktop()) {"));

        // RemoteConversationPane 接线：右上角更多菜单新建电脑对话 + 回调更新 recentSpaces 与直接切进新会话
        assertTrue(paneSrc.contains("\"新建电脑对话\""));
        assertTrue(paneSrc.contains("NewDesktopSessionDialog.showAndReturn("));
        assertTrue(paneSrc.contains("state.seedCreatedDesktopSession(created, initialPrompt);"));
        assertTrue(paneSrc.contains("select(target);"));
    }
}
