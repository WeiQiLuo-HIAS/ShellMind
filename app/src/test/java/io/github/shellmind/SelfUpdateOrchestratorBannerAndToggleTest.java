package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * SelfUpdateOrchestrator v4.7.5 专项纯 JVM 单元测试：
 * 1. 多 BannerListener 线程安全广播互不覆盖（MainActivity / RemoteConversationPane / 关于弹窗共存，
 *    新增监听者回放、移除监听者隔离、单监听者异常不阻断、兼容旧版 setBannerListener 不误删其他监听者）；
 * 2. setTrustedPcAutoUpdateEnabled 切换后 probeLiveCapability / decideCapability 实时分级行为；
 * 3. 「关于与更新」普通用户可见的自动静默更新开关卡片与聊天详情页 readyUpdateBannerHost 源码接线守卫。
 */
public class SelfUpdateOrchestratorBannerAndToggleTest {

    private static final String VALID_SHA =
            "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef";

    @Before
    public void setUp() {
        SelfUpdateOrchestrator.resetForTest();
    }

    @After
    public void tearDown() {
        SelfUpdateOrchestrator.resetForTest();
    }

    @Test
    public void multipleBannerListenersBroadcastWithoutOverwritingAndKeepLegacyCompatibility() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_self_update_banner_test").toFile();
        try {
            File fakeApk = new File(tmpDir, "shellmind_next.apk");
            byte[] payload = "FAKE_VERIFIED_APK_PAYLOAD".getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream fos = new FileOutputStream(fakeApk)) {
                fos.write(payload);
            }

            SelfUpdateOrchestrator.ReadyUpdateSnapshot snap = new SelfUpdateOrchestrator.ReadyUpdateSnapshot(
                    "9.9.9",
                    BuildConfig.VERSION_CODE + 10,
                    payload.length,
                    VALID_SHA,
                    "测试版更新说明",
                    "host-alpha",
                    "主力电脑",
                    fakeApk,
                    System.currentTimeMillis()
            );
            assertTrue("Snapshot pointing to valid temp apk with newer versionCode must be valid", snap.isStillValid());
            assertEquals("ShellMind 新版 v9.9.9 已下载好 · 一键安装", snap.bannerTitle());

            List<String> mainReceived = new ArrayList<>();
            List<String> paneReceived = new ArrayList<>();
            List<String> dialogReceived = new ArrayList<>();
            AtomicInteger throwingHits = new AtomicInteger(0);

            SelfUpdateOrchestrator.BannerListener mainListener =
                    s -> mainReceived.add(s == null ? "NULL" : s.versionName);
            SelfUpdateOrchestrator.BannerListener paneListener =
                    s -> paneReceived.add(s == null ? "NULL" : s.versionName);
            SelfUpdateOrchestrator.BannerListener faultyListener = s -> {
                throwingHits.incrementAndGet();
                throw new RuntimeException("simulated UI listener exception");
            };

            // 1. 首页 + 聊天详情页 + 异常监听者同时挂载，互不覆盖
            SelfUpdateOrchestrator.addBannerListener(mainListener);
            SelfUpdateOrchestrator.addBannerListener(faultyListener);
            SelfUpdateOrchestrator.addBannerListener(paneListener);
            // 重复添加同一实例应自动去重
            SelfUpdateOrchestrator.addBannerListener(paneListener);

            SelfUpdateOrchestrator.publishReadyUpdateForTest(snap);
            assertEquals(1, mainReceived.size());
            assertEquals("9.9.9", mainReceived.get(0));
            assertEquals(1, paneReceived.size());
            assertEquals("9.9.9", paneReceived.get(0));
            assertEquals(1, throwingHits.get());

            // 2. 新版已就绪后再打开弹窗/新页面注册监听者 -> 立即回放当前就绪快照
            SelfUpdateOrchestrator.BannerListener dialogListener =
                    s -> dialogReceived.add(s == null ? "NULL" : s.versionName);
            SelfUpdateOrchestrator.addBannerListener(dialogListener);
            assertEquals(1, dialogReceived.size());
            assertEquals("9.9.9", dialogReceived.get(0));

            // 3. 兼容旧单槽位 setBannerListener：替换或传 null 绝不误清 addBannerListener 注册的其他监听者
            List<String> legacy1Received = new ArrayList<>();
            List<String> legacy2Received = new ArrayList<>();
            SelfUpdateOrchestrator.BannerListener legacy1 =
                    s -> legacy1Received.add(s == null ? "NULL" : s.versionName);
            SelfUpdateOrchestrator.BannerListener legacy2 =
                    s -> legacy2Received.add(s == null ? "NULL" : s.versionName);

            SelfUpdateOrchestrator.setBannerListener(legacy1);
            assertEquals(1, legacy1Received.size());
            SelfUpdateOrchestrator.setBannerListener(legacy2);
            assertEquals(1, legacy2Received.size());
            SelfUpdateOrchestrator.setBannerListener(null);

            // 4. 移除聊天详情页监听者，再清空更新快照 -> 仅保留中的首页与弹窗收到 NULL，legacy 与已移除的聊天页不再收到
            SelfUpdateOrchestrator.removeBannerListener(paneListener);
            SelfUpdateOrchestrator.removeBannerListener(faultyListener);
            SelfUpdateOrchestrator.clearReadyUpdate();

            assertEquals(2, mainReceived.size());
            assertEquals("NULL", mainReceived.get(1));
            assertEquals(2, dialogReceived.size());
            assertEquals("NULL", dialogReceived.get(1));
            assertEquals("Removed pane listener must not receive further callbacks", 1, paneReceived.size());
            assertEquals("Cleared legacy1 listener must not receive further callbacks", 1, legacy1Received.size());
            assertEquals("Cleared legacy2 listener must not receive further callbacks", 1, legacy2Received.size());
            assertNull(SelfUpdateOrchestrator.getReadyUpdate());
        } finally {
            deleteTree(tmpDir);
        }
    }

    @Test
    public void trustedPcAutoUpdateToggleUpdatesProbeLiveCapabilityAndDecideCapabilityBranches() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_self_update_toggle_test").toFile();
        try {
            Map<String, Object> prefStore = new HashMap<>();
            Context ctx = createIsolatedContext(tmpDir, prefStore);

            // 1. 默认关闭 -> probeLiveCapability 返回模式 1（应用内顶部一键安装条）
            assertFalse(SelfUpdateOrchestrator.isTrustedPcAutoUpdateEnabled(ctx));
            SelfUpdateOrchestrator.CapabilityProbe initialCap = SelfUpdateOrchestrator.probeLiveCapability(ctx);
            assertFalse(initialCap.autoUpdateEnabled);
            assertEquals(SelfUpdateOrchestrator.InstallChannel.IN_APP_BANNER_PROMPT, initialCap.recommendedChannel);
            assertTrue(initialCap.summary.contains("一键安装"));

            // 2. 开启开关 -> 持久化生效，probeLiveCapability 实时切换为 autoUpdateEnabled=true
            SelfUpdateOrchestrator.setTrustedPcAutoUpdateEnabled(ctx, true);
            assertTrue(SelfUpdateOrchestrator.isTrustedPcAutoUpdateEnabled(ctx));
            SelfUpdateOrchestrator.CapabilityProbe enabledCap = SelfUpdateOrchestrator.probeLiveCapability(ctx);
            assertTrue(enabledCap.autoUpdateEnabled);
            assertNotEquals(SelfUpdateOrchestrator.InstallChannel.IN_APP_BANNER_PROMPT, enabledCap.recommendedChannel);
            assertFalse(enabledCap.summary.trim().isEmpty());

            // 3. 关闭开关 -> 立刻切回默认模式 1
            SelfUpdateOrchestrator.setTrustedPcAutoUpdateEnabled(ctx, false);
            assertFalse(SelfUpdateOrchestrator.isTrustedPcAutoUpdateEnabled(ctx));
            SelfUpdateOrchestrator.CapabilityProbe disabledCap = SelfUpdateOrchestrator.probeLiveCapability(ctx);
            assertFalse(disabledCap.autoUpdateEnabled);
            assertEquals(SelfUpdateOrchestrator.InstallChannel.IN_APP_BANNER_PROMPT, disabledCap.recommendedChannel);

            // 4. decideCapability 全部 5 条分级路由决策验证
            SelfUpdateOrchestrator.CapabilityProbe off = SelfUpdateOrchestrator.decideCapability(
                    false, true, 35, true, true, true);
            assertFalse(off.autoUpdateEnabled);
            assertEquals(SelfUpdateOrchestrator.InstallChannel.IN_APP_BANNER_PROMPT, off.recommendedChannel);

            SelfUpdateOrchestrator.CapabilityProbe shizuku = SelfUpdateOrchestrator.decideCapability(
                    true, true, 35, true, true, true);
            assertTrue(shizuku.autoUpdateEnabled);
            assertTrue(shizuku.shizukuReady);
            assertEquals(SelfUpdateOrchestrator.InstallChannel.SHIZUKU_SILENT_TRACK_A, shizuku.recommendedChannel);

            SelfUpdateOrchestrator.CapabilityProbe pkgSession = SelfUpdateOrchestrator.decideCapability(
                    true, false, 35, true, true, true);
            assertTrue(pkgSession.autoUpdateEnabled);
            assertTrue(pkgSession.packageInstallerSilentReady);
            assertEquals(SelfUpdateOrchestrator.InstallChannel.PACKAGE_INSTALLER_SESSION, pkgSession.recommendedChannel);

            SelfUpdateOrchestrator.CapabilityProbe a11y = SelfUpdateOrchestrator.decideCapability(
                    true, false, 35, false, true, true);
            assertTrue(a11y.autoUpdateEnabled);
            assertTrue(a11y.accessibilityReady);
            assertEquals(SelfUpdateOrchestrator.InstallChannel.A11Y_CONTROLLED_ASSIST, a11y.recommendedChannel);

            SelfUpdateOrchestrator.CapabilityProbe manual = SelfUpdateOrchestrator.decideCapability(
                    true, false, 30, true, false, false);
            assertTrue(manual.autoUpdateEnabled);
            assertEquals(SelfUpdateOrchestrator.InstallChannel.SYSTEM_INSTALLER_MANUAL, manual.recommendedChannel);
        } finally {
            deleteTree(tmpDir);
        }
    }

    @Test
    public void aboutDialogAutoUpdateToggleAndRemotePaneBannerWiringSourceGuards() throws Exception {
        String orchSrc = readRepoFile("app/src/main/java/io/github/shellmind/SelfUpdateOrchestrator.java");
        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        String paneSrc = readRepoFile("app/src/main/java/io/github/shellmind/RemoteConversationPane.java");

        // 1. SelfUpdateOrchestrator 提供线程安全多监听者集合
        assertTrue(orchSrc.contains("CopyOnWriteArrayList<BannerListener>"));
        assertTrue(orchSrc.contains("public static void addBannerListener(BannerListener listener)"));
        assertTrue(orchSrc.contains("public static void removeBannerListener(BannerListener listener)"));
        assertTrue(orchSrc.contains("public static void setBannerListener(BannerListener listener)"));
        assertFalse("SelfUpdateOrchestrator must contain zero color emoji", MonoIcons.containsColorEmoji(orchSrc));

        // 2. MainActivity「关于与更新」弹窗向普通用户展示「可信电脑自动静默更新」且不藏在开发者模式卡片里
        int aboutStart = mainSrc.indexOf("private void showAboutAndUpdateDialog()");
        int aboutEnd = mainSrc.indexOf("private void showDeveloperOptionsDialog()", aboutStart);
        assertTrue(aboutStart > 0 && aboutEnd > aboutStart);
        String aboutBody = mainSrc.substring(aboutStart, aboutEnd);

        int autoCardIdx = aboutBody.indexOf("可信电脑自动静默更新");
        int devBoxIdx = aboutBody.indexOf("final LinearLayout devPairedBox");
        assertTrue("About dialog must expose 可信电脑自动静默更新 card", autoCardIdx > 0);
        assertTrue("可信电脑自动静默更新 must appear outside devPairedBox for normal paired users",
                autoCardIdx < devBoxIdx);
        assertTrue(aboutBody.contains("SelfUpdateOrchestrator.isTrustedPcAutoUpdateEnabled(this)"));
        assertTrue(aboutBody.contains("SelfUpdateOrchestrator.setTrustedPcAutoUpdateEnabled("));
        assertTrue(aboutBody.contains("SelfUpdateOrchestrator.probeLiveCapability("));
        assertTrue(aboutBody.contains("SelfUpdateOrchestrator.pollAndPreDownloadIfPaired("));
        assertTrue(aboutBody.contains("SelfUpdateOrchestrator.renderReadyUpdateBanner("));

        // 3. MainActivity 首页使用 addBannerListener / removeBannerListener 避免覆盖聊天页监听者
        assertTrue(mainSrc.contains("SelfUpdateOrchestrator.addBannerListener(mainSelfUpdateBannerListener)"));
        assertTrue(mainSrc.contains("SelfUpdateOrchestrator.removeBannerListener(mainSelfUpdateBannerListener)"));

        // 4. RemoteConversationPane 挂载 readyUpdateBannerHost 与 add/removeBannerListener，且零彩色 Emoji
        assertTrue(paneSrc.contains("readyUpdateBannerHost"));
        assertTrue(paneSrc.contains("SelfUpdateOrchestrator.addBannerListener(readyUpdateBannerListener)"));
        assertTrue(paneSrc.contains("SelfUpdateOrchestrator.removeBannerListener(readyUpdateBannerListener)"));
        assertTrue(paneSrc.contains("SelfUpdateOrchestrator.renderReadyUpdateBanner(app, readyUpdateBannerHost, theme)"));
        assertFalse("RemoteConversationPane must contain zero color emoji", MonoIcons.containsColorEmoji(paneSrc));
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
        return new ContextWrapper(null) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return sp; }
            @Override public File getFilesDir() { return dir; }
            @Override public File getNoBackupFilesDir() { return new File(dir, "no_backup"); }
            @Override public Context getApplicationContext() { return this; }
            @Override public String getPackageName() { return BuildConfig.APPLICATION_ID; }
        };
    }

    private static void deleteTree(File f) {
        if (f == null || !f.exists()) return;
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File child : children) deleteTree(child);
            }
        }
        //noinspection ResultOfMethodCallIgnored
        f.delete();
    }
}
