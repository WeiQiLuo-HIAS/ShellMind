package io.github.shellmind;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

/**
 * Pure-JVM unit tests for Batch 3B:
 * 1. SelfExplainGuide built-in prompt guide is concise, complete, and 100% free of dev jargon or fixed ports;
 * 2. Offline novice guide accurately handles zero-config first-minute onboarding questions without hijacking normal tasks;
 * 3. AiRouterClient system prompt, MainActivity welcome/manual labels, and ConfigManager.PARTS remain jargon-free.
 */
public class ShellMindBatch3SelfExplainTest {

    private static final List<String> FORBIDDEN_JARGON = Arrays.asList(
            "mcp", "bearer", "sse", "hub url", "base url", "api key", "json", "adb",
            "localhost", "127.0.0.1", "8952", "8953", "18891", "shizuku",
            "com.sankuai", "com.xingin", "com.taobao"
    );

    private static final Pattern FORBIDDEN_AI_HYPE = Pattern.compile(
            "赋能|范式|生态|闭环|升维|底座|颠覆|原语|主脑|终极|黑科技|超能力");

    @Test
    public void selfExplainSystemGuideIsCompleteConciseAndJargonFree() {
        String guide = SelfExplainGuide.buildSystemPromptGuideBlock();
        assertNotNull(guide);
        assertTrue("Guide should stay concise and token-frugal (500~1400 chars), actual=" + guide.length(),
                guide.length() >= 500 && guide.length() <= 1400);

        // Covers all 4 required novice scenarios (ShellMind 4.0 real UI paths, zero color emoji)
        assertTrue(guide.contains("说话或打字办事"));
        assertTrue(guide.contains("快捷控制手机开关"));
        assertTrue(guide.contains("后台小屏幕"));
        assertTrue(guide.contains("连接电脑"));
        assertTrue(guide.contains("随身助理"));
        assertTrue(guide.contains("允许"));
        assertTrue(guide.contains("6 位限时配对码"));
        assertTrue(guide.contains("进阶选项"));
        assertTrue(guide.contains("随手暂存"));
        assertFalse("System guide must contain zero color emoji", MonoIcons.containsColorEmoji(guide));

        assertNoJargon("SelfExplainGuide system block", guide);
        assertNoAiHype("SelfExplainGuide system block", guide);
    }

    @Test
    public void offlineNoviceGuideRepliesWarmlyWithoutHijackingGeneralTasks() {
        String welcomeReply = SelfExplainGuide.tryBuildOfflineGuideReply(SelfExplainGuide.WELCOME_NOVICE_PROMPT);
        assertNotNull("Welcome quick prompt must get an offline fallback when unconfigured", welcomeReply);
        assertTrue(welcomeReply.contains("随身助理"));
        assertTrue(welcomeReply.contains("连接电脑"));
        assertTrue(welcomeReply.contains("允许"));
        assertTrue(welcomeReply.contains("6 位限时配对码"));
        assertFalse("Offline welcome guide must contain zero color emoji", MonoIcons.containsColorEmoji(welcomeReply));
        assertNoJargon("Offline welcome guide", welcomeReply);
        assertNoAiHype("Offline welcome guide", welcomeReply);

        String bgReply = SelfExplainGuide.tryBuildOfflineGuideReply("后台小屏幕怎么开？");
        assertNotNull(bgReply);
        assertTrue(bgReply.contains("进阶选项"));
        assertTrue(bgReply.contains("快捷操作与后台权限"));
        assertTrue(bgReply.contains("纯手机 6 位码配对无线调试"));
        assertFalse("Offline bg-screen guide must contain zero color emoji", MonoIcons.containsColorEmoji(bgReply));
        assertNoJargon("Offline bg-screen guide", bgReply);
        assertNoAiHype("Offline bg-screen guide", bgReply);

        // Legacy phrase still matches for user convenience
        assertNotNull(SelfExplainGuide.tryBuildOfflineGuideReply("后台隐身屏幕怎么开？"));

        String permReply = SelfExplainGuide.tryBuildOfflineGuideReply("悬浮球权限怎么开");
        assertNotNull(permReply);
        assertTrue(permReply.contains("进阶选项"));
        assertTrue(permReply.contains("设备体检与 12 项零件开关"));
        assertFalse("Offline perm guide must contain zero color emoji", MonoIcons.containsColorEmoji(permReply));
        assertNoJargon("Offline perm guide", permReply);
        assertNoAiHype("Offline perm guide", permReply);

        assertNull("General non-guide requests must not be hijacked",
                SelfExplainGuide.tryBuildOfflineGuideReply("帮我写一封礼貌的请假邮件"));
        assertNull(SelfExplainGuide.tryBuildOfflineGuideReply("今天天气怎么样"));
    }

    @Test
    public void connectPcHelpQuestionHitsOfflineGuideWithPlainStepsAndNoHype() throws Exception {
        String reply = SelfExplainGuide.tryBuildOfflineGuideReply("手机连不上电脑，怎么连？");
        assertNotNull("Connect-PC help prompt must hit offline guide", reply);
        assertTrue("Should explain same Wi-Fi flow", reply.contains("情况 1") && reply.contains("Wi-Fi"));
        assertTrue("Should explain phone hotspot flow", reply.contains("情况 2") && reply.contains("热点") && reply.contains("查找手机"));
        assertTrue("Should explain USB-only flow with USB tethering or asking desktop AI",
                reply.contains("情况 3") && reply.contains("数据线")
                        && reply.contains("USB 网络共享") && reply.contains("帮我连手机"));
        assertFalse("Should not contain heavy markdown bold formatting", reply.contains("**"));
        assertFalse("Should not contain exclamation marks", reply.contains("！") || reply.contains("!"));
        assertFalse("Should not contain color emoji", MonoIcons.containsColorEmoji(reply));
        assertNoJargon("Connect-PC offline guide", reply);
        assertNoAiHype("Connect-PC offline guide", reply);

        String shortTip = ExoRemoteClient.buildScanNotFoundGuidance(false);
        assertTrue("Default scan-not-found guidance should be short and plain", shortTip.length() <= 60);
        assertTrue(shortTip.contains("问 AI"));
        assertNoJargon("Default scan-not-found guidance", shortTip);
        assertNoAiHype("Default scan-not-found guidance", shortTip);

        String mainSrc = readJavaSource("MainActivity.java");
        assertTrue("MainActivity must expose Ask-AI button on connect card",
                mainSrc.contains("\"怎么连？问 AI\""));
        assertTrue("MainActivity must dispatch CONNECT_PC_HELP_PROMPT",
                mainSrc.contains("SelfExplainGuide.CONNECT_PC_HELP_PROMPT"));
    }

    @Test
    public void selfExplainGuideHasZeroAiHypeBuzzwords() {
        assertNoAiHype("WELCOME_NOVICE_HINT", SelfExplainGuide.WELCOME_NOVICE_HINT);
        assertNoAiHype("WELCOME_NOVICE_PROMPT", SelfExplainGuide.WELCOME_NOVICE_PROMPT);
        assertNoAiHype("INPUT_HINT_PLAIN", SelfExplainGuide.INPUT_HINT_PLAIN);
        assertNoAiHype("systemGuide", SelfExplainGuide.buildSystemPromptGuideBlock());
        assertNoAiHype("offlineWelcome", SelfExplainGuide.tryBuildOfflineGuideReply(SelfExplainGuide.WELCOME_NOVICE_PROMPT));
        assertNoAiHype("offlineBg", SelfExplainGuide.tryBuildOfflineGuideReply("后台小屏幕怎么开"));
        assertNoAiHype("offlinePerm", SelfExplainGuide.tryBuildOfflineGuideReply("权限怎么开"));
    }

    @Test
    public void systemPromptWelcomeCardAndConfigPartsAreWiredAndClean() throws Exception {
        String routerSrc = readJavaSource("AiRouterClient.java");
        assertTrue("AiRouterClient must inject SelfExplainGuide into frozen system instruction",
                routerSrc.contains("SelfExplainGuide.buildSystemPromptGuideBlock()"));

        String mainSrc = readJavaSource("MainActivity.java");
        assertTrue("Welcome card must display warm novice hint",
                mainSrc.contains("SelfExplainGuide.WELCOME_NOVICE_HINT"));
        assertTrue("Welcome card must expose one-tap novice prompt bubble",
                mainSrc.contains("SelfExplainGuide.WELCOME_NOVICE_PROMPT"));
        assertTrue("Advanced manual fields must use plain Chinese labels",
                mainSrc.contains("连接密钥（自动配对无需手动填）"));
        assertTrue(mainSrc.contains("指定电脑文件夹（留空默认当前任务）"));
        assertFalse("MainActivity must not expose raw Base URL prompt to users",
                mainSrc.contains("\"Base URL"));
        assertFalse("MainActivity must not expose raw API Key hint to users",
                mainSrc.contains("\"填入 API Key\""));

        for (String[] part : ConfigManager.PARTS) {
            String combined = part[1] + " " + part[2];
            assertFalse("ConfigManager.PARTS must not leak DSH/API jargon: " + combined,
                    combined.contains("DSH") || combined.contains("API") || combined.contains("桌面外骨骼"));
        }

        assertNoJargon("WELCOME_NOVICE_HINT", SelfExplainGuide.WELCOME_NOVICE_HINT);
        assertNoJargon("WELCOME_NOVICE_PROMPT", SelfExplainGuide.WELCOME_NOVICE_PROMPT);
        assertNoJargon("INPUT_HINT_PLAIN", SelfExplainGuide.INPUT_HINT_PLAIN);
    }

    private static void assertNoJargon(String label, String text) {
        String low = text.toLowerCase(Locale.ROOT);
        for (String tok : FORBIDDEN_JARGON) {
            assertFalse(label + " must not contain jargon/hardcoded token: " + tok, low.contains(tok));
        }
    }

    private static void assertNoAiHype(String label, String text) {
        assertNotNull(label + " must not be null", text);
        assertFalse(label + " must not contain AI hype buzzwords", FORBIDDEN_AI_HYPE.matcher(text).find());
    }

    private static String readJavaSource(String fileName) throws Exception {
        File f = new File("src/main/java/io/github/shellmind/" + fileName);
        if (!f.exists()) {
            f = new File("app/src/main/java/io/github/shellmind/" + fileName);
        }
        assertTrue("Source file not found: " + fileName, f.exists());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }
}
