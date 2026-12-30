package io.github.shellmind;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

/**
 * ShellMind v4.3.4 独立随身大脑纠偏、死代码瘦身与有界线程池治理专项单测。
 */
public class ShellMindV434BrainAndSlimTest {

    private static File resolveRepoRoot() {
        File[] candidates = {new File("."), new File("..")};
        for (File c : candidates) {
            if (new File(c, "app/src/main/java/io/github/shellmind/MainActivity.java").isFile()) {
                return c;
            }
        }
        throw new IllegalStateException("Cannot locate ShellMind repository root");
    }

    private static String readRepoFile(String relPath) throws Exception {
        File f = new File(resolveRepoRoot(), relPath);
        assertTrue("Expected file to exist: " + f.getAbsolutePath(), f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    @Test
    public void versionIs438AndCode51() {
        assertEquals(59, BuildConfig.VERSION_CODE);
        assertEquals("4.7.0", BuildConfig.VERSION_NAME);
    }

    @Test
    public void plusSheetAlwaysKeepsLocalPhoneBrainFirstRegardlessOfPcState() {
        List<String> expectedTitles = Arrays.asList(
                "拍照识图", "从相册选图", "后台小屏办事", "记条备忘",
                "传图/文件给电脑", "遥控电脑会话"
        );
        List<String> expectedIds = Arrays.asList(
                "camera_local", "gallery_local", "bg_small_screen", "memo_local",
                "send_to_pc", "remote_pc_session"
        );

        boolean[][] states = {
                {false, false, false},
                {false, false, true},
                {false, true, true},
                {true, true, false},
                {true, true, true}
        };
        for (boolean[] st : states) {
            List<MainActivity.PlusSheetTileSpec> specs =
                    MainActivity.buildPlusSheetSpecs(st[0], st[1], st[2]);
            assertEquals(6, specs.size());
            List<String> titles = new ArrayList<>();
            List<String> ids = new ArrayList<>();
            for (MainActivity.PlusSheetTileSpec sp : specs) {
                titles.add(sp.title);
                ids.add(sp.actionId);
            }
            assertEquals("Plus sheet titles must never hijack local phone brain actions", expectedTitles, titles);
            assertEquals("Plus sheet action IDs must keep local actions first and PC actions parallel", expectedIds, ids);
            // 前 4 项在第一排，后 2 项独立并列在第二排
            for (int i = 0; i < 4; i++) assertEquals(0, specs.get(i).rowIndex);
            assertEquals(1, specs.get(4).rowIndex);
            assertEquals(1, specs.get(5).rowIndex);
        }
    }

    @Test
    public void mainActivityRemovesUnreachableDoctorTabAndLegacyMagneticDeck() throws Exception {
        String mainSrc = readRepoFile("app/src/main/java/io/github/shellmind/MainActivity.java");
        assertFalse(mainSrc.contains("private void renderDoctorTab()"));
        assertFalse(mainSrc.contains("private void renderAssembledDeck("));
        assertFalse(mainSrc.contains("private FrameLayout buildMagneticModuleCard("));
        assertFalse(mainSrc.contains("private void populateMagneticModuleBody("));
        assertFalse(mainSrc.contains("private void playMagneticSheenSweep("));
        assertFalse(mainSrc.contains("private void showOrganDeckDialog()"));
        assertFalse(mainSrc.contains("private LinearLayout buildOrganDeckCatalogCard("));
        // 确认不再把本地拍照/记备忘偷换为拍图传电脑/电脑控制
        assertFalse(mainSrc.contains("String photoTileTitle = sendPhotoToPc ? \"拍图传电脑\""));
        assertFalse(mainSrc.contains("String fourthTileTitle = engineOnline ? \"电脑控制\" : \"记条备忘\""));
        assertTrue(mainSrc.contains("AppExecutors.runIo("));
        assertTrue(mainSrc.contains("AppExecutors.runBackground("));
    }

    @Test
    public void appExecutorsAndLocalOcrUseBoundedThreadPools() throws Exception {
        String ocrSrc = readRepoFile("app/src/main/java/io/github/shellmind/LocalOcrEngine.java");
        assertFalse("LocalOcrEngine must not use unbounded newCachedThreadPool",
                ocrSrc.contains("newCachedThreadPool"));
        assertEquals(2, LocalOcrEngine.MAX_OCR_THREADS);

        assertTrue(AppExecutors.io() instanceof ThreadPoolExecutor);
        assertTrue(AppExecutors.background() instanceof ThreadPoolExecutor);
        ThreadPoolExecutor ioPool = (ThreadPoolExecutor) AppExecutors.io();
        ThreadPoolExecutor bgPool = (ThreadPoolExecutor) AppExecutors.background();
        assertEquals(AppExecutors.IO_MAX_THREADS, ioPool.getMaximumPoolSize());
        assertEquals(AppExecutors.BG_MAX_THREADS, bgPool.getMaximumPoolSize());

        CountDownLatch latch = new CountDownLatch(2);
        AtomicInteger done = new AtomicInteger(0);
        AppExecutors.runIo(() -> {
            done.incrementAndGet();
            latch.countDown();
        });
        AppExecutors.runBackground(() -> {
            done.incrementAndGet();
            latch.countDown();
        });
        assertTrue(latch.await(3, TimeUnit.SECONDS));
        assertEquals(2, done.get());

        // 纯 JVM 环境下 postMain 安全可执行
        AtomicInteger mainCount = new AtomicInteger(0);
        AppExecutors.postMain(mainCount::incrementAndGet);
        assertEquals(1, mainCount.get());
    }
}
