package io.github.shellmind;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.pdf.PdfRenderer;
import android.media.ExifInterface;
import android.os.ParcelFileDescriptor;
import android.util.Base64;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Pattern;

/**
 * 手机本地算力边缘协同节点 (PhoneEdgeWorkerEngine)：
 * 1. 监听电脑下发的 `/api/exoskeleton/mobile/edge-tasks/pending`（及实时通道 `edge_task` 事件），
 *    在后台有界线程池并行执行本地算力任务，并通过 `/api/exoskeleton/mobile/edge-tasks/{taskId}/result`
 *    按严格字段契约（`taskId`, `kind`, `payload`, `ok`, `result`, `error`, `durationMs`）回传结果；
 * 2. 支持五大本地算力任务：
 *    - {@code ocr}：调用本地离线中文 OCR 引擎处理图片/截图返回结构化文本与坐标；
 *    - {@code image_prep}：本地批量裁切、缩放、读取尺寸/EXIF、方向校正并压缩（可选回传电脑预览池）；
 *    - {@code doc_extract}：利用手机本地 PDF/文本读取能力抽页并提炼正文与结构摘要；
 *    - {@code app_inspect}：只读采集当前或指定页面信息，严格经过原有隐私黑名单与支付/密码安全护栏；
 *    - {@code local_assistant}：调用手机端独立随身助理模型做轻量摘要与并行草稿整理，不消耗电脑主会话额度。
 */
public final class PhoneEdgeWorkerEngine {

    public static final String PATH_EDGE_TASKS_PENDING = "/api/exoskeleton/mobile/edge-tasks/pending";
    public static final String PATH_EDGE_TASK_RESULT_PREFIX = "/api/exoskeleton/mobile/edge-tasks/";
    public static final String PATH_EDGE_TASK_RESULT_SUFFIX = "/result";

    public static final String KIND_OCR = "ocr";
    public static final String KIND_IMAGE_PREP = "image_prep";
    public static final String KIND_DOC_EXTRACT = "doc_extract";
    public static final String KIND_APP_INSPECT = "app_inspect";
    public static final String KIND_LOCAL_ASSISTANT = "local_assistant";

    private static final Pattern SAFE_TASK_ID_PATTERN = Pattern.compile("^[A-Za-z0-9._:@-]{1,120}$");
    private static final long PENDING_POLL_MIN_INTERVAL_MS = 6_000L;
    private static final int MAX_IMAGE_PREP_BATCH = 8;
    private static final int MAX_PDF_EXTRACT_PAGES = 10;
    private static final int MAX_TASK_RESULT_DEDUP_SIZE = 256;

    public static final class EdgeTask {
        public final String taskId;
        public final String kind;
        public final JSONObject payload;

        public EdgeTask(String taskId, String kind, JSONObject payload) {
            this.taskId = taskId != null ? taskId.trim() : "";
            this.kind = kind != null ? kind.trim().toLowerCase(Locale.ROOT) : "";
            this.payload = payload != null ? payload : new JSONObject();
        }

        public boolean isValid() {
            return !taskId.isEmpty()
                    && SAFE_TASK_ID_PATTERN.matcher(taskId).matches()
                    && !kind.isEmpty();
        }
    }

    public static final class EdgeTaskResult {
        public final String taskId;
        public final String kind;
        public final boolean ok;
        public final JSONObject result;
        public final String error;
        public final long durationMs;

        public EdgeTaskResult(
                String taskId,
                String kind,
                boolean ok,
                JSONObject result,
                String error,
                long durationMs
        ) {
            this.taskId = taskId != null ? taskId.trim() : "";
            this.kind = kind != null ? kind.trim().toLowerCase(Locale.ROOT) : "";
            this.ok = ok;
            this.result = result;
            this.error = error != null ? error.trim() : "";
            this.durationMs = Math.max(0L, durationMs);
        }

        public static EdgeTaskResult success(String taskId, String kind, JSONObject result, long durationMs) {
            return new EdgeTaskResult(taskId, kind, true, result != null ? result : new JSONObject(), "", durationMs);
        }

        public static EdgeTaskResult failure(String taskId, String kind, String error, long durationMs) {
            return new EdgeTaskResult(
                    taskId, kind, false, null,
                    (error != null && !error.trim().isEmpty()) ? error.trim() : "edge_task_failed",
                    durationMs);
        }

        /** 按与后端 Worker D-D 对齐的契约构造回传体（taskId, kind, ok, result, error, durationMs）。 */
        public JSONObject toContractJson(String deviceId) {
            JSONObject obj = new JSONObject();
            try {
                obj.put("taskId", taskId);
                obj.put("kind", kind);
                obj.put("ok", ok);
                obj.put("durationMs", durationMs);
                if (result != null) {
                    obj.put("result", result);
                } else if (ok) {
                    obj.put("result", new JSONObject());
                }
                if (!error.isEmpty()) {
                    obj.put("error", error);
                }
                if (deviceId != null && !deviceId.trim().isEmpty()) {
                    obj.put("deviceId", RemoteRelayCommandPoller.sanitizeRelayDeviceId(deviceId));
                }
            } catch (Throwable ignored) {}
            return obj;
        }
    }

    public interface EdgeTransport {
        ExoRemoteClient.EngineJsonResponse fetchPending(String deviceId);
        ExoRemoteClient.EngineJsonResponse reportTaskResult(String taskId, JSONObject body);
    }

    private static final AtomicInteger WORKER_SEQ = new AtomicInteger(1);
    private static final ExecutorService EDGE_POOL = createBoundedEdgePool();
    private static final Set<String> IN_FLIGHT_TASK_IDS =
            Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final Set<String> COMPLETED_TASK_IDS =
            Collections.newSetFromMap(new ConcurrentHashMap<>());
    private static final AtomicBoolean pollInFlight = new AtomicBoolean(false);
    private static volatile long lastPollAtMs = 0L;

    private PhoneEdgeWorkerEngine() {}

    private static ExecutorService createBoundedEdgePool() {
        ThreadPoolExecutor exec = new ThreadPoolExecutor(
                1,
                3,
                45L,
                TimeUnit.SECONDS,
                new LinkedBlockingQueue<>(32),
                r -> {
                    Thread t = new Thread(r, "sm-phone-edge-" + WORKER_SEQ.getAndIncrement());
                    t.setDaemon(true);
                    return t;
                },
                new ThreadPoolExecutor.DiscardOldestPolicy()
        );
        exec.allowCoreThreadTimeOut(true);
        return exec;
    }

    // ==================== 协议路径与解析 ====================

    public static String buildPendingTasksPath(String deviceId) {
        String clean = RemoteRelayCommandPoller.sanitizeRelayDeviceId(deviceId);
        try {
            return PATH_EDGE_TASKS_PENDING + "?deviceId=" + URLEncoder.encode(clean, StandardCharsets.UTF_8.name());
        } catch (Throwable ignored) {
            return PATH_EDGE_TASKS_PENDING + "?deviceId=" + clean;
        }
    }

    public static String buildTaskResultPath(String taskId) {
        String clean = taskId != null ? taskId.trim() : "";
        if (!SAFE_TASK_ID_PATTERN.matcher(clean).matches()) {
            throw new IllegalArgumentException("invalid_edge_task_id");
        }
        try {
            return PATH_EDGE_TASK_RESULT_PREFIX + URLEncoder.encode(clean, StandardCharsets.UTF_8.name())
                    + PATH_EDGE_TASK_RESULT_SUFFIX;
        } catch (Throwable ignored) {
            return PATH_EDGE_TASK_RESULT_PREFIX + clean + PATH_EDGE_TASK_RESULT_SUFFIX;
        }
    }

    public static List<EdgeTask> parsePendingTasksJson(JSONObject data) {
        if (data == null) return Collections.emptyList();
        JSONArray arr = data.optJSONArray("tasks");
        if (arr == null) arr = data.optJSONArray("items");
        if (arr == null) arr = data.optJSONArray("pending");
        List<EdgeTask> out = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                EdgeTask t = parseSingleTask(arr.optJSONObject(i));
                if (t != null && t.isValid()) out.add(t);
            }
            return out;
        }
        EdgeTask single = parseSingleTask(data);
        if (single != null && single.isValid()) {
            out.add(single);
        }
        return out;
    }

    public static EdgeTask parseSingleTask(JSONObject item) {
        if (item == null) return null;
        String taskId = firstNonEmpty(item.optString("taskId", ""), item.optString("id", ""));
        String kind = firstNonEmpty(item.optString("kind", ""), item.optString("type", ""), item.optString("taskKind", ""));
        if (taskId.isEmpty() || kind.isEmpty()) return null;
        JSONObject payload = item.optJSONObject("payload");
        if (payload == null) {
            Object raw = item.opt("payload");
            if (raw instanceof String) {
                String s = ((String) raw).trim();
                if (s.startsWith("{") && s.endsWith("}")) {
                    try { payload = new JSONObject(s); } catch (Throwable ignored) {}
                }
            }
        }
        if (payload == null) payload = new JSONObject();
        return new EdgeTask(taskId, kind, payload);
    }

    // ==================== 后台拉取、实时事件派发与结果回传 ====================

    /**
     * 在 RemoteRelayCommandPoller 心跳或空闲周期内节流拉取待执行的手机边缘算力任务（异步非阻塞）。
     */
    public static void pollPendingEdgeTasksIfDueAsync(Context ctx) {
        pollPendingEdgeTasksAsync(ctx, false);
    }

    public static void pollPendingEdgeTasksAsync(Context ctx, boolean force) {
        if (ctx == null) return;
        final Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (ConfigManager.isCleanShieldStealthActive(app)
                || AutoStealthGuard.isTrueStealthActive(app)
                || RemoteRelayCommandPoller.isDeviceIdleDoze(app)
                || !RemoteRelayCommandPoller.isAnyNetworkAvailable(app)) {
            return;
        }
        long now = System.currentTimeMillis();
        if (!force && (now - lastPollAtMs) < PENDING_POLL_MIN_INTERVAL_MS) {
            return;
        }
        final ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(app);
        if (host == null || !host.hasAnyEndpoint()) return;
        if (!pollInFlight.compareAndSet(false, true)) return;
        lastPollAtMs = now;

        EDGE_POOL.execute(() -> {
            try {
                String deviceId = RemoteRelayCommandPoller.resolveStableDeviceId(app);
                EdgeTransport transport = createAndroidTransport(app, host);
                ExoRemoteClient.EngineJsonResponse resp = transport.fetchPending(deviceId);
                if (resp == null || !resp.ok || resp.data == null) return;
                List<EdgeTask> tasks = parsePendingTasksJson(resp.data);
                for (EdgeTask task : tasks) {
                    enqueueEdgeTask(app, task, transport, deviceId);
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("PhoneEdge", "pollPendingEdgeTasks", err);
            } finally {
                pollInFlight.set(false);
            }
        });
    }

    /**
     * 处理来自实时通道或 RemoteRelayCommandPoller 的 {@code edge_task} 事件：
     * 立刻在边缘线程池并行执行，并通过 `/api/exoskeleton/mobile/edge-tasks/{taskId}/result` 回传结果。
     */
    public static RemoteRelayCommandPoller.ExecutionOutcome handleRealtimeEdgeTaskEvent(
            Context ctx,
            JSONObject payload
    ) {
        if (ctx == null || payload == null) {
            return RemoteRelayCommandPoller.ExecutionOutcome.failure("invalid_edge_task_event");
        }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (ConfigManager.isCleanShieldStealthActive(app) || AutoStealthGuard.isTrueStealthActive(app)) {
            return RemoteRelayCommandPoller.ExecutionOutcome.blocked("手机处于隐私隐身保护模式，已暂停边缘协同任务");
        }
        List<EdgeTask> tasks = parsePendingTasksJson(payload);
        if (tasks.isEmpty()) {
            // 若载荷无显式 tasks，尝试先按 pending 拉一次
            pollPendingEdgeTasksAsync(app, true);
            JSONObject ack = new JSONObject();
            try {
                ack.put("accepted", true);
                ack.put("triggeredPendingPoll", true);
            } catch (Throwable ignored) {}
            return RemoteRelayCommandPoller.ExecutionOutcome.success(ack);
        }
        ExoHostProfileStore.HostProfile host = ExoHostProfileStore.getActiveHost(app);
        String deviceId = RemoteRelayCommandPoller.resolveStableDeviceId(app);
        EdgeTransport transport = host != null ? createAndroidTransport(app, host) : null;

        // 单条轻量实时任务可同步直出回执，多条则后台并行执行并逐条回调 /edge-tasks/{taskId}/result
        if (tasks.size() == 1 && payload.optBoolean("waitForResult", false)) {
            EdgeTask t = tasks.get(0);
            EdgeTaskResult res = executeTask(app, t);
            if (transport != null) {
                try {
                    transport.reportTaskResult(t.taskId, res.toContractJson(deviceId));
                } catch (Throwable ignored) {}
            }
            if (res.ok) {
                return RemoteRelayCommandPoller.ExecutionOutcome.success(res.toContractJson(deviceId));
            }
            return RemoteRelayCommandPoller.ExecutionOutcome.failure(res.error);
        }

        int acceptedCount = 0;
        for (EdgeTask t : tasks) {
            if (enqueueEdgeTask(app, t, transport, deviceId)) {
                acceptedCount++;
            }
        }
        JSONObject out = new JSONObject();
        try {
            out.put("accepted", true);
            out.put("enqueuedCount", acceptedCount);
            out.put("totalCount", tasks.size());
        } catch (Throwable ignored) {}
        return RemoteRelayCommandPoller.ExecutionOutcome.success(out);
    }

    public static boolean enqueueEdgeTask(
            Context app,
            EdgeTask task,
            EdgeTransport transport,
            String deviceId
    ) {
        if (app == null || task == null || !task.isValid()) return false;
        if (COMPLETED_TASK_IDS.contains(task.taskId) || !IN_FLIGHT_TASK_IDS.add(task.taskId)) {
            return false;
        }
        EDGE_POOL.execute(() -> {
            try {
                EdgeTaskResult res = executeTask(app, task);
                if (transport != null) {
                    ExoRemoteClient.EngineJsonResponse reportResp =
                            transport.reportTaskResult(task.taskId, res.toContractJson(deviceId));
                    if (reportResp != null && reportResp.ok) {
                        rememberCompletedTask(task.taskId);
                    }
                } else {
                    rememberCompletedTask(task.taskId);
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn("PhoneEdge", "executeEdgeTask:" + task.taskId, err);
                if (transport != null) {
                    try {
                        EdgeTaskResult fail = EdgeTaskResult.failure(
                                task.taskId, task.kind,
                                err.getMessage() != null ? err.getMessage() : "edge_task_exception", 0L);
                        transport.reportTaskResult(task.taskId, fail.toContractJson(deviceId));
                    } catch (Throwable ignored) {}
                }
            } finally {
                IN_FLIGHT_TASK_IDS.remove(task.taskId);
            }
        });
        return true;
    }

    private static void rememberCompletedTask(String taskId) {
        if (COMPLETED_TASK_IDS.size() >= MAX_TASK_RESULT_DEDUP_SIZE) {
            COMPLETED_TASK_IDS.clear();
        }
        COMPLETED_TASK_IDS.add(taskId);
    }

    private static EdgeTransport createAndroidTransport(Context app, ExoHostProfileStore.HostProfile pairedHost) {
        return new EdgeTransport() {
            @Override
            public ExoRemoteClient.EngineJsonResponse fetchPending(String deviceId) {
                ExoHostProfileStore.HostProfile cur = ExoHostProfileStore.resolveFreshSamePairHost(app, pairedHost);
                if (cur == null) {
                    return new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(),
                            "NONE", "", false, "host_changed");
                }
                return ExoRemoteClient.requestEngineJsonForRelay(
                        app, cur, "GET", buildPendingTasksPath(deviceId), null, 12_000);
            }

            @Override
            public ExoRemoteClient.EngineJsonResponse reportTaskResult(String taskId, JSONObject body) {
                ExoHostProfileStore.HostProfile cur = ExoHostProfileStore.resolveFreshSamePairHost(app, pairedHost);
                if (cur == null) {
                    return new ExoRemoteClient.EngineJsonResponse(false, 0, new JSONObject(),
                            "NONE", "", false, "host_changed");
                }
                return ExoRemoteClient.requestEngineJsonForRelay(
                        app, cur, "POST", buildTaskResultPath(taskId), body, 20_000);
            }
        };
    }

    // ==================== 五大本地算力任务核心执行分发 ====================

    public static EdgeTaskResult executeTask(Context ctx, EdgeTask task) {
        long startMs = System.currentTimeMillis();
        if (task == null || !task.isValid()) {
            return EdgeTaskResult.failure("", "", "invalid_edge_task", 0L);
        }
        if (ctx == null) {
            return EdgeTaskResult.failure(task.taskId, task.kind, "missing_context", 0L);
        }
        Context app = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (ConfigManager.isCleanShieldStealthActive(app) || AutoStealthGuard.isTrueStealthActive(app)) {
            return EdgeTaskResult.failure(task.taskId, task.kind, "blocked_by_stealth_mode",
                    System.currentTimeMillis() - startMs);
        }

        try {
            switch (task.kind) {
                case KIND_OCR:
                    return runOcrTask(app, task, startMs);
                case KIND_IMAGE_PREP:
                    return runImagePrepTask(app, task, startMs);
                case KIND_DOC_EXTRACT:
                    return runDocExtractTask(app, task, startMs);
                case KIND_APP_INSPECT:
                    return runAppInspectTask(app, task, startMs);
                case KIND_LOCAL_ASSISTANT:
                    return runLocalAssistantTask(app, task, startMs);
                default:
                    return EdgeTaskResult.failure(task.taskId, task.kind,
                            "unsupported_edge_task_kind:" + task.kind,
                            System.currentTimeMillis() - startMs);
            }
        } catch (Throwable err) {
            return EdgeTaskResult.failure(
                    task.taskId, task.kind,
                    err.getMessage() != null ? err.getMessage() : err.getClass().getSimpleName(),
                    System.currentTimeMillis() - startMs);
        }
    }

    // -------------------- 1. ocr：本地离线中文文字识别 --------------------

    private static EdgeTaskResult runOcrTask(Context app, EdgeTask task, long startMs) {
        JSONObject p = task.payload;
        String b64 = firstNonEmpty(
                p.optString("imageBase64", ""),
                p.optString("jpegBase64", ""),
                p.optString("base64", ""));
        if (b64.isEmpty()) {
            String fileId = p.optString("fileId", "").trim();
            if (!fileId.isEmpty()) {
                ExoRemoteClient.DesktopFileDownloadResult dl = ExoMobileFilesClient.downloadFile(app, fileId);
                if (dl != null && dl.ok && dl.bytes.length > 0) {
                    b64 = Base64.encodeToString(dl.bytes, Base64.NO_WRAP);
                }
            }
        }
        if (b64.isEmpty()) {
            return EdgeTaskResult.failure(task.taskId, task.kind, "missing_ocr_image_input",
                    System.currentTimeMillis() - startMs);
        }
        long timeoutMs = p.optLong("timeoutMs", LocalOcrEngine.recommendedFallbackTimeoutMs());
        int targetW = p.optInt("width", 0);
        int targetH = p.optInt("height", 0);
        LocalOcrEngine.OcrResult ocr = LocalOcrEngine.recognizeJpegBase64Sync(app, b64, targetW, targetH, timeoutMs);
        if (BgVirtualDisplayManager.isOcrResultSensitive(ocr)) {
            return EdgeTaskResult.failure(task.taskId, task.kind, "blocked_by_sensitive_ocr_guard",
                    System.currentTimeMillis() - startMs);
        }
        if (ocr == null || !ocr.ok) {
            return EdgeTaskResult.failure(task.taskId, task.kind,
                    ocr != null && !ocr.error.isEmpty() ? ocr.error : "local_ocr_failed",
                    System.currentTimeMillis() - startMs);
        }
        JSONObject res = new JSONObject();
        try {
            res.put("engine", ocr.engineName);
            res.put("lineCount", ocr.lineCount());
            res.put("compactText", ocr.compactText);
            res.put("elapsedMs", ocr.elapsedMs);
            res.put("nodes", LocalOcrEngine.toCompactNodesJson(ocr).optJSONArray("nodes"));
        } catch (Throwable ignored) {}
        return EdgeTaskResult.success(task.taskId, task.kind, res, System.currentTimeMillis() - startMs);
    }

    // -------------------- 2. image_prep：本地批量裁切、缩放、EXIF/方向校正与压缩上传 --------------------

    private static EdgeTaskResult runImagePrepTask(Context app, EdgeTask task, long startMs) throws Exception {
        JSONObject p = task.payload;
        List<JSONObject> specs = new ArrayList<>();
        JSONArray arr = p.optJSONArray("images");
        if (arr != null) {
            int limit = Math.min(arr.length(), MAX_IMAGE_PREP_BATCH);
            for (int i = 0; i < limit; i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item != null) specs.add(item);
            }
        } else {
            specs.add(p);
        }
        if (specs.isEmpty()) {
            return EdgeTaskResult.failure(task.taskId, task.kind, "empty_image_prep_batch",
                    System.currentTimeMillis() - startMs);
        }

        int defaultMaxSide = Math.max(128, Math.min(4096, p.optInt("maxSide", 1600)));
        int defaultQuality = Math.max(30, Math.min(98, p.optInt("quality", 82)));
        boolean defaultUpload = p.optBoolean("uploadToDesktop", false);
        boolean includeOutputB64 = p.optBoolean("includeBase64", !defaultUpload);

        JSONArray resultsArr = new JSONArray();
        int succeeded = 0;
        for (int i = 0; i < specs.size(); i++) {
            JSONObject spec = specs.get(i);
            JSONObject itemRes = processSingleImagePrep(
                    app, spec, i, defaultMaxSide, defaultQuality, defaultUpload, includeOutputB64);
            resultsArr.put(itemRes);
            if (itemRes.optBoolean("ok", false)) succeeded++;
        }

        JSONObject res = new JSONObject();
        res.put("processedCount", resultsArr.length());
        res.put("succeededCount", succeeded);
        res.put("items", resultsArr);
        if (resultsArr.length() == 1) {
            JSONObject first = resultsArr.optJSONObject(0);
            if (first != null && first.optBoolean("ok", false)) {
                res.put("width", first.optInt("width", 0));
                res.put("height", first.optInt("height", 0));
                res.put("origWidth", first.optInt("origWidth", 0));
                res.put("origHeight", first.optInt("origHeight", 0));
                res.put("exif", first.optJSONObject("exif"));
                if (first.has("outputBase64")) res.put("outputBase64", first.optString("outputBase64", ""));
            }
        }
        if (succeeded == 0) {
            return EdgeTaskResult.failure(task.taskId, task.kind, "all_image_prep_items_failed",
                    System.currentTimeMillis() - startMs);
        }
        return EdgeTaskResult.success(task.taskId, task.kind, res, System.currentTimeMillis() - startMs);
    }

    private static JSONObject processSingleImagePrep(
            Context app,
            JSONObject spec,
            int index,
            int defaultMaxSide,
            int defaultQuality,
            boolean defaultUpload,
            boolean includeOutputB64
    ) {
        JSONObject itemOut = new JSONObject();
        Bitmap work = null;
        try {
            String name = firstNonEmpty(spec.optString("filename", ""), spec.optString("name", ""), "prep_" + index + ".jpg");
            byte[] rawBytes = resolveBinaryPayloadBytes(app, spec, "imageBase64", "jpegBase64", "base64");
            if (rawBytes == null || rawBytes.length == 0) {
                itemOut.put("ok", false);
                itemOut.put("name", name);
                itemOut.put("error", "missing_image_bytes");
                return itemOut;
            }

            // 1. 读取 EXIF 与方向信息（Android SDK 24+ 原生 android.media.ExifInterface(InputStream)）
            JSONObject exifJson = new JSONObject();
            int exifOrientation = ExifInterface.ORIENTATION_NORMAL;
            try {
                ExifInterface exif = new ExifInterface(new ByteArrayInputStream(rawBytes));
                exifOrientation = exif.getAttributeInt(
                        ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL);
                exifJson.put("orientation", exifOrientation);
                putIfNotEmpty(exifJson, "dateTime", exif.getAttribute(ExifInterface.TAG_DATETIME));
                putIfNotEmpty(exifJson, "make", exif.getAttribute(ExifInterface.TAG_MAKE));
                putIfNotEmpty(exifJson, "model", exif.getAttribute(ExifInterface.TAG_MODEL));
                putIfNotEmpty(exifJson, "exposureTime", exif.getAttribute(ExifInterface.TAG_EXPOSURE_TIME));
                putIfNotEmpty(exifJson, "fNumber", exif.getAttribute(ExifInterface.TAG_F_NUMBER));
            } catch (Throwable ignored) {}

            // 2. 探测尺寸并按需采样防 OOM
            int maxSide = Math.max(128, Math.min(4096, spec.optInt("maxSide", defaultMaxSide)));
            int quality = Math.max(30, Math.min(98, spec.optInt("quality", defaultQuality)));
            BitmapFactory.Options bounds = new BitmapFactory.Options();
            bounds.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, bounds);
            int origW = bounds.outWidth;
            int origH = bounds.outHeight;
            if (origW <= 0 || origH <= 0) {
                itemOut.put("ok", false);
                itemOut.put("name", name);
                itemOut.put("error", "invalid_image_data");
                return itemOut;
            }

            BitmapFactory.Options decOpts = new BitmapFactory.Options();
            int sample = 1;
            int longest = Math.max(origW, origH);
            while (longest / (sample * 2) >= maxSide * 2) {
                sample *= 2;
            }
            decOpts.inSampleSize = sample;
            work = BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.length, decOpts);
            if (work == null) {
                itemOut.put("ok", false);
                itemOut.put("name", name);
                itemOut.put("error", "decode_bitmap_failed");
                return itemOut;
            }

            // 3. 按 EXIF Orientation 校正方向
            work = applyExifOrientation(work, exifOrientation);

            // 4. 可选裁切（像素坐标 crop 或归一化坐标 cropNorm）
            JSONObject crop = spec.optJSONObject("crop");
            JSONObject cropNorm = spec.optJSONObject("cropNorm");
            if (crop != null || cropNorm != null) {
                int cw = work.getWidth();
                int ch = work.getHeight();
                int cx, cy, crW, crH;
                if (crop != null) {
                    cx = clamp(crop.optInt("x", 0), 0, Math.max(0, cw - 1));
                    cy = clamp(crop.optInt("y", 0), 0, Math.max(0, ch - 1));
                    crW = clamp(crop.optInt("width", cw - cx), 1, cw - cx);
                    crH = clamp(crop.optInt("height", ch - cy), 1, ch - cy);
                } else {
                    double l = clampDouble(cropNorm.optDouble("left", 0.0), 0.0, 0.99);
                    double t = clampDouble(cropNorm.optDouble("top", 0.0), 0.0, 0.99);
                    double r = clampDouble(cropNorm.optDouble("right", 1.0), l + 0.01, 1.0);
                    double b = clampDouble(cropNorm.optDouble("bottom", 1.0), t + 0.01, 1.0);
                    cx = clamp((int) Math.round(l * cw), 0, Math.max(0, cw - 1));
                    cy = clamp((int) Math.round(t * ch), 0, Math.max(0, ch - 1));
                    crW = clamp((int) Math.round((r - l) * cw), 1, cw - cx);
                    crH = clamp((int) Math.round((b - t) * ch), 1, ch - cy);
                }
                if (crW < cw || crH < ch || cx > 0 || cy > 0) {
                    Bitmap cropped = Bitmap.createBitmap(work, cx, cy, crW, crH);
                    if (cropped != work) {
                        work.recycle();
                        work = cropped;
                    }
                }
            }

            // 5. 等比缩放至 maxSide 内
            int curW = work.getWidth();
            int curH = work.getHeight();
            int curLong = Math.max(curW, curH);
            if (curLong > maxSide) {
                double scale = (double) maxSide / curLong;
                int dstW = Math.max(1, (int) Math.round(curW * scale));
                int dstH = Math.max(1, (int) Math.round(curH * scale));
                Bitmap scaled = Bitmap.createScaledBitmap(work, dstW, dstH, true);
                if (scaled != work) {
                    work.recycle();
                    work = scaled;
                }
            }

            // 6. 压缩输出 JPEG
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            work.compress(Bitmap.CompressFormat.JPEG, quality, bos);
            byte[] outBytes = bos.toByteArray();
            String outB64 = Base64.encodeToString(outBytes, Base64.NO_WRAP);

            itemOut.put("ok", true);
            itemOut.put("name", name);
            itemOut.put("origWidth", origW);
            itemOut.put("origHeight", origH);
            itemOut.put("origBytes", rawBytes.length);
            itemOut.put("width", work.getWidth());
            itemOut.put("height", work.getHeight());
            itemOut.put("outputBytes", outBytes.length);
            itemOut.put("mimeType", "image/jpeg");
            itemOut.put("exif", exifJson);

            boolean shouldUpload = spec.optBoolean("uploadToDesktop", defaultUpload);
            if (shouldUpload) {
                String uploadNote = spec.optString("note", "手机端预处理完成：" + name);
                JSONObject upResp = ExoMobileFilesClient.uploadMobileArtifact(
                        app, outB64, "image/jpeg", ensureJpgName(name), uploadNote);
                itemOut.put("uploaded", upResp != null && upResp.optBoolean("ok", false));
                if (upResp != null) {
                    itemOut.put("uploadReceipt", upResp);
                }
            }
            if (includeOutputB64 || !shouldUpload) {
                itemOut.put("outputBase64", outB64);
            }
        } catch (Throwable err) {
            try {
                itemOut.put("ok", false);
                itemOut.put("error", err.getMessage() != null ? err.getMessage() : "image_prep_item_failed");
            } catch (Throwable ignored) {}
        } finally {
            if (work != null && !work.isRecycled()) {
                try { work.recycle(); } catch (Throwable ignored) {}
            }
        }
        return itemOut;
    }

    private static Bitmap applyExifOrientation(Bitmap src, int orientation) {
        if (src == null || orientation == ExifInterface.ORIENTATION_NORMAL
                || orientation == ExifInterface.ORIENTATION_UNDEFINED) {
            return src;
        }
        Matrix m = new Matrix();
        switch (orientation) {
            case ExifInterface.ORIENTATION_ROTATE_90:
                m.postRotate(90f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_180:
                m.postRotate(180f);
                break;
            case ExifInterface.ORIENTATION_ROTATE_270:
                m.postRotate(270f);
                break;
            case ExifInterface.ORIENTATION_FLIP_HORIZONTAL:
                m.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_FLIP_VERTICAL:
                m.postScale(1f, -1f);
                break;
            case ExifInterface.ORIENTATION_TRANSPOSE:
                m.postRotate(90f);
                m.postScale(-1f, 1f);
                break;
            case ExifInterface.ORIENTATION_TRANSVERSE:
                m.postRotate(270f);
                m.postScale(-1f, 1f);
                break;
            default:
                return src;
        }
        try {
            Bitmap rotated = Bitmap.createBitmap(src, 0, 0, src.getWidth(), src.getHeight(), m, true);
            if (rotated != src) {
                src.recycle();
            }
            return rotated;
        } catch (Throwable ignored) {
            return src;
        }
    }

    // -------------------- 3. doc_extract：本地 PDF 抽页提炼与文本结构提取 --------------------

    private static EdgeTaskResult runDocExtractTask(Context app, EdgeTask task, long startMs) throws Exception {
        JSONObject p = task.payload;
        String formatHint = p.optString("format", "").trim().toLowerCase(Locale.ROOT);
        String filename = firstNonEmpty(p.optString("filename", ""), p.optString("name", ""));
        String directText = p.optString("text", "");

        if (!directText.isEmpty() && !"pdf".equals(formatHint)) {
            int maxChars = Math.max(500, Math.min(40_000, p.optInt("maxChars", 12_000)));
            JSONObject extracted = extractPlainTextDocument(directText, maxChars);
            return EdgeTaskResult.success(task.taskId, task.kind, extracted, System.currentTimeMillis() - startMs);
        }

        byte[] rawBytes = resolveBinaryPayloadBytes(app, p, "pdfBase64", "fileBase64", "base64");
        if (rawBytes == null || rawBytes.length == 0) {
            return EdgeTaskResult.failure(task.taskId, task.kind, "missing_doc_extract_input",
                    System.currentTimeMillis() - startMs);
        }

        boolean looksPdf = "pdf".equals(formatHint)
                || filename.toLowerCase(Locale.ROOT).endsWith(".pdf")
                || (rawBytes.length >= 5 && rawBytes[0] == '%' && rawBytes[1] == 'P'
                        && rawBytes[2] == 'D' && rawBytes[3] == 'F' && rawBytes[4] == '-');
        if (!looksPdf) {
            String text = new String(rawBytes, StandardCharsets.UTF_8);
            int maxChars = Math.max(500, Math.min(40_000, p.optInt("maxChars", 12_000)));
            JSONObject extracted = extractPlainTextDocument(text, maxChars);
            return EdgeTaskResult.success(task.taskId, task.kind, extracted, System.currentTimeMillis() - startMs);
        }

        // PDF 抽页并调用本地离线中文 OCR 提炼每页正文
        int startPage = Math.max(0, p.optInt("startPage", 0));
        int maxPages = Math.max(1, Math.min(MAX_PDF_EXTRACT_PAGES, p.optInt("maxPages", 6)));
        int renderW = Math.max(600, Math.min(1600, p.optInt("renderWidth", 1200)));
        File tmpPdf = new File(app.getCacheDir(), "sm_edge_doc_" + System.currentTimeMillis() + ".pdf");
        try {
            try (FileOutputStream fos = new FileOutputStream(tmpPdf)) {
                fos.write(rawBytes);
            }
            JSONArray pagesArr = new JSONArray();
            StringBuilder fullText = new StringBuilder();
            int totalPages;
            try (ParcelFileDescriptor pfd = ParcelFileDescriptor.open(tmpPdf, ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer renderer = new PdfRenderer(pfd)) {
                totalPages = renderer.getPageCount();
                int endPage = Math.min(totalPages, startPage + maxPages);
                for (int idx = startPage; idx < endPage; idx++) {
                    PdfRenderer.Page page = renderer.openPage(idx);
                    Bitmap bmp = null;
                    try {
                        int pw = Math.max(1, page.getWidth());
                        int ph = Math.max(1, page.getHeight());
                        int rh = Math.max(1, (int) Math.round((double) ph * renderW / pw));
                        bmp = Bitmap.createBitmap(renderW, rh, Bitmap.Config.ARGB_8888);
                        bmp.eraseColor(Color.WHITE);
                        page.render(bmp, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);

                        LocalOcrEngine.OcrResult ocr = LocalOcrEngine.recognizeBitmapSync(
                                app, bmp, LocalOcrEngine.recommendedFallbackTimeoutMs());
                        String pageText = (ocr != null && ocr.ok && !BgVirtualDisplayManager.isOcrResultSensitive(ocr))
                                ? ocr.compactText : "";
                        JSONObject pageObj = new JSONObject();
                        pageObj.put("pageIndex", idx);
                        pageObj.put("width", pw);
                        pageObj.put("height", ph);
                        pageObj.put("lineCount", ocr != null ? ocr.lineCount() : 0);
                        pageObj.put("text", pageText);
                        pagesArr.put(pageObj);
                        if (!pageText.isEmpty()) {
                            if (fullText.length() > 0) fullText.append("\n\n");
                            fullText.append("--- 第 ").append(idx + 1).append(" 页 ---\n").append(pageText);
                        }
                    } finally {
                        if (bmp != null && !bmp.isRecycled()) {
                            try { bmp.recycle(); } catch (Throwable ignored) {}
                        }
                        page.close();
                    }
                }
            }
            JSONObject res = new JSONObject();
            res.put("format", "pdf");
            res.put("totalPages", totalPages);
            res.put("startPage", startPage);
            res.put("extractedPages", pagesArr.length());
            res.put("pages", pagesArr);
            res.put("fullText", fullText.toString());
            return EdgeTaskResult.success(task.taskId, task.kind, res, System.currentTimeMillis() - startMs);
        } finally {
            try {
                //noinspection ResultOfMethodCallIgnored
                if (tmpPdf.exists()) tmpPdf.delete();
            } catch (Throwable ignored) {}
        }
    }

    static JSONObject extractPlainTextDocument(String rawText, int maxChars) {
        String text = rawText != null ? rawText.replace("\r\n", "\n").replace('\r', '\n') : "";
        String[] lines = text.split("\n");
        JSONArray headings = new JSONArray();
        StringBuilder cleaned = new StringBuilder();
        int nonEmptyLines = 0;
        for (String line : lines) {
            String t = line != null ? line.trim() : "";
            if (t.isEmpty()) continue;
            nonEmptyLines++;
            if (headings.length() < 24 && (t.startsWith("#") || t.matches("^(第[一二三四五六七八九十0-9]+[章节条]|\\d+\\.\\s+\\S+).*"))) {
                headings.put(t.length() > 100 ? t.substring(0, 100) : t);
            }
            if (cleaned.length() < maxChars) {
                if (cleaned.length() > 0) cleaned.append('\n');
                int remain = maxChars - cleaned.length();
                cleaned.append(t.length() > remain ? t.substring(0, remain) : t);
            }
        }
        JSONObject out = new JSONObject();
        try {
            out.put("format", "text");
            out.put("charCount", text.length());
            out.put("lineCount", nonEmptyLines);
            out.put("headings", headings);
            out.put("excerpt", cleaned.toString());
            out.put("truncated", text.length() > maxChars);
        } catch (Throwable ignored) {}
        return out;
    }

    // -------------------- 4. app_inspect：受安全护栏约束的只读跨 App 页面信息采集 --------------------

    private static EdgeTaskResult runAppInspectTask(Context app, EdgeTask task, long startMs) throws Exception {
        JSONObject p = task.payload;
        String targetPkg = firstNonEmpty(
                p.optString("packageName", ""),
                p.optString("pkg", ""),
                p.optString("app", ""));
        Set<String> blacklist = AutoStealthGuard.parseCustomProtectedSet(
                ConfigManager.getPrivacyBlacklist(app));
        RemoteRelayCommandPoller.SafetyGuardVerdict verdict = RemoteRelayCommandPoller.evaluateSafetyGuard(
                AutoStealthGuard.isTrueStealthActive(app) || ConfigManager.isCleanShieldStealthActive(app),
                ShellMindAccessibilityService.isLastScreenSensitive(),
                ShellMindAccessibilityService.getLastForegroundPackage(),
                targetPkg,
                blacklist,
                KIND_APP_INSPECT,
                p
        );
        if (verdict.blocked) {
            return EdgeTaskResult.failure(task.taskId, task.kind, "safety_guard_blocked:" + verdict.reason,
                    System.currentTimeMillis() - startMs);
        }

        int maxNodes = Math.max(20, Math.min(120, p.optInt("maxNodes", 80)));

        // 若明确指定后台副屏只读采页且后台副屏可用，优先走只读 bg_snapshot（不抢占用户主屏）
        if ((!targetPkg.isEmpty() || p.optBoolean("preferBgDisplay", false))
                && BgBrowserRelayController.isBgDisplayReady(app)) {
            JSONObject bgArgs = new JSONObject();
            if (!targetPkg.isEmpty()) bgArgs.put("packageName", targetPkg);
            bgArgs.put("maxNodes", maxNodes);
            bgArgs.put("readOnly", true);
            JSONObject opRes = BgVirtualDisplayManager.executeMobileOp(app, "bg_snapshot", bgArgs);
            RemoteRelayCommandPoller.ExecutionOutcome norm =
                    RemoteRelayCommandPoller.normalizeMobileOpOutcome(opRes);
            if (norm.blockedBySafetyGuard) {
                return EdgeTaskResult.failure(task.taskId, task.kind, "safety_guard_blocked:" + norm.error,
                        System.currentTimeMillis() - startMs);
            }
            if (norm.ok && norm.result != null) {
                norm.result.put("source", "bg_display_readonly");
                return EdgeTaskResult.success(task.taskId, task.kind, norm.result,
                        System.currentTimeMillis() - startMs);
            }
        }

        // 回退使用 ShellMind 无障碍语义树只读采集当前界面（严格遵守敏感窗口拦截）
        ShellMindAccessibilityService a11y = ShellMindAccessibilityService.getActiveInstance();
        if (a11y == null) {
            return EdgeTaskResult.failure(task.taskId, task.kind, "accessibility_and_bg_display_unavailable",
                    System.currentTimeMillis() - startMs);
        }
        ShellMindAccessibilityService.SemanticDump dump = a11y.dumpSemanticTree(maxNodes);
        if (dump == null) {
            return EdgeTaskResult.failure(task.taskId, task.kind, "semantic_dump_empty",
                    System.currentTimeMillis() - startMs);
        }
        if (dump.sensitive) {
            return EdgeTaskResult.failure(task.taskId, task.kind,
                    "safety_guard_blocked:" + dump.sensitiveReason,
                    System.currentTimeMillis() - startMs);
        }
        JSONObject out = new JSONObject();
        out.put("source", "accessibility_readonly");
        out.put("packageName", dump.packageName);
        out.put("nodeCount", dump.nodes != null ? dump.nodes.length() : 0);
        out.put("nodes", dump.nodes != null ? dump.nodes : new JSONArray());
        out.put("compactText", buildCompactTextFromNodes(dump.nodes));
        return EdgeTaskResult.success(task.taskId, task.kind, out, System.currentTimeMillis() - startMs);
    }

    // -------------------- 5. local_assistant：手机独立随身助理大脑轻量摘要与草稿整理 --------------------

    private static EdgeTaskResult runLocalAssistantTask(Context app, EdgeTask task, long startMs) throws Exception {
        JSONObject p = task.payload;
        String instruction = firstNonEmpty(
                p.optString("instruction", ""),
                p.optString("prompt", ""),
                p.optString("task", ""),
                "请提炼以下内容的核心要点并输出清晰结构化摘要。");
        String inputText = firstNonEmpty(
                p.optString("text", ""),
                p.optString("content", ""),
                p.optString("sourceText", ""));
        if (inputText.isEmpty() && instruction.isEmpty()) {
            return EdgeTaskResult.failure(task.taskId, task.kind, "missing_local_assistant_input",
                    System.currentTimeMillis() - startMs);
        }

        // 优先使用手机端独立配置的模型（绝不消耗电脑端主会话额度）
        String apiKey = ModelProfileManager.getApiKeyForSlot(app, "primary");
        JSONObject primarySlot = ModelProfileManager.getSlot(app, "primary");
        String baseUrl = primarySlot != null
                ? primarySlot.optString("baseUrl", "").trim() : "";
        if (baseUrl.isEmpty()) {
            baseUrl = ConfigManager.prefs(app).getString("base_url", "").trim();
        }
        String model = primarySlot != null
                ? primarySlot.optString("model", "").trim() : "";
        if (model.isEmpty()) {
            model = ConfigManager.getPreferredModel(app);
        }

        if (!apiKey.isEmpty() && !baseUrl.isEmpty()) {
            String userPrompt = inputText.isEmpty()
                    ? instruction
                    : (instruction + "\n\n【待处理材料】\n" + clipText(inputText, 16_000));
            JSONArray history = new JSONArray();
            history.put(new JSONObject()
                    .put("role", "user")
                    .put("parts", new JSONArray().put(new JSONObject().put("text", userPrompt))));
            try {
                AiRouterClient.RouteResponse resp = AiRouterClient.generateSummaryWithoutTools(
                        app,
                        baseUrl,
                        apiKey,
                        model,
                        "手机端边缘轻量随身助理模式（纯文本摘要/草稿整理，不执行设备操控）",
                        "{}",
                        history,
                        true,
                        userPrompt
                );
                String replyText = (resp != null && resp.normalizedGeminiResponse != null)
                        ? AiRouterClient.extractPlainTextReply(resp.normalizedGeminiResponse) : "";
                if (replyText != null && !replyText.trim().isEmpty()) {
                    JSONObject out = new JSONObject();
                    out.put("mode", "local_model");
                    out.put("modelUsed", resp.actualModelUsed != null ? resp.actualModelUsed : model);
                    out.put("degraded", resp.degraded);
                    out.put("reply", replyText.trim());
                    return EdgeTaskResult.success(task.taskId, task.kind, out, System.currentTimeMillis() - startMs);
                }
            } catch (Throwable modelErr) {
                ExoRemoteClient.logWarn("PhoneEdge", "localAssistantModelFallback", modelErr);
            }
        }

        // 未配置手机独立密钥或模型临时不可用时，无缝降级本地离线结构化摘要（零网络零费用）
        String source = !inputText.isEmpty() ? inputText : instruction;
        String offlineSummary = buildOfflineHeuristicSummary(source, p.optInt("maxLines", 12));
        JSONObject out = new JSONObject();
        out.put("mode", "offline_heuristic");
        out.put("modelUsed", "local-extractive-fallback");
        out.put("reply", offlineSummary);
        return EdgeTaskResult.success(task.taskId, task.kind, out, System.currentTimeMillis() - startMs);
    }

    static String buildOfflineHeuristicSummary(String rawText, int maxLines) {
        if (rawText == null || rawText.trim().isEmpty()) return "";
        int limit = Math.max(3, Math.min(30, maxLines));
        String[] lines = rawText.replace("\r\n", "\n").replace('\r', '\n').split("\n");
        Set<String> picked = new LinkedHashSet<>();
        for (String line : lines) {
            String t = line != null ? line.trim() : "";
            if (t.length() < 4) continue;
            if (picked.size() >= limit) break;
            picked.add(t.length() > 160 ? t.substring(0, 160) + "…" : t);
        }
        StringBuilder sb = new StringBuilder();
        for (String s : picked) {
            if (sb.length() > 0) sb.append('\n');
            sb.append("- ").append(s);
        }
        return sb.toString();
    }

    // ==================== 辅助方法 ====================

    private static byte[] resolveBinaryPayloadBytes(Context app, JSONObject payload, String... b64Keys) {
        if (payload == null) return null;
        if (b64Keys != null) {
            for (String key : b64Keys) {
                String raw = payload.optString(key, "").trim();
                if (!raw.isEmpty()) {
                    byte[] decoded = decodeBase64Flexible(raw);
                    if (decoded != null && decoded.length > 0) return decoded;
                }
            }
        }
        String fileId = payload.optString("fileId", "").trim();
        if (!fileId.isEmpty()) {
            ExoRemoteClient.DesktopFileDownloadResult dl = ExoMobileFilesClient.downloadFile(app, fileId);
            if (dl != null && dl.ok && dl.bytes != null && dl.bytes.length > 0) {
                return dl.bytes;
            }
        }
        return null;
    }

    private static byte[] decodeBase64Flexible(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        String clean = raw.trim();
        int comma = clean.indexOf(',');
        if (comma >= 0 && clean.substring(0, comma).toLowerCase(Locale.ROOT).contains("base64")) {
            clean = clean.substring(comma + 1).trim();
        }
        try {
            byte[] res = Base64.decode(clean, Base64.DEFAULT);
            if (res != null && res.length > 0) return res;
        } catch (Throwable ignored) {}
        try {
            return java.util.Base64.getMimeDecoder().decode(clean);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static String buildCompactTextFromNodes(JSONArray nodes) {
        if (nodes == null || nodes.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            String t = firstNonEmpty(n.optString("text", ""), n.optString("desc", ""));
            if (t.isEmpty() || !seen.add(t)) continue;
            if (sb.length() + t.length() + 1 > 4000) break;
            if (sb.length() > 0) sb.append('\n');
            sb.append(t);
        }
        return sb.toString();
    }

    private static void putIfNotEmpty(JSONObject obj, String key, String val) {
        if (obj == null || key == null || val == null || val.trim().isEmpty()) return;
        try {
            obj.put(key, val.trim());
        } catch (Throwable ignored) {}
    }

    private static String ensureJpgName(String raw) {
        String s = (raw != null && !raw.trim().isEmpty()) ? raw.trim() : "prep.jpg";
        String low = s.toLowerCase(Locale.ROOT);
        if (low.endsWith(".jpg") || low.endsWith(".jpeg")) return s;
        int dot = s.lastIndexOf('.');
        return (dot > 0 ? s.substring(0, dot) : s) + ".jpg";
    }

    private static String clipText(String raw, int maxChars) {
        if (raw == null) return "";
        return raw.length() <= maxChars ? raw : raw.substring(0, maxChars);
    }

    private static int clamp(int v, int min, int max) {
        return Math.max(min, Math.min(max, v));
    }

    private static double clampDouble(double v, double min, double max) {
        if (Double.isNaN(v)) return min;
        return Math.max(min, Math.min(max, v));
    }

    private static String firstNonEmpty(String... vals) {
        if (vals == null) return "";
        for (String v : vals) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }
}
