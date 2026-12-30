package io.github.shellmind;

import android.content.SharedPreferences;

import org.junit.Test;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * 包 M4（MainActivity 主壳减负、导航焦点统一、路由文案对齐与配对/副屏向导止血）纯 JVM 专项单测。
 */
public class M4MainShellAndDialogsAuditFixTest {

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

    private static String readMainJava(String fileName) throws Exception {
        File f = new File(resolveRepoRoot(), "app/src/main/java/io/github/shellmind/" + fileName);
        assertTrue("Expected file to exist: " + f.getAbsolutePath(), f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    private static SharedPreferences createCountingPrefs(
            Map<String, Object> backing,
            AtomicInteger applyCalls
    ) {
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("putString".equals(name) && args != null && args.length == 2) {
                        backing.put(String.valueOf(args[0]), args[1]);
                        return proxy;
                    }
                    if ("remove".equals(name) && args != null && args.length == 1) {
                        backing.remove(String.valueOf(args[0]));
                        return proxy;
                    }
                    if ("clear".equals(name)) {
                        backing.clear();
                        return proxy;
                    }
                    if ("apply".equals(name)) {
                        applyCalls.incrementAndGet();
                        return null;
                    }
                    if ("commit".equals(name)) {
                        applyCalls.incrementAndGet();
                        return true;
                    }
                    return proxy;
                });

        return (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String name = method.getName();
                    if ("edit".equals(name)) return editor;
                    if ("getString".equals(name)) {
                        Object v = backing.get(args[0]);
                        return v instanceof String ? v : args[1];
                    }
                    if ("contains".equals(name)) return backing.containsKey(args[0]);
                    if ("getAll".equals(name)) return backing;
                    return null;
                });
    }

    @Test
    public void routeThreeStatesAreStrictlyOneToOneAndSavingLocalKeyNeverLocksLocalOnly() {
        assertEquals(3, MobileRedesignViews.ROUTE_MODE_OPTIONS.length);
        assertEquals("local_only", MobileRedesignViews.ROUTE_MODE_OPTIONS[0][0]);
        assertEquals("仅用手机", MobileRedesignViews.ROUTE_MODE_OPTIONS[0][1]);
        assertEquals("auto", MobileRedesignViews.ROUTE_MODE_OPTIONS[1][0]);
        assertEquals("智能协同（优先手机）", MobileRedesignViews.ROUTE_MODE_OPTIONS[1][1]);
        assertEquals("prefer_exo", MobileRedesignViews.ROUTE_MODE_OPTIONS[2][0]);
        assertEquals("优先电脑", MobileRedesignViews.ROUTE_MODE_OPTIONS[2][1]);

        assertEquals("local_only", MobileRedesignViews.normalizeRouteModeKey("local_only"));
        assertEquals("auto", MobileRedesignViews.normalizeRouteModeKey("auto"));
        assertEquals("auto", MobileRedesignViews.normalizeRouteModeKey(null));
        assertEquals("auto", MobileRedesignViews.normalizeRouteModeKey("unknown"));
        assertEquals("prefer_exo", MobileRedesignViews.normalizeRouteModeKey("prefer_exo"));
        assertEquals("prefer_exo", MobileRedesignViews.normalizeRouteModeKey("desktop_first"));

        assertEquals("仅用手机", MobileRedesignViews.formatRouteModeLabel("local_only"));
        assertEquals("智能协同（优先手机）", MobileRedesignViews.formatRouteModeLabel("auto"));
        assertEquals("优先电脑", MobileRedesignViews.formatRouteModeLabel("prefer_exo"));
        for (String[] opt : MobileRedesignViews.ROUTE_MODE_OPTIONS) {
            assertFalse("User-facing route label must not expose internal enum: " + opt[1],
                    opt[1].contains("local_only") || opt[1].contains("prefer_exo") || opt[1].contains("auto"));
        }

        // 填写本地模型密钥后不再强行锁死 local_only
        assertEquals("auto", MainActivity.resolveRouteModeAfterSavingLocalKey("auto", true));
        assertEquals("auto", MainActivity.resolveRouteModeAfterSavingLocalKey("auto", false));
        assertEquals("prefer_exo", MainActivity.resolveRouteModeAfterSavingLocalKey("prefer_exo", true));
        assertEquals("prefer_exo", MainActivity.resolveRouteModeAfterSavingLocalKey("desktop_first", false));
        assertEquals("local_only", MainActivity.resolveRouteModeAfterSavingLocalKey("local_only", true));

        // TTS 文案与开关判定
        assertEquals("关闭", MobileRedesignViews.formatTtsModeLabel(ConfigManager.TTS_OFF));
        assertFalse(MobileRedesignViews.isTtsEnabledMode(ConfigManager.TTS_OFF));
        assertEquals("仅耳机播报", MobileRedesignViews.formatTtsModeLabel(ConfigManager.TTS_HEADSET_ONLY));
        assertTrue(MobileRedesignViews.isTtsEnabledMode(ConfigManager.TTS_HEADSET_ONLY));
        assertEquals("语音唤醒时", MobileRedesignViews.formatTtsModeLabel(ConfigManager.TTS_VOICE_WAKE_ONLY));
        assertEquals("始终播报", MobileRedesignViews.formatTtsModeLabel(ConfigManager.TTS_ALWAYS));
    }

    @Test
    public void localViewStateStoreDebouncesHighFreqWritesAndFlushesFinalValueWithoutLoss() {
        Map<String, Object> backing = new ConcurrentHashMap<>();
        AtomicInteger applyCalls = new AtomicInteger(0);
        AtomicReference<Runnable> scheduledTask = new AtomicReference<>(null);
        AtomicInteger scheduleCount = new AtomicInteger(0);

        UnifiedHarnessShellController.LocalViewStateStore.DebounceScheduler manualScheduler =
                new UnifiedHarnessShellController.LocalViewStateStore.DebounceScheduler() {
                    @Override
                    public void schedule(long delayMs, Runnable task) {
                        assertEquals(380L, delayMs);
                        scheduleCount.incrementAndGet();
                        scheduledTask.set(task);
                    }

                    @Override
                    public void cancel(Runnable task) {
                        scheduledTask.compareAndSet(task, null);
                    }
                };

        UnifiedHarnessShellController.LocalViewStateStore store =
                new UnifiedHarnessShellController.LocalViewStateStore(
                        createCountingPrefs(backing, applyCalls), 380L, manualScheduler);

        // 模拟连续 50 次敲字与逐像素滚动：内存中立即可见，但磁盘 apply 次数仍为 0
        for (int i = 1; i <= 50; i++) {
            store.saveViewState(new HarnessV2Contracts.LocalViewState(
                    "local-1", i * 12, "草稿-" + i, "m1", "v1", Collections.singletonList("th-a")));
        }
        assertEquals("Debounced writes must NOT trigger immediate disk apply during typing/scrolling",
                0, applyCalls.get());
        assertTrue("Debounced flush must have been scheduled", scheduleCount.get() >= 1);
        assertEquals("Pending write queue should coalesce same key to 1 entry", 1, store.getPendingWriteCountForTest());

        HarnessV2Contracts.LocalViewState inMem = store.loadViewState("local-1");
        assertEquals(600, inMem.scrollOffsetPx);
        assertEquals("草稿-50", inMem.draftText);

        // 防抖到期触发一次批量落盘
        Runnable task = scheduledTask.get();
        assertNotNull(task);
        task.run();
        assertEquals("Coalesced debounce flush must execute exactly 1 SharedPreferences.apply()",
                1, applyCalls.get());
        assertEquals(0, store.getPendingWriteCountForTest());

        // 模拟重启新建 store 从磁盘 prefs 重新读取：必须完整还原第 50 次最终值
        UnifiedHarnessShellController.LocalViewStateStore reloadedStore =
                new UnifiedHarnessShellController.LocalViewStateStore(
                        createCountingPrefs(backing, new AtomicInteger(0)), 380L, manualScheduler);
        HarnessV2Contracts.LocalViewState fromDisk = reloadedStore.loadViewState("local-1");
        assertEquals(600, fromDisk.scrollOffsetPx);
        assertEquals("草稿-50", fromDisk.draftText);
        assertEquals("m1", fromDisk.replyRefMessageId);
        assertEquals("v1", fromDisk.replyRefVersionId);

        // 切空间/退后台时自动 flushPendingWritesNow() 立刻落盘不丢最后草稿
        UnifiedHarnessShellController shell = new UnifiedHarnessShellController(store, null);
        HarnessV2Contracts.UnifiedSessionItem s1 = new HarnessV2Contracts.UnifiedSessionItem(
                "local-1", HarnessV2Contracts.SpaceKind.DIRECT_LOCAL, "", "本地1", "", "",
                HarnessV2Contracts.LiveState.REPLIED, false, 0, 1000L);
        HarnessV2Contracts.UnifiedSessionItem s2 = new HarnessV2Contracts.UnifiedSessionItem(
                "local-2", HarnessV2Contracts.SpaceKind.DIRECT_LOCAL, "", "本地2", "", "",
                HarnessV2Contracts.LiveState.REPLIED, false, 0, 2000L);
        shell.selectSpace(s1);
        int appliesBeforeDraft = applyCalls.get();
        shell.updateCurrentLocalDraftAndScroll(999, "切空间前最后一字", "", "");
        assertEquals("Typing before switching space stays buffered", appliesBeforeDraft, applyCalls.get());
        shell.selectSpace(s2);
        assertTrue("Switching space must flush buffered draft immediately", applyCalls.get() > appliesBeforeDraft);

        UnifiedHarnessShellController.LocalViewStateStore reloaded2 =
                new UnifiedHarnessShellController.LocalViewStateStore(
                        createCountingPrefs(backing, new AtomicInteger(0)), 380L, manualScheduler);
        assertEquals("切空间前最后一字", reloaded2.loadViewState("local-1").draftText);
        assertEquals(999, reloaded2.loadViewState("local-1").scrollOffsetPx);
    }

    @Test
    public void pendingApprovalRegistryRebindsAcrossThemeSwitchAndForcesDenyOnDestroy() throws Exception {
        MainActivity.PendingApprovalLatchRegistry registry = new MainActivity.PendingApprovalLatchRegistry();

        // 场景 1：切主题时重绑待点审批卡，按钮仍绑定同一个 latch 且能正常返回批准决定
        CountDownLatch themeLatch = new CountDownLatch(1);
        AtomicReference<HarnessV2Contracts.ApprovalDecision> decisionHolder =
                new AtomicReference<>(HarnessV2Contracts.ApprovalDecision.DENY);
        AtomicInteger rebindCount = new AtomicInteger(0);
        AtomicReference<Runnable> latestApproveBtn = new AtomicReference<>(null);
        MainActivity.PendingApprovalLatchRegistry.Entry[] entry1Ref =
                new MainActivity.PendingApprovalLatchRegistry.Entry[1];
        Runnable buildCard = () -> {
            rebindCount.incrementAndGet();
            latestApproveBtn.set(() -> {
                if (entry1Ref[0].resolved.compareAndSet(false, true)) {
                    decisionHolder.set(HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE);
                    themeLatch.countDown();
                }
            });
        };
        entry1Ref[0] = new MainActivity.PendingApprovalLatchRegistry.Entry(
                themeLatch,
                () -> decisionHolder.set(HarnessV2Contracts.ApprovalDecision.DENY),
                buildCard);
        registry.register(entry1Ref[0]);
        buildCard.run();

        // 后台线程阻塞等待审批结果
        AtomicReference<HarnessV2Contracts.ApprovalDecision> workerResult = new AtomicReference<>(null);
        Thread worker1 = new Thread(() -> {
            try {
                themeLatch.await(3, TimeUnit.SECONDS);
                workerResult.set(decisionHolder.get());
            } catch (InterruptedException ignored) {}
        });
        worker1.start();

        // 模拟深浅色主题切换重绘消息流：自动重绑待点审批卡
        registry.reattachAllPendingCards();
        assertEquals(2, rebindCount.get());
        assertNotNull(latestApproveBtn.get());
        // 点击新主题重绑后的批准按钮，立刻唤醒阻塞线程
        latestApproveBtn.get().run();
        worker1.join(2000L);
        assertEquals(HarnessV2Contracts.ApprovalDecision.ALLOW_ONCE, workerResult.get());
        registry.unregister(entry1Ref[0]);

        // 场景 2：onDestroy 释放锁前必须显式写入拒绝/取消，即使原本值被设为 true 也绝不按通过执行
        CountDownLatch destroyLatch = new CountDownLatch(1);
        AtomicBoolean approveResult = new AtomicBoolean(true);
        AtomicReference<String> credResult = new AtomicReference<>("{\"ok\":true}");
        CountDownLatch credLatch = new CountDownLatch(1);

        MainActivity.PendingApprovalLatchRegistry.Entry highRiskEntry =
                new MainActivity.PendingApprovalLatchRegistry.Entry(
                        destroyLatch,
                        () -> approveResult.set(false),
                        null);
        MainActivity.PendingApprovalLatchRegistry.Entry credEntry =
                new MainActivity.PendingApprovalLatchRegistry.Entry(
                        credLatch,
                        () -> credResult.set("{\"cancelled\":true}"),
                        null);
        registry.register(highRiskEntry);
        registry.register(credEntry);

        AtomicBoolean seenApproveAfterDestroy = new AtomicBoolean(true);
        AtomicReference<String> seenCredAfterDestroy = new AtomicReference<>("");
        Thread worker2 = new Thread(() -> {
            try {
                destroyLatch.await(3, TimeUnit.SECONDS);
                seenApproveAfterDestroy.set(approveResult.get());
                credLatch.await(3, TimeUnit.SECONDS);
                seenCredAfterDestroy.set(credResult.get());
            } catch (InterruptedException ignored) {}
        });
        worker2.start();

        registry.cancelAllAndRelease();
        worker2.join(2000L);
        assertEquals(0, registry.size());
        assertFalse("onDestroy must explicitly write deny(false) before countDown", seenApproveAfterDestroy.get());
        assertTrue("onDestroy must explicitly write cancelled json before countDown",
                seenCredAfterDestroy.get().contains("\"cancelled\":true"));
    }

    @Test
    public void chatPaneVisibilityBgTaskGuardEdgeSwipeAndSendDraftValidationAreHonest() {
        // 1. 纯文字思考绝不触发「后台隐身副屏运行中」假卡片
        assertFalse(MainActivity.resolveRealBgStealthTaskActive(false, false, 0, false));
        assertFalse("Pure text thinking must NOT show bg stealth running state",
                MainActivity.resolveRealBgStealthTaskActive(true, false, 0, false));
        assertFalse("Pure text thinking with ready display but no active bg display must NOT trigger running state",
                MainActivity.resolveRealBgStealthTaskActive(true, false, 0, true));
        assertTrue("Real bg app action should show running state",
                MainActivity.resolveRealBgStealthTaskActive(true, true, 0, false));
        assertTrue("Active virtual display during agent loop should show running state",
                MainActivity.resolveRealBgStealthTaskActive(true, false, 5, true));

        // 2. isChatPaneVisible 按单主画布阶段、Tab 与遮挡状态诚实返回
        assertTrue(MainActivity.computeChatPaneVisible(
                MainActivity.StageMode.LOCAL_CHAT, MobileRedesignViews.TAB_MESSAGES, false, false, false, false));
        assertFalse("Messages list root is not active local chat stage",
                MainActivity.computeChatPaneVisible(
                        MainActivity.StageMode.TAB_ROOT, MobileRedesignViews.TAB_MESSAGES, false, false, false, false));
        assertFalse(MainActivity.computeChatPaneVisible(
                MobileRedesignViews.TAB_TOOLBOX, false, false, false, false));
        assertFalse(MainActivity.computeChatPaneVisible(
                MobileRedesignViews.TAB_ME, false, false, false, false));
        assertFalse("ProjectRoomDialog covering chat must return false",
                MainActivity.computeChatPaneVisible(
                        MobileRedesignViews.TAB_MESSAGES, true, false, false, false));
        assertFalse("RemoteConversationPane covering chat must return false",
                MainActivity.computeChatPaneVisible(
                        MobileRedesignViews.TAB_MESSAGES, false, true, false, false));
        assertFalse("Open mobile drawer must return false",
                MainActivity.computeChatPaneVisible(
                        MobileRedesignViews.TAB_MESSAGES, false, false, true, false));

        // 3. 左边缘滑动避开横向滑动容器与 Android 10+ 系统手势区
        assertFalse(MainActivity.shouldTrackEdgeDrawerOpen(false, 10f, 0, 80, true));
        assertFalse(MainActivity.shouldTrackEdgeDrawerOpen(true, 10f, 0, 80, false));
        assertTrue(MainActivity.shouldTrackEdgeDrawerOpen(false, 20f, 0, 80, false));
        assertFalse("Must avoid Android 10+ system edge back gesture zone [0, sysGestureLeft)",
                MainActivity.shouldTrackEdgeDrawerOpen(false, 24f, 60, 80, false));
        assertTrue("Band just outside system back gesture zone still opens drawer",
                MainActivity.shouldTrackEdgeDrawerOpen(false, 80f, 60, 80, false));

        // 4. 发送前校验通过后再清草稿，歧义选会话保留原话
        assertFalse(MainActivity.shouldAllowWorkbenchSendAndClearDraft("", false, false));
        assertFalse("Busy agent loop must reject send and keep user draft/media",
                MainActivity.shouldAllowWorkbenchSendAndClearDraft("长段原话", true, true));
        assertTrue(MainActivity.shouldAllowWorkbenchSendAndClearDraft("长段原话", false, false));
        assertTrue("/doctor remains allowed without media",
                MainActivity.shouldAllowWorkbenchSendAndClearDraft("/doctor", false, true));
        assertEquals("帮我发给前端群看看报错",
                MainActivity.resolvePreservedOriginalPrompt("  帮我发给前端群看看报错 ", "旧草稿"));
        assertEquals("最近草稿",
                MainActivity.resolvePreservedOriginalPrompt("   ", " 最近草稿 "));
    }

    @Test
    public void pairConnectShortcutDoesNotSwallowEditedNameOrTokenAndDefersWifiJitterRebuild() {
        String validKey = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=";
        String validKeyId = "1234abcd";
        ExoHostProfileStore.HostProfile existing = new ExoHostProfileStore.HostProfile(
                "host-1", "书房主机", "",
                Collections.singletonList("http://192.168.1.8:18956"),
                Collections.singletonList("https://relay.example.com"),
                "old-token", validKey, validKeyId,
                ExoHostProfileStore.DEFAULT_AGENT_HOST_ID,
                ExoHostProfileStore.DEFAULT_AGENT_HOST_NAME,
                ExoHostProfileStore.CHANNEL_REMOTE, 0L, "https://relay.example.com");

        // 未改名且未改 Token 仅更新公网中转地址 -> 允许快捷更新
        assertTrue(PairConnectDialogController.shouldUseCustomFrpOnlyShortcut(
                existing, "书房主机", "", validKey, validKeyId, "https://new-relay.example.com"));
        // 手动改了电脑名 -> 禁止快捷吞掉
        assertFalse("Edited hostName must NOT be swallowed by FRP-only shortcut",
                PairConnectDialogController.shouldUseCustomFrpOnlyShortcut(
                        existing, "办公室工作站", "", validKey, validKeyId, "https://new-relay.example.com"));
        // 手动改了 Token -> 禁止快捷吞掉
        assertFalse("Edited token must NOT be swallowed by FRP-only shortcut",
                PairConnectDialogController.shouldUseCustomFrpOnlyShortcut(
                        existing, "书房主机", "new-secret-token", validKey, validKeyId, "https://new-relay.example.com"));

        // Wi-Fi 抖动（!fromOnResume）正在手填地址时绝不重建弹窗
        assertTrue(PairConnectDialogController.shouldDeferDialogRebuildForUserInput(
                false, true, true, "http://1.2.3.4:7000", ""));
        assertTrue(PairConnectDialogController.shouldDeferDialogRebuildForUserInput(
                false, false, true, "http://1.2.3.4:7000", "https://old.example.com"));
        assertFalse(PairConnectDialogController.shouldDeferDialogRebuildForUserInput(
                false, false, false, "", ""));
        assertFalse(PairConnectDialogController.shouldDeferDialogRebuildForUserInput(
                true, false, true, "http://1.2.3.4:7000", ""));
    }

    @Test
    public void sourceGuardsConfirmAllM4AuditFixesAndZeroColorEmoji() throws Exception {
        String mainSrc = readMainJava("MainActivity.java");
        String viewsSrc = readMainJava("MobileRedesignViews.java");
        String pairSrc = readMainJava("PairConnectDialogController.java");
        String wizardSrc = readMainJava("WirelessPairingWizardDialog.java");
        String shellSrc = readMainJava("UnifiedHarnessShellController.java");

        // 1. MainActivity 顶栏胶囊与百宝箱接回一键开关、空闲暂停不误弹无线配对向导、3 处裸 Color.parseColor 消除
        assertTrue(mainSrc.contains("btnCapsuleToggle.setOnClickListener(v -> toggleFloatingCapsuleFromUi())"));
        assertTrue(mainSrc.contains("public void onToggleFloatingCapsule() { toggleFloatingCapsuleFromUi(); }"));
        assertTrue(mainSrc.contains("dispatchCancelEventToChildren(ev)"));
        assertTrue(mainSrc.contains("prepareAssistantCanvasForIncomingShare()"));
        assertTrue(mainSrc.contains("onRemoteConversationPaneDismissed()"));
        assertTrue(mainSrc.contains("stopActiveVoiceCaptureSafely()"));
        assertTrue(mainSrc.contains("pendingApprovalRegistry.cancelAllAndRelease()"));
        assertTrue(mainSrc.contains("pendingApprovalRegistry.reattachAllPendingCards()"));
        assertFalse("Must replace raw Color.parseColor(theme.textSecondary)",
                mainSrc.contains("Color.parseColor(theme.textSecondary)"));
        assertFalse("Must replace raw Color.parseColor(theme.textPrimary)",
                mainSrc.contains("Color.parseColor(theme.textPrimary)"));
        assertFalse("Must replace raw Color.parseColor(isActionPause",
                mainSrc.contains("Color.parseColor(isActionPause"));
        assertTrue("Drawer search must execute on AppExecutors.runIo",
                mainSrc.contains("installAsyncDrawerSearchInterceptor()"));

        // 2. PairConnectDialogController 方向 B 与 6 位码均启动后台实时流与反向中继、测通就地更新不重弹
        assertTrue(pairSrc.contains("private void activatePairedBackgroundServices()"));
        assertTrue(pairSrc.contains("ExoRemoteClient.startOrEnsureMobileWorkerLoop(appCtx)"));
        assertTrue(pairSrc.contains("RemoteRelayCommandPoller.ensureSyncedWithHostState(appCtx)"));
        assertTrue(pairSrc.contains("ExoStreamHub.ensureSyncedWithHostState(appCtx)"));
        assertTrue(pairSrc.contains("updateActivePairDialogHostStatusInPlace("));

        // 3. WirelessPairingWizardDialog 不再未经点击自动触发 triggerDesktopUsbIgnite，directWakeRunning 放入 finally
        assertFalse("Must NOT auto-trigger triggerDesktopUsbIgnite on dialog open",
                wizardSrc.contains("container.post(triggerDesktopUsbIgnite)"));
        assertTrue("directWakeRunning.set(false) must run inside finally block",
                wizardSrc.contains("} finally {\n                    directWakeRunning.set(false);")
                        || wizardSrc.contains("} finally {\r\n                    directWakeRunning.set(false);"));

        // 4. UnifiedHarnessShellController 防抖缓存与 flush 契约
        assertTrue(shellSrc.contains("DEFAULT_WRITE_DEBOUNCE_MS = 380L"));
        assertTrue(shellSrc.contains("public void flushPendingWritesNow()"));
        assertTrue(shellSrc.contains("public void flushLocalViewState()"));

        // 5. MobileRedesignViews 零彩色 Emoji & 增量复用结构
        assertFalse("MobileRedesignViews.java must contain zero color emoji",
                MonoIcons.containsColorEmoji(viewsSrc));
        assertTrue(viewsSrc.contains("BottomNavBarHolder"));
        assertTrue(viewsSrc.contains("BgStealthCardHolder"));
        assertTrue(viewsSrc.contains("QuickChipsHolder"));
        assertTrue(viewsSrc.contains("回答优先路线"));
        assertTrue(viewsSrc.contains("语音播报（TTS）"));
    }
}
