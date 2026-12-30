package io.github.shellmind;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

import static io.github.shellmind.RemoteCodexChat.Attachment;
import static io.github.shellmind.RemoteCodexChat.Target;

/**
 * 远程会话多模态附件本地持久化存储：
 * 1. 发送前为本机发往电脑会话的图片保存轻高清副本（长边 <= 1280px JPEG）到 files/remote_media/；
 * 2. 按 (hostId, sessionId, requestId/deliveryId/textHash) 持久化元信息与本地缩略图索引，重启 App 后仍可回看；
 * 3. 为电脑端 session-media 接口拉回的 mediaToken 媒体文件提供原子落盘缓存，避免重复下载；
 * 4. 提供安全两段式 BitmapFactory 降采样解码，零 OOM。
 */
final class RemoteAttachmentStore {

    static final int MAX_SAVED_IMAGE_EDGE_PX = 1280;
    static final long MAX_DECODE_PIXELS = 2_000_000L;
    static final int MAX_DECODE_EDGE_PX = 2048;
    private static final int MIN_PROTECTED_SHORT_EDGE_PX = 96;
    private static final int MAX_RECORDS_PER_SESSION = 60;
    private static final int MAX_TOTAL_RECORDS = 300;
    private static final int MAX_RAW_FALLBACK_BYTES = 25 * 1024 * 1024;
    private static final String INDEX_FILE = "index.json";
    private static final Object LOCK = new Object();

    static final class StoredRecord {
        final String hostId;
        final String sessionId;
        final String requestId;
        final String deliveryId;
        final String textHash;
        final long createdAtMs;
        final List<Attachment> attachments;

        StoredRecord(
                String hostId,
                String sessionId,
                String requestId,
                String deliveryId,
                String textHash,
                long createdAtMs,
                List<Attachment> attachments
        ) {
            this.hostId = clean(hostId);
            this.sessionId = clean(sessionId);
            this.requestId = clean(requestId);
            this.deliveryId = clean(deliveryId);
            this.textHash = clean(textHash);
            this.createdAtMs = createdAtMs;
            this.attachments = attachments == null
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(attachments));
        }

        boolean matchesSession(Target target) {
            return target != null
                    && hostId.equals(target.hostId)
                    && sessionId.equals(target.session);
        }

        StoredRecord withDeliveryId(String nextDeliveryId) {
            String cleanDelivery = clean(nextDeliveryId);
            if (cleanDelivery.isEmpty() || cleanDelivery.equals(deliveryId)) return this;
            return new StoredRecord(hostId, sessionId, requestId, cleanDelivery, textHash, createdAtMs, attachments);
        }

        JSONObject toJson(File mediaRoot) throws Exception {
            JSONArray arr = new JSONArray();
            for (Attachment att : attachments) {
                String relName = "";
                if (!att.localPath.isEmpty()) {
                    File f = new File(att.localPath);
                    if (isChildOf(f, mediaRoot)) {
                        relName = f.getName();
                    }
                }
                arr.put(new JSONObject()
                        .put("name", att.name)
                        .put("kind", att.kind)
                        .put("mimeType", att.mimeType)
                        .put("sizeBytes", att.sizeBytes)
                        .put("mediaToken", att.mediaToken)
                        .put("sha256", att.sha256)
                        .put("localFile", relName));
            }
            return new JSONObject()
                    .put("hostId", hostId)
                    .put("sessionId", sessionId)
                    .put("requestId", requestId)
                    .put("deliveryId", deliveryId)
                    .put("textHash", textHash)
                    .put("createdAtMs", createdAtMs)
                    .put("attachments", arr);
        }

        static StoredRecord fromJson(JSONObject o, File mediaRoot) {
            if (o == null) return null;
            String hostId = clean(o.optString("hostId", ""));
            String sessionId = clean(o.optString("sessionId", ""));
            if (hostId.isEmpty() || sessionId.isEmpty()) return null;
            JSONArray arr = o.optJSONArray("attachments");
            List<Attachment> list = new ArrayList<>();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    String rel = sanitizeFileName(item.optString("localFile", ""));
                    String localPath = "";
                    if (!rel.isEmpty() && mediaRoot != null) {
                        File f = new File(mediaRoot, rel);
                        if (f.isFile()) {
                            localPath = f.getAbsolutePath();
                        }
                    }
                    Attachment parsed = Attachment.fromJson(item);
                    if (parsed != null) {
                        list.add(localPath.isEmpty() ? parsed : parsed.withLocalPath(localPath));
                    }
                }
            }
            if (list.isEmpty()) return null;
            return new StoredRecord(
                    hostId,
                    sessionId,
                    o.optString("requestId", ""),
                    o.optString("deliveryId", ""),
                    o.optString("textHash", ""),
                    o.optLong("createdAtMs", 0L),
                    list
            );
        }
    }

    private final File rootDir;

    RemoteAttachmentStore(Context context) {
        this(new File(context.getApplicationContext().getFilesDir(), "remote_media"));
    }

    RemoteAttachmentStore(File rootDir) {
        this.rootDir = rootDir;
    }

    File rootDir() {
        return rootDir;
    }

    private void ensureDir() {
        if (rootDir != null && !rootDir.isDirectory()) {
            rootDir.mkdirs();
        }
    }

    /**
     * 发送前立刻持久化本机发往电脑会话的附件缩略图副本与索引，并返回可直接挂在乐观气泡上的附件列表。
     */
    List<Attachment> saveOutgoing(
            Target target,
            String requestId,
            String userText,
            List<ConversationMaterials.Item> items
    ) {
        if (target == null || items == null || items.isEmpty()) {
            return Collections.emptyList();
        }
        ensureDir();
        List<Attachment> saved = new ArrayList<>(items.size());
        for (ConversationMaterials.Item item : items) {
            if (item == null) continue;
            String localCopyPath = "";
            if (item.isImage() && item.file != null && item.file.isFile()) {
                File copy = persistImageCopy(item.file, item.mime, item.sha256);
                if (copy != null && copy.isFile()) {
                    localCopyPath = copy.getAbsolutePath();
                } else {
                    localCopyPath = item.file.getAbsolutePath();
                }
            } else if (item.file != null && item.file.isFile()) {
                localCopyPath = item.file.getAbsolutePath();
            }
            saved.add(new Attachment(
                    item.name,
                    item.kind(),
                    item.mime,
                    item.size,
                    "",
                    item.sha256,
                    localCopyPath
            ));
        }
        if (saved.isEmpty()) return Collections.emptyList();
        String textHash = hashText(userText);
        StoredRecord record = new StoredRecord(
                target.hostId,
                target.session,
                clean(requestId),
                "",
                textHash,
                System.currentTimeMillis(),
                saved
        );
        synchronized (LOCK) {
            List<StoredRecord> all = readRecordsLocked();
            if (!record.requestId.isEmpty()) {
                all.removeIf(r -> r.matchesSession(target) && record.requestId.equals(r.requestId));
            }
            all.add(0, record);
            trimRecordsLocked(all);
            writeRecordsLocked(all);
        }
        return Collections.unmodifiableList(saved);
    }

    /**
     * 拿到服务端投递号后补充索引，便于历史消息按 deliveryId 精准关联。
     */
    void bindDelivery(Target target, String requestId, String deliveryId) {
        String cleanReq = clean(requestId);
        String cleanDel = clean(deliveryId);
        if (target == null || cleanReq.isEmpty() || cleanDel.isEmpty()) return;
        synchronized (LOCK) {
            List<StoredRecord> all = readRecordsLocked();
            boolean changed = false;
            for (int i = 0; i < all.size(); i++) {
                StoredRecord r = all.get(i);
                if (r.matchesSession(target) && cleanReq.equals(r.requestId)) {
                    StoredRecord next = r.withDeliveryId(cleanDel);
                    if (next != r) {
                        all.set(i, next);
                        changed = true;
                    }
                    break;
                }
            }
            if (changed) {
                writeRecordsLocked(all);
            }
        }
    }

    /**
     * 按 (hostId, sessionId) 严格隔离回查本地附件索引：
     * 优先级：requestId > deliveryId > normalizedTextHash。
     */
    List<Attachment> lookup(Target target, String requestId, String deliveryId, String cleanedText) {
        if (target == null) return Collections.emptyList();
        String req = clean(requestId);
        String del = clean(deliveryId);
        String tHash = hashText(cleanedText);
        synchronized (LOCK) {
            List<StoredRecord> all = readRecordsLocked();
            if (!req.isEmpty()) {
                for (StoredRecord r : all) {
                    if (r.matchesSession(target) && req.equals(r.requestId)) {
                        return r.attachments;
                    }
                }
            }
            if (!del.isEmpty()) {
                for (StoredRecord r : all) {
                    if (r.matchesSession(target) && del.equals(r.deliveryId)) {
                        return r.attachments;
                    }
                }
            }
            if (!tHash.isEmpty()) {
                for (StoredRecord r : all) {
                    if (r.matchesSession(target) && tHash.equals(r.textHash)) {
                        return r.attachments;
                    }
                }
            }
        }
        return Collections.emptyList();
    }

    private static final String[] CACHED_MEDIA_EXTS = {
            ".jpg", ".png", ".webp", ".gif", ".pdf",
            ".pptx", ".ppt", ".docx", ".doc", ".xlsx", ".xls",
            ".csv", ".md", ".txt", ".html", ".json", ".xml",
            ".cdxml", ".cdx", ".mnova", ".zip", ".bin"
    };

    /**
     * 查找已下载缓存的 mediaToken 媒体文件（未命中返回 null）。
     */
    File getCachedMediaFile(String mediaToken) {
        String token = clean(mediaToken);
        if (token.isEmpty() || rootDir == null || !rootDir.isDirectory()) return null;
        String base = "dl_" + sha256Hex(token.getBytes(StandardCharsets.UTF_8)).substring(0, 28);
        for (String ext : CACHED_MEDIA_EXTS) {
            File f = new File(rootDir, base + ext);
            if (f.isFile() && f.length() > 0) return f;
        }
        return null;
    }

    private static String extractSafeExt(String fileName) {
        String cleanName = clean(fileName);
        int dot = cleanName.lastIndexOf('.');
        if (dot <= 0 || dot >= cleanName.length() - 1) return "";
        String ext = cleanName.substring(dot).toLowerCase(Locale.ROOT);
        return ext.matches("\\.[a-z0-9]{1,8}") ? ext : "";
    }

    /**
     * 原子落盘保存从电脑 session-media 下载的媒体字节并返回缓存文件（优先保留原始文件后缀）。
     */
    File saveDownloadedMediaWithName(String mediaToken, String fileName, String mimeType, byte[] bytes) {
        String token = clean(mediaToken);
        if (token.isEmpty() || bytes == null || bytes.length == 0 || bytes.length > MAX_RAW_FALLBACK_BYTES) {
            return null;
        }
        ensureDir();
        String ext = extractSafeExt(fileName);
        if (ext.isEmpty()) ext = extensionForMime(mimeType);
        String base = "dl_" + sha256Hex(token.getBytes(StandardCharsets.UTF_8)).substring(0, 28);
        File target = new File(rootDir, base + ext);
        File tmp = new File(rootDir, base + ".tmp." + UUID.randomUUID().toString().substring(0, 8));
        try {
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(bytes);
                out.flush();
            }
            if (target.exists() && !target.delete()) {
                // fallback overwrite directly below
            }
            if (tmp.renameTo(target)) {
                return target;
            }
            try (FileOutputStream out = new FileOutputStream(target)) {
                out.write(bytes);
                out.flush();
            }
            tmp.delete();
            return target.isFile() ? target : null;
        } catch (Throwable ignored) {
            tmp.delete();
            return null;
        }
    }

    /**
     * 原子落盘保存从电脑 session-media 下载的媒体字节并返回缓存文件。
     */
    File saveDownloadedMedia(String mediaToken, String mimeType, byte[] bytes) {
        return saveDownloadedMediaWithName(mediaToken, "", mimeType, bytes);
    }

    private File persistImageCopy(File source, String mimeType, String sha256) {
        if (source == null || !source.isFile()) return null;
        ensureDir();
        String hashPrefix = (sha256 != null && sha256.length() >= 16)
                ? sha256.substring(0, 16).toLowerCase(Locale.ROOT)
                : sha256Hex((source.getName() + ":" + source.length() + ":" + System.nanoTime())
                        .getBytes(StandardCharsets.UTF_8)).substring(0, 16);

        // 优先用 BitmapFactory 降采样缩放至长边 <= 1280px 存 JPEG，控制磁盘占用且 0 OOM
        Bitmap scaled = null;
        try {
            Bitmap decoded = decodeSampledBitmap(source, MAX_SAVED_IMAGE_EDGE_PX, MAX_SAVED_IMAGE_EDGE_PX);
            if (decoded != null) {
                int w = decoded.getWidth();
                int h = decoded.getHeight();
                int maxEdge = Math.max(w, h);
                if (maxEdge > MAX_SAVED_IMAGE_EDGE_PX && w > 0 && h > 0) {
                    float ratio = (float) MAX_SAVED_IMAGE_EDGE_PX / (float) maxEdge;
                    int nw = Math.max(1, Math.round(w * ratio));
                    int nh = Math.max(1, Math.round(h * ratio));
                    scaled = Bitmap.createScaledBitmap(decoded, nw, nh, true);
                    if (scaled != decoded) {
                        decoded.recycle();
                    }
                } else {
                    scaled = decoded;
                }
                File outFile = new File(rootDir, "out_" + hashPrefix + ".jpg");
                File tmp = new File(rootDir, "out_" + hashPrefix + ".tmp");
                try (FileOutputStream fos = new FileOutputStream(tmp)) {
                    boolean ok = scaled.compress(Bitmap.CompressFormat.JPEG, 86, fos);
                    fos.flush();
                    if (ok && tmp.length() > 0) {
                        if (outFile.exists()) outFile.delete();
                        if (tmp.renameTo(outFile)) {
                            return outFile;
                        }
                    }
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {
            // 纯 JVM 单元测试或非图形环境回退至原始文件副本
        } finally {
            if (scaled != null && !scaled.isRecycled()) {
                try { scaled.recycle(); } catch (Throwable ignored) {}
            }
        }

        // 回退：保存原始字节副本（便于无 BitmapFactory 的 JVM 单测或罕见编码格式）
        if (source.length() <= 0 || source.length() > MAX_RAW_FALLBACK_BYTES) {
            return null;
        }
        String ext = extensionForMime(mimeType);
        File fallback = new File(rootDir, "out_" + hashPrefix + ext);
        if (fallback.isFile() && fallback.length() == source.length()) {
            return fallback;
        }
        File tmp = new File(rootDir, "out_" + hashPrefix + ".raw.tmp");
        try (FileInputStream in = new FileInputStream(source);
             FileOutputStream out = new FileOutputStream(tmp)) {
            byte[] buf = new byte[32768];
            int n;
            while ((n = in.read(buf)) != -1) {
                out.write(buf, 0, n);
            }
            out.flush();
        } catch (Throwable ignored) {
            tmp.delete();
            return null;
        }
        if (fallback.exists()) fallback.delete();
        if (tmp.renameTo(fallback)) {
            return fallback;
        }
        tmp.delete();
        return null;
    }

    /**
     * 安全两段式 BitmapFactory 降采样解码：先读边界尺寸计算 2 的幂次 inSampleSize，再实际解码，防止 OOM。
     */
    static Bitmap decodeSampledBitmap(File file, int reqWidth, int reqHeight) {
        if (file == null || !file.isFile() || reqWidth <= 0 || reqHeight <= 0) return null;
        try {
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(file.getAbsolutePath(), bounds);
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) {
                return null;
            }
            BitmapFactory.Options opts = new BitmapFactory.Options();
            opts.inSampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, reqWidth, reqHeight);
            opts.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(file.getAbsolutePath(), opts);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * 计算安全的 2 的幂次降采样率：
     * 1. 硬限制解码后总像素 <= 2_000_000 且最大单边 <= 2048，防 OOM 与 GPU 纹理上限；
     * 2. 在未超过内存上限时，绝不把超宽/超长截图的短边压低于 Math.max(96, min(reqW, reqH) / 2)，
     *    保障 650×64、1080×120 等细长横幅截图保持 inSampleSize = 1 锐利清晰。
     */
    static int calculateInSampleSize(int rawWidth, int rawHeight, int reqWidth, int reqHeight) {
        if (rawWidth <= 0 || rawHeight <= 0) return 1;
        int safeReqW = Math.max(1, reqWidth);
        int safeReqH = Math.max(1, reqHeight);
        int minReq = Math.min(safeReqW, safeReqH);
        int minShortEdge = Math.max(MIN_PROTECTED_SHORT_EDGE_PX, minReq / 2);
        int shortEdge = Math.min(rawWidth, rawHeight);
        int longEdge = Math.max(rawWidth, rawHeight);

        int inSampleSize = 1;
        if (rawHeight > safeReqH || rawWidth > safeReqW) {
            int halfHeight = rawHeight / 2;
            int halfWidth = rawWidth / 2;
            while ((halfHeight / inSampleSize) >= safeReqH && (halfWidth / inSampleSize) >= safeReqW) {
                inSampleSize *= 2;
            }
            while ((rawHeight / inSampleSize) > safeReqH * 2 || (rawWidth / inSampleSize) > safeReqW * 2) {
                int nextSample = inSampleSize * 2;
                long curPixels = (long) (rawWidth / inSampleSize) * (long) (rawHeight / inSampleSize);
                int curMaxEdge = longEdge / inSampleSize;
                boolean withinMemoryBudget = curPixels <= MAX_DECODE_PIXELS && curMaxEdge <= MAX_DECODE_EDGE_PX;
                if (withinMemoryBudget && (shortEdge / nextSample) < minShortEdge) {
                    break;
                }
                inSampleSize = nextSample;
            }
        }
        while (((long) (rawWidth / inSampleSize) * (long) (rawHeight / inSampleSize)) > MAX_DECODE_PIXELS
                || (longEdge / inSampleSize) > MAX_DECODE_EDGE_PX) {
            inSampleSize *= 2;
        }
        return Math.max(1, inSampleSize);
    }

    private List<StoredRecord> readRecordsLocked() {
        List<StoredRecord> out = new ArrayList<>();
        if (rootDir == null) return out;
        File idx = new File(rootDir, INDEX_FILE);
        if (!idx.isFile()) return out;
        try {
            byte[] raw = readAllBytes(idx);
            if (raw.length == 0) return out;
            JSONArray arr = new JSONArray(new String(raw, StandardCharsets.UTF_8));
            for (int i = 0; i < arr.length(); i++) {
                StoredRecord r = StoredRecord.fromJson(arr.optJSONObject(i), rootDir);
                if (r != null) out.add(r);
            }
        } catch (Throwable ignored) {
            // 索引损坏时不阻断主流程
        }
        return out;
    }

    private void trimRecordsLocked(List<StoredRecord> records) {
        if (records.size() <= MAX_RECORDS_PER_SESSION) return;
        java.util.Map<String, Integer> perSession = new java.util.HashMap<>();
        List<StoredRecord> kept = new ArrayList<>(Math.min(records.size(), MAX_TOTAL_RECORDS));
        for (StoredRecord r : records) {
            if (kept.size() >= MAX_TOTAL_RECORDS) break;
            String key = r.hostId + "\n" + r.sessionId;
            int count = perSession.getOrDefault(key, 0);
            if (count >= MAX_RECORDS_PER_SESSION) continue;
            perSession.put(key, count + 1);
            kept.add(r);
        }
        records.clear();
        records.addAll(kept);
        cleanupOrphanOutgoingFilesLocked(records);
    }

    private void cleanupOrphanOutgoingFilesLocked(List<StoredRecord> records) {
        if (rootDir == null || !rootDir.isDirectory()) return;
        Set<String> referenced = new HashSet<>();
        for (StoredRecord r : records) {
            for (Attachment a : r.attachments) {
                if (!a.localPath.isEmpty()) {
                    referenced.add(new File(a.localPath).getName());
                }
            }
        }
        File[] files = rootDir.listFiles();
        if (files == null) return;
        for (File f : files) {
            if (!f.isFile()) continue;
            String n = f.getName();
            if (n.startsWith("out_") && !referenced.contains(n)) {
                f.delete();
            }
        }
    }

    private void writeRecordsLocked(List<StoredRecord> records) {
        if (rootDir == null) return;
        ensureDir();
        JSONArray arr = new JSONArray();
        for (StoredRecord r : records) {
            try {
                arr.put(r.toJson(rootDir));
            } catch (Throwable ignored) {}
        }
        File idx = new File(rootDir, INDEX_FILE);
        File tmp = new File(rootDir, INDEX_FILE + ".tmp");
        try {
            byte[] data = arr.toString().getBytes(StandardCharsets.UTF_8);
            try (FileOutputStream out = new FileOutputStream(tmp)) {
                out.write(data);
                out.flush();
            }
            if (idx.exists()) idx.delete();
            if (!tmp.renameTo(idx)) {
                try (FileOutputStream out = new FileOutputStream(idx)) {
                    out.write(data);
                    out.flush();
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {
            tmp.delete();
        }
    }

    static String hashText(String text) {
        String norm = normalizeForMatching(text);
        if (norm.isEmpty()) return "";
        return sha256Hex(norm.getBytes(StandardCharsets.UTF_8));
    }

    static String normalizeForMatching(String text) {
        if (text == null) return "";
        return text.replace("\r\n", "\n").trim();
    }

    private static String sha256Hex(byte[] input) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256").digest(input);
            StringBuilder sb = new StringBuilder(digest.length * 2);
            for (byte b : digest) {
                sb.append(Character.forDigit((b >> 4) & 15, 16))
                        .append(Character.forDigit(b & 15, 16));
            }
            return sb.toString();
        } catch (Exception e) {
            return String.valueOf(input.length);
        }
    }

    private static byte[] readAllBytes(File file) throws Exception {
        try (FileInputStream in = new FileInputStream(file)) {
            byte[] buf = new byte[(int) Math.min(file.length(), MAX_RAW_FALLBACK_BYTES)];
            int offset = 0;
            while (offset < buf.length) {
                int n = in.read(buf, offset, buf.length - offset);
                if (n < 0) break;
                offset += n;
            }
            if (offset == buf.length) return buf;
            byte[] trimmed = new byte[offset];
            System.arraycopy(buf, 0, trimmed, 0, offset);
            return trimmed;
        }
    }

    private static boolean isChildOf(File file, File parent) {
        if (file == null || parent == null) return false;
        try {
            File fp = file.getParentFile();
            return fp != null && fp.getCanonicalFile().equals(parent.getCanonicalFile());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String sanitizeFileName(String raw) {
        String s = clean(raw);
        if (s.isEmpty() || s.contains("/") || s.contains("\\") || s.contains("..")) return "";
        return s;
    }

    private static String extensionForMime(String mimeType) {
        String m = clean(mimeType).toLowerCase(Locale.ROOT);
        if (m.contains("png")) return ".png";
        if (m.contains("webp")) return ".webp";
        if (m.contains("jpeg") || m.contains("jpg")) return ".jpg";
        return ".bin";
    }

    private static String clean(String s) {
        return s == null ? "" : s.trim();
    }
}
