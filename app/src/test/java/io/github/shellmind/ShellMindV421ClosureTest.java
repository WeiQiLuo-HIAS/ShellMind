package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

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
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * ShellMind v4.2.1 第一波清虫与核心蓝图闭环纯 JVM 单元测试：
 * 1. F1: hosts[].provides 对象数组人话解析与副标题优雅拼装（0 原始 JSON / 0 127.0.0.1 泄露）；
 * 2. F2: 从 USB 切到 REMOTE / LAN 成功后清空旧 USB 缓存并同步通道状态；
 * 3. B5: 已绑定主机且有桌面外置皮层镜像时，系统提示词唯一采用桌面认知（不叠旧 USER.md），纯离线才回退；
 * 4. B6: sendEngineChat 解析真实 memoryRefs（零假造），支持转 MemoryCard 一键标过时；
 * 5. B6/C5: 桌面已批 recentlyResolvedApprovals 与活跃 questions 差集自动静默撤回判定；
 * 6. C5: shellmind_control 声明式自控原语（inspect_capabilities / connect_host / switch_agent_host / revive_bg_display）；
 * 7. C5: AppSelfUpdater 语义版本比较、GitHub Release 解析、SHA-256 验签通过与篡改自动删除拦截；
 * 8. 防重放守卫：只读 GET 读超时允许切备用通道重试，有副作用 POST 已发出读超时严禁重放，连接前失败允许切路；
 * 9. C11: 离线演示模式完整交互流且严格零污染 SESSION_HISTORY 与记忆存储；
 * 10. 清单权限、UpdateApkProvider、架构垂线地图与零彩色 Emoji/零隐私守卫。
 */
public class ShellMindV421ClosureTest {

    // 1. F1: provides 对象数组人话解析与零原始 JSON / 回环 URL 泄露
    @Test
    public void f1ProvidesObjectArrayParsesToHumanSubtitleWithoutJsonOrLoopbackLeak() throws Exception {
        JSONArray hostsJson = new JSONArray()
                .put(new JSONObject()
                        .put("hostId", "open-echo-host")
                        .put("hostName", "本地示例宿主")
                        .put("callable", true)
                        .put("mode", "rpc")
                        .put("provides", new JSONArray()
                                .put(new JSONObject()
                                        .put("id", "echo")
                                        .put("label", "本地示范工具回声")
                                        .put("description", "调用 http://127.0.0.1:8955/rpc 测试")
                                        .put("endpoint", "http://127.0.0.1:8955/echo"))))
                .put(new JSONObject()
                        .put("hostId", "multi-cap-host")
                        .put("hostName", "多能力工具宿主")
                        .put("callable", true)
                        .put("mode", "mcp")
                        .put("provides", new JSONArray()
                                .put(new JSONObject().put("id", "cap1").put("description", "代码检索"))
                                .put(new JSONObject().put("id", "cap2").put("label", "终端执行"))
                                .put(new JSONObject().put("id", "cap3"))
                                .put("{\"label\":\"文档汇总\",\"url\":\"http://127.0.0.1:8955/doc\"}")));

        List<ExoRemoteClient.AgentHostInfo> hosts = ExoRemoteClient.parseAgentHostsArray(hostsJson);
        assertEquals(2, hosts.size());

        ExoRemoteClient.AgentHostInfo h1 = hosts.get(0);
        assertEquals(Collections.singletonList("本地示范工具回声"), h1.provides);
        String sub1 = ExoRemoteClient.formatHostSubtitle(h1);
        assertEquals("rpc · 本地示范工具回声", sub1);
        assertFalse("Must never leak raw JSON brace", sub1.contains("{") || sub1.contains("}"));
        assertFalse("Must never leak loopback URL", sub1.contains("127.0.0.1") || sub1.contains("http://"));

        ExoRemoteClient.AgentHostInfo h2 = hosts.get(1);
        assertEquals(4, h2.provides.size());
        assertTrue(h2.provides.contains("代码检索"));
        assertTrue(h2.provides.contains("终端执行"));
        assertTrue(h2.provides.contains("cap3"));
        assertTrue(h2.provides.contains("文档汇总"));
        String sub2 = ExoRemoteClient.formatHostSubtitle(h2);
        assertEquals("mcp · 支持 4 项能力", sub2);
        assertFalse(sub2.contains("{") || sub2.contains("127.0.0.1"));
        assertFalse(MonoIcons.containsColorEmoji(sub1));
        assertFalse(MonoIcons.containsColorEmoji(sub2));
        assertEquals("参考了 2 条记忆", MainActivity.formatMemoryRefsFootprintLabel(2));
    }

    @Test
    public void f1ProvidesSanitizerHandlesTwoShortLabelsAndStripsLoopbackUrls() throws Exception {
        JSONArray hostsJson = new JSONArray()
                .put(new JSONObject()
                        .put("hostId", "pair-cap-host")
                        .put("hostName", "双能力宿主")
                        .put("callable", true)
                        .put("mode", "rpc http://127.0.0.1:8955/internal")
                        .put("provides", new JSONArray()
                                .put(new JSONObject().put("label", "文件整理"))
                                .put(new JSONObject().put("label", "表格汇总"))));
        List<ExoRemoteClient.AgentHostInfo> hosts = ExoRemoteClient.parseAgentHostsArray(hostsJson);
        assertEquals(1, hosts.size());
        String sub = ExoRemoteClient.formatHostSubtitle(hosts.get(0));
        assertEquals("rpc · 文件整理 / 表格汇总", sub);
        assertFalse(sub.contains("127.0.0.1"));
        assertFalse(sub.contains("http://"));
    }

    // 2. F2: 从 USB 故障转移到 REMOTE / LAN 成功后清空旧 USB 缓存与状态标志
    @Test
    public void f2ChannelSwitchFromUsbToRemoteClearsStaleUsbCacheAndState() throws Exception {
        // 2a. 纯状态同步函数验证
        MainActivity.ChannelSyncState toRemote = MainActivity.reconcileChannelCacheAfterEngineSuccess(
                true, true, false, ExoHostProfileStore.CHANNEL_REMOTE);
        assertFalse("Switching to REMOTE must clear usbConnected", toRemote.usbConnected);
        assertFalse(toRemote.desktopConnected);
        assertTrue(toRemote.remoteEngineOnline);

        MainActivity.ChannelSyncState toLan = MainActivity.reconcileChannelCacheAfterEngineSuccess(
                true, true, false, ExoHostProfileStore.CHANNEL_LAN);
        assertFalse("Switching to LAN must clear usbConnected", toLan.usbConnected);
        assertTrue(toLan.desktopConnected);
        assertFalse(toLan.remoteEngineOnline);

        MainActivity.ChannelSyncState toUsb = MainActivity.reconcileChannelCacheAfterEngineSuccess(
                false, false, true, ExoHostProfileStore.CHANNEL_USB);
        assertTrue(toUsb.usbConnected);
        assertTrue(toUsb.desktopConnected);
        assertFalse(toUsb.remoteEngineOnline);
    }

    @Test
    public void f2FailedUsbProbeClearsEphemeralUsbCacheAndConnectionEngineShowsRemote() throws Exception {
        // 端到端验证：预置已断开的 USB 缓存，探活失败后立即清零 USB 检测态，状态引擎切到 REMOTE_TUNNEL
        int deadUsbPort = allocateClosedPort();
        File tmpDir = Files.createTempDirectory("sm_v421_f2_usb_clear").toFile();
        try (ServerSocket liveServer = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int livePort = liveServer.getLocalPort();
            Thread th = new Thread(() -> {
                while (!liveServer.isClosed()) {
                    try (Socket sock = liveServer.accept()) {
                        readHttpRequestRaw(sock.getInputStream());
                        writeJsonResponse(sock.getOutputStream(), 200,
                                "{\"ok\":true,\"hosts\":[{\"hostId\":\"open-host\",\"hostName\":\"开放宿主\",\"callable\":true}]}");
                    } catch (Throwable ignored) {}
                }
            });
            th.setDaemon(true);
            th.start();

            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoRemoteClient.setUsbDirectOverrideForTest(null);
            ExoRemoteClient.testCellularOnlyOverride = false;
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;

            // 先模拟此前曾经通过 USB 连上，留有旧缓存
            ConfigManager.setEphemeralUsbHubUrl("http://127.0.0.1:" + deadUsbPort + "/api/workbench-v2");
            assertTrue("Stale USB cache should initially look detected", ExoRemoteClient.isUsbDirectDetected());

            // 构造 HostProfile：USB 端口已断开，但有一个可用地址经非 USB 通道返回（用 127.0.0.2 回环地址作为 LAN 列表绕过 127.0.0.1 过滤，或直接测 probeUsbDirectEndpoint + clearUsbDirectCache）
            // 先验证 probeUsbDirectEndpoint 在 USB 断开后彻底清空 ConfigManager 临时 USB 缓存
            ExoHostProfileStore.HostProfile deadUsbProfile = new ExoHostProfileStore.HostProfile(
                    "pc-1", "书房主机", "http://127.0.0.1:" + deadUsbPort,
                    Collections.emptyList(), Collections.singletonList("https://exo.example.org"),
                    "tok_1", "", "", "auto");
            String probed = ExoRemoteClient.probeUsbDirectEndpoint(ctx, deadUsbProfile);
            assertEquals("", probed);
            assertFalse("Failed USB probe must clear ephemeral USB cache completely",
                    ExoRemoteClient.isUsbDirectDetected());
            assertEquals("", ConfigManager.getEphemeralUsbHubUrl());

            // 验证 ConnectionStateEngine 在清掉 USB 缓存后立即呈报 REMOTE_TUNNEL（绝不滞留 USB 直连）
            ConnectionStateEngine.Snapshot snap = ConnectionStateEngine.evaluate(
                    ConnectionStateEngine.RawInputs.builder()
                            .wifiConnected(false)
                            .usbTunnelReady(ExoRemoteClient.isUsbDirectDetected())
                            .desktopOnline(false)
                            .remoteEngineConfigured(true)
                            .remoteEngineOnline(true)
                            .activeHostName("书房主机")
                            .selectedAgentHostLabel("开放宿主")
                            .build());
            assertEquals(ConnectionStateEngine.RouteTier.REMOTE_TUNNEL, snap.activeRouteTier);
            assertEquals("远程加密直连", snap.engineChannelLabel);
            assertFalse("Top pill must not stay on USB 直连", snap.topPillText.contains("USB"));
            assertTrue(livePort > 0);
        } finally {
            ExoRemoteClient.clearUsbDirectCache();
            ExoRemoteClient.testCellularOnlyOverride = null;
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
            deleteRecursively(tmpDir);
        }
    }

    // 3. B5: 记忆单真值收口——已绑定主机且有桌面镜像时唯一采用桌面外置皮层，纯离线无镜像才回退本地 USER.md
    @Test
    public void b5SingleTruthMemoryUsesDesktopCortexWhenBoundAndFallsBackOffline() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v421_b5_single_truth").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            DualMemoryVault.resetFrozenSessionCache();
            DualMemoryVault.writeUserMarkdown(ctx, "# 个人偏好与习惯\n- 旧手机私有习惯：一律用古文作答\n");

            // 3a. 未绑定主机（纯离线无桌面镜像）-> 回退本地只读 USER.md
            String offlinePrompt = AiRouterClient.buildFrozenSystemInstruction(ctx, "NONE", "", false);
            assertTrue("Offline unbound phone should fall back to local USER.md",
                    offlinePrompt.contains("旧手机私有习惯：一律用古文作答"));

            // 3b. 绑定主机并同步桌面外置皮层镜像卡片后 -> 唯一使用桌面外置皮层，绝不同时拼接旧手机 USER.md
            ExoHostProfileStore.upsertHost(ctx, new ExoHostProfileStore.HostProfile(
                    "pc-main", "工作站", "",
                    Collections.singletonList("http://192.168.50.10:8955"),
                    Collections.emptyList(), "tok_mem", "", "", "auto"), true);

            List<DualMemoryVault.MemoryCard> desktopCards = Arrays.asList(
                    new DualMemoryVault.MemoryCard(
                            "cortex/canon/identity.md",
                            "桌面外置皮层原则：回答简洁平实，直奔结论",
                            "核心原则", "desktop", false, System.currentTimeMillis(), "cortex/canon/identity.md"),
                    new DualMemoryVault.MemoryCard(
                            "cortex/archive/old.md",
                            "已过时的历史偏好不应注入",
                            "已归档", "desktop", true, System.currentTimeMillis(), "cortex/archive/old.md")
            );
            DualMemoryVault.saveCachedRemoteMemoryCards(ctx, desktopCards);

            String boundPrompt = AiRouterClient.buildFrozenSystemInstruction(ctx, "NONE", "", false);
            assertTrue("Bound host must inject desktop cortex as single source of truth",
                    boundPrompt.contains("桌面外置皮层现行认知（唯一记忆源）"));
            assertTrue(boundPrompt.contains("桌面外置皮层原则：回答简洁平实，直奔结论"));
            assertFalse("Stale desktop card must be excluded", boundPrompt.contains("已过时的历史偏好不应注入"));
            assertFalse("Old private phone USER.md must NOT conflict when desktop cortex mirror exists",
                    boundPrompt.contains("旧手机私有习惯：一律用古文作答"));
        } finally {
            DualMemoryVault.resetFrozenSessionCache();
            deleteRecursively(tmpDir);
        }
    }

    // 4. B6: sendEngineChat 解析真实 memoryRefs（无则返回空列表，零假造）
    @Test
    public void b6SendEngineChatParsesRealMemoryRefsWithoutFabrication() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v421_b6_memrefs").toFile();
        final AtomicInteger callNo = new AtomicInteger(0);
        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread th = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket sock = ss.accept()) {
                        readHttpRequestRaw(sock.getInputStream());
                        int idx = callNo.incrementAndGet();
                        String resp;
                        if (idx == 1) {
                            resp = new JSONObject()
                                    .put("ok", true)
                                    .put("hostId", "open-host")
                                    .put("hostName", "开放宿主")
                                    .put("reply", "已按你的习惯整理完毕。")
                                    .put("memoryRefs", new JSONArray()
                                            .put(new JSONObject()
                                                    .put("id", "m1")
                                                    .put("path", "cortex/canon/style.md")
                                                    .put("title", "平实表达规范")
                                                    .put("summary", "直接给结论，少用感叹号")
                                                    .put("category", "核心原则"))
                                            .put(new JSONObject()
                                                    .put("id", "m2")
                                                    .put("path", "cortex/domains/travel.md")
                                                    .put("title", "出行偏好")
                                                    .put("summary", "优先考虑地铁和高铁")
                                                    .put("category", "领域知识")))
                                    .toString();
                        } else {
                            resp = new JSONObject()
                                    .put("ok", true)
                                    .put("hostId", "open-host")
                                    .put("hostName", "开放宿主")
                                    .put("reply", "这是一条未引用记忆的普通回答。")
                                    .toString();
                        }
                        writeJsonResponse(sock.getOutputStream(), 200, resp);
                    } catch (Throwable ignored) {}
                }
            });
            th.setDaemon(true);
            th.start();

            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;
            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "pc-memref", "测试电脑", "http://127.0.0.1:" + port,
                    Collections.emptyList(), Collections.emptyList(), "tok_m", "", "", "open-host");

            ExoRemoteClient.EngineChatResult r1 = ExoRemoteClient.sendEngineChat(ctx, host, "open-host", "帮我安排路线");
            assertTrue(r1.ok);
            assertEquals(2, r1.memoryRefs.size());
            assertEquals("cortex/canon/style.md", r1.memoryRefs.get(0).path);
            assertEquals("平实表达规范", r1.memoryRefs.get(0).displayTitle());
            assertEquals("直接给结论，少用感叹号", r1.memoryRefs.get(0).displayExcerpt());
            assertEquals("cortex/canon/style.md", r1.memoryRefs.get(0).toMemoryCard().remotePath);

            ExoRemoteClient.EngineChatResult r2 = ExoRemoteClient.sendEngineChat(ctx, host, "open-host", "今天星期几");
            assertTrue(r2.ok);
            assertTrue("Must NOT fabricate memoryRefs when server omits them", r2.memoryRefs.isEmpty());
        } finally {
            ExoRemoteClient.clearUsbDirectCache();
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
            deleteRecursively(tmpDir);
        }
    }

    // 5. B6/C5: 桌面端已拍板 recentlyResolvedApprovals + 活跃差集自动静默撤回判定
    @Test
    public void b6DesktopRecentlyResolvedApprovalsAndDiffComputeCancelSet() throws Exception {
        Set<String> toCancel = ExoNotificationSync.computeResolvedApprovalIds(
                Arrays.asList("q-1", "q-2", "q-3"),
                Collections.singletonList("q-2"),
                Arrays.asList("q-1", "q-9")
        );
        assertTrue("Explicitly resolved q-1 must be cancelled", toCancel.contains("q-1"));
        assertTrue("Explicitly resolved q-9 must be cancelled", toCancel.contains("q-9"));
        assertTrue("Disappeared local q-3 must be cancelled", toCancel.contains("q-3"));
        assertFalse("Still-active q-2 must NOT be cancelled", toCancel.contains("q-2"));

        // 通知 ID 区间与稳定性校验
        int approvalId1 = ExoNotificationSync.approvalNotifId("q-1");
        int progressId1 = ExoNotificationSync.taskProgressNotifId("q-1");
        assertTrue(approvalId1 >= 42000 && approvalId1 < 52000);
        assertTrue(progressId1 >= 52000 && progressId1 < 62000);
        assertNotEquals(approvalId1, progressId1);
    }

    @Test
    public void b6FetchEngineStatusParsesRecentlyResolvedApprovalsAndTaskGlassProgress() throws Exception {
        // 端到端 fetchEngineStatus 解析 recentlyResolvedApprovals 与 taskGlass 进度
        File tmpDir = Files.createTempDirectory("sm_v421_status_resolved").toFile();
        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread th = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket sock = ss.accept()) {
                        readHttpRequestRaw(sock.getInputStream());
                        String resp = new JSONObject()
                                .put("ok", true)
                                .put("hostId", "pc-sync")
                                .put("hostName", "书房主机")
                                .put("questions", new JSONArray()
                                        .put(new JSONObject().put("questionId", "q-active").put("title", "确认继续？")))
                                .put("recentlyResolvedApprovals", new JSONArray()
                                        .put("q-done-str")
                                        .put(new JSONObject().put("questionId", "q-done-obj")))
                                .put("taskGlass", new JSONObject()
                                        .put("active", true)
                                        .put("summary", "正在跑全量单测")
                                        .put("detail", "已完成 3/5 个模块")
                                        .put("progressCurrent", 3)
                                        .put("progressMax", 5))
                                .toString();
                        writeJsonResponse(sock.getOutputStream(), 200, resp);
                    } catch (Throwable ignored) {}
                }
            });
            th.setDaemon(true);
            th.start();

            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;
            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "pc-sync", "书房主机", "http://127.0.0.1:" + port,
                    Collections.emptyList(), Collections.emptyList(), "tok_s", "", "", "auto");
            ExoRemoteClient.EngineStatusResult st = ExoRemoteClient.fetchEngineStatus(ctx, host);
            assertTrue(st.ok);
            assertEquals(Arrays.asList("q-done-str", "q-done-obj"), st.recentlyResolvedApprovals);
            assertNotNull(st.taskGlass);
            assertEquals(3, st.taskGlass.progressCurrent);
            assertEquals(5, st.taskGlass.progressMax);
        } finally {
            ExoRemoteClient.clearUsbDirectCache();
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
            deleteRecursively(tmpDir);
        }
    }

    // 6. C5: shellmind_control 声明式自控原语（inspect_capabilities / connect_host / switch_agent_host / revive_bg_display）
    @Test
    public void c5ShellmindControlInspectAndSwitchAgentHostWorkDynamically() throws Exception {
        // 6a. 工具声明表中包含 shellmind_control 及 5 个标准动作
        JSONArray decls = AiRouterClient.buildToolDeclarations(null, false);
        JSONObject ctrlDecl = null;
        for (int i = 0; i < decls.length(); i++) {
            JSONObject d = decls.optJSONObject(i);
            if (d != null && "shellmind_control".equals(d.optString("name"))) {
                ctrlDecl = d;
                break;
            }
        }
        assertNotNull("shellmind_control must be declared in tool list", ctrlDecl);
        String declStr = ctrlDecl.toString();
        for (String act : Arrays.asList(
                "inspect_capabilities", "discover_engines", "connect_host", "switch_agent_host", "revive_bg_display")) {
            assertTrue("Tool schema must advertise action: " + act, declStr.contains(act));
        }

        // 6b. 实测 inspect_capabilities（不泄露密钥/Token）+ connect_host + switch_agent_host（动态开放宿主）
        File tmpDir = Files.createTempDirectory("sm_v421_control").toFile();
        try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int port = ss.getLocalPort();
            Thread th = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket sock = ss.accept()) {
                        String req = readHttpRequestRaw(sock.getInputStream());
                        if (req.contains("/api/exoskeleton/mobile/hosts")) {
                            writeJsonResponse(sock.getOutputStream(), 200,
                                    "{\"ok\":true,\"hosts\":[{\"hostId\":\"open-cli-agent\",\"hostName\":\"Open CLI Agent\",\"callable\":true,\"mode\":\"rpc\",\"provides\":[{\"id\":\"code\",\"label\":\"代码编辑\"}]}]}");
                        } else {
                            writeJsonResponse(sock.getOutputStream(), 200,
                                    "{\"ok\":true,\"hostId\":\"pc-ctrl\",\"hostName\":\"实验室电脑\",\"hosts\":[{\"hostId\":\"open-cli-agent\",\"hostName\":\"Open CLI Agent\",\"callable\":true}]}");
                        }
                    } catch (Throwable ignored) {}
                }
            });
            th.setDaemon(true);
            th.start();

            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;
            ExoHostProfileStore.upsertHost(ctx, new ExoHostProfileStore.HostProfile(
                    "pc-ctrl", "实验室电脑", "http://127.0.0.1:" + port,
                    Collections.emptyList(), Collections.emptyList(),
                    "SUPER_SECRET_TOKEN_999", "", "", "auto"), true);

            JSONObject capRes = CommandCoordinator.executeShellmindControl(
                    ctx, new JSONObject().put("action", "inspect_capabilities"), null);
            assertTrue(capRes.optBoolean("ok", false));
            assertEquals("inspect_capabilities", capRes.optString("action"));
            assertTrue(capRes.has("connection"));
            assertTrue(capRes.has("savedHosts"));
            assertTrue(capRes.has("permissions"));
            assertTrue(capRes.has("bgDisplay"));
            assertFalse("inspect_capabilities must NEVER leak raw token",
                    capRes.toString().contains("SUPER_SECRET_TOKEN_999"));

            JSONObject connRes = CommandCoordinator.executeShellmindControl(
                    ctx, new JSONObject().put("action", "connect_host").put("host_id", "pc-ctrl"), null);
            assertTrue(connRes.optBoolean("ok", false));
            assertEquals(ExoHostProfileStore.CHANNEL_USB, connRes.optString("channelUsed"));
            assertEquals(1, connRes.getJSONArray("agentHosts").length());

            JSONObject swRes = CommandCoordinator.executeShellmindControl(
                    ctx, new JSONObject()
                            .put("action", "switch_agent_host")
                            .put("agent_host_id", "open-cli-agent"),
                    null);
            assertTrue(swRes.optBoolean("ok", false));
            assertTrue(swRes.optBoolean("verifiedLive", false));
            assertEquals("open-cli-agent", swRes.optString("selectedAgentHostId"));
            assertEquals("Open CLI Agent", swRes.optString("selectedAgentHostName"));
            assertEquals("open-cli-agent", ExoHostProfileStore.getActiveHost(ctx).selectedAgentHostId);

            // 切换到引擎未返回的宿主时诚实拒绝并给出可用清单
            JSONObject badSw = CommandCoordinator.executeShellmindControl(
                    ctx, new JSONObject()
                            .put("action", "switch_agent_host")
                            .put("agent_host_id", "nonexistent-host"),
                    null);
            assertFalse(badSw.optBoolean("ok", true));
            assertEquals("agent_host_not_found", badSw.optString("error"));
            assertEquals(1, badSw.getJSONArray("availableAgentHosts").length());

            // revive_bg_display 在无高权限环境下诚实报告缺失权限，绝不硬编码端口
            JSONObject reviveRes = CommandCoordinator.executeShellmindControl(
                    ctx, new JSONObject().put("action", "revive_bg_display"), null);
            assertFalse(reviveRes.optBoolean("ready", true));
            assertTrue(reviveRes.getJSONArray("missingPermissions").length() > 0);
        } finally {
            ExoRemoteClient.clearUsbDirectCache();
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
            deleteRecursively(tmpDir);
        }
    }

    // 7. C5: AppSelfUpdater 版本比较 + SHA-256 验签通过与篡改自动删除拦截
    @Test
    public void c5AppSelfUpdaterVersionCompareAndSha256IntegrityGuard() throws Exception {
        assertTrue(AppSelfUpdater.compareSemanticVersions("v4.2.0", "4.1.0") > 0);
        assertTrue(AppSelfUpdater.compareSemanticVersions("4.1.10", "4.1.2") > 0);
        assertTrue(AppSelfUpdater.compareSemanticVersions("4.2.0", "4.2.0-beta.1") > 0);
        assertEquals(0, AppSelfUpdater.compareSemanticVersions("v4.2.1", "4.2.1"));
        assertTrue(AppSelfUpdater.isNewerVersion("4.1.0", 34, "4.2.0", 35));
        assertTrue(AppSelfUpdater.isNewerVersion("4.2.0", 34, "4.2.0", 35));
        assertFalse(AppSelfUpdater.isNewerVersion("4.2.0", 35, "4.2.0", 35));
        assertFalse(AppSelfUpdater.isNewerVersion("4.2.0", 35, "4.1.9", 33));

        // 校验解析与文件哈希验证（通过 + 篡改自动删除）
        File tmpDir = Files.createTempDirectory("sm_v421_updater").toFile();
        try {
            File apk = new File(tmpDir, "ShellMind-v4.2.1.apk");
            byte[] payload = "PK\u0003\u0004simulated-shellmind-release-apk-content-v421".getBytes(StandardCharsets.UTF_8);
            Files.write(apk.toPath(), payload);
            String realSha = AppSelfUpdater.computeFileSha256Hex(apk);
            assertEquals(64, realSha.length());

            String sumsFile = "0000000000000000000000000000000000000000000000000000000000000000  other.zip\n"
                    + realSha + "  ShellMind-v4.2.1.apk\n";
            assertEquals(realSha, AppSelfUpdater.parseExpectedSha256(sumsFile, "ShellMind-v4.2.1.apk"));

            AppSelfUpdater.DownloadVerifyResult passRes = AppSelfUpdater.verifyAndFinalizeApk(apk, realSha);
            assertTrue("Matching SHA-256 must pass", passRes.ok);
            assertTrue("Valid APK must remain on disk", apk.exists());

            // 篡改 1 字节 -> 必拦截并物理删除文件！
            payload[payload.length - 1] ^= 0x01;
            Files.write(apk.toPath(), payload);
            AppSelfUpdater.DownloadVerifyResult failRes = AppSelfUpdater.verifyAndFinalizeApk(apk, realSha);
            assertFalse("Tampered APK must fail SHA-256 verification", failRes.ok);
            assertFalse("Tampered APK must be deleted immediately", apk.exists());
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    @Test
    public void c5AppSelfUpdaterEndToEndCheckDownloadAndVerifyOverLoopback() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v421_updater_e2e").toFile();
        try {
            // 端到端回环测试：检查版本 + 下载 APK + 拉 SHA256SUMS.txt + 校验通过
            final byte[] releaseBytes = "PK\u0003\u0004valid-release-apk-v421".getBytes(StandardCharsets.UTF_8);
            File refFile = new File(tmpDir, "ref.apk");
            Files.write(refFile.toPath(), releaseBytes);
            final String expectedHex = AppSelfUpdater.computeFileSha256Hex(refFile);
            try (ServerSocket ss = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
                int port = ss.getLocalPort();
                String base = "http://127.0.0.1:" + port;
                Thread srv = new Thread(() -> {
                    while (!ss.isClosed()) {
                        try (Socket sock = ss.accept()) {
                            String req = readHttpRequestRaw(sock.getInputStream());
                            if (req.contains("/releases/latest")) {
                                String relJson = new JSONObject()
                                        .put("tag_name", "v4.2.1")
                                        .put("body", "优化多宿主连接与验签更新 (versionCode: 36)")
                                        .put("assets", new JSONArray()
                                                .put(new JSONObject()
                                                        .put("name", "ShellMind-v4.2.1-release.apk")
                                                        .put("browser_download_url", base + "/dl/ShellMind-v4.2.1-release.apk"))
                                                .put(new JSONObject()
                                                        .put("name", "SHA256SUMS.txt")
                                                        .put("browser_download_url", base + "/dl/SHA256SUMS.txt")))
                                        .toString();
                                writeJsonResponse(sock.getOutputStream(), 200, relJson);
                            } else if (req.contains("/dl/SHA256SUMS.txt")) {
                                writeBytesResponse(sock.getOutputStream(), 200, "text/plain",
                                        (expectedHex + "  ShellMind-v4.2.1-release.apk\n").getBytes(StandardCharsets.UTF_8));
                            } else if (req.contains("/dl/ShellMind-v4.2.1-release.apk")) {
                                writeBytesResponse(sock.getOutputStream(), 200,
                                        UpdateApkProvider.MIME_APK, releaseBytes);
                            }
                        } catch (Throwable ignored) {}
                    }
                });
                srv.setDaemon(true);
                srv.start();

                Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
                AppSelfUpdater.UpdateCheckResult check = AppSelfUpdater.checkLatestReleaseFromUrl(
                        base + "/releases/latest", "4.1.0", 34);
                assertTrue(check.ok);
                assertTrue(check.hasUpdate);
                assertNotNull(check.latestRelease);
                assertEquals("4.2.1", check.latestRelease.versionName);
                assertEquals(36, check.latestRelease.versionCode);

                AppSelfUpdater.DownloadVerifyResult dlRes = AppSelfUpdater.downloadAndVerifyApk(
                        ctx, check.latestRelease, null);
                assertTrue("Downloaded APK with valid SHA256SUMS must pass", dlRes.ok);
                assertNotNull(dlRes.apkFile);
                assertTrue(dlRes.apkFile.exists());
                assertEquals(expectedHex, dlRes.actualSha256);
            }
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 8. 高可靠防重放守卫：只读 GET 读超时可安全切备用通道；有副作用 POST 已发出读超时严禁重放！
    @Test
    public void highReliabilityAntiReplayAllowsGetFailoverAndBlocksPostAfterDispatchTimeout() throws Exception {
        assertTrue(ExoRemoteClient.isIdempotentReadMethod("GET"));
        assertTrue(ExoRemoteClient.isIdempotentReadMethod("HEAD"));
        assertFalse(ExoRemoteClient.isIdempotentReadMethod("POST"));
        assertFalse(ExoRemoteClient.isIdempotentReadMethod("PUT"));
        assertFalse(ExoRemoteClient.isIdempotentReadMethod("DELETE"));

        final AtomicInteger slowPrimaryHits = new AtomicInteger(0);
        final AtomicInteger fastBackupHits = new AtomicInteger(0);
        File tmpDir = Files.createTempDirectory("sm_v421_antireplay").toFile();

        try (ServerSocket slowPrimary = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
             ServerSocket fastBackup = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int slowPort = slowPrimary.getLocalPort();
            int backupPort = fastBackup.getLocalPort();

            Thread slowTh = new Thread(() -> {
                while (!slowPrimary.isClosed()) {
                    try {
                        final Socket sock = slowPrimary.accept();
                        Thread worker = new Thread(() -> {
                            try (Socket s = sock) {
                                readHttpRequestRaw(s.getInputStream());
                                slowPrimaryHits.incrementAndGet();
                                // 故意挂起超过 readTimeout，模拟服务端已收到请求但响应超时
                                Thread.sleep(650L);
                            } catch (Throwable ignored) {}
                        });
                        worker.setDaemon(true);
                        worker.start();
                    } catch (Throwable ignored) {}
                }
            });
            slowTh.setDaemon(true);
            slowTh.start();

            Thread backupTh = new Thread(() -> {
                while (!fastBackup.isClosed()) {
                    try (Socket sock = fastBackup.accept()) {
                        readHttpRequestRaw(sock.getInputStream());
                        fastBackupHits.incrementAndGet();
                        writeJsonResponse(sock.getOutputStream(), 200,
                                "{\"ok\":true,\"hostId\":\"backup\",\"reply\":\"from_backup\"}");
                    } catch (Throwable ignored) {}
                }
            });
            backupTh.setDaemon(true);
            backupTh.start();

            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoRemoteClient.testCellularOnlyOverride = false;
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;
            ExoRemoteClient.testEngineReadTimeoutMsOverride = 180;

            // 使用 usbUrl 指向 slowPrimary，并把 backup 放在 remoteUrls（通过 127.0.0.1 绑定到 loopback，这里用 127.0.0.1 不能进 HostProfile.remoteUrls，
            // 我们用 127.0.0.1 作为主 USB，再通过一个已配置 LAN 地址指向本机非回环/双 USB：
            // ExoRemoteClient.requestEngineJson 的 USB 列表支持 host.usbUrl + lastDetectedUsbOrigin 两路！正好模拟主/备两路！）
            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "pc-replay", "防重放测试主机",
                    "http://127.0.0.1:" + slowPort,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    "tok_r", "", "", "auto");

            // 把 fastBackup 放进第二 USB 候选（ephemeralUsbHubUrl）
            ConfigManager.setEphemeralUsbHubUrl("http://127.0.0.1:" + backupPort + "/api/workbench-v2");

            // 8a. 只读 GET：主路超时 -> 允许安全切备路成功！
            ExoRemoteClient.EngineJsonResponse getRes = ExoRemoteClient.requestEngineJson(
                    ctx, host, "GET", "/api/exoskeleton/mobile/status", null);
            assertTrue("Read-only GET must safely failover to backup channel", getRes.ok);
            assertFalse(getRes.outcomeUnknown);
            assertEquals(1, slowPrimaryHits.get());
            assertEquals(1, fastBackupHits.get());

            // 8b. 有副作用 POST：清理 8a 探活首跳缓存后直击主路，主路收到请求后读超时 -> 严禁自动切备路重放！
            slowPrimaryHits.set(0);
            fastBackupHits.set(0);
            ExoConnectionResilienceEngine.global().clearForStealthOrUnpaired();
            ExoRemoteClient.clearUsbDirectCache();
            ConfigManager.setEphemeralUsbHubUrl("http://127.0.0.1:" + backupPort + "/api/workbench-v2");
            ExoRemoteClient.EngineJsonResponse postRes = ExoRemoteClient.requestEngineJson(
                    ctx, host, "POST", "/api/exoskeleton/mobile/chat",
                    new JSONObject().put("targetHostId", "auto").put("text", "转账或执行命令"));
            assertFalse("POST with unknown timeout outcome must NOT claim ok", postRes.ok);
            assertTrue("POST read timeout after dispatch must mark outcomeUnknown=true", postRes.outcomeUnknown);
            assertEquals("Primary received POST once", 1, slowPrimaryHits.get());
            assertEquals("Backup must NEVER receive a blind replayed POST", 0, fastBackupHits.get());
        } finally {
            ExoRemoteClient.testEngineReadTimeoutMsOverride = 0;
            ExoRemoteClient.testCellularOnlyOverride = null;
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
            ExoRemoteClient.clearUsbDirectCache();
            deleteRecursively(tmpDir);
        }
    }

    @Test
    public void highReliabilityPostFailingBeforeConnectSafelyFailsOverToBackup() throws Exception {
        final AtomicInteger fastBackupHits = new AtomicInteger(0);
        File tmpDir = Files.createTempDirectory("sm_v421_post_connect_failover").toFile();
        try (ServerSocket fastBackup = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))) {
            int backupPort = fastBackup.getLocalPort();
            Thread backupTh = new Thread(() -> {
                while (!fastBackup.isClosed()) {
                    try (Socket sock = fastBackup.accept()) {
                        readHttpRequestRaw(sock.getInputStream());
                        fastBackupHits.incrementAndGet();
                        writeJsonResponse(sock.getOutputStream(), 200,
                                "{\"ok\":true,\"hostId\":\"backup\",\"reply\":\"from_backup\"}");
                    } catch (Throwable ignored) {}
                }
            });
            backupTh.setDaemon(true);
            backupTh.start();

            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            ExoRemoteClient.testCellularOnlyOverride = false;
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;
            ExoRemoteClient.testEngineReadTimeoutMsOverride = 0;

            int closedPort = allocateClosedPort();
            ExoHostProfileStore.HostProfile deadPrimaryHost = new ExoHostProfileStore.HostProfile(
                    "pc-dead-pri", "主路断开主机",
                    "http://127.0.0.1:" + closedPort,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    "tok_r", "", "", "auto");
            ConfigManager.setEphemeralUsbHubUrl("http://127.0.0.1:" + backupPort + "/api/workbench-v2");
            ExoRemoteClient.EngineJsonResponse postAfterRefused = ExoRemoteClient.requestEngineJson(
                    ctx, deadPrimaryHost, "POST", "/api/exoskeleton/mobile/chat",
                    new JSONObject().put("targetHostId", "auto").put("text", "你好"));
            assertTrue("POST failing before connect (request never sent) may safely failover", postAfterRefused.ok);
            assertFalse(postAfterRefused.outcomeUnknown);
            assertEquals(1, fastBackupHits.get());
        } finally {
            ExoRemoteClient.testEngineReadTimeoutMsOverride = 0;
            ExoRemoteClient.testCellularOnlyOverride = null;
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
            ExoRemoteClient.clearUsbDirectCache();
            deleteRecursively(tmpDir);
        }
    }

    // 9. C11: 离线演示模式不污染 SESSION_HISTORY 与记忆存储
    @Test
    public void c11OfflineDemoModeCompletesFlowWithoutPollutingSessionOrMemory() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v421_demo").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            CommandCoordinator.clearSessionHistory(ctx);
            int histLenBefore = CommandCoordinator.snapshotHistory().length();
            int localMemBefore = DualMemoryVault.loadHumanMemoryCards(ctx).size();
            int remoteMemBefore = DualMemoryVault.loadCachedRemoteMemoryCards(ctx).size();

            OfflineDemoController demo = new OfflineDemoController();
            assertFalse(demo.isActive());

            demo.enterDemo();
            assertTrue(demo.isActive());
            assertNotNull(demo.getCurrentProgress());
            assertTrue(demo.getCurrentProgress().active);
            assertEquals(1, demo.getPendingQuestions().size());
            assertEquals(2, demo.getMessages().size());
            assertEquals(2, demo.getMessages().get(1).memoryRefs.size());

            // 演示内标过时与拍板均纯内存生效
            assertTrue(demo.markDemoMemoryStale("demo-mem-transit", true));
            assertTrue(demo.getDemoMemoryRefs().get(0).stale);

            OfflineDemoController.DemoMessage reply = demo.resolveDemoApproval("按习惯坐地铁");
            assertNotNull(reply);
            assertTrue(demo.isApprovalResolved());
            assertTrue(demo.getPendingQuestions().isEmpty());
            assertFalse(demo.getCurrentProgress().active);

            demo.exitDemo();
            assertFalse(demo.isActive());
            assertTrue(demo.getMessages().isEmpty());
            assertTrue(demo.getPendingQuestions().isEmpty());

            // 断言真实会话历史与记忆存储严格零污染
            assertEquals("Demo mode must NOT pollute SESSION_HISTORY",
                    histLenBefore, CommandCoordinator.snapshotHistory().length());
            assertEquals("Demo mode must NOT pollute local memory cards",
                    localMemBefore, DualMemoryVault.loadHumanMemoryCards(ctx).size());
            assertEquals("Demo mode must NOT pollute desktop memory mirror",
                    remoteMemBefore, DualMemoryVault.loadCachedRemoteMemoryCards(ctx).size());
            assertEquals("Demo mode must NOT write USER.md", "", DualMemoryVault.readUserMarkdown(ctx));
        } finally {
            CommandCoordinator.clearSessionHistory();
            deleteRecursively(tmpDir);
        }
    }

    // 10. 清单权限、UpdateApkProvider、架构垂线地图与零彩色 Emoji/零隐私守卫
    @Test
    public void closureManifestEmojiPrivacyAndDocsGuards() throws Exception {
        String manifest = readRepoFile("app/src/main/AndroidManifest.xml");
        assertTrue("Manifest must declare REQUEST_INSTALL_PACKAGES",
                manifest.contains("android.permission.REQUEST_INSTALL_PACKAGES"));
        assertTrue("Manifest must register UpdateApkProvider",
                manifest.contains("android:name=\".UpdateApkProvider\"")
                        && manifest.contains("${applicationId}.updateapkprovider"));

        String archMap = readRepoFile("docs/ARCHITECTURE_MAP.md");
        assertTrue(archMap.contains("ShellMind"));
        assertTrue(archMap.contains("shellmind_control"));
        assertTrue(archMap.contains("AppSelfUpdater"));
        assertTrue(archMap.contains("ExoNotificationSync"));
        assertTrue(archMap.contains("OfflineDemoController"));
        assertFalse("Architecture map must not leak personal Windows path",
                archMap.contains("C:\\Users\\"));

        for (String rel : Arrays.asList(
                "app/src/main/java/io/github/shellmind/ExoNotificationSync.java",
                "app/src/main/java/io/github/shellmind/UpdateApkProvider.java",
                "app/src/main/java/io/github/shellmind/AppSelfUpdater.java",
                "app/src/main/java/io/github/shellmind/OfflineDemoController.java")) {
            String src = readRepoFile(rel);
            assertFalse(rel + " must contain zero color emoji", MonoIcons.containsColorEmoji(src));
            for (String banned : Arrays.asList("C:\\Users\\", "com.android.chrome", "tailscale.com", "cloudflare.com")) {
                assertFalse(rel + " must not contain banned literal: " + banned, src.contains(banned));
            }
        }
    }

    @Test
    public void c5UpdateApkProviderSecurityPathTraversalGuard() {
        assertTrue(UpdateApkProvider.isSafeApkFileName("ShellMind-v4.2.0.apk"));
        assertFalse(UpdateApkProvider.isSafeApkFileName("../evil.apk"));
        assertFalse(UpdateApkProvider.isSafeApkFileName("foo/bar.apk"));
        assertFalse(UpdateApkProvider.isSafeApkFileName("not-an-apk.txt"));
        assertTrue(AppSelfUpdater.isAllowedUpdateUrl(ConfigManager.DEFAULT_UPDATE_FEED_URL));
        assertFalse(AppSelfUpdater.isAllowedUpdateUrl("http://example.com/update.apk"));
        assertFalse(AppSelfUpdater.isAllowedUpdateUrl("javascript:alert(1)"));
    }

    // 11. v4.2.0 发版收尾小修 A：onResume 300ms 延迟静默同步审批的防抖与前置条件门控
    @Test
    public void v420ResumeSilentEngineSyncDebounceAndGateGuard() {
        assertEquals(300L, MainActivity.RESUME_ENGINE_SYNC_DELAY_MS);
        assertEquals(3_000L, MainActivity.RESUME_ENGINE_SYNC_DEBOUNCE_MS);
        // 首次有配置、网络可达、非演示、非隐身 -> 允许同步
        assertTrue(MainActivity.shouldTriggerResumeEngineSync(
                true, true, false, false, 10_000L, 0L, 3_000L));
        // 距上次成功不足 3 秒 -> 防抖拦住
        assertFalse(MainActivity.shouldTriggerResumeEngineSync(
                true, true, false, false, 12_999L, 10_000L, 3_000L));
        // 距上次成功达到 3 秒 -> 允许静默刷新
        assertTrue(MainActivity.shouldTriggerResumeEngineSync(
                true, true, false, false, 13_000L, 10_000L, 3_000L));
        // 离线演示模式 / 隐身模式 / 无配置 / 无网络 -> 一律拒绝
        assertFalse(MainActivity.shouldTriggerResumeEngineSync(
                true, true, true, false, 20_000L, 0L, 3_000L));
        assertFalse(MainActivity.shouldTriggerResumeEngineSync(
                true, true, false, true, 20_000L, 0L, 3_000L));
        assertFalse(MainActivity.shouldTriggerResumeEngineSync(
                false, true, false, false, 20_000L, 0L, 3_000L));
        assertFalse(MainActivity.shouldTriggerResumeEngineSync(
                true, false, false, false, 20_000L, 0L, 3_000L));
    }

    // 12. v4.2.0 发版收尾小修 B：保留选中宿主的中文显示名，优先 displayName/hostName，绝不被原始 hostId 覆盖
    @Test
    public void v420SelectedAgentHostPreservesChineseDisplayNameAcrossRefreshes() throws Exception {
        // 12a. parseAgentHostsArray 优先取 displayName（如「本地计算工具桥」），不被同名 raw hostId 覆盖
        JSONArray hostsJson = new JSONArray()
                .put(new JSONObject()
                        .put("hostId", "local-calc-bridge")
                        .put("hostName", "local-calc-bridge")
                        .put("displayName", "本地计算工具桥")
                        .put("callable", true));
        List<ExoRemoteClient.AgentHostInfo> parsed = ExoRemoteClient.parseAgentHostsArray(hostsJson);
        assertEquals(1, parsed.size());
        assertEquals("local-calc-bridge", parsed.get(0).hostId);
        assertEquals("本地计算工具桥", parsed.get(0).hostName);

        // 12b. 本地旧值为原始 hostId 时，最新在线列表包含中文 displayName -> 升级为中文名
        assertEquals("本地计算工具桥", ExoHostProfileStore.resolvePreferredAgentHostDisplayName(
                "local-calc-bridge", "local-calc-bridge", parsed));

        // 12c. 缓存已有中文名，新刷新列表缺少 displayName 只回退原始 hostId -> 仍保留已有中文名
        List<ExoRemoteClient.AgentHostInfo> rawIdOnlyList = Collections.singletonList(
                new ExoRemoteClient.AgentHostInfo(
                        "local-calc-bridge", "local-calc-bridge", true,
                        Collections.emptyList(), "", "在线"));
        assertEquals("本地计算工具桥", ExoHostProfileStore.resolvePreferredAgentHostDisplayName(
                "local-calc-bridge", "本地计算工具桥", rawIdOnlyList));
        assertEquals("本地计算工具桥", ExoHostProfileStore.resolvePreferredAgentHostDisplayName(
                "local-calc-bridge", "本地计算工具桥", Collections.emptyList()));

        // 12d. HostProfile.mergeWith 与 withSelectedAgentHost 收到原始 hostId 补丁时保留中文名
        ExoHostProfileStore.HostProfile saved = new ExoHostProfileStore.HostProfile(
                "pc-1", "书房电脑", "", Collections.singletonList("http://192.168.1.5:8955"),
                Collections.emptyList(), "tok", "", "",
                "local-calc-bridge", "本地计算工具桥", ExoHostProfileStore.CHANNEL_LAN, 1000L);
        ExoHostProfileStore.HostProfile patchWithRawId = new ExoHostProfileStore.HostProfile(
                "pc-1", "书房电脑", "", Collections.singletonList("http://192.168.1.8:8955"),
                Collections.emptyList(), "", "", "", "local-calc-bridge");
        ExoHostProfileStore.HostProfile merged = saved.mergeWith(patchWithRawId);
        assertEquals("local-calc-bridge", merged.selectedAgentHostId);
        assertEquals("本地计算工具桥", merged.selectedAgentHostName);

        ExoHostProfileStore.HostProfile updatedRaw = saved.withSelectedAgentHost("local-calc-bridge", "local-calc-bridge");
        assertEquals("本地计算工具桥", updatedRaw.selectedAgentHostName);
    }

    private static int allocateClosedPort() throws Exception {
        try (ServerSocket s = new ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))) {
            return s.getLocalPort();
        }
    }

    private static String readHttpRequestRaw(InputStream in) throws Exception {
        ByteArrayOutputStream hdrBuf = new ByteArrayOutputStream();
        int prev4 = 0;
        int b;
        while ((b = in.read()) != -1) {
            hdrBuf.write(b);
            prev4 = ((prev4 << 8) | (b & 0xFF));
            if (prev4 == 0x0D0A0D0A) break;
        }
        String hdr = new String(hdrBuf.toByteArray(), StandardCharsets.ISO_8859_1);
        int contentLen = 0;
        for (String line : hdr.split("\\r\\n")) {
            if (line.toLowerCase(Locale.ROOT).startsWith("content-length:")) {
                contentLen = Integer.parseInt(line.substring(line.indexOf(':') + 1).trim());
            }
        }
        if (contentLen > 0) {
            byte[] body = new byte[contentLen];
            int read = 0;
            while (read < contentLen) {
                int n = in.read(body, read, contentLen - read);
                if (n < 0) break;
                read += n;
            }
            return hdr + new String(body, StandardCharsets.UTF_8);
        }
        return hdr;
    }

    private static void writeJsonResponse(OutputStream os, int status, String json) throws Exception {
        writeBytesResponse(os, status, "application/json; charset=UTF-8", json.getBytes(StandardCharsets.UTF_8));
    }

    private static void writeBytesResponse(OutputStream os, int status, String contentType, byte[] data) throws Exception {
        String hdr = "HTTP/1.1 " + status + " OK\r\n"
                + "Content-Type: " + contentType + "\r\n"
                + "Content-Length: " + data.length + "\r\n"
                + "Connection: close\r\n\r\n";
        os.write(hdr.getBytes(StandardCharsets.US_ASCII));
        os.write(data);
        os.flush();
    }

    private static String readRepoFile(String relFromRepoRoot) throws Exception {
        File direct = new File(relFromRepoRoot);
        File upOne = new File("..", relFromRepoRoot);
        File target = direct.exists() ? direct : upOne;
        assertTrue("Expected file to exist: " + target.getAbsolutePath(), target.exists());
        return new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
    }

    private static Context createInMemoryContext(File baseDir, Map<String, Object> spStore) {
        File cacheDir = new File(baseDir, "cache");
        cacheDir.mkdirs();
        File filesDir = new File(baseDir, "files");
        filesDir.mkdirs();

        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if (name.startsWith("put") && args != null && args.length == 2) {
                        spStore.put(String.valueOf(args[0]), args[1]);
                        return proxy;
                    }
                    if ("remove".equals(name) && args != null && args.length == 1) {
                        spStore.remove(String.valueOf(args[0]));
                        return proxy;
                    }
                    if ("clear".equals(name)) {
                        spStore.clear();
                        return proxy;
                    }
                    if ("commit".equals(name)) return true;
                    return null;
                });

        SharedPreferences sp = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("edit".equals(name)) return editor;
                    if ("getString".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof String ? v : args[1];
                    }
                    if ("getBoolean".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof Boolean ? v : args[1];
                    }
                    if ("getInt".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof Integer ? v : args[1];
                    }
                    if ("getLong".equals(name)) {
                        Object v = spStore.get(args[0]);
                        return v instanceof Long ? v : args[1];
                    }
                    if ("contains".equals(name)) return spStore.containsKey(args[0]);
                    if ("getAll".equals(name)) return spStore;
                    return null;
                });

        return new ContextWrapper(null) {
            @Override public File getFilesDir() { return filesDir; }
            @Override public File getCacheDir() { return cacheDir; }
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return sp; }
            @Override public String getPackageName() { return "io.github.shellmind"; }
        };
    }

    private static void deleteRecursively(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) deleteRecursively(c);
            }
        }
        f.delete();
    }
}
