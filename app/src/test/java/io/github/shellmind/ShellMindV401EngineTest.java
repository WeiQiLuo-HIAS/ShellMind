package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;
import android.provider.Settings;
import android.view.WindowManager;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.lang.reflect.Proxy;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * ShellMind 4.0.1 第一棒纯 JVM 回归测试：
 * 覆盖不抢焦悬浮同屏配对小卡、前置体检、无假预置记忆与零 FTS5 报错、
 * 会话防堆积与正文搜索、系统设置直达与离线文本整理、话术精简与回调、
 * 体检真值、布局自检（挤压/低对比度）、Android 10+ 跳过 ARP、4.0 图标与暗色下拉框。
 */
public class ShellMindV401EngineTest {

    @Test
    public void wirelessPairOverlayHudNeverTakesFocusAndHasZeroColorEmoji() {
        assertTrue("Overlay HUD must always keep FLAG_NOT_FOCUSABLE",
                (WirelessPairOverlayHud.WINDOW_FLAGS & WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE) != 0);
        assertTrue("Overlay HUD must keep FLAG_LAYOUT_IN_SCREEN",
                (WirelessPairOverlayHud.WINDOW_FLAGS & WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN) != 0);

        String guide = WirelessPairOverlayHud.formatGuideHint();
        String hdrLocked = WirelessPairOverlayHud.formatInputHeader(41235, false);
        String hdrManual = WirelessPairOverlayHud.formatInputHeader(0, true);
        String hdrWaiting = WirelessPairOverlayHud.formatInputHeader(0, false);

        for (String s : Arrays.asList(guide, hdrLocked, hdrManual, hdrWaiting)) {
            assertFalse("Overlay copy must contain zero color emoji: " + s, MonoIcons.containsColorEmoji(s));
        }
        assertTrue(guide.contains("无线调试"));
        assertTrue(guide.contains("使用配对码配对设备"));
        assertTrue(hdrLocked.contains("41235"));
        assertTrue(hdrLocked.contains("别关下面弹窗"));
        assertEquals(39876, WirelessPairOverlayHud.resolveEffectivePort(39876, 41235));
        assertEquals(41235, WirelessPairOverlayHud.resolveEffectivePort(0, 41235));
        assertEquals(0, WirelessPairOverlayHud.resolveEffectivePort(0, 0));

        assertTrue(WirelessAdbPairer.humanizePairingFailure("AEADBadTagException")
                .contains("配对码不对或已过期"));
        assertTrue(WirelessAdbPairer.humanizePairingFailure("ECONNREFUSED")
                .contains("没有关闭"));
    }

    @Test
    public void dualMemoryVaultStartsCleanAndHasZeroFts5Statements() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v401_mem").toFile();
        try {
            DualMemoryVault.resetFrozenSessionCache();
            Context ctx = createInMemoryContext(tmpDir, new ConcurrentHashMap<>());

            assertEquals("", DualMemoryVault.readUserMarkdown(ctx));
            assertTrue(DualMemoryVault.loadHumanMemoryCards(ctx).isEmpty());

            // 模拟旧版本自动写入的 3 条虚假预置记忆，升级读取时自动清理为空
            File memDir = new File(tmpDir, "memory");
            memDir.mkdirs();
            Files.write(new File(memDir, "USER.md").toPath(),
                    ("# 个人偏好与习惯\n"
                            + "- 回答尽量简明扼要，先给结论再列要点\n"
                            + "- 查出行路线优先考虑地铁和高铁\n"
                            + "- 推荐餐厅时避开太辣的菜\n").getBytes(StandardCharsets.UTF_8));
            assertEquals("", DualMemoryVault.readUserMarkdown(ctx));
            assertTrue(DualMemoryVault.loadHumanMemoryCards(ctx).isEmpty());

            // 确认 DualMemoryVault 源码中已彻底清除 USING fts5 建表语句，避免 Android SQLite 刷报错
            String vaultSrc = readMainFile("java/io/github/shellmind/DualMemoryVault.java");
            assertFalse("Must not execute CREATE VIRTUAL TABLE USING fts5 on Android SQLite",
                    vaultSrc.toLowerCase().contains("using fts5"));
            assertTrue("Should use Android-universal fts4",
                    vaultSrc.toLowerCase().contains("using fts4"));
        } finally {
            DualMemoryVault.resetFrozenSessionCache();
            deleteRecursively(tmpDir);
        }
    }

    @Test
    public void harnessSessionStorePreventsEmptySpamAndSearchesFullBody() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_v401_sessions").toFile();
        try {
            assertEquals("新对话", HarnessSessionStore.DEFAULT_SESSION_TITLE);

            HarnessSessionStore.SessionMeta s1 = HarnessSessionStore.ensureActiveSession(tmpDir);
            assertEquals("新对话", s1.title);

            // 连续新建空对话必须复用同一个空壳，绝不无限堆积
            HarnessSessionStore.SessionMeta s2 = HarnessSessionStore.createOrReuseEmptySession(tmpDir, null);
            HarnessSessionStore.SessionMeta s3 = HarnessSessionStore.createNewSession(tmpDir, null);
            assertEquals(s1.id, s2.id);
            assertEquals(s1.id, s3.id);
            assertEquals(1, HarnessSessionStore.listSessions(tmpDir).size());

            // 写入长消息，标题会被截断在 16 字左右，但正文包含尾部的 1088
            HarnessSessionStore.appendTimelineEvent(
                    tmpDir, s1.id, HarnessSessionStore.TYPE_USER, "你",
                    "帮我记个取件码：今天下午路过菜鸟驿站顺手取一下货架号 4-2-1088", true, null);
            HarnessSessionStore.SessionMeta updated = HarnessSessionStore.getSessionMeta(tmpDir, s1.id);
            assertNotNull(updated);
            assertFalse("Long body tail should be truncated from short title", updated.title.contains("1088"));

            // matchesQuery(SessionMeta, query) 与 searchSessions 都能搜到正文里的 1088
            assertTrue("matchesQuery(meta, query) must match body snippet 1088",
                    HarnessSessionStore.matchesQuery(updated, "1088"));
            assertTrue("matchesQuery(rootDir, meta, query) must match body 1088",
                    HarnessSessionStore.matchesQuery(tmpDir, updated, "1088"));
            List<HarnessSessionStore.SessionMeta> found = HarnessSessionStore.searchSessions(tmpDir, "1088");
            assertEquals(1, found.size());
            assertEquals(s1.id, found.get(0).id);

            // 原会话已有消息后，此时点新建对话才会真正建出第 2 个空对话，再点一次依然复用第 2 个
            HarnessSessionStore.SessionMeta fresh = HarnessSessionStore.createOrReuseEmptySession(tmpDir, null);
            assertNotEquals(s1.id, fresh.id);
            assertEquals(2, HarnessSessionStore.listSessions(tmpDir).size());
            HarnessSessionStore.SessionMeta reused = HarnessSessionStore.createOrReuseEmptySession(tmpDir, null);
            assertEquals(fresh.id, reused.id);
            assertEquals(2, HarnessSessionStore.listSessions(tmpDir).size());
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    @Test
    public void fastNluMatchesSystemSettingsAndOrganizesTextOfflineZeroKey() throws Exception {
        // 1. 高频系统设置直达
        assertEquals(Settings.ACTION_SETTINGS, FastNluEngine.matchSystemSettingsTarget("打开设置").action);
        assertEquals(Settings.ACTION_SETTINGS, FastNluEngine.matchSystemSettingsTarget("进系统设置").action);
        assertEquals(Settings.ACTION_WIFI_SETTINGS, FastNluEngine.matchSystemSettingsTarget("打开 Wi-Fi").action);
        assertEquals(Settings.ACTION_WIFI_SETTINGS, FastNluEngine.matchSystemSettingsTarget("连 Wi-Fi").action);
        assertEquals(Settings.ACTION_WIFI_SETTINGS, FastNluEngine.matchSystemSettingsTarget("无线网").action);
        assertEquals(Settings.ACTION_BLUETOOTH_SETTINGS, FastNluEngine.matchSystemSettingsTarget("打开蓝牙").action);
        assertEquals(Settings.ACTION_SOUND_SETTINGS, FastNluEngine.matchSystemSettingsTarget("打开声音设置").action);
        assertEquals(Settings.ACTION_SOUND_SETTINGS, FastNluEngine.matchSystemSettingsTarget("打开音量设置").action);
        assertEquals(Settings.ACTION_DISPLAY_SETTINGS, FastNluEngine.matchSystemSettingsTarget("打开显示设置").action);
        assertEquals(Settings.ACTION_DISPLAY_SETTINGS, FastNluEngine.matchSystemSettingsTarget("打开亮度设置").action);
        assertEquals(Intent.ACTION_POWER_USAGE_SUMMARY, FastNluEngine.matchSystemSettingsTarget("打开电池设置").action);
        assertEquals(Intent.ACTION_POWER_USAGE_SUMMARY, FastNluEngine.matchSystemSettingsTarget("打开电量设置").action);
        assertEquals(Settings.ACTION_APPLICATION_SETTINGS, FastNluEngine.matchSystemSettingsTarget("打开应用管理").action);

        // 不误拦正常调亮度/调音量
        assertNull(FastNluEngine.matchSystemSettingsTarget("把亮度调低一点"));
        assertNull(FastNluEngine.matchSystemSettingsTarget("音量调到50"));

        // 2. 纯本地离线文本切分与整理
        String payload = FastNluEngine.extractOfflineOrganizePayload(
                "帮我整理这段文字：新Wi-Fi密码是886622，还有记得交电费，另外明天下午三点开组会，顺便大后天去取干洗衣服");
        assertNotNull(payload);
        String organized = FastNluEngine.organizeTextOffline(payload);
        assertTrue(organized.contains("要点清单"));
        assertTrue(organized.contains("待办事项"));
        assertTrue(organized.contains("时间提醒"));
        assertTrue(organized.contains("886622"));
        assertTrue(organized.contains("交电费"));
        assertTrue(organized.contains("明天下午三点开组会"));
        assertTrue("Must not break 大后天 into fragments", organized.contains("大后天去取干洗衣服"));
        assertFalse(MonoIcons.containsColorEmoji(organized));

        // 3. 在零密钥、未连电脑的裸机 Context 上，芯片 3 文本整理和无正文口令都能直接离线命中
        File tmpDir = Files.createTempDirectory("sm_v401_fastnlu").toFile();
        try {
            Map<String, Object> spMap = new ConcurrentHashMap<>();
            Context bareCtx = createInMemoryContext(tmpDir, spMap);
            FastNluEngine.FastResult res1 = FastNluEngine.tryExecuteLocal(
                    bareCtx, "帮我整理一下：明天九点复查，记得带医保卡");
            assertTrue(res1.matched);
            assertTrue(res1.summary.contains("时间提醒"));
            assertTrue(res1.summary.contains("待办事项"));

            FastNluEngine.FastResult resPromptOnly = FastNluEngine.tryExecuteLocal(bareCtx, "帮我整理这段文字");
            assertTrue(resPromptOnly.matched);
            assertTrue(resPromptOnly.summary.contains("要点清单"));

            // 已配电脑或手机密钥后，放行给 AI 模型，不强行离线拦截
            spMap.put("hub_token", "paired_secret_token");
            FastNluEngine.FastResult resWithAi = FastNluEngine.tryExecuteLocal(
                    bareCtx, "帮我整理一下：明天九点复查，记得带医保卡");
            assertFalse("Should let configured AI handle text organization", resWithAi.matched);
        } finally {
            deleteRecursively(tmpDir);
        }
    }

    @Test
    public void selfExplainGuideIsCompactAndTeachesAccurateWirelessDebugSteps() {
        String welcome = SelfExplainGuide.tryBuildOfflineGuideReply(SelfExplainGuide.WELCOME_NOVICE_PROMPT);
        assertNotNull(welcome);
        String[] lines = welcome.split("\\r?\\n");
        assertTrue("Welcome reply must stay compact (<= 13 lines), actual=" + lines.length, lines.length <= 13);

        String bg = SelfExplainGuide.tryBuildOfflineGuideReply("后台小屏幕怎么开？");
        assertNotNull(bg);
        assertTrue(bg.contains("Wi-Fi"));
        assertTrue(bg.contains("不要切回 ShellMind"));
        assertTrue(bg.contains("通知横幅"));
        assertTrue(bg.contains("输入配对码"));

        String sysGuide = SelfExplainGuide.buildSystemPromptGuideBlock();
        assertTrue(sysGuide.contains("Wi-Fi"));
        assertTrue(sysGuide.contains("不要切回 ShellMind"));
        assertTrue(sysGuide.contains("通知横幅"));
        assertTrue(sysGuide.contains("输入配对码"));

        // UiSink.onNeedAiSetupPrompt 默认回退到 onSystemNote
        AtomicReference<String> capturedNote = new AtomicReference<>("");
        CommandCoordinator.UiSink sink = new CommandCoordinator.UiSink() {
            @Override public void onUserTurn(String text) {}
            @Override public void onFastReflexHit(FastNluEngine.FastResult result) {}
            @Override public void onSystemNote(String note) { capturedNote.set(note); }
            @Override public void onThought(String thought) {}
            @Override public void onAssistantMessage(String markdown, String modelTag) {}
            @Override public void onToolAudit(boolean approved, String title, String detail) {}
            @Override public void onThemeUpdated() {}
            @Override public void onConfigUpdated() {}
            @Override public boolean requestHighRiskApproval(String p, String c, String e) { return false; }
            @Override public void onBusyStateChanged(boolean busy) {}
        };
        String shortMsg = CommandCoordinator.buildUnconfiguredFallbackWarn("auto");
        sink.onNeedAiSetupPrompt("帮我查天气", shortMsg);
        assertEquals(shortMsg, capturedNote.get());
    }

    @Test
    public void doctorTruthfulnessForMicPermissionAndUnpairedExoBridge() {
        // 第 2 项：未授麦克风权限绝不能报 PASS
        ShellMindDoctor.SeamResult noMic = ShellMindDoctor.buildImeSpeechSeam(
                "com.google.android.inputmethod.latin/.LatinIME", true, false, "auto");
        assertEquals("WARN", noMic.status);
        assertTrue(noMic.detail.contains("待开启（需允许麦克风权限）"));
        assertEquals("待开启（需允许麦克风权限）", ShellMindDoctor.resolveSeamStatusLabel(noMic, false));

        ShellMindDoctor.SeamResult withMic = ShellMindDoctor.buildImeSpeechSeam(
                "com.google.android.inputmethod.latin/.LatinIME", true, true, "auto");
        assertEquals("PASS", withMic.status);

        // 第 6 项：即使探测到局域网有电脑，只要未完成配对（无有效凭据）绝不能报 PASS
        ExoRemoteClient.ProbeStatus discoveredButUnpaired = new ExoRemoteClient.ProbeStatus(
                true, true, 200, "发现局域网主机", new JSONObject());
        ShellMindDoctor.SeamResult seam6Unpaired = ShellMindDoctor.buildExoBridgeSeam(
                "http://192.168.1.5:8952", discoveredButUnpaired, false);
        assertEquals("WARN", seam6Unpaired.status);
        assertEquals("待配对", ShellMindDoctor.resolveSeamStatusLabel(seam6Unpaired, false));

        // 真正已配对且在线才报 PASS
        ShellMindDoctor.SeamResult seam6PairedOnline = ShellMindDoctor.buildExoBridgeSeam(
                "http://192.168.1.5:8952", discoveredButUnpaired, true);
        assertEquals("PASS", seam6PairedOnline.status);
        assertEquals("已开启", ShellMindDoctor.resolveSeamStatusLabel(seam6PairedOnline, false));
    }

    @Test
    public void uiLayoutInspectorCatchesSqueezedTextAndLowContrast() {
        // 1. 过窄挤压：< 32dp 却有 3+ 汉字
        assertTrue(UiLayoutInspector.isSqueezedText(80, 60, 120f, "设置中心", true, 2, 3.0f));
        // 短按钮实际可用宽度不足文字宽度 72%
        assertTrue(UiLayoutInspector.isSqueezedText(120, 90, 180f, "一键连电脑", true, 2, 3.0f));
        // 正常宽度按钮不误报
        assertFalse(UiLayoutInspector.isSqueezedText(240, 200, 180f, "一键连电脑", true, 1, 3.0f));
        // 正常多行长段落气泡（> 10 字，非按钮非单行，宽度足够）不误报
        assertFalse(UiLayoutInspector.isSqueezedText(900, 860, 2400f,
                "这是一段正常的聊天长回复内容，在手机屏幕上会自动分成两三行展示，不应该被误报成控件挤压。",
                false, Integer.MAX_VALUE, 3.0f));

        // 2. WCAG 2.0 极低对比度检测（< 2.2）
        assertTrue("Light gray on white must be flagged as low contrast",
                UiLayoutInspector.isLowContrast(0xFFCBD5E1, 0xFFFFFFFF));
        assertTrue("Dark gray on dark bg must be flagged as low contrast",
                UiLayoutInspector.isLowContrast(0xFF252830, 0xFF181A1F));
        assertFalse("Theme light primary text on white must pass",
                UiLayoutInspector.isLowContrast(0xFF111214, 0xFFFFFFFF));
        assertFalse("Theme dark primary text on dark bg must pass",
                UiLayoutInspector.isLowContrast(0xFFF2F3F5, 0xFF111215));
        assertTrue(UiLayoutInspector.describeIssueTypePlain("SQUEEZED_TEXT").contains("挤压截断"));
        assertTrue(UiLayoutInspector.describeIssueTypePlain("LOW_CONTRAST").contains("字色与背景相近"));
    }

    @Test
    public void arpSkipOnAndroid10PlusAndIconsAndDarkSpinnerResources() throws Exception {
        // Android 10+ (API 29+) 跳过 /proc/net/arp
        assertTrue(ExoRemoteClient.shouldReadProcNetArp(28));
        assertFalse(ExoRemoteClient.shouldReadProcNetArp(29));
        assertFalse(ExoRemoteClient.shouldReadProcNetArp(35));

        // 4.0 启动图标已彻底淘汰 3.x 红黑六边形，改为纯黑底 + 白色山峰 M 折线
        String bgXml = readMainFile("res/drawable/ic_launcher_background.xml");
        String fgXml = readMainFile("res/drawable/ic_launcher_foreground.xml");
        assertTrue(bgXml.contains("#111214"));
        assertFalse(bgXml.contains("#261018"));
        assertTrue(fgXml.contains("#FFFFFF"));
        assertFalse("Must remove legacy 3.x crimson hex icon", fgXml.contains("#FF1E3C"));

        // 暗色模式下拉框资源已适配，防止暗色大白块
        String nightSpinner = readMainFile("res/drawable-night/bg_spinner_input.xml");
        assertTrue(nightSpinner.contains("#252B28"));
        assertTrue(nightSpinner.contains("#2E3532"));
    }

    @Test
    public void v401UiAuditInvariantsAndZeroCrashColdStartChips() throws Exception {
        // 1. 版本号升级至 4.7.5 (versionCode 64)
        assertEquals("4.7.5", BuildConfig.VERSION_NAME);
        assertEquals(64, BuildConfig.VERSION_CODE);

        // 2. 远程通道名称默认回退
        assertEquals(RemoteWebChannelManager.DEFAULT_LABEL, MainActivity.resolveRemoteChannelLabel(null));
        assertEquals(RemoteWebChannelManager.DEFAULT_LABEL, MainActivity.resolveRemoteChannelLabel(""));
        assertEquals(RemoteWebChannelManager.DEFAULT_LABEL, MainActivity.resolveRemoteChannelLabel("   "));
        assertEquals("书房电脑", MainActivity.resolveRemoteChannelLabel("  书房电脑  "));

        // 3. 三枚塞尔达式冷启动芯片 100% 支持零密钥离线命中（无撞墙）
        assertNotNull("Chip 1 must match quick pocket note offline",
                FastNluEngine.extractQuickPocketNoteBody("帮我记个取件码：菜鸟驿站 4-2-1088（体验可划掉）"));
        String chip2Payload = FastNluEngine.extractOfflineOrganizePayload(
                "帮我整理这段文字：明天上午九点找导师签字，顺便去打印店拿报告，下午两点开组会，记得带电脑充电器");
        assertNotNull("Chip 2 must extract organize payload", chip2Payload);
        String chip2Out = FastNluEngine.organizeTextOffline(chip2Payload);
        assertTrue(chip2Out.contains("要点清单"));
        assertTrue(chip2Out.contains("待办事项"));
        assertTrue(chip2Out.contains("时间提醒"));
        assertNotNull("Chip 3 must match system settings directly",
                FastNluEngine.matchSystemSettingsTarget("帮我打开系统设置"));
        assertEquals(Settings.ACTION_SETTINGS,
                FastNluEngine.matchSystemSettingsTarget("帮我打开系统设置").action);

        // 4. MainActivity & 拆分控制器 & OnboardingWizard 弹窗主题统一、无假扫码相机、无旧 3.x 硬编码、全 Switch 染色
        String mainSrc = readMainFile("java/io/github/shellmind/MainActivity.java");
        String wizSrc = readMainFile("java/io/github/shellmind/OnboardingWizard.java");
        StringBuilder controllersBuf = new StringBuilder();
        for (String ctrlName : Arrays.asList(
                "WirelessPairingWizardDialog.java",
                "PairConnectDialogController.java",
                "AgentHostSwitcherDialog.java",
                "ModelApiSettingsDialog.java",
                "DesktopFilesBrowserDialog.java",
                "MainDrawerController.java",
                "UnifiedSessionDrawerController.java",
                "PocketAndMemoryDialogController.java",
                "NotificationAndScheduleDialogController.java",
                "QuickScenesDialogController.java",
                "EnhancedShareAndVisualController.java")) {
            String cSrc = readMainFile("java/io/github/shellmind/" + ctrlName);
            assertEquals("Extracted controller must never instantiate raw AlertDialog.Builder: " + ctrlName,
                    0, countOccurrences(cSrc, "new AlertDialog.Builder("));
            assertFalse("Extracted controller must have zero color emoji: " + ctrlName,
                    MonoIcons.containsColorEmoji(cSrc));
            controllersBuf.append(cSrc).append('\n');
        }
        String uiCombinedSrc = mainSrc + "\n" + controllersBuf;

        assertFalse("Fake camera scan button must be completely removed",
                uiCombinedSrc.contains("INTENT_ACTION_STILL_IMAGE_CAMERA"));
        assertFalse("Fake '扫码填网址' button must be removed",
                uiCombinedSrc.contains("扫码填网址"));
        assertFalse("Legacy crane demo menu item must be removed from settings",
                uiCombinedSrc.contains("模块吊装装配演示与恢复布局"));
        assertFalse("Misleading fake bg permission copy must be removed",
                uiCombinedSrc.contains("允许后台查看页面"));

        // MainActivity 除 createThemedDialogBuilder 内部外，不允许存在任何裸 new AlertDialog.Builder(
        int mainBuilderCount = countOccurrences(mainSrc, "new AlertDialog.Builder(");
        assertEquals("All MainActivity AlertDialogs must go through createThemedDialogBuilder()",
                1, mainBuilderCount);
        int wizBuilderCount = countOccurrences(wizSrc, "new AlertDialog.Builder(");
        assertEquals("All OnboardingWizard AlertDialogs must go through createThemedDialogBuilder()",
                1, wizBuilderCount);

        // 每个 Switch 均调用 styleSwitch，防止暗色黑白反转（v4.3.4 清除不可达旧 DoctorTab 后剩余 4 个活跃 Switch）
        int switchNewCount = countOccurrences(mainSrc, "new Switch(");
        int styleSwitchCallCount = countOccurrences(mainSrc, "styleSwitch(") - 1; // 减去方法声明本身
        assertTrue("Expected at least 4 Switches in MainActivity", switchNewCount >= 4);
        assertEquals("Every Switch in MainActivity must call styleSwitch()",
                switchNewCount, styleSwitchCallCount);

        // 关键 4.0.1 交互入口守卫（涵盖 MainActivity 及其拆出的独立控制器）
        assertTrue(uiCombinedSrc.contains("showWirelessPairingStepWizard("));
        assertTrue(uiCombinedSrc.contains("WirelessAdbPairer.launchSplitScreenPairing("));
        assertTrue(uiCombinedSrc.contains("showNeedWifiForLanPairingDialog("));
        assertTrue(uiCombinedSrc.contains("showBackupManageDialog("));
        assertTrue(uiCombinedSrc.contains("onNeedAiSetupPrompt("));
        assertTrue(uiCombinedSrc.contains("HarnessSessionStore.createOrReuseEmptySession("));
        assertTrue(uiCombinedSrc.contains("HarnessSessionStore.matchesQuery("));
        assertTrue(uiCombinedSrc.contains("openDeveloperOptionsWithGuide("));
        assertTrue(uiCombinedSrc.contains("\"开启悬浮窗\""));
        assertTrue(uiCombinedSrc.contains("\"允许麦克风\""));
        assertTrue(uiCombinedSrc.contains("\"通知读取\""));
        assertTrue(uiCombinedSrc.contains("\"勿扰权限\""));
        assertTrue(uiCombinedSrc.contains("styleThemedSpinner("));
        assertTrue(uiCombinedSrc.contains("createThemedSingleChoiceAdapter("));
        assertFalse("OnboardingWizard must have zero color emoji", MonoIcons.containsColorEmoji(wizSrc));

        // 5. CHANGELOG 与在线演示页同步至 4.6.1 且零彩色 emoji
        String changelog = readRepoFile("CHANGELOG.md");
        String demoHtml = readRepoFile("docs/demo/index.html");
        assertTrue(changelog.contains("## [4.0.1]"));
        assertTrue(changelog.contains("## [4.1.0]"));
        assertTrue(changelog.contains("## [4.2.7]"));
        assertTrue(changelog.contains("## [4.3.0]"));
        assertTrue(changelog.contains("## [4.3.1]"));
        assertTrue(changelog.contains("## [4.3.2]"));
        assertTrue(changelog.contains("## [4.3.3]"));
        assertTrue(changelog.contains("## [4.3.4]"));
        assertTrue(changelog.contains("## [4.3.5]"));
        assertTrue(changelog.contains("## [4.3.7]"));
        assertTrue(changelog.contains("## v4.3.8") || changelog.contains("## [4.3.8]"));
        assertTrue(changelog.contains("## v4.4.0") || changelog.contains("## [4.4.0]"));
        assertTrue(changelog.contains("## v4.5.0") || changelog.contains("## [4.5.0]"));
        assertTrue(changelog.contains("## v4.6.0") || changelog.contains("## [4.6.0]"));
        assertTrue(changelog.contains("## v4.6.1") || changelog.contains("## [4.6.1]"));
        assertTrue(demoHtml.contains("ShellMind v4.7.5"));
        assertFalse("docs/demo/index.html must contain zero color emoji", MonoIcons.containsColorEmoji(demoHtml));
    }

    @Test
    public void hotspotInterfaceNameExcludesCellularEthernetAndVpn() {
        // 普通蜂窝 / 以太网 / VPN / 主 Wi-Fi 网卡绝不能误判成热点
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("eth0"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("eth1"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("rmnet_data0"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("v4-rmnet_data0"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("ccmni0"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("pdp0"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("tun0"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("ppp0"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("dummy0"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("wlan0"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName("lo"));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName(""));
        assertFalse(ExoRemoteClient.isHotspotInterfaceName(null));

        // 明确热点 / USB 网络共享 / 蓝牙共享接口应判为 true
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("ap0"));
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("ap_br_wlan0"));
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("swlan0"));
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("softap0"));
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("wlan1"));
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("tether0"));
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("rndis0"));
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("bt-pan"));
        assertTrue(ExoRemoteClient.isHotspotInterfaceName("AP0"));
    }

    @Test
    public void wirelessAdbPairerHighPriorityHeadsUpAndCompactModelChips() throws Exception {
        // 1. 版本化高优横幅渠道，避免旧静默渠道阻止 Heads-Up
        assertEquals("sm_wireless_pair_v2", WirelessAdbPairer.PAIRING_CHANNEL_ID);

        // 2. 首次发现端口或端口变更时触发强制 Heads-Up，重复同端口不重复打扰
        java.net.InetAddress loopback = java.net.InetAddress.getByName("127.0.0.1");
        WirelessAdbPairer.DiscoveredEndpoint ep1 = new WirelessAdbPairer.DiscoveredEndpoint(loopback, 37519);
        WirelessAdbPairer.DiscoveredEndpoint ep1Dup = new WirelessAdbPairer.DiscoveredEndpoint(loopback, 37519);
        WirelessAdbPairer.DiscoveredEndpoint ep2 = new WirelessAdbPairer.DiscoveredEndpoint(loopback, 41283);

        assertTrue(WirelessAdbPairer.shouldTriggerHeadsUpOnEndpointUpdate(null, ep1));
        assertFalse(WirelessAdbPairer.shouldTriggerHeadsUpOnEndpointUpdate(ep1, ep1Dup));
        assertTrue(WirelessAdbPairer.shouldTriggerHeadsUpOnEndpointUpdate(ep1, ep2));
        assertFalse(WirelessAdbPairer.shouldTriggerHeadsUpOnEndpointUpdate(ep1, null));

        // 3. 发现端口时的通知横幅文案清晰直白且零彩色 emoji
        String discoveredTitle = WirelessAdbPairer.buildPairingNotifTitle(ep1);
        String discoveredBody = WirelessAdbPairer.buildPairingNotifBody(ep1, null);
        assertEquals("已找到配对窗口 · 点下方填 6 位码", discoveredTitle);
        assertEquals("别切回助理！直接点「输入配对码」填屏幕上这 6 位数字", discoveredBody);
        assertEquals("配对码不对", WirelessAdbPairer.buildPairingNotifBody(ep1, "配对码不对"));
        assertFalse(MonoIcons.containsColorEmoji(discoveredTitle));
        assertFalse(MonoIcons.containsColorEmoji(discoveredBody));

        // 4. 验证 WirelessAdbPairer 源码已具备 cancel+notify 强弹横幅与 CATEGORY_MESSAGE + PRIORITY_HIGH
        String pairerSrc = readMainFile("java/io/github/shellmind/WirelessAdbPairer.java");
        assertTrue(pairerSrc.contains("postPairingInputNotification(Context ctx, String errorHint, boolean forceHeadsUp)"));
        assertTrue(pairerSrc.contains("Notification.CATEGORY_MESSAGE"));
        assertTrue(pairerSrc.contains("Notification.PRIORITY_HIGH"));
        assertTrue(pairerSrc.contains("setOnlyAlertOnce(!forceHeadsUp)"));
        assertTrue(pairerSrc.contains("nm.cancel(PAIRING_NOTIF_ID)"));

        // 5. 模型选择器 2 行网格简洁短标签校验
        assertEquals("Gemini", MainActivity.resolveCompactProviderChipLabel("gemini", "Google Gemini"));
        assertEquals("豆包", MainActivity.resolveCompactProviderChipLabel("doubao", "火山方舟·豆包"));
        assertEquals("DeepSeek", MainActivity.resolveCompactProviderChipLabel("deepseek", "DeepSeek"));
        assertEquals("硅基流动", MainActivity.resolveCompactProviderChipLabel("siliconflow", "硅基流动"));
        assertEquals("通义千问", MainActivity.resolveCompactProviderChipLabel("qwen", "阿里百炼·通义"));
        assertEquals("OpenRouter", MainActivity.resolveCompactProviderChipLabel("openrouter", "OpenRouter"));
        assertEquals("自定义", MainActivity.resolveCompactProviderChipLabel("custom", "自定义接口"));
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

    private static String readRepoFile(String relPathFromRoot) throws Exception {
        File direct = new File(relPathFromRoot);
        File parent = new File("..", relPathFromRoot);
        File target = direct.exists() ? direct : parent;
        assertTrue("Expected repo file to exist: " + target.getAbsolutePath(), target.exists());
        return new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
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

    private static String readMainFile(String relPathUnderSrcMain) throws Exception {
        File direct = new File("src/main/" + relPathUnderSrcMain);
        File nested = new File("app/src/main/" + relPathUnderSrcMain);
        File target = direct.exists() ? direct : nested;
        assertTrue("Expected file to exist: " + target.getAbsolutePath(), target.exists());
        return new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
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
