package io.github.shellmind;

import android.content.ContentResolver;
import android.content.Context;
import android.content.Intent;
import android.database.Cursor;
import android.net.Uri;
import android.os.Build;
import android.provider.OpenableColumns;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 全系统分享接管解析助手（{@link Intent#ACTION_SEND} + {@link Intent#ACTION_SEND_MULTIPLE}）：
 * 1. 自动识别并分流多图、单图、PDF 文档、短链/网页与纯文本，封装为统一 {@link HarnessSessionStore.Attachment}；
 * 2. 图片自动开放「离线中文识字」入口，直接调用 {@link LocalOcrEngine} 零外发提字；
 * 3. 检测到短链或网页链接时自动调用 {@link ShareLinkResolver} 提取纯净标题与正文摘要；
 * 4. 存入备忘录时同步将分享图片持久化留存到独立 {@code pocket_media/} 目录并关联备忘条目。
 */
public final class ShareIntakeHelper {

    public static final int MAX_SHARED_ATTACHMENTS = 8;
    public static final long MAX_PDF_BYTES = 25L * 1024L * 1024L;
    public static final String POCKET_MEDIA_DIR_NAME = "pocket_media";
    public static final String POCKET_ATTACHMENTS_FILE = "pocket_attachments.json";

    private static final AtomicInteger MEDIA_SEQ = new AtomicInteger(1);

    private static final Set<String> SHORT_LINK_HOSTS = Collections.unmodifiableSet(new LinkedHashSet<>(Arrays.asList(
            "xhslink.com", "v.douyin.com", "b23.tv", "t.cn", "tb.cn", "m.tb.cn",
            "dpurl.cn", "dwz.cn", "bit.ly", "tinyurl.com", "suo.im", "url.cn",
            "kuaishou.com", "v.kuaishou.com", "weibo.cn", "3.cn", "u.jd.com", "e.tb.cn"
    )));

    public enum ShareCategory {
        EMPTY,
        TEXT_PLAIN,
        LINK_WEB,
        SINGLE_IMAGE,
        MULTI_IMAGE,
        PDF_DOCUMENT,
        MIXED_MEDIA
    }

    public interface LinkResolverPort {
        JSONObject resolve(String rawTextOrUrl);
    }

    public interface IntakeCallback {
        void onParsed(SharePayload payload);
    }

    public interface OcrCallback {
        void onFinished(BatchOcrSummary summary);
    }

    public interface FileOcrPort {
        LocalOcrEngine.OcrResult recognizeFile(Context ctx, File imageFile, long timeoutMs);
    }

    private static final FileOcrPort DEFAULT_FILE_OCR_PORT =
            (ctx, imageFile, timeoutMs) -> LocalOcrEngine.recognizeImageFileSync(ctx, imageFile, timeoutMs);

    /**
     * 经过 ShareLinkResolver 清洗的网页/短链摘要。
     */
    public static final class LinkDigest {
        public final boolean ok;
        public final String originalUrl;
        public final String finalUrl;
        public final String title;
        public final String description;
        public final String snippet;
        public final boolean videoNote;
        public final String error;

        public LinkDigest(
                boolean ok,
                String originalUrl,
                String finalUrl,
                String title,
                String description,
                String snippet,
                boolean videoNote,
                String error
        ) {
            this.ok = ok;
            this.originalUrl = safe(originalUrl);
            this.finalUrl = safe(finalUrl).isEmpty() ? this.originalUrl : safe(finalUrl);
            this.title = safe(title);
            this.description = safe(description);
            this.snippet = safe(snippet);
            this.videoNote = videoNote;
            this.error = safe(error);
        }

        public static LinkDigest fromResolverJson(JSONObject obj) {
            if (obj == null) {
                return new LinkDigest(false, "", "", "", "", "", false, "empty_response");
            }
            return new LinkDigest(
                    obj.optBoolean("ok", false),
                    obj.optString("originalUrl", ""),
                    obj.optString("finalUrl", ""),
                    obj.optString("title", ""),
                    obj.optString("description", ""),
                    obj.optString("snippet", ""),
                    obj.optBoolean("isVideoNote", false),
                    obj.optString("error", "")
            );
        }

        public boolean hasReadableContent() {
            return !title.isEmpty() || !description.isEmpty() || !snippet.isEmpty();
        }

        public String formatCleanSummary(int maxSnippetChars) {
            StringBuilder sb = new StringBuilder();
            if (!title.isEmpty()) {
                sb.append("标题：").append(title);
            }
            String body = !description.isEmpty() ? description : snippet;
            if (!body.isEmpty()) {
                int cap = Math.max(80, maxSnippetChars);
                String trimmed = body.length() > cap ? (body.substring(0, cap - 1).trim() + "…") : body;
                if (sb.length() > 0) sb.append('\n');
                sb.append("摘要：").append(trimmed);
            }
            if (!finalUrl.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append("链接：").append(finalUrl);
            }
            return sb.toString();
        }
    }

    /**
     * 批量离线中文识字结果。
     */
    public static final class BatchOcrSummary {
        public final boolean ok;
        public final int totalImages;
        public final int recognizedImages;
        public final long totalElapsedMs;
        public final String engineName;
        public final String combinedText;
        public final String error;

        public BatchOcrSummary(
                boolean ok,
                int totalImages,
                int recognizedImages,
                long totalElapsedMs,
                String engineName,
                String combinedText,
                String error
        ) {
            this.ok = ok;
            this.totalImages = Math.max(0, totalImages);
            this.recognizedImages = Math.max(0, recognizedImages);
            this.totalElapsedMs = Math.max(0L, totalElapsedMs);
            this.engineName = safe(engineName);
            this.combinedText = safe(combinedText);
            this.error = safe(error);
        }
    }

    /**
     * 分享内容保存到备忘录后的持久化结果（包含独立留存的原图附件）。
     */
    public static final class PocketSaveResult {
        public final boolean ok;
        public final String pocketItemId;
        public final String topic;
        public final String note;
        public final List<HarnessSessionStore.Attachment> preservedAttachments;

        public PocketSaveResult(
                boolean ok,
                String pocketItemId,
                String topic,
                String note,
                List<HarnessSessionStore.Attachment> preservedAttachments
        ) {
            this.ok = ok;
            this.pocketItemId = safe(pocketItemId);
            this.topic = safe(topic);
            this.note = safe(note);
            this.preservedAttachments = preservedAttachments != null
                    ? Collections.unmodifiableList(new ArrayList<>(preservedAttachments))
                    : Collections.emptyList();
        }
    }

    /**
     * 分享接收入口动作按钮描述符（供 MainActivity 卡片按序渲染）。
     */
    public static final class IntakeAction {
        public static final String ID_OFFLINE_OCR = "offline_ocr";
        public static final String ID_SAVE_POCKET = "save_pocket";
        public static final String ID_ORGANIZE_OFFLINE = "organize_offline";
        public static final String ID_SEND_TO_AI = "send_to_ai";
        public static final String ID_SEND_TO_DESKTOP = "send_to_desktop";

        public final String id;
        public final String label;
        public final boolean primary;

        public IntakeAction(String id, String label, boolean primary) {
            this.id = id;
            this.label = label;
            this.primary = primary;
        }
    }

    /**
     * 归一化后的分享解析结果载荷。
     */
    public static final class SharePayload {
        public final ShareCategory category;
        public final String rawSubject;
        public final String rawText;
        public final String detectedUrl;
        public final List<HarnessSessionStore.Attachment> attachments;
        public final String primaryImageBase64;
        public final List<String> imagePaths;
        public final List<String> pdfPaths;
        public final LinkDigest linkDigest;
        public final boolean supportsOfflineOcr;
        public final boolean hasWebLink;
        public final String previewTitle;
        public final String previewSummary;

        public SharePayload(
                ShareCategory category,
                String rawSubject,
                String rawText,
                String detectedUrl,
                List<HarnessSessionStore.Attachment> attachments,
                String primaryImageBase64,
                LinkDigest linkDigest
        ) {
            this.category = category != null ? category : ShareCategory.EMPTY;
            this.rawSubject = safe(rawSubject);
            this.rawText = safe(rawText);
            this.detectedUrl = safe(detectedUrl);
            List<HarnessSessionStore.Attachment> safeAtts = attachments != null
                    ? new ArrayList<>(attachments) : new ArrayList<>();
            this.attachments = Collections.unmodifiableList(safeAtts);
            this.primaryImageBase64 = safe(primaryImageBase64);

            List<String> imgs = new ArrayList<>();
            List<String> pdfs = new ArrayList<>();
            for (HarnessSessionStore.Attachment att : safeAtts) {
                if (att == null || att.localPath.isEmpty()) continue;
                if (HarnessSessionStore.Attachment.KIND_IMAGE.equals(att.kind)) {
                    imgs.add(att.localPath);
                } else if (HarnessSessionStore.Attachment.KIND_PDF.equals(att.kind)) {
                    pdfs.add(att.localPath);
                }
            }
            this.imagePaths = Collections.unmodifiableList(imgs);
            this.pdfPaths = Collections.unmodifiableList(pdfs);
            this.linkDigest = linkDigest;
            this.supportsOfflineOcr = !imgs.isEmpty();
            this.hasWebLink = !this.detectedUrl.isEmpty();
            this.previewTitle = buildPreviewTitle(this.category, imgs.size(), pdfs.size(), safeAtts.size(), linkDigest);
            this.previewSummary = buildPreviewSummary(this.rawText, this.detectedUrl, safeAtts, linkDigest);
        }

        public boolean isEmpty() {
            return category == ShareCategory.EMPTY
                    && rawText.isEmpty()
                    && detectedUrl.isEmpty()
                    && attachments.isEmpty();
        }

        public String buildPocketTopic() {
            if (linkDigest != null && !linkDigest.title.isEmpty()) {
                return truncate(linkDigest.title, 36);
            }
            if (!rawSubject.isEmpty()) {
                return truncate(rawSubject, 36);
            }
            if (!rawText.isEmpty()) {
                return truncate(rawText.replace('\n', ' '), 36);
            }
            if (!imagePaths.isEmpty() && !pdfPaths.isEmpty()) {
                return "分享图文与 PDF 备忘";
            }
            if (imagePaths.size() > 1) {
                return "分享多图备忘（" + imagePaths.size() + " 张）";
            }
            if (imagePaths.size() == 1) {
                return "分享图片备忘";
            }
            if (!pdfPaths.isEmpty()) {
                String name = attachments.isEmpty() ? "PDF 文档" : attachments.get(0).displayName;
                return "分享 PDF：" + truncate(name, 26);
            }
            return "系统分享备忘";
        }

        public String buildPocketNote(String optionalOcrText) {
            StringBuilder sb = new StringBuilder();
            if (linkDigest != null && linkDigest.hasReadableContent()) {
                sb.append(linkDigest.formatCleanSummary(300));
            } else if (!rawText.isEmpty()) {
                sb.append(rawText);
            }
            if (!attachments.isEmpty()) {
                if (sb.length() > 0) sb.append('\n');
                sb.append("已随备忘留存附件 ").append(attachments.size()).append(" 份：");
                for (int i = 0; i < attachments.size(); i++) {
                    if (i > 0) sb.append("、");
                    sb.append(attachments.get(i).displayName);
                }
            }
            String cleanOcr = safe(optionalOcrText);
            if (!cleanOcr.isEmpty()) {
                if (sb.length() > 0) sb.append("\n\n");
                sb.append("离线识字摘要：\n").append(truncate(cleanOcr, 600));
            }
            return sb.length() > 0 ? sb.toString() : "来自系统分享";
        }

        public String buildAiPrompt(String userNote) {
            StringBuilder sb = new StringBuilder();
            String custom = safe(userNote);
            if (!custom.isEmpty()) {
                sb.append(custom).append("\n\n");
            } else if (!imagePaths.isEmpty() && !pdfPaths.isEmpty()) {
                sb.append("请帮我查看这些分享过来的图片和 PDF 文档并整理核心要点。\n\n");
            } else if (imagePaths.size() > 1) {
                sb.append("请帮我查看这 ").append(imagePaths.size()).append(" 张分享图片，对比并整理重点信息。\n\n");
            } else if (imagePaths.size() == 1) {
                sb.append("请帮我看看这张分享图片并整理要点。\n\n");
            } else if (!pdfPaths.isEmpty()) {
                sb.append("请帮我阅读这份分享过来的 PDF 文档并提炼核心结论。\n\n");
            } else if (hasWebLink) {
                sb.append("请帮我整理这条分享网页的重点内容：\n\n");
            } else {
                sb.append("请帮我整理并处理这条分享内容：\n\n");
            }

            if (linkDigest != null && linkDigest.hasReadableContent()) {
                sb.append(linkDigest.formatCleanSummary(1200)).append("\n");
            } else if (!rawText.isEmpty()) {
                sb.append(rawText).append("\n");
            }
            if (!attachments.isEmpty()) {
                sb.append("附带文件：");
                for (int i = 0; i < attachments.size(); i++) {
                    if (i > 0) sb.append("，");
                    sb.append(attachments.get(i).displayName);
                }
            }
            return sb.toString().trim();
        }
    }

    private ShareIntakeHelper() {}

    // ==================== 1. 分流与识别纯逻辑（JVM 直接可测） ====================

    public static boolean isSupportedShareIntent(Intent intent) {
        if (intent == null) return false;
        String action = intent.getAction();
        return Intent.ACTION_SEND.equals(action) || Intent.ACTION_SEND_MULTIPLE.equals(action);
    }

    public static boolean isImageMimeOrName(String mime, String name) {
        String m = safe(mime).toLowerCase(Locale.ROOT);
        if (m.startsWith("image/")) return true;
        String n = safe(name).toLowerCase(Locale.ROOT);
        return n.endsWith(".jpg") || n.endsWith(".jpeg") || n.endsWith(".png")
                || n.endsWith(".webp") || n.endsWith(".bmp") || n.endsWith(".heic") || n.endsWith(".gif");
    }

    public static boolean isPdfMimeOrName(String mime, String name) {
        String m = safe(mime).toLowerCase(Locale.ROOT);
        if ("application/pdf".equals(m) || m.endsWith("/pdf")) return true;
        String n = safe(name).toLowerCase(Locale.ROOT);
        return n.endsWith(".pdf");
    }

    public static String extractShareableUrl(String rawText) {
        return ShareLinkResolver.extractFirstUrl(rawText);
    }

    public static boolean isLikelyShortLink(String url) {
        String clean = safe(url).toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) return false;
        try {
            java.net.URI uri = java.net.URI.create(clean);
            String host = uri.getHost();
            if (host == null) return false;
            String h = host.toLowerCase(Locale.ROOT);
            if (SHORT_LINK_HOSTS.contains(h)) return true;
            for (String shortHost : SHORT_LINK_HOSTS) {
                if (h.endsWith("." + shortHost)) return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    /**
     * 按 action、MIME、正文及附件列表准确分流分享场景。
     */
    public static ShareCategory classifyShare(
            String action,
            String mimeType,
            String rawText,
            List<String> itemMimesOrNames
    ) {
        int imgCount = 0;
        int pdfCount = 0;
        int otherCount = 0;

        if (itemMimesOrNames != null) {
            for (String token : itemMimesOrNames) {
                String t = safe(token);
                if (t.isEmpty()) continue;
                if (isImageMimeOrName(t, t)) {
                    imgCount++;
                } else if (isPdfMimeOrName(t, t)) {
                    pdfCount++;
                } else {
                    otherCount++;
                }
            }
        }

        if (imgCount == 0 && pdfCount == 0 && otherCount == 0) {
            String mime = safe(mimeType).toLowerCase(Locale.ROOT);
            if (mime.startsWith("image/")) {
                return Intent.ACTION_SEND_MULTIPLE.equals(action)
                        ? ShareCategory.MULTI_IMAGE
                        : ShareCategory.SINGLE_IMAGE;
            }
            if (isPdfMimeOrName(mime, "")) {
                return ShareCategory.PDF_DOCUMENT;
            }
        }

        if (imgCount > 0 && pdfCount == 0 && otherCount == 0) {
            return imgCount > 1 ? ShareCategory.MULTI_IMAGE : ShareCategory.SINGLE_IMAGE;
        }
        if (pdfCount > 0 && imgCount == 0 && otherCount == 0) {
            return ShareCategory.PDF_DOCUMENT;
        }
        if (imgCount > 0 || pdfCount > 0 || otherCount > 0) {
            return ShareCategory.MIXED_MEDIA;
        }

        String text = safe(rawText);
        if (text.isEmpty()) {
            return ShareCategory.EMPTY;
        }
        String url = extractShareableUrl(text);
        if (!url.isEmpty()) {
            return ShareCategory.LINK_WEB;
        }
        return ShareCategory.TEXT_PLAIN;
    }

    /**
     * 为分享结果生成标准 UI 动作清单（图片自动包含「离线中文识字」与「存进临时备忘(保留原图)」）。
     */
    public static List<IntakeAction> buildShareIntakeActions(
            SharePayload payload,
            boolean hasDirectAi,
            boolean desktopConnected
    ) {
        if (payload == null || payload.isEmpty()) return Collections.emptyList();
        List<IntakeAction> actions = new ArrayList<>();
        if (payload.supportsOfflineOcr) {
            actions.add(new IntakeAction(IntakeAction.ID_OFFLINE_OCR, "离线中文识字", false));
        }
        actions.add(new IntakeAction(
                IntakeAction.ID_SAVE_POCKET,
                payload.supportsOfflineOcr ? "存进临时备忘（留存原图）" : "存进临时备忘",
                false
        ));
        if (!payload.rawText.isEmpty() || (payload.linkDigest != null && payload.linkDigest.hasReadableContent())) {
            actions.add(new IntakeAction(IntakeAction.ID_ORGANIZE_OFFLINE, "离线整理要点", false));
        }
        if (desktopConnected && !payload.attachments.isEmpty()) {
            actions.add(new IntakeAction(IntakeAction.ID_SEND_TO_DESKTOP, "发到电脑", false));
        }
        if (hasDirectAi) {
            actions.add(new IntakeAction(IntakeAction.ID_SEND_TO_AI, "让 AI 处理", true));
        }
        return Collections.unmodifiableList(actions);
    }

    // ==================== 2. Android Intent 全量解析（单/多图、PDF、文本、短链） ====================

    public static void parseIntentAsync(
            final Context ctx,
            final Intent intent,
            final boolean resolveWebLink,
            final IntakeCallback callback
    ) {
        if (callback == null) return;
        final Context app = ctx != null ? ctx.getApplicationContext() : null;
        AppExecutors.runIo(() -> {
            SharePayload payload = parseIntentSync(app, intent, resolveWebLink);
            AppExecutors.postMain(() -> callback.onParsed(payload));
        });
    }

    public static SharePayload parseIntentSync(Context ctx, Intent intent, boolean resolveWebLink) {
        if (ctx == null || !isSupportedShareIntent(intent)) {
            return new SharePayload(ShareCategory.EMPTY, "", "", "", Collections.emptyList(), "", null);
        }
        String action = intent.getAction();
        String mimeType = safe(intent.getType());
        String subject = safe(intent.getStringExtra(Intent.EXTRA_SUBJECT));
        String sharedText = safe(intent.getStringExtra(Intent.EXTRA_TEXT));
        String combinedText = combineSubjectAndText(subject, sharedText);

        List<Uri> streamUris = extractStreamUris(intent);
        List<HarnessSessionStore.Attachment> attachments = new ArrayList<>();
        List<String> itemTokens = new ArrayList<>();
        String primaryImageB64 = "";

        File mediaDir = ChatAttachmentMedia.getMediaDir(ctx);
        int limit = Math.min(streamUris.size(), MAX_SHARED_ATTACHMENTS);
        for (int i = 0; i < limit; i++) {
            Uri uri = streamUris.get(i);
            if (uri == null) continue;
            String itemMime = resolveUriMime(ctx, uri, mimeType);
            String displayName = resolveUriDisplayName(ctx, uri, itemMime, i + 1);
            itemTokens.add(!itemMime.isEmpty() ? itemMime : displayName);

            if (isImageMimeOrName(itemMime, displayName)) {
                VisionGateway.ImagePayload imgPayload = VisionGateway.compressImageToJpegBase64(ctx, uri, null, 1280);
                if (imgPayload != null && imgPayload.base64 != null && !imgPayload.base64.isEmpty()) {
                    if (primaryImageB64.isEmpty()) {
                        primaryImageB64 = imgPayload.base64;
                    }
                    HarnessSessionStore.Attachment att = ChatAttachmentMedia.saveJpegBase64AsAttachment(
                            ctx, imgPayload.base64, displayName);
                    if (att != null) {
                        attachments.add(att);
                    }
                }
            } else {
                String kind = isPdfMimeOrName(itemMime, displayName)
                        ? HarnessSessionStore.Attachment.KIND_PDF
                        : HarnessSessionStore.Attachment.KIND_FILE;
                byte[] bytes = readUriBytesLimited(ctx, uri, MAX_PDF_BYTES);
                if (bytes != null && bytes.length > 0) {
                    HarnessSessionStore.Attachment att =
                            ChatAttachmentMedia.saveFileBytesToDir(mediaDir, bytes, displayName, kind);
                    if (att != null) {
                        attachments.add(att);
                    }
                }
            }
        }

        String url = extractShareableUrl(combinedText);
        LinkDigest linkDigest = null;
        if (resolveWebLink && !url.isEmpty() && !ExecutionGuard.isExplicitOfflineModeEnabled()) {
            linkDigest = LinkDigest.fromResolverJson(ShareLinkResolver.resolveAndSummarize(url));
        }

        ShareCategory category = classifyShare(action, mimeType, combinedText, itemTokens);
        return new SharePayload(category, subject, combinedText, url, attachments, primaryImageB64, linkDigest);
    }

    /**
     * 纯 File 重载：支持在无 Android ContentResolver 环境下（如 JVM 单测或本地文件路径直投）
     * 完整封装多图、PDF、文本与短链解析。
     */
    public static SharePayload buildPayloadFromLocalFiles(
            File mediaDir,
            String subject,
            String rawText,
            List<File> sourceFiles,
            LinkResolverPort linkResolver
    ) {
        String combinedText = combineSubjectAndText(subject, rawText);
        List<HarnessSessionStore.Attachment> attachments = new ArrayList<>();
        List<String> itemTokens = new ArrayList<>();
        String primaryImageB64 = "";

        if (sourceFiles != null) {
            int count = Math.min(sourceFiles.size(), MAX_SHARED_ATTACHMENTS);
            for (int i = 0; i < count; i++) {
                File src = sourceFiles.get(i);
                if (src == null || !src.isFile()) continue;
                String name = src.getName();
                itemTokens.add(name);
                byte[] bytes = ChatAttachmentMedia.readFileBytes(src);
                if (bytes == null || bytes.length == 0) continue;

                if (isImageMimeOrName("", name)) {
                    HarnessSessionStore.Attachment att = ChatAttachmentMedia.saveJpegBytesToDir(mediaDir, bytes, name);
                    if (att != null) {
                        attachments.add(att);
                        if (primaryImageB64.isEmpty()) {
                            primaryImageB64 = java.util.Base64.getEncoder().encodeToString(bytes);
                        }
                    }
                } else {
                    String kind = isPdfMimeOrName("", name)
                            ? HarnessSessionStore.Attachment.KIND_PDF
                            : HarnessSessionStore.Attachment.KIND_FILE;
                    HarnessSessionStore.Attachment att =
                            ChatAttachmentMedia.saveFileBytesToDir(mediaDir, bytes, name, kind);
                    if (att != null) {
                        attachments.add(att);
                    }
                }
            }
        }

        String url = extractShareableUrl(combinedText);
        LinkDigest digest = null;
        if (!url.isEmpty() && linkResolver != null && !ExecutionGuard.isExplicitOfflineModeEnabled()) {
            JSONObject resolved = linkResolver.resolve(url);
            digest = LinkDigest.fromResolverJson(resolved);
        }

        String action = attachments.size() > 1 ? Intent.ACTION_SEND_MULTIPLE : Intent.ACTION_SEND;
        ShareCategory category = classifyShare(action, "", combinedText, itemTokens);
        return new SharePayload(category, subject, combinedText, url, attachments, primaryImageB64, digest);
    }

    // ==================== 3. 图片离线中文识字（直连 LocalOcrEngine） ====================

    public static void runOfflineChineseOcrAsync(
            final Context ctx,
            final List<String> imagePaths,
            final OcrCallback callback
    ) {
        if (callback == null) return;
        final Context app = ctx != null ? ctx.getApplicationContext() : null;
        AppExecutors.runIo(() -> {
            BatchOcrSummary summary = runOfflineChineseOcrSync(app, imagePaths);
            AppExecutors.postMain(() -> callback.onFinished(summary));
        });
    }

    public static BatchOcrSummary runOfflineChineseOcrSync(Context ctx, List<String> imagePaths) {
        return runOfflineChineseOcrSync(ctx, imagePaths, DEFAULT_FILE_OCR_PORT);
    }

    public static BatchOcrSummary runOfflineChineseOcrSync(
            Context ctx,
            List<String> imagePaths,
            FileOcrPort ocrPort
    ) {
        if (imagePaths == null || imagePaths.isEmpty()) {
            return new BatchOcrSummary(false, 0, 0, 0L, LocalOcrEngine.getActiveEngineName(), "", "没有可识别的图片");
        }
        FileOcrPort effectivePort = ocrPort != null ? ocrPort : DEFAULT_FILE_OCR_PORT;
        String engineName = LocalOcrEngine.getActiveEngineName();
        long totalElapsed = 0L;
        int okCount = 0;
        StringBuilder sb = new StringBuilder();
        String lastError = "";
        int total = Math.min(imagePaths.size(), MAX_SHARED_ATTACHMENTS);

        for (int i = 0; i < total; i++) {
            String path = safe(imagePaths.get(i));
            if (path.isEmpty()) continue;
            File f = new File(path);
            LocalOcrEngine.OcrResult res = effectivePort.recognizeFile(
                    ctx, f, LocalOcrEngine.recommendedFallbackTimeoutMs());
            if (res == null) continue;
            totalElapsed += res.elapsedMs;
            if (!res.engineName.isEmpty()) engineName = res.engineName;
            if (res.hasReadableText()) {
                okCount++;
                if (sb.length() > 0) sb.append("\n\n");
                if (total > 1) {
                    sb.append("【图 ").append(i + 1).append("】\n");
                }
                sb.append(res.compactText);
            } else if (!res.error.isEmpty()) {
                lastError = res.error;
            }
        }

        if (okCount > 0) {
            return new BatchOcrSummary(true, total, okCount, totalElapsed, engineName, sb.toString().trim(), "");
        }
        return new BatchOcrSummary(false, total, 0, totalElapsed, engineName, "",
                lastError.isEmpty() ? "未在图片中识别到清晰中文文字" : lastError);
    }

    // ==================== 4. 分享图片随备忘录独立落盘留存 ====================

    public static PocketSaveResult saveShareToPocket(
            Context ctx,
            SharePayload payload,
            String optionalOcrText
    ) {
        if (ctx == null || payload == null || payload.isEmpty()) {
            return new PocketSaveResult(false, "", "", "", Collections.emptyList());
        }
        return saveShareToPocketToDir(ctx.getFilesDir(), ctx, payload, optionalOcrText);
    }

    /**
     * 纯 File 签名：将分享附件（尤其是图片）拷贝留存到独立 {@code pocket_media/} 目录，
     * 并与备忘条目 ID 绑定写入 {@code pocket_attachments.json}，便于离线回看原图与单测核验。
     */
    public static synchronized PocketSaveResult saveShareToPocketToDir(
            File filesDir,
            Context ctxOrNull,
            SharePayload payload,
            String optionalOcrText
    ) {
        if (filesDir == null || payload == null || payload.isEmpty()) {
            return new PocketSaveResult(false, "", "", "", Collections.emptyList());
        }
        File pocketMediaDir = new File(filesDir, POCKET_MEDIA_DIR_NAME);
        if (!pocketMediaDir.exists()) {
            //noinspection ResultOfMethodCallIgnored
            pocketMediaDir.mkdirs();
        }

        List<HarnessSessionStore.Attachment> preserved = new ArrayList<>();
        for (HarnessSessionStore.Attachment att : payload.attachments) {
            if (att == null || att.localPath.isEmpty()) continue;
            File src = new File(att.localPath);
            if (!src.isFile()) continue;
            File copied = copyFileToPocketDir(src, pocketMediaDir, att.kind, att.displayName);
            if (copied != null && copied.isFile()) {
                preserved.add(new HarnessSessionStore.Attachment(
                        att.kind, copied.getAbsolutePath(), att.displayName, copied.length()));
            }
        }

        String topic = payload.buildPocketTopic();
        String note = payload.buildPocketNote(optionalOcrText);
        String pocketId = "pocket_share_" + System.currentTimeMillis() + "_" + MEDIA_SEQ.getAndIncrement();

        if (ctxOrNull != null) {
            JSONObject entry = DualMemoryVault.addPocketItem(ctxOrNull, "share", topic, note, 72);
            if (entry != null && entry.has("id")) {
                pocketId = entry.optString("id", pocketId);
            }
        }

        if (!preserved.isEmpty()) {
            savePocketAttachmentIndex(filesDir, pocketId, preserved);
        }
        return new PocketSaveResult(true, pocketId, topic, note, preserved);
    }

    public static List<HarnessSessionStore.Attachment> loadPocketAttachments(Context ctx, String pocketItemId) {
        if (ctx == null) return Collections.emptyList();
        return loadPocketAttachmentsFromDir(ctx.getFilesDir(), pocketItemId);
    }

    public static synchronized List<HarnessSessionStore.Attachment> loadPocketAttachmentsFromDir(
            File filesDir,
            String pocketItemId
    ) {
        if (filesDir == null || safe(pocketItemId).isEmpty()) return Collections.emptyList();
        JSONObject root = readPocketAttachmentIndex(filesDir);
        JSONArray arr = root.optJSONArray(pocketItemId.trim());
        return HarnessSessionStore.Attachment.fromJsonArray(arr);
    }

    // ==================== 内部工具方法 ====================

    @SuppressWarnings("deprecation")
    private static List<Uri> extractStreamUris(Intent intent) {
        List<Uri> out = new ArrayList<>();
        if (intent == null) return out;
        String action = intent.getAction();
        if (Intent.ACTION_SEND_MULTIPLE.equals(action)) {
            ArrayList<Uri> list;
            if (Build.VERSION.SDK_INT >= 33) {
                list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM, Uri.class);
            } else {
                list = intent.getParcelableArrayListExtra(Intent.EXTRA_STREAM);
            }
            if (list != null) {
                for (Uri u : list) {
                    if (u != null && !out.contains(u)) out.add(u);
                }
            }
        } else if (Intent.ACTION_SEND.equals(action)) {
            Uri single;
            if (Build.VERSION.SDK_INT >= 33) {
                single = intent.getParcelableExtra(Intent.EXTRA_STREAM, Uri.class);
            } else {
                single = intent.getParcelableExtra(Intent.EXTRA_STREAM);
            }
            if (single != null) {
                out.add(single);
            }
        }
        return out;
    }

    private static String resolveUriMime(Context ctx, Uri uri, String fallbackMime) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (cr != null) {
                String resolved = cr.getType(uri);
                if (resolved != null && !resolved.trim().isEmpty()) {
                    return resolved.trim();
                }
            }
        } catch (Throwable ignored) {}
        return safe(fallbackMime);
    }

    private static String resolveUriDisplayName(Context ctx, Uri uri, String mime, int index) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (cr != null) {
                try (Cursor c = cr.query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
                    if (c != null && c.moveToFirst()) {
                        String n = c.getString(0);
                        if (n != null && !n.trim().isEmpty()) {
                            return n.trim();
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}
        if (isPdfMimeOrName(mime, "")) {
            return "分享文档_" + index + ".pdf";
        }
        if (isImageMimeOrName(mime, "")) {
            return "分享图片_" + index + ".jpg";
        }
        return "分享文件_" + index;
    }

    private static byte[] readUriBytesLimited(Context ctx, Uri uri, long maxBytes) {
        try {
            ContentResolver cr = ctx.getContentResolver();
            if (cr == null) return null;
            try (InputStream is = cr.openInputStream(uri);
                 ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
                if (is == null) return null;
                byte[] buf = new byte[8192];
                long total = 0L;
                int n;
                while ((n = is.read(buf)) > 0) {
                    total += n;
                    if (total > maxBytes) {
                        return null;
                    }
                    bos.write(buf, 0, n);
                }
                return bos.toByteArray();
            }
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static File copyFileToPocketDir(File src, File pocketMediaDir, String kind, String displayName) {
        String ext = ".bin";
        if (HarnessSessionStore.Attachment.KIND_IMAGE.equals(kind)) {
            ext = ".jpg";
        } else if (HarnessSessionStore.Attachment.KIND_PDF.equals(kind)) {
            ext = ".pdf";
        } else if (displayName != null) {
            int dot = displayName.lastIndexOf('.');
            if (dot > 0 && dot < displayName.length() - 1) {
                String candidate = displayName.substring(dot).toLowerCase(Locale.ROOT);
                if (candidate.matches("\\.[a-z0-9]{1,8}")) ext = candidate;
            }
        }
        File dest = new File(pocketMediaDir,
                "pkt_" + System.currentTimeMillis() + "_" + MEDIA_SEQ.getAndIncrement() + ext);
        try (FileInputStream fis = new FileInputStream(src);
             FileOutputStream fos = new FileOutputStream(dest)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = fis.read(buf)) > 0) {
                fos.write(buf, 0, n);
            }
            fos.flush();
            return dest;
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static JSONObject readPocketAttachmentIndex(File filesDir) {
        File idxFile = new File(filesDir, POCKET_ATTACHMENTS_FILE);
        if (!idxFile.isFile() || idxFile.length() <= 2) {
            return new JSONObject();
        }
        try (FileInputStream fis = new FileInputStream(idxFile)) {
            byte[] buf = new byte[(int) Math.min(idxFile.length(), 512 * 1024)];
            int n = fis.read(buf);
            if (n > 0) {
                return new JSONObject(new String(buf, 0, n, StandardCharsets.UTF_8));
            }
        } catch (Throwable ignored) {}
        return new JSONObject();
    }

    private static void savePocketAttachmentIndex(
            File filesDir,
            String pocketId,
            List<HarnessSessionStore.Attachment> attachments
    ) {
        JSONObject root = readPocketAttachmentIndex(filesDir);
        try {
            root.put(pocketId, HarnessSessionStore.Attachment.toJsonArray(attachments));
            File idxFile = new File(filesDir, POCKET_ATTACHMENTS_FILE);
            try (FileOutputStream fos = new FileOutputStream(idxFile)) {
                fos.write(root.toString(2).getBytes(StandardCharsets.UTF_8));
                fos.flush();
            }
        } catch (Throwable ignored) {}
    }

    private static String combineSubjectAndText(String subject, String text) {
        String s = safe(subject);
        String t = safe(text);
        if (s.isEmpty()) return t;
        if (t.isEmpty()) return s;
        if (t.contains(s)) return t;
        return s + "\n" + t;
    }

    private static String buildPreviewTitle(
            ShareCategory category,
            int imageCount,
            int pdfCount,
            int totalAttachments,
            LinkDigest digest
    ) {
        switch (category) {
            case MULTI_IMAGE:
                return "收到 " + imageCount + " 张分享图片";
            case SINGLE_IMAGE:
                return "收到分享图片";
            case PDF_DOCUMENT:
                return pdfCount > 1 ? ("收到 " + pdfCount + " 份 PDF 文档") : "收到分享 PDF 文档";
            case MIXED_MEDIA:
                return "收到 " + totalAttachments + " 份分享资料";
            case LINK_WEB:
                return (digest != null && !digest.title.isEmpty())
                        ? ("收到分享网页 · " + truncate(digest.title, 24))
                        : "收到分享链接";
            case TEXT_PLAIN:
                return "收到分享文字";
            default:
                return "收到分享内容";
        }
    }

    private static String buildPreviewSummary(
            String rawText,
            String detectedUrl,
            List<HarnessSessionStore.Attachment> attachments,
            LinkDigest digest
    ) {
        if (digest != null && digest.hasReadableContent()) {
            return truncate(digest.formatCleanSummary(160), 180);
        }
        if (!rawText.isEmpty()) {
            return truncate(rawText, 160);
        }
        if (!attachments.isEmpty()) {
            StringBuilder sb = new StringBuilder();
            sb.append("已封装 ").append(attachments.size()).append(" 份附件：");
            int show = Math.min(3, attachments.size());
            for (int i = 0; i < show; i++) {
                if (i > 0) sb.append("、");
                sb.append(attachments.get(i).displayName);
            }
            if (attachments.size() > show) {
                sb.append(" 等");
            }
            return sb.toString();
        }
        if (!detectedUrl.isEmpty()) {
            return truncate(detectedUrl, 160);
        }
        return "";
    }

    private static String truncate(String s, int maxChars) {
        String clean = safe(s);
        if (clean.length() <= maxChars) return clean;
        return clean.substring(0, Math.max(1, maxChars - 1)).trim() + "…";
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
