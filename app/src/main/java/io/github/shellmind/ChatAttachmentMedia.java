package io.github.shellmind;

import android.app.Activity;
import android.app.Dialog;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.PointF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.util.LruCache;
import android.view.GestureDetector;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.ScaleGestureDetector;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 本地聊天多模态媒体统一工具（ChatAttachmentMedia）：
 * 1. 图片持久化落盘至 {@code files/chat_media/<id>.jpg}（长边 <= 1280px JPEG），语音与文件同目录归档；
 * 2. 内存 LRU 缩略图缓存 + 有界线程池异步采样解码，滑动与重进历史会话零卡顿；
 * 3. 提供公共 {@code static} 全屏手势缩放看大图 Dialog（支持双指缩放、双击放大/还原、拖拽平移），可供全应用共用。
 */
public final class ChatAttachmentMedia {

    public static final String MEDIA_DIR_NAME = "chat_media";
    public static final int MAX_SAVED_IMAGE_EDGE_PX = 1280;
    public static final int MAX_VIEWER_DECODE_EDGE_PX = 2048;

    private static final AtomicInteger FILE_SEQ = new AtomicInteger(1);
    private static final LruCache<String, Bitmap> THUMB_CACHE = createThumbCache();

    private ChatAttachmentMedia() {}

    private static LruCache<String, Bitmap> createThumbCache() {
        long maxMemoryKb = Runtime.getRuntime().maxMemory() / 1024L;
        int cacheSizeKb = (int) Math.max(4 * 1024L, Math.min(16 * 1024L, maxMemoryKb / 12L));
        return new LruCache<String, Bitmap>(cacheSizeKb) {
            @Override
            protected int sizeOf(String key, Bitmap value) {
                if (value == null) return 1;
                return Math.max(1, value.getByteCount() / 1024);
            }
        };
    }

    public static File getMediaDir(Context ctx) {
        if (ctx == null) return null;
        File dir = new File(ctx.getFilesDir(), MEDIA_DIR_NAME);
        if (!dir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dir.mkdirs();
        }
        return dir;
    }

    public static HarnessSessionStore.Attachment saveJpegBase64AsAttachment(
            Context ctx,
            String base64Jpeg,
            String displayName
    ) {
        if (ctx == null || base64Jpeg == null || base64Jpeg.trim().isEmpty()) return null;
        byte[] rawBytes;
        try {
            rawBytes = Base64.getDecoder().decode(base64Jpeg.trim());
        } catch (Throwable ignored) {
            try {
                rawBytes = android.util.Base64.decode(base64Jpeg.trim(), android.util.Base64.DEFAULT);
            } catch (Throwable err) {
                return null;
            }
        }
        if (rawBytes == null || rawBytes.length == 0) return null;
        byte[] normalized = normalizeImageBytesToMaxEdge(rawBytes, MAX_SAVED_IMAGE_EDGE_PX);
        return saveJpegBytesToDir(getMediaDir(ctx), normalized, displayName);
    }

    /**
     * 纯 File 签名持久化方法，可直接被 JVM 单元测试覆盖验证。
     */
    public static HarnessSessionStore.Attachment saveJpegBytesToDir(
            File mediaDir,
            byte[] jpegBytes,
            String displayName
    ) {
        if (mediaDir == null || jpegBytes == null || jpegBytes.length == 0) return null;
        if (!mediaDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mediaDir.mkdirs();
        }
        String fileId = "img_" + System.currentTimeMillis() + "_" + FILE_SEQ.getAndIncrement() + ".jpg";
        File outFile = new File(mediaDir, fileId);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(jpegBytes);
            fos.flush();
        } catch (Throwable ignored) {
            return null;
        }
        String safeName = sanitizeDisplayName(displayName, "图片.jpg", ".jpg");
        return new HarnessSessionStore.Attachment(
                HarnessSessionStore.Attachment.KIND_IMAGE,
                outFile.getAbsolutePath(),
                safeName,
                outFile.length()
        );
    }

    public static HarnessSessionStore.Attachment saveAudioAttachment(
            Context ctx,
            byte[] wavBytes,
            String displayName
    ) {
        if (ctx == null || wavBytes == null || wavBytes.length == 0) return null;
        return saveAudioBytesToDir(getMediaDir(ctx), wavBytes, displayName);
    }

    public static HarnessSessionStore.Attachment saveAudioBytesToDir(
            File mediaDir,
            byte[] wavBytes,
            String displayName
    ) {
        if (mediaDir == null || wavBytes == null || wavBytes.length == 0) return null;
        if (!mediaDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mediaDir.mkdirs();
        }
        String fileId = "aud_" + System.currentTimeMillis() + "_" + FILE_SEQ.getAndIncrement() + ".wav";
        File outFile = new File(mediaDir, fileId);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(wavBytes);
            fos.flush();
        } catch (Throwable ignored) {
            return null;
        }
        String safeName = sanitizeDisplayName(displayName, "语音消息.wav", ".wav");
        return new HarnessSessionStore.Attachment(
                HarnessSessionStore.Attachment.KIND_AUDIO,
                outFile.getAbsolutePath(),
                safeName,
                outFile.length()
        );
    }

    public static HarnessSessionStore.Attachment saveFileBytesToDir(
            File mediaDir,
            byte[] bytes,
            String displayName,
            String kind
    ) {
        if (mediaDir == null || bytes == null || bytes.length == 0) return null;
        if (!mediaDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            mediaDir.mkdirs();
        }
        String safeKind = HarnessSessionStore.Attachment.normalizeKind(kind);
        String defaultExt = HarnessSessionStore.Attachment.KIND_PDF.equals(safeKind) ? ".pdf" : ".bin";
        String safeName = sanitizeDisplayName(displayName, "文件" + defaultExt, defaultExt);
        String ext = extractExtension(safeName, defaultExt);
        String fileId = "file_" + System.currentTimeMillis() + "_" + FILE_SEQ.getAndIncrement() + ext;
        File outFile = new File(mediaDir, fileId);
        try (FileOutputStream fos = new FileOutputStream(outFile)) {
            fos.write(bytes);
            fos.flush();
        } catch (Throwable ignored) {
            return null;
        }
        return new HarnessSessionStore.Attachment(safeKind, outFile.getAbsolutePath(), safeName, outFile.length());
    }

    public static byte[] readFileBytes(File file) {
        if (file == null || !file.isFile()) return null;
        try (FileInputStream fis = new FileInputStream(file);
             ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) {
                bos.write(buf, 0, n);
            }
            return bos.toByteArray();
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static byte[] normalizeImageBytesToMaxEdge(byte[] rawBytes, int maxEdgePx) {
        if (rawBytes == null || rawBytes.length == 0) return rawBytes;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, bounds);
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) {
                // 纯 JVM 单元测试或非解码环境直接原样落盘
                return rawBytes;
            }
            int maxSide = Math.max(w, h);
            if (maxSide <= maxEdgePx && "image/jpeg".equalsIgnoreCase(bounds.outMimeType)) {
                return rawBytes;
            }
            int sample = 1;
            while (maxSide / sample > maxEdgePx * 2) {
                sample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = sample;
            Bitmap bmp = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, opts);
            if (bmp == null) return rawBytes;
            try {
                int bw = bmp.getWidth();
                int bh = bmp.getHeight();
                int bMax = Math.max(bw, bh);
                Bitmap target = bmp;
                if (bMax > maxEdgePx) {
                    float scale = (float) maxEdgePx / bMax;
                    int nw = Math.max(1, Math.round(bw * scale));
                    int nh = Math.max(1, Math.round(bh * scale));
                    target = Bitmap.createScaledBitmap(bmp, nw, nh, true);
                }
                try {
                    ByteArrayOutputStream bos = new ByteArrayOutputStream();
                    target.compress(Bitmap.CompressFormat.JPEG, 86, bos);
                    byte[] out = bos.toByteArray();
                    return out.length > 0 ? out : rawBytes;
                } finally {
                    if (target != bmp) target.recycle();
                }
            } finally {
                bmp.recycle();
            }
        } catch (Throwable ignored) {
            return rawBytes;
        }
    }

    private static String sanitizeDisplayName(String raw, String fallback, String defaultExt) {
        String clean = raw != null ? MonoIcons.stripColorEmoji(raw).trim() : "";
        if (clean.isEmpty()) return fallback;
        if (!clean.contains(".") && defaultExt != null && !defaultExt.isEmpty()) {
            return clean + defaultExt;
        }
        return clean;
    }

    private static String extractExtension(String name, String fallbackExt) {
        if (name != null) {
            int dot = name.lastIndexOf('.');
            if (dot > 0 && dot < name.length() - 1) {
                String ext = name.substring(dot).toLowerCase(Locale.ROOT);
                if (ext.matches("\\.[a-z0-9]{1,8}")) return ext;
            }
        }
        return fallbackExt != null ? fallbackExt : ".bin";
    }

    // ==================== 缩略图异步解码与内存 LRU 缓存 ====================

    public static Bitmap getCachedThumbnail(String localPath, int reqWidthPx, int reqHeightPx) {
        if (localPath == null || localPath.isEmpty()) return null;
        String key = buildCacheKey(localPath, reqWidthPx, reqHeightPx);
        Bitmap bmp = THUMB_CACHE.get(key);
        return (bmp != null && !bmp.isRecycled()) ? bmp : null;
    }

    public static int[] readImageDimensions(File file) {
        if (file == null || !file.isFile()) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            if (bounds.outWidth > 0 && bounds.outHeight > 0) {
                return new int[]{bounds.outWidth, bounds.outHeight};
            }
        } catch (Throwable ignored) {}
        return null;
    }

    public static Bitmap decodeSampledBitmap(File file, int reqWidthPx, int reqHeightPx) {
        if (file == null || !file.isFile()) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            int w = bounds.outWidth;
            int h = bounds.outHeight;
            if (w <= 0 || h <= 0) return null;

            int targetW = Math.max(64, reqWidthPx);
            int targetH = Math.max(64, reqHeightPx);
            int inSample = 1;
            while ((w / (inSample * 2)) >= targetW && (h / (inSample * 2)) >= targetH) {
                inSample *= 2;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = inSample;
            opts.inPreferredConfig = Bitmap.Config.ARGB_8888;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (OutOfMemoryError oom) {
            try {
                THUMB_CACHE.evictAll();
            } catch (Throwable ignored) {}
            return null;
        } catch (Throwable ignored) {
            return null;
        }
    }

    public static void loadThumbnailAsync(
            final ImageView target,
            final String localPath,
            final int reqWidthPx,
            final int reqHeightPx
    ) {
        if (target == null || localPath == null || localPath.trim().isEmpty()) return;
        final String key = buildCacheKey(localPath, reqWidthPx, reqHeightPx);
        target.setTag(key);

        Bitmap cached = THUMB_CACHE.get(key);
        if (cached != null && !cached.isRecycled()) {
            target.setImageBitmap(cached);
            return;
        }

        AppExecutors.runBackground(() -> {
            File file = new File(localPath);
            Bitmap decoded = decodeSampledBitmap(file, reqWidthPx, reqHeightPx);
            if (decoded != null) {
                THUMB_CACHE.put(key, decoded);
            }
            AppExecutors.postMain(() -> {
                Object currentTag = target.getTag();
                if (key.equals(currentTag) && decoded != null && !decoded.isRecycled()) {
                    target.setImageBitmap(decoded);
                }
            });
        });
    }

    private static String buildCacheKey(String path, int w, int h) {
        return path + "@" + Math.max(64, w) + "x" + Math.max(64, h);
    }

    // ==================== 公共全屏手势缩放看大图 Dialog（全应用可共用） ====================

    public static void showFullImageViewer(Activity activity, File imageFile, String title) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (imageFile == null || !imageFile.isFile()) {
            Toast.makeText(activity.getApplicationContext(), "原图文件已不存在", Toast.LENGTH_SHORT).show();
            return;
        }
        showFullImageViewerInternal(activity, imageFile, null, title != null ? title : imageFile.getName());
    }

    public static void showFullImageViewer(Activity activity, Bitmap bitmap, String title) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()) return;
        if (bitmap == null || bitmap.isRecycled()) {
            Toast.makeText(activity.getApplicationContext(), "图片暂不可预览", Toast.LENGTH_SHORT).show();
            return;
        }
        showFullImageViewerInternal(activity, null, bitmap, title != null ? title : "图片预览");
    }

    private static void showFullImageViewerInternal(
            final Activity activity,
            final File imageFile,
            final Bitmap directBitmap,
            final String title
    ) {
        final Dialog dialog = new Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen);
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);

        FrameLayout root = new FrameLayout(activity);
        root.setBackgroundColor(Color.BLACK);
        root.setLayoutParams(new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));

        final ZoomableImageView imageView = new ZoomableImageView(activity);
        imageView.setLayoutParams(new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        root.addView(imageView);

        final TextView tvLoading = new TextView(activity);
        tvLoading.setText("正在加载原图…");
        tvLoading.setTextColor(0xCCFFFFFF);
        tvLoading.setTextSize(13f);
        FrameLayout.LayoutParams loadLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER);
        root.addView(tvLoading, loadLp);

        // 顶部半透明操作条
        final LinearLayout topBar = new LinearLayout(activity);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setBaselineAligned(false);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setBackgroundColor(0x99000000);
        int padH = dp(activity, 14);
        int padTop = dp(activity, 16);
        int padBottom = dp(activity, 12);
        topBar.setPadding(padH, padTop, padH, padBottom);

        TextView tvTitle = new TextView(activity);
        tvTitle.setText(title != null && !title.trim().isEmpty() ? title.trim() : "图片预览");
        tvTitle.setTextColor(Color.WHITE);
        tvTitle.setTextSize(14f);
        tvTitle.setTypeface(null, Typeface.BOLD);
        tvTitle.setSingleLine(true);
        tvTitle.setEllipsize(TextUtils.TruncateAt.END);
        tvTitle.setLayoutParams(new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        topBar.addView(tvTitle);

        if (imageFile != null && imageFile.isFile()) {
            TextView btnOpenExt = new TextView(activity);
            btnOpenExt.setText("其他应用");
            btnOpenExt.setTextColor(Color.WHITE);
            btnOpenExt.setTextSize(12.2f);
            btnOpenExt.setPadding(dp(activity, 10), dp(activity, 6), dp(activity, 10), dp(activity, 6));
            GradientDrawable pill = new GradientDrawable();
            pill.setColor(0x33FFFFFF);
            pill.setCornerRadius(dp(activity, 99));
            btnOpenExt.setBackground(pill);
            LinearLayout.LayoutParams oLp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            oLp.setMarginEnd(dp(activity, 8));
            btnOpenExt.setOnClickListener(v -> openExternalFile(activity, imageFile, title));
            topBar.addView(btnOpenExt, oLp);
        }

        ImageView btnClose = new ImageView(activity);
        btnClose.setImageDrawable(MonoIcons.create(activity, MonoIcons.Icon.CLOSE, 18, Color.WHITE));
        btnClose.setPadding(dp(activity, 8), dp(activity, 8), dp(activity, 8), dp(activity, 8));
        GradientDrawable closeBg = new GradientDrawable();
        closeBg.setShape(GradientDrawable.OVAL);
        closeBg.setColor(0x33FFFFFF);
        btnClose.setBackground(closeBg);
        btnClose.setContentDescription("关闭预览");
        btnClose.setOnClickListener(v -> dialog.dismiss());
        topBar.addView(btnClose, new LinearLayout.LayoutParams(dp(activity, 34), dp(activity, 34)));

        root.addView(topBar, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.TOP));

        // 底部轻提示
        final TextView tvHint = new TextView(activity);
        tvHint.setText("双指缩放 · 双击放大 · 轻点关闭");
        tvHint.setTextColor(0xB3FFFFFF);
        tvHint.setTextSize(11.5f);
        tvHint.setPadding(dp(activity, 12), dp(activity, 6), dp(activity, 12), dp(activity, 6));
        GradientDrawable hintBg = new GradientDrawable();
        hintBg.setColor(0x77000000);
        hintBg.setCornerRadius(dp(activity, 99));
        tvHint.setBackground(hintBg);
        FrameLayout.LayoutParams hintLp = new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        hintLp.bottomMargin = dp(activity, 20);
        root.addView(tvHint, hintLp);

        imageView.setOnSingleTapAction(() -> {
            if (imageView.isZoomed()) {
                boolean show = topBar.getVisibility() != View.VISIBLE;
                topBar.setVisibility(show ? View.VISIBLE : View.GONE);
                tvHint.setVisibility(show ? View.VISIBLE : View.GONE);
            } else {
                dialog.dismiss();
            }
        });

        dialog.setContentView(root);
        if (dialog.getWindow() != null) {
            dialog.getWindow().setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT);
        }
        dialog.show();

        if (directBitmap != null) {
            tvLoading.setVisibility(View.GONE);
            imageView.setZoomBitmap(directBitmap);
        } else if (imageFile != null) {
            AppExecutors.runBackground(() -> {
                Bitmap decoded = decodeSampledBitmap(imageFile, MAX_VIEWER_DECODE_EDGE_PX, MAX_VIEWER_DECODE_EDGE_PX);
                AppExecutors.postMain(() -> {
                    if (!dialog.isShowing() || activity.isFinishing() || activity.isDestroyed()) {
                        if (decoded != null && !decoded.isRecycled()) decoded.recycle();
                        return;
                    }
                    if (decoded == null) {
                        tvLoading.setText("图片解码失败");
                        return;
                    }
                    tvLoading.setVisibility(View.GONE);
                    imageView.setZoomBitmap(decoded);
                });
            });
        }
    }

    private static final int MAX_INLINE_DOC_CHARS = 160_000;

    static boolean isInlineMarkdownFile(String fileName, String mimeType) {
        String lowName = fileName != null ? fileName.trim().toLowerCase(java.util.Locale.ROOT) : "";
        String lowMime = mimeType != null ? mimeType.trim().toLowerCase(java.util.Locale.ROOT) : "";
        return lowName.endsWith(".md")
                || lowName.endsWith(".markdown")
                || lowName.endsWith(".mdown")
                || lowName.endsWith(".mkd")
                || lowMime.contains("markdown");
    }

    static boolean isInlineHtmlFile(String fileName, String mimeType) {
        String lowName = fileName != null ? fileName.trim().toLowerCase(java.util.Locale.ROOT) : "";
        String lowMime = mimeType != null ? mimeType.trim().toLowerCase(java.util.Locale.ROOT) : "";
        return lowName.endsWith(".html")
                || lowName.endsWith(".htm")
                || "text/html".equals(lowMime);
    }

    static boolean isInlinePlainTextFile(String fileName, String mimeType) {
        String lowName = fileName != null ? fileName.trim().toLowerCase(java.util.Locale.ROOT) : "";
        String lowMime = mimeType != null ? mimeType.trim().toLowerCase(java.util.Locale.ROOT) : "";
        return lowName.endsWith(".txt")
                || lowName.endsWith(".log")
                || lowName.endsWith(".json")
                || lowName.endsWith(".jsonl")
                || lowName.endsWith(".yaml")
                || lowName.endsWith(".yml")
                || lowName.endsWith(".csv")
                || lowName.endsWith(".tsv")
                || lowName.endsWith(".xml")
                || lowName.endsWith(".ini")
                || lowName.endsWith(".toml")
                || lowMime.equals("text/plain")
                || lowMime.equals("text/csv")
                || lowMime.contains("json");
    }

    static String decodeUtf8DocumentText(byte[] bytes, int maxChars) {
        if (bytes == null || bytes.length == 0) return "";
        int limitBytes = Math.min(bytes.length, Math.max(1024, maxChars * 4));
        String text = new String(bytes, 0, limitBytes, java.nio.charset.StandardCharsets.UTF_8);
        if (!text.isEmpty() && text.charAt(0) == '\uFEFF') {
            text = text.substring(1);
        }
        int safeMax = Math.max(256, maxChars);
        if (text.length() > safeMax) {
            return text.substring(0, safeMax) + "\n\n……（文档较长，已截断前 " + safeMax + " 字预览）";
        }
        if (bytes.length > limitBytes) {
            return text + "\n\n……（文档较大，已截断预览）";
        }
        return text;
    }

    /**
     * 手机端会话内优先直接阅读 Markdown / HTML / 纯文本文档，不再因为系统缺少 Markdown 应用而打不开。
     * 返回 true 表示已通过内置全屏阅读器打开；返回 false 时由调用方回退系统应用打开。
     */
    public static boolean tryOpenInlineDocument(
            Activity activity,
            byte[] bytes,
            String fileName,
            String mimeType,
            Runnable onExternalOpen,
            RichContentViewerDialog.OnPreviewFeedbackListener feedbackListener
    ) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed()
                || bytes == null || bytes.length == 0) {
            return false;
        }
        String safeName = (fileName != null && !fileName.trim().isEmpty()) ? fileName.trim() : "文档预览";
        ThemeManager theme = ThemeManager.load(activity);
        if (isInlineMarkdownFile(safeName, mimeType)) {
            String md = decodeUtf8DocumentText(bytes, MAX_INLINE_DOC_CHARS);
            RichContentViewerDialog.showRichText(activity, safeName, md, onExternalOpen, feedbackListener, theme);
            return true;
        }
        if (isInlineHtmlFile(safeName, mimeType)) {
            RichContentViewerDialog.showHtmlBytesPreview(
                    activity, safeName, bytes, onExternalOpen, feedbackListener, theme);
            return true;
        }
        if (isInlinePlainTextFile(safeName, mimeType)) {
            String body = decodeUtf8DocumentText(bytes, MAX_INLINE_DOC_CHARS);
            String low = safeName.toLowerCase(java.util.Locale.ROOT);
            String lang = low.endsWith(".json") || low.endsWith(".jsonl") ? "json"
                    : (low.endsWith(".yaml") || low.endsWith(".yml") ? "yaml"
                    : (low.endsWith(".xml") ? "xml" : ""));
            String wrapped = lang.isEmpty() ? body : ("```" + lang + "\n" + body + "\n```");
            RichContentViewerDialog.showRichText(activity, safeName, wrapped, onExternalOpen, feedbackListener, theme);
            return true;
        }
        return false;
    }

    // ==================== 文件/PDF 通用打开 ====================

    public static void openAttachmentFile(Activity activity, HarnessSessionStore.Attachment att) {
        if (activity == null || activity.isFinishing() || activity.isDestroyed() || att == null) return;
        File f = !att.localPath.isEmpty() ? new File(att.localPath) : null;
        if (f == null || !f.isFile()) {
            Toast.makeText(activity.getApplicationContext(), "该附件文件已不在本机", Toast.LENGTH_SHORT).show();
            return;
        }
        if (HarnessSessionStore.Attachment.KIND_IMAGE.equals(att.kind)) {
            showFullImageViewer(activity, f, !att.displayName.isEmpty() ? att.displayName : f.getName());
            return;
        }
        openExternalFile(activity, f, !att.displayName.isEmpty() ? att.displayName : f.getName());
    }

    private static void openExternalFile(Activity activity, File file, String displayName) {
        if (activity == null || file == null || !file.isFile()) return;
        AppExecutors.runBackground(() -> {
            byte[] bytes = readFileBytes(file);
            if (bytes == null || bytes.length == 0) {
                AppExecutors.postMain(() -> Toast.makeText(
                        activity.getApplicationContext(), "无法读取该文件", Toast.LENGTH_SHORT).show());
                return;
            }
            String name = (displayName != null && !displayName.trim().isEmpty()) ? displayName.trim() : file.getName();
            String mime = CameraCaptureProvider.inferMimeForName(name);
            Uri uri = null;
            try {
                uri = CameraCaptureProvider.saveAndCreateSharedFileUri(activity.getApplicationContext(), name, bytes);
            } catch (Throwable ignored) {}
            final Uri finalUri = uri;
            Runnable launchExternal = finalUri == null ? null : () -> {
                try {
                    Intent intent = new Intent(Intent.ACTION_VIEW);
                    intent.setDataAndType(finalUri, mime);
                    intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION | Intent.FLAG_ACTIVITY_NEW_TASK);
                    activity.startActivity(Intent.createChooser(intent, "打开 " + name));
                } catch (Throwable err) {
                    Toast.makeText(activity.getApplicationContext(), "手机里未找到可打开此类文件的应用", Toast.LENGTH_SHORT).show();
                }
            };
            AppExecutors.postMain(() -> {
                if (activity.isFinishing() || activity.isDestroyed()) return;
                if (tryOpenInlineDocument(activity, bytes, name, mime, launchExternal,
                        RichContentViewerDialog.getDefaultFeedbackListener())) {
                    return;
                }
                if (launchExternal == null) {
                    Toast.makeText(activity.getApplicationContext(), "无法生成文件预览链接", Toast.LENGTH_SHORT).show();
                    return;
                }
                launchExternal.run();
            });
        });
    }

    // ==================== 内部手势缩放 ImageView（零外部依赖） ====================

    private static final class ZoomableImageView extends ImageView {
        private final Matrix drawMatrix = new Matrix();
        private final float[] matrixVals = new float[9];
        private final ScaleGestureDetector scaleDetector;
        private final GestureDetector gestureDetector;
        private final PointF lastTouch = new PointF();

        private float baseScale = 1f;
        private float currentScale = 1f;
        private static final float MAX_ZOOM = 5.0f;
        private boolean dragging = false;
        private Runnable singleTapAction;

        ZoomableImageView(Context context) {
            super(context);
            setScaleType(ScaleType.MATRIX);
            setImageMatrix(drawMatrix);

            scaleDetector = new ScaleGestureDetector(context, new ScaleGestureDetector.SimpleOnScaleGestureListener() {
                @Override
                public boolean onScale(ScaleGestureDetector detector) {
                    float factor = detector.getScaleFactor();
                    float next = Math.max(1f, Math.min(MAX_ZOOM, currentScale * factor));
                    float delta = next / currentScale;
                    currentScale = next;
                    drawMatrix.postScale(delta, delta, detector.getFocusX(), detector.getFocusY());
                    clampTranslation();
                    setImageMatrix(drawMatrix);
                    return true;
                }
            });

            gestureDetector = new GestureDetector(context, new GestureDetector.SimpleOnGestureListener() {
                @Override
                public boolean onSingleTapConfirmed(MotionEvent e) {
                    if (singleTapAction != null) singleTapAction.run();
                    return true;
                }

                @Override
                public boolean onDoubleTap(MotionEvent e) {
                    if (currentScale > 1.05f) {
                        resetFitCenter();
                    } else {
                        float target = 2.5f;
                        float delta = target / currentScale;
                        currentScale = target;
                        drawMatrix.postScale(delta, delta, e.getX(), e.getY());
                        clampTranslation();
                        setImageMatrix(drawMatrix);
                    }
                    return true;
                }
            });
        }

        void setOnSingleTapAction(Runnable action) {
            this.singleTapAction = action;
        }

        boolean isZoomed() {
            return currentScale > 1.05f;
        }

        void setZoomBitmap(Bitmap bmp) {
            setImageBitmap(bmp);
            post(this::resetFitCenter);
        }

        @Override
        protected void onSizeChanged(int w, int h, int oldw, int oldh) {
            super.onSizeChanged(w, h, oldw, oldh);
            if (w > 0 && h > 0) {
                resetFitCenter();
            }
        }

        private void resetFitCenter() {
            if (getDrawable() == null) return;
            int vw = getWidth();
            int vh = getHeight();
            int dw = getDrawable().getIntrinsicWidth();
            int dh = getDrawable().getIntrinsicHeight();
            if (vw <= 0 || vh <= 0 || dw <= 0 || dh <= 0) return;

            baseScale = Math.min((float) vw / dw, (float) vh / dh);
            currentScale = 1f;
            drawMatrix.reset();
            drawMatrix.postScale(baseScale, baseScale);
            float tx = (vw - dw * baseScale) * 0.5f;
            float ty = (vh - dh * baseScale) * 0.5f;
            drawMatrix.postTranslate(tx, ty);
            setImageMatrix(drawMatrix);
        }

        private void clampTranslation() {
            if (getDrawable() == null) return;
            int vw = getWidth();
            int vh = getHeight();
            float scaledW = getDrawable().getIntrinsicWidth() * baseScale * currentScale;
            float scaledH = getDrawable().getIntrinsicHeight() * baseScale * currentScale;
            drawMatrix.getValues(matrixVals);
            float tx = matrixVals[Matrix.MTRANS_X];
            float ty = matrixVals[Matrix.MTRANS_Y];
            float dx = 0f;
            float dy = 0f;

            if (scaledW <= vw) {
                dx = (vw - scaledW) * 0.5f - tx;
            } else {
                if (tx > 0f) dx = -tx;
                else if (tx + scaledW < vw) dx = vw - (tx + scaledW);
            }
            if (scaledH <= vh) {
                dy = (vh - scaledH) * 0.5f - ty;
            } else {
                if (ty > 0f) dy = -ty;
                else if (ty + scaledH < vh) dy = vh - (ty + scaledH);
            }
            if (dx != 0f || dy != 0f) {
                drawMatrix.postTranslate(dx, dy);
            }
        }

        @Override
        public boolean onTouchEvent(MotionEvent event) {
            scaleDetector.onTouchEvent(event);
            gestureDetector.onTouchEvent(event);

            switch (event.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    lastTouch.set(event.getX(), event.getY());
                    dragging = true;
                    break;
                case MotionEvent.ACTION_MOVE:
                    if (dragging && !scaleDetector.isInProgress() && currentScale > 1.02f) {
                        float dx = event.getX() - lastTouch.x;
                        float dy = event.getY() - lastTouch.y;
                        drawMatrix.postTranslate(dx, dy);
                        clampTranslation();
                        setImageMatrix(drawMatrix);
                        lastTouch.set(event.getX(), event.getY());
                    }
                    break;
                case MotionEvent.ACTION_POINTER_UP:
                    dragging = false;
                    break;
                case MotionEvent.ACTION_UP:
                case MotionEvent.ACTION_CANCEL:
                    dragging = false;
                    break;
                default:
                    break;
            }
            return true;
        }
    }

    private static int dp(Context ctx, int value) {
        if (ctx == null || ctx.getResources() == null || ctx.getResources().getDisplayMetrics() == null) {
            return value;
        }
        return Math.round(value * ctx.getResources().getDisplayMetrics().density);
    }
}
