package io.github.shellmind;

import android.content.Context;
import android.content.ContextWrapper;

import org.junit.After;
import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * 悬浮窗一键识屏圈选即问 + Camera2 实时边看边问纯 JVM 单元测试：
 * 1. 验证 ScreenCircleCropView 框选几何归一化、反向拖拽纠偏、自由画圈包围盒、FIT_CENTER 边界裁剪与四角微调手柄；
 * 2. 验证安全位图缩放尺寸计算与极窄/超大分辨率防爆边界；
 * 3. 验证 LiveVisionCameraActivity 模式切换、Camera2 前后摄 JPEG 旋转角、预览/抓拍尺寸优选与意图参数规格；
 * 4. 验证 ScreenCircleOverlayActivity 4 颗大白话胶囊指令生成与回传 MainActivity 协议；
 * 5. 验证 OverlayHudManager 悬浮球关闭路径文案零漂移（严格包含「隐私与隐身」）与长按/顶栏快捷回调接口。
 */
public class ScreenCircleAndLiveCameraTest {

    @After
    public void tearDown() {
        OverlayHudManager.setQuickActionCallback(null);
    }

    // ==================== 1. 框选几何归一化与边界裁剪 ====================

    @Test
    public void normalizeSelectionHandlesReversedDragAndOutOfBoundsClamping() {
        ScreenCircleCropView.NormalizedRect norm = ScreenCircleCropView.normalizeSelection(
                900f, 1600f, -40f, 2600f, 1080f, 2400f);

        assertEquals(0f, norm.left, 0.0001f);
        assertEquals(900f / 1080f, norm.right, 0.0001f);
        assertEquals(1600f / 2400f, norm.top, 0.0001f);
        assertEquals(1f, norm.bottom, 0.0001f);
        assertTrue(norm.isValid());
        assertTrue(ScreenCircleCropView.isSelectionUsable(norm, ScreenCircleCropView.DEFAULT_MIN_SPAN_RATIO));

        // 极小误触点应被判为不可用选区
        ScreenCircleCropView.NormalizedRect tiny = ScreenCircleCropView.normalizeSelection(
                500f, 500f, 510f, 512f, 1080f, 2400f);
        assertFalse(ScreenCircleCropView.isSelectionUsable(tiny, ScreenCircleCropView.DEFAULT_MIN_SPAN_RATIO));
    }

    @Test
    public void freehandCirclePointsConvergeToClampedBoundingBox() {
        float[] xs = {220f, 360f, 410f, 340f, 190f, 210f};
        float[] ys = {400f, 380f, 520f, 640f, 590f, 420f};
        float[] box = ScreenCircleCropView.computeBoundingBoxFromPoints(
                xs, ys, xs.length, 0f, 0f, 1080f, 2400f, 10f);

        assertEquals(180f, box[0], 0.01f);
        assertEquals(370f, box[1], 0.01f);
        assertEquals(420f, box[2], 0.01f);
        assertEquals(650f, box[3], 0.01f);

        // 带边缘外溢的点必须被内容边界严密钳位
        float[] edgeXs = {-50f, 1150f};
        float[] edgeYs = {-20f, 2500f};
        float[] clamped = ScreenCircleCropView.computeBoundingBoxFromPoints(
                edgeXs, edgeYs, 2, 100f, 200f, 980f, 2200f, 15f);
        assertEquals(100f, clamped[0], 0.01f);
        assertEquals(200f, clamped[1], 0.01f);
        assertEquals(980f, clamped[2], 0.01f);
        assertEquals(2200f, clamped[3], 0.01f);
    }

    @Test
    public void fitCenterContentMappingAndBitmapPixelBoundaryCropStayStrictlyInBounds() {
        // 视图 1080x2400，截图为 1000x1000 正方形：FIT_CENTER 后内容位于 y=[660, 1740], x=[0, 1080]
        float[] content = ScreenCircleCropView.computeContentRect(1080f, 2400f, 1000, 1000);
        assertEquals(0f, content[0], 0.01f);
        assertEquals(660f, content[1], 0.01f);
        assertEquals(1080f, content[2], 0.01f);
        assertEquals(1740f, content[3], 0.01f);

        // 用户从黑边上方拖到画面中下部，应只映射有效图像部分
        ScreenCircleCropView.PixelRect px = ScreenCircleCropView.mapViewRectToBitmapRect(
                270f, 300f, 810f, 1200f, 1080f, 2400f, 1000, 1000);
        assertTrue(px.isValid());
        assertEquals(250, px.left);
        assertEquals(0, px.top);
        assertEquals(750, px.right);
        assertEquals(500, px.bottom);

        // 贴边极窄选区映射到像素时不得越出 [0, bitmapW] × [0, bitmapH] 且宽、高至少 1px
        ScreenCircleCropView.NormalizedRect rightEdge = new ScreenCircleCropView.NormalizedRect(
                0.9999f, 0.9999f, 1.0f, 1.0f);
        ScreenCircleCropView.PixelRect edgePx = ScreenCircleCropView.mapNormalizedToBitmapRect(rightEdge, 1080, 2400);
        assertTrue(edgePx.isValid());
        assertTrue(edgePx.left >= 0 && edgePx.right <= 1080);
        assertTrue(edgePx.top >= 0 && edgePx.bottom <= 2400);
        assertTrue(edgePx.width() >= 1 && edgePx.height() >= 1);
    }

    @Test
    public void cornerHandleAdjustmentRespectsMinSizeAndCanvasBounds() {
        int hitTl = ScreenCircleCropView.hitTestHandle(102f, 205f, 100f, 200f, 500f, 600f, 28f);
        assertEquals(ScreenCircleCropView.HANDLE_TL, hitTl);

        int hitMove = ScreenCircleCropView.hitTestHandle(300f, 400f, 100f, 200f, 500f, 600f, 28f);
        assertEquals(ScreenCircleCropView.HANDLE_MOVE, hitMove);

        int hitOut = ScreenCircleCropView.hitTestHandle(20f, 20f, 100f, 200f, 500f, 600f, 28f);
        assertEquals(ScreenCircleCropView.HANDLE_NONE, hitOut);

        // 尝试把左上角拖过右下角，应被最小边长 60px 拦住
        float[] shrunk = ScreenCircleCropView.adjustRectByHandle(
                100f, 200f, 500f, 600f,
                ScreenCircleCropView.HANDLE_TL, 480f, 500f,
                0f, 0f, 1080f, 2400f, 60f);
        assertEquals(440f, shrunk[0], 0.01f);
        assertEquals(540f, shrunk[1], 0.01f);
        assertEquals(500f, shrunk[2], 0.01f);
        assertEquals(600f, shrunk[3], 0.01f);

        // 平移时超出右边界应贴紧右边界且保持原宽高不变
        float[] moved = ScreenCircleCropView.adjustRectByHandle(
                100f, 200f, 500f, 600f,
                ScreenCircleCropView.HANDLE_MOVE, 900f, -300f,
                0f, 0f, 1080f, 2400f, 60f);
        assertEquals(680f, moved[0], 0.01f);
        assertEquals(0f, moved[1], 0.01f);
        assertEquals(1080f, moved[2], 0.01f);
        assertEquals(400f, moved[3], 0.01f);
    }

    // ==================== 2. 安全位图缩放算法 ====================

    @Test
    public void safeBitmapScalingCapsLongSideAndPreservesAspectRatio() {
        int[] big = ScreenCircleCropView.computeSafeScaledSize(3840, 2160, 1280);
        assertEquals(1280, big[0]);
        assertEquals(720, big[1]);

        int[] small = ScreenCircleCropView.computeSafeScaledSize(640, 480, 1280);
        assertEquals(640, small[0]);
        assertEquals(480, small[1]);

        // 极端细长图（如长截图裁剪条）缩放后短边保底 >= 1px
        int[] ultraThin = ScreenCircleCropView.computeSafeScaledSize(10000, 3, 1000);
        assertEquals(1000, ultraThin[0]);
        assertTrue(ultraThin[1] >= 1);

        int[] invalid = ScreenCircleCropView.computeSafeScaledSize(0, -10, 1280);
        assertEquals(0, invalid[0]);
        assertEquals(0, invalid[1]);
    }

    // ==================== 3. 模式切换、Camera2 参数与意图传递 ====================

    @Test
    public void liveCameraModeNormalizationOrientationAndResolutionSelection() {
        assertEquals(LiveVisionCameraActivity.MODE_LOOK_AND_ASK,
                LiveVisionCameraActivity.normalizeMode(null));
        assertEquals(LiveVisionCameraActivity.MODE_LOOK_AND_ASK,
                LiveVisionCameraActivity.normalizeMode("look_and_ask"));
        assertEquals(LiveVisionCameraActivity.MODE_LIVE_OCR,
                LiveVisionCameraActivity.normalizeMode("live_ocr"));
        assertEquals(LiveVisionCameraActivity.MODE_LIVE_OCR,
                LiveVisionCameraActivity.normalizeMode("实时离线提字"));

        LiveVisionCameraActivity.LaunchSpec lookSpec = LiveVisionCameraActivity.buildLaunchSpec("look_and_ask");
        assertEquals(LiveVisionCameraActivity.ACTION_LIVE_VISION_CAMERA, lookSpec.action);
        assertEquals(LiveVisionCameraActivity.MODE_LOOK_AND_ASK, lookSpec.initialMode);
        assertTrue(lookSpec.autoSpeakDefault);

        LiveVisionCameraActivity.LaunchSpec ocrSpec = LiveVisionCameraActivity.buildLaunchSpec("ocr");
        assertEquals(LiveVisionCameraActivity.MODE_LIVE_OCR, ocrSpec.initialMode);
        assertFalse(ocrSpec.autoSpeakDefault);

        // Camera2 JPEG 旋转角：后置竖屏 90° -> 90°，后置左横屏(90) -> 0°，前置竖屏 270° -> 270°，前置左横屏(90) -> 0°
        assertEquals(90, LiveVisionCameraActivity.computeJpegOrientation(90, 0, false));
        assertEquals(0, LiveVisionCameraActivity.computeJpegOrientation(90, 90, false));
        assertEquals(180, LiveVisionCameraActivity.computeJpegOrientation(90, 270, false));
        assertEquals(270, LiveVisionCameraActivity.computeJpegOrientation(270, 0, true));
        assertEquals(0, LiveVisionCameraActivity.computeJpegOrientation(270, 90, true));

        // 预览尺寸优选：在不超过 1920x1080 内选最贴近 16:9 的清晰分辨率
        int[][] prevCandidates = {
                {4000, 3000},
                {1920, 1080},
                {1440, 1080},
                {1280, 720},
                {640, 480}
        };
        int[] chosenPrev = LiveVisionCameraActivity.chooseOptimalPreviewSize(
                prevCandidates, 1080, 1920, 1920, 1080);
        assertEquals(1920, chosenPrev[0]);
        assertEquals(1080, chosenPrev[1]);

        // 抓拍尺寸优选：避开 4000x3000 超大分辨率，选长边 <= 1600 的最高清晰度 1600x1200
        int[][] capCandidates = {
                {4000, 3000},
                {2560, 1920},
                {1600, 1200},
                {1280, 960}
        };
        int[] chosenCap = LiveVisionCameraActivity.chooseOptimalCaptureSize(capCandidates, 1600);
        assertEquals(1600, chosenCap[0]);
        assertEquals(1200, chosenCap[1]);
    }

    @Test
    public void screenCircleReturnSpecAndPromptsCarryAllRequiredParameters() {
        assertEquals("离线提取文字（零消耗）", ScreenCircleOverlayActivity.PILL_OFFLINE_OCR);
        assertEquals("翻译这段", ScreenCircleOverlayActivity.PILL_TRANSLATE);
        assertEquals("问 AI / 解题", ScreenCircleOverlayActivity.PILL_ASK_AI);
        assertEquals("记入待办", ScreenCircleOverlayActivity.PILL_SAVE_TODO);

        ScreenCircleOverlayActivity.VisualReturnSpec translateSpec = ScreenCircleOverlayActivity.buildReturnSpec(
                ScreenCircleOverlayActivity.SOURCE_SCREEN_CIRCLE,
                ScreenCircleOverlayActivity.VISUAL_ACTION_TRANSLATE,
                "/data/chat_media/crop_1.jpg",
                "",
                "Hello world",
                false);
        assertEquals(ScreenCircleOverlayActivity.ACTION_VISUAL_ASK_RESULT, translateSpec.action);
        assertEquals("chat", translateSpec.targetTab);
        assertEquals(ScreenCircleOverlayActivity.SOURCE_SCREEN_CIRCLE, translateSpec.source);
        assertEquals(ScreenCircleOverlayActivity.VISUAL_ACTION_TRANSLATE, translateSpec.visualAction);
        assertEquals("/data/chat_media/crop_1.jpg", translateSpec.imagePath);
        assertTrue(translateSpec.promptText.contains("翻译"));
        assertTrue(translateSpec.promptText.contains("Hello world"));
        assertFalse(translateSpec.speakReply);
        assertTrue(translateSpec.autoDispatch);

        ScreenCircleOverlayActivity.VisualReturnSpec todoSpec = ScreenCircleOverlayActivity.buildReturnSpec(
                ScreenCircleOverlayActivity.SOURCE_SCREEN_CIRCLE,
                ScreenCircleOverlayActivity.VISUAL_ACTION_TODO,
                "/data/chat_media/crop_2.jpg",
                "",
                "",
                false);
        assertTrue(todoSpec.promptText.contains("待办"));

        ScreenCircleOverlayActivity.VisualReturnSpec camSpec = ScreenCircleOverlayActivity.buildReturnSpec(
                ScreenCircleOverlayActivity.SOURCE_LIVE_CAMERA,
                ScreenCircleOverlayActivity.VISUAL_ACTION_LIVE_LOOK_ASK,
                "/data/chat_media/frame_1.jpg",
                "这瓶药怎么吃？",
                "",
                true);
        assertEquals(ScreenCircleOverlayActivity.SOURCE_LIVE_CAMERA, camSpec.source);
        assertEquals("这瓶药怎么吃？", camSpec.promptText);
        assertTrue(camSpec.speakReply);
    }

    // ==================== 4. OverlayHudManager 悬浮球路径文案零漂移与快捷回调 ====================

    @Test
    public void overlayHudCloseToastPathMatchesPrivacyAndStealthHierarchyWithoutDrift() throws Exception {
        String toast = OverlayHudManager.getCloseBallReopenToast();
        assertTrue("关闭提示必须包含完整层级「抽屉 → 设置 → 隐私与隐身 → 屏幕边缘轻滑唤起」",
                toast.contains("抽屉 → 设置 → " + ProductTruthRegistry.SETTINGS_PRIVACY_STEALTH + " → 屏幕边缘轻滑唤起"));
        assertFalse("不得残留缺少「隐私与隐身」层级的旧漂移路径",
                toast.contains("抽屉 → 设置 → 屏幕边缘轻滑唤起"));
        assertFalse("悬浮球关闭提示不得包含彩色 Emoji", MonoIcons.containsColorEmoji(toast));

        // 源码层面核对 OverlayHudManager.java 零残留旧路径且已接入长按快捷盘与 L1 顶栏快捷入口
        File repoRoot = resolveRepoRoot();
        String hudSrc = readFile(new File(repoRoot, "app/src/main/java/io/github/shellmind/OverlayHudManager.java"));
        assertFalse("OverlayHudManager.java 不得残留缺失隐私与隐身层级的旧 Toast 文案",
                hudSrc.contains("抽屉 → 设置 → 屏幕边缘轻滑唤起"));
        assertTrue("OverlayHudManager.java 必须包含「识当前屏 / 圈选即问」入口",
                hudSrc.contains(OverlayHudManager.LABEL_SCREEN_CIRCLE_ASK));
        assertTrue("OverlayHudManager.java 必须包含「边看边问」入口",
                hudSrc.contains(OverlayHudManager.LABEL_LIVE_VISION_CAMERA));

        // 核对新增纯 Java 模块同样严格遵守零废弃词规范
        List<String> newSources = Arrays.asList(
                "app/src/main/java/io/github/shellmind/ScreenCircleCropView.java",
                "app/src/main/java/io/github/shellmind/ScreenCircleOverlayActivity.java",
                "app/src/main/java/io/github/shellmind/LiveVisionCameraActivity.java",
                "app/src/main/java/io/github/shellmind/OverlayHudManager.java"
        );
        for (String rel : newSources) {
            String src = readFile(new File(repoRoot, rel));
            for (String deprecated : ProductTruthRegistry.DEPRECATED_USER_FACING_TERMS) {
                assertFalse("Deprecated term \"" + deprecated + "\" found in " + rel, src.contains(deprecated));
            }
        }
    }

    @Test
    public void overlayHudQuickActionCallbackDispatchesCircleAskAndLiveCameraModes() {
        AtomicInteger circleCount = new AtomicInteger(0);
        AtomicReference<String> lastCameraMode = new AtomicReference<>("");

        OverlayHudManager.setQuickActionCallback(new OverlayHudManager.QuickActionCallback() {
            @Override
            public boolean onScreenCircleAskRequested(Context ctx) {
                circleCount.incrementAndGet();
                return true;
            }

            @Override
            public boolean onLiveVisionCameraRequested(Context ctx, String initialMode) {
                lastCameraMode.set(initialMode);
                return true;
            }
        });

        Context stubCtx = new ContextWrapper(null) {
            @Override
            public Context getApplicationContext() {
                return this;
            }
        };

        OverlayHudManager.triggerScreenCircleAsk(stubCtx);
        assertEquals(1, circleCount.get());

        OverlayHudManager.triggerLiveVisionCamera(stubCtx, "实时离线提字");
        assertEquals(LiveVisionCameraActivity.MODE_LIVE_OCR, lastCameraMode.get());

        OverlayHudManager.triggerLiveVisionCamera(stubCtx, null);
        assertEquals(LiveVisionCameraActivity.MODE_LOOK_AND_ASK, lastCameraMode.get());
    }

    private static File resolveRepoRoot() {
        File[] candidates = {new File("."), new File(".."), new File("../..")};
        for (File c : candidates) {
            if (new File(c, "app/src/main/java/io/github/shellmind/OverlayHudManager.java").isFile()) {
                return c;
            }
        }
        fail("Cannot locate ShellMind repo root");
        return new File(".");
    }

    private static String readFile(File f) throws Exception {
        assertTrue("File should exist: " + f.getAbsolutePath(), f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }
}
