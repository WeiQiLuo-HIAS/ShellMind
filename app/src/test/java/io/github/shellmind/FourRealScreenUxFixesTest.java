package io.github.shellmind;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;

import static io.github.shellmind.RemoteCodexChat.Attachment;
import static io.github.shellmind.RemoteCodexChat.Message;
import static io.github.shellmind.RemoteCodexChat.Target;
import static org.junit.Assert.*;

/**
 * 针对安卓真机截图抓出的 4 项高优先级体验缺陷的回归单测：
 * 1. 发图失败重试自动从 opt.attachments 恢复本机缓存文件并支持 PNG->JPEG 副本对齐；
 * 2. 电脑重启更换 mediaToken 时同名图不裂变成 2 张，且 mergeRevision 权威列表不拼回旧失效 token；
 * 3. 超宽/超长截图 calculateInSampleSize 保短边清晰 + 单图/多图自适应外框与 FIT_CENTER；
 * 4. 无 workspaceDir 会话与空推送项目自动回退全机最新推送 + 跨项目 pickLatestItem 严选时间最新项。
 */
public class FourRealScreenUxFixesTest {

    @Rule
    public TemporaryFolder temp = new TemporaryFolder();

    private static final byte[] VALID_1X1_PNG = Base64.getDecoder().decode(
            "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mNk+A8AAQUBAScY42YAAAAASUVORK5CYII=");

    private static final byte[] VALID_MIN_JPEG = new byte[]{
            (byte) 0xFF, (byte) 0xD8, (byte) 0xFF, (byte) 0xE0,
            0x00, 0x10, 0x4A, 0x46, 0x49, 0x46, 0x00, 0x01,
            0x01, 0x00, (byte) 0xFF, (byte) 0xD9
    };

    private static File resolveRepoRoot() {
        File[] candidates = {new File("."), new File(".."), new File("../..")};
        for (File c : candidates) {
            if (new File(c, "app/src/main/java/io/github/shellmind/RemoteConversationPane.java").isFile()) {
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

    // ==================== 缺陷 1：发图失败重试自动从 opt.attachments 恢复本地副本 ====================

    @Test
    public void retryMaterialDraftRestoresExistingLocalCopiesAndHandlesJpegReencodedCopy() throws Exception {
        File cacheRoot = temp.newFolder("conv_materials_retry");
        File mediaDir = temp.newFolder("remote_media_retry");

        // 场景 A：原图 PNG 本机副本尚存，严格保留原文件名、MIME、kind 与大小校验
        File pngFile = new File(mediaDir, "out_original_shot.png");
        Files.write(pngFile.toPath(), VALID_1X1_PNG);

        // 场景 B：原名为 screen.png，但 RemoteAttachmentStore.persistImageCopy 将其存成 JPEG 副本 out_reencoded.jpg
        File jpgCopy = new File(mediaDir, "out_reencoded.jpg");
        Files.write(jpgCopy.toPath(), VALID_MIN_JPEG);

        // 场景 C：已删除/不存在的文件（应自动跳过，不阻塞尚存文件的恢复）
        File missingFile = new File(mediaDir, "deleted_cache.png");

        ConversationMaterials.Draft draft = new ConversationMaterials.Draft();
        int restored = draft.restoreFromLocalFiles(cacheRoot, Arrays.asList(
                new ConversationMaterials.RestorableFile(pngFile, "nmr_peak.png", "image/png", "image"),
                new ConversationMaterials.RestorableFile(jpgCopy, "screen_banner.png", "image/png", "image"),
                new ConversationMaterials.RestorableFile(missingFile, "gone.png", "image/png", "image")
        ));

        assertEquals(2, restored);
        assertEquals(2, draft.count());
        List<ConversationMaterials.Item> items = draft.items();
        assertEquals("nmr_peak.png", items.get(0).name);
        assertEquals("image/png", items.get(0).mime);
        assertEquals("image", items.get(0).kind());
        assertEquals(VALID_1X1_PNG.length, items.get(0).size);
        items.get(0).verify();

        // JPEG 压缩副本自动对齐扩展名为 .jpg 与 image/jpeg，通过严格头尾校验可再次重发
        assertEquals("screen_banner.jpg", items.get(1).name);
        assertEquals("image/jpeg", items.get(1).mime);
        assertEquals("image", items.get(1).kind());
        assertEquals(VALID_MIN_JPEG.length, items.get(1).size);
        items.get(1).verify();

        // 恢复后的 Draft 可正常 prepare 生成新一轮可发送 Attempt
        Target target = new Target("antigravity", "sess-retry-1", "", "实验记录本");
        ConversationMaterials.Attempt attempt = draft.prepare(target, "重发这两张图");
        assertNotNull(attempt);
        assertEquals(2, attempt.count());
        draft.clear();

        // 场景 D：所有本地文件均已丢失时返回 0，不抛误导异常
        int noneRestored = draft.restoreFromLocalFiles(cacheRoot, Collections.singletonList(
                new ConversationMaterials.RestorableFile(missingFile, "gone.png", "image/png", "image")));
        assertEquals(0, noneRestored);
        assertEquals(0, draft.count());

        // 源码契约：retryFailedOptimistic 走本地副本恢复并移除了旧版「请重新选择待发资料后再发送。」
        String paneSrc = readMainJava("RemoteConversationPane.java");
        assertTrue(paneSrc.contains("ConversationMaterials.copyLocalFilesToItems("));
        assertTrue(paneSrc.contains("原待发资料的本地缓存已不存在，请重新选择后再发送。"));
        assertFalse("Old misleading toast should be replaced",
                paneSrc.contains("请重新选择待发资料后再发送。"));
    }

    // ==================== 缺陷 2：重启换 mediaToken 同名图不裂变 + mergeRevision 权威去重 ====================

    @Test
    public void restartedMediaTokenSameFilenameDeduplicatesAndMergeRevisionDropsStaleTokens() {
        Attachment oldCached = new Attachment(
                "media_1798619958958_c8b7297f.png",
                "image",
                "image/png",
                64210L,
                "mediaToken_OLD_A",
                "",
                "/data/user/0/io.github.shellmind/files/remote_media/out_old.jpg"
        );
        Attachment incomingNew = new Attachment(
                "media_1798619958958_c8b7297f.png",
                "image",
                "image/png",
                64210L,
                "mediaToken_NEW_B",
                "",
                ""
        );

        // 1. 重启后 mediaToken 变化但非泛称同名同尺寸 -> 判定为同一逻辑附件
        assertTrue("Same non-generic filename across rotated mediaToken must match",
                incomingNew.sameLogicalAttachment(oldCached));
        assertTrue(oldCached.sameLogicalAttachment(incomingNew));

        // 任一 sizeBytes <= 0 时同样兼容
        Attachment incomingNoSize = new Attachment(
                "media_1798619958958_c8b7297f.png", "image", "image/png", 0L, "mediaToken_NEW_C", "", "");
        assertTrue(incomingNoSize.sameLogicalAttachment(oldCached));

        // 2. 泛称文件名 + 不同 mediaToken 绝不误合并（防止把两张独立无名图并成一张）
        Attachment genericA = new Attachment("图片", "image", "image/png", 1000L, "tok_gen_1", "", "");
        Attachment genericB = new Attachment("图片", "image", "image/png", 1000L, "tok_gen_2", "", "");
        assertFalse("Generic names with distinct mediaTokens must not merge",
                genericA.sameLogicalAttachment(genericB));
        Attachment genericEnA = new Attachment("attachment", "file", "application/octet-stream", 500L, "tok_e1", "", "");
        Attachment genericEnB = new Attachment("attachment", "file", "application/octet-stream", 500L, "tok_e2", "", "");
        assertFalse(genericEnA.sameLogicalAttachment(genericEnB));

        // 3. 显式 attachmentId 或 remoteUrl 不同时即使同名也绝不合并
        Attachment id1 = new Attachment("id-1", "chart.png", "image", "image/png", 1000L, "tok_1", "", "", "");
        Attachment id2 = new Attachment("id-2", "chart.png", "image", "image/png", 1000L, "tok_2", "", "", "");
        assertFalse(id1.sameLogicalAttachment(id2));

        // 4. Message.mergeRevision：最新页以 incoming.attachments 为权威，保留新 mediaToken、继承旧 localPath，
        //    同时不把旧列表中失效的旧 mediaToken 幽灵项拼回双份
        Attachment staleGhost = new Attachment("图片", "image", "image/png", 12345L, "mediaToken_STALE_GHOST", "", "");
        Message cachedOldMsg = new Message(
                "msg-img-1", "user", "user", "请看这张图", "反重力", "req-1", "del-1",
                Arrays.asList(oldCached, staleGhost));
        assertEquals(2, cachedOldMsg.attachments.size());

        Message freshServerMsg = new Message(
                "msg-img-1", "user", "user", "请看这张图", "反重力", "req-1", "del-1",
                Collections.singletonList(incomingNew));
        Message merged = cachedOldMsg.mergeRevision(freshServerMsg, false);

        assertEquals("Authoritative incoming attachments must keep exactly 1 image without ghost duplication",
                1, merged.attachments.size());
        assertEquals("mediaToken_NEW_B", merged.attachments.get(0).mediaToken);
        assertEquals("/data/user/0/io.github.shellmind/files/remote_media/out_old.jpg",
                merged.attachments.get(0).localPath);

        // 5. 旧缓存中已裂变的同名同尺寸重复项在构造 / mergeServerPage 时立即自愈合并为 1 张
        Message alreadyDuplicatedOld = new Message(
                "msg-img-2", "user", "user", "裂变自愈测试", "反重力", "", "",
                Arrays.asList(oldCached, incomingNew));
        assertEquals("Already duplicated same-name attachments must self-heal to 1",
                1, alreadyDuplicatedOld.attachments.size());

        // 6. 局部正文修订未携带附件（incoming.attachments 为空）时仍保留原有附件不丢图
        Message textOnlyRevision = new Message(
                "msg-img-1", "user", "user", "请看这张图（已补充说明）", "反重力", "req-1", "del-1",
                Collections.emptyList());
        Message afterTextRev = merged.mergeRevision(textOnlyRevision, false);
        assertEquals(1, afterTextRev.attachments.size());
        assertEquals("mediaToken_NEW_B", afterTextRev.attachments.get(0).mediaToken);

        // 7. 通过 mergeServerPage 连续两次模拟电脑重启换 token 刷新，始终保持 1 张图
        LinkedHashMap<String, Message> store = new LinkedHashMap<>();
        RemoteConversationState.mergeServerPage(store, Collections.singletonList(cachedOldMsg), false, false);
        RemoteConversationState.mergeServerPage(store, Collections.singletonList(freshServerMsg), false, false);
        assertEquals(1, store.get("msg-img-1").attachments.size());
        assertEquals("mediaToken_NEW_B", store.get("msg-img-1").attachments.get(0).mediaToken);
    }

    // ==================== 缺陷 3：超宽/超长截图降采样保短边清晰 + 自适应外框与 FIT_CENTER ====================

    @Test
    public void ultraWideAndTallScreenshotsKeepSharpSampleSizeAndAdaptiveTileLayout() {
        // 1. 超宽横幅截图 650x64、1080x120 必须保持 inSampleSize = 1（绝不把 64px 压成 16px 马赛克）
        assertEquals(1, RemoteAttachmentStore.calculateInSampleSize(650, 64, 224, 224));
        assertEquals(1, RemoteAttachmentStore.calculateInSampleSize(650, 64, 108, 108));
        assertEquals(1, RemoteAttachmentStore.calculateInSampleSize(650, 64, 324, 324));
        assertEquals(1, RemoteAttachmentStore.calculateInSampleSize(1080, 120, 224, 224));
        assertEquals(1, RemoteAttachmentStore.calculateInSampleSize(1080, 120, 324, 324));

        // 2. 超高像素大图必须严格遵守内存安全上限（总像素 <= 2_000_000 且单边 <= 2048）
        int[][] largeCases = {
                {4000, 3000, 400, 400},
                {4000, 4000, 2048, 2048},
                {8000, 200, 300, 300},
                {1080, 6000, 450, 450}
        };
        for (int[] c : largeCases) {
            int s = RemoteAttachmentStore.calculateInSampleSize(c[0], c[1], c[2], c[3]);
            assertTrue("inSampleSize must be power of two >= 1", s >= 1 && (s & (s - 1)) == 0);
            int dw = c[0] / s;
            int dh = c[1] / s;
            assertTrue("Decoded total pixels must be <= 2_000_000 for " + c[0] + "x" + c[1],
                    (long) dw * (long) dh <= RemoteAttachmentStore.MAX_DECODE_PIXELS);
            assertTrue("Decoded max edge must be <= 2048 for " + c[0] + "x" + c[1],
                    Math.max(dw, dh) <= RemoteAttachmentStore.MAX_DECODE_EDGE_PX);
        }

        // 3. 单图自适应外框与 ScaleType（density = 1.0 便于直接断言 dp 值）
        RemoteConversationPane.ImageTileLayoutSpec wideBanner =
                RemoteConversationPane.computeSingleImageTileLayout(650, 64, 1.0f);
        assertTrue("Ultra-wide banner (>1.8:1) must use FIT_CENTER", wideBanner.useFitCenter);
        assertEquals(238, wideBanner.widthPx);
        assertEquals(56, wideBanner.heightPx);

        RemoteConversationPane.ImageTileLayoutSpec mediumWideBanner =
                RemoteConversationPane.computeSingleImageTileLayout(1080, 400, 1.0f);
        assertTrue(mediumWideBanner.useFitCenter);
        assertEquals(238, mediumWideBanner.widthPx);
        assertTrue("Expected proportional height ~88dp, got " + mediumWideBanner.heightPx,
                mediumWideBanner.heightPx >= 85 && mediumWideBanner.heightPx <= 92);

        RemoteConversationPane.ImageTileLayoutSpec longScreenshot =
                RemoteConversationPane.computeSingleImageTileLayout(400, 1200, 1.0f);
        assertTrue("Ultra-tall screenshot (>2.0:1) must use FIT_CENTER", longScreenshot.useFitCenter);
        assertEquals(120, longScreenshot.widthPx);
        assertEquals(240, longScreenshot.heightPx);

        RemoteConversationPane.ImageTileLayoutSpec normalLandscape =
                RemoteConversationPane.computeSingleImageTileLayout(1200, 900, 1.0f);
        assertFalse("Normal 4:3 photo must keep CENTER_CROP", normalLandscape.useFitCenter);
        assertEquals(238, normalLandscape.widthPx);
        assertTrue(normalLandscape.heightPx >= 175 && normalLandscape.heightPx <= 182);

        RemoteConversationPane.ImageTileLayoutSpec normalPortrait =
                RemoteConversationPane.computeSingleImageTileLayout(900, 1200, 1.0f);
        assertFalse("Normal 3:4 photo must keep CENTER_CROP", normalPortrait.useFitCenter);
        assertEquals(180, normalPortrait.widthPx);
        assertEquals(240, normalPortrait.heightPx);

        // 4. 多图网格极端宽高比（>2.4:1 或 <1:2.4）自动切换 FIT_CENTER
        assertTrue(RemoteConversationPane.shouldUseFitCenterForMultiGrid(650, 64));
        assertTrue(RemoteConversationPane.shouldUseFitCenterForMultiGrid(100, 300));
        assertFalse(RemoteConversationPane.shouldUseFitCenterForMultiGrid(1200, 900));
        assertFalse(RemoteConversationPane.shouldUseFitCenterForMultiGrid(900, 1200));
    }

    // ==================== 缺陷 4：无 workspaceDir 显示推送横条 + 跨项目选最新不误选旧 isCurrent ====================

    @Test
    public void crossWorkspacePreviewPicksNewestOverOldIsCurrentAndSupportsNoWorkspaceRefresh() throws Exception {
        ExoMobileFilesClient.PushedPreviewItem newestNmr = new ExoMobileFilesClient.PushedPreviewItem(
                "pv-today-nmr",
                "demo-3p35 叠谱图集",
                "images",
                "D:\\work\\nmr-engine",
                "nmr-engine",
                "2026-12-30T08:50:00Z",
                false,
                false,
                "file-nmr-1",
                "stack.png",
                "image/png",
                120000L,
                false,
                true,
                false,
                Collections.emptyList()
        );
        ExoMobileFilesClient.PushedPreviewItem oldCurrentOtherProject = new ExoMobileFilesClient.PushedPreviewItem(
                "pv-dec25-old",
                "12-25 旧项目预览",
                "html",
                "D:\\work\\old-project",
                "old-project",
                "2026-12-25T10:00:00Z",
                true,
                false,
                "file-old-1",
                "old.html",
                "text/html",
                80000L,
                true,
                false,
                false,
                Collections.emptyList()
        );

        // 1. 跨项目列表：即使第二项带 isCurrent=true，也必须严格选排在最前的最新推送 items.get(0)
        List<ExoMobileFilesClient.PushedPreviewItem> crossItems =
                Arrays.asList(newestNmr, oldCurrentOtherProject);
        assertTrue(PushedPreviewLauncher.isCrossWorkspaceList(crossItems));
        ExoMobileFilesClient.PushedPreviewItem pickedCross = PushedPreviewLauncher.pickLatestItem(crossItems);
        assertNotNull(pickedCross);
        assertEquals("pv-today-nmr", pickedCross.versionId);

        // 跨项目文案必须清晰带上 [项目名] 前缀
        assertEquals("[nmr-engine] demo-3p35 叠谱图集",
                PushedPreviewLauncher.formatInlineStripTitle(pickedCross, true));
        assertEquals("demo-3p35 叠谱图集",
                PushedPreviewLauncher.formatInlineStripTitle(pickedCross, false));

        // 2. 单项目列表：时间差极近（<=60s）时尊重 isCurrent；明显更新（>60s）时选最新 items.get(0)
        ExoMobileFilesClient.PushedPreviewItem sameWsCloseCurrent = new ExoMobileFilesClient.PushedPreviewItem(
                "pv-nmr-cur", "当前切换版本", "html", "D:/work/nmr-engine", "nmr-engine",
                "2026-12-30T08:49:30Z", true, false, "f2", "cur.html", "text/html", 1024L,
                true, false, false, Collections.emptyList());
        List<ExoMobileFilesClient.PushedPreviewItem> singleWsClose = Arrays.asList(newestNmr, sameWsCloseCurrent);
        assertFalse(PushedPreviewLauncher.isCrossWorkspaceList(singleWsClose));
        assertEquals("pv-nmr-cur", PushedPreviewLauncher.pickLatestItem(singleWsClose).versionId);

        ExoMobileFilesClient.PushedPreviewItem sameWsMuchOlderCurrent = new ExoMobileFilesClient.PushedPreviewItem(
                "pv-nmr-stale-cur", "三天前旧版", "html", "D:/work/nmr-engine", "nmr-engine",
                "2026-12-27T08:00:00Z", true, false, "f3", "stale.html", "text/html", 1024L,
                true, false, false, Collections.emptyList());
        assertEquals("pv-today-nmr",
                PushedPreviewLauncher.pickLatestItem(Arrays.asList(newestNmr, sameWsMuchOlderCurrent)).versionId);

        // 3. 无 workspaceDir 会话与全机回退模式的 preview.updated 实时刷新策略
        Target noWsTarget = new Target("antigravity", "sess-lab-nb", "", "实验记录本");
        Target realWsTarget = new Target("codex", "sess-nmr", "D:\\work\\nmr-engine", "核磁任务");

        assertTrue("No-workspace session must refresh on any preview push",
                RemoteConversationPane.shouldRefreshOnPreviewPush(noWsTarget, "D:/work/other-proj", false));
        assertTrue("Global fallback mode must refresh on any preview push",
                RemoteConversationPane.shouldRefreshOnPreviewPush(realWsTarget, "D:/work/other-proj", true));
        assertTrue("Matching workspace push must refresh",
                RemoteConversationPane.shouldRefreshOnPreviewPush(realWsTarget, "D:/work/nmr-engine", false));
        assertFalse("Unrelated workspace push should not disrupt scoped workspace strip",
                RemoteConversationPane.shouldRefreshOnPreviewPush(realWsTarget, "D:/work/other-proj", false));
        assertFalse(RemoteConversationPane.shouldRefreshOnPreviewPush(null, "D:/work/nmr-engine", true));

        // 4. 源码守卫：零彩色 Emoji，且 refreshPushedPreviewsForTarget 支持无目录与空结果回退全机推送
        String paneSrc = readMainJava("RemoteConversationPane.java");
        String launcherSrc = readMainJava("PushedPreviewLauncher.java");
        assertTrue(paneSrc.contains("fetchPushedPreviews(app.getApplicationContext(), host, \"\", 10)"));
        assertFalse(MonoIcons.containsColorEmoji(paneSrc));
        assertFalse(MonoIcons.containsColorEmoji(launcherSrc));
        assertFalse(MonoIcons.containsColorEmoji(readMainJava("ConversationMaterials.java")));
        assertFalse(MonoIcons.containsColorEmoji(readMainJava("RemoteCodexChat.java")));
        assertFalse(MonoIcons.containsColorEmoji(readMainJava("RemoteAttachmentStore.java")));
    }
}
