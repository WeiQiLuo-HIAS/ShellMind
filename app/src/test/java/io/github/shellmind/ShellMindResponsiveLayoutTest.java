package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

/**
 * Pure-JVM unit tests verifying:
 * 1. Zero fixed pixel height on text-bearing buttons/controls in MainActivity, OnboardingWizard,
 *    OverlayHudManager, and activity_main.xml (regression guard for narrow screens & 1.0x~1.5x font scales);
 * 2. UiLayoutInspector detection helpers (CLIPPED_Y / CLIPPED_X / ELLIPSIZED / PARENT_CLIPPED)
 *    and plain-language 6-tab inspection summary formatting.
 */
public class ShellMindResponsiveLayoutTest {

    @Test
    public void mainActivityHasNoFixedDpHeightInLayoutParamsAndFixesSelfCheckOrder() throws Exception {
        String src = readMainFile("java/io/github/shellmind/MainActivity.java");

        // 1. addFlexBtn must enforce baselineAligned(false), CENTER_VERTICAL, MATCH_PARENT height, and minHeight
        int flexStart = src.indexOf("private void addFlexBtn(");
        assertTrue("addFlexBtn must exist", flexStart >= 0);
        int flexEnd = src.indexOf("\n    }", flexStart);
        String flexBody = src.substring(flexStart, flexEnd);
        assertTrue("addFlexBtn must disable baseline alignment", flexBody.contains("row.setBaselineAligned(false)"));
        assertTrue("addFlexBtn must center-align children vertically", flexBody.contains("Gravity.CENTER_VERTICAL"));
        assertTrue("addFlexBtn must use MATCH_PARENT height inside WRAP_CONTENT row",
                flexBody.contains("ViewGroup.LayoutParams.MATCH_PARENT"));
        assertFalse("addFlexBtn must not hardcode dp(...) height in LayoutParams",
                Pattern.compile("LayoutParams\\s*\\([^;]*,\\s*dp\\(").matcher(flexBody).find());

        // 2. Across entire MainActivity.java and extracted UI controllers, no LinearLayout.LayoutParams may hardcode dp(...) as height
        List<String> layoutGuardFiles = Arrays.asList(
                "java/io/github/shellmind/MainActivity.java",
                "java/io/github/shellmind/WirelessPairingWizardDialog.java",
                "java/io/github/shellmind/PairConnectDialogController.java",
                "java/io/github/shellmind/AgentHostSwitcherDialog.java",
                "java/io/github/shellmind/ModelApiSettingsDialog.java",
                "java/io/github/shellmind/DesktopFilesBrowserDialog.java",
                "java/io/github/shellmind/MainDrawerController.java",
                "java/io/github/shellmind/UnifiedSessionDrawerController.java",
                "java/io/github/shellmind/PocketAndMemoryDialogController.java",
                "java/io/github/shellmind/NotificationAndScheduleDialogController.java",
                "java/io/github/shellmind/QuickScenesDialogController.java",
                "java/io/github/shellmind/EnhancedShareAndVisualController.java"
        );
        List<String> violations = new ArrayList<>();
        for (String rel : layoutGuardFiles) {
            String fSrc = readMainFile(rel);
            Matcher m = Pattern.compile("new\\s+LinearLayout\\.LayoutParams\\s*\\(([^;]+)\\)").matcher(fSrc);
            while (m.find()) {
                String args = m.group(1).replaceAll("\\s+", " ").trim();
                if (Pattern.compile("^[^,]+,\\s*(?:host\\.)?dp\\(").matcher(args).find()) {
                    violations.add(rel + ": " + args);
                }
            }
        }
        assertTrue("MainActivity and extracted UI controllers must not hardcode dp(...) height in LinearLayout.LayoutParams, found: " + violations,
                violations.isEmpty());

        // 3. Legacy doctor tab dead code removed & no verbose parenthetical export button copy
        assertFalse("Legacy unreachable renderDoctorTab should be removed",
                src.contains("private void renderDoctorTab()"));
        assertFalse("Verbose parenthetical export button label should be removed",
                src.contains("\"导出备份配置（不含密钥）\""));

        // 4. Attachment menu self-check must not switchTab("chat") before inspecting, and must run all-tabs summary
        int menuStart = src.indexOf("private void openAttachmentMenu()");
        assertTrue(menuStart >= 0);
        int menuEnd = src.indexOf("protected void onActivityResult(", menuStart);
        String menuBody = src.substring(menuStart, menuEnd);
        assertTrue("Self-check menu must invoke inspectAllTabsSummary",
                menuBody.contains("UiLayoutInspector.inspectAllTabsSummary("));
        assertFalse("Self-check menu must not dump raw JSON code block to user bubble",
                menuBody.contains("```json"));
        assertFalse("Self-check menu must not switchTab(\"chat\") before inspecting",
                Pattern.compile("which == 3\\)\\s*\\{\\s*switchTab\\(\"chat\"\\)").matcher(menuBody).find());
    }

    @Test
    public void onboardingWizardHasNoFixedHeightButtons() throws Exception {
        String src = readMainFile("java/io/github/shellmind/OnboardingWizard.java");

        assertTrue("keyBtnRow must disable baseline alignment",
                src.contains("keyBtnRow.setBaselineAligned(false)"));

        Matcher m = Pattern.compile("new\\s+LinearLayout\\.LayoutParams\\s*\\(([^;]+)\\)").matcher(src);
        List<String> violations = new ArrayList<>();
        while (m.find()) {
            String args = m.group(1).replaceAll("\\s+", " ").trim();
            if (Pattern.compile("^[^,]+,\\s*Math\\.round\\(").matcher(args).find()) {
                violations.add(args);
            }
        }
        assertTrue("OnboardingWizard.java must not hardcode Math.round(...*density) height, found: " + violations,
                violations.isEmpty());
    }

    @Test
    public void overlayHudManagerButtonsAreResponsive() throws Exception {
        String src = readMainFile("java/io/github/shellmind/OverlayHudManager.java");

        assertTrue("actionRow must disable baseline alignment",
                src.contains("actionRow.setBaselineAligned(false)"));
        assertTrue("makePillBtn must set minHeight for tall font scales",
                src.contains("b.setMinHeight(minH)"));

        // Only waveView (non-text waveform canvas) is allowed to pass dp(app, 22) as fixed height
        Matcher m = Pattern.compile("new\\s+LinearLayout\\.LayoutParams\\s*\\(([^;]+)\\)").matcher(src);
        List<String> violations = new ArrayList<>();
        while (m.find()) {
            String args = m.group(1).replaceAll("\\s+", " ").trim();
            if (args.contains("dp(app, 42), dp(app, 22)")) continue;
            if (args.contains("dp(app,")) {
                violations.add(args);
            }
        }
        assertTrue("OverlayHudManager text controls must not hardcode dp height/width, found: " + violations,
                violations.isEmpty());
    }

    @Test
    public void activityMainXmlUsesWrapContentAndBaselineAlignedFalseForTextBars() throws Exception {
        String xml = readMainFile("res/layout/activity_main.xml");

        assertTrue("topBar should set baselineAligned=false", xml.contains("android:id=\"@+id/topBar\"")
                && xml.contains("android:baselineAligned=\"false\""));

        // No Button / Spinner / TextView / EditText may declare a fixed non-zero dp layout_height
        Matcher block = Pattern.compile("<(Button|Spinner|TextView|EditText)\\b([^>]*)>", Pattern.DOTALL).matcher(xml);
        List<String> fixedWidgets = new ArrayList<>();
        while (block.find()) {
            String tag = block.group(1);
            String attrs = block.group(2);
            if (Pattern.compile("android:layout_height=\"\\d+(?:\\.\\d+)?dp\"").matcher(attrs).find()) {
                fixedWidgets.add(tag + ": " + attrs.replaceAll("\\s+", " ").trim());
            }
        }
        assertTrue("Text widgets in activity_main.xml must use wrap_content height, found: " + fixedWidgets,
                fixedWidgets.isEmpty());
    }

    @Test
    public void uiLayoutInspectorDetectsClippedYClippedXEllipsizedAndParentClipped() {
        // CLIPPED_Y: tolerance 2px
        assertFalse(UiLayoutInspector.isClippedY(60, 62));
        assertTrue(UiLayoutInspector.isClippedY(60, 63));
        assertTrue(UiLayoutInspector.isClippedY(48, 86));

        // CLIPPED_X: single-line non-ellipsized tolerance 4px
        assertFalse(UiLayoutInspector.isClippedX(120, 124f, 1, false));
        assertTrue(UiLayoutInspector.isClippedX(120, 125f, 1, false));
        assertFalse("Multi-line wrapped text should not trigger CLIPPED_X",
                UiLayoutInspector.isClippedX(120, 240f, 2, false));
        assertFalse("Explicitly ellipsized text is handled by ELLIPSIZED instead of CLIPPED_X",
                UiLayoutInspector.isClippedX(120, 240f, 1, true));

        // ELLIPSIZED: catches truncated buttons while allowing explicitly permitted controls (e.g., Spinner)
        assertEquals(0, UiLayoutInspector.countEllipsizedChars(new int[]{0, 0}));
        assertEquals(4, UiLayoutInspector.countEllipsizedChars(new int[]{0, 4}));
        assertTrue("Disallowed ellipsis must be flagged",
                UiLayoutInspector.isEllipsized(new int[]{3}, false));
        assertFalse("Explicitly allowed ellipsis (e.g., top bar Spinner) must not false-alarm",
                UiLayoutInspector.isEllipsized(new int[]{5}, true));
        assertFalse("Zero ellipsis count must pass",
                UiLayoutInspector.isEllipsized(new int[]{0, 0}, false));

        // PARENT_CLIPPED: flags overflow > 3px on non-scrolling axes, avoids false-alarms on scrollable axes
        assertEquals(14, UiLayoutInspector.computeParentOverflowPx(0, 114, 0, 100));
        assertEquals(8, UiLayoutInspector.computeParentOverflowPx(-8, 80, 0, 100));
        assertTrue(UiLayoutInspector.isParentClipped(0, 14, true, true));
        assertFalse("Vertical scroll axis disabled inside ScrollView should not false-alarm",
                UiLayoutInspector.isParentClipped(0, 400, true, false));
        assertFalse("Tolerance of 3px should not false-alarm",
                UiLayoutInspector.isParentClipped(3, 3, true, true));

        // Scrollable container class name heuristics
        assertTrue(UiLayoutInspector.isVerticalScrollableClassName("ScrollView"));
        assertTrue(UiLayoutInspector.isVerticalScrollableClassName("NestedScrollView"));
        assertTrue(UiLayoutInspector.isVerticalScrollableClassName("RecyclerView"));
        assertFalse("HorizontalScrollView scrolls horizontally, not vertically",
                UiLayoutInspector.isVerticalScrollableClassName("HorizontalScrollView"));
        assertTrue(UiLayoutInspector.isHorizontalScrollableClassName("HorizontalScrollView"));
    }

    @Test
    public void uiLayoutInspectorFormatsPlainLanguageAllTabsSummaryWithoutJsonWall() throws Exception {
        // Case 1: all 6 tabs clean
        List<UiLayoutInspector.TabReport> cleanReports = Arrays.asList(
                makeTabReport("chat", "💬 AI 对话", 18, new JSONArray()),
                makeTabReport("exo", "🖥 电脑联动", 22, new JSONArray()),
                makeTabReport("console", "🎛 快捷操作", 25, new JSONArray()),
                makeTabReport("assets", "🗂 能力清单", 19, new JSONArray()),
                makeTabReport("memory", "📒 备忘习惯", 16, new JSONArray()),
                makeTabReport("doctor", "🩺 体检授权", 42, new JSONArray())
        );
        String cleanSummary = UiLayoutInspector.formatAllTabsSummary(cleanReports);
        assertTrue(cleanSummary.contains("已检查全部 6 个页面"));
        assertTrue(cleanSummary.contains("142 个文字控件"));
        assertTrue(cleanSummary.contains("全部显示正常"));
        assertFalse("User-facing summary must not contain raw JSON braces",
                cleanSummary.contains("{") || cleanSummary.contains("}"));

        // Case 2: issues found in one tab
        JSONArray docIssues = new JSONArray();
        docIssues.put(new JSONObject()
                .put("type", "CLIPPED_Y")
                .put("text", "📤 导出配置备份")
                .put("availPx", 72)
                .put("neededPx", 98));
        docIssues.put(new JSONObject()
                .put("type", "ELLIPSIZED")
                .put("text", "输入法面板")
                .put("availPx", 110)
                .put("neededPx", 140));
        docIssues.put(new JSONObject()
                .put("type", "PARENT_CLIPPED")
                .put("text", "悬浮球")
                .put("availPx", 90)
                .put("neededPx", 104));

        List<UiLayoutInspector.TabReport> mixedReports = Arrays.asList(
                makeTabReport("chat", "💬 AI 对话", 18, new JSONArray()),
                makeTabReport("doctor", "🩺 体检授权", 42, docIssues)
        );
        String issueSummary = UiLayoutInspector.formatAllTabsSummary(mixedReports);
        assertTrue(issueSummary.contains("【🩺 体检授权】"));
        assertTrue(issueSummary.contains("高度不够，文字纵向被截断"));
        assertTrue(issueSummary.contains("文字显示不全，被省略号截断"));
        assertTrue(issueSummary.contains("超出外框边界，被遮挡裁切"));
        assertTrue(issueSummary.contains("其余 1 个页面显示正常"));
        assertFalse("User-facing summary must not leak internal enum codes",
                issueSummary.contains("CLIPPED_Y") || issueSummary.contains("ELLIPSIZED") || issueSummary.contains("PARENT_CLIPPED"));
    }

    private static UiLayoutInspector.TabReport makeTabReport(String id, String title, int checked, JSONArray issues) throws Exception {
        JSONObject obj = new JSONObject()
                .put("checkedViews", checked)
                .put("clippedCount", issues.length())
                .put("issues", issues);
        return new UiLayoutInspector.TabReport(id, title, obj);
    }

    private static String readMainFile(String relPathUnderSrcMain) throws Exception {
        File direct = new File("src/main/" + relPathUnderSrcMain);
        File nested = new File("app/src/main/" + relPathUnderSrcMain);
        File target = direct.exists() ? direct : nested;
        assertTrue("Expected file to exist: " + target.getAbsolutePath(), target.exists());
        return new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
    }
}
