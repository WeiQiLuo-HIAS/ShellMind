package io.github.shellmind;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.file.Files;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * 路由层隐私硬锁（localOnly）、人类接管强取消与 Agent 能力上下文注入隔离测试：
 * - 用本地 ServerSocket 作为“云端陷阱”，验证 localOnly 模式下 0 字节发往云端
 * - 验证人工接管触发 CancellationToken 立刻失效，后续工具动作全部硬阻断
 * - 验证恢复「继续」仅单次注入“重新核对当前真实状态”系统事实提示
 * - 验证系统提示词包含 CapabilityEvidenceStore 能力真相段且零密钥泄露
 */
public class ExecutionGuardTest {

    @After
    public void tearDown() {
        ExecutionGuard.resetForTest();
    }

    private static Context createIsolatedContext(File dir, Map<String, Object> prefStore) {
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},
                (proxy, method, args) -> {
                    String n = method.getName();
                    if ("putString".equals(n)) { prefStore.put((String) args[0], args[1]); return proxy; }
                    if ("putBoolean".equals(n)) { prefStore.put((String) args[0], args[1]); return proxy; }
                    if ("putLong".equals(n)) { prefStore.put((String) args[0], args[1]); return proxy; }
                    if ("putInt".equals(n)) { prefStore.put((String) args[0], args[1]); return proxy; }
                    if ("remove".equals(n)) { prefStore.remove((String) args[0]); return proxy; }
                    if ("clear".equals(n)) { prefStore.clear(); return proxy; }
                    if ("commit".equals(n)) return true;
                    return null;
                });
        SharedPreferences sp = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String n = method.getName();
                    if ("edit".equals(n)) return editor;
                    if ("contains".equals(n)) return prefStore.containsKey((String) args[0]);
                    if ("getString".equals(n)) {
                        Object v = prefStore.get((String) args[0]);
                        return v instanceof String ? v : args[1];
                    }
                    if ("getBoolean".equals(n)) {
                        Object v = prefStore.get((String) args[0]);
                        return v instanceof Boolean ? v : args[1];
                    }
                    if ("getLong".equals(n)) {
                        Object v = prefStore.get((String) args[0]);
                        return v instanceof Long ? v : args[1];
                    }
                    if ("getInt".equals(n)) {
                        Object v = prefStore.get((String) args[0]);
                        return v instanceof Integer ? v : args[1];
                    }
                    return null;
                });
        return new android.content.ContextWrapper(null) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return sp; }
            @Override public File getFilesDir() { return dir; }
            @Override public File getNoBackupFilesDir() { return new File(dir, "no_backup"); }
            @Override public Context getApplicationContext() { return this; }
        };
    }

    @Test
    public void localOnlyHardBlocksCloudRequestBeforeNetworkHit() throws Exception {
        // 整句明确要求全流程纯离线执行 -> 触发全局 localOnly
        assertTrue(ExecutionGuard.detectExplicitLocalOnlyConstraint("全流程纯离线执行"));
        assertTrue(ExecutionGuard.detectExplicitLocalOnlyConstraint("仅本机处理，不要上传"));
        assertTrue(ExecutionGuard.detectExplicitLocalOnlyConstraint("offline only"));
        assertTrue(ExecutionGuard.shouldEnforceLocalOnly(true, "帮我查一下明天的天气"));

        // 局部出现“别上传/留在本地”的混合句绝不能锁死整回合
        assertFalse("Mixed sentence with local-only clause must NOT lock whole turn",
                ExecutionGuard.detectExplicitLocalOnlyConstraint("这个截图别上传，帮我改下电脑代码"));
        assertFalse("Mixed sentence with 留在本地 must NOT lock whole turn",
                ExecutionGuard.detectExplicitLocalOnlyConstraint("这个文件留在本地，顺便帮我查下明天的天气"));
        assertFalse("Local attachment restriction + normal request must NOT lock whole turn",
                ExecutionGuard.detectExplicitLocalOnlyConstraint("日志别上传，帮我分析一下这个报错"));
        assertFalse("Don't search web instruction must NOT crash normal LLM call",
                ExecutionGuard.detectExplicitLocalOnlyConstraint("不要联网查资料，直接帮我润色这段话"));
        assertFalse(ExecutionGuard.detectExplicitLocalOnlyConstraint("帮我查一下明天的天气"));

        // 混合句开启的普通回合调用 assertCloudCallPermitted 不抛 LocalOnlyBlockedException
        ExecutionGuard.ExecutionContext mixedTurn = ExecutionGuard.beginTurn(
                ExecutionGuard.shouldEnforceLocalOnly(false, "这个截图别上传，帮我改下电脑代码"));
        assertFalse(mixedTurn.localOnly);
        ExecutionGuard.assertCloudCallPermitted(mixedTurn, "deepseek-chat");

        // 显式开启全局离线开关时，即使普通回合也必须阻断云端调用
        ExecutionGuard.setExplicitOfflineModeEnabled(true);
        boolean blockedBySwitch = false;
        try {
            ExecutionGuard.assertCloudCallPermitted(mixedTurn, "deepseek-chat");
        } catch (ExecutionGuard.LocalOnlyBlockedException ex) {
            blockedBySwitch = true;
        } finally {
            ExecutionGuard.setExplicitOfflineModeEnabled(false);
        }
        assertTrue("Explicit offline mode switch must block cloud call", blockedBySwitch);

        File tmpDir = Files.createTempDirectory("sm_localonly_test").toFile();
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicInteger cloudHitCount = new AtomicInteger(0);
        final ServerSocket trapServer = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        Thread t = new Thread(() -> {
            while (running.get() && !trapServer.isClosed()) {
                try (Socket s = trapServer.accept()) {
                    cloudHitCount.incrementAndGet();
                } catch (Throwable ignored) {}
            }
        }, "sm-cloud-trap");
        t.setDaemon(true);
        t.start();

        try {
            Context ctx = createIsolatedContext(tmpDir, new HashMap<>());
            ModelProfileManager.resetCacheForTest();
            String trapUrl = "http://127.0.0.1:" + trapServer.getLocalPort() + "/v1";
            ModelProfileManager.saveCredentialsAndEndpoint(
                    ctx, "primary", "测试云模型", trapUrl,
                    ModelProfileManager.PROTO_OPENAI, "deepseek-chat", "sk-trap-secret");

            ExecutionGuard.ExecutionContext turn = ExecutionGuard.beginTurn(true);
            ExecutionGuard.bindThreadTurn(turn);
            JSONArray hist = new JSONArray().put(new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", "别传到网上"))));

            boolean blocked = false;
            try {
                AiRouterClient.generateWithFailover(
                        ctx, trapUrl, "sk-trap-secret", "deepseek-chat", "LOW",
                        "local", "{}", hist, false, "别传到网上", 1);
            } catch (ExecutionGuard.LocalOnlyBlockedException ex) {
                blocked = true;
            }
            assertTrue("localOnly turn MUST throw LocalOnlyBlockedException", blocked);
            assertEquals("Cloud server must receive ZERO connections under localOnly", 0, cloudHitCount.get());
        } finally {
            ExecutionGuard.unbindThreadTurn();
            running.set(false);
            try { trapServer.close(); } catch (Throwable ignored) {}
            deleteDir(tmpDir);
        }
    }

    @Test
    public void humanTakeoverCancelsActiveTurnAndResumeRequiresFreshStateOnce() {
        assertTrue(ExecutionGuard.isHumanTakeoverCommand("我来"));
        assertTrue(ExecutionGuard.isHumanTakeoverCommand("停一下！"));
        assertTrue(ExecutionGuard.isHumanTakeoverCommand("别动"));
        assertFalse(ExecutionGuard.isHumanTakeoverCommand("帮我查一下上海到杭州的火车票然后我来选"));

        ExecutionGuard.ExecutionContext turn = ExecutionGuard.beginTurn(false);
        assertFalse(turn.isCancelled());
        assertFalse(ExecutionGuard.isAwaitingResumeAfterTakeover());

        // 模拟机主中途喊「我来」
        assertTrue(ExecutionGuard.cancelActiveTurn("human_takeover", true));
        assertTrue(turn.isCancelled());
        assertTrue(ExecutionGuard.isAwaitingResumeAfterTakeover());

        // 任何后续工具调用都必须被立即硬阻断
        boolean actionBlocked = false;
        try {
            ExecutionGuard.assertActionPermitted(turn, "click_screen");
        } catch (ExecutionGuard.TurnCancelledException ex) {
            actionBlocked = true;
        }
        assertTrue("Cancelled turn must block subsequent actions immediately", actionBlocked);

        // 机主操作完毕说「继续」-> 命中恢复并仅消费一次重读现状提示
        assertTrue(ExecutionGuard.isResumeAfterTakeoverCommand("继续"));
        String prefix1 = ExecutionGuard.consumeResumePromptPrefix();
        assertTrue(prefix1.contains("重新读取当前屏幕或设备真实状态"));
        assertFalse(ExecutionGuard.isAwaitingResumeAfterTakeover());
        assertEquals("", ExecutionGuard.consumeResumePromptPrefix());
        // 未处于接管暂停态时，「继续」不应误触发
        assertFalse(ExecutionGuard.isResumeAfterTakeoverCommand("继续"));
    }

    @Test
    public void systemPromptInjectsCompactCapabilityTruthWithoutLeakingSecrets() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_prompt_truth_test").toFile();
        try {
            Context ctx = createIsolatedContext(tmpDir, new HashMap<>());
            ModelProfileManager.resetCacheForTest();
            ModelProfileManager.saveCredentialsAndEndpoint(
                    ctx, "primary", "DeepSeek Flash", "https://api.deepseek.com/v1",
                    ModelProfileManager.PROTO_OPENAI, "deepseek-chat", "sk-secret-do-not-leak-999");
            CapabilityEvidenceStore.recordRuntimeCallOutcome(
                    ctx, "https://api.deepseek.com/v1", "deepseek-chat",
                    false, 402, "HTTP 402 Insufficient Balance");

            String sysPrompt = AiRouterClient.buildFrozenSystemInstruction(ctx, "local", "{}", false);
            assertTrue("System prompt must include structured capability truth",
                    sysPrompt.contains("结构化能力与权限真值"));
            assertTrue("Untested model vision must stay 待首次实测 rather than statically blocked",
                    sysPrompt.contains("看图=待首次实测"));
            assertTrue("System prompt must surface 402 balance truth",
                    sysPrompt.contains("余额不足"));
            assertFalse("System prompt must NEVER leak plaintext API key",
                    sysPrompt.contains("sk-secret-do-not-leak-999"));

            CapabilityEvidenceStore.recordRuntimeCallOutcome(
                    ctx, "https://api.deepseek.com/v1", "deepseek-chat",
                    false, 400, "HTTP 400: model does not support image");
            String afterRejectPrompt = AiRouterClient.buildFrozenSystemInstruction(ctx, "local", "{}", false);
            assertTrue("System prompt must surface real upstream vision rejection",
                    afterRejectPrompt.contains("看图=不支持"));
        } finally {
            deleteDir(tmpDir);
        }
    }

    private static void deleteDir(File f) {
        if (f == null || !f.exists()) return;
        File[] list = f.listFiles();
        if (list != null) for (File c : list) deleteDir(c);
        f.delete();
    }
}
