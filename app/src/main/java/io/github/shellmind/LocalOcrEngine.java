package io.github.shellmind;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;

import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.common.sdkinternal.MlKitContext;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.TextRecognizer;
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 本地免费离线中文 OCR 引擎 (LocalOcrEngine)：
 * 1. 可插拔架构：通过 {@link OcrProvider} 接口解耦业务层与底层识别引擎，
 *    默认内置 Apache-2.0 开源离线中文识别器（ML Kit bundled，零 GMS 依赖、零云端流量、免费无额度限制），
 *    同时支持随时替换或注入其他开源 OCR 实现与纯 JVM 测试替身；
 * 2. 防卡顿与硬超时保护：所有同步识别均在专用守护线程池执行，带尺寸缩放（长边 <= 1280px）、
 *    坐标精确还原与严格超时中断，绝不阻塞主线程或后台虚拟屏采集线程；
 * 3. 与无障碍语义树统一输出格式：{@link #toCompactNodesJson(OcrResult)} 输出紧凑文本行、中心点击坐标与边界框，
 *    供后台虚拟副屏与 AI 直接去重合并或按坐标操作。
 */
public final class LocalOcrEngine {

    public static final String DEFAULT_ENGINE_NAME = "mlkit-chinese-offline";
    public static final int DEFAULT_MAX_LONG_SIDE_PX = 1280;
    public static final long DEFAULT_TIMEOUT_MS = 3500L;
    public static final long COLD_START_TIMEOUT_MS = 6500L;
    public static final long MIN_TIMEOUT_MS = 300L;
    public static final long MAX_TIMEOUT_MS = 15000L;

    private static volatile boolean warmedUp = false;

    /**
     * 可插拔 OCR 提供器接口。
     */
    public interface OcrProvider {
        String getEngineName();

        boolean isAvailable(Context ctx);

        OcrResult recognize(Context ctx, Bitmap bitmap, long timeoutMs);

        default void closeQuietly() {}
    }

    /**
     * 单行结构化识别结果，坐标采用原始输入图像（或已映射后的目标逻辑屏）像素坐标系。
     */
    public static final class OcrLine {
        public final String text;
        public final int left;
        public final int top;
        public final int right;
        public final int bottom;

        public OcrLine(String text, int left, int top, int right, int bottom) {
            this.text = normalizeOcrLineText(text);
            this.left = Math.max(0, left);
            this.top = Math.max(0, top);
            this.right = Math.max(this.left, right);
            this.bottom = Math.max(this.top, bottom);
        }

        public int centerX() {
            return hasValidBounds() ? (left + right) / 2 : -1;
        }

        public int centerY() {
            return hasValidBounds() ? (top + bottom) / 2 : -1;
        }

        public int width() {
            return Math.max(0, right - left);
        }

        public int height() {
            return Math.max(0, bottom - top);
        }

        public boolean hasValidBounds() {
            return right > left && bottom > top;
        }

        public JSONObject toNodeJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("text", text);
                obj.put("cx", centerX());
                obj.put("cy", centerY());
                obj.put("left", left);
                obj.put("top", top);
                obj.put("right", right);
                obj.put("bottom", bottom);
                obj.put("source", "local_ocr");
            } catch (Throwable ignored) {}
            return obj;
        }

        public String toDigestLabel() {
            if (text.isEmpty()) return "";
            int cx = centerX();
            int cy = centerY();
            if (cx >= 0 && cy >= 0) {
                return text + " [" + cx + "," + cy + "]";
            }
            return text;
        }
    }

    /**
     * 完整结构化识别结果。
     */
    public static final class OcrResult {
        public final boolean ok;
        public final String engineName;
        public final long elapsedMs;
        public final List<OcrLine> lines;
        public final String compactText;
        public final String error;

        public OcrResult(
                boolean ok,
                String engineName,
                long elapsedMs,
                List<OcrLine> lines,
                String compactText,
                String error
        ) {
            this.ok = ok;
            this.engineName = (engineName != null && !engineName.trim().isEmpty())
                    ? engineName.trim() : DEFAULT_ENGINE_NAME;
            this.elapsedMs = Math.max(0L, elapsedMs);
            List<OcrLine> safeLines = lines != null ? new ArrayList<>(lines) : new ArrayList<>();
            this.lines = Collections.unmodifiableList(safeLines);
            String built = (compactText != null) ? compactText.trim() : buildCompactText(safeLines);
            this.compactText = built;
            this.error = error != null ? error.trim() : "";
        }

        public static OcrResult success(String engineName, long elapsedMs, List<OcrLine> rawLines) {
            List<OcrLine> cleaned = sortAndCleanLines(rawLines);
            return new OcrResult(true, engineName, elapsedMs, cleaned, buildCompactText(cleaned), "");
        }

        public static OcrResult failure(String engineName, long elapsedMs, String error) {
            return new OcrResult(false, engineName, elapsedMs, Collections.emptyList(), "",
                    (error != null && !error.trim().isEmpty()) ? error.trim() : "local_ocr_failed");
        }

        public int lineCount() {
            return lines.size();
        }

        public int totalCharCount() {
            int total = 0;
            for (OcrLine line : lines) {
                if (line != null && line.text != null) {
                    total += line.text.length();
                }
            }
            return total;
        }

        public boolean hasReadableText() {
            return ok && !lines.isEmpty() && !compactText.isEmpty();
        }

        public List<String> toLineTexts() {
            List<String> out = new ArrayList<>(lines.size());
            for (OcrLine line : lines) {
                if (line != null && !line.text.isEmpty()) {
                    out.add(line.text);
                }
            }
            return out;
        }
    }

    private static final OcrProvider DEFAULT_PROVIDER = new MlKitChineseOcrProvider();
    private static volatile OcrProvider activeProvider = DEFAULT_PROVIDER;

    private static final AtomicInteger WORKER_SEQ = new AtomicInteger(1);
    private static final ExecutorService OCR_EXECUTOR = Executors.newCachedThreadPool(new ThreadFactory() {
        @Override
        public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "sm-local-ocr-" + WORKER_SEQ.getAndIncrement());
            t.setDaemon(true);
            return t;
        }
    });

    private LocalOcrEngine() {}

    /**
     * 切换当前 OCR 提供器（传入 null 恢复默认内置 ML Kit 离线中文识别器）。
     */
    public static synchronized void setProvider(OcrProvider customProvider) {
        activeProvider = (customProvider != null) ? customProvider : DEFAULT_PROVIDER;
    }

    public static synchronized OcrProvider getActiveProvider() {
        return activeProvider;
    }

    public static synchronized void resetToDefaultProvider() {
        activeProvider = DEFAULT_PROVIDER;
    }

    public static String getActiveEngineName() {
        OcrProvider provider = activeProvider;
        if (provider == null) return DEFAULT_ENGINE_NAME;
        try {
            String name = provider.getEngineName();
            return (name != null && !name.trim().isEmpty()) ? name.trim() : DEFAULT_ENGINE_NAME;
        } catch (Throwable ignored) {
            return DEFAULT_ENGINE_NAME;
        }
    }

    public static boolean isAvailable(Context ctx) {
        OcrProvider provider = activeProvider;
        if (provider == null) return false;
        try {
            return provider.isAvailable(ctx);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 供 shellmind_control(inspect_capabilities) 输出的结构化能力状态。
     */
    public static JSONObject buildCapabilityStatusJson(Context ctx) {
        JSONObject obj = new JSONObject();
        boolean avail = isAvailable(ctx);
        String engine = getActiveEngineName();
        try {
            obj.put("available", avail);
            obj.put("offline", true);
            obj.put("chineseSupported", true);
            obj.put("engineName", engine);
            obj.put("autoFallbackInBgDisplay", avail);
            obj.put("sensitiveScreenSkipped", true);
        } catch (Throwable ignored) {}
        return obj;
    }

    public static long clampTimeoutMs(long timeoutMs) {
        if (timeoutMs <= 0L) return DEFAULT_TIMEOUT_MS;
        return Math.max(MIN_TIMEOUT_MS, Math.min(MAX_TIMEOUT_MS, timeoutMs));
    }

    /**
     * 后台副屏兜底建议超时：冷启动首次加载离线中文模型时给到 6500ms 缓冲，模型就绪后严格按 3500ms 硬超时保护。
     */
    public static long recommendedFallbackTimeoutMs() {
        return warmedUp ? DEFAULT_TIMEOUT_MS : COLD_START_TIMEOUT_MS;
    }

    public static boolean isWarmedUp() {
        return warmedUp;
    }

    /**
     * 同步识别内存中的 Bitmap（带默认 3500ms 超时与独立工作线程保护）。
     */
    public static OcrResult recognizeBitmapSync(Context ctx, Bitmap bitmap) {
        return recognizeBitmapSync(ctx, bitmap, DEFAULT_TIMEOUT_MS);
    }

    /**
     * 同步识别内存中的 Bitmap：
     * 统一在守护线程池执行并实施硬超时中断，避免阻塞主线程或因底层异常崩溃。
     */
    public static OcrResult recognizeBitmapSync(Context ctx, Bitmap bitmap, long timeoutMs) {
        final OcrProvider provider = activeProvider;
        final String engineName = getActiveEngineName();
        final long startMs = System.currentTimeMillis();
        if (provider == null) {
            return OcrResult.failure(engineName, 0L, "ocr_provider_missing");
        }
        if (bitmap == null) {
            return OcrResult.failure(engineName, 0L, "null_bitmap");
        }
        try {
            if (bitmap.isRecycled()) {
                return OcrResult.failure(engineName, 0L, "recycled_bitmap");
            }
        } catch (Throwable ignored) {}

        return executeProviderWithTimeout(provider, ctx, bitmap, timeoutMs);
    }

    /**
     * 在守护线程池上执行指定提供器并实施硬超时中断（包级可见，供纯 JVM 确定性验证可插拔切换与超时拦截）。
     */
    static OcrResult executeProviderWithTimeout(
            OcrProvider provider, Context ctx, Bitmap bitmap, long timeoutMs
    ) {
        final String engineName = (provider != null && provider.getEngineName() != null
                && !provider.getEngineName().trim().isEmpty())
                ? provider.getEngineName().trim() : DEFAULT_ENGINE_NAME;
        final long startMs = System.currentTimeMillis();
        if (provider == null) {
            return OcrResult.failure(engineName, 0L, "ocr_provider_missing");
        }
        final long effectiveTimeout = clampTimeoutMs(timeoutMs);
        final Context appCtx = (ctx != null && ctx.getApplicationContext() != null)
                ? ctx.getApplicationContext() : ctx;

        Future<OcrResult> future = null;
        try {
            future = OCR_EXECUTOR.submit(() -> {
                try {
                    OcrResult r = provider.recognize(appCtx, bitmap, effectiveTimeout);
                    if (r != null) return r;
                    long cost = System.currentTimeMillis() - startMs;
                    return OcrResult.failure(engineName, cost, "empty_provider_result");
                } catch (Throwable t) {
                    long cost = System.currentTimeMillis() - startMs;
                    return OcrResult.failure(engineName, cost, safeErrorMessage(t));
                }
            });
            OcrResult res = future.get(effectiveTimeout, TimeUnit.MILLISECONDS);
            return res != null
                    ? res
                    : OcrResult.failure(engineName, System.currentTimeMillis() - startMs, "empty_result");
        } catch (TimeoutException te) {
            if (future != null) future.cancel(true);
            return OcrResult.failure(engineName, System.currentTimeMillis() - startMs,
                    "local_ocr_timeout_" + effectiveTimeout + "ms");
        } catch (InterruptedException ie) {
            if (future != null) future.cancel(true);
            Thread.currentThread().interrupt();
            return OcrResult.failure(engineName, System.currentTimeMillis() - startMs, "local_ocr_interrupted");
        } catch (Throwable t) {
            if (future != null) future.cancel(true);
            return OcrResult.failure(engineName, System.currentTimeMillis() - startMs, safeErrorMessage(t));
        }
    }

    /**
     * 同步识别本地图片文件（带默认 3500ms 超时、自动采样防 OOM 与坐标还原）。
     */
    public static OcrResult recognizeImageFileSync(Context ctx, File imageFile) {
        return recognizeImageFileSync(ctx, imageFile, DEFAULT_TIMEOUT_MS);
    }

    public static OcrResult recognizeImageFileSync(Context ctx, File imageFile, long timeoutMs) {
        final String engineName = getActiveEngineName();
        final long startMs = System.currentTimeMillis();
        if (imageFile == null || !imageFile.exists() || !imageFile.isFile()) {
            return OcrResult.failure(engineName, 0L, "image_file_not_found");
        }
        if (imageFile.length() <= 0L) {
            return OcrResult.failure(engineName, 0L, "image_file_empty");
        }

        Bitmap decoded = null;
        try {
            BitmapFactory.Options boundsOpts = new BitmapFactory.Options();
            boundsOpts.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(imageFile.getAbsolutePath(), boundsOpts);
            int origW = boundsOpts.outWidth;
            int origH = boundsOpts.outHeight;
            if (origW <= 0 || origH <= 0) {
                return OcrResult.failure(engineName, System.currentTimeMillis() - startMs, "invalid_image_bounds");
            }

            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            decodeOpts.inSampleSize = computeInSampleSize(origW, origH, DEFAULT_MAX_LONG_SIDE_PX);
            decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            decoded = BitmapFactory.decodeFile(imageFile.getAbsolutePath(), decodeOpts);
            if (decoded == null) {
                return OcrResult.failure(engineName, System.currentTimeMillis() - startMs, "decode_image_failed");
            }

            OcrResult rawRes = recognizeBitmapSync(ctx, decoded, timeoutMs);
            if (!rawRes.ok) return rawRes;
            int decW = decoded.getWidth();
            int decH = decoded.getHeight();
            if (decW > 0 && decH > 0 && (decW != origW || decH != origH)) {
                return rescaleResultBounds(rawRes, decW, decH, origW, origH);
            }
            return rawRes;
        } catch (Throwable t) {
            return OcrResult.failure(engineName, System.currentTimeMillis() - startMs, safeErrorMessage(t));
        } finally {
            recycleQuietly(decoded);
        }
    }

    /**
     * 识别 Base64 编码的 JPEG/PNG 画面并把坐标映射到目标逻辑屏幕分辨率（供后台虚拟副屏截帧直接复用）。
     */
    public static OcrResult recognizeJpegBase64Sync(
            Context ctx,
            String base64Image,
            int targetLogicalWidth,
            int targetLogicalHeight,
            long timeoutMs
    ) {
        final String engineName = getActiveEngineName();
        final long startMs = System.currentTimeMillis();
        if (base64Image == null || base64Image.trim().isEmpty()) {
            return OcrResult.failure(engineName, 0L, "empty_base64_image");
        }
        Bitmap decoded = null;
        try {
            byte[] bytes = decodeBase64Flexible(base64Image);
            if (bytes == null || bytes.length == 0) {
                return OcrResult.failure(engineName, System.currentTimeMillis() - startMs, "invalid_base64_image");
            }
            BitmapFactory.Options boundsOpts = new BitmapFactory.Options();
            boundsOpts.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(bytes, 0, bytes.length, boundsOpts);
            int origW = boundsOpts.outWidth;
            int origH = boundsOpts.outHeight;

            BitmapFactory.Options decodeOpts = new BitmapFactory.Options();
            if (origW > 0 && origH > 0) {
                decodeOpts.inSampleSize = computeInSampleSize(origW, origH, DEFAULT_MAX_LONG_SIDE_PX);
            }
            decodeOpts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            decoded = BitmapFactory.decodeByteArray(bytes, 0, bytes.length, decodeOpts);
            if (decoded == null) {
                return OcrResult.failure(engineName, System.currentTimeMillis() - startMs, "decode_jpeg_failed");
            }

            OcrResult rawRes = recognizeBitmapSync(ctx, decoded, timeoutMs);
            if (!rawRes.ok) return rawRes;

            int decW = decoded.getWidth();
            int decH = decoded.getHeight();
            int destW = targetLogicalWidth > 0 ? targetLogicalWidth : (origW > 0 ? origW : decW);
            int destH = targetLogicalHeight > 0 ? targetLogicalHeight : (origH > 0 ? origH : decH);
            if (decW > 0 && decH > 0 && destW > 0 && destH > 0 && (decW != destW || decH != destH)) {
                return rescaleResultBounds(rawRes, decW, decH, destW, destH);
            }
            return rawRes;
        } catch (Throwable t) {
            return OcrResult.failure(engineName, System.currentTimeMillis() - startMs, safeErrorMessage(t));
        } finally {
            recycleQuietly(decoded);
        }
    }

    /**
     * 将结构化 OCR 结果转为与无障碍语义树统一风格的紧凑节点 JSON（含 centerX/centerY 与 pageDigest），
     * 便于后台副屏与 AI 直接去重合并或点击坐标。
     */
    public static JSONObject toCompactNodesJson(OcrResult result) {
        JSONObject out = new JSONObject();
        try {
            if (result == null) {
                out.put("ok", false);
                out.put("source", "ocr_fallback");
                out.put("engineName", getActiveEngineName());
                out.put("elapsedMs", 0L);
                out.put("lineCount", 0);
                out.put("nodeCount", 0);
                out.put("compactText", "");
                out.put("nodes", new JSONArray());
                out.put("pageDigest", new JSONArray());
                out.put("error", "null_ocr_result");
                return out;
            }
            out.put("ok", result.ok);
            out.put("source", "ocr_fallback");
            out.put("engineName", result.engineName);
            out.put("elapsedMs", result.elapsedMs);
            out.put("lineCount", result.lineCount());
            out.put("nodeCount", result.lineCount());
            out.put("compactText", result.compactText);
            if (!result.error.isEmpty()) {
                out.put("error", result.error);
            }

            JSONArray nodes = new JSONArray();
            JSONArray digest = new JSONArray();
            for (OcrLine line : result.lines) {
                if (line == null || line.text.isEmpty()) continue;
                nodes.put(line.toNodeJson());
                String dl = line.toDigestLabel();
                if (!dl.isEmpty()) {
                    digest.put(dl);
                }
            }
            out.put("nodes", nodes);
            out.put("pageDigest", digest);
        } catch (Throwable ignored) {}
        return out;
    }

    /**
     * 计算长边不超过 maxLongSide 的等比缩放宽高（纯 JVM 可单测）。
     */
    static int[] computeScaledDimensions(int width, int height, int maxLongSide) {
        if (width <= 0 || height <= 0) return new int[]{0, 0};
        int limit = maxLongSide > 0 ? maxLongSide : DEFAULT_MAX_LONG_SIDE_PX;
        int longSide = Math.max(width, height);
        if (longSide <= limit) {
            return new int[]{width, height};
        }
        double scale = (double) limit / (double) longSide;
        int scaledW = Math.max(1, (int) Math.round(width * scale));
        int scaledH = Math.max(1, (int) Math.round(height * scale));
        return new int[]{scaledW, scaledH};
    }

    /**
     * 计算 BitmapFactory 采样率（2 的幂），确保解码后尺寸不远大于目标长边且保留识别清晰度。
     */
    static int computeInSampleSize(int origWidth, int origHeight, int maxLongSide) {
        if (origWidth <= 0 || origHeight <= 0) return 1;
        int limit = maxLongSide > 0 ? maxLongSide : DEFAULT_MAX_LONG_SIDE_PX;
        int longSide = Math.max(origWidth, origHeight);
        int sample = 1;
        while ((longSide / (sample * 2)) >= limit) {
            sample *= 2;
        }
        return sample;
    }

    /**
     * 将缩放图像坐标系中的边界框还原到目标宽高坐标系（纯 JVM 可单测）。
     */
    static int[] scaleRectBack(
            int left, int top, int right, int bottom,
            int fromW, int fromH,
            int toW, int toH
    ) {
        if (fromW <= 0 || fromH <= 0 || toW <= 0 || toH <= 0) {
            return new int[]{Math.max(0, left), Math.max(0, top), Math.max(0, right), Math.max(0, bottom)};
        }
        if (fromW == toW && fromH == toH) {
            int l = clampInt(left, 0, toW);
            int t = clampInt(top, 0, toH);
            int r = clampInt(Math.max(l, right), l, toW);
            int b = clampInt(Math.max(t, bottom), t, toH);
            return new int[]{l, t, r, b};
        }
        double sx = (double) toW / (double) fromW;
        double sy = (double) toH / (double) fromH;
        int l = clampInt((int) Math.round(left * sx), 0, toW);
        int t = clampInt((int) Math.round(top * sy), 0, toH);
        int r = clampInt((int) Math.round(right * sx), l, toW);
        int b = clampInt((int) Math.round(bottom * sy), t, toH);
        return new int[]{l, t, r, b};
    }

    /**
     * 将整份 OcrResult 的所有行坐标从 (fromW, fromH) 等比映射到 (toW, toH)。
     */
    public static OcrResult rescaleResultBounds(OcrResult raw, int fromW, int fromH, int toW, int toH) {
        if (raw == null || !raw.ok || raw.lines.isEmpty()
                || fromW <= 0 || fromH <= 0 || toW <= 0 || toH <= 0
                || (fromW == toW && fromH == toH)) {
            return raw;
        }
        List<OcrLine> mapped = new ArrayList<>(raw.lines.size());
        for (OcrLine line : raw.lines) {
            if (line == null || line.text.isEmpty()) continue;
            if (line.hasValidBounds()) {
                int[] rc = scaleRectBack(line.left, line.top, line.right, line.bottom, fromW, fromH, toW, toH);
                mapped.add(new OcrLine(line.text, rc[0], rc[1], rc[2], rc[3]));
            } else {
                mapped.add(new OcrLine(line.text, 0, 0, 0, 0));
            }
        }
        return new OcrResult(raw.ok, raw.engineName, raw.elapsedMs, mapped, buildCompactText(mapped), raw.error);
    }

    public static String normalizeOcrLineText(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("[\\r\\n\\t\\u00A0]+", " ")
                .replaceAll("\\s{2,}", " ")
                .trim();
        if (cleaned.length() > 200) {
            cleaned = cleaned.substring(0, 200).trim();
        }
        return cleaned;
    }

    /**
     * 清理空行并按自上而下、同行自左向右的阅读顺序排列。
     */
    public static List<OcrLine> sortAndCleanLines(List<OcrLine> rawLines) {
        if (rawLines == null || rawLines.isEmpty()) return Collections.emptyList();
        List<OcrLine> valid = new ArrayList<>();
        for (OcrLine line : rawLines) {
            if (line != null && !line.text.isEmpty()) {
                valid.add(line);
            }
        }
        valid.sort(new Comparator<OcrLine>() {
            @Override
            public int compare(OcrLine a, OcrLine b) {
                int yDiff = a.top - b.top;
                int rowTol = Math.max(12, Math.min(a.height(), b.height()) / 2);
                if (Math.abs(yDiff) <= rowTol) {
                    int xCmp = Integer.compare(a.left, b.left);
                    if (xCmp != 0) return xCmp;
                }
                int topCmp = Integer.compare(a.top, b.top);
                if (topCmp != 0) return topCmp;
                return Integer.compare(a.left, b.left);
            }
        });
        return valid;
    }

    public static String buildCompactText(List<OcrLine> lines) {
        if (lines == null || lines.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        Set<String> seen = new LinkedHashSet<>();
        for (OcrLine line : lines) {
            if (line == null || line.text.isEmpty()) continue;
            String key = line.text.toLowerCase(Locale.ROOT) + "|" + (line.top / 16);
            if (!seen.add(key)) continue;
            if (sb.length() > 0) sb.append('\n');
            sb.append(line.text);
        }
        return sb.toString();
    }

    private static int clampInt(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String safeErrorMessage(Throwable t) {
        if (t == null) return "local_ocr_error";
        Throwable root = t.getCause() != null ? t.getCause() : t;
        String msg = root.getMessage();
        if (msg != null && !msg.trim().isEmpty()) {
            String trimmed = msg.trim();
            return trimmed.length() > 160 ? trimmed.substring(0, 160) : trimmed;
        }
        return root.getClass().getSimpleName();
    }

    private static void recycleQuietly(Bitmap bmp) {
        if (bmp != null) {
            try {
                if (!bmp.isRecycled()) {
                    bmp.recycle();
                }
            } catch (Throwable ignored) {}
        }
    }

    private static byte[] decodeBase64Flexible(String raw) {
        String clean = raw.trim();
        int comma = clean.indexOf(',');
        if (comma >= 0 && clean.substring(0, comma).toLowerCase(Locale.ROOT).contains("base64")) {
            clean = clean.substring(comma + 1).trim();
        }
        try {
            byte[] decoded = android.util.Base64.decode(clean, android.util.Base64.DEFAULT);
            if (decoded != null && decoded.length > 0) {
                return decoded;
            }
        } catch (Throwable ignored) {}
        try {
            return java.util.Base64.getMimeDecoder().decode(clean);
        } catch (Throwable ignored) {
            return null;
        }
    }

    static boolean isMlKitClassesPresent() {
        try {
            Class.forName("com.google.mlkit.vision.text.TextRecognition");
            Class.forName("com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions");
            Class.forName("com.google.mlkit.vision.common.InputImage");
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * 默认免费离线中文识别提供器：基于 Apache-2.0 Google ML Kit 中文随包模型（零 GMS 联网下载）。
     */
    public static final class MlKitChineseOcrProvider implements OcrProvider {
        private volatile TextRecognizer cachedRecognizer;

        @Override
        public String getEngineName() {
            return DEFAULT_ENGINE_NAME;
        }

        @Override
        public boolean isAvailable(Context ctx) {
            return isMlKitClassesPresent();
        }

        private synchronized TextRecognizer getOrCreateRecognizer(Context ctx) {
            if (cachedRecognizer != null) {
                return cachedRecognizer;
            }
            if (ctx != null) {
                try {
                    Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
                    MlKitContext.initializeIfNeeded(app);
                } catch (Throwable ignored) {}
            }
            ChineseTextRecognizerOptions options = new ChineseTextRecognizerOptions.Builder().build();
            cachedRecognizer = TextRecognition.getClient(options);
            return cachedRecognizer;
        }

        @Override
        public OcrResult recognize(Context ctx, Bitmap bitmap, long timeoutMs) {
            final long startMs = System.currentTimeMillis();
            if (bitmap == null) {
                return OcrResult.failure(DEFAULT_ENGINE_NAME, 0L, "null_bitmap");
            }
            int origW = bitmap.getWidth();
            int origH = bitmap.getHeight();
            if (origW <= 0 || origH <= 0) {
                return OcrResult.failure(DEFAULT_ENGINE_NAME, 0L, "invalid_bitmap_dimensions");
            }

            Bitmap workBmp = bitmap;
            boolean ownsScaledBitmap = false;
            try {
                int[] scaledDims = computeScaledDimensions(origW, origH, DEFAULT_MAX_LONG_SIDE_PX);
                if (scaledDims[0] > 0 && scaledDims[1] > 0
                        && (scaledDims[0] != origW || scaledDims[1] != origH)) {
                    workBmp = Bitmap.createScaledBitmap(bitmap, scaledDims[0], scaledDims[1], true);
                    ownsScaledBitmap = (workBmp != null && workBmp != bitmap);
                }
                if (workBmp == null) {
                    workBmp = bitmap;
                }

                int workW = workBmp.getWidth();
                int workH = workBmp.getHeight();
                TextRecognizer recognizer = getOrCreateRecognizer(ctx);
                InputImage inputImage = InputImage.fromBitmap(workBmp, 0);
                long effectiveTimeout = clampTimeoutMs(timeoutMs);
                Text visionText = Tasks.await(
                        recognizer.process(inputImage), effectiveTimeout, TimeUnit.MILLISECONDS);

                List<OcrLine> parsedLines = new ArrayList<>();
                if (visionText != null) {
                    for (Text.TextBlock block : visionText.getTextBlocks()) {
                        if (block == null) continue;
                        List<Text.Line> blockLines = block.getLines();
                        if (blockLines != null && !blockLines.isEmpty()) {
                            for (Text.Line line : blockLines) {
                                if (line == null) continue;
                                String lineText = normalizeOcrLineText(line.getText());
                                if (lineText.isEmpty()) continue;
                                Rect box = line.getBoundingBox();
                                if (box != null) {
                                    int[] mapped = scaleRectBack(
                                            box.left, box.top, box.right, box.bottom,
                                            workW, workH, origW, origH);
                                    parsedLines.add(new OcrLine(lineText, mapped[0], mapped[1], mapped[2], mapped[3]));
                                } else {
                                    parsedLines.add(new OcrLine(lineText, 0, 0, 0, 0));
                                }
                            }
                        } else {
                            String blockText = normalizeOcrLineText(block.getText());
                            if (!blockText.isEmpty()) {
                                Rect box = block.getBoundingBox();
                                if (box != null) {
                                    int[] mapped = scaleRectBack(
                                            box.left, box.top, box.right, box.bottom,
                                            workW, workH, origW, origH);
                                    parsedLines.add(new OcrLine(blockText, mapped[0], mapped[1], mapped[2], mapped[3]));
                                } else {
                                    parsedLines.add(new OcrLine(blockText, 0, 0, 0, 0));
                                }
                            }
                        }
                    }
                }
                long elapsed = System.currentTimeMillis() - startMs;
                warmedUp = true;
                return OcrResult.success(DEFAULT_ENGINE_NAME, elapsed, parsedLines);
            } catch (TimeoutException te) {
                return OcrResult.failure(DEFAULT_ENGINE_NAME, System.currentTimeMillis() - startMs,
                        "mlkit_ocr_timeout");
            } catch (Throwable t) {
                return OcrResult.failure(DEFAULT_ENGINE_NAME, System.currentTimeMillis() - startMs,
                        safeErrorMessage(t));
            } finally {
                if (ownsScaledBitmap) {
                    recycleQuietly(workBmp);
                }
            }
        }

        @Override
        public synchronized void closeQuietly() {
            if (cachedRecognizer != null) {
                try {
                    cachedRecognizer.close();
                } catch (Throwable ignored) {}
                cachedRecognizer = null;
            }
        }
    }
}
