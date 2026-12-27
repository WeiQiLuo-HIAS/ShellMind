package io.github.shellmind;

import android.content.Context;
import android.graphics.Bitmap;

import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.*;

/**
 * ShellMind v4.2.2 第二波本地免费离线中文 OCR 引擎与虚拟屏兜底纯 JVM 单元测试：
 * 1. LocalOcrEngine 结构化输出、阅读顺序排序与紧凑坐标节点 JSON；
 * 2. 长边 <= 1280px 等比缩放、采样率与边界框精确还原；
 * 3. 可插拔 OcrProvider 切换、硬超时保护与异常兜底；
 * 4. 虚拟副屏稀疏触发阈值与敏感支付/银行/密码屏禁 OCR 门控（含 OCR 后二次敏感阻断）；
 * 5. 快照与 ScrollCollectAccumulator 融合 OCR 行去重、触底、关键词停与无图优先闭环；
 * 6. AiRouterClient、shellmind_control(inspect_capabilities) 与 Companion Manifest 能力暴露及源码净度守卫。
 */
public class ShellMindV422LocalOcrTest {

    @After
    public void tearDown() {
        LocalOcrEngine.resetToDefaultProvider();
    }

    @Test
    public void ocrResultCompactNodesJsonAndReadingOrder() throws Exception {
        List<LocalOcrEngine.OcrLine> unsorted = Arrays.asList(
                new LocalOcrEngine.OcrLine("取件码 8-2-1099", 40, 260, 420, 310),
                new LocalOcrEngine.OcrLine("298元", 380, 102, 520, 152),
                new LocalOcrEngine.OcrLine("  云澜湾温泉  ", 40, 100, 320, 150),
                new LocalOcrEngine.OcrLine("   ", 0, 0, 10, 10)
        );

        LocalOcrEngine.OcrResult res = LocalOcrEngine.OcrResult.success("mlkit-chinese-offline", 136L, unsorted);
        assertTrue(res.ok);
        assertEquals("mlkit-chinese-offline", res.engineName);
        assertEquals(136L, res.elapsedMs);
        assertEquals(3, res.lineCount());
        assertTrue(res.hasReadableText());
        assertEquals("云澜湾温泉", res.lines.get(0).text);
        assertEquals("298元", res.lines.get(1).text);
        assertEquals("取件码 8-2-1099", res.lines.get(2).text);

        assertEquals(180, res.lines.get(0).centerX());
        assertEquals(125, res.lines.get(0).centerY());
        assertEquals("云澜湾温泉 [180,125]", res.lines.get(0).toDigestLabel());
        assertEquals("云澜湾温泉\n298元\n取件码 8-2-1099", res.compactText);

        JSONObject compact = LocalOcrEngine.toCompactNodesJson(res);
        assertTrue(compact.optBoolean("ok", false));
        assertEquals("ocr_fallback", compact.optString("source"));
        assertEquals("mlkit-chinese-offline", compact.optString("engineName"));
        assertEquals(3, compact.optInt("lineCount"));
        assertEquals(3, compact.optInt("nodeCount"));
        JSONArray nodes = compact.getJSONArray("nodes");
        assertEquals(3, nodes.length());
        JSONObject firstNode = nodes.getJSONObject(0);
        assertEquals("云澜湾温泉", firstNode.getString("text"));
        assertEquals(180, firstNode.getInt("cx"));
        assertEquals(125, firstNode.getInt("cy"));
        assertEquals("local_ocr", firstNode.getString("source"));
        JSONArray digest = compact.getJSONArray("pageDigest");
        assertEquals("云澜湾温泉 [180,125]", digest.getString(0));
        assertEquals("取件码 8-2-1099 [230,285]", digest.getString(2));
    }

    @Test
    public void scalingDimensionsAndCoordinateBackProjection() {
        // 小图不缩放
        int[] unchanged = LocalOcrEngine.computeScaledDimensions(720, 1200, 1280);
        assertArrayEquals(new int[]{720, 1200}, unchanged);

        // 大图等比缩到长边 <= 1280
        int[] portrait = LocalOcrEngine.computeScaledDimensions(1440, 3200, 1280);
        assertEquals(576, portrait[0]);
        assertEquals(1280, portrait[1]);

        int[] landscape = LocalOcrEngine.computeScaledDimensions(2560, 1440, 1280);
        assertEquals(1280, landscape[0]);
        assertEquals(720, landscape[1]);

        // 采样率 2 的幂计算
        assertEquals(1, LocalOcrEngine.computeInSampleSize(1080, 1920, 1280));
        assertEquals(2, LocalOcrEngine.computeInSampleSize(2400, 3200, 1280));
        assertEquals(4, LocalOcrEngine.computeInSampleSize(4000, 6000, 1280));

        // 缩放图坐标系精确还原到虚拟副屏逻辑坐标 (720x1600)
        int[] restored = LocalOcrEngine.scaleRectBack(100, 200, 300, 260, 576, 1280, 720, 1600);
        assertArrayEquals(new int[]{125, 250, 375, 325}, restored);

        LocalOcrEngine.OcrResult raw = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 95L,
                Collections.singletonList(new LocalOcrEngine.OcrLine("立即预订", 100, 200, 300, 260)));
        LocalOcrEngine.OcrResult mapped = LocalOcrEngine.rescaleResultBounds(raw, 576, 1280, 720, 1600);
        assertEquals(1, mapped.lineCount());
        assertEquals(125, mapped.lines.get(0).left);
        assertEquals(250, mapped.lines.get(0).top);
        assertEquals(375, mapped.lines.get(0).right);
        assertEquals(325, mapped.lines.get(0).bottom);
        assertEquals(250, mapped.lines.get(0).centerX());
        assertEquals(287, mapped.lines.get(0).centerY());
    }

    @Test
    public void pluggableProviderSwitchTimeoutAndErrorGuards() {
        assertEquals(LocalOcrEngine.DEFAULT_ENGINE_NAME, LocalOcrEngine.getActiveEngineName());
        assertTrue("Bundled ML Kit Chinese OCR classes must be present", LocalOcrEngine.isAvailable(null));

        // 注入可插拔替身（模拟切换其他开源 OCR 实现）
        final AtomicInteger hits = new AtomicInteger(0);
        LocalOcrEngine.setProvider(new LocalOcrEngine.OcrProvider() {
            @Override public String getEngineName() { return "custom-open-ocr-stub"; }
            @Override public boolean isAvailable(Context ctx) { return true; }
            @Override public LocalOcrEngine.OcrResult recognize(Context ctx, Bitmap bitmap, long timeoutMs) {
                hits.incrementAndGet();
                return LocalOcrEngine.OcrResult.success(
                        getEngineName(), 22L,
                        Arrays.asList(
                                new LocalOcrEngine.OcrLine("西湖断桥门票 免费", 30, 80, 480, 130),
                                new LocalOcrEngine.OcrLine("开放时间 06:00-22:00", 30, 160, 520, 210)));
            }
        });
        assertEquals("custom-open-ocr-stub", LocalOcrEngine.getActiveEngineName());

        // 确定性验证可插拔替身在工作线程执行成功
        LocalOcrEngine.OcrResult okRes = LocalOcrEngine.executeProviderWithTimeout(
                LocalOcrEngine.getActiveProvider(), null, null, 1500L);
        assertTrue(okRes.ok);
        assertEquals(1, hits.get());
        assertEquals("custom-open-ocr-stub", okRes.engineName);
        assertEquals(2, okRes.lineCount());
        assertTrue(okRes.compactText.contains("西湖断桥门票 免费"));

        // null Bitmap 与不存在图片文件的安全兜底
        LocalOcrEngine.OcrResult nullBmpRes = LocalOcrEngine.recognizeBitmapSync(null, null, 1000L);
        assertFalse(nullBmpRes.ok);
        assertEquals("null_bitmap", nullBmpRes.error);

        LocalOcrEngine.OcrResult missingFileRes = LocalOcrEngine.recognizeImageFileSync(
                null, new File("non_existent_ocr_sample_12345.png"), 1000L);
        assertFalse(missingFileRes.ok);
        assertEquals("image_file_not_found", missingFileRes.error);

        // 超时参数夹紧 + 硬超时中断保护（300ms 拦截 1500ms 阻塞任务）
        assertEquals(LocalOcrEngine.DEFAULT_TIMEOUT_MS, LocalOcrEngine.clampTimeoutMs(0L));
        assertEquals(LocalOcrEngine.MIN_TIMEOUT_MS, LocalOcrEngine.clampTimeoutMs(50L));
        assertEquals(LocalOcrEngine.MAX_TIMEOUT_MS, LocalOcrEngine.clampTimeoutMs(99999L));

        LocalOcrEngine.setProvider(new LocalOcrEngine.OcrProvider() {
            @Override public String getEngineName() { return "slow-ocr-provider"; }
            @Override public boolean isAvailable(Context ctx) { return true; }
            @Override public LocalOcrEngine.OcrResult recognize(Context ctx, Bitmap bitmap, long timeoutMs) {
                try {
                    Thread.sleep(1500L);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                return LocalOcrEngine.OcrResult.success(getEngineName(), 1500L, Collections.emptyList());
            }
        });
        long t0 = System.currentTimeMillis();
        LocalOcrEngine.OcrResult timeoutRes = LocalOcrEngine.executeProviderWithTimeout(
                LocalOcrEngine.getActiveProvider(), null, null, 300L);
        long cost = System.currentTimeMillis() - t0;
        assertFalse("Slow OCR provider must be interrupted by timeout guard", timeoutRes.ok);
        assertTrue(timeoutRes.error.contains("timeout"));
        assertTrue("Timeout guard should return promptly (< 1200ms), actual=" + cost, cost < 1200L);

        // 抛异常提供器的完整异常兜底
        LocalOcrEngine.setProvider(new LocalOcrEngine.OcrProvider() {
            @Override public String getEngineName() { return "broken-ocr-provider"; }
            @Override public boolean isAvailable(Context ctx) { return true; }
            @Override public LocalOcrEngine.OcrResult recognize(Context ctx, Bitmap bitmap, long timeoutMs) {
                throw new IllegalStateException("simulated_native_crash");
            }
        });
        LocalOcrEngine.OcrResult errRes = LocalOcrEngine.executeProviderWithTimeout(
                LocalOcrEngine.getActiveProvider(), null, null, 1000L);
        assertFalse(errRes.ok);
        assertTrue(errRes.error.contains("simulated_native_crash"));

        LocalOcrEngine.resetToDefaultProvider();
        assertEquals(LocalOcrEngine.DEFAULT_ENGINE_NAME, LocalOcrEngine.getActiveEngineName());
    }

    @Test
    public void sensitiveScreenAndSparsityOcrGuard() {
        // 1. 稀疏文本阈值（有效行 < 4 或总字符 < 24）
        assertTrue(BgVirtualDisplayManager.isTextTooSparseForAccessibilityOnly(Collections.emptyList()));
        assertTrue(BgVirtualDisplayManager.isTextTooSparseForAccessibilityOnly(
                Arrays.asList("首页", "商城", "我的"))); // 3 条 < 4
        assertTrue(BgVirtualDisplayManager.isTextTooSparseForAccessibilityOnly(
                Arrays.asList("首页", "分类", "购物车", "我的"))); // 4 条但仅 9 字 < 24
        assertFalse(BgVirtualDisplayManager.isTextTooSparseForAccessibilityOnly(
                Arrays.asList("云澜湾温泉双人票 ¥298", "周末通用免预约", "有效期至本月月底", "已售 2400+ 份")));

        // 2. 普通非敏感应用且节点稀疏 -> 允许触发 OCR 兜底
        assertTrue(BgVirtualDisplayManager.shouldTriggerOcrFallback(
                "normal", "com.example.travel", "旅行助手",
                AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, Collections.emptySet(),
                false, false, Collections.singletonList("筛选")));

        // 3. 支付密码拦截态 -> 绝不触发 OCR
        assertFalse("payment_blocked must NEVER trigger OCR",
                BgVirtualDisplayManager.shouldTriggerOcrFallback(
                        "payment_blocked", "com.example.travel", "旅行助手",
                        AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, Collections.emptySet(),
                        false, false, Collections.emptyList()));

        // 4. 仅凭泛金融/钱包词（未在用户隐私黑名单中）不再误杀 OCR 兜底
        assertTrue("Non-blacklisted app with generic wallet/finance label should allow OCR",
                BgVirtualDisplayManager.shouldTriggerOcrFallback(
                        "normal", "com.example.walletnotes", "账单与钱包笔记",
                        AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, Collections.emptySet(),
                        false, false, Collections.emptyList()));

        // 5. 用户显式隐私黑名单（包括银行 App）-> 绝不触发 OCR
        Set<String> customProtected = new HashSet<>(Arrays.asList("com.example.privatevault", "com.example.mobilebank"));
        assertFalse("Custom protected app must NEVER trigger OCR",
                BgVirtualDisplayManager.shouldTriggerOcrFallback(
                        "normal", "com.example.privatevault", "私密记账",
                        AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, customProtected,
                        false, false, Collections.emptyList()));
        assertFalse("Blacklisted banking app must NEVER trigger OCR",
                BgVirtualDisplayManager.shouldTriggerOcrFallback(
                        "normal", "com.example.mobilebank", "某某手机银行",
                        AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, customProtected,
                        false, false, Collections.emptyList()));

        // 6. 手动/自动隐身开启 -> 绝不触发 OCR
        assertFalse("Manual stealth active must NEVER trigger OCR",
                BgVirtualDisplayManager.shouldTriggerOcrFallback(
                        "normal", "com.example.travel", "旅行助手",
                        AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, Collections.emptySet(),
                        true, false, Collections.emptyList()));
        assertFalse("Auto stealth active must NEVER trigger OCR",
                BgVirtualDisplayManager.shouldTriggerOcrFallback(
                        "normal", "com.example.travel", "旅行助手",
                        AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, Collections.emptySet(),
                        false, true, Collections.emptyList()));

        // 7. 稀疏无障碍文本里包含密码敏感词 -> 绝不触发 OCR
        assertFalse("Password prompt in sparse a11y nodes must NEVER trigger OCR",
                BgVirtualDisplayManager.shouldTriggerOcrFallback(
                        "normal", "com.example.travel", "旅行助手",
                        AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT, Collections.emptySet(),
                        false, false, Collections.singletonList("请输入支付密码")));

        // 8. OCR 识别后二次敏感筛查
        LocalOcrEngine.OcrResult payOcr = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 90L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("请输入支付密码", 100, 200, 500, 260),
                        new LocalOcrEngine.OcrLine("安全键盘已启用", 120, 900, 480, 950)));
        assertTrue("OCR text containing PIN entry prompt must be blocked",
                BgVirtualDisplayManager.isOcrResultSensitive(payOcr));

        LocalOcrEngine.OcrResult normalOcr = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 90L,
                Collections.singletonList(
                        new LocalOcrEngine.OcrLine("云澜湾温泉 298元 取件码 8-2-1099", 40, 100, 620, 160)));
        assertFalse("Normal price/pickup text must pass secondary guard",
                BgVirtualDisplayManager.isOcrResultSensitive(normalOcr));
    }

    @Test
    public void snapshotAndScrollCollectMergeOcrWithDedupAndNoImageDefault() throws Exception {
        // 1. 快照融合 OCR 节点并产出统一风格的 pageDigest（带点击坐标）
        JSONObject sparseSnap = new JSONObject()
                .put("guardState", "normal")
                .put("package", "com.example.canvasmall")
                .put("nodeCount", 1)
                .put("nodes", new JSONArray()
                        .put(new JSONObject().put("text", "云澜湾温泉").put("click", true).put("cx", 180).put("cy", 125)));

        LocalOcrEngine.OcrResult snapOcr = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 118L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("云澜湾温泉", 40, 100, 320, 150),
                        new LocalOcrEngine.OcrLine("298元 含双人自助", 40, 180, 480, 230),
                        new LocalOcrEngine.OcrLine("立即查看", 460, 180, 640, 230)));

        JSONObject mergedSnap = BgVirtualDisplayManager.mergeOcrResultIntoSnapshot(sparseSnap, snapOcr);
        assertEquals("ocr_fallback", mergedSnap.optString("source"));
        assertTrue(mergedSnap.optBoolean("ocrFallbackUsed", false));
        assertEquals("重复的“云澜湾温泉”应自动去重，最终 3 个节点", 3, mergedSnap.optInt("nodeCount"));
        JSONArray digest = BgVirtualDisplayManager.buildCompactPageDigest(mergedSnap);
        assertEquals(3, digest.length());
        assertTrue(digest.toString().contains("298元 含双人自助 [260,205]"));
        assertTrue(digest.toString().contains("立即查看 [550,205]"));

        // 2. ScrollCollectAccumulator 多屏翻页融合 OCR 行去重 + 触底停止 + 零截图上传
        BgVirtualDisplayManager.ScrollCollectAccumulator acc =
                new BgVirtualDisplayManager.ScrollCollectAccumulator(200);

        LocalOcrEngine.OcrResult page1Ocr = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 110L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("云澜湾温泉 298元", 40, 100, 420, 150),
                        new LocalOcrEngine.OcrLine("清境温泉 328元", 40, 220, 420, 270),
                        new LocalOcrEngine.OcrLine("取件码 8-2-1099", 40, 340, 420, 390)));
        int added1 = acc.mergePageWithOcrFallback(Collections.emptyList(), page1Ocr, null);
        assertEquals(3, added1);
        assertTrue(acc.usedOcrFallback());
        assertEquals("ocr_fallback", acc.resolveSourceLabel());
        assertEquals(1, acc.ocrFallbackPages);
        assertEquals(3, acc.ocrExtractedLines);
        assertEquals(3, acc.toOcrNodesJsonArray().length());

        // 第 2 页含重复项（标点空格不同）+ 1 条新商品
        LocalOcrEngine.OcrResult page2Ocr = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 105L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("云澜湾温泉298元", 40, 100, 420, 150),
                        new LocalOcrEngine.OcrLine("竹林私汤 458元", 40, 220, 420, 270)));
        int added2 = acc.mergePageWithOcrFallback(Collections.singletonList("清境温泉 328元"), page2Ocr, null);
        assertEquals(1, added2);
        assertEquals(4, acc.getUniqueLinesCount());
        assertEquals(2, acc.ocrFallbackPages);

        // 连续两页无新增 -> 自动触底停
        assertEquals(0, acc.mergePageWithOcrFallback(Collections.emptyList(), page2Ocr, null));
        assertFalse(acc.reachedBottom);
        assertEquals(0, acc.mergePageWithOcrFallback(Collections.emptyList(), page2Ocr, null));
        assertTrue(acc.reachedBottom);
        assertTrue(acc.shouldStop());

        // 已有 OCR 提取文字 -> 默认绝不向云端传大图！
        assertFalse("With OCR-extracted text, scroll collect must NOT attach screenshots by default",
                BgVirtualDisplayManager.shouldAttachScrollCollectFallbackImage(
                        acc.getUniqueLinesCount(), new JSONObject()));

        // stopKeywords 对 OCR 行同样生效
        BgVirtualDisplayManager.ScrollCollectAccumulator kwAcc =
                new BgVirtualDisplayManager.ScrollCollectAccumulator(100);
        LocalOcrEngine.OcrResult endOcr = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 88L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("特惠套餐 199元", 20, 100, 320, 150),
                        new LocalOcrEngine.OcrLine("到底了，没有更多内容", 120, 500, 560, 550)));
        kwAcc.mergePageWithOcrFallback(Collections.emptyList(), endOcr, Collections.singletonList("没有更多"));
        assertTrue(kwAcc.shouldStop());
        assertEquals("没有更多", kwAcc.stoppedByKeyword);
    }

    @Test
    public void capabilitiesExposedToRouterControlAndManifestWithZeroJargonOrEmoji() throws Exception {
        // 1. AiRouterClient.buildDeviceCapabilitiesBrief 如实报告本地离线中文识字状态
        ConnectionStateEngine.Snapshot snap = ConnectionStateEngine.evaluate(
                ConnectionStateEngine.RawInputs.builder().build());
        String readyBrief = AiRouterClient.buildDeviceCapabilitiesBrief(
                snap, false, false, false, true, LocalOcrEngine.DEFAULT_ENGINE_NAME);
        assertTrue(readyBrief.contains("本地离线中文识字"));
        assertTrue(readyBrief.contains("敏感支付与密码屏自动跳过"));
        assertFalse(MonoIcons.containsColorEmoji(readyBrief));

        String unavailableBrief = AiRouterClient.buildDeviceCapabilitiesBrief(
                snap, false, false, false, false, LocalOcrEngine.DEFAULT_ENGINE_NAME);
        assertTrue(unavailableBrief.contains("本地离线中文识字（local_ocr）：暂不可用"));

        // 2. shellmind_control(inspect_capabilities) 暴露 localOcr 结构块与 bgDisplay 标记
        JSONObject capRes = CommandCoordinator.executeShellmindControl(
                null, new JSONObject().put("action", "inspect_capabilities"), null);
        assertTrue(capRes.optBoolean("ok", false));
        assertTrue(capRes.has("localOcr"));
        JSONObject ocrObj = capRes.getJSONObject("localOcr");
        assertTrue(ocrObj.optBoolean("available", false));
        assertTrue(ocrObj.optBoolean("offline", false));
        assertTrue(ocrObj.optBoolean("chineseSupported", false));
        assertTrue(ocrObj.optBoolean("sensitiveScreenSkipped", false));
        assertEquals(LocalOcrEngine.DEFAULT_ENGINE_NAME, ocrObj.optString("engineName"));
        assertTrue(capRes.getJSONObject("bgDisplay").optBoolean("localOcrFallbackReady", false));

        // 3. Companion manifest 暴露 localOcrReady / localOcrEngine
        JSONObject manifest = BgVirtualDisplayManager.buildCompanionManifest(null, 8953, new JSONArray());
        assertTrue(manifest.optBoolean("localOcrReady", false));
        assertEquals(LocalOcrEngine.DEFAULT_ENGINE_NAME, manifest.optString("localOcrEngine"));

        // 4. LocalOcrEngine 源码零彩色 Emoji、零隐私路径、零商业包名硬编码守卫
        File direct = new File("app/src/main/java/io/github/shellmind/LocalOcrEngine.java");
        File upOne = new File("../app/src/main/java/io/github/shellmind/LocalOcrEngine.java");
        File srcFile = direct.exists() ? direct : upOne;
        assertTrue("LocalOcrEngine.java must exist", srcFile.exists());
        String src = new String(Files.readAllBytes(srcFile.toPath()), StandardCharsets.UTF_8);
        assertFalse("LocalOcrEngine.java must contain zero color emoji", MonoIcons.containsColorEmoji(src));
        for (String banned : Arrays.asList("C:\\Users\\", "com.taobao", "com.tencent", "com.eg.android.AlipayGphone")) {
            assertFalse("LocalOcrEngine.java must not contain banned literal: " + banned, src.contains(banned));
        }
    }

    @Test
    public void nullAndEmptyOcrResultCompactNodesSafety() throws Exception {
        JSONObject nullCompact = LocalOcrEngine.toCompactNodesJson(null);
        assertFalse(nullCompact.optBoolean("ok", true));
        assertEquals("ocr_fallback", nullCompact.optString("source"));
        assertEquals(0, nullCompact.optInt("lineCount"));
        assertEquals(0, nullCompact.getJSONArray("nodes").length());

        LocalOcrEngine.OcrResult emptyOk = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 45L, Collections.emptyList());
        assertTrue(emptyOk.ok);
        assertFalse(emptyOk.hasReadableText());
        assertEquals(0, emptyOk.lineCount());
        assertEquals(0, emptyOk.totalCharCount());
        assertEquals("", emptyOk.compactText);

        // 0 节点结果合入快照不应误标 ocrFallbackUsed=true
        JSONObject base = new JSONObject().put("guardState", "normal").put("nodes", new JSONArray());
        JSONObject mergedEmpty = BgVirtualDisplayManager.mergeOcrResultIntoSnapshot(base, emptyOk);
        assertFalse(mergedEmpty.optBoolean("ocrFallbackUsed", false));
        assertEquals(0, mergedEmpty.optInt("nodeCount"));
    }

    @Test
    public void rescaleResultBoundsClampsOutOfRangeAndPreservesBoundlessLines() {
        int[] clamped = LocalOcrEngine.scaleRectBack(-10, -5, 9999, 9999, 500, 1000, 720, 1600);
        assertArrayEquals(new int[]{0, 0, 720, 1600}, clamped);

        LocalOcrEngine.OcrResult raw = LocalOcrEngine.OcrResult.success(
                "mlkit-chinese-offline", 60L,
                Arrays.asList(
                        new LocalOcrEngine.OcrLine("无坐标纯文本", 0, 0, 0, 0),
                        new LocalOcrEngine.OcrLine("带坐标文本", 50, 100, 250, 150)));
        LocalOcrEngine.OcrResult sameSize = LocalOcrEngine.rescaleResultBounds(raw, 720, 1600, 720, 1600);
        assertSame("Same dimensions must fast-return original result", raw, sameSize);

        LocalOcrEngine.OcrResult scaled = LocalOcrEngine.rescaleResultBounds(raw, 360, 800, 720, 1600);
        assertEquals(2, scaled.lineCount());
        assertFalse(scaled.lines.get(0).hasValidBounds());
        assertEquals(-1, scaled.lines.get(0).centerX());
        assertEquals(100, scaled.lines.get(1).left);
        assertEquals(200, scaled.lines.get(1).top);
        assertEquals(500, scaled.lines.get(1).right);
        assertEquals(300, scaled.lines.get(1).bottom);
    }

    @Test
    public void pureAccessibilityScrollCollectKeepsAccessibilitySourceLabel() {
        BgVirtualDisplayManager.ScrollCollectAccumulator acc =
                new BgVirtualDisplayManager.ScrollCollectAccumulator(100);
        int added = acc.mergePage(
                Arrays.asList("西湖龙井 250g 礼盒装 ¥188", "明前特级产地直发", "支持 7 天无理由退货", "月销 5000+"),
                null);
        assertEquals(4, added);
        assertFalse(acc.usedOcrFallback());
        assertEquals("accessibility", acc.resolveSourceLabel());
        assertEquals(0, acc.ocrFallbackPages);
        assertEquals(0, acc.ocrExtractedLines);
        assertEquals(0, acc.toOcrNodesJsonArray().length());
    }

    @Test
    public void ocrCapabilityStatusReflectsPluggableProviderAvailabilityDynamically() throws Exception {
        LocalOcrEngine.setProvider(new LocalOcrEngine.OcrProvider() {
            @Override public String getEngineName() { return "offline-plugin-disabled"; }
            @Override public boolean isAvailable(Context ctx) { return false; }
            @Override public LocalOcrEngine.OcrResult recognize(Context ctx, Bitmap bitmap, long timeoutMs) {
                return LocalOcrEngine.OcrResult.failure(getEngineName(), 0L, "disabled");
            }
        });

        JSONObject status = LocalOcrEngine.buildCapabilityStatusJson(null);
        assertFalse(status.optBoolean("available", true));
        assertFalse(status.optBoolean("autoFallbackInBgDisplay", true));
        assertEquals("offline-plugin-disabled", status.optString("engineName"));

        JSONObject capRes = CommandCoordinator.executeShellmindControl(
                null, new JSONObject().put("action", "inspect_capabilities"), null);
        assertFalse(capRes.getJSONObject("localOcr").optBoolean("available", true));
        assertFalse(capRes.getJSONObject("bgDisplay").optBoolean("localOcrFallbackReady", true));
    }
}
