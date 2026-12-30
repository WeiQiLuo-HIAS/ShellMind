package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Proxy;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * 蜂群路 E 独立单元测试（零外挂依赖，纯 JVM 直跑）：
 * 1. ProcessTextActivity：6 颗极速动作提示词与只读/可编辑原地替换判定；
 * 2. ShareIntakeHelper：多图/PDF/短链分流、附件封装、离线中文识字与备忘图片持久化留存；
 * 3. QuickSceneVault：预置 6 条模板、CRUD、拖拽/ID 排序与 JSON 严格校验；
 * 4. ExecutionGuard：单说「别传到网上 / 只在本机处理 / 别发云端 / 本地离线处理」触发 localOnly 硬锁；
 * 5. DesktopReportActivity：开发者模式门控（普通用户彻底不可见不触发 PairedUpdate）；
 * 6. WirelessPairingWizardDialog 零工程黑话 + ShellMindQuickWidgetProvider 4×1 桌面小组件校验。
 */
public class ZeroHandsAndCompetitorPart1Test {

    @After
    public void tearDown() {
        ExecutionGuard.resetForTest();
        LocalOcrEngine.resetToDefaultProvider();
    }

    // ==================== 1. ProcessTextActivity 测试 ====================

    @Test
    public void processTextActionsPromptsAndReadOnlyReplaceGate() throws Exception {
        List<ProcessTextActivity.QuickAction> actions = ProcessTextActivity.getQuickActions();
        assertEquals(6, actions.size());
        assertEquals(
                Arrays.asList("润色更自然", "译成中文", "译成英文", "提炼要点", "帮写回复", "随便问"),
                Arrays.asList(
                        actions.get(0).label,
                        actions.get(1).label,
                        actions.get(2).label,
                        actions.get(3).label,
                        actions.get(4).label,
                        actions.get(5).label
                )
        );

        assertEquals(ProcessTextActivity.QuickAction.POLISH, ProcessTextActivity.findActionById("polish"));
        assertEquals(ProcessTextActivity.QuickAction.ASK_FREE, ProcessTextActivity.findActionById("ask_free"));
        assertNull(ProcessTextActivity.findActionById("unknown"));

        String sample = "  明天下午三点开会，请大家提前把PPT发群里一下哈  ";
        String polishPrompt = ProcessTextActivity.buildActionPrompt(
                ProcessTextActivity.QuickAction.POLISH, sample, "");
        assertTrue(polishPrompt.contains("润色"));
        assertTrue(polishPrompt.contains("明天下午三点开会"));

        String zhPrompt = ProcessTextActivity.buildActionPrompt(
                ProcessTextActivity.QuickAction.TRANSLATE_ZH, "Please confirm by EOD.", "");
        assertTrue(zhPrompt.contains("简体中文"));
        assertTrue(zhPrompt.contains("Please confirm by EOD."));

        String enPrompt = ProcessTextActivity.buildActionPrompt(
                ProcessTextActivity.QuickAction.TRANSLATE_EN, "请尽快确认这份方案。", "");
        assertTrue(enPrompt.contains("English"));
        assertTrue(enPrompt.contains("请尽快确认这份方案。"));

        String askPrompt = ProcessTextActivity.buildActionPrompt(
                ProcessTextActivity.QuickAction.ASK_FREE, "甲方要求本周五交付二期验收。", "语气客气点怎么推迟到下周二？");
        assertTrue(askPrompt.contains("我的问题：语气客气点怎么推迟到下周二？"));
        assertTrue(askPrompt.contains("甲方要求本周五交付二期验收。"));

        // 只读 vs 可编辑原地替换严格判断
        assertFalse("Missing EXTRA_PROCESS_TEXT_READONLY defaults to safe read-only",
                !ProcessTextActivity.resolveReadOnlyFlag(false, false));
        assertTrue("EXTRA_PROCESS_TEXT_READONLY=true must stay read-only",
                ProcessTextActivity.resolveReadOnlyFlag(true, true));
        assertFalse("EXTRA_PROCESS_TEXT_READONLY=false must unlock editable mode",
                ProcessTextActivity.resolveReadOnlyFlag(true, false));

        assertTrue("Editable source + non-empty result must allow in-place replace",
                ProcessTextActivity.canReplaceInPlace(false, "明日下午 3 点召开会议，请各位提前将演示文稿发送至群内。"));
        assertFalse("Read-only source must never allow in-place replace",
                ProcessTextActivity.canReplaceInPlace(true, "改好的结果"));
        assertFalse("Blank result must never allow in-place replace",
                ProcessTextActivity.canReplaceInPlace(false, "   "));

        // 转入完整对话上下文封装
        String chatPrefill = ProcessTextActivity.buildContinueInChatText(
                ProcessTextActivity.QuickAction.DRAFT_REPLY,
                "周六有空一起吃饭吗？",
                "周六下午有空，晚上一起吃吧。",
                ""
        );
        assertTrue(chatPrefill.contains("帮写回复"));
        assertTrue(chatPrefill.contains("周六有空一起吃饭吗？"));
        assertTrue(chatPrefill.contains("周六下午有空，晚上一起吃吧。"));

        // 源码零彩色 Emoji 且通过 setResult(RESULT_OK, ...) 写回原输入框
        String src = readRepoFile("app/src/main/java/io/github/shellmind/ProcessTextActivity.java");
        assertFalse("ProcessTextActivity must contain zero color emoji", MonoIcons.containsColorEmoji(src));
        assertTrue(src.contains("setResult(Activity.RESULT_OK, buildReplaceResultIntent(latestResult))"));
        assertTrue(src.contains("AiRouterClient.generateSummaryWithoutTools"));
    }

    // ==================== 2. ShareIntakeHelper 测试 ====================

    @Test
    public void shareIntakeClassifiesMultiImagePdfShortLinkRunsOcrAndPreservesPocketPhotos() throws Exception {
        // 1. 分流判定：单图、多图、PDF、混合、短链/网页、纯文本
        assertEquals(ShareIntakeHelper.ShareCategory.SINGLE_IMAGE,
                ShareIntakeHelper.classifyShare(Intent.ACTION_SEND, "image/jpeg", "", Collections.singletonList("a.jpg")));
        assertEquals(ShareIntakeHelper.ShareCategory.MULTI_IMAGE,
                ShareIntakeHelper.classifyShare(Intent.ACTION_SEND_MULTIPLE, "image/*", "", Arrays.asList("1.jpg", "2.png", "3.webp")));
        assertEquals(ShareIntakeHelper.ShareCategory.PDF_DOCUMENT,
                ShareIntakeHelper.classifyShare(Intent.ACTION_SEND, "application/pdf", "", Collections.singletonList("report.pdf")));
        assertEquals(ShareIntakeHelper.ShareCategory.MIXED_MEDIA,
                ShareIntakeHelper.classifyShare(Intent.ACTION_SEND_MULTIPLE, "*/*", "", Arrays.asList("1.jpg", "spec.pdf")));
        assertEquals(ShareIntakeHelper.ShareCategory.LINK_WEB,
                ShareIntakeHelper.classifyShare(Intent.ACTION_SEND, "text/plain",
                        "推荐这个攻略 http://xhslink.com/a/Demo123 复制打开", Collections.emptyList()));
        assertEquals(ShareIntakeHelper.ShareCategory.TEXT_PLAIN,
                ShareIntakeHelper.classifyShare(Intent.ACTION_SEND, "text/plain",
                        "明天记得带实验记录本", Collections.emptyList()));

        assertTrue(ShareIntakeHelper.isLikelyShortLink("http://xhslink.com/a/Demo123"));
        assertTrue(ShareIntakeHelper.isLikelyShortLink("https://v.douyin.com/iRNB123/"));
        assertTrue(ShareIntakeHelper.isLikelyShortLink("https://b23.tv/abcdef"));
        assertFalse(ShareIntakeHelper.isLikelyShortLink("https://example.com/articles/long-page"));

        // 2. 端到端本地临时目录测试：多图 + PDF 封装、短链解析、离线中文识字、随备忘留存原图
        File tmpDir = Files.createTempDirectory("sm_share_intake_test").toFile();
        File srcDir = new File(tmpDir, "incoming");
        File mediaDir = new File(tmpDir, ChatAttachmentMedia.MEDIA_DIR_NAME);
        File filesDir = new File(tmpDir, "app_files");
        //noinspection ResultOfMethodCallIgnored
        srcDir.mkdirs();
        //noinspection ResultOfMethodCallIgnored
        filesDir.mkdirs();

        try {
            File img1 = writeTempFile(srcDir, "receipt_1.jpg", new byte[]{(byte) 0xFF, (byte) 0xD8, 0x01, 0x02});
            File img2 = writeTempFile(srcDir, "receipt_2.jpg", new byte[]{(byte) 0xFF, (byte) 0xD8, 0x03, 0x04});
            File pdf1 = writeTempFile(srcDir, "paper.pdf", "%PDF-1.7\nhello".getBytes(StandardCharsets.UTF_8));

            // 2a. 多图封装 + 离线中文识字入口 + 备忘录原图留存
            ShareIntakeHelper.SharePayload multiImgPayload = ShareIntakeHelper.buildPayloadFromLocalFiles(
                    mediaDir,
                    "报销发票两张",
                    "",
                    Arrays.asList(img1, img2),
                    null
            );
            assertEquals(ShareIntakeHelper.ShareCategory.MULTI_IMAGE, multiImgPayload.category);
            assertEquals(2, multiImgPayload.attachments.size());
            assertEquals(2, multiImgPayload.imagePaths.size());
            assertTrue("Image shares must expose offline Chinese OCR entry", multiImgPayload.supportsOfflineOcr);
            assertFalse(multiImgPayload.primaryImageBase64.isEmpty());

            List<ShareIntakeHelper.IntakeAction> imgActions =
                    ShareIntakeHelper.buildShareIntakeActions(multiImgPayload, true, true);
            assertEquals(ShareIntakeHelper.IntakeAction.ID_OFFLINE_OCR, imgActions.get(0).id);
            assertEquals("离线中文识字", imgActions.get(0).label);
            assertTrue(imgActions.stream().anyMatch(a -> a.label.contains("留存原图")));

            // 模拟离线中文识字（零云端外发）
            ShareIntakeHelper.BatchOcrSummary ocr = ShareIntakeHelper.runOfflineChineseOcrSync(
                    null,
                    multiImgPayload.imagePaths,
                    (ctx, file, timeoutMs) -> LocalOcrEngine.OcrResult.success(
                            "mlkit-chinese-offline",
                            38L,
                            Collections.singletonList(new LocalOcrEngine.OcrLine(
                                    "发票金额：¥128.50 (" + file.getName() + ")", 10, 20, 300, 60))
                    )
            );
            assertTrue(ocr.ok);
            assertEquals(2, ocr.totalImages);
            assertEquals(2, ocr.recognizedImages);
            assertTrue(ocr.combinedText.contains("【图 1】"));
            assertTrue(ocr.combinedText.contains("【图 2】"));
            assertTrue(ocr.combinedText.contains("发票金额：¥128.50"));

            // 随备忘录落盘留存原图：即使删掉 chat_media 临时文件，pocket_media 里的原图仍完好存在
            Context isolatedCtx = createIsolatedContext(filesDir, new HashMap<>());
            ShareIntakeHelper.PocketSaveResult saved = ShareIntakeHelper.saveShareToPocketToDir(
                    filesDir, isolatedCtx, multiImgPayload, ocr.combinedText);
            assertTrue(saved.ok);
            assertEquals(2, saved.preservedAttachments.size());
            assertTrue(saved.note.contains("离线识字摘要"));
            assertTrue(saved.note.contains("发票金额：¥128.50"));

            // 删除最初 chat_media 拷贝，核验备忘独立留存图依然完整
            for (String p : multiImgPayload.imagePaths) {
                //noinspection ResultOfMethodCallIgnored
                new File(p).delete();
            }
            List<HarnessSessionStore.Attachment> reloadedPocketAtts =
                    ShareIntakeHelper.loadPocketAttachmentsFromDir(filesDir, saved.pocketItemId);
            assertEquals(2, reloadedPocketAtts.size());
            for (HarnessSessionStore.Attachment att : reloadedPocketAtts) {
                File f = new File(att.localPath);
                assertTrue("Pocket preserved photo must exist independently: " + att.localPath, f.isFile());
                assertTrue(att.localPath.contains(ShareIntakeHelper.POCKET_MEDIA_DIR_NAME));
            }
            JSONArray pocketItems = DualMemoryVault.loadPocketItems(isolatedCtx, true);
            assertEquals(1, pocketItems.length());
            assertTrue(pocketItems.getJSONObject(0).optString("note").contains("已随备忘留存附件 2 份"));

            // 2b. PDF 封装
            ShareIntakeHelper.SharePayload pdfPayload = ShareIntakeHelper.buildPayloadFromLocalFiles(
                    mediaDir,
                    "",
                    "请帮我读一下这份论文",
                    Collections.singletonList(pdf1),
                    null
            );
            assertEquals(ShareIntakeHelper.ShareCategory.PDF_DOCUMENT, pdfPayload.category);
            assertEquals(1, pdfPayload.pdfPaths.size());
            assertFalse(pdfPayload.supportsOfflineOcr);
            assertEquals(HarnessSessionStore.Attachment.KIND_PDF, pdfPayload.attachments.get(0).kind);
            assertEquals("paper.pdf", pdfPayload.attachments.get(0).displayName);

            // 2c. 短链自动调用 ShareLinkResolver 提取纯净标题与正文摘要
            ShareIntakeHelper.SharePayload linkPayload = ShareIntakeHelper.buildPayloadFromLocalFiles(
                    mediaDir,
                    "",
                    "快看这篇攻略 https://xhslink.com/a/abc999 ，非常实用！",
                    Collections.emptyList(),
                    rawUrl -> {
                        JSONObject parsed = ShareLinkResolver.parseHtmlSummary(
                                "<html><head><title>杭州三日游避坑指南</title>"
                                        + "<meta name=\"description\" content=\"西湖早起路线与地铁换乘实测\"/>"
                                        + "</head><body><p>第一天建议 7 点半到断桥。</p></body></html>"
                        );
                        try {
                            parsed.put("ok", true);
                            parsed.put("originalUrl", rawUrl);
                            parsed.put("finalUrl", "https://www.xiaohongshu.com/discovery/item/123456");
                        } catch (Throwable ignored) {}
                        return parsed;
                    }
            );
            assertEquals(ShareIntakeHelper.ShareCategory.LINK_WEB, linkPayload.category);
            assertTrue(linkPayload.hasWebLink);
            assertNotNull(linkPayload.linkDigest);
            assertTrue(linkPayload.linkDigest.ok);
            assertEquals("杭州三日游避坑指南", linkPayload.linkDigest.title);
            assertTrue(linkPayload.linkDigest.description.contains("西湖早起路线"));
            assertTrue(linkPayload.previewTitle.contains("杭州三日游避坑指南"));
            assertTrue(linkPayload.buildAiPrompt("").contains("杭州三日游避坑指南"));

            // 源码零彩色 Emoji
            String helperSrc = readRepoFile("app/src/main/java/io/github/shellmind/ShareIntakeHelper.java");
            assertFalse("ShareIntakeHelper must contain zero color emoji", MonoIcons.containsColorEmoji(helperSrc));
        } finally {
            deleteTree(tmpDir);
        }
    }

    // ==================== 3. QuickSceneVault 测试 ====================

    @Test
    public void quickSceneVaultProvidesSixPresetsCrudReorderAndStrictJsonValidation() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_quick_scene_test").toFile();
        try {
            Context ctx = createIsolatedContext(tmpDir, new HashMap<>());

            // 1. 首次读取自动预置 6 条高频自然语言模板
            List<QuickSceneVault.SceneCard> initial = QuickSceneVault.listScenes(ctx);
            assertEquals(6, initial.size());
            assertEquals(
                    Arrays.asList(
                            "早间通知与进度简报",
                            "拍图解题翻译",
                            "润色我剪贴板的文字",
                            "帮我记条待办",
                            "查看今天取件码与行程",
                            "查电脑最新进展"
                    ),
                    Arrays.asList(
                            initial.get(0).title,
                            initial.get(1).title,
                            initial.get(2).title,
                            initial.get(3).title,
                            initial.get(4).title,
                            initial.get(5).title
                    )
            );

            // 2. Create
            QuickSceneVault.SceneCard added = QuickSceneVault.addScene(
                    ctx, "晚间复盘小结", "帮我整理今天完成的事项和明天优先待办。", "复盘", "chat");
            assertNotNull(added);
            assertEquals(7, QuickSceneVault.listScenes(ctx).size());
            assertEquals("晚间复盘小结", QuickSceneVault.getSceneById(ctx, added.id).title);

            // 3. Update
            QuickSceneVault.SceneCard updated = QuickSceneVault.updateScene(
                    ctx, added.id, "睡前复盘清单", "汇总今天已办并列 3 条明日优先任务。", "日常复盘", "chat");
            assertNotNull(updated);
            assertEquals("睡前复盘清单", QuickSceneVault.getSceneById(ctx, added.id).title);
            assertEquals("汇总今天已办并列 3 条明日优先任务。", QuickSceneVault.getSceneById(ctx, added.id).prompt);

            // 4. Move 排序（把最后一条移到第 0 位）
            assertTrue(QuickSceneVault.moveScene(ctx, 6, 0));
            List<QuickSceneVault.SceneCard> afterMove = QuickSceneVault.listScenes(ctx);
            assertEquals(added.id, afterMove.get(0).id);
            assertEquals(0, afterMove.get(0).sortOrder);
            assertEquals(1, afterMove.get(1).sortOrder);

            // 5. 按指定 ID 列表排序
            assertTrue(QuickSceneVault.reorderByIds(ctx, Arrays.asList(
                    "preset_desktop_progress", "preset_pickup_schedule", added.id)));
            List<QuickSceneVault.SceneCard> afterReorder = QuickSceneVault.listScenes(ctx);
            assertEquals("preset_desktop_progress", afterReorder.get(0).id);
            assertEquals("preset_pickup_schedule", afterReorder.get(1).id);
            assertEquals(added.id, afterReorder.get(2).id);
            assertEquals(7, afterReorder.size());

            // 6. Delete
            assertTrue(QuickSceneVault.deleteScene(ctx, added.id));
            assertNull(QuickSceneVault.getSceneById(ctx, added.id));
            assertEquals(6, QuickSceneVault.listScenes(ctx).size());

            // 7. JSON 校验与导入导出
            String exported = QuickSceneVault.exportToJson(ctx);
            QuickSceneVault.ValidationResult valid = QuickSceneVault.validateSceneJson(exported);
            assertTrue(valid.ok);
            assertEquals(6, valid.scenes.size());

            assertFalse(QuickSceneVault.validateSceneJson("").ok);
            assertFalse(QuickSceneVault.validateSceneJson("{not-an-array}").ok);
            assertFalse(QuickSceneVault.validateSceneJson("[]").ok);
            assertFalse(QuickSceneVault.validateSceneJson("[{\"id\":\"a\",\"title\":\"\",\"prompt\":\"hello\"}]").ok);
            assertFalse(QuickSceneVault.validateSceneJson(
                    "[{\"id\":\"dup\",\"title\":\"A\",\"prompt\":\"p1\"},{\"id\":\"dup\",\"title\":\"B\",\"prompt\":\"p2\"}]").ok);

            // 恢复默认
            List<QuickSceneVault.SceneCard> reset = QuickSceneVault.resetToDefaults(ctx);
            assertEquals("早间通知与进度简报", reset.get(0).title);

            String vaultSrc = readRepoFile("app/src/main/java/io/github/shellmind/QuickSceneVault.java");
            assertFalse("QuickSceneVault must contain zero color emoji", MonoIcons.containsColorEmoji(vaultSrc));
        } finally {
            deleteTree(tmpDir);
        }
    }

    // ==================== 4. ExecutionGuard 单句隐私硬锁测试 ====================

    @Test
    public void executionGuardSinglePhraseLocalOnlyLocksCloudTraffic() throws Exception {
        // 单说指定隐私禁传口令必须全部触发 localOnly 硬锁
        String[] mustLockPhrases = {
                "别传到网上",
                "别传到网上！",
                "只在本机处理",
                "仅本机处理",
                "别发云端",
                "别发到云端",
                "本地离线处理",
                "别传到网上，只在本机处理",
                "帮我记条账单，别传到网上"
        };
        for (String phrase : mustLockPhrases) {
            assertTrue("Phrase must trigger localOnly hard lock: " + phrase,
                    ExecutionGuard.detectExplicitLocalOnlyConstraint(phrase));
            assertTrue("shouldEnforceLocalOnly must return true for: " + phrase,
                    ExecutionGuard.shouldEnforceLocalOnly(false, phrase));
        }

        // 混合跨端/联网任务依然不误锁整回合（兼容既有回归测试）
        assertFalse(ExecutionGuard.detectExplicitLocalOnlyConstraint("这个截图别上传，帮我改下电脑代码"));
        assertFalse(ExecutionGuard.detectExplicitLocalOnlyConstraint("不要联网查资料，直接帮我润色这段话"));
        assertFalse(ExecutionGuard.detectExplicitLocalOnlyConstraint("帮我查一下明天的天气"));

        // 物理阻断验证：单说「别传到网上」开启的回合在到达网络前抛出 LocalOnlyBlockedException 且 0 连接命中
        File tmpDir = Files.createTempDirectory("sm_guard_part1_test").toFile();
        final AtomicBoolean running = new AtomicBoolean(true);
        final AtomicInteger hits = new AtomicInteger(0);
        final ServerSocket trapServer = new ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"));
        Thread serverThread = new Thread(() -> {
            while (running.get() && !trapServer.isClosed()) {
                try (Socket s = trapServer.accept()) {
                    hits.incrementAndGet();
                } catch (Throwable ignored) {}
            }
        }, "sm-part1-trap");
        serverThread.setDaemon(true);
        serverThread.start();

        try {
            Context ctx = createIsolatedContext(tmpDir, new HashMap<>());
            ModelProfileManager.resetCacheForTest();
            String trapUrl = "http://127.0.0.1:" + trapServer.getLocalPort() + "/v1";
            ModelProfileManager.saveCredentialsAndEndpoint(
                    ctx, "primary", "测试云端", trapUrl,
                    ModelProfileManager.PROTO_OPENAI, "deepseek-chat", "sk-test-key");

            boolean localOnly = ExecutionGuard.shouldEnforceLocalOnly(false, "别传到网上");
            assertTrue(localOnly);
            ExecutionGuard.ExecutionContext turn = ExecutionGuard.beginTurn(localOnly);
            ExecutionGuard.bindThreadTurn(turn);

            JSONArray history = new JSONArray().put(new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", "别传到网上"))));

            boolean blocked = false;
            try {
                AiRouterClient.generateWithFailover(
                        ctx, trapUrl, "sk-test-key", "deepseek-chat", "LOW",
                        "local", "{}", history, false, "别传到网上", 1);
            } catch (ExecutionGuard.LocalOnlyBlockedException ex) {
                blocked = true;
            }
            assertTrue("Cloud request must be physically blocked", blocked);
            assertEquals(0, hits.get());
        } finally {
            ExecutionGuard.unbindThreadTurn();
            running.set(false);
            try { trapServer.close(); } catch (Throwable ignored) {}
            deleteTree(tmpDir);
        }
    }

    // ==================== 5. DesktopReportActivity 开发者门控测试 ====================

    @Test
    public void desktopReportActivityStrictlyGatesPairedUpdateBehindDeveloperMode() throws Exception {
        File tmpDir = Files.createTempDirectory("sm_report_gate_test").toFile();
        try {
            Context ctx = createIsolatedContext(tmpDir, new HashMap<>());
            PairedUpdate.Manifest newerOffer = new PairedUpdate.Manifest(new JSONObject()
                    .put("ok", true)
                    .put("packageName", BuildConfig.APPLICATION_ID)
                    .put("versionName", "9.9.9")
                    .put("versionCode", 999)
                    .put("size", 4 * 1024 * 1024)
                    .put("sha256", "b".repeat(64)));

            // 默认普通用户模式关闭：所有 PairedUpdate 入口不可见且不可触发
            assertFalse(ConfigManager.isDeveloperModeEnabled(ctx));
            assertFalse(DesktopReportActivity.shouldShowPairedUpdateControls(ctx));
            assertFalse(DesktopReportActivity.shouldShowPairedUpdateControls(false));
            assertFalse(DesktopReportActivity.canTriggerPairedUpdate(false, null));
            assertFalse(DesktopReportActivity.canTriggerPairedUpdate(false, newerOffer));

            // 开启开发者模式后解锁
            ConfigManager.setDeveloperModeEnabled(ctx, true);
            assertTrue(DesktopReportActivity.shouldShowPairedUpdateControls(ctx));
            assertTrue(DesktopReportActivity.canTriggerPairedUpdate(true, null));
            assertTrue(DesktopReportActivity.canTriggerPairedUpdate(true, newerOffer));

            // 源码层门控守卫：顶栏按钮、列表卡片与详情弹窗全受 ConfigManager.isDeveloperModeEnabled(this) 控制
            String reportSrc = readRepoFile("app/src/main/java/io/github/shellmind/DesktopReportActivity.java");
            assertTrue(reportSrc.contains("ConfigManager.isDeveloperModeEnabled(this)"));
            assertTrue(reportSrc.contains("headUpdateButton.setVisibility(ConfigManager.isDeveloperModeEnabled(this) ? View.VISIBLE : View.GONE)"));
            assertTrue(reportSrc.contains("if(developerMode && report.update!=null)"));
            assertTrue(reportSrc.contains("if(developerMode && report.update==null)builder.setNeutralButton(\"检查更新\""));

            // 确认源码里每一处 PairedUpdate.show 之前都有开发者模式判断保护
            int idx = 0;
            int showCount = 0;
            while ((idx = reportSrc.indexOf("PairedUpdate.show(", idx)) >= 0) {
                showCount++;
                String windowBefore = reportSrc.substring(Math.max(0, idx - 260), idx);
                assertTrue("Every PairedUpdate.show call in DesktopReportActivity must be gated by isDeveloperModeEnabled",
                        windowBefore.contains("ConfigManager.isDeveloperModeEnabled(this)"));
                idx += "PairedUpdate.show(".length();
            }
            assertEquals("Expected 3 gated PairedUpdate.show call sites in DesktopReportActivity", 3, showCount);
        } finally {
            deleteTree(tmpDir);
        }
    }

    // ==================== 6. WirelessPairingWizardDialog 零黑话 & 桌面小组件测试 ====================

    @Test
    public void wirelessPairingWizardHasZeroEngineeringJargonAndQuickWidgetIsReady() throws Exception {
        String wizardSrc = readRepoFile("app/src/main/java/io/github/shellmind/WirelessPairingWizardDialog.java");
        assertFalse("WirelessPairingWizardDialog must NOT contain uid=2000",
                wizardSrc.contains("uid=2000"));
        assertFalse("WirelessPairingWizardDialog must NOT contain displayId=",
                wizardSrc.contains("displayId="));
        assertFalse("WirelessPairingWizardDialog must NOT contain VirtualDisplay",
                wizardSrc.contains("VirtualDisplay"));

        // 即使底层返回带技术词的诊断，也必须清洗成大白话
        String cleanedCard = WirelessPairingWizardDialog.formatBgDisplayStatusCard(
                "内置高权限服务 (uid=2000)", 4, "VirtualDisplay displayId=4 ready via sm_shz_hub");
        assertFalse(cleanedCard.contains("uid=2000"));
        assertFalse(cleanedCard.contains("displayId="));
        assertFalse(cleanedCard.contains("VirtualDisplay"));
        assertFalse(cleanedCard.contains("sm_shz_hub"));
        assertTrue(cleanedCard.contains("已就绪并运行中"));

        String cleanedFeedback = WirelessPairingWizardDialog.formatBgDisplayTestFeedback(
                true, "VirtualDisplay displayId=7 created");
        assertFalse(cleanedFeedback.contains("VirtualDisplay"));
        assertFalse(cleanedFeedback.contains("displayId="));
        assertTrue(cleanedFeedback.contains("后台小窗测试通过"));

        // 4×1 桌面小组件：4 枚按钮、纯暖纸白/森林青视觉与零彩色 Emoji
        assertEquals(Arrays.asList("语音", "识屏", "边看边问", "记事"),
                ShellMindQuickWidgetProvider.ORDERED_LABELS);
        assertEquals(4, ShellMindQuickWidgetProvider.ORDERED_FEATURES.size());
        assertEquals("语音", ShellMindQuickWidgetProvider.describeFeatureLabel(ShellMindQuickWidgetProvider.FEATURE_VOICE));
        assertEquals("识屏", ShellMindQuickWidgetProvider.describeFeatureLabel(ShellMindQuickWidgetProvider.FEATURE_SCREEN_OCR));
        assertEquals("边看边问", ShellMindQuickWidgetProvider.describeFeatureLabel(ShellMindQuickWidgetProvider.FEATURE_ASK_WITH_SCREEN));
        assertEquals("记事", ShellMindQuickWidgetProvider.describeFeatureLabel(ShellMindQuickWidgetProvider.FEATURE_QUICK_NOTE));

        String widgetLayout = readRepoFile("app/src/main/res/layout/widget_shellmind_quick.xml");
        assertTrue(widgetLayout.contains("android:text=\"语音\""));
        assertTrue(widgetLayout.contains("android:text=\"识屏\""));
        assertTrue(widgetLayout.contains("android:text=\"边看边问\""));
        assertTrue(widgetLayout.contains("android:text=\"记事\""));
        assertFalse("Widget layout must contain zero color emoji", MonoIcons.containsColorEmoji(widgetLayout));

        String widgetInfo = readRepoFile("app/src/main/res/xml/widget_shellmind_quick_info.xml");
        assertTrue(widgetInfo.contains("android:targetCellWidth=\"4\""));
        assertTrue(widgetInfo.contains("android:targetCellHeight=\"1\""));
        assertTrue(widgetInfo.contains("@layout/widget_shellmind_quick"));

        String widgetSrc = readRepoFile("app/src/main/java/io/github/shellmind/ShellMindQuickWidgetProvider.java");
        assertFalse("Widget provider must contain zero color emoji", MonoIcons.containsColorEmoji(widgetSrc));
    }

    // ==================== 测试夹具 ====================

    private static File resolveRepoRoot() {
        File[] candidates = {new File("."), new File(".."), new File("../..")};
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

    private static File writeTempFile(File dir, String name, byte[] bytes) throws Exception {
        File f = new File(dir, name);
        try (FileOutputStream fos = new FileOutputStream(f)) {
            fos.write(bytes);
        }
        return f;
    }

    private static Context createIsolatedContext(File dir, Map<String, Object> prefStore) {
        SharedPreferences.Editor editor = (SharedPreferences.Editor) Proxy.newProxyInstance(
                SharedPreferences.Editor.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.Editor.class},
                (proxy, method, args) -> {
                    String n = method.getName();
                    if ("putString".equals(n)) { prefStore.put((String) args[0], args[1]); return proxy; }
                    if ("putBoolean".equals(n)) { prefStore.put((String) args[0], args[1]); return proxy; }
                    if ("putLong".equals(n)) { prefStore.put((String) args[0], args[1]); return proxy; }
                    if ("putInt".equals(n)) { prefStore.put((String) args[0], args[1]); return proxy; }
                    if ("remove".equals(n)) { prefStore.remove((String) args[0]); return proxy; }
                    if ("clear".equals(n)) { prefStore.clear(); return proxy; }
                    if ("commit".equals(n)) return true;
                    return null;
                });
        SharedPreferences sp = (SharedPreferences) Proxy.newProxyInstance(
                SharedPreferences.class.getClassLoader(),
                new Class<?>[]{SharedPreferences.class},
                (proxy, method, args) -> {
                    String n = method.getName();
                    if ("edit".equals(n)) return editor;
                    if ("contains".equals(n)) return prefStore.containsKey((String) args[0]);
                    if ("getString".equals(n)) {
                        Object v = prefStore.get((String) args[0]);
                        return v instanceof String ? v : args[1];
                    }
                    if ("getBoolean".equals(n)) {
                        Object v = prefStore.get((String) args[0]);
                        return v instanceof Boolean ? v : args[1];
                    }
                    if ("getLong".equals(n)) {
                        Object v = prefStore.get((String) args[0]);
                        return v instanceof Long ? v : args[1];
                    }
                    if ("getInt".equals(n)) {
                        Object v = prefStore.get((String) args[0]);
                        return v instanceof Integer ? v : args[1];
                    }
                    return null;
                });
        return new ContextWrapper(null) {
            @Override public SharedPreferences getSharedPreferences(String name, int mode) { return sp; }
            @Override public File getFilesDir() { return dir; }
            @Override public File getNoBackupFilesDir() { return new File(dir, "no_backup"); }
            @Override public Context getApplicationContext() { return this; }
            @Override public String getPackageName() { return BuildConfig.APPLICATION_ID; }
        };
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
}
