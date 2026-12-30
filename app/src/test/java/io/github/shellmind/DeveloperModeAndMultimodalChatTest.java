package io.github.shellmind;

import org.json.JSONObject;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.Assert.*;

/**
 * 开发者更新分轨 + 本地助理真多模态 Harness 体感专项单测：
 * 1. 开发者模式默认关闭：普通用户不展示电脑开发包热推横幅与主按钮；开启后解锁电脑开发包热推入口；
 * 2. 「关于与更新」主路径为常规正式版检查，版本号连点 5 次切换开发者模式；
 * 3. 本地多模态消息持久化保存与重读完整保留 attachments（且 100% 向后兼容无 attachments 的旧会话 JSON）；
 * 4. 彻底消灭冷冰冰的「[附图片] 」假前缀，并验证智能滚底与悬浮胶囊判定逻辑。
 */
public class DeveloperModeAndMultimodalChatTest {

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

    @Test
    public void developerModeDefaultsOffAndGatesPairedDevUpdateBannerAndMeCard() throws Exception {
        // 1. null Context 时默认关闭，不抛异常
        assertFalse(ConfigManager.isDeveloperModeEnabled(null));

        // 2. 首页与「我的」页电脑开发包横幅门控
        PairedUpdate.Manifest newerDevBuild = new PairedUpdate.Manifest(new JSONObject()
                .put("ok", true)
                .put("packageName", BuildConfig.APPLICATION_ID)
                .put("versionName", "9.9.0")
                .put("versionCode", 999)
                .put("size", 8 * 1024 * 1024)
                .put("sha256", "a".repeat(64)));
        assertTrue(newerDevBuild.newer());

        assertFalse("Developer mode OFF must suppress paired dev update banner",
                MobileRedesignViews.shouldShowPairedUpdateBanner(false, newerDevBuild));
        assertTrue("Developer mode ON must show paired dev update banner when newer build exists",
                MobileRedesignViews.shouldShowPairedUpdateBanner(true, newerDevBuild));
        assertFalse("Null update manifest must not show banner even in developer mode",
                MobileRedesignViews.shouldShowPairedUpdateBanner(true, null));

        // 3. 源码层契约校验：默认关闭、普通用户走「检查更新 / 检查正式版更新」、开发者模式解锁热推入口与连点 5 次彩蛋
        String cfgSrc = readRepoFile("app/src/main/java/io/github/shellmind/ConfigManager.java");
        assertTrue(cfgSrc.contains("public static boolean isDeveloperModeEnabled(Context ctx)"));
        assertTrue(cfgSrc.contains("public static void setDeveloperModeEnabled(Context ctx, boolean enabled)"));
        assertTrue(cfgSrc.contains("getBoolean(\"developer_mode_enabled\", false)"));

        String viewsSrc = readRepoFile("app/src/main/java/io/github/shellmind/MobileRedesignViews.java");
        assertEquals("更新、备份与检查", MobileRedesignViews.ME_CARD_TITLES[3]);
        assertFalse("Me card must no longer expose engineering jargon 免线双轨更新",
                viewsSrc.contains("免线双轨更新"));
        assertFalse("Me card must no longer present paired remote update as default primary button",
                viewsSrc.contains("从电脑远程检查更新（支持云端静默安装）"));
        assertTrue(viewsSrc.contains("makePillButton(ctx, t, \"检查更新\", true)"));
        assertTrue(viewsSrc.contains("if (st.developerModeEnabled)"));
        assertTrue(viewsSrc.contains("从电脑安装测试版"));
        assertTrue(viewsSrc.contains("addMeActionRow(ctx, t, rowsBox, \"开发者选项\""));

        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        assertTrue(mainSrc.contains("ProductTruthRegistry.BTN_CHECK_RELEASE_UPDATE"));
        assertTrue(mainSrc.contains("开发者专属 · 从电脑安装测试版"));
        assertTrue(mainSrc.contains("开发者选项（连点版本号 5 次或点此开启）"));
        assertTrue(mainSrc.contains("启用开发者模式（从电脑安装测试版）"));
        assertTrue(mainSrc.contains("verTapCount[0] >= 5"));
        assertTrue(mainSrc.contains("!force && !ConfigManager.isDeveloperModeEnabled(getApplicationContext())"));
        assertTrue(mainSrc.contains("st.developerModeEnabled = ConfigManager.isDeveloperModeEnabled(this)"));
    }

    @Test
    public void multimodalAttachmentsPersistReloadAndStayBackwardCompatible() throws Exception {
        File tmpRoot = Files.createTempDirectory("sm-multimodal-test").toFile();
        File mediaDir = new File(tmpRoot, ChatAttachmentMedia.MEDIA_DIR_NAME);
        File sessionsDir = new File(tmpRoot, "harness_sessions");
        try {
            byte[] fakeJpeg = new byte[]{(byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0, 0x01, 0x02, 0x03};
            byte[] fakeAudio = "RIFF0000WAVEfmt ".getBytes(StandardCharsets.UTF_8);
            byte[] fakePdf = "%PDF-1.7\n1 0 obj\n".getBytes(StandardCharsets.UTF_8);

            HarnessSessionStore.Attachment imgAtt =
                    ChatAttachmentMedia.saveJpegBytesToDir(mediaDir, fakeJpeg, "实验谱图.jpg");
            HarnessSessionStore.Attachment audAtt =
                    ChatAttachmentMedia.saveAudioBytesToDir(mediaDir, fakeAudio, "语音备忘.wav");
            HarnessSessionStore.Attachment pdfAtt =
                    ChatAttachmentMedia.saveFileBytesToDir(mediaDir, fakePdf, "论文草稿.pdf", HarnessSessionStore.Attachment.KIND_PDF);

            assertNotNull(imgAtt);
            assertNotNull(audAtt);
            assertNotNull(pdfAtt);
            assertTrue(new File(imgAtt.localPath).isFile());
            assertTrue(new File(audAtt.localPath).isFile());
            assertTrue(new File(pdfAtt.localPath).isFile());
            assertEquals(HarnessSessionStore.Attachment.KIND_IMAGE, imgAtt.kind);
            assertEquals("实验谱图.jpg", imgAtt.displayName);
            assertEquals(fakeJpeg.length, imgAtt.sizeBytes);

            // 写入多模态消息并从磁盘完整重读（模拟重启 App / 切换历史会话）
            HarnessSessionStore.SessionMeta session = HarnessSessionStore.ensureActiveSession(sessionsDir);
            HarnessSessionStore.appendTimelineEvent(
                    sessionsDir,
                    session.id,
                    HarnessSessionStore.TYPE_USER,
                    "你",
                    "帮我分析这张核磁谱图并对照草稿",
                    true,
                    null,
                    null,
                    Arrays.asList(imgAtt, audAtt, pdfAtt)
            );
            // 再写一条纯图片消息（空正文，不拼 [附图片]）
            HarnessSessionStore.appendTimelineEvent(
                    sessionsDir,
                    session.id,
                    HarnessSessionStore.TYPE_USER,
                    "你",
                    "",
                    true,
                    null,
                    null,
                    Collections.singletonList(imgAtt)
            );

            List<HarnessSessionStore.TimelineEvent> reloaded =
                    HarnessSessionStore.loadTimelineEvents(sessionsDir, session.id);
            assertEquals(2, reloaded.size());

            HarnessSessionStore.TimelineEvent ev1 = reloaded.get(0);
            assertEquals("帮我分析这张核磁谱图并对照草稿", ev1.body);
            assertFalse("User message body must never contain legacy [附图片] prefix",
                    ev1.body.contains("[附图片]"));
            assertTrue(ev1.hasAttachments());
            assertEquals(3, ev1.attachments.size());
            assertEquals(HarnessSessionStore.Attachment.KIND_IMAGE, ev1.attachments.get(0).kind);
            assertEquals(imgAtt.localPath, ev1.attachments.get(0).localPath);
            assertEquals("实验谱图.jpg", ev1.attachments.get(0).displayName);
            assertEquals(HarnessSessionStore.Attachment.KIND_AUDIO, ev1.attachments.get(1).kind);
            assertEquals(HarnessSessionStore.Attachment.KIND_PDF, ev1.attachments.get(2).kind);
            assertEquals("论文草稿.pdf", ev1.attachments.get(2).displayName);

            HarnessSessionStore.TimelineEvent ev2 = reloaded.get(1);
            assertEquals("", ev2.body);
            assertEquals(1, ev2.attachments.size());
            assertEquals(imgAtt.localPath, ev2.attachments.get(0).localPath);

            // 向后兼容验证：解析不含 attachments 字段的旧版 TimelineEvent JSON
            JSONObject legacyJson = new JSONObject()
                    .put("type", HarnessSessionStore.TYPE_USER)
                    .put("ts", 1700000000000L)
                    .put("title", "你")
                    .put("body", "旧会话纯文字消息")
                    .put("ok", true);
            HarnessSessionStore.TimelineEvent legacyEv = HarnessSessionStore.TimelineEvent.fromJson(legacyJson);
            assertNotNull(legacyEv);
            assertEquals("旧会话纯文字消息", legacyEv.body);
            assertNotNull(legacyEv.attachments);
            assertTrue(legacyEv.attachments.isEmpty());
            assertFalse(legacyEv.hasAttachments());

            // Markdown 导出应自然列出附件信息
            String md = HarnessSessionStore.exportSessionMarkdown(sessionsDir, session.id);
            assertTrue(md.contains("实验谱图.jpg"));
            assertTrue(md.contains("论文草稿.pdf"));
        } finally {
            deleteTree(tmpRoot);
        }
    }

    @Test
    public void userDisplayTurnEliminatesLegacyBracketImagePrefixAndSmartScrollWorks() throws Exception {
        // 1. 带图配文字：保留干净原文，绝不拼接 [附图片]
        String withCaption = CommandCoordinator.resolveUserDisplayTurn("帮我看看这个反应条件", true, false, false, null);
        assertEquals("帮我看看这个反应条件", withCaption);
        assertFalse(withCaption.contains("[附图片]"));

        // 2. 纯发图片未打字：返回空字符串，气泡直接展示真实圆角高清缩略图
        String imageOnly = CommandCoordinator.resolveUserDisplayTurn("", true, false, false, null);
        assertEquals("", imageOnly);
        assertFalse(imageOnly.contains("[附图片]"));

        // 3. 原生语音指令占位语：返回空字符串，由语音卡片呈现
        String audioOnly = CommandCoordinator.resolveUserDisplayTurn(
                "请结合本机资产卡听取这段语音指令，简短回显原话并直接执行与回复。", false, true, false, null);
        assertEquals("", audioOnly);

        // 4. 源码确认 CommandCoordinator 不再拼接 [附图片] 假前缀
        String coordSrc = readRepoFile("app/src/main/java/io/github/shellmind/CommandCoordinator.java");
        assertFalse("CommandCoordinator must no longer concatenate [附图片] ",
                coordSrc.contains("\"[附图片] \""));

        // 5. 智能滚动底部判定：上翻历史时不强制拉回，贴近底部时自动跟随
        assertTrue(MainActivity.isNearScrollBottom(0, 800, 600, 64));
        assertTrue(MainActivity.isNearScrollBottom(1180, 800, 2000, 64));
        assertFalse(MainActivity.isNearScrollBottom(400, 800, 2000, 64));

        // 6. 新建与改动的 UI 文件零彩色 Emoji 守卫
        String mediaSrc = readRepoFile("app/src/main/java/io/github/shellmind/ChatAttachmentMedia.java");
        String viewsSrc = readRepoFile("app/src/main/java/io/github/shellmind/MobileRedesignViews.java");
        String xmlSrc = readRepoFile("app/src/main/res/layout/activity_main.xml");
        assertFalse("ChatAttachmentMedia.java must contain zero color emoji",
                MonoIcons.containsColorEmoji(mediaSrc));
        assertFalse("MobileRedesignViews.java must contain zero color emoji",
                MonoIcons.containsColorEmoji(viewsSrc));
        assertFalse("activity_main.xml must contain zero color emoji",
                MonoIcons.containsColorEmoji(xmlSrc));
        assertTrue(xmlSrc.contains("android:id=\"@+id/pendingAttachmentPreviewHost\""));
        assertTrue(xmlSrc.contains("android:id=\"@+id/btnScrollToBottomPill\""));
        assertTrue(xmlSrc.contains("↓ 回到底部"));
    }
}
