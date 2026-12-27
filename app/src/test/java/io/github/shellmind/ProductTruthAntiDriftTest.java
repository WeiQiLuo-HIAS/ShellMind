package io.github.shellmind;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/**
 * 手机仓「产品真相与文档/Agent引导」自动化防漂移硬门禁（v4.2.7+）：
 * 只要改动了界面入口、后台副屏运行机理、跨端协作或双轨自更新能力却忘了同步 Agent 提示词、
 * 功能直达目录、工具回执、资源文案或 README/教程，本测试会在常规 `:app:testDebugUnitTest` 阶段直接拦截。
 */
public class ProductTruthAntiDriftTest {

    private static File resolveRepoRoot() {
        File[] candidates = {
                new File("."),
                new File(".."),
                new File("../..")
        };
        for (File c : candidates) {
            if (new File(c, "README.md").isFile()
                    && new File(c, "app/src/main/java/io/github/shellmind/MainActivity.java").isFile()) {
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

    @Test
    public void everyRegisteredUiAnchorMustExistInRealUiSources() throws Exception {
        StringBuilder mainUiCombined = new StringBuilder();
        for (String uiRel : Arrays.asList(
                "app/src/main/java/io/github/shellmind/MainActivity.java",
                "app/src/main/java/io/github/shellmind/WirelessPairingWizardDialog.java",
                "app/src/main/java/io/github/shellmind/PairConnectDialogController.java",
                "app/src/main/java/io/github/shellmind/AgentHostSwitcherDialog.java",
                "app/src/main/java/io/github/shellmind/ModelApiSettingsDialog.java",
                "app/src/main/java/io/github/shellmind/DesktopFilesBrowserDialog.java",
                "app/src/main/java/io/github/shellmind/MainDrawerController.java",
                "app/src/main/java/io/github/shellmind/UnifiedSessionDrawerController.java",
                "app/src/main/java/io/github/shellmind/PocketAndMemoryDialogController.java",
                "app/src/main/java/io/github/shellmind/NotificationAndScheduleDialogController.java",
                "app/src/main/java/io/github/shellmind/QuickScenesDialogController.java",
                "app/src/main/java/io/github/shellmind/EnhancedShareAndVisualController.java"
        )) {
            mainUiCombined.append(readRepoFile(uiRel)).append('\n');
        }
        String mainSrc = mainUiCombined.toString();
        for (String anchor : ProductTruthRegistry.REQUIRED_MAIN_UI_ANCHORS) {
            assertTrue(
                    "ProductTruthRegistry anchor missing from MainActivity UI controllers: " + anchor,
                    mainSrc.contains(anchor));
        }

        String reportSrc = readRepoFile("app/src/main/java/io/github/shellmind/DesktopReportActivity.java");
        for (String anchor : ProductTruthRegistry.REQUIRED_REPORT_UI_ANCHORS) {
            assertTrue(
                    "ProductTruthRegistry anchor missing from DesktopReportActivity.java: " + anchor,
                    reportSrc.contains(anchor));
        }

        String roomSrc = readRepoFile("app/src/main/java/io/github/shellmind/ProjectRoomDialog.java");
        for (String anchor : ProductTruthRegistry.REQUIRED_ROOM_UI_ANCHORS) {
            assertTrue(
                    "ProductTruthRegistry anchor missing from ProjectRoomDialog.java: " + anchor,
                    roomSrc.contains(anchor));
        }

        String replySrc = readRepoFile("app/src/main/java/io/github/shellmind/TurnReplyActivity.java");
        for (String anchor : ProductTruthRegistry.REQUIRED_REPLY_UI_ANCHORS) {
            assertTrue(
                    "ProductTruthRegistry anchor missing from TurnReplyActivity.java: " + anchor,
                    replySrc.contains(anchor));
        }

        String paneSrc = readRepoFile("app/src/main/java/io/github/shellmind/RemoteConversationPane.java");
        for (String anchor : ProductTruthRegistry.REQUIRED_PANE_UI_ANCHORS) {
            assertTrue(
                    "ProductTruthRegistry anchor missing from RemoteConversationPane.java: " + anchor,
                    paneSrc.contains(anchor));
        }
    }

    @Test
    public void deprecatedBlacklistCoversAllRetiredTerms() {
        List<String> blacklist = Arrays.asList(ProductTruthRegistry.DEPRECATED_USER_FACING_TERMS);
        List<String> requiredRetired = Arrays.asList(
                "进阶选项",
                "防检测隐身模式",
                "防检测隐身",
                "设置」→「连接电脑",
                "设置 -> 连接电脑",
                "设置 → 连接电脑",
                "打开远程页",
                "快捷操作与后台权限",
                "素机净空",
                "永久过户火种"
        );
        for (String retired : requiredRetired) {
            assertTrue("DEPRECATED_USER_FACING_TERMS must include: " + retired, blacklist.contains(retired));
        }
    }

    @Test
    public void agentGuidesToolOutputsResourcesAndDocsContainZeroDeprecatedTerms() throws Exception {
        List<String> filesToGuard = Arrays.asList(
                "README.md",
                "README_EN.md",
                "AI_SETUP.md",
                "docs/BEGINNER_GUIDE_ZH.md",
                "app/src/main/res/values/strings.xml",
                "app/src/main/java/io/github/shellmind/SelfExplainGuide.java",
                "app/src/main/java/io/github/shellmind/AiRouterClient.java",
                "app/src/main/java/io/github/shellmind/FeatureActionCatalog.java",
                "app/src/main/java/io/github/shellmind/OnboardingWizard.java",
                "app/src/main/java/io/github/shellmind/DynamicSurfaceAssembler.java",
                "app/src/main/java/io/github/shellmind/ShellMindDoctor.java",
                "app/src/main/java/io/github/shellmind/BgBrowserRelayController.java",
                "app/src/main/java/io/github/shellmind/PairedUpdate.java",
                "app/src/main/java/io/github/shellmind/PairedSilentInstaller.java",
                "app/src/main/java/io/github/shellmind/DeviceAssetCard.java",
                "app/src/main/java/io/github/shellmind/AutoStealthGuard.java",
                "app/src/main/java/io/github/shellmind/ExoRemoteClient.java",
                "app/src/main/java/io/github/shellmind/ExoMemorySyncClient.java",
                "app/src/main/java/io/github/shellmind/ExoMobileFilesClient.java",
                "app/src/main/java/io/github/shellmind/ExoApprovalAndStatusClient.java",
                "app/src/main/java/io/github/shellmind/ExoPairingDiscoveryClient.java",
                "app/src/main/java/io/github/shellmind/WirelessPairingWizardDialog.java",
                "app/src/main/java/io/github/shellmind/PairConnectDialogController.java",
                "app/src/main/java/io/github/shellmind/AgentHostSwitcherDialog.java",
                "app/src/main/java/io/github/shellmind/ModelApiSettingsDialog.java",
                "app/src/main/java/io/github/shellmind/DesktopFilesBrowserDialog.java",
                "app/src/main/java/io/github/shellmind/MainDrawerController.java",
                "app/src/main/java/io/github/shellmind/UnifiedSessionDrawerController.java",
                "app/src/main/java/io/github/shellmind/PocketAndMemoryDialogController.java",
                "app/src/main/java/io/github/shellmind/NotificationAndScheduleDialogController.java",
                "app/src/main/java/io/github/shellmind/QuickScenesDialogController.java",
                "app/src/main/java/io/github/shellmind/EnhancedShareAndVisualController.java",
                "app/src/main/java/io/github/shellmind/CleanShieldTileService.java",
                "app/src/main/java/io/github/shellmind/OverlayHudManager.java",
                "app/src/main/java/io/github/shellmind/RemoteRelayCommandPoller.java",
                "app/src/main/java/io/github/shellmind/ConfigManager.java"
        );
        for (String rel : filesToGuard) {
            String content = readRepoFile(rel);
            for (String deprecated : ProductTruthRegistry.DEPRECATED_USER_FACING_TERMS) {
                assertFalse(
                        "Deprecated UI path or old jargon found in " + rel + ": \"" + deprecated + "\"",
                        content.contains(deprecated));
            }
        }

        // CommandCoordinator 与 FastNluEngine 允许输入侧旧词兼容表，但面向用户/Agent的输出提示严禁残留旧入口
        String coordSrc = readRepoFile("app/src/main/java/io/github/shellmind/CommandCoordinator.java");
        assertFalse("CommandCoordinator must not direct users to removed 进阶选项", coordSrc.contains("进阶选项"));
        assertFalse("CommandCoordinator tool audit must not expose raw [inspect_capabilities]",
                coordSrc.contains("手机端自控 [\""));
        assertFalse("CommandCoordinator tool audit must not expose raw 内置权限共享 [act]",
                coordSrc.contains("内置权限共享 [\""));

        String fastSrc = readRepoFile("app/src/main/java/io/github/shellmind/FastNluEngine.java");
        assertFalse("FastNluEngine must not direct users to removed 进阶选项", fastSrc.contains("进阶选项"));
        assertFalse("FastNluEngine output badges must not emit 已进入防检测隐身模式",
                fastSrc.contains("已进入防检测隐身模式"));
        assertFalse("FastNluEngine output badges must not emit 已退出防检测隐身模式",
                fastSrc.contains("已退出防检测隐身模式"));
    }

    @Test
    public void v427CapabilitiesAndGuidesAreSyncedAcrossPromptsCatalogAndDocs() throws Exception {
        String guide = SelfExplainGuide.buildSystemPromptGuideBlock();
        assertTrue("SelfExplainGuide must explain unplugged/4G runtime truth for bg display",
                guide.contains("拔掉数据线") && guide.contains("4G/5G") && guide.contains("无需一直连着 Wi-Fi"));
        assertTrue("SelfExplainGuide must cover reports & paired encrypted dual-track updates",
                guide.contains(ProductTruthRegistry.REPORT_PAGE_TITLE)
                        && guide.contains(ProductTruthRegistry.SETTINGS_ABOUT_UPDATE)
                        && guide.contains("静默覆盖")
                        && guide.contains("系统安装页"));
        assertTrue("SelfExplainGuide must cover project rooms and jumping to original session",
                guide.contains(ProductTruthRegistry.TAB_ALL_ROOM)
                        && guide.contains(ProductTruthRegistry.TAB_PROJECT_ROOM)
                        && guide.contains("原会话"));
        assertTrue("SelfExplainGuide must cover cross-host history, model switch, replies, and attachments",
                guide.contains(ProductTruthRegistry.TAB_CODEX)
                        && guide.contains(ProductTruthRegistry.TAB_ANTIGRAVITY)
                        && guide.contains(ProductTruthRegistry.TAB_DSH)
                        && guide.contains(ProductTruthRegistry.TOP_SWITCH_HELPER)
                        && guide.contains(ProductTruthRegistry.REPLY_INBOX_TITLE)
                        && guide.contains(ProductTruthRegistry.PANE_BTN_ATTACH));

        // 离线新手引导也要覆盖电脑汇报、加密更新、项目群聊与正式回信
        String updateReply = SelfExplainGuide.tryBuildOfflineGuideReply("怎么检查更新？");
        assertNotNull(updateReply);
        assertTrue(updateReply.contains(ProductTruthRegistry.REPORT_PAGE_TITLE));
        assertTrue(updateReply.contains("静默覆盖"));
        assertTrue(updateReply.contains("系统安装页"));

        String roomReply = SelfExplainGuide.tryBuildOfflineGuideReply("项目群聊和原会话回信怎么用？");
        assertNotNull(roomReply);
        assertTrue(roomReply.contains(ProductTruthRegistry.TAB_PROJECT_ROOM));
        assertTrue(roomReply.contains(ProductTruthRegistry.REPLY_INBOX_TITLE));
        assertTrue(roomReply.contains(ProductTruthRegistry.PANE_BTN_ATTACH));

        // AiRouterClient 本机实时能力简报覆盖新版入口与双轨自更新
        String brief = AiRouterClient.buildDeviceCapabilitiesBrief(
                ConnectionStateEngine.evaluate(ConnectionStateEngine.RawInputs.builder().build()),
                false, false, false, true, "mlkit");
        assertTrue(brief.contains(ProductTruthRegistry.TAB_CODEX));
        assertTrue(brief.contains(ProductTruthRegistry.TAB_ANTIGRAVITY));
        assertTrue(brief.contains(ProductTruthRegistry.TAB_DSH));
        assertTrue(brief.contains(ProductTruthRegistry.REPLY_INBOX_TITLE));
        assertTrue(brief.contains(ProductTruthRegistry.REPORT_PAGE_TITLE));
        assertTrue(brief.contains("sm_shz_hub"));

        // FeatureActionCatalog 包含电脑汇报、项目群聊、检查更新与原会话回信
        assertFalse(FeatureActionCatalog.searchForDrawer("电脑汇报", 4).isEmpty());
        assertFalse(FeatureActionCatalog.searchForDrawer("项目群聊", 4).isEmpty());
        assertEquals(FeatureActionCatalog.ACTION_APP_UPDATE,
                FeatureActionCatalog.searchForDrawer("检查更新", 4).get(0).id);
        assertEquals(FeatureActionCatalog.ACTION_TURN_REPLIES,
                FeatureActionCatalog.searchForDrawer("原会话回信", 4).get(0).id);

        // CommandCoordinator 副屏运行真值保持同步
        String coordSrc = readRepoFile("app/src/main/java/io/github/shellmind/CommandCoordinator.java");
        assertTrue("inspect_capabilities must expose runtimeRequiresWifi=false",
                coordSrc.contains("bgObj.put(\"runtimeRequiresWifi\", false)"));
        assertTrue("inspect_capabilities must avoid NO_WIFI blocker when bgDisplayReady is true",
                coordSrc.contains("NONE_ALREADY_READY"));
        assertTrue("manage_shizuku_hub status must expose runtime_requires_wifi=false",
                coordSrc.contains("runtime_requires_wifi=false"));

        // 公开文档同步校验
        String readme = readRepoFile("README.md");
        assertTrue("README.md must stay synced with v4.2.7+ entries and capabilities",
                readme.contains(ProductTruthRegistry.SETTINGS_MODEL_KEY)
                        && readme.contains(ProductTruthRegistry.SETTINGS_MY_PC)
                        && readme.contains(ProductTruthRegistry.SETTINGS_BG_DISPLAY)
                        && readme.contains(ProductTruthRegistry.SETTINGS_PRIVACY_STEALTH)
                        && readme.contains(ProductTruthRegistry.PLUS_DESKTOP_FILES)
                        && readme.contains(ProductTruthRegistry.REPORT_PAGE_TITLE)
                        && readme.contains(ProductTruthRegistry.BTN_PROJECT_ROOM)
                        && readme.contains(ProductTruthRegistry.REPLY_INBOX_TITLE)
                        && readme.contains("静默覆盖")
                        && readme.contains("别传到网上")
                        && readme.contains("拔掉数据线"));

        String beginner = readRepoFile("docs/BEGINNER_GUIDE_ZH.md");
        assertTrue("BEGINNER_GUIDE_ZH.md must stay synced with v4.2.7+ entries and capabilities",
                beginner.contains(ProductTruthRegistry.SETTINGS_MODEL_KEY)
                        && beginner.contains(ProductTruthRegistry.SETTINGS_MY_PC)
                        && beginner.contains(ProductTruthRegistry.SETTINGS_BG_DISPLAY)
                        && beginner.contains(ProductTruthRegistry.SETTINGS_PRIVACY_STEALTH)
                        && beginner.contains(ProductTruthRegistry.SETTINGS_MORE)
                        && beginner.contains(ProductTruthRegistry.PLUS_DESKTOP_FILES)
                        && beginner.contains(ProductTruthRegistry.REPORT_PAGE_TITLE)
                        && beginner.contains(ProductTruthRegistry.BTN_PROJECT_ROOM)
                        && beginner.contains(ProductTruthRegistry.REPLY_INBOX_TITLE)
                        && beginner.contains("静默覆盖"));

        String aiSetup = readRepoFile("AI_SETUP.md");
        assertTrue("AI_SETUP.md must document E2EE dual-track self-update and bg display truth",
                aiSetup.contains("sm_shz_hub")
                        && aiSetup.contains("PackageInstaller")
                        && aiSetup.contains("拔掉数据线"));
    }

    @Test
    public void toolAuditActionHumanizersReturnCleanChineseWithoutEnglishBrackets() {
        String c1 = ProductTruthRegistry.humanizeControlAction("inspect_capabilities");
        assertFalse(c1.contains("inspect_capabilities"));
        assertFalse(c1.contains("["));

        String h1 = ProductTruthRegistry.humanizeHubAction("status");
        assertFalse(h1.contains("status"));
        assertFalse(h1.contains("["));
    }
}
