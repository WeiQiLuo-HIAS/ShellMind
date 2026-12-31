package io.github.shellmind;

import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;

import static org.junit.Assert.*;

/**
 * ShellMind v4.7.4 (versionCode 63) 后台虚拟屏按需静默自动恢复 + 语音输入全链路加固单元测试：
 * 覆盖 Codex 红队审查全部反例：
 * 1. 开机/重启无 Wi-Fi 零拨动无线调试；重复切网/同网失败去重缓存无盲目重试循环；
 * 2. 并发单飞合并（Single-flight coalescing），绝不双开/互相覆盖 adb_wifi_enabled；
 * 3. 原值守恒：用户预先开启 adb_wifi_enabled=1 时绝不擅自关闭；我们打开的 0->1 在 finally 必还原为 0；
 * 4. 手动隐身 + 自动隐私应用隐身双重门控，以及恢复中途打开隐私应用瞬间取消并还原无线调试；
 * 5. 五阶段诚实就绪：hub 存活 + displayId > 0 但首帧纯黑坚决拒绝；不可逆动作已执行绝不自动重放；
 * 6. DeepSeek 纯文本模型前台绝不误短路为 NO_LOCAL_SPEECH_HINT；拒绝 RECORD_AUDIO 仍无缝走输入法听写；
 * 7. 跨主流中文输入法安全语义匹配、无可见 IME 窗口绝不盲点旧坐标、动态轮询中途切会话/手打瞬间失效；
 * 8. 悬浮窗手打停顿超过 1.15s 绝不自动误发并完整保留草稿。
 */
public class BgDisplayOnDemandResumeAndVoiceHardeningTest {

    private static File resolveRepoRoot() {
        File[] candidates = {
                new File("."),
                new File(".."),
                new File("../..")
        };
        for (File c : candidates) {
            if (new File(c, "app/src/main/java/io/github/shellmind/SelfAdbReviver.java").isFile()) {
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

    @After
    public void tearDown() {
        UniversalVoiceEngine.cancelPendingImeVoiceTakeover("test_teardown");
    }

    // ==================== Deliverable 1: 按需静默自动恢复 + 五阶段诚实就绪 ====================

    private static final class FakeAutoResumeEnv implements SelfAdbReviver.AutoResumeEnv {
        volatile boolean hubAlive = false;
        volatile boolean keyguardLocked = false;
        volatile boolean manualStealth = false;
        volatile boolean autoStealth = false;
        volatile boolean writeSecureSettings = true;
        volatile boolean persistedKey = true;
        volatile boolean wifiConnected = true;
        volatile String networkSignature = "wifi:100|wlan0|192.168.1.25";
        volatile boolean wifiAdbEnabled = false;

        final AtomicInteger wifiAdbToggleCount = new AtomicInteger(0);
        final AtomicInteger wifiAdbEnableCount = new AtomicInteger(0);
        final AtomicInteger wifiAdbDisableCount = new AtomicInteger(0);
        final AtomicInteger reviveExecCount = new AtomicInteger(0);
        final List<Boolean> wifiAdbHistory = Collections.synchronizedList(new ArrayList<>());

        interface ReviveAction {
            SelfAdbReviver.ReviveResult run(BooleanSupplier cancelChecker);
        }

        volatile ReviveAction reviveAction = cancelChecker -> {
            if (cancelChecker.getAsBoolean()) {
                return new SelfAdbReviver.ReviveResult(false, -1, false, false, "cancelled",
                        SelfAdbReviver.ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
            }
            hubAlive = true;
            return new SelfAdbReviver.ReviveResult(true, 41234, true, true, "后台小窗已开启");
        };

        @Override public boolean isHubAlive() { return hubAlive; }
        @Override public boolean isKeyguardLocked() { return keyguardLocked; }
        @Override public boolean isManualStealthActive() { return manualStealth; }
        @Override public boolean isAutoStealthActive() { return autoStealth; }
        @Override public boolean hasWriteSecureSettings() { return writeSecureSettings; }
        @Override public boolean hasPersistedWirelessKey() { return persistedKey; }
        @Override public boolean isWifiConnected() { return wifiConnected; }
        @Override public String getNetworkSignature() { return networkSignature; }
        @Override public boolean isWifiAdbEnabled() { return wifiAdbEnabled; }

        @Override
        public boolean setWifiAdbEnabled(boolean enabled) {
            wifiAdbEnabled = enabled;
            wifiAdbToggleCount.incrementAndGet();
            if (enabled) wifiAdbEnableCount.incrementAndGet();
            else wifiAdbDisableCount.incrementAndGet();
            wifiAdbHistory.add(enabled);
            return true;
        }

        @Override public boolean enableDeveloperOptions() { return true; }

        @Override
        public SelfAdbReviver.ReviveResult performLocalAdbRevive(BooleanSupplier cancelChecker) {
            reviveExecCount.incrementAndGet();
            return reviveAction.run(cancelChecker);
        }
    }

    @Test
    public void rebootWithoutWifiNeverTogglesWirelessAdbAndBootReceiverIsPassiveOnly() throws Exception {
        SelfAdbReviver.OnDemandAutoResumeCoordinator coordinator = new SelfAdbReviver.OnDemandAutoResumeCoordinator();
        FakeAutoResumeEnv env = new FakeAutoResumeEnv();
        env.wifiConnected = false;
        env.networkSignature = "no_wifi";
        env.wifiAdbEnabled = false;

        SelfAdbReviver.ReviveResult res = coordinator.ensureHubReadyOnDemand(env, false);
        assertFalse(res.hubAlive);
        assertEquals(SelfAdbReviver.ReviveOutcomeCode.BLOCKED_NO_WIFI, res.outcomeCode);
        assertEquals("Without Wi-Fi, adb_wifi_enabled must NEVER be toggled", 0, env.wifiAdbToggleCount.get());
        assertEquals(0, env.reviveExecCount.get());
        assertFalse(env.wifiAdbEnabled);

        // 验证开机广播接收器仅被动清理缓存，绝不拨动无线调试
        String bootSrc = readRepoFile("app/src/main/java/io/github/shellmind/ScheduledTaskReceiver.java");
        assertTrue(bootSrc.contains("invalidateAutoResumeFailureCache"));
        assertFalse("ScheduledTaskReceiver must never touch adb_wifi_enabled", bootSrc.contains("adb_wifi_enabled"));
        assertFalse("ScheduledTaskReceiver must never auto-start ADB revive on boot", bootSrc.contains("autoEnsureShizukuHub"));
        assertFalse("ScheduledTaskReceiver must never call ensureHubReadyOnDemand on boot", bootSrc.contains("ensureHubReadyOnDemand"));
    }

    @Test
    public void repeatedNetworkFailuresAreCachedPerNetworkSignatureAndNeverLoop() {
        SelfAdbReviver.OnDemandAutoResumeCoordinator coordinator = new SelfAdbReviver.OnDemandAutoResumeCoordinator();
        FakeAutoResumeEnv env = new FakeAutoResumeEnv();
        env.networkSignature = "wifi:101|wlan0|192.168.10.2";
        env.reviveAction = c -> new SelfAdbReviver.ReviveResult(false, -1, false, false, "端口未发现");

        // 1. 首次在网络 A 失败 -> 打开再关闭 adb_wifi_enabled，并缓存该网络签名失败
        SelfAdbReviver.ReviveResult first = coordinator.ensureHubReadyOnDemand(env, false);
        assertFalse(first.hubAlive);
        assertEquals(1, env.reviveExecCount.get());
        assertEquals(1, env.wifiAdbEnableCount.get());
        assertEquals(1, env.wifiAdbDisableCount.get());
        assertFalse("Self-enabled adb_wifi_enabled must be restored to 0 on failure", env.wifiAdbEnabled);
        assertTrue(coordinator.hasCachedFailureForNetwork(env.networkSignature));

        // 2. 同一网络签名下多次自动请求 -> 命中缓存直接返回，0 次新拨动、0 次重试循环
        for (int i = 0; i < 4; i++) {
            SelfAdbReviver.ReviveResult cached = coordinator.ensureHubReadyOnDemand(env, false);
            assertFalse(cached.hubAlive);
            assertEquals(SelfAdbReviver.ReviveOutcomeCode.CACHED_FAILURE, cached.outcomeCode);
        }
        assertEquals(1, env.reviveExecCount.get());
        assertEquals(1, env.wifiAdbEnableCount.get());

        // 3. 真正切换到新网络签名 B -> 允许尝试一次并成功恢复
        env.networkSignature = "wifi:202|wlan0|10.0.0.15";
        env.reviveAction = c -> {
            env.hubAlive = true;
            return new SelfAdbReviver.ReviveResult(true, 45678, true, true, "后台小窗已恢复");
        };
        SelfAdbReviver.ReviveResult onNewNet = coordinator.ensureHubReadyOnDemand(env, false);
        assertTrue(onNewNet.hubAlive);
        assertEquals(SelfAdbReviver.ReviveOutcomeCode.REVIVED, onNewNet.outcomeCode);
        assertEquals(2, env.reviveExecCount.get());
        assertFalse("Self-enabled adb_wifi_enabled must be restored to 0 after success", env.wifiAdbEnabled);
        assertFalse(coordinator.hasCachedFailureForNetwork(env.networkSignature));

        // 4. 明确未配对失败 -> 即使换网也不再自动盲试，直到用户显式重试
        env.hubAlive = false;
        env.reviveAction = c -> new SelfAdbReviver.ReviveResult(
                true, 45678, false, false, "无线调试授权已失效（尚未授信），请重新用 6 位配对码配对一次。",
                SelfAdbReviver.ReviveOutcomeCode.PAIRING_REQUIRED, false, false);
        SelfAdbReviver.ReviveResult unpaired = coordinator.ensureHubReadyOnDemand(env, false);
        assertEquals(SelfAdbReviver.ReviveOutcomeCode.PAIRING_REQUIRED, unpaired.outcomeCode);
        assertEquals(3, env.reviveExecCount.get());

        env.networkSignature = "wifi:303|wlan0|172.16.0.8";
        SelfAdbReviver.ReviveResult stillBlocked = coordinator.ensureHubReadyOnDemand(env, false);
        assertEquals(SelfAdbReviver.ReviveOutcomeCode.PAIRING_REQUIRED, stillBlocked.outcomeCode);
        assertEquals("PAIRING_REQUIRED must not blindly retry even on network change", 3, env.reviveExecCount.get());

        // 用户显式点重试后可再次尝试
        env.reviveAction = c -> {
            env.hubAlive = true;
            return new SelfAdbReviver.ReviveResult(true, 45678, true, true, "配对后恢复成功");
        };
        SelfAdbReviver.ReviveResult explicit = coordinator.ensureHubReadyOnDemand(env, true);
        assertTrue(explicit.hubAlive);
        assertEquals(4, env.reviveExecCount.get());
    }

    @Test
    public void preExistingWifiAdbEnabledIsPreservedWhileSelfEnabledIsAlwaysRestored() {
        SelfAdbReviver.OnDemandAutoResumeCoordinator coordinator = new SelfAdbReviver.OnDemandAutoResumeCoordinator();
        FakeAutoResumeEnv env = new FakeAutoResumeEnv();
        env.wifiAdbEnabled = true; // 用户自己原本已经打开了无线调试

        SelfAdbReviver.ReviveResult res = coordinator.ensureHubReadyOnDemand(env, false);
        assertTrue(res.hubAlive);
        assertTrue(res.preservedPreExistingWifiAdb);
        assertFalse(res.wifiAdbRestoredToOff);
        assertTrue("User's pre-existing adb_wifi_enabled=1 must NEVER be turned off", env.wifiAdbEnabled);
        assertEquals(0, env.wifiAdbEnableCount.get());
        assertEquals(0, env.wifiAdbDisableCount.get());

        // 即使失败，也不得关掉用户原本就开启的无线调试
        env.hubAlive = false;
        env.reviveAction = c -> new SelfAdbReviver.ReviveResult(false, -1, false, false, "连接超时");
        SelfAdbReviver.ReviveResult failed = coordinator.ensureHubReadyOnDemand(env, true);
        assertFalse(failed.hubAlive);
        assertTrue(failed.preservedPreExistingWifiAdb);
        assertTrue("User's pre-existing adb_wifi_enabled=1 must stay ON even after failure", env.wifiAdbEnabled);
        assertEquals(0, env.wifiAdbDisableCount.get());

        // 相反，若原本为 0，由我们开启后在 finally 必须关回 0
        env.wifiAdbEnabled = false;
        env.reviveAction = c -> {
            env.hubAlive = true;
            return new SelfAdbReviver.ReviveResult(true, 43210, true, true, "已恢复");
        };
        SelfAdbReviver.ReviveResult restored = coordinator.ensureHubReadyOnDemand(env, true);
        assertTrue(restored.hubAlive);
        assertFalse(restored.preservedPreExistingWifiAdb);
        assertTrue(restored.wifiAdbRestoredToOff);
        assertFalse(env.wifiAdbEnabled);
        assertEquals(Arrays.asList(true, false), env.wifiAdbHistory);
    }

    @Test
    public void singleFlightCoalescesConcurrentCallersWithoutDoubleTogglingWifiAdb() throws Exception {
        SelfAdbReviver.OnDemandAutoResumeCoordinator coordinator = new SelfAdbReviver.OnDemandAutoResumeCoordinator();
        FakeAutoResumeEnv env = new FakeAutoResumeEnv();
        CountDownLatch enteredRevive = new CountDownLatch(1);
        CountDownLatch releaseRevive = new CountDownLatch(1);

        env.reviveAction = c -> {
            enteredRevive.countDown();
            try {
                releaseRevive.await(3, TimeUnit.SECONDS);
            } catch (InterruptedException ie) {
                Thread.currentThread().interrupt();
            }
            env.hubAlive = true;
            return new SelfAdbReviver.ReviveResult(true, 44123, true, true, "单飞唤醒成功");
        };

        ExecutorService pool = Executors.newFixedThreadPool(4);
        try {
            Future<SelfAdbReviver.ReviveResult> f1 = pool.submit(() -> coordinator.ensureHubReadyOnDemand(env, false));
            assertTrue(enteredRevive.await(2, TimeUnit.SECONDS));

            Future<SelfAdbReviver.ReviveResult> f2 = pool.submit(() -> coordinator.ensureHubReadyOnDemand(env, false));
            Future<SelfAdbReviver.ReviveResult> f3 = pool.submit(() -> coordinator.ensureHubReadyOnDemand(env, false));
            Future<SelfAdbReviver.ReviveResult> f4 = pool.submit(() -> coordinator.ensureHubReadyOnDemand(env, true));

            Thread.sleep(60L);
            assertEquals("Concurrent callers must coalesce into ONE revive", 1, env.reviveExecCount.get());
            assertEquals("adb_wifi_enabled must only be enabled ONCE", 1, env.wifiAdbEnableCount.get());

            releaseRevive.countDown();

            for (Future<SelfAdbReviver.ReviveResult> f : Arrays.asList(f1, f2, f3, f4)) {
                SelfAdbReviver.ReviveResult r = f.get(3, TimeUnit.SECONDS);
                assertTrue(r.hubAlive);
                assertEquals(44123, r.port);
            }
            assertEquals(1, env.reviveExecCount.get());
            assertEquals(1, env.wifiAdbEnableCount.get());
            assertEquals(1, env.wifiAdbDisableCount.get());
            assertFalse(env.wifiAdbEnabled);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    public void manualAndAutoStealthBlockReviveAndMidRevivePrivacyAppCancelsCleanly() throws Exception {
        SelfAdbReviver.OnDemandAutoResumeCoordinator coordinator = new SelfAdbReviver.OnDemandAutoResumeCoordinator();
        FakeAutoResumeEnv env = new FakeAutoResumeEnv();

        // 1. 手动隐身阻断
        env.manualStealth = true;
        SelfAdbReviver.ReviveResult manualBlocked = coordinator.ensureHubReadyOnDemand(env, false);
        assertEquals(SelfAdbReviver.ReviveOutcomeCode.BLOCKED_STEALTH, manualBlocked.outcomeCode);
        assertEquals(0, env.wifiAdbToggleCount.get());

        // 2. 自动隐私应用隐身阻断
        env.manualStealth = false;
        env.autoStealth = true;
        SelfAdbReviver.ReviveResult autoBlocked = coordinator.ensureHubReadyOnDemand(env, false);
        assertEquals(SelfAdbReviver.ReviveOutcomeCode.BLOCKED_STEALTH, autoBlocked.outcomeCode);
        assertEquals(0, env.wifiAdbToggleCount.get());

        // 3. 锁屏态阻断
        env.autoStealth = false;
        env.keyguardLocked = true;
        SelfAdbReviver.ReviveResult lockedBlocked = coordinator.ensureHubReadyOnDemand(env, false);
        assertEquals(SelfAdbReviver.ReviveOutcomeCode.BLOCKED_LOCKED, lockedBlocked.outcomeCode);
        assertEquals(0, env.wifiAdbToggleCount.get());

        // 4. 恢复中途打开隐私应用 -> 立即取消在飞任务并把我们开的 adb_wifi_enabled 还原为 0，且不污染网络失败缓存
        env.keyguardLocked = false;
        CountDownLatch inFlightStarted = new CountDownLatch(1);
        AtomicBoolean sawCancelSignal = new AtomicBoolean(false);
        env.reviveAction = cancelChecker -> {
            inFlightStarted.countDown();
            long deadline = System.currentTimeMillis() + 2000L;
            while (System.currentTimeMillis() < deadline) {
                if (cancelChecker.getAsBoolean()) {
                    sawCancelSignal.set(true);
                    return new SelfAdbReviver.ReviveResult(false, -1, false, false, "privacy cancel",
                            SelfAdbReviver.ReviveOutcomeCode.CANCELLED_BY_STEALTH, false, false);
                }
                try {
                    Thread.sleep(20L);
                } catch (InterruptedException ie) {
                    sawCancelSignal.set(true);
                    Thread.currentThread().interrupt();
                    break;
                }
            }
            return new SelfAdbReviver.ReviveResult(false, -1, false, false, "timeout");
        };

        ExecutorService pool = Executors.newSingleThreadExecutor();
        try {
            Future<SelfAdbReviver.ReviveResult> f = pool.submit(() -> coordinator.ensureHubReadyOnDemand(env, false));
            assertTrue(inFlightStarted.await(2, TimeUnit.SECONDS));
            assertTrue(env.wifiAdbEnabled);

            // 模拟银行/游戏隐私应用打开：激活自动隐身并立即触发取消
            env.autoStealth = true;
            assertTrue(coordinator.cancelActiveAttempt("auto_stealth_game"));

            SelfAdbReviver.ReviveResult cancelledRes = f.get(3, TimeUnit.SECONDS);
            assertTrue("In-flight revive must observe instant cancellation", sawCancelSignal.get());
            assertEquals(SelfAdbReviver.ReviveOutcomeCode.CANCELLED_BY_STEALTH, cancelledRes.outcomeCode);
            assertFalse(cancelledRes.hubAlive);
            assertFalse("Self-enabled adb_wifi_enabled must be restored to 0 on mid-revive stealth cancel", env.wifiAdbEnabled);
            assertFalse("Stealth cancel must NOT poison network failure cache",
                    coordinator.hasCachedFailureForNetwork(env.networkSignature));
        } finally {
            pool.shutdownNow();
        }

        // 5. 离开隐私应用后，不需换网即可正常自动恢复
        env.autoStealth = false;
        env.reviveAction = c -> {
            env.hubAlive = true;
            return new SelfAdbReviver.ReviveResult(true, 46789, true, true, "离开隐私应用后恢复成功");
        };
        SelfAdbReviver.ReviveResult afterLeave = coordinator.ensureHubReadyOnDemand(env, false);
        assertTrue(afterLeave.hubAlive);
        assertEquals(SelfAdbReviver.ReviveOutcomeCode.REVIVED, afterLeave.outcomeCode);
        assertFalse(env.wifiAdbEnabled);
    }

    @Test
    public void fiveStageReadinessRejectsBlackFrameEvenWhenHubAliveAndDisplayIdPositive() throws Exception {
        BgDisplayRecoveryEngine.ProbeAdapter blackFrameAdapter = new BgDisplayRecoveryEngine.ProbeAdapter() {
            @Override public boolean isDaemonServiceAlive() { return true; }
            @Override public boolean isPermissionGranted() { return true; }
            @Override public int getAllocatedVirtualDisplayId() { return 9; }
            @Override public boolean isTargetAppForegroundOnDisplay(int displayId, String targetPackage) { return displayId == 9; }
            @Override public boolean isFirstFrameValid(int displayId) { return false; }
            @Override public void pauseBeforeRecheck(long millis) {}
        };

        BgVirtualDisplayManager.FiveStageEnsureOutcome blackRes =
                BgVirtualDisplayManager.verifyFiveStageReadiness(blackFrameAdapter, "com.example.shop", null);
        assertFalse("Hub alive + displayId > 0 with black first frame must NEVER report ready", blackRes.ready);
        assertEquals(-1, blackRes.displayId);
        assertNotNull(blackRes.recoveryOutcome);
        assertEquals(BgDisplayRecoveryEngine.Stage.FIRST_FRAME_VALID, blackRes.recoveryOutcome.failedStage);
        assertFalse(blackRes.recoveryOutcome.mainDisplayTouched);

        // 5 阶段全部真实通过才判就绪
        BgDisplayRecoveryEngine.ProbeAdapter validAdapter = new BgDisplayRecoveryEngine.ProbeAdapter() {
            @Override public boolean isDaemonServiceAlive() { return true; }
            @Override public boolean isPermissionGranted() { return true; }
            @Override public int getAllocatedVirtualDisplayId() { return 9; }
            @Override public boolean isTargetAppForegroundOnDisplay(int displayId, String targetPackage) { return displayId == 9; }
            @Override public boolean isFirstFrameValid(int displayId) { return displayId == 9; }
            @Override public void pauseBeforeRecheck(long millis) {}
        };
        BgVirtualDisplayManager.FiveStageEnsureOutcome readyRes =
                BgVirtualDisplayManager.verifyFiveStageReadiness(validAdapter, "com.example.shop", null);
        assertTrue(readyRes.ready);
        assertEquals(9, readyRes.displayId);

        // 单次安全恢复重放规则：未执行不可逆动作允许重放一次；已执行不可逆动作绝不重放
        AtomicInteger safeRuns = new AtomicInteger(0);
        AtomicInteger safeResumes = new AtomicInteger(0);
        BgVirtualDisplayManager.ResumableOpOutcome<String> safeRes = BgVirtualDisplayManager.executeWithSingleAutoResume(
                () -> {
                    int n = safeRuns.incrementAndGet();
                    return n == 1
                            ? new BgVirtualDisplayManager.ResumableOpOutcome<>(false, true, false, "offline")
                            : new BgVirtualDisplayManager.ResumableOpOutcome<>(true, false, false, "ok_after_resume");
                },
                () -> {
                    safeResumes.incrementAndGet();
                    return true;
                });
        assertTrue(safeRes.ok);
        assertEquals("ok_after_resume", safeRes.payload);
        assertEquals(2, safeRuns.get());
        assertEquals(1, safeResumes.get());

        AtomicInteger irrevRuns = new AtomicInteger(0);
        AtomicInteger irrevResumes = new AtomicInteger(0);
        BgVirtualDisplayManager.ResumableOpOutcome<String> irrevRes = BgVirtualDisplayManager.executeWithSingleAutoResume(
                () -> {
                    irrevRuns.incrementAndGet();
                    return new BgVirtualDisplayManager.ResumableOpOutcome<>(false, true, true, "partial_click_ran");
                },
                () -> {
                    irrevResumes.incrementAndGet();
                    return true;
                });
        assertFalse(irrevRes.ok);
        assertEquals("Irreversible action must NEVER be replayed automatically", 1, irrevRuns.get());
        assertEquals(0, irrevResumes.get());

        // 源码防回归：消灭盲目 350ms/300ms 固定睡眠
        String vdmSrc = readRepoFile("app/src/main/java/io/github/shellmind/BgVirtualDisplayManager.java");
        String ccSrc = readRepoFile("app/src/main/java/io/github/shellmind/CommandCoordinator.java");
        assertFalse("BgVirtualDisplayManager must remove blind Thread.sleep(350) in revive path",
                vdmSrc.contains("PrivilegeExecutor.ensureUserServiceAsync();\n                try { Thread.sleep(350); }"));
        assertFalse("CommandCoordinator must remove blind Thread.sleep(300L) in revive_bg_display",
                ccSrc.contains("Thread.sleep(300L)"));
        assertTrue("CommandCoordinator revive_bg_display must use five-stage honest readiness",
                ccSrc.contains("ensureBgDisplayReadyFiveStages"));
    }

    // ==================== Deliverable 2: 语音路由、跨输入法安全检测、悬浮窗草稿防误发 ====================

    @Test
    public void deepSeekTextOnlyModelFallsThroughToImeTakeoverAndDeniedMicStillAllowsImeDictation() {
        // 反例 1：无外部 RecognitionService + 无讯飞 AIDL + DeepSeek 纯文本模型 + 前台聊天框 -> 必须走 IME_VOICE_PANEL，绝不抛 NO_LOCAL_SPEECH_HINT
        UniversalVoiceEngine.VoiceRouteInput deepSeekFg = new UniversalVoiceEngine.VoiceRouteInput(
                UniversalVoiceEngine.MODE_AUTO,
                true,  // hasRecordAudioPermission
                false, // hasIflytekSpeechService
                false, // hasExternalRecognitionService
                true,  // hasApiKey (DeepSeek)
                "unsupported", // text-only model
                false, // exoReady
                false, // keyguardLocked
                false, // screenOff
                false, // headsetEyesFree
                true,  // supportsImeDictation (foreground EditText)
                false
        );
        UniversalVoiceEngine.VoiceRoutePlan deepSeekPlan = UniversalVoiceEngine.planVoiceRoute(deepSeekFg);
        assertEquals(UniversalVoiceEngine.VoiceRouteAction.IME_VOICE_PANEL, deepSeekPlan.primary);
        assertFalse(deepSeekPlan.requiresShellMindRecordAudio);

        // 反例 2：即使有讯飞 AIDL 但运行失败降级，DeepSeek 前台仍应降级至 IME_VOICE_PANEL 而非 NO_LOCAL_SPEECH_HINT
        UniversalVoiceEngine.VoiceRouteInput deepSeekWithIfly = new UniversalVoiceEngine.VoiceRouteInput(
                UniversalVoiceEngine.MODE_AUTO,
                true, true, false, true, "unsupported", false,
                false, false, false, true, false);
        UniversalVoiceEngine.VoiceRoutePlan iflyFallbackPlan = UniversalVoiceEngine.planVoiceRoute(deepSeekWithIfly);
        assertEquals(UniversalVoiceEngine.VoiceRouteAction.IFLYTEK_BINDER, iflyFallbackPlan.primary);
        assertEquals(UniversalVoiceEngine.VoiceRouteAction.IME_VOICE_PANEL, iflyFallbackPlan.secondary);

        // 反例 3：拒绝 RECORD_AUDIO 权限，前台带 EditText 时无需 ShellMind 自己的麦克风权限即可走输入法键盘听写
        for (String mode : new String[]{
                UniversalVoiceEngine.MODE_AUTO,
                UniversalVoiceEngine.MODE_IME_PANEL,
                UniversalVoiceEngine.MODE_IFLYTEK,
                UniversalVoiceEngine.MODE_SYSTEM
        }) {
            UniversalVoiceEngine.VoiceRouteInput deniedMicFg = new UniversalVoiceEngine.VoiceRouteInput(
                    mode,
                    false, // RECORD_AUDIO denied
                    true,
                    true,
                    true,
                    "unsupported",
                    false,
                    false,
                    false,
                    false,
                    true, // foreground EditText
                    false
            );
            UniversalVoiceEngine.VoiceRoutePlan plan = UniversalVoiceEngine.planVoiceRoute(deniedMicFg);
            assertEquals("Mode " + mode + " with denied RECORD_AUDIO on foreground EditText must delegate to IME",
                    UniversalVoiceEngine.VoiceRouteAction.IME_VOICE_PANEL, plan.primary);
            assertFalse(plan.requiresShellMindRecordAudio);
        }

        // 反例 4：ShellMindRecognitionService（无 EditText, supportsImeDictation=false）+ DeepSeek 纯文本 -> 正确报错 NO_LOCAL_SPEECH
        UniversalVoiceEngine.VoiceRouteInput recSvcTextOnly = new UniversalVoiceEngine.VoiceRouteInput(
                UniversalVoiceEngine.MODE_AUTO,
                true, false, false, true, "unsupported", false,
                false, false, false, false, false);
        assertEquals(UniversalVoiceEngine.VoiceRouteAction.ERROR_NO_LOCAL_SPEECH,
                UniversalVoiceEngine.planVoiceRoute(recSvcTextOnly).primary);

        // 反例 5：无 EditText 且拒绝 RECORD_AUDIO -> 要求麦克风权限
        UniversalVoiceEngine.VoiceRouteInput recSvcNoMic = new UniversalVoiceEngine.VoiceRouteInput(
                UniversalVoiceEngine.MODE_AUTO,
                false, false, false, true, "native_inline", false,
                false, false, false, false, false);
        assertEquals(UniversalVoiceEngine.VoiceRouteAction.NEED_RECORD_AUDIO_PERMISSION,
                UniversalVoiceEngine.planVoiceRoute(recSvcNoMic).primary);
    }

    @Test
    public void imeVoiceNodeMatcherCoversMajorChineseImesExcludesSettingsAndRejectsInvisibleImeWindow() throws Exception {
        ShellMindAccessibilityService.ImeBounds imeWindow = new ShellMindAccessibilityService.ImeBounds(0, 1400, 1080, 2340);

        // 1. 排除干扰按钮（设置、表情、清除、语音设置、窗口外假按钮），精准命中讯飞「语音输入」键
        List<ShellMindAccessibilityService.ImeNodeCandidate> iflyNodes = Arrays.asList(
                new ShellMindAccessibilityService.ImeNodeCandidate("设置", "语音设置", "", "com.iflytek:id/voice_setting", true, true, true, 40, 1420, 140, 1520),
                new ShellMindAccessibilityService.ImeNodeCandidate("表情", "表情", "", "com.iflytek:id/emoji_btn", true, true, true, 160, 1420, 260, 1520),
                new ShellMindAccessibilityService.ImeNodeCandidate("清除", "清除", "", "com.iflytek:id/clear_btn", true, true, true, 280, 1420, 380, 1520),
                new ShellMindAccessibilityService.ImeNodeCandidate("语音", "语音输入", "", "com.iflytek:id/toolbar_voice", true, true, true, 420, 1420, 520, 1520),
                new ShellMindAccessibilityService.ImeNodeCandidate("语音输入", "语音输入", "", "com.other:id/outside_voice", true, true, true, 420, 200, 520, 300)
        );
        assertEquals(3, ShellMindAccessibilityService.ImeVoiceNodeMatcher.selectBestIndex(iflyNodes, imeWindow));

        // 2. 微信输入法 tooltipText="语音转文字"、搜狗 "长按说话"、百度 "麦克风"、Gboard "Voice typing" 全部准确命中
        assertEquals(0, ShellMindAccessibilityService.ImeVoiceNodeMatcher.selectBestIndex(
                Collections.singletonList(new ShellMindAccessibilityService.ImeNodeCandidate(
                        "", "", "语音转文字", "com.tencent.wetype:id/bar_item", true, true, true, 700, 1430, 820, 1510)),
                imeWindow));
        assertEquals(0, ShellMindAccessibilityService.ImeVoiceNodeMatcher.selectBestIndex(
                Collections.singletonList(new ShellMindAccessibilityService.ImeNodeCandidate(
                        "长按说话", "", "", "com.sohu:id/btn_talk", true, true, true, 300, 1900, 780, 2100)),
                imeWindow));
        assertEquals(0, ShellMindAccessibilityService.ImeVoiceNodeMatcher.selectBestIndex(
                Collections.singletonList(new ShellMindAccessibilityService.ImeNodeCandidate(
                        "", "麦克风", "", "com.baidu:id/mic_key", true, true, true, 860, 1430, 960, 1510)),
                imeWindow));
        assertEquals(0, ShellMindAccessibilityService.ImeVoiceNodeMatcher.selectBestIndex(
                Collections.singletonList(new ShellMindAccessibilityService.ImeNodeCandidate(
                        "", "Voice typing", "", "com.google:id/key_pos_voice", true, true, true, 940, 1430, 1040, 1510)),
                imeWindow));

        // 3. 无可见 TYPE_INPUT_METHOD 窗口（bounds null 或 0 尺寸）绝不命中任何节点
        assertEquals(-1, ShellMindAccessibilityService.ImeVoiceNodeMatcher.selectBestIndex(iflyNodes, null));
        assertEquals(-1, ShellMindAccessibilityService.ImeVoiceNodeMatcher.selectBestIndex(
                iflyNodes, new ShellMindAccessibilityService.ImeBounds(0, 0, 0, 0)));

        // 4. 源码防回归：ShellMindAccessibilityService 彻底禁止盲点 learned_ime_mic_x / learned_ime_mic_y；
        //    MainActivity 彻底移除未点击先弹出的假成功 Toast
        String a11ySrc = readRepoFile("app/src/main/java/io/github/shellmind/ShellMindAccessibilityService.java");
        assertFalse("Must NEVER blindly tap learned_ime_mic_x without verified visible IME window",
                a11ySrc.contains("learned_ime_mic_x"));
        assertFalse("Must NEVER blindly tap learned_ime_mic_y without verified visible IME window",
                a11ySrc.contains("learned_ime_mic_y"));

        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        assertFalse("Must remove premature fake success toast before IME button click succeeds",
                mainSrc.contains("已呼出输入法语音面板，说完直接发送即可"));
    }

    @Test
    public void dynamicImePollingWaitsForWindowAndCancelsImmediatelyOnChatSwitchOrTyping() {
        // 1. 前 3 轮 IME 窗口未出现，第 4 轮弹出并成功点中 -> CLICKED
        AtomicInteger attempts = new AtomicInteger(0);
        List<Long> sleeps = new ArrayList<>();
        UniversalVoiceEngine.ImeVoiceOutcome ok = UniversalVoiceEngine.runImeAutoVoicePollingLoop(
                () -> true,
                () -> attempts.incrementAndGet() < 4
                        ? ShellMindAccessibilityService.ImeClickResult.NO_IME_WINDOW
                        : ShellMindAccessibilityService.ImeClickResult.CLICKED,
                80L,
                900L,
                sleeps::add
        );
        assertEquals(UniversalVoiceEngine.ImeVoiceOutcome.CLICKED, ok);
        assertEquals(4, attempts.get());
        assertEquals(Arrays.asList(80L, 80L, 80L), sleeps);

        // 2. 等待中途用户切换会话/手打使请求令牌失效 -> 立即返回 CANCELLED，不再点按
        long token = UniversalVoiceEngine.beginImeVoiceTakeoverToken();
        AtomicInteger cancelAttempts = new AtomicInteger(0);
        UniversalVoiceEngine.ImeVoiceOutcome cancelled = UniversalVoiceEngine.runImeAutoVoicePollingLoop(
                () -> UniversalVoiceEngine.isImeVoiceTakeoverTokenActive(token),
                () -> {
                    int n = cancelAttempts.incrementAndGet();
                    if (n == 2) {
                        UniversalVoiceEngine.cancelPendingImeVoiceTakeover("switch_chat");
                    }
                    return ShellMindAccessibilityService.ImeClickResult.NO_IME_WINDOW;
                },
                80L,
                900L,
                ms -> {}
        );
        assertEquals(UniversalVoiceEngine.ImeVoiceOutcome.CANCELLED, cancelled);
        assertEquals(2, cancelAttempts.get());

        // 3. 始终无可见 IME 窗口 -> 超时诚实返回 IME_WINDOW_NOT_VISIBLE（绝不盲点）
        UniversalVoiceEngine.ImeVoiceOutcome noWindow = UniversalVoiceEngine.runImeAutoVoicePollingLoop(
                () -> true,
                () -> ShellMindAccessibilityService.ImeClickResult.NO_IME_WINDOW,
                80L,
                320L,
                ms -> {}
        );
        assertEquals(UniversalVoiceEngine.ImeVoiceOutcome.IME_WINDOW_NOT_VISIBLE, noWindow);

        // 4. IME 窗口可见但无已验证语音按钮 -> 诚实返回 KEYBOARD_OPEN_MANUAL_VOICE（保持键盘打开）
        UniversalVoiceEngine.ImeVoiceOutcome noBtn = UniversalVoiceEngine.runImeAutoVoicePollingLoop(
                () -> true,
                () -> ShellMindAccessibilityService.ImeClickResult.NO_VOICE_BUTTON,
                80L,
                900L,
                ms -> {}
        );
        assertEquals(UniversalVoiceEngine.ImeVoiceOutcome.KEYBOARD_OPEN_MANUAL_VOICE, noBtn);
    }

    @Test
    public void overlayHandTypingPauseOver1150msNeverAutoSendsAndPreservesDraft() throws Exception {
        OverlayHudManager.OverlayDraftController draftCtrl = new OverlayHudManager.OverlayDraftController();
        draftCtrl.onDraftTextChanged("明天下午帮我查一下");

        // 无论停顿 1.15s、3s 还是 30s，都绝不自动提交，草稿完好留存
        assertFalse(draftCtrl.shouldAutoSubmitOnTextPause(1150L, true));
        assertFalse(draftCtrl.shouldAutoSubmitOnTextPause(3000L, true));
        assertFalse(draftCtrl.shouldAutoSubmitOnTextPause(30_000L, false));
        assertEquals("明天下午帮我查一下", draftCtrl.getDraft());

        // 用户继续补全文字后停顿仍不误发
        draftCtrl.onDraftTextChanged("明天下午帮我查一下组会PPT进度");
        assertFalse(draftCtrl.shouldAutoSubmitOnTextPause(2500L, true));
        assertEquals("明天下午帮我查一下组会PPT进度", draftCtrl.getDraft());

        // 只有用户显式点击发送才消费并清空草稿
        assertEquals("明天下午帮我查一下组会PPT进度", draftCtrl.consumeExplicitSend());
        assertEquals("", draftCtrl.getDraft());

        // 直连识别器最终句回调保持可用
        assertEquals("帮我定明天八点闹钟",
                draftCtrl.evaluateDirectRecognizerFinalTranscript("  帮我定明天八点闹钟  "));

        // 源码防回归：OverlayHudManager 彻底移除 1150ms 停顿自动发送定时器与 imeAutoVoiceArmed
        String hudSrc = readRepoFile("app/src/main/java/io/github/shellmind/OverlayHudManager.java");
        assertFalse("OverlayHudManager must remove imeSilenceSubmitRunnable",
                hudSrc.contains("imeSilenceSubmitRunnable"));
        assertFalse("OverlayHudManager must remove 1150ms auto-submit timer",
                hudSrc.contains("1150"));
        assertFalse("OverlayHudManager must remove imeAutoVoiceArmed",
                hudSrc.contains("imeAutoVoiceArmed"));
        assertFalse("OverlayHudManager must not claim 1-second silence auto-submit",
                hudSrc.contains("说完停顿 1 秒自动执行"));
    }

    @Test
    public void remoteConversationFailedBubbleSupportsDeleteAndAutoPrunesStaleOrExpiredAttachmentTurns() throws Exception {
        final java.util.Map<String, String> diskStore = new java.util.HashMap<>();
        RemoteConversationState.PersistenceStore store = new RemoteConversationState.PersistenceStore() {
            @Override public String get(String key) { return diskStore.getOrDefault(key, ""); }
            @Override public void put(String key, String value) { diskStore.put(key, value); }
        };

        RemoteCodexChat.Target t = new RemoteCodexChat.Target("antigravity", "sess-ag-1", "C:/work/proj", "反重力");
        RemoteConversationState state = new RemoteConversationState(store);
        state.switchHost("antigravity");
        state.choose(t);

        RemoteCodexChat.Message oldMsg = new RemoteCodexChat.Message("m-1", "user", "user", "最早的问题", "反重力");
        RemoteCodexChat.Message oldReply = new RemoteCodexChat.Message("m-2", "assistant", "final_answer", "最早的回复", "反重力");
        List<RemoteCodexChat.Message> baseServer = Arrays.asList(oldMsg, oldReply);

        long t0 = 1_700_000_000_000L;

        // 1. 点击「删除」失败气泡：立即从内存队列与磁盘持久化移除，重启重建 State 后也彻底消失
        RemoteConversationState.OptimisticTurn manualDeleteTurn = state.beginOptimisticAt(
                t, "req-del-1", "要手动删掉的失败消息", Collections.emptyList(),
                baseServer.size(), oldReply.id, false, t0);
        state.markOptimisticFailed(t, manualDeleteTurn.localId, "发送超时");
        assertEquals(1, state.optimisticTurns(t).size());
        assertTrue(state.dismissFailedOptimistic(t, manualDeleteTurn.localId));
        assertTrue(state.optimisticTurns(t).isEmpty());

        RemoteConversationState reloadedAfterDelete = new RemoteConversationState(store);
        assertTrue("Deleted failed bubble must stay gone after reload from disk",
                reloadedAfterDelete.optimisticTurns(t).isEmpty());

        // 2. 陈旧（>= 30 分钟）的失败气泡在后续有新服务端成功消息时自动从内存与磁盘清理
        RemoteConversationState.OptimisticTurn staleTextTurn = state.beginOptimisticAt(
                t, "req-stale-1", "4小时前失败的文字消息", Collections.emptyList(),
                baseServer.size(), oldReply.id, false, t0);
        state.markOptimisticFailed(t, staleTextTurn.localId, "断网失败");

        // 3. 本地附件已失效且无法重试的失败气泡（即使不到 30 分钟）自动清理
        File missingImg = new File(System.getProperty("java.io.tmpdir"), "sm_missing_screenshot_" + System.nanoTime() + ".png");
        assertFalse(missingImg.exists());
        RemoteCodexChat.Attachment expiredAtt = new RemoteCodexChat.Attachment(
                "att-expired", "expired.png", "image", "image/png", 12345L, "", "", missingImg.getAbsolutePath(), "");
        RemoteConversationState.OptimisticTurn expiredAttTurn = state.beginOptimisticAt(
                t, "req-exp-att", "带过期截图的失败消息", Collections.singletonList(expiredAtt),
                baseServer.size(), oldReply.id, true, t0 + 4L * 3600_000L - 60_000L);
        state.markOptimisticFailed(t, expiredAttTurn.localId, "上传失败");

        // 4. 刚刚失败（< 30 分钟）且附件文件完好的新失败气泡必须保留供用户点重试或手动删除
        File aliveImg = File.createTempFile("sm_alive_att_", ".png");
        try {
            Files.write(aliveImg.toPath(), new byte[]{1, 2, 3, 4});
            RemoteCodexChat.Attachment validAtt = new RemoteCodexChat.Attachment(
                    "att-alive", "alive.png", "image", "image/png", 4L, "", "", aliveImg.getAbsolutePath(), "");
            long fourHoursLater = t0 + 4L * 3600_000L;
            RemoteConversationState.OptimisticTurn freshValidTurn = state.beginOptimisticAt(
                    t, "req-fresh-ok", "刚刚失败且图片完好", Collections.singletonList(validAtt),
                    baseServer.size(), oldReply.id, true, fourHoursLater - 5L * 60_000L);
            state.markOptimisticFailed(t, freshValidTurn.localId, "临时波动");

            List<RemoteCodexChat.Message> newerServer = Arrays.asList(
                    oldMsg,
                    oldReply,
                    new RemoteCodexChat.Message("m-3", "user", "user", "后面的新提问", "反重力"),
                    new RemoteCodexChat.Message("m-4", "assistant", "final_answer", "后面的新回复", "反重力")
            );

            RemoteConversationState.MergedTimeline merged = state.mergeTimelineAt(t, newerServer, null, fourHoursLater);
            // 预期：4 条服务端消息 + 仅剩 1 条新鲜完好的失败气泡（staleTextTurn 与 expiredAttTurn 均已被自动清理）
            assertEquals(5, merged.items.size());
            assertEquals(1, state.optimisticTurns(t).size());
            assertEquals(freshValidTurn.localId, state.optimisticTurns(t).get(0).localId);

            // 磁盘持久化也同步清掉了那两条陈旧/失效气泡
            RemoteConversationState reloadedAfterPrune = new RemoteConversationState(store);
            assertEquals(1, reloadedAfterPrune.optimisticTurns(t).size());
            assertEquals(freshValidTurn.localId, reloadedAfterPrune.optimisticTurns(t).get(0).localId);
        } finally {
            aliveImg.delete();
        }

        // 源码验证：RemoteConversationPane 给 FAILED 气泡提供了「删除」按钮并接到 dismissFailedOptimistic
        String paneSrc = readRepoFile("app/src/main/java/io/github/shellmind/RemoteConversationPane.java");
        assertTrue("RemoteConversationPane must render a Delete button for failed bubbles",
                paneSrc.contains("text(\"删除\", 11f, false)") && paneSrc.contains("deleteFailedOptimistic(t, opt)"));
        assertTrue("RemoteConversationPane delete action must dismiss from memory + persistence",
                paneSrc.contains("state.dismissFailedOptimistic(t, opt.localId)"));
    }

    @Test
    public void versionIsBumpedTo475AndVersionCode64() {
        assertEquals(67, BuildConfig.VERSION_CODE);
        assertEquals("4.7.8", BuildConfig.VERSION_NAME);
    }
}
