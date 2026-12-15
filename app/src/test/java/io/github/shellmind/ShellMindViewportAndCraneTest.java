package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * Pure-JVM unit tests covering:
 * 1. ScreenLayoutSpec metric-driven derivation from live window pixels, density, fontScale & measured char width
 *    (zero hardcoded device breakpoints): Huawei MatePad 1.0x vs 1.35x, MatePad Pro 1.3x, cover/split screens,
 *    standard phone, custom bold typeface width, preference overrides & bucket stability;
 * 2. WorkspaceLayoutConfig Chinese alias normalization, mount/unmount/reorder/sideModule/reset, JSON round-trip, and non-empty guard;
 * 3. AiRouterClient configure_workspace tool schema + CommandCoordinator.executeConfigureWorkspace execution & callback;
 * 4. Manifest Huawei/HarmonyOS multi-window & keyboard configChanges, TextPaint.measureText wiring, and crane animator guards.
 */
public class ShellMindViewportAndCraneTest {

    @Test
    public void screenLayoutSpecDerivesDirectlyFromWindowMetricsAndMeasuredCharWidth() {
        // 1. Huawei MatePad 10.4 / 11.5 landscape (800x480dp @ density 2.5 -> 2000x1200px, 1.0x font -> 35px char)
        ScreenLayoutSpec matePad1x = ScreenLayoutSpec.computeFromMetrics(
                2000, 1200, 2.5f, 1.0f, 35.0f, ScreenLayoutSpec.PREF_AUTO);
        assertEquals(800, matePad1x.widthDp);
        assertEquals(480, matePad1x.heightDp);
        assertEquals(14.0f, matePad1x.charDp, 0.01f);
        assertTrue("MatePad 800x480dp @ 1.0x must enter dual-pane automatically", matePad1x.dualPane);
        assertEquals(ScreenLayoutSpec.MODE_DUAL_PANE, matePad1x.mode);
        assertEquals(6, matePad1x.tabCols);
        assertEquals(1, matePad1x.cardCols);
        assertFalse("MatePad 800x480dp @ 1.0x should keep standard top bar", matePad1x.compactTopBar);
        assertEquals(0, matePad1x.chatMaxWidthDp);
        assertEquals(0.46f, matePad1x.leftPaneWeight, 0.001f);
        assertEquals(0.54f, matePad1x.rightPaneWeight, 0.001f);
        assertTrue(matePad1x.supportsDualPaneToggle());

        // 2. Same 800x480dp MatePad when user enlarges system font to 1.35x (charDp = 18.9dp -> needs 961.4dp)
        ScreenLayoutSpec matePad135x = ScreenLayoutSpec.computeFromMetrics(
                2000, 1200, 2.5f, 1.35f, 47.25f, ScreenLayoutSpec.PREF_AUTO);
        assertEquals(18.9f, matePad135x.charDp, 0.01f);
        assertFalse("Same 800x480dp tablet @ 1.35x font must gracefully fall back to single-pane",
                matePad135x.dualPane);
        assertEquals(3, matePad135x.tabCols);
        assertEquals(1, matePad135x.cardCols);
        assertTrue("Tall 2-row tabs + large font on 480dp height should activate compact top bar",
                matePad135x.compactTopBar);

        // Even at fontScale 1.0x, a wider real-device bold typeface (charDp = 16.5dp) must also drive fallback
        ScreenLayoutSpec matePadWideBoldFont = ScreenLayoutSpec.computeFromMetrics(
                1600, 960, 2.0f, 1.0f, 33.0f, ScreenLayoutSpec.PREF_AUTO);
        assertEquals(16.5f, matePadWideBoldFont.charDp, 0.01f);
        assertFalse("Wider measured glyph width alone must fall back to single pane without squeezing",
                matePadWideBoldFont.dualPane);

        // 3. Huawei MatePad Pro 1066x700dp @ 1.3x large font (charDp = 18.2dp -> needs 929.2x480.8dp)
        ScreenLayoutSpec matePadPro13x = ScreenLayoutSpec.computeFromMetrics(
                2665, 1750, 2.5f, 1.3f, 45.5f, ScreenLayoutSpec.PREF_AUTO);
        assertEquals(1066, matePadPro13x.widthDp);
        assertEquals(700, matePadPro13x.heightDp);
        assertEquals(18.2f, matePadPro13x.charDp, 0.01f);
        assertTrue("MatePad Pro 1066x700dp @ 1.3x font must remain dual-pane", matePadPro13x.dualPane);
        assertEquals(ScreenLayoutSpec.MODE_DUAL_PANE, matePadPro13x.mode);
        assertEquals(6, matePadPro13x.tabCols);
        assertFalse(matePadPro13x.compactTopBar);

        // 4. Rear cover screen (280x420dp) & top-bottom split screen (390x380dp) -> compact top bar
        ScreenLayoutSpec cover = ScreenLayoutSpec.compute(280, 420, 1.0f, ScreenLayoutSpec.PREF_AUTO);
        assertEquals(ScreenLayoutSpec.MODE_COMPACT, cover.mode);
        assertEquals(2, cover.tabCols);
        assertEquals(1, cover.cardCols);
        assertFalse(cover.dualPane);
        assertTrue(cover.compactTopBar);
        assertTrue("280dp < 23*14dp should flag narrowWidth", cover.narrowWidth);
        assertEquals(0, cover.chatMaxWidthDp);

        ScreenLayoutSpec ultraNarrow = ScreenLayoutSpec.compute(200, 360, 1.0f, ScreenLayoutSpec.PREF_AUTO);
        assertEquals(1, ultraNarrow.tabCols);
        assertTrue(ultraNarrow.compactTopBar);
        assertTrue(ultraNarrow.narrowWidth);

        ScreenLayoutSpec split = ScreenLayoutSpec.compute(390, 380, 1.0f, ScreenLayoutSpec.PREF_AUTO);
        assertEquals(ScreenLayoutSpec.MODE_COMPACT, split.mode);
        assertEquals(3, split.tabCols);
        assertEquals(1, split.cardCols);
        assertFalse(split.dualPane);
        assertTrue("390x380dp split screen chrome ratio > 28% must enable compactTopBar", split.compactTopBar);
        assertFalse("390dp width is not ultra-narrow", split.narrowWidth);

        // 5. Standard phone (390x844dp @ 1.0x) -> 3-col tabs, single-pane, 1-col cards, standard top bar
        ScreenLayoutSpec phone = ScreenLayoutSpec.compute(390, 844, 1.0f, ScreenLayoutSpec.PREF_AUTO);
        assertEquals(ScreenLayoutSpec.MODE_STANDARD, phone.mode);
        assertEquals(3, phone.tabCols);
        assertEquals(1, phone.cardCols);
        assertFalse(phone.dualPane);
        assertFalse(phone.compactTopBar);
        assertFalse(phone.narrowWidth);
        assertEquals(0, phone.chatMaxWidthDp);
        assertFalse(phone.supportsDualPaneToggle());

        // 6. Portrait tablet (720x1024dp @ 1.0x), wide landscape tablet (1360x840dp), overrides & bucket stability
        ScreenLayoutSpec tabPortrait = ScreenLayoutSpec.compute(720, 1024, 1.0f, ScreenLayoutSpec.PREF_AUTO);
        assertEquals(ScreenLayoutSpec.MODE_WIDE_GRID, tabPortrait.mode);
        assertEquals(6, tabPortrait.tabCols);
        assertEquals(2, tabPortrait.cardCols);
        assertFalse(tabPortrait.dualPane);
        assertFalse(tabPortrait.compactTopBar);
        assertEquals(672, tabPortrait.chatMaxWidthDp);
        assertTrue(tabPortrait.supportsDualPaneToggle());

        ScreenLayoutSpec forcedDualOnPortraitTablet = tabPortrait.withDualPanePref(ScreenLayoutSpec.PREF_DUAL);
        assertTrue("dualPanePref=dual should activate dual pane on 720x1024dp @ 1.0x",
                forcedDualOnPortraitTablet.dualPane);
        assertEquals(ScreenLayoutSpec.MODE_DUAL_PANE, forcedDualOnPortraitTablet.mode);
        assertEquals(1, forcedDualOnPortraitTablet.cardCols);

        ScreenLayoutSpec wideTab = ScreenLayoutSpec.compute(1360, 840, 1.0f, ScreenLayoutSpec.PREF_AUTO);
        assertTrue(wideTab.dualPane);
        assertEquals(2, wideTab.cardCols);

        ScreenLayoutSpec forcedSingle = ScreenLayoutSpec.compute(1180, 760, 1.0f, ScreenLayoutSpec.PREF_SINGLE);
        assertFalse("dualPanePref=single must force single pane on landscape tablet", forcedSingle.dualPane);
        assertEquals(ScreenLayoutSpec.MODE_WIDE_GRID, forcedSingle.mode);
        assertEquals(3, forcedSingle.cardCols);
        assertEquals(672, forcedSingle.chatMaxWidthDp);

        ScreenLayoutSpec forcedDualOnPhone = phone.withDualPanePref(ScreenLayoutSpec.PREF_DUAL);
        assertFalse("dualPanePref=dual must stay single pane on phone", forcedDualOnPhone.dualPane);

        // equalsBucket ignores tiny pixel jitter within the same derived layout structure
        ScreenLayoutSpec phoneJitter = ScreenLayoutSpec.compute(392, 838, 1.0f, ScreenLayoutSpec.PREF_AUTO);
        assertTrue("Minor pixel change within same bucket must keep equalsBucket true",
                phone.equalsBucket(phoneJitter));
        assertFalse("Crossing into compactTopBar must change bucket", phone.equalsBucket(split));
        assertFalse("Changing dualPanePref must change bucket", matePad1x.equalsBucket(
                matePad1x.withDualPanePref(ScreenLayoutSpec.PREF_SINGLE)));
        assertFalse("Null comparison must return false", phone.equalsBucket(null));

        // JSON export exposes real measured metrics
        JSONObject json = matePad1x.toJson();
        assertEquals(2000, json.optInt("windowWidthPx"));
        assertEquals(1200, json.optInt("windowHeightPx"));
        assertEquals(14.0, json.optDouble("charDp"), 0.01);
        assertTrue(json.optBoolean("dualPane"));
    }

    @Test
    public void workspaceLayoutConfigHandlesAliasesMutationsJsonRoundTripAndNonEmptyGuard() {
        // Chinese & legacy alias normalization
        assertEquals(WorkspaceLayoutConfig.MOD_EXO, WorkspaceLayoutConfig.normalizeModuleId("电脑联动"));
        assertEquals(WorkspaceLayoutConfig.MOD_EXO, WorkspaceLayoutConfig.normalizeModuleId("tab_exo"));
        assertEquals(WorkspaceLayoutConfig.MOD_CONSOLE, WorkspaceLayoutConfig.normalizeModuleId("快捷操作"));
        assertEquals(WorkspaceLayoutConfig.MOD_CONSOLE, WorkspaceLayoutConfig.normalizeModuleId("快捷开关"));
        assertEquals(WorkspaceLayoutConfig.MOD_APPS, WorkspaceLayoutConfig.normalizeModuleId("能力清单"));
        assertEquals(WorkspaceLayoutConfig.MOD_APPS, WorkspaceLayoutConfig.normalizeModuleId("应用直达"));
        assertEquals(WorkspaceLayoutConfig.MOD_APPS, WorkspaceLayoutConfig.normalizeModuleId("assets"));
        assertEquals(WorkspaceLayoutConfig.MOD_MEMORY, WorkspaceLayoutConfig.normalizeModuleId("备忘"));
        assertEquals(WorkspaceLayoutConfig.MOD_DOCTOR, WorkspaceLayoutConfig.normalizeModuleId("体检"));
        assertNull(WorkspaceLayoutConfig.normalizeModuleId("不存在的模块"));

        // Mapping to MainActivity tab IDs preserves backward compatibility with "assets"
        assertEquals("assets", WorkspaceLayoutConfig.toMainTabId("apps"));
        assertEquals(WorkspaceLayoutConfig.MOD_APPS, WorkspaceLayoutConfig.fromMainTabId("assets"));
        assertNull(WorkspaceLayoutConfig.fromMainTabId("chat"));

        // Default order & mutations
        WorkspaceLayoutConfig cfg = WorkspaceLayoutConfig.defaults();
        assertEquals(Arrays.asList("exo", "console", "apps", "memory", "doctor"), cfg.getModuleOrder());
        assertTrue(cfg.getHiddenModules().isEmpty());
        assertEquals("console", cfg.getSideModule());
        assertEquals("auto", cfg.getDualPanePref());
        assertTrue(cfg.isCraneAnimEnabled());

        // Reorder + unmount + mount at position 0 + setSideModule
        assertTrue(cfg.reorderModules(Arrays.asList("应用直达", "快捷操作")));
        assertEquals("apps", cfg.getModuleOrder().get(0));
        assertEquals("console", cfg.getModuleOrder().get(1));
        assertEquals(5, cfg.getModuleOrder().size());

        assertTrue(cfg.unmountModule("备忘"));
        assertTrue(cfg.getHiddenModules().contains("memory"));
        assertFalse(cfg.isModuleVisible("memory"));

        // Setting a hidden module as sideModule auto-mounts it back
        assertTrue(cfg.setSideModule("备忘习惯"));
        assertTrue(cfg.isModuleVisible("memory"));
        assertEquals("memory", cfg.getSideModule());

        assertTrue(cfg.mountModule("体检", 0));
        assertEquals("doctor", cfg.getModuleOrder().get(0));

        assertTrue(cfg.setDualPanePref("双栏"));
        assertEquals("dual", cfg.getDualPanePref());

        // JSON persistence round-trip
        String serialized = cfg.toJsonString();
        WorkspaceLayoutConfig restored = WorkspaceLayoutConfig.fromJson(serialized);
        assertEquals(cfg.getModuleOrder(), restored.getModuleOrder());
        assertEquals(cfg.getHiddenModules(), restored.getHiddenModules());
        assertEquals(cfg.getSideModule(), restored.getSideModule());
        assertEquals(cfg.getDualPanePref(), restored.getDualPanePref());
        assertEquals(cfg.isCraneAnimEnabled(), restored.isCraneAnimEnabled());

        // Guard: cannot unmount every single module (must keep at least 1 visible)
        WorkspaceLayoutConfig guardCfg = WorkspaceLayoutConfig.defaults();
        assertTrue(guardCfg.unmountModule("exo"));
        assertTrue(guardCfg.unmountModule("console"));
        assertTrue(guardCfg.unmountModule("apps"));
        assertTrue(guardCfg.unmountModule("memory"));
        assertEquals(1, guardCfg.getVisibleModules().size());
        assertEquals("doctor", guardCfg.getVisibleModules().get(0));
        assertEquals("doctor", guardCfg.getSideModule());
        assertFalse("Last remaining module must not be unmounted", guardCfg.unmountModule("doctor"));
        assertEquals(1, guardCfg.getVisibleModules().size());

        // Malformed / all-hidden JSON fallback guard
        WorkspaceLayoutConfig fromAllHidden = WorkspaceLayoutConfig.fromJson(
                "{\"moduleOrder\":[\"exo\",\"console\",\"apps\",\"memory\",\"doctor\"],"
                        + "\"hiddenModules\":[\"exo\",\"console\",\"apps\",\"memory\",\"doctor\"],"
                        + "\"sideModule\":\"apps\"}");
        assertFalse("Parsed config must keep at least 1 visible module", fromAllHidden.getVisibleModules().isEmpty());
        assertTrue(fromAllHidden.isModuleVisible(fromAllHidden.getSideModule()));

        // Reset restores defaults
        guardCfg.reset();
        assertEquals(Arrays.asList("exo", "console", "apps", "memory", "doctor"), guardCfg.getModuleOrder());
        assertTrue(guardCfg.getHiddenModules().isEmpty());
        assertEquals("console", guardCfg.getSideModule());
        assertEquals("auto", guardCfg.getDualPanePref());
    }

    @Test
    public void aiRouterExposesConfigureWorkspaceAndCoordinatorExecutesLive() throws Exception {
        JSONArray tools = AiRouterClient.buildToolDeclarations(null, false, "");
        JSONObject found = null;
        for (int i = 0; i < tools.length(); i++) {
            JSONObject item = tools.optJSONObject(i);
            if (item != null && "configure_workspace".equals(item.optString("name"))) {
                found = item;
                break;
            }
        }
        assertNotNull("AiRouterClient tool declarations must include configure_workspace", found);
        JSONObject props = found.getJSONObject("parameters").getJSONObject("properties");
        assertTrue(props.has("action"));
        assertTrue(props.has("module"));
        assertTrue(props.has("modules"));
        assertTrue(props.has("position"));
        assertTrue(props.has("layout"));

        // Verify CommandCoordinator.executeConfigureWorkspace invokes UiSink callback & preserves real metrics
        AtomicReference<WorkspaceLayoutConfig> capturedCfg = new AtomicReference<>();
        AtomicReference<String> capturedHighlight = new AtomicReference<>();
        CommandCoordinator.UiSink fakeSink = new CommandCoordinator.UiSink() {
            @Override public void onUserTurn(String text) {}
            @Override public void onFastReflexHit(FastNluEngine.FastResult result) {}
            @Override public void onSystemNote(String note) {}
            @Override public void onThought(String thought) {}
            @Override public void onAssistantMessage(String markdown, String modelTag) {}
            @Override public void onToolAudit(boolean approved, String title, String detail) {}
            @Override public void onThemeUpdated() {}
            @Override public void onConfigUpdated() {}
            @Override public boolean requestHighRiskApproval(String purpose, String cmd, String expectedChange) { return false; }
            @Override public void onBusyStateChanged(boolean busy) {}
            @Override public void onWorkspaceLayoutUpdated(WorkspaceLayoutConfig cfg, String highlightModuleId, String actionNote) {
                capturedCfg.set(cfg);
                capturedHighlight.set(highlightModuleId);
            }
            @Override public ScreenLayoutSpec getCurrentScreenLayoutSpec() {
                return ScreenLayoutSpec.computeFromMetrics(2000, 1200, 2.5f, 1.0f, 35.0f, ScreenLayoutSpec.PREF_AUTO);
            }
        };

        JSONObject mountArgs = new JSONObject()
                .put("action", "mount")
                .put("modules", new JSONArray().put("应用直达").put("快捷开关"))
                .put("position", 0);
        JSONObject res = CommandCoordinator.executeConfigureWorkspace(null, mountArgs, fakeSink);
        assertTrue("mount action should succeed", res.optBoolean("ok", false));
        assertEquals(ScreenLayoutSpec.MODE_DUAL_PANE, res.optString("mode"));
        assertTrue(res.optBoolean("dualPane", false));
        assertNotNull("UiSink must receive updated WorkspaceLayoutConfig", capturedCfg.get());
        assertEquals("apps", capturedHighlight.get());
        assertEquals("apps", capturedCfg.get().getModuleOrder().get(0));
        assertEquals("console", capturedCfg.get().getModuleOrder().get(1));

        // Verify set_layout updates dualPane in returned viewport while preserving measured char width
        JSONObject singleArgs = new JSONObject().put("action", "set_layout").put("layout", "single");
        JSONObject singleRes = CommandCoordinator.executeConfigureWorkspace(null, singleArgs, fakeSink);
        assertTrue(singleRes.optBoolean("ok", false));
        assertFalse(singleRes.optBoolean("dualPane", true));
        assertEquals(14.0, singleRes.getJSONObject("viewport").optDouble("charDp"), 0.01);
    }

    @Test
    public void manifestAndSourceWiringMaintainHarmonyTabletSupportAndPureNativeConstraints() throws Exception {
        String manifest = readMainFile("AndroidManifest.xml");
        assertTrue("AndroidManifest must declare resizeableActivity=\"true\" for HarmonyOS/Android multi-window",
                manifest.contains("android:resizeableActivity=\"true\""));
        assertTrue("AndroidManifest must declare android.max_aspect meta-data",
                manifest.contains("android:name=\"android.max_aspect\""));
        assertTrue("MainActivity manifest entry must declare full configChanges for multi-window, keyboard & fontScale",
                manifest.contains("android:configChanges=")
                        && manifest.contains("orientation")
                        && manifest.contains("screenSize")
                        && manifest.contains("smallestScreenSize")
                        && manifest.contains("screenLayout")
                        && manifest.contains("keyboard|keyboardHidden|density|fontScale"));

        String craneSrc = readMainFile("java/io/github/shellmind/ModuleCraneAnimator.java");
        assertTrue(craneSrc.contains("playDropAndSnap("));
        assertTrue(craneSrc.contains("playSwapDrop("));
        assertTrue(craneSrc.contains("CraneRigDrawable"));
        assertTrue(craneSrc.contains("HapticFeedbackConstants.CLOCK_TICK"));
        assertTrue(craneSrc.contains("ValueAnimator.areAnimatorsEnabled()"));

        // Verify 4-act mechanical crane physics progression (slot -> cables lower -> clack lock -> claws open & retract)
        ModuleCraneAnimator.PhaseSnapshot act1 = ModuleCraneAnimator.computePhaseSnapshot(0.05f, true);
        assertEquals(1, act1.act);
        assertEquals(1f, act1.translationRatio, 0.001f);
        assertFalse(act1.lockedMoment);

        ModuleCraneAnimator.PhaseSnapshot act2 = ModuleCraneAnimator.computePhaseSnapshot(0.35f, true);
        assertEquals(2, act2.act);
        assertTrue("Act 2 must be mid-descent", act2.translationRatio > 0.1f && act2.translationRatio < 0.9f);
        assertTrue("Act 2 full drop should carry subtle cable sway", Math.abs(act2.swayDeg) > 0.05f);
        assertTrue("Pincers stay clamped during hoist", act2.jawOpenDeg <= 5f);

        ModuleCraneAnimator.PhaseSnapshot act3 = ModuleCraneAnimator.computePhaseSnapshot(0.62f, true);
        assertEquals(3, act3.act);
        assertTrue(act3.lockedMoment);
        assertTrue("Act 3 seating impact compresses slightly", act3.scaleY < 1f);
        assertTrue("Corner brackets tighten inward on lock", act3.bracketExpandFactor < 0.6f);

        ModuleCraneAnimator.PhaseSnapshot act4 = ModuleCraneAnimator.computePhaseSnapshot(0.95f, true);
        assertEquals(4, act4.act);
        assertEquals(0f, act4.translationRatio, 0.001f);
        assertTrue("Pincers open wide to release module", act4.jawOpenDeg > 30f);
        assertTrue("Cables retract upward into overhead rail", act4.retractRatio > 0.35f);

        String mainSrc = readMainFile("java/io/github/shellmind/MainActivity.java");
        assertTrue(mainSrc.contains("addOnLayoutChangeListener"));
        assertTrue(mainSrc.contains("onConfigurationChanged("));
        assertTrue(mainSrc.contains("addResponsiveCardGrid("));
        assertTrue(mainSrc.contains("applyWorkspaceLayoutFromAi("));
        assertTrue(mainSrc.contains("ModuleCraneAnimator.playDropAndSnap("));
        assertTrue("MainActivity must compute layout from real measured char width",
                mainSrc.contains("ScreenLayoutSpec.computeFromMetrics(")
                        && mainSrc.contains("measureText(\"汉\")"));

        String guideBlock = SelfExplainGuide.buildSystemPromptGuideBlock();
        assertTrue("SelfExplainGuide should mention background permission hint for tablets / OEM systems",
                guideBlock.contains("后台运行") && guideBlock.contains("电池"));
    }

    private static String readMainFile(String relPathUnderSrcMain) throws Exception {
        File direct = new File("src/main/" + relPathUnderSrcMain);
        File nested = new File("app/src/main/" + relPathUnderSrcMain);
        File target = direct.exists() ? direct : nested;
        assertTrue("Expected file to exist: " + target.getAbsolutePath(), target.exists());
        return new String(Files.readAllBytes(target.toPath()), StandardCharsets.UTF_8);
    }
}
