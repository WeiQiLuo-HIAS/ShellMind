package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.Base64;
import java.util.Calendar;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TimeZone;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLEngine;
import javax.net.ssl.X509ExtendedKeyManager;

import static org.junit.Assert.*;

/**
 * ShellMind v4.2.0 无线调试 mTLS 握手 + 副屏防循环 + 本机 Agent 五层误拦截精准修复回归单测。
 */
public class ShellMindV42FixAuditTest {

    @After
    public void tearDown() {
        PrivilegeSeedManager.setAccessibilityPulsedByShellMind(false);
        ShellMindAccessibilityService.setLastScreenSensitiveForTest(false);
        AutoStealthGuard.syncManualStealthOverride(false);
        ExoRemoteClient.testCellularOnlyOverride = null;
        ExoRemoteClient.setUsbDirectOverrideForTest(null);
        ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = false;
        ExoRemoteClient.clearUsbDirectCache();
        ExoRemoteClient.setLastKnownDesktopOfflineForTest(false);
        CommandCoordinator.setAgentLoopRunningForTest(false, null);
        CommandCoordinator.clearSessionHistory();
    }

    // 1. SelfAdbReviver mTLS KeyManager (chooseEngineClientAlias) + RFC 5280 UTCTime (0x17) X.509 证书验证
    @Test
    public void selfAdbReviverTlsKeyManagerEngineAliasAndUtcTimeCert() throws Exception {
        KeyPairGenerator kpg = KeyPairGenerator.getInstance("RSA");
        kpg.initialize(2048);
        KeyPair kp = kpg.generateKeyPair();

        X509Certificate cert = SelfAdbReviver.buildSelfSignedX509(kp);
        assertNotNull(cert);

        // 重新用 CertificateFactory 解析 DER，确认证书严格合法且有效期 2024..2045
        byte[] encoded = cert.getEncoded();
        X509Certificate reparsed = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(encoded));
        assertNotNull(reparsed);
        reparsed.verify(kp.getPublic());

        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"));
        cal.setTime(reparsed.getNotBefore());
        assertEquals(2024, cal.get(Calendar.YEAR));
        cal.setTime(reparsed.getNotAfter());
        assertEquals(2045, cal.get(Calendar.YEAR));

        // 严格检查 TBS Validity 字段：两个时间元素必须均为 UTCTime (0x17)，绝不能出现非法 GeneralizedTime (0x18)
        byte[] tbs = reparsed.getTBSCertificate();
        String tbsAscii = new String(tbs, StandardCharsets.ISO_8859_1);
        assertTrue("Certificate TBS must contain UTCTime notBefore 240101000000Z",
                tbsAscii.contains("\u0017\r240101000000Z"));
        assertTrue("Certificate TBS must contain UTCTime notAfter 450101000000Z",
                tbsAscii.contains("\u0017\r450101000000Z"));
        assertFalse("Certificate TBS must NOT encode pre-2050 dates as GeneralizedTime (0x18)",
                tbsAscii.contains("\u0018\u000f20240101000000Z")
                        || tbsAscii.contains("\u0018\u000f20450101000000Z"));

        // 验证 X509ExtendedKeyManager 重写了 chooseEngineClientAlias(..., SSLEngine)
        SSLContext sslCtx = SelfAdbReviver.createTls13Context(kp);
        assertNotNull(sslCtx);
        SSLEngine engine = sslCtx.createSSLEngine("127.0.0.1", 37123);
        X509ExtendedKeyManager km = SelfAdbReviver.createClientKeyManager(kp.getPrivate(), cert);
        assertEquals("shellmind_adb", km.chooseEngineClientAlias(new String[]{"RSA"}, null, engine));
        assertNull(km.chooseEngineServerAlias("RSA", null, engine));
        assertEquals("shellmind_adb", km.chooseClientAlias(new String[]{"RSA"}, null, null));
        assertEquals(1, km.getCertificateChain("shellmind_adb").length);
        assertNotNull(km.getPrivateKey("shellmind_adb"));
    }

    // 2. ConfigManager 无线调试已配对持久化读写 + 2 级自动隐身默认关闭
    @Test
    public void configManagerWirelessAdbPairedPersistenceAndAutoStealthDefaultOff() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v42_cfg").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            assertFalse("Wireless ADB paired must default to false", ConfigManager.isWirelessAdbPaired(ctx));
            ConfigManager.markWirelessAdbPaired(ctx, true);
            assertTrue("Wireless ADB paired must persist true", ConfigManager.isWirelessAdbPaired(ctx));
            ConfigManager.markWirelessAdbPaired(ctx, false);
            assertFalse("Wireless ADB paired must clear back to false", ConfigManager.isWirelessAdbPaired(ctx));

            assertFalse("Level-2 auto stealth guard must default to false",
                    ConfigManager.isAutoStealthEnabled(ctx));
            assertFalse("Level-2 auto stealth disable wifi adb must default to false",
                    ConfigManager.isAutoStealthDisableWifiAdb(ctx));
            ConfigManager.setAutoStealthEnabled(ctx, true);
            assertTrue(ConfigManager.isAutoStealthEnabled(ctx));
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 3. OEM 成功判据对「管家已调起...」判定为 true，对失败/未找到判定为 false
    @Test
    public void oemInvokeSuccessRecognizesGuanjiaPrefix() {
        assertTrue(StockAssistantScaffold.isOemInvokeSuccess("管家已调起本机原厂「识屏」处理文本：翻译"));
        assertTrue(StockAssistantScaffold.isOemInvokeSuccess("管家已通过高权限通道拉起「小布助手」半屏组件"));
        assertTrue(StockAssistantScaffold.isOemInvokeSuccess("管家已为你打开本机原厂「语音助手」"));
        assertTrue(StockAssistantScaffold.isOemInvokeSuccess("✅ 已完成原厂调用"));
        assertTrue(StockAssistantScaffold.isOemInvokeSuccess("已打开第三方助手「豆包」"));

        assertFalse(StockAssistantScaffold.isOemInvokeSuccess("未成功拉起「小布助手」原厂代理入口"));
        assertFalse(StockAssistantScaffold.isOemInvokeSuccess("管家已尝试调用但执行失败"));
        assertFalse(StockAssistantScaffold.isOemInvokeSuccess("已扫描但未找到匹配组件"));
        assertFalse(StockAssistantScaffold.isOemInvokeSuccess(null));
    }

    // 4. FastNluEngine & DynamicSurfaceAssembler 不再误截胡记忆/备忘内容查询
    @Test
    public void fastNluDoesNotHijackMemoryContentQuery() throws Exception {
        assertTrue(DynamicSurfaceAssembler.isContentQuerySentence("帮我显示记忆里上次的报销记录"));
        assertTrue(DynamicSurfaceAssembler.isContentQuerySentence("显示我记忆里上次写的会议要点"));

        assertFalse("Should not hijack memory content query",
                DynamicSurfaceAssembler.inferLocalSurfaceRequest("帮我显示记忆里上次的报销记录").matched);
        assertFalse("Should not hijack memory content query",
                DynamicSurfaceAssembler.inferLocalSurfaceRequest("显示我记忆里上次写的会议要点").matched);

        File tmpDir = Files.createTempDirectory("sm_v42_nlu").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            FastNluEngine.FastResult r1 = FastNluEngine.tryExecuteLocal(ctx, "帮我显示记忆里上次的报销记录");
            assertFalse("FastNluEngine must pass memory content query to AI", r1.matched);

            FastNluEngine.FastResult r2 = FastNluEngine.tryExecuteLocal(ctx, "显示我记忆里上次写的会议要点");
            assertFalse("FastNluEngine must pass memory note query to AI", r2.matched);
        } finally {
            deleteRecursively(tmpDir);
        }

        // 明确的卡片/面板请求仍正常工作
        assertTrue(DynamicSurfaceAssembler.inferLocalSurfaceRequest("打开功能面板").matched);
        assertTrue(DynamicSurfaceAssembler.inferLocalSurfaceRequest("把我的记忆卡片显示出来").matched);
    }

    // 5. PrivilegeExecutor.isRiskyShellCommand 拦截真高危命令，不误伤普通只读查询
    @Test
    public void privilegeExecutorRiskyShellCommandWordBoundaryPrecision() {
        // 真高危命令必须拦截
        assertTrue(PrivilegeExecutor.isRiskyShellCommand("rm -rf /"));
        assertTrue(PrivilegeExecutor.isRiskyShellCommand("rm -rf /data/local/tmp/*"));
        assertTrue(PrivilegeExecutor.isRiskyShellCommand("pm uninstall com.example.app"));
        assertTrue(PrivilegeExecutor.isRiskyShellCommand("reboot"));
        assertTrue(PrivilegeExecutor.isRiskyShellCommand("reboot recovery"));
        assertTrue(PrivilegeExecutor.isRiskyShellCommand("reboot edl"));
        assertTrue(PrivilegeExecutor.isRiskyShellCommand("dd if=/dev/zero of=/dev/block/sda"));
        assertTrue(PrivilegeExecutor.isRiskyShellCommand("sm format public:179,1"));
        assertTrue(PrivilegeExecutor.isRiskyShellCommand("echo ok; reboot"));
        assertTrue(PrivilegeExecutor.isHighRisk("pm uninstall com.example.app"));
        assertTrue(PrivilegeExecutor.isHighRisk("pm clear com.example.app"));
        assertTrue(PrivilegeExecutor.isHighRisk("mkfs.ext4 /dev/block/sda1"));

        // 日常运维命令（am force-stop / settings put）不再归为毁机红线
        assertFalse(PrivilegeExecutor.isHighRisk("am force-stop com.tencent.mm"));
        assertFalse(PrivilegeExecutor.isRiskyShellCommand("am force-stop com.example.app"));
        assertFalse(PrivilegeExecutor.isHighRisk("settings put system screen_off_timeout 1800000"));
        assertFalse(PrivilegeExecutor.isRiskyShellCommand("settings put global stay_on_while_plugged_in 3"));

        // 亮屏时 keyevent 26 / KEYCODE_POWER / KEYCODE_SLEEP 必须放行，仅跳过亮屏重复 KEYCODE_WAKEUP
        assertFalse(CommandCoordinator.isRedundantWakeupKeyeventWhenScreenOn(true, "input keyevent 26"));
        assertFalse(CommandCoordinator.isRedundantWakeupKeyeventWhenScreenOn(true, "input keyevent KEYCODE_POWER"));
        assertFalse(CommandCoordinator.isRedundantWakeupKeyeventWhenScreenOn(true, "input keyevent KEYCODE_SLEEP"));
        assertTrue(CommandCoordinator.isRedundantWakeupKeyeventWhenScreenOn(true, "input keyevent KEYCODE_WAKEUP"));
        assertTrue(CommandCoordinator.isRedundantWakeupKeyeventWhenScreenOn(true, "input keyevent 224"));
        assertFalse(CommandCoordinator.isRedundantWakeupKeyeventWhenScreenOn(false, "input keyevent KEYCODE_WAKEUP"));

        // 非毁机命令在无前台 UI（sink == null）时也直接放行，不再被死锁；真正毁机命令仍需当面确认
        assertTrue(CommandCoordinator.canExecuteShellWithoutUiSink("input keyevent 26"));
        assertTrue(CommandCoordinator.canExecuteShellWithoutUiSink("am force-stop com.example.app"));
        assertTrue(CommandCoordinator.canExecuteShellWithoutUiSink("settings put system screen_off_timeout 60000"));
        assertFalse(CommandCoordinator.canExecuteShellWithoutUiSink("rm -rf /sdcard/Download"));
        assertFalse(CommandCoordinator.canExecuteShellWithoutUiSink("pm uninstall com.example.app"));

        // 普通含 format / recovery / dd / edl 片段的只读查询绝不误伤
        assertFalse(PrivilegeExecutor.isRiskyShellCommand("stat --format=%s /sdcard/Download/demo.txt"));
        assertFalse(PrivilegeExecutor.isRiskyShellCommand("date +\"%Y-%m-%d\" # format date"));
        assertFalse(PrivilegeExecutor.isRiskyShellCommand("dumpsys package | grep recovery"));
        assertFalse(PrivilegeExecutor.isRiskyShellCommand("getprop ro.boot.recovery_state"));
        assertFalse(PrivilegeExecutor.isRiskyShellCommand("echo \"add item to schedule\""));
        assertFalse(PrivilegeExecutor.isRiskyShellCommand("logcat -d | grep -i format"));
        assertFalse(PrivilegeExecutor.isRiskyShellCommand("pm list packages | grep medline"));
    }

    // 6. AiRouterClient 真实权限注入不再虚假吹牛“自带免电脑长期授权 (SEED)”且 update_config 路由枚举对齐
    @Test
    public void aiRouterClientInjectsHonestRuntimePermissionsAndValidRouteEnum() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v42_prompt").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            String sysPrompt = AiRouterClient.buildFrozenSystemInstruction(ctx, "SH (基础沙箱模式)", "{}", false);
            assertNotNull(sysPrompt);
            assertFalse("System prompt must NOT falsely claim built-in SEED privilege",
                    sysPrompt.contains("本应用自带免电脑长期授权"));
            assertTrue("System prompt must inject real bgDisplay status",
                    sysPrompt.contains("后台副屏就绪"));
            assertTrue("System prompt must inject real accessibility status",
                    sysPrompt.contains("无障碍已开启"));
            assertTrue("System prompt must inject real high-privilege status",
                    sysPrompt.contains("系统高权限(Shizuku/Shell)"));
            assertTrue("System prompt must inject real notification listener status",
                    sysPrompt.contains("通知使用权"));
            assertTrue("System prompt must inject real stealth mode status",
                    sysPrompt.contains("当前处于隐身模式"));

            JSONArray decls = AiRouterClient.buildToolDeclarations(ctx, false);
            JSONObject updateCfg = null;
            for (int i = 0; i < decls.length(); i++) {
                JSONObject d = decls.optJSONObject(i);
                if (d != null && "update_config".equals(d.optString("name"))) {
                    updateCfg = d;
                    break;
                }
            }
            assertNotNull("update_config tool declaration must exist", updateCfg);
            String routeDesc = updateCfg.getJSONObject("parameters")
                    .getJSONObject("properties")
                    .getJSONObject("exo_route_mode")
                    .optString("description", "");
            assertTrue(routeDesc.contains("auto"));
            assertTrue(routeDesc.contains("desktop_first"));
            assertTrue(routeDesc.contains("local_only"));
            assertFalse("Invalid local_first must be removed from schema", routeDesc.contains("local_first"));
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 7. 无障碍非脉冲开启标志验证 + 安全拦截与普通失败分类 + 敏感标志重置 + sm_shz_hub setsid 启动脚本
    @Test
    public void accessibilityNonPulsedFlagAndAuditAndBootGuards() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v42_a11y").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            // 未经 ShellMind 脉冲开启（模拟用户在系统设置手动开启）-> finally 清理绝不误杀
            PrivilegeSeedManager.setAccessibilityPulsedByShellMind(false);
            assertFalse(PrivilegeSeedManager.wasAccessibilityPulsedByShellMind());
            assertFalse("Manual accessibility must NOT be disabled by finally cleanup",
                    PrivilegeSeedManager.disableOwnAccessibilityIfPulsedOnly(ctx));

            // 由 ShellMind 脉冲开启 -> 清理返回 true 并复位标志
            PrivilegeSeedManager.setAccessibilityPulsedByShellMind(true);
            assertTrue(PrivilegeSeedManager.wasAccessibilityPulsedByShellMind());
            assertTrue(PrivilegeSeedManager.disableOwnAccessibilityIfPulsedOnly(ctx));
            assertFalse(PrivilegeSeedManager.wasAccessibilityPulsedByShellMind());

            // 敏感屏幕标志在新对话开始时自动清除黏滞态
            ShellMindAccessibilityService.setLastScreenSensitiveForTest(true);
            assertTrue(ShellMindAccessibilityService.isLastScreenSensitive());
            ShellMindAccessibilityService.resetLastScreenSensitiveOnNewTurn();
            assertFalse(ShellMindAccessibilityService.isLastScreenSensitive());

            // 区分真正安全拦截与普通执行未完成
            assertTrue(MainActivity.isSecurityBlockedAudit("run_shell", "高危命令已被拦截（需机主在界面当面确认）。"));
            assertTrue(MainActivity.isSecurityBlockedAudit("bg_app_session", "已拦截最终付款扣款点击"));
            assertFalse(MainActivity.isSecurityBlockedAudit("后台小屏幕 [bg_search]", "后台副屏尚未激活"));
            assertFalse(MainActivity.isSecurityBlockedAudit("并行小窗 [美团]", "未在本机找到可启动应用"));

            // 未开启通知使用权时明确返回大白话提示而非静默空数组
            assertEquals(ShellMindNotificationService.NOTIF_ACCESS_MISSING_HINT,
                    ShellMindNotificationService.getRecentNotificationsOrPermissionHint(ctx));
            assertEquals(ShellMindNotificationService.NOTIF_ACCESS_MISSING_HINT,
                    ShellMindNotificationService.replyDirect(ctx, "张三", "好的"));

            // ShizukuCompatHub 启动命令含僵尸清理与 setsid 脱离会话，且严禁使用 pkill -f 误杀父 sh -c 进程
            String bootCmd = ShizukuCompatHub.buildAppProcessBootCommand(ctx);
            assertFalse("pkill -f kills parent sh -c command line containing sm_shz_hub",
                    bootCmd.contains("pkill -f"));
            assertTrue(bootCmd.contains("pidof sm_shz_hub"));
            assertTrue(bootCmd.contains("killall sm_shz_hub"));
            assertTrue(bootCmd.contains("setsid"));
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 8. 修复 1：设置弹窗持有独立 activeSettingsDialogRef，不再误覆写 activePairConnectDialogRef
    @Test
    public void settingsDialogUsesIndependentRefWithoutOverwritingPairConnectRef() throws Exception {
        String mainSrc = readMainJava("MainActivity.java");
        int settingsStart = mainSrc.indexOf("private void showSettingsDialog()");
        assertTrue("showSettingsDialog must exist", settingsStart > 0);
        int settingsEnd = mainSrc.indexOf("private void showDeviceHealthDialog()", settingsStart);
        assertTrue("showDeviceHealthDialog must follow showSettingsDialog", settingsEnd > settingsStart);
        String settingsBody = mainSrc.substring(settingsStart, settingsEnd);

        assertTrue("showSettingsDialog must use activeSettingsDialogRef",
                settingsBody.contains("activeSettingsDialogRef"));
        assertFalse("showSettingsDialog must NOT touch activePairConnectDialogRef",
                settingsBody.contains("activePairConnectDialogRef"));
        assertFalse("showSettingsDialog must NOT touch pairConnectDialogReplacing",
                settingsBody.contains("pairConnectDialogReplacing"));
        assertFalse("showSettingsDialog must NOT touch pairConnectDialogShouldReopenOnResume",
                settingsBody.contains("pairConnectDialogShouldReopenOnResume"));

        String pairCtrlSrc = readMainJava("PairConnectDialogController.java");
        int pairStart = pairCtrlSrc.indexOf("void showPairConnectDialog()");
        assertTrue(pairStart > 0);
        String pairBody = pairCtrlSrc.substring(pairStart);
        assertTrue("showPairConnectDialog must still manage activePairConnectDialogRef",
                pairBody.contains("activePairConnectDialogRef = new java.lang.ref.WeakReference<>(dlgRef[0]);"));

        int refreshStart = pairCtrlSrc.indexOf("void refreshPairConnectDialogIfNeeded(");
        int refreshEnd = pairCtrlSrc.indexOf("void showPairConnectDialog()", refreshStart);
        String refreshBody = pairCtrlSrc.substring(refreshStart, refreshEnd);
        assertTrue(refreshBody.contains("activePairConnectDialogRef"));
        assertFalse("refreshPairConnectDialogIfNeeded must NOT touch activeSettingsDialogRef",
                refreshBody.contains("activeSettingsDialogRef"));
    }

    // 9. 修复 2：全端隐身入口（VoiceTriggerActivity + FastNluEngine）统一到 AutoStealthGuard，无 WRITE_SECURE_SETTINGS 亦可 1 级隐身与无损退出
    @Test
    public void stealthEntriesUnifiedToAutoStealthGuardWithToggleAndNoSecureSettings() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v42_stealth").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            assertFalse("Stealth must start inactive", AutoStealthGuard.isTrueStealthActive(ctx));

            // 模拟 ACTION_CLEAN_SHIELD 第一次触发：进入真隐身
            AutoStealthGuard.StealthToggleResult enterRes = AutoStealthGuard.toggleTrueStealth(ctx, false);
            assertTrue("First toggle must enter stealth", enterRes.stealthActive);
            assertFalse("Level-1 stealth must succeed without WRITE_SECURE_SETTINGS", enterRes.failed);
            assertTrue(AutoStealthGuard.isTrueStealthActive(ctx));
            assertTrue(ConfigManager.isCleanShieldStealthActive(ctx));

            // 模拟 ACTION_CLEAN_SHIELD 第二次触发：无损退出恢复
            AutoStealthGuard.StealthToggleResult exitRes = AutoStealthGuard.toggleTrueStealth(ctx, false);
            assertFalse("Second toggle must exit stealth", exitRes.stealthActive);
            assertFalse(exitRes.failed);
            assertFalse(AutoStealthGuard.isTrueStealthActive(ctx));
            assertFalse(ConfigManager.isCleanShieldStealthActive(ctx));

            // FastNluEngine 语音指令「开启隐身模式」与「退出隐身模式」统一走 AutoStealthGuard
            FastNluEngine.FastResult voiceOn = FastNluEngine.tryExecuteLocal(ctx, "开启隐身模式");
            assertTrue(voiceOn.matched);
            assertEquals("已进入隐私隐身模式", voiceOn.badge);
            assertTrue(AutoStealthGuard.isTrueStealthActive(ctx));

            FastNluEngine.FastResult voiceOff = FastNluEngine.tryExecuteLocal(ctx, "退出隐身模式");
            assertTrue(voiceOff.matched);
            assertEquals("已退出隐私隐身模式", voiceOff.badge);
            assertFalse(AutoStealthGuard.isTrueStealthActive(ctx));
        } finally {
            deleteRecursively(tmpDir);
        }

        // 源码边界校验：VoiceTriggerActivity 与 FastNluEngine 不再直接走旧 PrivilegeSeedManager 隐身接口
        String voiceSrc = readMainJava("VoiceTriggerActivity.java");
        assertTrue(voiceSrc.contains("AutoStealthGuard.toggleTrueStealth"));
        assertFalse(voiceSrc.contains("PrivilegeSeedManager.enterCleanShieldMode"));

        String nluSrc = readMainJava("FastNluEngine.java");
        assertTrue(nluSrc.contains("AutoStealthGuard.enterTrueStealth"));
        assertTrue(nluSrc.contains("AutoStealthGuard.exitTrueStealth"));
        assertFalse(nluSrc.contains("PrivilegeSeedManager.enterCleanShieldMode"));
        assertFalse(nluSrc.contains("PrivilegeSeedManager.exitCleanShieldMode"));
    }

    // 10. 修复 3：打通多通道与 4G 远程 E2EE 下的电脑记忆拉取与偏好上报
    @Test
    public void remoteE2eeMultiChannelMemoryFetchAndProposeWorkWithoutLegacyPairing() throws Exception {
        byte[] key32 = new byte[32];
        for (int i = 0; i < 32; i++) key32[i] = (byte) (0x21 + i);
        final String keyB64 = Base64.getEncoder().encodeToString(key32);
        final String keyId = "a1b2c3d4";

        final List<String> observedMethodAndPath = new CopyOnWriteArrayList<>();
        final AtomicReference<String> observedProposeTitle = new AtomicReference<>("");
        final AtomicReference<String> observedProposeContent = new AtomicReference<>("");
        final AtomicInteger e2eeHitCount = new AtomicInteger(0);

        String fixtureHost = "shellmind-fixture.internal";
        assertTrue("JVM fixture must stay on this machine", java.net.InetAddress.getByName(fixtureHost).isLoopbackAddress());
        File tmpDir = Files.createTempDirectory("sm_v42_mem_e2ee").toFile();
        try (ServerSocket ss = new ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))) {
            final int port = ss.getLocalPort();
            Thread server = new Thread(() -> {
                while (!ss.isClosed()) {
                    try (Socket sock = ss.accept()) {
                        sock.setSoTimeout(3000);
                        InputStream in = sock.getInputStream();
                        StringBuilder hdr = new StringBuilder();
                        int cur;
                        while ((cur = in.read()) != -1) {
                            hdr.append((char) cur);
                            int len = hdr.length();
                            if (len >= 4 && hdr.charAt(len - 4) == '\r' && hdr.charAt(len - 3) == '\n'
                                    && hdr.charAt(len - 2) == '\r' && hdr.charAt(len - 1) == '\n') {
                                break;
                            }
                        }
                        String headerText = hdr.toString();
                        String[] lines = headerText.split("\r\n");
                        String reqLine = lines.length > 0 ? lines[0] : "";
                        int contentLen = 0;
                        for (String l : lines) {
                            if (l.toLowerCase(java.util.Locale.ROOT).startsWith("content-length:")) {
                                contentLen = Integer.parseInt(l.substring("content-length:".length()).trim());
                            }
                        }
                        byte[] bodyBytes = new byte[contentLen];
                        int read = 0;
                        while (read < contentLen) {
                            int n = in.read(bodyBytes, read, contentLen - read);
                            if (n < 0) break;
                            read += n;
                        }
                        String reqBody = new String(bodyBytes, StandardCharsets.UTF_8);

                        byte[] outBytes;
                        if (reqLine.contains(ExoE2eeCrypto.E2EE_ENDPOINT_PATH)) {
                            e2eeHitCount.incrementAndGet();
                            JSONObject reqEnv = new JSONObject(reqBody);
                            JSONObject inner = ExoE2eeCrypto.decryptRequestEnvelopeForVerify(
                                    key32, keyId, reqEnv, System.currentTimeMillis(), 300_000L);
                            String innerMethod = inner.getString("method");
                            String innerPath = inner.getString("path");
                            observedMethodAndPath.add(innerMethod + " " + innerPath);
                            JSONObject respData = new JSONObject();
                            if ("GET".equals(innerMethod) && "/api/exoskeleton/memory/cards".equals(innerPath)) {
                                respData.put("cards", new JSONArray()
                                        .put(new JSONObject()
                                                .put("id", "mem-e2ee-1")
                                                .put("path", "cortex/domains/work.md")
                                                .put("category", "工作偏好")
                                                .put("text", "远程 E2EE 同步来的记忆卡")));
                            } else if ("POST".equals(innerMethod) && "/api/exoskeleton/memory/propose".equals(innerPath)) {
                                JSONObject bObj = inner.getJSONObject("body");
                                observedProposeTitle.set(bObj.optString("title", ""));
                                observedProposeContent.set(bObj.optString("content", ""));
                                respData.put("ok", true).put("id", "prop-1");
                            }
                            JSONObject respEnv = ExoE2eeCrypto.encryptResponseEnvelopeDeterministic(
                                    key32, keyId, 200, respData,
                                    ExoE2eeCrypto.generateRandomIv12(),
                                    System.currentTimeMillis(),
                                    reqEnv.getString("nonce"));
                            outBytes = respEnv.toString().getBytes(StandardCharsets.UTF_8);
                        } else if (reqLine.startsWith("GET /api/exoskeleton/memory/cards")) {
                            observedMethodAndPath.add("GET /api/exoskeleton/memory/cards");
                            outBytes = new JSONObject()
                                    .put("cards", new JSONArray()
                                            .put(new JSONObject()
                                                    .put("id", "mem-usb-1")
                                                    .put("path", "cortex/domains/usb.md")
                                                    .put("text", "USB 引擎记忆卡")))
                                    .toString().getBytes(StandardCharsets.UTF_8);
                        } else if (reqLine.startsWith("POST /api/exoskeleton/memory/propose")) {
                            observedMethodAndPath.add("POST /api/exoskeleton/memory/propose");
                            JSONObject bObj = new JSONObject(reqBody);
                            observedProposeTitle.set(bObj.optString("title", ""));
                            observedProposeContent.set(bObj.optString("content", ""));
                            outBytes = new JSONObject().put("ok", true).toString().getBytes(StandardCharsets.UTF_8);
                        } else {
                            outBytes = "{\"ok\":false}".getBytes(StandardCharsets.UTF_8);
                        }

                        String httpResp = "HTTP/1.1 200 OK\r\nContent-Type: application/json; charset=UTF-8\r\n"
                                + "Content-Length: " + outBytes.length + "\r\nConnection: close\r\n\r\n";
                        OutputStream os = sock.getOutputStream();
                        os.write(httpResp.getBytes(StandardCharsets.US_ASCII));
                        os.write(outBytes);
                        os.flush();
                    } catch (Throwable ignored) {}
                }
            }, "sm-test-e2ee-mem");
            server.setDaemon(true);
            server.start();

            Map<String, Object> spStore = new ConcurrentHashMap<>();
            Context ctx = createInMemoryContext(tmpDir, spStore);
            ExoRemoteClient.clearUsbDirectCache();
            ExoRemoteClient.testCellularOnlyOverride = true; // 模拟纯 4G/5G 蜂窝网络
            ExoRemoteClient.setUsbDirectOverrideForTest(false);
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;

            // 未配置任何主机时，不能同步电脑记忆
            assertFalse(ExoHostProfileStore.hasAnyConfiguredHost(ctx));
            assertFalse(ExoRemoteClient.canSyncDesktopMemory(ctx));

            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "remote-e2ee-host", "实验室主机", "", Collections.emptyList(),
                    Collections.singletonList("http://" + fixtureHost + ":" + port),
                    "", keyB64, keyId, ExoHostProfileStore.DEFAULT_AGENT_HOST_ID);
            ExoHostProfileStore.upsertHost(ctx, host, true);
            {
                assertTrue("Test host must have valid E2EE key+keyId", host.hasE2ee());
            }

            // 确认旧版单机 ConfigManager.isExoPaired 为 false，但多通道门禁放行！
            assertFalse("Legacy isExoPaired must be false when no hub_token", ConfigManager.isExoPaired(ctx));
            assertTrue("hasAnyConfiguredHost must be true", ExoHostProfileStore.hasAnyConfiguredHost(ctx));
            assertTrue("canSyncDesktopMemory must be true for configured host",
                    ExoRemoteClient.canSyncDesktopMemory(ctx));

            // 隐身态下必须禁止同步
            ConfigManager.setCleanShieldStealthActive(ctx, true);
            assertFalse(ExoRemoteClient.canSyncDesktopMemory(ctx));
            ConfigManager.setCleanShieldStealthActive(ctx, false);

            // 1) 拉取电脑记忆卡（走 requestEngineJson / 4G E2EE）
            ExoRemoteClient.MemoryCardsSyncResult fetchRes = ExoRemoteClient.fetchExoskeletonMemoryCards(ctx);
            assertTrue("fetchExoskeletonMemoryCards must succeed over multi-channel/E2EE: " + fetchRes.message,
                    fetchRes.ok);
            assertEquals("Expected 1 card, got: " + fetchRes.cards.size() + " msg=" + fetchRes.message,
                    1, fetchRes.cards.size());
            String cardText = fetchRes.cards.get(0).text;
            assertTrue("Unexpected card text=[" + cardText + "] (E2EE)"
                            + " ip=" + fixtureHost + " e2eeHits=" + e2eeHitCount.get()
                            + " paths=" + observedMethodAndPath,
                    cardText.contains("远程 E2EE 同步来的记忆卡"));

            // 2) 上报偏好记忆到电脑（走 requestEngineJson / 4G E2EE）
            ExoRemoteClient.MemoryProposeResult propRes = ExoRemoteClient.proposeMemoryCardToDesktop(
                    ctx, "work", "回复风格", "汇报结论先给核心数字");
            assertTrue("proposeMemoryCardToDesktop must succeed over multi-channel/E2EE: " + propRes.message,
                    propRes.synced);
            assertEquals("回复风格", observedProposeTitle.get());
            assertEquals("汇报结论先给核心数字", observedProposeContent.get());

            assertTrue(observedMethodAndPath.contains("GET /api/exoskeleton/memory/cards"));
            assertTrue(observedMethodAndPath.contains("POST /api/exoskeleton/memory/propose"));
            {
                assertEquals("Both fetch and propose must travel through /api/exoskeleton/v1/e2ee",
                        2, e2eeHitCount.get());
            }
        } finally {
            deleteRecursively(tmpDir);
        }

        // 源码门禁检查：MainActivity & CommandCoordinator 均放行多通道主机
        String mainSrc = readMainJava("MainActivity.java");
        assertTrue(mainSrc.contains("private boolean canSyncDesktopMemoryNow()"));
        assertTrue(mainSrc.contains("ExoRemoteClient.canSyncDesktopMemory(this)"));
        String coordSrc = readMainJava("CommandCoordinator.java");
        assertTrue(coordSrc.contains("if (ExoRemoteClient.canSyncDesktopMemory(app))"));
    }

    // 11. 修复 4：后台副屏引导卡保存 pendingBgRetryPrompt，就绪后原子消费且仅续跑一次
    @Test
    public void bgPermissionGuideCardAutoResumeConsumesAtomicallyAndClearsOnCancelOrNewSession() throws Exception {
        AtomicReference<String> pending = new AtomicReference<>("帮我在后台查一下明天北京天气");

        // 未就绪时绝不消费
        assertEquals("", MainActivity.consumePendingBgRetryPrompt(pending, false, false));
        assertEquals("帮我在后台查一下明天北京天气", pending.get());

        // 正在执行中时绝不消费
        assertEquals("", MainActivity.consumePendingBgRetryPrompt(pending, true, true));
        assertEquals("帮我在后台查一下明天北京天气", pending.get());

        // 就绪且空闲时原子消费并立即清空防重
        assertEquals("帮我在后台查一下明天北京天气", MainActivity.consumePendingBgRetryPrompt(pending, true, false));
        assertEquals("", pending.get());

        // 再次回调（如 binderReceived + pairSuccess 双重触发）绝不重复执行
        assertEquals("", MainActivity.consumePendingBgRetryPrompt(pending, true, false));

        // 源码接线检查：引导卡记录、先不用/新会话清空、唤醒回调续跑（含 WirelessPairingWizardDialog）
        String mainSrc = readMainJava("MainActivity.java");
        String wizardSrc = readMainJava("WirelessPairingWizardDialog.java");
        assertTrue(mainSrc.contains("pendingBgRetryPrompt.set(retryPrompt.trim());"));
        assertTrue(mainSrc.contains("后台副屏已就绪，正在自动续跑刚才的任务"));
        assertTrue(mainSrc.contains("maybeResumePendingBgRetryTaskIfReady(false);"));
        assertTrue(wizardSrc.contains("maybeResumePendingBgRetryTaskIfReady(true)"));
    }

    // 12. 修复 5：统一 /doctor、全角 ／doctor、悬浮窗命令与桌面快捷方式 open_doctor 到新版设备状态体检弹窗
    @Test
    public void slashDoctorAndShortcutUnifiedToNewDeviceHealthDialog() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v42_doctor").toFile();
        final AtomicInteger openHealthCount = new AtomicInteger(0);
        CommandCoordinator.UiSink mockSink = new CommandCoordinator.UiSink() {
            @Override public void onUserTurn(String text) {}
            @Override public void onFastReflexHit(FastNluEngine.FastResult result) {}
            @Override public void onSystemNote(String note) {}
            @Override public void onThought(String thought) {}
            @Override public void onAssistantMessage(String markdown, String modelTag) {}
            @Override public void onToolAudit(boolean approved, String title, String detail) {}
            @Override public void onThemeUpdated() {}
            @Override public void onConfigUpdated() {}
            @Override public boolean requestHighRiskApproval(String p, String c, String e) { return false; }
            @Override public void onBusyStateChanged(boolean busy) {}
            @Override public void onOpenDeviceHealthRequested() {
                openHealthCount.incrementAndGet();
            }
        };
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            CommandCoordinator.attachSink(mockSink);

            assertTrue("/doctor must be handled by CommandCoordinator",
                    CommandCoordinator.handleUserCommand(ctx, "/doctor"));
            assertEquals(1, openHealthCount.get());

            assertTrue("Full-width ／doctor must also be handled",
                    CommandCoordinator.handleUserCommand(ctx, "\uFF0Fdoctor"));
            assertEquals(2, openHealthCount.get());
        } finally {
            CommandCoordinator.detachSink(mockSink);
            deleteRecursively(tmpDir);
        }

        String mainSrc = readMainJava("MainActivity.java");
        int submitStart = mainSrc.indexOf("private void submitInputFromWorkbench()");
        int submitEnd = mainSrc.indexOf("private void refreshModelSpinner()", submitStart);
        String submitBody = mainSrc.substring(submitStart, submitEnd);
        assertTrue("submitInputFromWorkbench /doctor must open showDeviceHealthDialog()",
                submitBody.contains("showDeviceHealthDialog()"));
        assertFalse("submitInputFromWorkbench must NOT call switchTab(\"doctor\")",
                submitBody.contains("switchTab(\"doctor\")"));

        int intentStart = mainSrc.indexOf("private void handleIncomingTabIntent(");
        int intentEnd = mainSrc.indexOf("public boolean dispatchTouchEvent(", intentStart);
        String intentBody = mainSrc.substring(intentStart, intentEnd);
        assertTrue("ACTION_OPEN_TAB tab=doctor must open showDeviceHealthDialog()",
                intentBody.contains("\"doctor\".equalsIgnoreCase(tab)")
                        && intentBody.contains("showDeviceHealthDialog()"));
    }

    // 13. 修复 6：备份弹窗与悬浮窗文案修正一致
    @Test
    public void backupAndOverlayHudCopyAreHonestAndConsistent() throws Exception {
        String mainSrc = readMainJava("MainActivity.java");
        assertTrue(mainSrc.contains("\"复制配置备份（不含密钥）\""));
        assertTrue(mainSrc.contains("已检测到剪贴板中的配置备份"));
        assertFalse("Must NOT mislead user with 导出加密备份", mainSrc.contains("导出加密备份"));
        assertFalse("Must NOT mislead user with 已检测到加密备份", mainSrc.contains("已检测到加密备份"));

        String hudSrc = readMainJava("OverlayHudManager.java");
        assertTrue(hudSrc.contains("\"已关闭悬浮球，可在 抽屉 → 设置 → 隐私与隐身 → 屏幕边缘轻滑唤起 重新开启\""));
        assertTrue(hudSrc.contains("btnToggleKeyboard.setText(\"键盘\")"));
        assertFalse("Must NOT have emoji keyboard label", hudSrc.contains("\"⌨ 键盘\"") || hudSrc.contains("\"⌨键盘\""));
    }

    // 14. 战场 1 复测闭环：自然口语隐身开关、口语查取件码、取件码去重不重复拼接
    @Test
    public void naturalStealthSwitchPickupQueryAndNoDuplicateConcatenation() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v42_s1_retest").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());

            // A. 自然口语隐身进退：隐身 / 开启隐身 / 进入隐身 / 一键隐身 / 打开隐身 <-> 退出隐身 / 关闭隐身 / 恢复开发者 / 取消隐身
            for (String enterPhrase : java.util.Arrays.asList("隐身", "开启隐身", "进入隐身", "一键隐身", "打开隐身")) {
                AutoStealthGuard.exitTrueStealth(ctx);
                assertFalse(AutoStealthGuard.isTrueStealthActive(ctx));
                FastNluEngine.FastResult onRes = FastNluEngine.tryExecuteLocal(ctx, enterPhrase);
                assertTrue("Enter phrase must match offline: " + enterPhrase, onRes.matched);
                assertEquals("已进入隐私隐身模式", onRes.badge);
                assertTrue("Must enter level-1 stealth for: " + enterPhrase, AutoStealthGuard.isTrueStealthActive(ctx));
            }
            for (String exitPhrase : java.util.Arrays.asList("退出隐身", "关闭隐身", "恢复开发者", "取消隐身")) {
                AutoStealthGuard.enterTrueStealth(ctx, false);
                assertTrue(AutoStealthGuard.isTrueStealthActive(ctx));
                FastNluEngine.FastResult offRes = FastNluEngine.tryExecuteLocal(ctx, exitPhrase);
                assertTrue("Exit phrase must match offline: " + exitPhrase, offRes.matched);
                assertEquals("已退出隐私隐身模式", offRes.badge);
                assertFalse("Must exit level-1 stealth for: " + exitPhrase, AutoStealthGuard.isTrueStealthActive(ctx));
            }
            // 不误劫持场景卡片与疑问句
            assertEquals(FastNluEngine.StealthCommandKind.NONE,
                    FastNluEngine.matchOfflineStealthCommand("我要进银行打开隐身"));
            assertEquals(FastNluEngine.StealthCommandKind.NONE,
                    FastNluEngine.matchOfflineStealthCommand("把隐身和远程摆出来"));
            assertEquals(FastNluEngine.StealthCommandKind.NONE,
                    FastNluEngine.matchOfflineStealthCommand("为什么开启隐身模式后连不上电脑？"));

            // B. 取件码落盘提取与重复拼接清理
            assertEquals("菜鸟驿站 12-3-4567",
                    FastNluEngine.extractQuickPocketNoteBody("帮我记个取件码 菜鸟驿站 12-3-4567"));
            assertEquals("菜鸟驿站 12-3-4567",
                    FastNluEngine.extractQuickPocketNoteBody("帮我记个取件码 菜鸟驿站 12-3-4567帮我记个取件码 菜鸟驿站 12-3-4567"));
            assertEquals("菜鸟驿站 12-3-4567",
                    FastNluEngine.extractQuickPocketNoteBody("帮我记个取件码 菜鸟驿站 12-3-4567 菜鸟驿站 12-3-4567"));

            FastNluEngine.FastResult saveRes = FastNluEngine.tryExecuteLocal(ctx, "帮我记个取件码 菜鸟驿站 12-3-4567");
            assertTrue(saveRes.matched);
            assertTrue(saveRes.summary.contains("菜鸟驿站 12-3-4567"));
            assertFalse("Saved summary must not duplicate pickup code",
                    saveRes.summary.contains("12-3-4567帮我记个取件码"));

            JSONArray stored = DualMemoryVault.loadPocketItems(ctx, true);
            assertEquals(1, stored.length());
            assertEquals("菜鸟驿站 12-3-4567", stored.getJSONObject(0).getString("topic"));
            assertEquals("", stored.getJSONObject(0).getString("note"));
            assertEquals("菜鸟驿站 12-3-4567",
                    DualMemoryVault.formatPocketDisplayLine("菜鸟驿站 12-3-4567", "菜鸟驿站 12-3-4567", " · "));
            assertEquals("菜鸟驿站东门二号柜 12-3-4567 顺手帮室友带一下",
                    DualMemoryVault.formatPocketDisplayLine(
                            "菜鸟驿站东门二号柜 12-3-4567",
                            "菜鸟驿站东门二号柜 12-3-4567 顺手帮室友带一下",
                            " · "));

            // C. 口语查取件码命中（先于问号拦截与无 AI 兜底）
            for (String queryPhrase : java.util.Arrays.asList(
                    "我刚才记了什么取件码",
                    "我刚才记了什么取件码？",
                    "刚才记的取件码",
                    "我的取件码是什么",
                    "取件码有哪些",
                    "查一下取件码"
            )) {
                assertEquals("Should classify as PICKUP_CODE: " + queryPhrase,
                        FastNluEngine.PocketQueryKind.PICKUP_CODE,
                        FastNluEngine.matchOfflinePocketQuery(queryPhrase));
                FastNluEngine.FastResult qRes = FastNluEngine.tryExecuteLocal(ctx, queryPhrase);
                assertTrue("Query must hit offline PocketLedger: " + queryPhrase, qRes.matched);
                assertTrue("Query reply must contain pickup code: " + queryPhrase,
                        qRes.summary.contains("菜鸟驿站 12-3-4567"));
                assertFalse("Query reply must not duplicate pickup code: " + queryPhrase,
                        qRes.summary.contains("12-3-4567：菜鸟驿站")
                                || qRes.summary.contains("12-3-4567帮我记"));
            }
            assertEquals(FastNluEngine.PocketQueryKind.NONE,
                    FastNluEngine.matchOfflinePocketQuery("怎么查取件码？"));
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    // 15. 战场 1 复测闭环：真隐身禁唤悬浮窗、MainActivity 不弹回 L1、体检第 6 项新文案、去 (RECORD_AUDIO) 与 logcat 防护
    @Test
    public void stealthOverlayBlockingL1StabilityCleanCopyAndLogcatGuard() throws Exception {
        // 1) VoiceTriggerActivity & OverlayHudManager 真隐身禁唤悬浮窗
        String voiceSrc = readMainJava("VoiceTriggerActivity.java");
        assertTrue(voiceSrc.contains("if (res.stealthActive || AutoStealthGuard.isTrueStealthActive(getApplicationContext()))"));
        assertTrue(voiceSrc.contains("OverlayHudManager.dismissAll(getApplicationContext())"));

        String hudSrc = readMainJava("OverlayHudManager.java");
        assertTrue(hudSrc.contains("AutoStealthGuard.isTrueStealthActive(ctx)"));
        assertTrue(hudSrc.contains("l1Root.setClipToOutline(true);"));
        assertTrue(hudSrc.contains("还没开启麦克风权限，点下方「说话」即可授权"));

        // 2) MainActivity.onResume 不再无条件把 L1 弹回 L0，且真隐身时主动清零悬浮窗
        String mainSrc = readMainJava("MainActivity.java");
        int resumeStart = mainSrc.indexOf("protected void onResume()");
        int resumeEnd = mainSrc.indexOf("public void onWindowFocusChanged(", resumeStart);
        String resumeBody = mainSrc.substring(resumeStart, resumeEnd);
        assertFalse("onResume must NOT force-collapse L1 back to L0",
                resumeBody.contains("collapseToCapsuleIfExpanded"));
        assertTrue("onResume must dismiss overlay if true stealth is active",
                resumeBody.contains("AutoStealthGuard.isTrueStealthActive(this)")
                        && resumeBody.contains("OverlayHudManager.dismissAll(this)"));

        // 3) 体检第 6 项更新文案 + 去 (RECORD_AUDIO) 常量
        String doctorDetail = ShellMindDoctor.humanizeExoBridgeDetail("");
        assertTrue("Doctor seam-6 must use updated capsule copy",
                doctorDetail.contains("点顶部连接状态胶囊，或在抽屉「设置 → " + ProductTruthRegistry.SETTINGS_MY_PC + "」完成配对"));
        assertFalse("Doctor seam-6 must not use outdated 随身助理 prompt",
                doctorDetail.contains("点顶部「随身助理」"));

        String voiceEngineSrc = readMainJava("UniversalVoiceEngine.java");
        assertFalse("Voice error must not expose raw (RECORD_AUDIO) constant",
                voiceEngineSrc.contains("(RECORD_AUDIO)"));
        assertTrue(voiceEngineSrc.contains("还没开启麦克风权限，点下方「说话」即可授权"));

        // 4) 仅在非特权 Mode.SHELL 路径拦截全设备 logcat，Shizuku/ROOT 绝不拦截，且不误伤普通诊断命令
        assertTrue(PrivilegeExecutor.isUnsafeUnprivilegedLogcatCommand("logcat -d"));
        assertTrue(PrivilegeExecutor.isUnsafeUnprivilegedLogcatCommand("/system/bin/logcat -d -t 50"));
        assertTrue(PrivilegeExecutor.isUnsafeUnprivilegedLogcatCommand("echo hi; logcat -d"));
        assertTrue(PrivilegeExecutor.isUnsafeUnprivilegedLogcatCommand(PrivilegeExecutor.Mode.SHELL, "logcat -d"));
        assertFalse("Shizuku mode must NEVER block logcat",
                PrivilegeExecutor.isUnsafeUnprivilegedLogcatCommand(PrivilegeExecutor.Mode.SHIZUKU, "logcat -d"));
        assertFalse("ROOT mode must NEVER block logcat",
                PrivilegeExecutor.isUnsafeUnprivilegedLogcatCommand(PrivilegeExecutor.Mode.ROOT, "logcat -d"));
        assertFalse(PrivilegeExecutor.isUnsafeUnprivilegedLogcatCommand("getprop ro.product.model"));
        assertFalse(PrivilegeExecutor.isUnsafeUnprivilegedLogcatCommand("dumpsys battery"));
        assertFalse("Quoted grep regex containing |logcat must not be misclassified",
                PrivilegeExecutor.isUnsafeUnprivilegedLogcatCommand("dumpsys dropbox | grep -E \"crash|logcat\""));
        assertFalse(PrivilegeExecutor.isUnsafeUnprivilegedLogcatCommand("logcat --help"));

        // 4b) CommandCoordinator.requestEmergencyStop 仅收回脉冲无障碍，绝不误杀用户手动开启的无障碍
        String ccSrc = readMainJava("CommandCoordinator.java");
        int stopStart = ccSrc.indexOf("public static void requestEmergencyStop(");
        int stopEnd = ccSrc.indexOf("public static void requestHumanTakeover(", stopStart);
        assertTrue(stopStart > 0 && stopEnd > stopStart);
        String stopBody = ccSrc.substring(stopStart, stopEnd);
        assertFalse("requestEmergencyStop must NOT call forceDisableOwnAccessibility",
                stopBody.contains("forceDisableOwnAccessibility"));
        assertTrue("requestEmergencyStop must use disableOwnAccessibilityIfPulsedOnly",
                stopBody.contains("disableOwnAccessibilityIfPulsedOnly"));

        // 5) HudForegroundService.demoteMicQuietly 严禁调 startForegroundService，防止 dismissAll 竞态引发 ForegroundServiceDidNotStartInTimeException
        String fgsSrc = readMainJava("HudForegroundService.java");
        int demoteStart = fgsSrc.indexOf("public static void demoteMicQuietly(");
        int demoteEnd = fgsSrc.indexOf("public static void stopQuietly(", demoteStart);
        assertTrue(demoteStart > 0 && demoteEnd > demoteStart);
        String demoteBody = fgsSrc.substring(demoteStart, demoteEnd);
        assertFalse("demoteMicQuietly must NEVER call startForegroundService",
                demoteBody.contains("startForegroundService"));
        assertTrue("HudForegroundService.ensureStarted must respect true stealth guard",
                fgsSrc.contains("AutoStealthGuard.isTrueStealthActive(app)"));
    }

    // 16. 战场 2 复测闭环：活跃 turn 禁覆写 SESSION_HISTORY、单条热换肤审计、本机完成标签、exo_remote 失败标未完成、自身密码框拦截、磁吸卡实时刷新
    @Test
    public void battlefield2SixFixesRegressionGuards() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v42_b2_fixes").toFile();
        final List<String> vaultScopes = new CopyOnWriteArrayList<>();
        DualMemoryVault.VaultChangeListener listener = vaultScopes::add;
        DualMemoryVault.addChangeListener(listener);
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());

            // (1) 活跃 turn 期间严禁 reloadActiveSessionIntoMemory 用磁盘旧历史覆写内存 SESSION_HISTORY
            HarnessSessionStore.SessionMeta meta = HarnessSessionStore.ensureActiveSession(ctx);
            JSONArray oldDiskHistory = new JSONArray()
                    .put(new JSONObject()
                            .put("role", "user")
                            .put("parts", new JSONArray().put(new JSONObject().put("text", "上一轮问题"))));
            HarnessSessionStore.saveLlmHistory(ctx, meta.id, oldDiskHistory);
            CommandCoordinator.setAgentLoopRunningForTest(false, null);
            CommandCoordinator.reloadActiveSessionIntoMemory(ctx);
            assertEquals(1, CommandCoordinator.snapshotHistory().length());

            // 模拟进入活跃 turn（例如正在阻塞等待 request_credential_card 或 askUserApproval）
            CommandCoordinator.setAgentLoopRunningForTest(true, meta.id);
            assertTrue(CommandCoordinator.isTurnInFlight());
            assertTrue(CommandCoordinator.isSessionRunning(meta.id));
            assertTrue(MainActivity.shouldSkipDiskTimelineReload(true, 0));
            assertTrue(MainActivity.shouldSkipDiskTimelineReload(false, 1));
            assertFalse(MainActivity.shouldSkipDiskTimelineReload(false, 0));

            CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", "本轮新问题"))));
            CommandCoordinator.appendRawTurnToHistoryForTest(new JSONObject()
                    .put("role", "model")
                    .put("parts", new JSONArray().put(new JSONObject().put("functionCall",
                            new JSONObject().put("name", "run_shell")))));
            assertEquals(3, CommandCoordinator.snapshotHistory().length());

            // 活跃期间误触发 reloadActiveSessionIntoMemory -> 必须拦截，内存保持 3 条绝不回退！
            CommandCoordinator.reloadActiveSessionIntoMemory(ctx);
            JSONArray afterBlockedReload = CommandCoordinator.snapshotHistory();
            assertEquals("Active turn SESSION_HISTORY must NOT be rolled back by disk reload",
                    3, afterBlockedReload.length());
            assertEquals("本轮新问题", afterBlockedReload.getJSONObject(1)
                    .getJSONArray("parts").getJSONObject(0).getString("text"));

            // 结束 turn 后恢复允许重载
            CommandCoordinator.setAgentLoopRunningForTest(false, null);
            CommandCoordinator.reloadActiveSessionIntoMemory(ctx);
            assertEquals(1, CommandCoordinator.snapshotHistory().length());

            // (2) update_theme 先 emitToolAudit 写盘再触发 sink.onThemeUpdated()，杜绝重复渲染 2 条审计卡
            String coordSrc = readMainJava("CommandCoordinator.java");
            int themeStart = coordSrc.indexOf("if (\"update_theme\".equals(name))");
            int themeEnd = coordSrc.indexOf("if (\"assemble_surface\".equals(name))", themeStart);
            assertTrue(themeStart > 0 && themeEnd > themeStart);
            String themeBody = coordSrc.substring(themeStart, themeEnd);
            int auditIdx = themeBody.indexOf("emitToolAudit(");
            int updateIdx = themeBody.indexOf("sink.onThemeUpdated()");
            assertTrue("update_theme must emitToolAudit before sink.onThemeUpdated()",
                    auditIdx > 0 && updateIdx > auditIdx);

            // (3) 手机独立模型结果卡右上角显示「本机完成」，仅电脑外骨骼/远程引擎显示「电脑完成」
            assertEquals("本机完成", MainActivity.resolveResultCardMetaLabel("ShellMind · gemini-2.5-flash"));
            assertEquals("本机完成", MainActivity.resolveResultCardMetaLabel("ShellMind · deepseek-chat"));
            assertEquals("本机完成", MainActivity.resolveResultCardMetaLabel("ShellMind · local-mock"));
            assertEquals("本机完成", MainActivity.resolveResultCardMetaLabel("本地秒执行"));
            assertEquals("本机完成", MainActivity.resolveResultCardMetaLabel(""));
            assertEquals("电脑完成", MainActivity.resolveResultCardMetaLabel("ShellMind · 电脑端 · 深度思考"));
            assertEquals("电脑完成", MainActivity.resolveResultCardMetaLabel("ShellMind · 电脑端 AI · claude"));
            assertEquals("电脑完成", MainActivity.resolveResultCardMetaLabel("ShellMind · 远程中继 · 主机"));
            assertEquals("电脑完成", MainActivity.resolveResultCardMetaLabel("实验室主机 · 加密直连"));

            // (4) exo_remote 未配对/离线/失败标未完成（琥珀色），仅真实成功标完成
            assertFalse(CommandCoordinator.isExoRemoteAuditSuccess("state", false,
                    "尚未配对桌面端（点顶部「随身助理」或在抽屉「设置」→「连接电脑」完成配对）"));
            assertFalse(CommandCoordinator.isExoRemoteAuditSuccess("state", null, "尚未配对桌面端"));
            assertFalse(CommandCoordinator.isExoRemoteAuditSuccess("command", null, "暂未连上电脑，请求超时"));
            assertFalse(CommandCoordinator.isExoRemoteAuditSuccess("dialogue_send", false,
                    "{\"ok\":false,\"error\":\"unpaired\"}"));
            assertFalse(CommandCoordinator.isExoRemoteAuditSuccess("artifact_upload", null,
                    "{\"ok\":false,\"error\":\"no_image_or_active_bg_display\"}"));
            assertTrue(CommandCoordinator.isExoRemoteAuditSuccess("state", true, "桌面端在线\n{\"seq\":12}"));
            assertTrue(CommandCoordinator.isExoRemoteAuditSuccess("dialogue_send", true, "{\"ok\":true,\"id\":\"d1\"}"));
            assertFalse("Unpaired exo_remote should render amber 未完成 instead of red 已拦截",
                    MainActivity.isSecurityBlockedAudit("连接电脑 [state]", "尚未配对桌面端"));

            // (5) ShellMindAccessibilityService 自身窗口不再一刀切跳过：可见密码框必须触发敏感拦截
            String pwdReason = ShellMindAccessibilityService.classifyOwnWindowPasswordField(true, true);
            assertNotNull("Visible password field in own window must be flagged sensitive", pwdReason);
            assertTrue(pwdReason.contains("isPassword=true"));
            assertNull(ShellMindAccessibilityService.classifyOwnWindowPasswordField(true, false));
            assertNull(ShellMindAccessibilityService.classifyOwnWindowPasswordField(false, true));

            String a11ySrc = readMainJava("ShellMindAccessibilityService.java");
            assertTrue(a11ySrc.contains("scanSelfWindowForPassword("));
            int guardIdx = a11ySrc.indexOf("private String[] evaluateDisplayGuardDetails(");
            int guardEnd = a11ySrc.indexOf("private void scanNodeForGuard(", guardIdx);
            String guardBody = a11ySrc.substring(guardIdx, guardEnd);
            assertTrue("evaluateDisplayGuardDetails must scan own window for password fields",
                    guardBody.contains("scanSelfWindowForPassword("));
            int scanAllIdx = a11ySrc.indexOf("public String scanSensitiveAcrossAllWindows()");
            int scanAllEnd = a11ySrc.indexOf("public SemanticDump dumpSemanticTree(", scanAllIdx);
            String scanAllBody = a11ySrc.substring(scanAllIdx, scanAllEnd);
            assertTrue("scanSensitiveAcrossAllWindows must reuse unified evaluateDisplayGuardDetails (which includes scanSelfWindowForPassword)",
                    scanAllBody.contains("evaluateDisplayGuardDetails("));

            // (6) DualMemoryVault 写入触发实时刷新监听 + pickMostRecentActiveCard 展示最新记忆
            DualMemoryVault.addPocketItem(ctx, "pickup", "取件码 88-2-9012", "菜鸟驿站 88-2-9012", 36);
            assertTrue("addPocketItem must notify pocket change", vaultScopes.contains("pocket"));
            vaultScopes.clear();

            DualMemoryVault.appendDreamingMemory(ctx, "correction", "习惯1", "旧偏好内容", true);
            DualMemoryVault.appendDreamingMemory(ctx, "correction", "习惯2", "最新偏好：周报放周一上午发", true);
            assertTrue("appendDreamingMemory must notify memory change", vaultScopes.contains("memory"));
            List<DualMemoryVault.MemoryCard> memCards = DualMemoryVault.loadHumanMemoryCards(ctx);
            DualMemoryVault.MemoryCard latest = DualMemoryVault.pickMostRecentActiveCard(ctx, memCards);
            assertNotNull(latest);
            assertTrue("Latest memory preview must pick newly added memory",
                    latest.text.contains("最新偏好：周报放周一上午发"));

            // MainActivity 源码接线校验
            String mainSrc = readMainJava("MainActivity.java");
            assertTrue(mainSrc.contains("shouldSkipDiskTimelineReload(CommandCoordinator.isAgentLoopRunning(), pendingLatches.size())"));
            assertTrue(mainSrc.contains("resolveResultCardMetaLabel(cleanSender)"));
            assertTrue(mainSrc.contains("DualMemoryVault.addChangeListener(vaultChangeListener);"));
            assertTrue(mainSrc.contains("DualMemoryVault.removeChangeListener(vaultChangeListener);"));
            assertTrue(mainSrc.contains("public void onVaultDataUpdated(String scope)"));
        } finally {
            DualMemoryVault.removeChangeListener(listener);
            CommandCoordinator.setAgentLoopRunningForTest(false, null);
            CommandCoordinator.clearSessionHistory();
            deleteRecursively(tmpDir);
        }
    }

    private static String readMainJava(String fileName) throws Exception {
        File direct = new File("src/main/java/io/github/shellmind/" + fileName);
        if (!direct.exists()) {
            direct = new File("app/src/main/java/io/github/shellmind/" + fileName);
        }
        assertTrue("Main source file must exist: " + direct.getPath(), direct.exists());
        return new String(Files.readAllBytes(direct.toPath()), StandardCharsets.UTF_8);
    }


    private static Context createInMemoryContext(File filesDir, Map<String, Object> spStore) {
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
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return sp; }
            @Override public String getPackageName() { return "io.github.shellmind"; }
        };
    }

    @Test
    public void fuzzyOcrPinGuardBlocksDroppedCharPaymentPromptsWithoutFalsePositives() {
        assertEquals("payment_blocked",
                ShellMindAccessibilityService.classifyGuardState(false, "安全风控\n请输入支密码\n确认付款 299.00元"));
        assertEquals("payment_blocked",
                ShellMindAccessibilityService.classifyGuardState(false, "输入6位密码完成支付"));
        assertEquals("payment_blocked",
                ShellMindAccessibilityService.classifyGuardState(false, "订单金额 ¥199，请输入付密码"));
        assertEquals("normal",
                ShellMindAccessibilityService.classifyGuardState(false, "实验室核磁谱图核验\n菜鸟驿站 88-2-6619\n有机合成收率 92.5%"));
        assertEquals("normal",
                ShellMindAccessibilityService.classifyGuardState(false, "如何在论文里说明系统安全性与密码学哈希原理"));
    }

    // ==================== 战场 4 跨端修复回归单测（4 项闭环） ====================

    // 17. 修复 1 (S4-05)：拔线断连/电脑停机彻底零假绿灯（全缓存清零 + 无 Wi-Fi 不幻变局域网直连 + UiSink.onDesktopConnectionLost）
    @Test
    public void battlefield4Fix1UnplugDisconnectClearsAllCachesAndZeroFakeGreen() throws Exception {
        // 1) 断连状态同步纯函数必须全清零
        MainActivity.ChannelSyncState off = MainActivity.reconcileChannelCacheAfterEngineDisconnect();
        assertFalse(off.usbConnected);
        assertFalse(off.desktopConnected);
        assertFalse(off.remoteEngineOnline);

        // 2) 当引擎全部通道不可达时，requestEngineJson 立即清 USB 缓存、置离线标志并将主机通道回落为 OFFLINE
        File tmpDir = Files.createTempDirectory("sm_v42_b4_unplug").toFile();
        try {
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());
            int unusedPort;
            try (ServerSocket ss = new ServerSocket(0, 8, java.net.InetAddress.getByName("127.0.0.1"))) {
                unusedPort = ss.getLocalPort();
            }
            ExoHostProfileStore.HostProfile host = new ExoHostProfileStore.HostProfile(
                    "usb-unplug-host",
                    "实验室电脑",
                    "http://127.0.0.1:" + unusedPort,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    "tok-test",
                    "",
                    "",
                    "dsh",
                    "DeepSeek Harness",
                    ExoHostProfileStore.CHANNEL_USB,
                    System.currentTimeMillis());
            ExoHostProfileStore.upsertHost(ctx, host, true);
            ExoRemoteClient.setLastKnownDesktopOfflineForTest(false);
            ExoRemoteClient.testCellularOnlyOverride = true;
            ExoRemoteClient.testDisableLocalhostDefaultPortsDiscovery = true;

            ExoRemoteClient.EngineStatusResult st = ExoRemoteClient.fetchEngineStatus(ctx, host);
            assertFalse("Unreachable USB host must fail status sync", st.ok);
            assertFalse("USB cache must be cleared after failure", ExoRemoteClient.isUsbDirectDetected());
            assertTrue("Desktop offline flag must be raised after failure", ExoRemoteClient.isLastKnownDesktopOffline());
            ExoHostProfileStore.HostProfile after = ExoHostProfileStore.getActiveHost(ctx);
            assertNotNull(after);
            assertEquals("Host lastActiveChannel must fall back to OFFLINE",
                    ExoHostProfileStore.CHANNEL_OFFLINE, after.lastActiveChannel);

            // 3) 清零后在无 Wi-Fi + 本机模型已配置条件下，ConnectionStateEngine 必须诚实退回「随身助理」、零绿点
            ConnectionStateEngine.Snapshot snapWithLocal = ConnectionStateEngine.evaluate(
                    ConnectionStateEngine.RawInputs.builder()
                            .wifiConnected(false)
                            .hotspotActive(false)
                            .usbTunnelReady(false)
                            .desktopPaired(true)
                            .desktopOnline(false)
                            .remoteEngineOnline(false)
                            .localModelConfigured(true)
                            .build());
            assertEquals("随身助理", snapWithLocal.topPillText);
            assertEquals("", snapWithLocal.topPillDotColorHex);
            assertEquals(ConnectionStateEngine.RouteTier.LOCAL_AI, snapWithLocal.activeRouteTier);
            assertFalse(snapWithLocal.isEngineConnected());

            // 4) 无本机模型时诚实退回「离线可用 · 点此连电脑」
            ConnectionStateEngine.Snapshot snapBare = ConnectionStateEngine.evaluate(
                    ConnectionStateEngine.RawInputs.builder()
                            .wifiConnected(false)
                            .usbTunnelReady(false)
                            .desktopPaired(true)
                            .desktopOnline(false)
                            .localModelConfigured(false)
                            .build());
            assertEquals("离线可用 · 点此连电脑", snapBare.topPillText);
            assertEquals("", snapBare.topPillDotColorHex);
            assertEquals(ConnectionStateEngine.RouteTier.OFFLINE, snapBare.activeRouteTier);
        } finally {
            deleteRecursively(tmpDir);
        }

        // 5) 源码接线验证：triggerSilentEngineStatusSyncOnResume 无论 lanCapableNow 真假均清零缓存；UiSink 具备 onDesktopConnectionLost
        String mainSrc = readMainJava("MainActivity.java");
        int syncStart = mainSrc.indexOf("private void triggerSilentEngineStatusSyncOnResume()");
        int syncEnd = mainSrc.indexOf("private void applyEngineChannelSuccess(", syncStart);
        assertTrue(syncStart > 0 && syncEnd > syncStart);
        String syncBody = mainSrc.substring(syncStart, syncEnd);
        assertTrue("triggerSilentEngineStatusSyncOnResume must call clearDesktopOnlineCacheAndRefreshUi on !st.ok",
                syncBody.contains("clearDesktopOnlineCacheAndRefreshUi(\"resume_status_sync_failed\")"));
        int clearIdx = syncBody.indexOf("clearDesktopOnlineCacheAndRefreshUi(\"resume_status_sync_failed\")");
        int lanBranchIdx = syncBody.indexOf("if (lanCapableNow && activityVisible");
        assertTrue("Cache clearing must execute unconditionally BEFORE lanCapableNow branch",
                clearIdx > 0 && lanBranchIdx > clearIdx);

        assertTrue("MainActivity must implement onDesktopConnectionLost",
                mainSrc.contains("public void onDesktopConnectionLost(final String reason)"));
        assertFalse("MainActivity must NOT resurrect dead desktop via stale hasRecentDesktopContact",
                mainSrc.contains("localOrLanOnline = online || MobileCompanionServer.hasRecentDesktopContact"));

        String coordSrc = readMainJava("CommandCoordinator.java");
        assertTrue("CommandCoordinator.UiSink must declare onDesktopConnectionLost",
                coordSrc.contains("default void onDesktopConnectionLost(String reason) {}"));
        assertTrue("CommandCoordinator must call notifyDesktopConnectionLost when engine unreachable",
                coordSrc.contains("notifyDesktopConnectionLost(app, activeEngineHost"));
    }

    // 18. 修复 2 (S4-02)：USB/LAN/远程所有电脑引擎回复统一渲染桌面成果卡与「电脑完成」+ 待拍板对话流留轻回执
    @Test
    public void battlefield4Fix2DesktopEngineActorTagAndApprovalReceipt() throws Exception {
        // 1) USB / LAN（非加密）与远程加密直连均生成带明确桌面标识的来源标签
        String usbTag = CommandCoordinator.formatDesktopEngineActorTag("DeepSeek Harness", "自动分派", false);
        assertEquals("电脑 · DeepSeek Harness", usbTag);
        String lanTag = CommandCoordinator.formatDesktopEngineActorTag("Antigravity", "自动分派", false);
        assertEquals("电脑 · Antigravity", lanTag);
        String e2eeTag = CommandCoordinator.formatDesktopEngineActorTag("DeepSeek Harness", "自动分派", true);
        assertEquals("电脑 · DeepSeek Harness · 加密直连", e2eeTag);
        String fallbackTag = CommandCoordinator.formatDesktopEngineActorTag("", "自动分派", false);
        assertEquals("电脑 · 自动分派", fallbackTag);
        String dedupTag = CommandCoordinator.formatDesktopEngineActorTag("电脑 · DeepSeek Harness", "自动分派", false);
        assertEquals("电脑 · DeepSeek Harness", dedupTag);

        // 2) 所有通道拼上 ShellMind · 前缀后，100% 被 MainActivity 识别为桌面成果卡且右上角为「电脑完成」
        for (String tag : java.util.Arrays.asList(usbTag, lanTag, e2eeTag, fallbackTag, dedupTag)) {
            String fullSender = "ShellMind · " + tag;
            assertTrue("Must recognize desktop source: " + fullSender,
                    MainActivity.isRemoteDesktopMessageSource(fullSender));
            assertEquals("电脑完成", MainActivity.resolveResultCardMetaLabel(fullSender));
        }

        // 手机本机模型仍准确标识为「本机完成」
        assertFalse(MainActivity.isRemoteDesktopMessageSource("ShellMind · local-mock-18088"));
        assertEquals("本机完成", MainActivity.resolveResultCardMetaLabel("ShellMind · local-mock-18088"));

        // 3) 待拍板卡片提交成功后生成清爽回执并写入时间线与对话流
        ExoRemoteClient.EngineQuestion q = new ExoRemoteClient.EngineQuestion(
                "q-merge-1", "是否合并 PR #42？", "测试已全绿", "DeepSeek Harness",
                java.util.Arrays.asList("用方案 A 直接合并", "先人工复核"));
        assertEquals("已确认：用方案 A 直接合并",
                MainActivity.formatEngineApprovalReceiptNote(q, "用方案 A 直接合并"));
        assertEquals("已确认：已确认", MainActivity.formatEngineApprovalReceiptNote(q, "   "));

        String mainSrc = readMainJava("MainActivity.java");
        int approveStart = mainSrc.indexOf("private void submitEngineQuestionChoiceAsync(");
        int approveEnd = mainSrc.indexOf("static List<ExoRemoteClient.AgentHostInfo> buildDynamicHostSwitcherItems(", approveStart);
        assertTrue(approveStart > 0 && approveEnd > approveStart);
        String approveBody = mainSrc.substring(approveStart, approveEnd);
        assertTrue(approveBody.contains("formatEngineApprovalReceiptNote(q, choice)"));
        assertTrue(approveBody.contains("HarnessSessionStore.appendTimelineEvent("));
        assertTrue(approveBody.contains("addSystemNote(receiptNote)"));

        String coordSrc = readMainJava("CommandCoordinator.java");
        assertTrue(coordSrc.contains("formatDesktopEngineActorTag(ecr.hostName, targetAgentName, ecr.encrypted)"));
    }

    // 19. 修复 3 (S4-05 + 新架构宪法 1)：auto 模式（界面标“优先手机”）在有本地 Key 时优先手机；无本地 Key / 强制升维 / prefer_exo 时走电脑
    @Test
    public void battlefield4Fix3AutoRoutePrefersOnlineDesktopAndFastSkipsConfirmedOffline() throws Exception {
        // 1) auto + 配了本机 Key + 电脑在线信号活跃 -> 对齐界面“优先手机”，默认走手机本机
        assertFalse("auto mode labeled 优先手机 with local apiKey must prefer phone first",
                CommandCoordinator.shouldTryDesktopRoute(
                        false, false, true, true, "auto", false, true, true, false));

        // 2) auto + 配了本机 Key + 尚未确认离线 -> 同样优先走手机本机，不再暗中先发电脑
        assertFalse("auto mode labeled 优先手机 with unconfirmed desktop state must still prefer phone first",
                CommandCoordinator.shouldTryDesktopRoute(
                        false, false, true, true, "auto", false, true, false, false));

        // 3) auto + 配了本机 Key + 断连降级后电脑已确认离线且无新在线信号 -> 下一轮直接走本机不卡顿
        assertFalse("auto mode must skip confirmed offline desktop when local apiKey is available",
                CommandCoordinator.shouldTryDesktopRoute(
                        false, false, true, true, "auto", false, true, false, true));

        // 4) auto + 无本机 Key -> 即使此前离线仍尝试走电脑
        assertTrue("auto mode without local apiKey still attempts desktop",
                CommandCoordinator.shouldTryDesktopRoute(
                        false, false, true, true, "auto", false, false, false, true));

        // 5) local_only / 隐身 / 本轮绕过 / 开关关闭 / 无配置主机 -> 严格不走电脑
        assertFalse(CommandCoordinator.shouldTryDesktopRoute(
                false, false, true, true, "local_only", false, true, true, false));
        assertFalse(CommandCoordinator.shouldTryDesktopRoute(
                false, true, true, true, "auto", false, false, true, false));
        assertFalse(CommandCoordinator.shouldTryDesktopRoute(
                true, false, true, true, "prefer_exo", true, false, true, false));
        assertFalse(CommandCoordinator.shouldTryDesktopRoute(
                false, false, false, true, "prefer_exo", false, false, true, false));
        assertFalse(CommandCoordinator.shouldTryDesktopRoute(
                false, false, true, false, "auto", false, false, false, false));

        // 6) prefer_exo / 强制升维 -> 始终走电脑
        assertTrue(CommandCoordinator.shouldTryDesktopRoute(
                false, false, true, true, "prefer_exo", false, true, false, true));
        assertTrue(CommandCoordinator.shouldTryDesktopRoute(
                false, false, true, true, "local_only", true, true, false, true));

        // 7) 降级文案与实时清绿灯通知源码接线
        String coordSrc = readMainJava("CommandCoordinator.java");
        assertTrue(coordSrc.contains("电脑当前未连上，已自动改用手机本机模型处理。"));
        assertTrue(coordSrc.contains("shouldTryDesktopRoute("));
    }

    // 20. 修复 4 (S4-04)：MobileCompanionServer POST /mcp 兼容 mobile_bg_* 全量别名与 mobile_status
    @Test
    public void battlefield4Fix4McpSupportsMobileBgAliasesAndMobileStatus() throws Exception {
        // 1) 静态路由表全覆盖：9 个标准工具名 + 9 个 mobile_bg_* 别名 + mobile_status
        String[][] pairs = {
                {"mobile_open", "bg_open"}, {"mobile_bg_open", "bg_open"},
                {"mobile_snapshot", "bg_snapshot"}, {"mobile_bg_snapshot", "bg_snapshot"},
                {"mobile_close", "bg_close"}, {"mobile_bg_close", "bg_close"},
                {"mobile_act", "bg_act_batch"}, {"mobile_bg_act", "bg_act_batch"},
                {"mobile_scroll_collect", "bg_scroll_collect"}, {"mobile_bg_scroll_collect", "bg_scroll_collect"},
                {"mobile_search", "bg_search"}, {"mobile_bg_search", "bg_search"},
                {"mobile_recipe", "bg_recipe"}, {"mobile_bg_recipe", "bg_recipe"},
                {"mobile_handoff", "bg_handoff_human"}, {"mobile_bg_handoff", "bg_handoff_human"},
                {"mobile_catalog", "bg_catalog"}, {"mobile_bg_catalog", "bg_catalog"},
                {"mobile_status", "mobile_status"}, {"mobile_bg_status", "mobile_status"}
        };
        for (String[] p : pairs) {
            assertEquals("Alias routing mismatch for " + p[0],
                    p[1], MobileCompanionServer.mapMcpToolToMobileOp(p[0]));
        }
        assertEquals("", MobileCompanionServer.mapMcpToolToMobileOp("nonexistent_tool"));

        // 2) 真实 HTTP POST /mcp 端到端实测（mobile_status + mobile_bg_open + mobile_bg_snapshot）
        final AtomicReference<String> lastOp = new AtomicReference<>("");
        final String testToken = "mcp-audit-token-42";
        MobileCompanionServer.ConfigBridge bridge = new MobileCompanionServer.ConfigBridge() {
            @Override public String getPairCode() { return "654321"; }
            @Override public String getHubToken() { return testToken; }
            @Override public void savePairing(String hubUrl, String hubToken, String desktopName) {}
            @Override public String getDeviceId() { return "emu-5554-test"; }
            @Override public String getDeviceName() { return "Pixel_Test_Device"; }
            @Override public JSONArray getCapabilities() {
                return new JSONArray().put("virtual_display").put("mcp_streamable_http");
            }
            @Override public boolean isVirtualDisplayReady() { return true; }
            @Override public JSONObject executeMobileOp(String op, JSONObject params) {
                lastOp.set(op);
                try {
                    return new JSONObject().put("ok", true).put("op", op);
                } catch (Throwable t) {
                    return new JSONObject();
                }
            }
        };

        MobileCompanionServer server = new MobileCompanionServer(0, false, bridge);
        try {
            server.start();
            int port = server.getPort();
            assertTrue(port > 0);

            // 2a. POST /mcp tools/call mobile_status -> isError: false + 合法设备与副屏状态 JSON
            String statusBody = new JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", 101)
                    .put("method", "tools/call")
                    .put("params", new JSONObject()
                            .put("name", "mobile_status")
                            .put("arguments", new JSONObject()))
                    .toString();
            JSONObject statusResp = postMcpJson("127.0.0.1", port, testToken, statusBody);
            JSONObject statusResult = statusResp.getJSONObject("result");
            assertFalse("mobile_status must return isError=false", statusResult.getBoolean("isError"));
            String statusText = statusResult.getJSONArray("content").getJSONObject(0).getString("text");
            JSONObject statusJson = new JSONObject(statusText);
            assertTrue(statusJson.getBoolean("ok"));
            assertEquals("shellmind-mobile", statusJson.getString("service"));
            assertEquals("emu-5554-test", statusJson.getString("deviceId"));
            assertEquals("Pixel_Test_Device", statusJson.getString("deviceName"));
            assertTrue(statusJson.getBoolean("virtualDisplayReady"));
            assertTrue(statusJson.getBoolean("bgDisplayReady"));
            assertTrue(statusJson.getBoolean("paired"));

            // 2b. POST /mcp tools/call mobile_bg_open -> 无损路由至 bg_open
            String bgOpenBody = new JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", 102)
                    .put("method", "tools/call")
                    .put("params", new JSONObject()
                            .put("name", "mobile_bg_open")
                            .put("arguments", new JSONObject().put("app", "设置")))
                    .toString();
            JSONObject bgOpenResp = postMcpJson("127.0.0.1", port, testToken, bgOpenBody);
            assertFalse(bgOpenResp.getJSONObject("result").getBoolean("isError"));
            assertEquals("bg_open", lastOp.get());

            // 2c. POST /mcp tools/call mobile_bg_close -> 无损路由至 bg_close
            String bgCloseBody = new JSONObject()
                    .put("jsonrpc", "2.0")
                    .put("id", 103)
                    .put("method", "tools/call")
                    .put("params", new JSONObject()
                            .put("name", "mobile_bg_close")
                            .put("arguments", new JSONObject()))
                    .toString();
            JSONObject bgCloseResp = postMcpJson("127.0.0.1", port, testToken, bgCloseBody);
            assertFalse(bgCloseResp.getJSONObject("result").getBoolean("isError"));
            assertEquals("bg_close", lastOp.get());
        } finally {
            server.stop();
        }
    }

    private static JSONObject postMcpJson(String host, int port, String token, String body) throws Exception {
        java.net.HttpURLConnection conn = (java.net.HttpURLConnection)
                new java.net.URL("http://" + host + ":" + port + "/mcp").openConnection();
        conn.setRequestMethod("POST");
        conn.setConnectTimeout(3000);
        conn.setReadTimeout(3000);
        conn.setDoOutput(true);
        conn.setRequestProperty("Authorization", "Bearer " + token);
        conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
        byte[] payload = body.getBytes(StandardCharsets.UTF_8);
        try (OutputStream os = conn.getOutputStream()) {
            os.write(payload);
        }
        int code = conn.getResponseCode();
        assertEquals("POST /mcp HTTP status must be 200", 200, code);
        InputStream is = conn.getInputStream();
        java.io.ByteArrayOutputStream baos = new java.io.ByteArrayOutputStream();
        byte[] buf = new byte[4096];
        int n;
        while ((n = is.read(buf)) != -1) baos.write(buf, 0, n);
        conn.disconnect();
        return new JSONObject(new String(baos.toByteArray(), StandardCharsets.UTF_8));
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
