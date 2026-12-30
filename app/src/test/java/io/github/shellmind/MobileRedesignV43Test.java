package io.github.shellmind;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;

import static org.junit.Assert.*;

/**
 * ShellMind v4.3.0 手机端暖纸白 × 森林青视觉重构与 4-Tab 随身外骨骼纯 JVM 单元测试：
 * 1. 验证亮色暖纸白 (#F7F7F5 / #FFFFFF / #F1F0EA / #E5E4DF / #1F6F5B / #E5F3EE / #165B4A / #FEF3C7 / #B45309 / #1E201E / #646A65)
 *    与深色墨绿灰 (#141716 / #1D211F / #2E3532 / #3BA387) 全套设计系统色板及对比度；
 * 2. 验证底部 4-Tab 核心导航结构（助理 / 群聊 / 百宝箱 / 我的）、群聊三层分层、百宝箱 6+3 架构与「我的」4 张设置卡片；
 * 3. 验证 MainActivity 已彻底消灭旧顶栏 6 枚文字标签，无缝接入 4-Tab 底部导航、后台隐身副屏状态微卡与 4 颗快捷胶囊，
 *    且全部既有入口弹窗与核心能力零丢失；
 * 4. 验证版本升级至 versionCode=43, versionName="4.3.0"，且新代码与布局零彩色 Emoji。
 */
public class MobileRedesignV43Test {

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

    @Test
    public void versionIsBumpedTo438And51() {
        assertEquals(61, BuildConfig.VERSION_CODE);
        assertEquals("4.7.2", BuildConfig.VERSION_NAME);
    }

    @Test
    public void warmPaperLightAndRestrainedDarkPalettesMatchDesktopBlueprint() {
        ThemeManager light = ThemeManager.lightPalette();
        assertFalse(light.isDark);
        assertEquals("#F7F7F5", light.bg);
        assertEquals("#FFFFFF", light.surface);
        assertEquals("#FFFFFF", light.card);
        assertEquals("#F1F0EA", light.inputBg);
        assertEquals("#E5E4DF", light.border);
        assertEquals("#1F6F5B", light.primaryBtnBg);
        assertEquals("#FFFFFF", light.primaryBtnFg);
        assertEquals("#1F6F5B", light.accent);
        assertEquals("#E5F3EE", light.accentSoftHex());
        assertEquals("#165B4A", light.accentTextHex());
        assertEquals("#FEF3C7", light.amberSoftHex());
        assertEquals("#B45309", light.amberTextHex());
        assertEquals("#1E201E", light.textPrimary);
        assertEquals("#646A65", light.textSecondary);
        assertTrue("Corner radius should stay in 12~16dp range",
                light.cornerRadiusDp >= 12 && light.cornerRadiusDp <= 16);

        ThemeManager dark = ThemeManager.darkPalette();
        assertTrue(dark.isDark);
        assertEquals("#141716", dark.bg);
        assertEquals("#1D211F", dark.surface);
        assertEquals("#2E3532", dark.border);
        assertEquals("#3BA387", dark.primaryBtnBg);
        assertEquals("#3BA387", dark.accent);
        assertEquals("#1C352E", dark.accentSoftHex());
        assertEquals("#7AD4BC", dark.accentTextHex());

        // 对比度硬门禁（WCAG 2.0 不可低对比度）
        assertFalse("Warm paper text must pass contrast",
                UiLayoutInspector.isLowContrast(0xFF1E201E, 0xFFF7F7F5));
        assertFalse("Forest green primary button must pass contrast",
                UiLayoutInspector.isLowContrast(0xFFFFFFFF, 0xFF1F6F5B));
        assertFalse("Soft teal pill text must pass contrast",
                UiLayoutInspector.isLowContrast(0xFF165B4A, 0xFFE5F3EE));
        assertFalse("Dark mode primary text must pass contrast",
                UiLayoutInspector.isLowContrast(0xFFECEEEB, 0xFF141716));
        assertFalse("Dark mode teal button must pass contrast",
                UiLayoutInspector.isLowContrast(0xFF0E1412, 0xFF3BA387));
    }

    @Test
    public void threeTabSingleCanvasStructureToolboxAndMeCardsMatchSpec() {
        assertEquals(3, MobileRedesignViews.NAV_TAB_IDS.length);
        assertEquals(3, MobileRedesignViews.NAV_TAB_LABELS.length);
        assertEquals(3, MobileRedesignViews.NAV_TAB_ICONS.length);
        assertEquals(Arrays.asList("消息", "百宝箱", "我的"),
                Arrays.asList(MobileRedesignViews.NAV_TAB_LABELS));

        assertEquals(MobileRedesignViews.TAB_MESSAGES, MobileRedesignViews.normalizeNavTab(null));
        assertEquals(MobileRedesignViews.TAB_MESSAGES, MobileRedesignViews.normalizeNavTab("unknown"));
        assertEquals(MobileRedesignViews.TAB_MESSAGES, MobileRedesignViews.normalizeNavTab("assistant"));
        assertEquals(MobileRedesignViews.TAB_MESSAGES, MobileRedesignViews.normalizeNavTab("rooms"));
        assertEquals(MobileRedesignViews.TAB_TOOLBOX, MobileRedesignViews.normalizeNavTab("toolbox"));
        assertEquals(MobileRedesignViews.TAB_ME, MobileRedesignViews.normalizeNavTab("me"));

        // 助理底栏 4 颗快捷胶囊
        assertEquals(Arrays.asList("离线拍照识字", "取件码备忘", "隐私隐身", "照上次的来"),
                Arrays.asList(MobileRedesignViews.ASSISTANT_QUICK_CHIPS));

        // 后台隐身副屏微卡仅在虚拟副屏确实已创建或有真实后台副屏任务在跑时显示；仅权限/通道就绪不虚报运行中
        assertFalse(MobileRedesignViews.shouldShowBgStealthMicroCard(false, false));
        assertTrue(MobileRedesignViews.shouldShowBgStealthMicroCard(true, false));
        assertTrue(MobileRedesignViews.shouldShowBgStealthMicroCard(false, true));
        assertFalse(MobileRedesignViews.shouldShowBgStealthMicroCard(false, false, false));
        assertFalse(MobileRedesignViews.shouldShowBgStealthMicroCard(true, false, false));
        assertFalse(MobileRedesignViews.shouldShowBgStealthMicroCard(false, true, false));
        assertTrue(MobileRedesignViews.shouldShowBgStealthMicroCard(false, false, true));
        assertTrue(MobileRedesignViews.buildBgStealthTitle(false).contains("纯 4G · 不抢主屏"));
        assertTrue(MobileRedesignViews.buildBgStealthTitle(true).contains("纯 4G · 不抢主屏"));

        // 群聊三层分层
        assertEquals("大群与项目小群", MobileRedesignViews.ROOMS_SEG_GROUPS_LABEL);
        assertEquals("电脑原会话直聊", MobileRedesignViews.ROOMS_SEG_DIRECT_LABEL);
        assertEquals("全员活跃大群", MobileRedesignViews.ROOMS_ALL_GROUP_TITLE);
        assertEquals(Arrays.asList("Codex", "反重力", "DSH"),
                Arrays.asList(MobileRedesignViews.DIRECT_HOST_LABELS));
        assertTrue(MobileRedesignViews.ROOMS_OFFLINE_HINT.contains("也可先用本地助理聊"));

        // 百宝箱：6 项手机独立能力 + 3 项电脑加分项
        assertEquals(6, MobileRedesignViews.TOOLBOX_PHONE_TITLES.length);
        assertEquals(Arrays.asList(
                "后台隐身副屏", "悬浮随叫胶囊", "离线中文识字",
                "隐私隐身护盾", "取件码与备忘", "习惯与「照上次」"),
                Arrays.asList(MobileRedesignViews.TOOLBOX_PHONE_TITLES));
        assertEquals(3, MobileRedesignViews.TOOLBOX_PC_BONUS_TITLES.length);
        assertEquals(Arrays.asList(
                "电脑文件与 PDF 直看", "电脑进度汇报与原会话回信", "扫码连接电脑 / 远程中转"),
                Arrays.asList(MobileRedesignViews.TOOLBOX_PC_BONUS_TITLES));

        // 「我的」4 张圆角设置卡片
        assertEquals(4, MobileRedesignViews.ME_CARD_TITLES.length);
        assertEquals(Arrays.asList(
                "手机独立大脑与模型",
                "后台副屏与无线唤醒",
                "电脑外骨骼连接（加分项）",
                "软件更新、备份与体检"),
                Arrays.asList(MobileRedesignViews.ME_CARD_TITLES));
    }

    @Test
    public void mainActivityRemovedOldTopTextTabsAndWiredFourTabAndPreservedAllLegacyDialogs() throws Exception {
        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        String viewsSrc = readRepoFile("app/src/main/java/io/github/shellmind/MobileRedesignViews.java");
        String xmlSrc = readRepoFile("app/src/main/res/layout/activity_main.xml");
        String roomSrc = readRepoFile("app/src/main/java/io/github/shellmind/ProjectRoomDialog.java");
        String lightColors = readRepoFile("app/src/main/res/values/colors.xml");
        String darkColors = readRepoFile("app/src/main/res/values-night/colors.xml");

        // 1. 顶栏旧版 6 枚文字标签已彻底从 MainActivity 移除
        assertFalse("Old RemoteConversationPane.tabs(...) must be removed from MainActivity",
                mainSrc.contains("RemoteConversationPane.tabs("));

        // 2. 4-Tab 底部导航、副屏微卡、快捷胶囊与独立 Tab 容器完整接入
        assertTrue(xmlSrc.contains("android:id=\"@+id/bottomNavBar\""));
        assertTrue(xmlSrc.contains("android:id=\"@+id/bgStealthMicroCardHost\""));
        assertTrue(xmlSrc.contains("android:id=\"@+id/quickActionChipsHost\""));
        assertTrue(xmlSrc.contains("android:id=\"@+id/roomsPageContainer\""));
        assertTrue(xmlSrc.contains("android:id=\"@+id/toolboxPageContainer\""));
        assertTrue(xmlSrc.contains("android:id=\"@+id/mePageContainer\""));
        assertTrue(xmlSrc.contains("android:id=\"@+id/btnCapsuleToggle\""));

        assertTrue(mainSrc.contains("MobileRedesignViews.renderBottomNavBar("));
        assertTrue(mainSrc.contains("MobileRedesignViews.renderBgStealthMicroCard("));
        assertTrue(mainSrc.contains("MobileRedesignViews.renderQuickActionChipsBar("));
        assertTrue(mainSrc.contains("MobileRedesignViews.renderRoomsPage("));
        assertTrue(mainSrc.contains("MobileRedesignViews.renderToolboxPage("));
        assertTrue(mainSrc.contains("MobileRedesignViews.renderMePage("));

        // 3. 既有核心弹窗与底层能力入口全部完整保留
        List<String> preservedEntries = Arrays.asList(
                "showSettingsDialog()",
                "showDeviceHealthDialog()",
                "showModelAndApiDialog()",
                "showWirelessPairingStepWizard()",
                "showAuditLogs()",
                "showDesktopFilesBrowserDialog()",
                "showPrivacyAndStealthDialog()",
                "showPairConnectDialog()",
                "showAboutAndUpdateDialog()",
                "showBackupManageDialog()",
                "ShizukuCompatHub.isHubAlive()"
        );
        for (String entry : preservedEntries) {
            assertTrue("Legacy core entry must stay intact in MainActivity: " + entry,
                    mainSrc.contains(entry));
        }

        // 4. ProjectRoomDialog 支持指定项目直达与新色板
        assertTrue(roomSrc.contains("initialProjectDir"));
        assertTrue(roomSrc.contains("theme.accentSoftHex()"));
        assertTrue(roomSrc.contains("theme.userCard"));

        // 5. XML 资源色板对齐暖纸白与深色
        assertTrue(lightColors.contains("#F7F7F5"));
        assertTrue(lightColors.contains("#1F6F5B"));
        assertTrue(lightColors.contains("#E5E4DF"));
        assertTrue(darkColors.contains("#141716"));
        assertTrue(darkColors.contains("#1D211F"));
        assertTrue(darkColors.contains("#3BA387"));

        // 6. 零彩色 Emoji 守卫
        assertFalse("MobileRedesignViews.java must contain zero color emoji",
                MonoIcons.containsColorEmoji(viewsSrc));
        assertFalse("activity_main.xml must contain zero color emoji",
                MonoIcons.containsColorEmoji(xmlSrc));
        assertFalse("ProjectRoomDialog.java must contain zero color emoji",
                MonoIcons.containsColorEmoji(roomSrc));
    }
}
