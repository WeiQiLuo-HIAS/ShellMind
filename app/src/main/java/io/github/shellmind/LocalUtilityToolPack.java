package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import android.content.Context;
import android.content.SharedPreferences;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.graphics.pdf.PdfRenderer;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.OpenableColumns;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.io.ByteArrayInputStream;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URI;
import java.net.URL;
import java.net.URLDecoder;
import java.net.SocketTimeoutException;
import java.nio.charset.Charset;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.Future;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.zip.InflaterInputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.IOException;
import java.io.InputStreamReader;
import java.io.UnsupportedEncodingException;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * Exoskeleton & ShellMind Harness v2 — Framework F3: Barrier-Free Local Utility Tool Pack.
 *
 * Encapsulates four practical mobile tools that do NOT rely on Android Accessibility clicks
 * (avoiding anti-automation blocks), exposed cleanly via standard OpenAI function-calling
 * schemas so the LLM invokes them naturally from plain-language conversation.
 */
public final class LocalUtilityToolPack {

    private LocalUtilityToolPack() {}

    public static final String TOOL_WEB_SEARCH_AND_DIGEST = "web_search_and_digest";
    public static final String TOOL_READ_LOCAL_DOCUMENT = "read_local_document";
    public static final String TOOL_DELEGATE_TO_DESKTOP_SESSION = "delegate_to_desktop_session";
    public static final String TOOL_FETCH_RETURN_CATCHUP = "fetch_return_catchup";
    public static final String TOOL_START_MULTI_BRAIN_TOPIC = "start_multi_brain_topic";

    public static final String ROUTE_THOUGHT = "/api/exoskeleton/thought";
    public static final String ROUTE_MOBILE_ROOM = "/api/exoskeleton/mobile/room";
    public static final String ROUTE_PROJECT_ROOM = "/api/exoskeleton/project-room";
    public static final String ROUTE_SURFACE_ASSEMBLE = "/api/exoskeleton/surface/assemble";

    public static final List<String> TOOL_NAMES = Collections.unmodifiableList(Arrays.asList(
            TOOL_WEB_SEARCH_AND_DIGEST,
            TOOL_READ_LOCAL_DOCUMENT,
            TOOL_DELEGATE_TO_DESKTOP_SESSION,
            TOOL_FETCH_RETURN_CATCHUP
    ));

    public static final int DEFAULT_MAX_WEB_RESULTS = 5;
    public static final int MAX_WEB_RESULTS = 8;
    public static final int DEFAULT_WEB_TIMEOUT_MS = 10_000;

    public static final int DEFAULT_DOC_MAX_CHARS = 8_000;
    public static final int MAX_DOC_CHARS = 60_000;
    public static final long MAX_TEXT_FILE_BYTES = 10L * 1024L * 1024L;
    public static final long MAX_PDF_FILE_BYTES = 25L * 1024L * 1024L;

    public static final int DEFAULT_DELEGATE_TIMEOUT_MS = 15_000;
    public static final int DEFAULT_CATCHUP_TIMEOUT_MS = 8_000;

    /**
     * Keyword search first needs a result list (DuckDuckGo result anchors, Bing RSS items, or
     * JSON items/results with public HTTPS links). Each selected URL then returns page text/HTML.
     * To digest a single known page, pass its HTTPS URL as the query. A bare article returned by
     * a search endpoint must never be attributed to a search hit.
     */
    public interface HttpPort {
        HttpReply get(String url, Map<String, String> headers, int timeoutMs) throws IOException;
    }

    /** Normalized HTTP response returned by {@link HttpPort}. */
    public static final class HttpReply {
        public final int statusCode;
        public final String finalUrl;
        public final String contentType;
        public final String body;

        public HttpReply(int statusCode, String finalUrl, String contentType, String body) {
            this.statusCode = statusCode;
            this.finalUrl = safe(finalUrl);
            this.contentType = safe(contentType);
            this.body = body == null ? "" : body;
        }

        public boolean isSuccess() {
            return statusCode >= 200 && statusCode < 300;
        }
    }

    /**
     * Transport port for tests or an authenticated client. Production uses pairedDesktop(), including on LAN.
     */
    public interface DesktopTransportPort {
        TransportReply postJson(String route, JSONObject payload, int timeoutMs) throws IOException;

        TransportReply getJson(String route, Map<String, String> queryParams, int timeoutMs) throws IOException;

        default UtilityState state() {
            synchronized (TRANSIENT) {
                return TRANSIENT.computeIfAbsent(this, p -> new UtilityState());
            }
        }
        default boolean originalChat() { return false; }
        default String receiptScope(boolean lookup) { return ""; }
        default ConversationMaterials.Item copySelected(String uri, int remainingBytes) throws Exception {
            throw new IOException("请通过手机文件选择器重新选择本次附件");
        }
    }

    private static final Map<DesktopTransportPort, UtilityState> TRANSIENT = new WeakHashMap<>();
    private static final Set<String> ACTIVE_KEYS = new LinkedHashSet<>();

    /** Synchronous commit before any non-idempotent network action. Store no message, URI, file name or reply. */
    interface Values {
        String read(String key);
        boolean write(String key, String value);
    }

    public static final class UtilityState {
        private final Values values;
        private final String scope;
        private final Map<String, List<HarnessV2Contracts.DualSpeedMessage>> history = new LinkedHashMap<>();
        private final Map<String, BriefCache> briefs = new LinkedHashMap<>();
        private final Map<String, DelegateResult> recent = new LinkedHashMap<>();

        public UtilityState() {
            this(UUID.randomUUID().toString(), new Values() {
                final Map<String, String> data = new LinkedHashMap<>();
                public synchronized String read(String key) { return data.getOrDefault(key, ""); }
                public synchronized boolean write(String key, String value) { data.put(key, value); return true; }
            });
        }
        UtilityState(String scope, Values values) { this.scope = scope; this.values = values; }

        private String key(String kind, String id) { return kind + "." + RemoteTurnStore.hash(scope + "\n" + id); }
        private void save(String key, String value) {
            if (!values.write(key, value)) throw new IllegalStateException("无法持久化查收记录");
        }

        /** Only call when the timeline actually displayed this message. Fetching a brief never marks it read. */
        public synchronized void markRead(String roomId, String messageId) {
            String room = safe(roomId), id = safe(messageId);
            if (room.isEmpty() || id.isEmpty()) throw new IllegalArgumentException("缺少群或原消息编号");
            save(key("cursor", room), id);
            briefs.remove(room);
        }
        public String cursor(String roomId) { return values.read(key("cursor", safe(roomId))); }

        /** Replace with an ordered, oldest-first snapshot from this pairing's local conversation store. */
        public synchronized void setTimeline(String roomId, List<HarnessV2Contracts.DualSpeedMessage> messages) {
            String room = safe(roomId);
            if (room.isEmpty()) throw new IllegalArgumentException("缺少群编号");
            List<HarnessV2Contracts.DualSpeedMessage> copy = new ArrayList<>();
            if (messages != null) for (HarnessV2Contracts.DualSpeedMessage m : messages)
                if (m != null && room.equals(m.roomId) && !m.id.isEmpty()) copy.add(m);
            history.put(room, Collections.unmodifiableList(copy));
            briefs.remove(room);
        }

        private synchronized void remember(String key, DelegateResult result) {
            recent.put(key, result);
            if (recent.size() > 32) recent.remove(recent.keySet().iterator().next());
        }
    }

    /** Pin both the computer and the user-selected content URIs for the lifetime of this adapter. */
    public static DesktopTransportPort pairedDesktop(Context context, ExoHostProfileStore.HostProfile host,
                                                       List<String> selectedUris) {
        if (context == null || !PairedUpdate.hasEncryptedUpdateChannel(host))
            throw new IllegalArgumentException("请先选择已配对的加密电脑");
        Context app = context.getApplicationContext();
        Set<String> selected = selectedUris == null ? Collections.emptySet() : new LinkedHashSet<>(selectedUris);
        SharedPreferences prefs = app.getSharedPreferences("shellmind_utility_v2", Context.MODE_PRIVATE);
        RemoteTurnStore receipts = new RemoteTurnStore(
                app.getSharedPreferences("remote_codex_receipts", Context.MODE_PRIVATE), host);
        UtilityState state = new UtilityState(RemoteTurnStore.pairKey(host), new Values() {
            public String read(String key) { return prefs.getString(key, ""); }
            public boolean write(String key, String value) { return prefs.edit().putString(key, value).commit(); }
        });
        return new DesktopTransportPort() {
            public UtilityState state() { return state; }
            public boolean originalChat() { return true; }
            public String receiptScope(boolean lookup) { return lookup ? receipts.existingScope() : receipts.scope(); }
            private void verifyPair() throws IOException {
                if (!host.samePair(ExoHostProfileStore.getActiveHost(app))) throw new IOException("所选电脑已变化");
            }
            public ConversationMaterials.Item copySelected(String raw, int remainingBytes) throws Exception {
                verifyPair();
                Uri uri = Uri.parse(raw);
                if (!selected.contains(raw) || !"content".equals(uri.getScheme())) throw new IOException("仅可上传本次选中的资料");
                String name = "";
                try (Cursor c = app.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME},
                        null, null, null)) {
                    if (c != null && c.moveToFirst()) name = c.getString(0);
                }
                try (InputStream in = app.getContentResolver().openInputStream(uri)) {
                    return ConversationMaterials.Item.copy(app.getCacheDir(), name,
                            app.getContentResolver().getType(uri), in, remainingBytes);
                }
            }
            public TransportReply postJson(String route, JSONObject body, int timeoutMs) throws IOException {
                if (!ConversationMaterials.PATH.equals(route)
                        && !RemoteCodexChat.CHAT.equals(route)
                        && !HarnessV2Contracts.ROUTE_MOBILE_DELEGATE.equals(route)
                        && !ROUTE_THOUGHT.equals(route)
                        && !ROUTE_MOBILE_ROOM.equals(route)
                        && !ROUTE_PROJECT_ROOM.equals(route)
                        && !ROUTE_SURFACE_ASSEMBLE.equals(route)) {
                    throw new IOException("不支持的投递路径");
                }
                String action = body == null ? "" : safe(body.optString("action", ""));
                boolean readOnly = "receipt".equals(action) || "projects".equals(action) || "history".equals(action)
                        || "models".equals(action) || "list".equals(action) || "read".equals(action);
                return call(route, body, timeoutMs, readOnly);
            }
            public TransportReply getJson(String route, Map<String,String> query, int timeoutMs) throws IOException {
                if (!HarnessV2Contracts.ROUTE_ROOM_CATCHUP.equals(route)
                        && !HarnessV2Contracts.ROUTE_MOBILE_DELEGATE.equals(route)) throw new IOException("不支持的查询路径");
                List<String> params = new ArrayList<>();
                for (Map.Entry<String, String> entry : query.entrySet())
                    params.add(urlEncodeUtf8(entry.getKey()) + "=" + urlEncodeUtf8(entry.getValue()));
                return call(route + "?" + String.join("&", params), null, timeoutMs, true);
            }
            private TransportReply call(String route, JSONObject body, int timeoutMs, boolean readOnly) throws IOException {
                verifyPair();
                ExoRemoteClient.EngineJsonResponse reply = ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                        app, host, body == null ? "GET" : "POST", route, body, timeoutMs, readOnly);
                verifyPair();
                if (reply == null || !reply.encrypted || reply.outcomeUnknown) throw new IOException("加密通道尚未核实结果");
                if (!reply.ok) return TransportReply.failure(reply.status,
                        reply.status == 404 ? "电脑未提供此接口或原会话不可用" : "电脑暂未确认该请求");
                return TransportReply.success(reply.status, reply.data);
            }
        };
    }

    /** Normalized desktop transport reply returned by {@link DesktopTransportPort}. */
    public static final class TransportReply {
        public final boolean ok;
        public final int statusCode;
        public final JSONObject json;
        public final String rawBody;
        public final String error;

        public TransportReply(boolean ok, int statusCode, JSONObject json, String rawBody, String error) {
            this.ok = ok;
            this.statusCode = statusCode;
            this.json = json;
            this.rawBody = rawBody == null ? "" : rawBody;
            this.error = safe(error);
        }

        public static TransportReply success(int statusCode, JSONObject json) {
            return new TransportReply(true, statusCode, json, json == null ? "" : json.toString(), "");
        }

        public static TransportReply failure(int statusCode, String error) {
            return new TransportReply(false, statusCode, null, "", error);
        }
    }

    /** Single structured search hit and extracted readable excerpt. */
    public static final class WebDigestItem {
        public final String title;
        public final String url;
        public final String domain;
        public final String excerpt;
        public final String source;

        public WebDigestItem(String title, String url, String excerpt, String source) {
            this.title = safe(title);
            this.url = safe(url);
            this.domain = extractDomain(this.url);
            this.excerpt = safe(excerpt);
            this.source = safe(source);
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "title", title);
            putQuiet(obj, "url", url);
            putQuiet(obj, "domain", domain);
            putQuiet(obj, "excerpt", excerpt);
            putQuiet(obj, "source", source);
            return obj;
        }

        /** 面向前端信息来源卡片条的统一结构：{ title, url, domain, snippet }。 */
        public JSONObject toSourceCardJson() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "title", title.isEmpty() ? domain : title);
            putQuiet(obj, "url", url);
            putQuiet(obj, "domain", domain);
            putQuiet(obj, "snippet", clip(excerpt, 180));
            return obj;
        }
    }

    /** Structured result for Tool 1: live web search and readable page digest. */
    public static final class WebDigestResult {
        public final boolean ok;
        public final String query;
        public final List<WebDigestItem> items;
        public final boolean degraded;
        public final String failureReason;

        public WebDigestResult(
                boolean ok,
                String query,
                List<WebDigestItem> items,
                boolean degraded,
                String failureReason
        ) {
            this.ok = ok;
            this.query = safe(query);
            this.items = items == null || items.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(items));
            this.degraded = degraded;
            this.failureReason = safe(failureReason);
        }

        /** 输出严格过滤后的结构化来源数组 [{ title, url, domain, snippet }]。 */
        public JSONArray toSourcesJsonArray() {
            JSONArray sources = new JSONArray();
            Set<String> seenUrls = new LinkedHashSet<>();
            for (WebDigestItem item : items) {
                if (item == null || !isSafeWebUrl(item.url)) continue;
                if (seenUrls.add(item.url)) {
                    sources.put(item.toSourceCardJson());
                }
            }
            return sources;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "ok", ok);
            putQuiet(obj, "query", query);
            putQuiet(obj, "degraded", degraded);
            putQuiet(obj, "failureReason", failureReason);
            JSONArray arr = new JSONArray();
            for (WebDigestItem item : items) {
                arr.put(item.toJson());
            }
            putQuiet(obj, "items", arr);
            putQuiet(obj, "sources", toSourcesJsonArray());
            return obj;
        }
    }

    /** A potential identifier ambiguity in the returned excerpt, never an automatic correction. */
    public static final class OcrReadingReview {
        public final int page;
        /** Zero-based UTF-16 offset in DocumentReadResult.excerpt. */
        public final int offset;
        public final String observed;
        /** Empty unless a second local read of the same line actually produced a different spelling. */
        public final String alternative;
        /** First disputed position within the identifier, counted from one for readers. */
        public final int position;
        public final String observedCharacterName;
        public final String alternativeCharacterName;

        private OcrReadingReview(int page, int offset, String observed, String alternative) {
            this.page = page;
            this.offset = offset;
            this.observed = observed;
            this.alternative = alternative;
            // collectOcrReviews supplies either equal-length, aligned candidates or a token
            // containing the letter O/o. Don't invent a second reading when it was unavailable.
            int at = 0;
            while (at < observed.length() - 1 && (alternative.isEmpty()
                    ? observed.charAt(at) != 'O' && observed.charAt(at) != 'o'
                    : observed.charAt(at) == alternative.charAt(at))) at++;
            position = at + 1;
            observedCharacterName = characterName(observed.charAt(at));
            alternativeCharacterName = alternative.isEmpty() ? "" : characterName(alternative.charAt(at));
        }

        private static String characterName(char c) {
            return c == '0' ? "数字 0" : c == 'o' ? "小写字母 o" : "字母 O";
        }

        private String warning() {
            String readings = alternative.isEmpty()
                    ? "读作" + observedCharacterName + "，可能与数字 0 混淆"
                    : "初读为" + observedCharacterName + "，复读为" + alternativeCharacterName
                            + "（「" + alternative + "」）";
            return "第 " + page + " 页「" + observed + "」的第 " + position + " 位" + readings
                    + "。编号尚未核实，请对照原件。";
        }

        JSONObject toJson() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "page", page);
            putQuiet(obj, "offset", offset);
            putQuiet(obj, "observed", observed);
            putQuiet(obj, "alternative", alternative);
            putQuiet(obj, "position", position);
            putQuiet(obj, "observedCharacterName", observedCharacterName);
            putQuiet(obj, "alternativeCharacterName", alternativeCharacterName);
            return obj;
        }
    }

    /** Structured result for Tool 2: pure local document reading (PDF / TXT / MD / CSV / JSON). */
    public static final class DocumentReadResult {
        public final boolean ok;
        public final String fileName;
        public final String filePath;
        public final String format;
        public final long fileSizeBytes;
        public final int totalChars;
        public final boolean truncated;
        public final String excerpt;
        public final String failureReason;
        /** One-based page numbers whose visible text came from the local image recognizer. */
        public final List<Integer> ocrPages;
        public final List<OcrReadingReview> ocrReview;
        public final boolean reviewRequired;
        public final String ocrWarning;

        public DocumentReadResult(
                boolean ok,
                String fileName,
                String filePath,
                String format,
                long fileSizeBytes,
                int totalChars,
                boolean truncated,
                String excerpt,
                String failureReason
        ) {
            this(ok, fileName, filePath, format, fileSizeBytes, totalChars, truncated, excerpt, failureReason,
                    Collections.emptyList(), Collections.emptyList());
        }

        private DocumentReadResult(boolean ok, String fileName, String filePath, String format, long fileSizeBytes,
                                   int totalChars, boolean truncated, String excerpt, String failureReason,
                                   List<Integer> ocrPages, List<OcrReadingReview> ocrReview) {
            this.ok = ok;
            this.fileName = safe(fileName);
            this.filePath = safe(filePath);
            this.format = safe(format);
            this.fileSizeBytes = Math.max(0L, fileSizeBytes);
            this.totalChars = Math.max(0, totalChars);
            this.truncated = truncated;
            this.excerpt = excerpt == null ? "" : excerpt;
            this.failureReason = safe(failureReason);
            this.ocrPages = Collections.unmodifiableList(new ArrayList<>(ocrPages));
            this.ocrReview = Collections.unmodifiableList(new ArrayList<>(ocrReview));
            this.reviewRequired = !ocrReview.isEmpty();
            if (reviewRequired) {
                OcrReadingReview first = ocrReview.get(0);
                this.ocrWarning = first.warning() + (ocrReview.size() > 1 ? "还有其他疑点。" : "")
                        + "正文保留初次识别结果。";
            } else {
                this.ocrWarning = "";
            }
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "ok", ok);
            putQuiet(obj, "fileName", fileName);
            putQuiet(obj, "filePath", filePath);
            putQuiet(obj, "format", format);
            putQuiet(obj, "fileSizeBytes", fileSizeBytes);
            putQuiet(obj, "totalChars", totalChars);
            putQuiet(obj, "truncated", truncated);
            putQuiet(obj, "excerpt", excerpt);
            putQuiet(obj, "failureReason", failureReason);
            JSONArray pages = new JSONArray(), reviews = new JSONArray();
            for (Integer page : ocrPages) pages.put(page.intValue());
            for (OcrReadingReview review : ocrReview) reviews.put(review.toJson());
            putQuiet(obj, "ocrPages", pages);
            putQuiet(obj, "ocrReview", reviews);
            putQuiet(obj, "reviewRequired", reviewRequired);
            putQuiet(obj, "ocrWarning", ocrWarning);
            return obj;
        }
    }

    /** Request payload for Tool 3: delegating a subtask or media to a desktop session. */
    public static final class DelegateRequest {
        public final String targetHostId;
        public final String targetSessionId;
        public final String workspaceDir;
        public final String instruction;
        public final String refMessageId;
        public final String refVersionId;
        public final String idempotencyKey;
        public final List<String> attachmentUris;
        public final boolean waitForReply;
        public final int timeoutMs;

        public DelegateRequest(
                String targetHostId,
                String targetSessionId,
                String workspaceDir,
                String instruction,
                String refMessageId,
                String refVersionId,
                String idempotencyKey,
                List<String> attachmentUris,
                boolean waitForReply,
                int timeoutMs
        ) {
            this.targetHostId = safe(targetHostId);
            this.targetSessionId = safe(targetSessionId);
            this.workspaceDir = safe(workspaceDir);
            this.instruction = instruction == null ? "" : instruction.trim();
            this.refMessageId = safe(refMessageId);
            this.refVersionId = safe(refVersionId);
            String key = safe(idempotencyKey);
            this.idempotencyKey = key.isEmpty() ? ("dlg_" + UUID.randomUUID().toString()) : key;
            this.attachmentUris = attachmentUris == null || attachmentUris.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(attachmentUris));
            this.waitForReply = waitForReply;
            this.timeoutMs = timeoutMs > 0 ? timeoutMs : DEFAULT_DELEGATE_TIMEOUT_MS;
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "protocol", HarnessV2Contracts.PROTOCOL);
            putQuiet(obj, "targetHostId", targetHostId);
            putQuiet(obj, "targetSessionId", targetSessionId);
            putQuiet(obj, "workspaceDir", workspaceDir);
            putQuiet(obj, "instruction", instruction);
            putQuiet(obj, "refMessageId", refMessageId);
            putQuiet(obj, "refVersionId", refVersionId);
            putQuiet(obj, "versionLock", !refVersionId.isEmpty());
            putQuiet(obj, "idempotencyKey", idempotencyKey);
            putQuiet(obj, "waitForReply", waitForReply);
            JSONArray atts = new JSONArray();
            for (String uri : attachmentUris) {
                if (uri != null && !uri.trim().isEmpty()) {
                    atts.put(uri.trim());
                }
            }
            putQuiet(obj, "attachmentUris", atts);
            return obj;
        }
    }

    /** Structured result for Tool 3: desktop session delegation receipt and optional reply. */
    public static final class DelegateResult {
        public final boolean ok;
        public final String requestId;
        public final String idempotencyKey;
        public final String targetHostId;
        public final String targetSessionId;
        public final String status;
        public final HarnessV2Contracts.LiveState liveState;
        public final String deliveryId;
        public final boolean readConfirmed;
        /** Status and signature can be historical. Only a validated response in this call is fresh. */
        public final boolean receiptFresh;
        public final boolean receiptRefreshFailed;
        public final long lastVerifiedAtMs;
        public final String replyPreview;
        public final String failureReason;

        public DelegateResult(
                boolean ok,
                String requestId,
                String idempotencyKey,
                String targetHostId,
                String targetSessionId,
                String status,
                HarnessV2Contracts.LiveState liveState,
                String replyPreview,
                String failureReason
        ) {
            this(ok, requestId, idempotencyKey, targetHostId, targetSessionId, status, liveState,
                    replyPreview, failureReason, "", false, false, false, 0L);
        }

        private DelegateResult(boolean ok, String requestId, String idempotencyKey, String targetHostId,
                               String targetSessionId, String status, HarnessV2Contracts.LiveState liveState,
                               String replyPreview, String failureReason, String deliveryId, boolean readConfirmed) {
            this(ok, requestId, idempotencyKey, targetHostId, targetSessionId, status, liveState,
                    replyPreview, failureReason, deliveryId, readConfirmed, true, false, System.currentTimeMillis());
        }

        private DelegateResult(boolean ok, String requestId, String idempotencyKey, String targetHostId,
                               String targetSessionId, String status, HarnessV2Contracts.LiveState liveState,
                               String replyPreview, String failureReason, String deliveryId, boolean readConfirmed,
                               boolean fresh, boolean refreshFailed, long lastVerifiedAtMs) {
            this.receiptFresh = fresh;
            this.receiptRefreshFailed = refreshFailed;
            this.lastVerifiedAtMs = Math.max(0L, lastVerifiedAtMs);
            this.deliveryId = safe(deliveryId);
            this.readConfirmed = readConfirmed;
            this.ok = ok;
            this.requestId = safe(requestId);
            this.idempotencyKey = safe(idempotencyKey);
            this.targetHostId = safe(targetHostId);
            this.targetSessionId = safe(targetSessionId);
            this.status = safe(status).isEmpty() ? (ok ? "accepted" : "failed") : safe(status);
            this.liveState = liveState == null
                    ? (ok ? HarnessV2Contracts.LiveState.WAITING : HarnessV2Contracts.LiveState.OFFLINE)
                    : liveState;
            this.replyPreview = replyPreview == null ? "" : replyPreview.trim();
            this.failureReason = safe(failureReason);
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "ok", ok);
            putQuiet(obj, "requestId", requestId);
            putQuiet(obj, "idempotencyKey", idempotencyKey);
            putQuiet(obj, "targetHostId", targetHostId);
            putQuiet(obj, "targetSessionId", targetSessionId);
            putQuiet(obj, "status", status);
            putQuiet(obj, "liveState", liveState.wire);
            putQuiet(obj, "deliveryId", deliveryId);
            putQuiet(obj, "readConfirmed", readConfirmed);
            putQuiet(obj, "receiptFresh", receiptFresh);
            putQuiet(obj, "receiptRefreshFailed", receiptRefreshFailed);
            putQuiet(obj, "lastVerifiedAtMs", lastVerifiedAtMs);
            putQuiet(obj, "replyPreview", replyPreview);
            putQuiet(obj, "failureReason", failureReason);
            return obj;
        }
    }

    private static final int MAX_WEB_BYTES = 1024 * 1024;
    private static final ThreadPoolExecutor WEB_IO = new ThreadPoolExecutor(4, 4, 15, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(12), r -> {
                Thread worker = new Thread(r, "ShellMind-web-read");
                worker.setDaemon(true);
                return worker;
            });
    static { WEB_IO.allowCoreThreadTimeOut(true); }

    static final class SearchEngineEndpoint {
        final String source;
        final String url;

        SearchEngineEndpoint(String source, String url) {
            this.source = source;
            this.url = url;
        }
    }

    /**
     * 构建检索源列表：
     * - preferChinaEngines=true（生产默认）：优先国内稳定源（Bing 中文 RSS -> Bing 中文网页 -> 搜狗移动 -> 百度移动 -> DuckDuckGo 兜底）；
     * - preferChinaEngines=false（自定义 HttpPort 兼容模式）：保持 DuckDuckGo -> Bing RSS 顺序以兼容既有注入测试。
     */
    static List<SearchEngineEndpoint> buildSearchEngineEndpoints(String encodedQuery, boolean preferChinaEngines) {
        List<SearchEngineEndpoint> list = new ArrayList<>();
        if (preferChinaEngines) {
            list.add(new SearchEngineEndpoint("Bing中文RSS", "https://cn.bing.com/search?format=rss&q=" + encodedQuery));
            list.add(new SearchEngineEndpoint("Bing中文", "https://cn.bing.com/search?q=" + encodedQuery + "&setlang=zh-Hans&mkt=zh-CN"));
            list.add(new SearchEngineEndpoint("搜狗", "https://m.sogou.com/web/searchList.jsp?keyword=" + encodedQuery));
            list.add(new SearchEngineEndpoint("百度", "https://m.baidu.com/s?word=" + encodedQuery));
            list.add(new SearchEngineEndpoint("DuckDuckGo", "https://html.duckduckgo.com/html/?q=" + encodedQuery));
        } else {
            list.add(new SearchEngineEndpoint("DuckDuckGo", "https://html.duckduckgo.com/html/?q=" + encodedQuery));
            list.add(new SearchEngineEndpoint("Bing", "https://www.bing.com/search?format=rss&q=" + encodedQuery));
        }
        return list;
    }

    /** Worker-thread entry point. Uses China-stable search chain by default; only public HTTPS results are followed. */
    public static WebDigestResult webSearchAndDigest(String query, int maxResults) {
        return webSearchAndDigest(query, maxResults, LocalUtilityToolPack::getPublicPage, true);
    }

    public static WebDigestResult webSearchAndDigest(String query, int maxResults, HttpPort http) {
        return webSearchAndDigest(query, maxResults, http, false);
    }

    public static WebDigestResult webSearchAndDigest(
            String query, int maxResults, HttpPort http, boolean preferChinaEngines) {
        String q = safe(query);
        if (q.isEmpty() || q.length() > 1024 || http == null)
            return new WebDigestResult(false, q, Collections.emptyList(), http == null,
                    http == null ? "未配置联网通道" : "请提供 1 至 1024 个字符的搜索词");
        int limit = clamp(maxResults <= 0 ? DEFAULT_MAX_WEB_RESULTS : maxResults, 1, MAX_WEB_RESULTS);
        long deadline = deadline(DEFAULT_WEB_TIMEOUT_MS);
        Map<String, WebDigestItem> hits = new LinkedHashMap<>();
        Set<String> issues = new LinkedHashSet<>();
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "text/html, application/rss+xml, application/json, text/plain;q=0.8");
        headers.put("Accept-Language", "zh-CN,zh;q=0.9,en;q=0.8");
        headers.put("User-Agent", "Mozilla/5.0 (Linux; Android 14; Mobile) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Mobile Safari/537.36");
        if (q.matches("(?i)https?://\\S+")) {
            if (!publicUrl(q)) return new WebDigestResult(false, q, Collections.emptyList(), false,
                    "仅可读取公开的 HTTPS 网页");
            hits.put(q, new WebDigestItem("", q, "", "direct"));
        } else {
            String encoded = urlEncodeUtf8(q);
            List<SearchEngineEndpoint> engines = buildSearchEngineEndpoints(encoded, preferChinaEngines);
            int perEngineBudget = preferChinaEngines ? 2600 : 3400;
            for (int i = 0; i < engines.size() && hits.size() < limit && remaining(deadline) > 0; i++) {
                SearchEngineEndpoint engine = engines.get(i);
                String source = engine.source;
                try {
                    HttpReply reply = timedGet(http, engine.url, headers, Math.min(perEngineBudget, remaining(deadline)));
                    // Determine whether the source succeeded before merging duplicate URLs.
                    Map<String, WebDigestItem> sourceHits = new LinkedHashMap<>();
                    collectHits(reply.body, source, sourceHits, limit);
                    for (WebDigestItem item : sourceHits.values()) {
                        if (hits.size() >= limit) break;
                        hits.putIfAbsent(item.url, item);
                    }
                    if (sourceHits.isEmpty()) {
                        boolean plainPage = reply.contentType.toLowerCase(Locale.ROOT).contains("html")
                                && !reply.body.isEmpty()
                                && !reply.body.contains("result__a")
                                && !reply.body.contains("result-link")
                                && !reply.body.contains("b_algo")
                                && !reply.body.contains("c-result")
                                && !reply.body.contains("vrwrap")
                                && !reply.body.contains("<item");
                        issues.add(source + (plainPage
                                ? " 返回普通网页，未找到搜索结果链接。若要摘录该网页，请直接提供其 HTTPS 地址"
                                : " 没有可用的公开 HTTPS 搜索结果"));
                    }
                } catch (IOException e) {
                    issues.add(source + " " + e.getMessage());
                }
            }
        }
        List<WebDigestItem> result = new ArrayList<>();
        for (WebDigestItem hit : hits.values()) {
            String excerpt = hit.excerpt, title = hit.title, url = hit.url;
            try {
                HttpReply page = timedGet(http, url, headers, Math.min(2300, remaining(deadline)));
                if (!page.finalUrl.isEmpty() && !publicUrl(page.finalUrl)) throw new IOException("网页跳转被拒绝");
                String body = page.body;
                JSONObject returnedList = page.contentType.toLowerCase(Locale.ROOT).contains("json") ? parseJsonQuiet(body) : null;
                if (returnedList != null && (returnedList.optJSONArray("items") != null
                        || returnedList.optJSONArray("results") != null)) {
                    if (excerpt.isEmpty()) throw new IOException("只返回了搜索列表，未找到网页正文");
                    // Some services return the index again. Keep the attributed snippet, never raw search JSON.
                } else {
                    if (title.isEmpty()) title = cleanHtml(tag(body, "title"));
                    String main = tag(body, "article");
                    if (main.isEmpty()) main = tag(body, "main");
                    String readable = cleanHtml(main.isEmpty() ? body : main);
                    if (readable.isEmpty()) throw new IOException("未提取到网页正文");
                    excerpt = clip(readable, 600);
                }
                if (!page.finalUrl.isEmpty()) url = page.finalUrl;
            } catch (IOException e) {
                issues.add("网页摘录" + e.getMessage());
            }
            if (!excerpt.isEmpty())
                result.add(new WebDigestItem(title.isEmpty() ? url : clip(title, 180), url, excerpt, hit.source));
        }
        if (result.isEmpty() && issues.isEmpty()) issues.add("没有可读的网页正文");
        String reason = issues.isEmpty() ? "" : (result.isEmpty() ? "没有找到可读结果。" : "已保留 " + result.size() + " 条结果。")
                + String.join("，", issues);
        return new WebDigestResult(!result.isEmpty(), q, result, !issues.isEmpty(), reason);
    }

    private static long deadline(int ms) { return System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(ms); }
    private static int remaining(long end) {
        return (int) Math.max(0, TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()));
    }

    private static HttpReply timedGet(HttpPort http, String url, Map<String, String> headers, int timeout) throws IOException {
        if (timeout <= 0) throw new IOException("超时");
        Future<HttpReply> f;
        try {
            f = WEB_IO.submit(() -> http.get(url, Collections.unmodifiableMap(headers), timeout));
        } catch (RejectedExecutionException busy) { throw new IOException("网络任务繁忙"); }
        try {
            HttpReply r = f.get(timeout, TimeUnit.MILLISECONDS);
            if (r == null) throw new IOException("无响应");
            if (!r.isSuccess()) throw new IOException("HTTP " + r.statusCode + (r.statusCode == 429 ? " 限流" : ""));
            if (r.body.length() > MAX_WEB_BYTES) throw new IOException("正文过大");
            if (!r.contentType.isEmpty() && !r.contentType.toLowerCase(Locale.ROOT).matches(".*(html|json|xml|text/plain).*"))
                throw new IOException("文档类型不受支持");
            return r;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("已中止");
        } catch (TimeoutException timeoutError) {
            throw new IOException("超时");
        } catch (ExecutionException failed) {
            throw new IOException(failed.getCause() instanceof SocketTimeoutException ? "超时" : "网络不可用");
        } finally {
            if (!f.isDone()) f.cancel(true);
        }
    }

    /** 仅放行公开的 http/https 外链，严禁 javascript:/file:/intent:/内网地址。 */
    public static boolean isSafeWebUrl(String url) {
        if (url == null || url.trim().isEmpty()) return false;
        try {
            URI u = URI.create(url.trim());
            String scheme = safe(u.getScheme()).toLowerCase(Locale.ROOT);
            if (!"https".equals(scheme) && !"http".equals(scheme)) return false;
            String h = safe(u.getHost()).toLowerCase(Locale.ROOT);
            int port = u.getPort();
            boolean okPort = port == -1 || ("https".equals(scheme) && port == 443) || ("http".equals(scheme) && port == 80);
            return u.getUserInfo() == null
                    && okPort
                    && h.contains(".")
                    && !h.endsWith(".local")
                    && !h.endsWith(".localhost")
                    && !h.matches("[0-9.]+");
        } catch (IllegalArgumentException invalid) {
            return false;
        }
    }

    /** 提取规范化域名（去掉 www. 前缀），供来源卡片徽章展示。 */
    public static String extractDomain(String url) {
        if (url == null || url.trim().isEmpty()) return "";
        try {
            URI u = URI.create(url.trim());
            String host = safe(u.getHost()).toLowerCase(Locale.ROOT);
            if (host.startsWith("www.") && host.length() > 4) {
                host = host.substring(4);
            }
            return host;
        } catch (IllegalArgumentException ignored) {
            return "";
        }
    }

    private static boolean publicUrl(String url) {
        try {
            URI u = URI.create(url);
            String h = safe(u.getHost()).toLowerCase(Locale.ROOT);
            return "https".equalsIgnoreCase(u.getScheme()) && u.getUserInfo() == null
                    && (u.getPort() == -1 || u.getPort() == 443) && h.contains(".")
                    && !h.endsWith(".local") && !h.endsWith(".localhost") && !h.matches("[0-9.]+");
        } catch (IllegalArgumentException invalid) { return false; }
    }

    private static HttpReply getPublicPage(String address, Map<String, String> headers, int timeout) throws IOException {
        long end = deadline(timeout);
        for (int redirects = 0; redirects <= 3; redirects++) {
            if (!publicUrl(address)) throw new IOException();
            URL url = new URL(address);
            for (InetAddress ip : InetAddress.getAllByName(url.getHost())) {
                byte[] b = ip.getAddress();
                if (ip.isSiteLocalAddress() || ip.isLoopbackAddress() || ip.isLinkLocalAddress()
                        || ip.isMulticastAddress() || ip.isAnyLocalAddress()
                        || b.length == 16 && (b[0] & 254) == 252
                        || b.length == 4 && (b[0] == 0 || b[0] == 100 && (b[1] & 192) == 64))
                    throw new IOException();
            }
            if (remaining(end) == 0 || Thread.currentThread().isInterrupted()) throw new SocketTimeoutException();
            HttpURLConnection c = (HttpURLConnection) url.openConnection();
            c.setInstanceFollowRedirects(false);
            c.setUseCaches(false);
            c.setConnectTimeout(Math.max(1, remaining(end)));
            c.setReadTimeout(Math.max(1, remaining(end)));
            for (Map.Entry<String,String> h : headers.entrySet()) c.setRequestProperty(h.getKey(), h.getValue());
            c.setRequestProperty("Accept-Encoding", "identity");
            try {
                int code = c.getResponseCode();
                if (code >= 300 && code < 400 && c.getHeaderField("Location") != null) {
                    address = new URL(url, c.getHeaderField("Location")).toExternalForm();
                    continue;
                }
                String type = safe(c.getContentType());
                if (code < 200 || code >= 300) return new HttpReply(code, address, type, "");
                Matcher charset = Pattern.compile("(?i)charset\\s*=\\s*[\"']?([\\w.-]+)").matcher(type);
                Charset cs = StandardCharsets.UTF_8;
                if (charset.find() && Charset.isSupported(charset.group(1))) cs = Charset.forName(charset.group(1));
                try (InputStream in = c.getInputStream()) {
                    ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                    byte[] buf = new byte[8192];
                    while (bytes.size() < MAX_WEB_BYTES) {
                        if (remaining(end) == 0 || Thread.currentThread().isInterrupted()) throw new SocketTimeoutException();
                        int n = in.read(buf, 0, Math.min(buf.length, MAX_WEB_BYTES - bytes.size()));
                        if (n < 0) break;
                        bytes.write(buf, 0, n);
                    }
                    return new HttpReply(code, address, type, new String(bytes.toByteArray(), cs));
                }
            } finally { c.disconnect(); }
        }
        throw new IOException();
    }

    private static String tag(String html, String name) {
        Matcher m = Pattern.compile("(?is)<" + name + "\\b[^>]*>(.*?)</" + name + "\\s*>").matcher(html);
        return m.find() ? m.group(1).replace("<![CDATA[", "").replace("]]>", "") : "";
    }

    private static final Pattern ENTITY = Pattern.compile("&#(?:[xX]([0-9a-fA-F]{1,6})|(\\d{1,7}));");
    private static String entities(String raw) {
        Matcher m = ENTITY.matcher(raw);
        StringBuffer out = new StringBuffer();
        while (m.find()) {
            int n = m.group(1) != null ? Integer.parseInt(m.group(1), 16) : Integer.parseInt(m.group(2));
            String value = Character.isValidCodePoint(n) && !(n >= 0xd800 && n <= 0xdfff)
                    ? new String(Character.toChars(n)) : "";
            m.appendReplacement(out, Matcher.quoteReplacement(value));
        }
        return m.appendTail(out).toString().replace("&nbsp;", " ").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&apos;", "'").replace("&hellip;", "…")
                .replace("&mdash;", "—").replace("&ndash;", "–").replace("&amp;", "&");
    }

    private static String cleanHtml(String raw) {
        String text = raw.replaceAll("(?s)<!--.*?(?:-->|$)", " ")
                .replaceAll("(?is)<(script|style|noscript|head|nav|footer|header|aside|form|svg|template)\\b[^>]*>.*?(?:</\\1\\s*>|$)", " ")
                .replaceAll("(?s)<[^>]{1,4096}>", " ");
        return entities(text).replaceAll("[\\s\\u00a0\\u3000]+", " ").trim();
    }

    /** 纯静态检索结果 HTML/RSS/JSON 解析入口，便于单测验证 Bing/搜狗/百度/DuckDuckGo 解析与非法链接过滤。 */
    static List<WebDigestItem> parseSearchResults(String html, String source, int limit) {
        Map<String, WebDigestItem> hits = new LinkedHashMap<>();
        if (html != null && !html.isEmpty() && limit > 0) {
            collectHits(html, safe(source), hits, limit);
        }
        return new ArrayList<>(hits.values());
    }

    private static void collectHits(String html, String source, Map<String, WebDigestItem> hits, int limit) {
        JSONObject json = parseJsonQuiet(html);
        if (json != null) {
            JSONArray rows = json.optJSONArray("items");
            if (rows == null) rows = json.optJSONArray("results");
            for (int i = 0; rows != null && i < rows.length() && hits.size() < limit; i++) {
                JSONObject row = rows.optJSONObject(i);
                if (row != null) addHit(hits, row.optString("title"), row.optString("url"),
                        row.optString("excerpt", row.optString("snippet")), row.optString("source", source));
            }
            return;
        }
        // 1. RSS (<item>) — Bing 中文/国际 RSS
        Matcher rss = Pattern.compile("(?is)<item\\b[^>]*>(.*?)</item>").matcher(html);
        while (hits.size() < limit && rss.find()) {
            String item = rss.group(1);
            addHit(hits, tag(item, "title"), tag(item, "link"), tag(item, "description"), source);
        }
        // 2. Bing 中文网页 HTML (<li class="b_algo">)
        if (hits.size() < limit && html.contains("b_algo")) {
            collectBingHtmlHits(html, source, hits, limit);
        }
        // 3. 百度移动结果 HTML (class="c-result" / data-log mu)
        if (hits.size() < limit && (html.contains("c-result") || html.contains("data-log"))) {
            collectBaiduMobileHits(html, source, hits, limit);
        }
        // 4. 搜狗搜索结果 HTML (vrwrap / rb / results)
        if (hits.size() < limit && (html.contains("vrwrap") || html.contains("sogou"))) {
            collectSogouHits(html, source, hits, limit);
        }
        // 5. DuckDuckGo HTML (result__a / result-link)
        Matcher anchor = Pattern.compile("(?is)<a\\b([^>]{1,4096})>(.*?)</a>").matcher(html);
        Pattern href = Pattern.compile("(?i)href\\s*=\\s*[\"']([^\"']+)[\"']");
        while (hits.size() < limit && anchor.find()) {
            String attrs = anchor.group(1);
            if (!attrs.contains("result__a") && !attrs.contains("result-link")) continue;
            Matcher link = href.matcher(attrs);
            if (!link.find()) continue;
            String url = entities(link.group(1));
            Matcher redirect = Pattern.compile("[?&]uddg=([^&]+)").matcher(url);
            if (redirect.find()) {
                try { url = URLDecoder.decode(redirect.group(1), "UTF-8"); }
                catch (Exception malformed) { continue; }
            }
            String tail = html.substring(anchor.end(), Math.min(html.length(), anchor.end() + 2200));
            Matcher snippet = Pattern.compile("(?is)result__snippet[^>]*>(.*?)</(?:a|div)>").matcher(tail);
            addHit(hits, anchor.group(2), url, snippet.find() ? snippet.group(1) : "", source);
        }
    }

    private static void collectBingHtmlHits(
            String html, String source, Map<String, WebDigestItem> hits, int limit) {
        Matcher block = Pattern.compile("(?is)<li\\b[^>]*class\\s*=\\s*[\"'][^\"']*b_algo[^\"']*[\"'][^>]*>(.*?)</li>")
                .matcher(html);
        Pattern h2Link = Pattern.compile("(?is)<h2\\b[^>]*>.*?<a\\b[^>]*href\\s*=\\s*[\"']([^\"']+)[\"'][^>]*>(.*?)</a>.*?</h2>");
        Pattern snippetP = Pattern.compile("(?is)<p\\b[^>]*>(.*?)</p>");
        while (hits.size() < limit && block.find()) {
            String item = block.group(1);
            Matcher mLink = h2Link.matcher(item);
            if (!mLink.find()) continue;
            String rawUrl = unwrapBingRedirectUrl(entities(mLink.group(1)));
            String title = mLink.group(2);
            Matcher mSnip = snippetP.matcher(item);
            String snippet = mSnip.find() ? mSnip.group(1) : "";
            addHit(hits, title, rawUrl, snippet, source);
        }
    }

    static String unwrapBingRedirectUrl(String rawUrl) {
        String u = safe(rawUrl);
        Matcher m = Pattern.compile("[?&]u=a1([A-Za-z0-9_-]+)").matcher(u);
        if (m.find()) {
            try {
                byte[] decoded = Base64.getUrlDecoder().decode(m.group(1));
                String target = new String(decoded, StandardCharsets.UTF_8).trim();
                if (target.startsWith("https://")) {
                    return target;
                }
            } catch (IllegalArgumentException ignored) {}
        }
        return u;
    }

    private static void collectBaiduMobileHits(
            String html, String source, Map<String, WebDigestItem> hits, int limit) {
        Matcher block = Pattern.compile("(?is)<div\\b([^>]*class\\s*=\\s*[\"'][^\"']*c-result[^\"']*[\"'][^>]*)>(.*?)(?=<div\\b[^>]*class\\s*=\\s*[\"'][^\"']*c-result|$)")
                .matcher(html);
        Pattern muPat = Pattern.compile("[\"']mu[\"']\\s*:\\s*[\"'](https?://[^\"']+)[\"']");
        Pattern titlePat = Pattern.compile("(?is)<(?:h3|span|div)\\b[^>]*class\\s*=\\s*[\"'][^\"']*c-title[^\"']*[\"'][^>]*>(.*?)</(?:h3|span|div)>");
        Pattern h3Fallback = Pattern.compile("(?is)<h3\\b[^>]*>(.*?)</h3>");
        Pattern absPat = Pattern.compile("(?is)<(?:p|div|span)\\b[^>]*class\\s*=\\s*[\"'][^\"']*(?:c-abstract|c-line-clamp|c-gap-top-small)[^\"']*[\"'][^>]*>(.*?)</(?:p|div|span)>");
        while (hits.size() < limit && block.find()) {
            String attrs = entities(block.group(1));
            String body = block.group(2);
            Matcher mu = muPat.matcher(attrs);
            if (!mu.find()) {
                mu = muPat.matcher(entities(body));
                if (!mu.find()) continue;
            }
            String url = mu.group(1).replace("\\/", "/");
            Matcher mt = titlePat.matcher(body);
            String title = mt.find() ? mt.group(1) : "";
            if (title.isEmpty()) {
                Matcher mh = h3Fallback.matcher(body);
                if (mh.find()) title = mh.group(1);
            }
            Matcher ma = absPat.matcher(body);
            String snippet = ma.find() ? ma.group(1) : "";
            addHit(hits, title, url, snippet, source);
        }
    }

    private static void collectSogouHits(
            String html, String source, Map<String, WebDigestItem> hits, int limit) {
        Matcher block = Pattern.compile("(?is)<div\\b[^>]*class\\s*=\\s*[\"'][^\"']*(?:vrwrap|rb|vrResult)[^\"']*[\"'][^>]*>(.*?)(?=<div\\b[^>]*class\\s*=\\s*[\"'][^\"']*(?:vrwrap|rb|vrResult)|$)")
                .matcher(html);
        Pattern dataUrl = Pattern.compile("(?i)(?:data-url|href)\\s*=\\s*[\"'](https://[^\"']+)[\"']");
        Pattern titlePat = Pattern.compile("(?is)<(?:h3|a)\\b[^>]*>(.*?)</(?:h3|a)>");
        Pattern snipPat = Pattern.compile("(?is)<(?:p|div)\\b[^>]*class\\s*=\\s*[\"'][^\"']*(?:str-text|space-txt|text-layout|ft)[^\"']*[\"'][^>]*>(.*?)</(?:p|div)>");
        while (hits.size() < limit && block.find()) {
            String body = block.group(1);
            Matcher mu = dataUrl.matcher(body);
            String pickedUrl = "";
            while (mu.find()) {
                String cand = entities(mu.group(1));
                if (!cand.contains("sogou.com/web/") && !cand.contains("sogou.com/link")) {
                    pickedUrl = cand;
                    break;
                }
            }
            if (pickedUrl.isEmpty()) continue;
            Matcher mt = titlePat.matcher(body);
            String title = mt.find() ? mt.group(1) : "";
            Matcher ms = snipPat.matcher(body);
            String snippet = ms.find() ? ms.group(1) : "";
            addHit(hits, title, pickedUrl, snippet, source);
        }
    }

    private static void addHit(Map<String, WebDigestItem> hits, String title, String link, String excerpt, String source) {
        String url = entities(safe(link)).split("#", 2)[0];
        if (publicUrl(url)) hits.putIfAbsent(url, new WebDigestItem(cleanHtml(title), url,
                clip(cleanHtml(excerpt), 400), source));
    }

    static String clip(String text, int max) {
        if (text.length() <= max) return text;
        if (max <= 0) return "";
        return text.substring(0, Character.isHighSurrogate(text.charAt(max - 1)) ? max - 1 : max);
    }

    /**
     * Tool 2: Pure local document reading and digest for PDF / TXT / Markdown / CSV / JSON files.
     */
    public static DocumentReadResult readLocalDocument(File file, int maxChars) {
        return readLocalDocument(null, file, maxChars);
    }

    /** Call on a worker, with the application context when using the bundled OCR engine. */
    public static DocumentReadResult readLocalDocument(Context context, File file, int maxChars) {
        if (file == null) {
            return new DocumentReadResult(false, "", "", "unknown", 0L, 0, false, "", "未指定本地文件");
        }
        String fileName = safe(file.getName());
        String filePath = safe(file.getPath());
        String format = detectDocumentFormat(fileName);

        if (!file.exists()) {
            return new DocumentReadResult(false, fileName, filePath, format, 0L, 0, false, "", "本地文件不存在");
        }
        if (!file.isFile()) {
            return new DocumentReadResult(false, fileName, filePath, format, 0L, 0, false, "", "目标路径不是普通文件");
        }
        if (!file.canRead()) {
            return new DocumentReadResult(false, fileName, filePath, format, file.length(), 0, false, "", "没有读取该文件的权限");
        }

        long sizeBytes = file.length();
        int charBudget = clamp(maxChars <= 0 ? DEFAULT_DOC_MAX_CHARS : maxChars, 1, MAX_DOC_CHARS);

        if ("pdf".equals(format)) {
            if (sizeBytes > MAX_PDF_FILE_BYTES) {
                return new DocumentReadResult(
                        false, fileName, filePath, format, sizeBytes, 0, false, "",
                        "PDF 文件超过 25MB 上限，请先拆分或压缩后再读取"
                );
            }
            return readPdf(context, file, charBudget);
        }

        if (!isSupportedPlainTextFormat(format)) {
            return new DocumentReadResult(
                    false, fileName, filePath, format, sizeBytes, 0, false, "",
                    "暂不支持该本地文档格式：" + format
            );
        }

        if (sizeBytes > MAX_TEXT_FILE_BYTES) {
            return new DocumentReadResult(
                    false, fileName, filePath, format, sizeBytes, 0, false, "",
                    "文本文件超过 10MB 体积护栏，请先截取片段后再读取"
            );
        }

        try {
            return readEncodedText(file, format, sizeBytes, charBudget);
        } catch (IOException | IllegalArgumentException e) {
            return new DocumentReadResult(false, fileName, filePath, format, sizeBytes, 0, false, "",
                    e instanceof CharacterCodingException ? "文件编码不完整或无法识别" : "文档读取失败，请检查大小、编码或文件是否正在变化");
        }
    }

    /** Execute off the UI thread. A retry after an uncertain write is always a receipt lookup. */
    public static CompletableFuture<DelegateResult> delegateAsync(DelegateRequest request,
                                                                  DesktopTransportPort port, Executor worker) {
        return CompletableFuture.supplyAsync(() -> delegateToDesktopSession(request, port), worker);
    }

    public static DelegateResult delegateToDesktopSession(DelegateRequest req, DesktopTransportPort transport) {
        return delegate(req, transport, false);
    }

    public static DelegateResult lookupDelegateReceipt(DelegateRequest req, DesktopTransportPort transport) {
        return delegate(req, transport, true);
    }

    private static DelegateResult failed(DelegateRequest req, String status, String reason) {
        return new DelegateResult(false, req == null ? "" : req.idempotencyKey, req == null ? "" : req.idempotencyKey,
                req == null ? "" : req.targetHostId, req == null ? "" : req.targetSessionId,
                status, HarnessV2Contracts.LiveState.WAITING, "", reason);
    }

    private static DelegateResult historyResult(DelegateResult prior, boolean lookupFailed) {
        String reason = prior.failureReason;
        if (lookupFailed) {
            String before = prior.readConfirmed ? "上次已签收" : "accepted".equals(prior.status) ? "上次已受理"
                    : "queued".equals(prior.status) ? "上次已排队" : "仅保留上次核实的状态";
            reason = before + "，本次查询未更新。请按原编号只读查回执，不要重发。";
        }
        return new DelegateResult(prior.ok && !lookupFailed, prior.requestId, prior.idempotencyKey, prior.targetHostId,
                prior.targetSessionId, prior.status, prior.liveState, prior.replyPreview, reason,
                prior.deliveryId, prior.readConfirmed, false, lookupFailed || prior.receiptRefreshFailed, prior.lastVerifiedAtMs);
    }

    /** Only restore previously verified facts, never text, attachment paths or credentials. */
    private static DelegateResult recorded(DelegateRequest req, JSONObject row) {
        String status = row.optString("status", "");
        if (phase(status) == 0 || row.optString("requestId", "").isEmpty()) return null;
        boolean ok = !"failed".equals(status) && !"rejected".equals(status) && !"cancelled".equals(status);
        HarnessV2Contracts.LiveState live = HarnessV2Contracts.LiveState.fromWire(row.optString("liveState", "waiting"));
        return new DelegateResult(ok, row.optString("requestId"), req.idempotencyKey, req.targetHostId,
                req.targetSessionId, status, live, "", "", row.optString("deliveryId", ""),
                row.optBoolean("readConfirmed"), false, false, row.optLong("lastVerifiedAtMs", 0L));
    }

    private static DelegateResult delegate(DelegateRequest req, DesktopTransportPort port, boolean lookupOnly) {
        if (req == null || req.instruction.isEmpty()) return failed(req, "failed", "请说明要交给电脑处理的内容");
        if (port == null) return failed(req, "offline", "电脑端通道未连接");
        RemoteCodexChat.Target target = new RemoteCodexChat.Target(req.targetHostId, req.targetSessionId, req.workspaceDir, "");
        if (!target.ready() || !target.session.matches("[a-zA-Z0-9._:@-]{1,120}"))
            return failed(req, "failed", "请先明确选择原软件和原会话");
        if (req.attachmentUris.size() > ConversationMaterials.FILES)
            return failed(req, "failed", "附件超限，一次最多 8 份，请减少附件。未投递任务。");
        if (!req.idempotencyKey.matches("[A-Za-z0-9._:@-]{1,80}")
                || req.instruction.indexOf('\0') >= 0 || req.instruction.length() > 12000)
            return failed(req, "failed", "请检查请求编号、正文长度和附件数量");
        UtilityState state = port.state();
        String key = state.key("turn", req.idempotencyKey);
        synchronized (ACTIVE_KEYS) {
            if (!ACTIVE_KEYS.add(key)) return failed(req, "pending", "原请求处理中，请按原编号查收");
        }
        try {
            return exchange(req, target, port, state, key, lookupOnly);
        } finally {
            synchronized (ACTIVE_KEYS) { ACTIVE_KEYS.remove(key); }
        }
    }

    private static DelegateResult exchange(DelegateRequest req, RemoteCodexChat.Target target,
                                            DesktopTransportPort port, UtilityState state, String key, boolean lookupOnly) {
        // Original chat understands attachment binding and scoped receipts. A version lock or citation
        // needs the v2 endpoint. Never retry a v2 rejection through a route which ignores those fields.
        boolean chat = port.originalChat() && req.refVersionId.isEmpty() && req.refMessageId.isEmpty();
        String digest = RemoteTurnStore.hash(new JSONArray().put(target.key()).put(req.instruction)
                .put(req.refMessageId).put(req.refVersionId).put(new JSONArray(req.attachmentUris)).put(chat).toString());
        long end = deadline(clamp(req.timeoutMs, 1, 120000));
        boolean dispatched = false;
        boolean refreshing = false;
        boolean persisting = false;
        DelegateResult accepted = null;
        try {
            String raw = state.values.read(key);
            JSONObject row = raw.isEmpty() ? new JSONObject() : new JSONObject(raw);
            if (!raw.isEmpty() && !digest.equals(row.opt("digest")))
                return failed(req, "conflict", "原编号已绑定其他内容、版本或会话，未发送");
            dispatched = Boolean.TRUE.equals(row.opt("dispatched"));
            if (!raw.isEmpty() && !(row.opt("dispatched") instanceof Boolean)) return failed(req, "unknown", "原记录不完整，请核对原会话");
            if (lookupOnly && !dispatched) return failed(req, "missing", "未找到原投递记录，未发起新任务");
            if (dispatched) {
                synchronized (state) { accepted = state.recent.get(key); }
                if (!lookupOnly && accepted != null && (terminal(accepted.status) || !req.waitForReply))
                    return historyResult(accepted, false);
                if (accepted == null) accepted = recorded(req, row);
                refreshing = true;
            }
            String scope = chat && !"codex".equals(target.hostId) ? port.receiptScope(!raw.isEmpty()) : "";
            if (!raw.isEmpty() && !RemoteTurnStore.hash(scope).equals(row.opt("scopeHash"))) {
                if (accepted != null) return historyResult(accepted, true);
                return failed(req, "unknown", "查收标记已改变，请核对原配对和会话");
            }
            if (!dispatched) {
                JSONObject body;
                if (chat) {
                    body = RemoteCodexChat.body(target, RemoteCodexChat.Receipt.pending(req.idempotencyKey, ""),
                            req.attachmentUris.isEmpty() ? req.instruction : ConversationMaterials.DEFAULT_TEXT, scope);
                    body.put("text", req.instruction);
                } else {
                    body = req.toJson();
                    body.remove("attachmentUris");
                    body.put("requestId", req.idempotencyKey).put("strictVersionBinding", !req.refVersionId.isEmpty());
                }
                row.put("digest", digest).put("dispatched", false).put("scopeHash", RemoteTurnStore.hash(scope));
                if (!req.attachmentUris.isEmpty()) {
                    uploadSelected(req, target, port, state, row, key, scope, body, end);
                }
                int timeout = requireTime(end);
                row.put("dispatched", true).put("requestId", req.idempotencyKey);
                state.save(key, row.toString());
                dispatched = true;
                TransportReply response = port.postJson(chat ? RemoteCodexChat.CHAT : HarnessV2Contracts.ROUTE_MOBILE_DELEGATE,
                        body, timeout);
                if (response != null && !response.ok && response.statusCode >= 400 && response.statusCode < 500) {
                    String detail = response.statusCode == 404 && !chat ? "电脑端尚未支持此版本的委派或版本锁，未改用旧接口"
                            : "电脑未确认本次委派（HTTP " + response.statusCode + "），请核对原编号";
                    return failed(req, "rejected", detail);
                }
                accepted = parseReceipt(req, target, chat, row, response, false);
                persisting = true;
                persistReceipt(state, key, row, accepted);
                persisting = false;
            }
            int polls = 0;
            while ((dispatched && accepted == null || refreshing && polls == 0 || req.waitForReply
                    && accepted != null && !terminal(accepted.status)) && remaining(end) > 0) {
                if (polls > 0) {
                    int delay = Math.min(1600, 200 << Math.min(3, polls - 1));
                    if (remaining(end) <= delay) break;
                    Thread.sleep(delay);
                }
                polls++;
                refreshing = true;
                String requestId = row.getString("requestId"), deliveryId = row.optString("deliveryId", "");
                TransportReply result;
                if (chat) {
                    JSONObject receipt = RemoteCodexChat.body(target, RemoteCodexChat.Receipt.pending(requestId, deliveryId),
                            null, scope);
                    result = port.postJson(RemoteCodexChat.CHAT, receipt, requireTime(end));
                } else {
                    Map<String, String> params = new LinkedHashMap<>();
                    params.put("protocol", HarnessV2Contracts.PROTOCOL);
                    params.put("action", "receipt");
                    params.put("requestId", requestId);
                    params.put("idempotencyKey", req.idempotencyKey);
                    params.put("targetHostId", target.hostId);
                    params.put("targetSessionId", target.session);
                    params.put("workspaceDir", target.workspace);
                    if (!deliveryId.isEmpty()) params.put("deliveryId", deliveryId);
                    if (!req.refVersionId.isEmpty()) params.put("refVersionId", req.refVersionId);
                    result = port.getJson(HarnessV2Contracts.ROUTE_MOBILE_DELEGATE, params, requireTime(end));
                }
                DelegateResult next = parseReceipt(req, target, chat, row, result, true);
                if (accepted != null && (phase(next.status) < phase(accepted.status)
                        || accepted.readConfirmed && !next.readConfirmed)) throw new IOException();
                accepted = next;
                persisting = true;
                persistReceipt(state, key, row, accepted);
                persisting = false;
                refreshing = false;
                if (!req.waitForReply || terminal(accepted.status)) break;
            }
            if (accepted != null) return refreshing ? historyResult(accepted, true) : accepted;
        } catch (Exception bad) {
            if (bad instanceof InterruptedException) Thread.currentThread().interrupt();
            if (accepted != null) {
                if (persisting) return new DelegateResult(false, accepted.requestId, accepted.idempotencyKey,
                        accepted.targetHostId, accepted.targetSessionId, accepted.status, accepted.liveState,
                        accepted.replyPreview, "回执已核实，手机未能保存。请按原编号只读核对，勿重发。",
                        accepted.deliveryId, accepted.readConfirmed, true, false, accepted.lastVerifiedAtMs);
                DelegateResult stale = historyResult(accepted, true);
                state.remember(key, stale);
                return stale;
            }
            if (!dispatched && bad instanceof AttachmentFailure)
                return failed(req, "failed", bad.getMessage());
            if (!dispatched) return failed(req, "failed", "请检查本机记录和原会话，未投递任务。");
        }
        if (refreshing) return new DelegateResult(false, req.idempotencyKey, req.idempotencyKey,
                req.targetHostId, req.targetSessionId, "unknown", HarnessV2Contracts.LiveState.WAITING, "",
                "本次查询未更新，请按原编号只读查回执，不要重发。", "", false, false, true, 0L);
        return failed(req, "unknown", "投递结果待核实，请按原编号查回执，不要重新投递");
    }

    private static int phase(String status) {
        switch (status) {
            case "queued": return 1;
            case "accepted": return 2;
            case "delivered": return 3;
            case "acknowledged": return 4;
            case "working": case "in_progress": case "running": return 5;
            case "failed": case "rejected": case "cancelled": case "done": return 6;
            case "completed": case "replied": return 7;
            default: return 0;
        }
    }
    private static boolean terminal(String status) { return phase(status) >= 6; }
    private static int requireTime(long end) throws SocketTimeoutException {
        int time = remaining(end);
        if (time <= 0 || Thread.currentThread().isInterrupted()) throw new SocketTimeoutException();
        return time;
    }

    private static void persistReceipt(UtilityState state, String key, JSONObject row, DelegateResult result) throws JSONException {
        row.put("requestId", result.requestId).put("deliveryId", result.deliveryId)
                .put("status", result.status).put("readConfirmed", result.readConfirmed)
                .put("liveState", result.liveState.wire).put("lastVerifiedAtMs", result.lastVerifiedAtMs);
        state.save(key, row.toString());
        state.remember(key, result);
    }

    private static JSONObject unpack(TransportReply response, String nested) throws IOException {
        if (response == null || !response.ok || response.statusCode < 200 || response.statusCode >= 300) throw new IOException();
        JSONObject body = response.json != null ? response.json : parseJsonQuiet(response.rawBody);
        Map<String, Object> binding = new LinkedHashMap<>();
        for (int depth = 0; depth < 5 && body != null; depth++) {
            if (body.has("ok") && !Boolean.TRUE.equals(body.opt("ok"))) throw new IOException();
            for (String field : Arrays.asList("requestId", "idempotencyKey", "deliveryId", "targetSessionId",
                    "targetHostId", "sessionId", "hostId", "conversationId", "workspaceDir", "roomId",
                    "sinceMessageId", "refMessageId", "refVersionId", "uploadId")) {
                if (!body.has(field)) continue;
                Object value = body.opt(field);
                if (!(value instanceof String) || binding.containsKey(field) && !value.equals(binding.get(field)))
                    throw new IOException("返回的对象与原请求不符");
                binding.put(field, value);
            }
            JSONObject inner = body.optJSONObject(nested);
            if (inner == null) inner = body.optJSONObject("data");
            if (inner == null) {
                // Validate envelope identifiers as well as leaf identifiers. Do not invent a missing
                // receipt ID or signature from the surrounding request envelope.
                for (Map.Entry<String, Object> entry : binding.entrySet()) {
                    if (body.has(entry.getKey())) continue;
                    if ("requestId".equals(entry.getKey()) || "deliveryId".equals(entry.getKey())) throw new IOException();
                    putQuiet(body, entry.getKey(), entry.getValue());
                }
                return body;
            }
            body = inner;
        }
        throw new IOException();
    }

    private static void sameIfPresent(JSONObject data, String key, String expected) throws IOException {
        if (data.has(key) && !expected.equals(data.opt(key))) throw new IOException();
    }

    private static DelegateResult parseReceipt(DelegateRequest req, RemoteCodexChat.Target target, boolean chat,
                                               JSONObject row, TransportReply response, boolean polling) throws IOException {
        JSONObject data = unpack(response, "receipt");
        sameIfPresent(data, "targetHostId", target.hostId);
        sameIfPresent(data, "targetSessionId", target.session);
        sameIfPresent(data, "hostId", target.hostId);
        sameIfPresent(data, "sessionId", target.session);
        sameIfPresent(data, "conversationId", target.session);
        sameIfPresent(data, "workspaceDir", target.workspace);
        sameIfPresent(data, "idempotencyKey", req.idempotencyKey);
        sameIfPresent(data, "refMessageId", req.refMessageId);
        sameIfPresent(data, "refVersionId", req.refVersionId);
        String request = safe(data.optString("requestId", ""));
        String delivery = safe(data.optString("deliveryId", row.optString("deliveryId", "")));
        if (!(data.opt("requestId") instanceof String) || request.isEmpty()
                || polling && !request.equals(row.optString("requestId"))
                || !row.optString("deliveryId", "").isEmpty() && !delivery.equals(row.optString("deliveryId")))
            throw new IOException();
        String status, preview;
        boolean signed = Boolean.TRUE.equals(data.opt("readConfirmed"));
        if (chat) {
            RemoteCodexChat.Receipt route = RemoteCodexChat.Receipt.pending(req.idempotencyKey, row.optString("deliveryId", ""));
            RemoteCodexChat.Receipt r = RemoteCodexChat.read(target, route, data);
            if (!RemoteCodexChat.proof(target, route, data, r)) throw new IOException();
            status = r.state;
            preview = r.reply;
        } else {
            status = safe(data.optString("status", data.optString("state", "")));
            preview = data.optString("replyPreview", data.optString("reply", data.optString("text", "")));
            if (phase(status) == 0 && !"pending".equals(status)) throw new IOException();
            if (data.optBoolean("partial") && terminal(status)) status = "working";
        }
        if (!req.attachmentUris.isEmpty() && !row.optBoolean("attachmentsVerified", false)) {
            if (!row.optString("uploadId").equals(data.opt("uploadId")) || !Boolean.TRUE.equals(data.opt("attachmentsAccepted"))
                    || data.optInt("acceptedAttachmentCount", -1) != req.attachmentUris.size()
                    || delivery.isEmpty() || !req.idempotencyKey.equals(request)) throw new IOException();
            putQuiet(row, "attachmentsVerified", true);
        }
        if (phase(status) < phase(row.optString("status")) || row.optBoolean("readConfirmed") && !signed) throw new IOException();
        boolean ok = !"failed".equals(status) && !"rejected".equals(status) && !"cancelled".equals(status);
        HarnessV2Contracts.LiveState live = !ok ? HarnessV2Contracts.LiveState.OFFLINE
                : terminal(status) ? HarnessV2Contracts.LiveState.REPLIED
                : phase(status) >= 5 || "working".equals(data.optString("liveState")) ? HarnessV2Contracts.LiveState.WORKING
                : HarnessV2Contracts.LiveState.WAITING;
        return new DelegateResult(ok, request, req.idempotencyKey, target.hostId, target.session, status, live,
                clip(preview, 4000), ok ? "" : "电脑未完成该请求", delivery, signed);
    }

    /** Only fixed, path-free phrases cross the attachment boundary, never a provider's exception text. */
    private static final class AttachmentFailure extends IOException {
        AttachmentFailure(String message) { super(message + "。未投递任务。"); }
    }

    private static void uploadSelected(DelegateRequest req, RemoteCodexChat.Target target, DesktopTransportPort port,
                                       UtilityState state, JSONObject row, String key, String scope,
                                       JSONObject body, long end) throws Exception {
        ConversationMaterials.Draft draft = new ConversationMaterials.Draft();
        String stage = "附件尚未复制，请在手机重新选择文件并确认读取权限";
        try {
            JSONArray manifest = new JSONArray();
            for (String uri : req.attachmentUris) {
                stage = "附件尚未复制，请在手机重新选择文件并确认读取权限";
                if (safe(uri).isEmpty()) throw new AttachmentFailure("没有选定附件，请在手机选择要发送的文件");
                requireTime(end);
                ConversationMaterials.Item item = port.copySelected(uri, ConversationMaterials.TOTAL - draft.bytes());
                if (item == null) throw new AttachmentFailure(stage);
                draft.add(Collections.singletonList(item));
                stage = "附件副本未通过核对，请移除后重新选择文件";
                item.verify();
                manifest.put(item.metadata(manifest.length()));
            }
            String hash = RemoteTurnStore.hash(manifest.toString());
            if (row.has("manifest") && !hash.equals(row.opt("manifest")))
                throw new AttachmentFailure("附件与原批次不一致，请核对原文件和顺序");
            stage = "手机未能保存附件批次，请检查可用空间";
            String batch = row.optString("uploadId", UUID.randomUUID().toString());
            row.put("uploadId", batch).put("manifest", hash);
            state.save(key, row.toString());
            stage = "附件上传未核对，请检查连接并按原编号继续上传";
            int slot = 0;
            for (ConversationMaterials.Item item : draft.items()) {
                try (RandomAccessFile src = new RandomAccessFile(item.file, "r")) {
                    for (int offset = 0; offset < item.size;) {
                        int next = Math.min(item.size, offset + ConversationMaterials.CHUNK);
                        byte[] part = new byte[next - offset];
                        src.readFully(part);
                        JSONObject chunk = item.metadata(slot).put("action", "chunk")
                                .put("hostId", target.hostId).put("sessionId", target.session)
                                .put("workspaceDir", target.workspace).put("requestId", req.idempotencyKey)
                                .put("uploadId", batch).put("offset", offset)
                                .put("dataB64", Base64.getEncoder().encodeToString(part));
                        RemoteCodexChat.scoped(target, chunk, scope);
                        TransportReply response = port.postJson(ConversationMaterials.PATH, chunk, requireTime(end));
                        if (response != null && response.statusCode == 413)
                            throw new AttachmentFailure("电脑拒收超限附件，请缩小文件或拆分");
                        JSONObject ack = unpack(response, "chunk");
                        if (!Boolean.TRUE.equals(ack.opt("ok")) || !batch.equals(ack.opt("uploadId"))
                                || !item.sha256.equals(ack.opt("sha256")) || !Integer.valueOf(offset).equals(ack.opt("offset"))
                                || !Integer.valueOf(next).equals(ack.opt("nextOffset"))
                                || !Boolean.valueOf(next == item.size).equals(ack.opt("complete"))
                                || ack.has("slot") && !Integer.valueOf(slot).equals(ack.opt("slot"))) throw new IOException();
                        sameIfPresent(ack, "hostId", target.hostId);
                        sameIfPresent(ack, "sessionId", target.session);
                        sameIfPresent(ack, "workspaceDir", target.workspace);
                        sameIfPresent(ack, "requestId", req.idempotencyKey);
                        offset = next;
                    }
                }
                slot++;
            }
            body.put("uploadId", batch).put("attachments", manifest);
        } catch (AttachmentFailure specific) {
            throw specific;
        } catch (Exception bad) {
            if (bad instanceof InterruptedException) Thread.currentThread().interrupt();
            String reason = safe(bad.getMessage());
            if (bad instanceof IllegalStateException && reason.contains("最多")) {
                if (reason.contains("400000")) throw new AttachmentFailure("文本附件超限，请将每份文件缩小至 400000 字节以内");
                if (reason.contains("100000")) throw new AttachmentFailure("文本附件总量超限，请将内容缩短至合计 10 万字以内");
                if (reason.contains("8 MiB")) throw new AttachmentFailure("图片或 PDF 附件超限，请将单份文件缩小至 8 MiB 以内");
                throw new AttachmentFailure("附件总量超限，请减少文件或将合计体积缩小至 12 MiB 以内");
            }
            if (bad instanceof IllegalStateException && (reason.contains("扩展名") || reason.contains("UTF-8")))
                throw new AttachmentFailure("附件格式不受支持，请改用 PNG、JPEG、WebP、PDF 或 UTF-8 文本");
            throw new AttachmentFailure(stage);
        } finally { draft.clear(); }
    }

    private static final class BriefCache {
        final HarnessV2Contracts.CatchupBrief brief;
        final long expires = deadline(15000);
        BriefCache(HarnessV2Contracts.CatchupBrief brief) { this.brief = brief; }
    }

    public static HarnessV2Contracts.CatchupBrief fetchReturnCatchup(String roomId, String sinceMessageId,
                                                                     DesktopTransportPort transport) {
        return fetchReturnCatchup(roomId, sinceMessageId, transport, transport == null ? new UtilityState() : transport.state());
    }

    /** No room guessing and no network access for offline/cache-only intent, even with a live port. */
    public static HarnessV2Contracts.CatchupBrief fetchSuggestedCatchup(NaturalIntentBridge.IntentAnalysis intent,
                                                            DesktopTransportPort transport, UtilityState state) {
        if (intent == null || !TOOL_FETCH_RETURN_CATCHUP.equals(intent.suggestedToolName))
            return new HarnessV2Contracts.CatchupBrief("", "", "not_catchup", Collections.emptyList());
        if (intent.requiresRoomSelection || intent.suggestedRoomId.isEmpty())
            return new HarnessV2Contracts.CatchupBrief("", "", "room_required", Collections.emptyList());
        if (state == null && transport != null) state = transport.state();
        return fetchReturnCatchup(intent.suggestedRoomId, "", intent.useCachedMessagesOnly ? null : transport, state);
    }

    /** Pass the same state and a null transport for an explicitly local-only request. */
    public static HarnessV2Contracts.CatchupBrief fetchReturnCatchup(String roomId, String sinceMessageId,
                                                        DesktopTransportPort transport, UtilityState state) {
        String room = safe(roomId), since = safe(sinceMessageId);
        if (room.isEmpty() || state == null)
            return new HarnessV2Contracts.CatchupBrief(room, since, "offline", Collections.emptyList());
        if (since.isEmpty()) since = state.cursor(room);
        List<HarnessV2Contracts.DualSpeedMessage> snapshot;
        synchronized (state) {
            snapshot = state.history.get(room);
            BriefCache cached = state.briefs.get(room);
            if (transport != null && cached != null && remaining(cached.expires) > 0 && since.equals(cached.brief.sinceMessageId))
                return cached.brief;
        }
        if (transport != null) {
            Map<String, String> params = new LinkedHashMap<>();
            params.put("protocol", HarnessV2Contracts.PROTOCOL);
            params.put("roomId", room);
            params.put("useFlash", "false");
            if (!since.isEmpty()) params.put("sinceMessageId", since);
            try {
                JSONObject data = unpack(transport.getJson(HarnessV2Contracts.ROUTE_ROOM_CATCHUP, params,
                        DEFAULT_CATCHUP_TIMEOUT_MS), "catchup");
                sameIfPresent(data, "roomId", room);
                sameIfPresent(data, "sinceMessageId", since);
                if (data.optJSONArray("bullets") == null) throw new IOException();
                HarnessV2Contracts.CatchupBrief parsed = HarnessV2Contracts.CatchupBrief.fromJson(data);
                List<HarnessV2Contracts.CatchupBullet> lines = new ArrayList<>();
                for (HarnessV2Contracts.CatchupBullet b : parsed.bullets)
                    lines.add(new HarnessV2Contracts.CatchupBullet(b.kind, oneLine(b.text), b.targetMessageId,
                            b.targetVersionId, b.threadId));
                HarnessV2Contracts.CatchupBrief result = new HarnessV2Contracts.CatchupBrief(room, since, parsed.source, lines);
                synchronized (state) {
                    if (state.history.get(room) == snapshot) {
                        state.briefs.put(room, new BriefCache(result));
                        if (state.briefs.size() > 32) state.briefs.remove(state.briefs.keySet().iterator().next());
                    }
                }
                return result;
            } catch (IOException | RuntimeException unavailable) {
                // Never fetch unrelated room history, append a synthetic update, or advance the cursor.
            }
        }
        return localBrief(room, since, snapshot);
    }

    private static String oneLine(String raw) {
        String line = safe(raw).replaceAll("\\s+", " ");
        int end = 0;
        while (end < line.length() && "。！？!?".indexOf(line.charAt(end)) < 0) end++;
        if (end < line.length()) line = line.substring(0, end + 1);
        return line.codePointCount(0, line.length()) > 80 ? line.substring(0, line.offsetByCodePoints(0, 79)) + "…" : line;
    }

    // Keep the deterministic reader consistent with room-summary-route. A displayed label
    // is a reading aid, never permission to act or proof of a decision.
    private static final Pattern BRIEF_PLEASANTRY = Pattern.compile("^(?:好(?:的|呀|哒)?|那太好了|谢谢(?:大家)?|辛苦(?:大家|你们)?(?:啦|了)?|已?收到|明白(?:了)?|看到了|知道了|记下了|明天见|嗯+|ok|thanks?)$", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRIEF_SPECULATION = Pattern.compile("[?？]|建议|提议|如果|考虑|能否|要不要|是否|打算|可能|希望|拟定|还没决定|未决定|没决定|暂未决定|未定稿|尚未定稿|未批准|未同意|不取消|不撤回|不会取消|没改|尚未改|未改|讨论中|原话|转述|引用|[「“]|\\b(?:maybe|suggest|if)\\b", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRIEF_REVERSAL = Pattern.compile("撤回|撤销|取消|更正|作废|推翻|换成|改期|已改用|改为|改到|改在|改至|改成|改了|变更为|调到|调整为|reverted", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRIEF_CAUTION = Pattern.compile("暂不|先不|别再|先别|不要|不得|禁止|不能|不可|不行|不可以|不能用|不好用|不合适|不妥|不建议|不赞成|反对|否决|走不通|行不通|不可行|没用|不成立|不对劲|有问题|别改|不要改|先别改|不改|须等|尚未|未通过|没通过|未完成|未确认|待确认|待复核|待验收|不通过|未获|没获|没定|未定|另行通知|有误|暂停|延期|推迟|失败|无效|阻塞|受阻|卡住|无法|分歧|需要你确认|待你拍板|待复验|暂缓|还没回复|还没批准|不同意|还得|再问|blocked|failed", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRIEF_NEGATED_CHANGE = Pattern.compile(
            "(?:改[成用为到在至了]|换成|变更为|调[到整]为|决定|定在|定了|拍板)[^。！？!?]{0,18}(?:不行|不可以|不能用|不好用|不能|不可|不合适|不妥|不可行|走不通|行不通|没用|不同意|反对|否决|有问题|有误|失败|不通过)"
            + "|(?:别|不要|先别|暂不|不|没|未|无法|不能|不可)(?:改[成用为到在至]|换成|变更为|决定|定稿|采用|拍板)",
            Pattern.CASE_INSENSITIVE);
    private static final Pattern BRIEF_DECISION = Pattern.compile("已决定|决定(?:采用|改|选|取消|保留|暂停|今天|明天|今晚)|定在|定了|定的是|已定稿|确定采用|已拍板|确认由|以[^。！？]{1,32}为准|已签字|已经决定|decided", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRIEF_DELIVERED = Pattern.compile("已交付|已提交|已发布|交付完成|提交完成|发布完成|已生成|可供体验|新版已就绪|已整理好|已经整理好|已上传|附件|delivered", Pattern.CASE_INSENSITIVE);
    private static final Pattern BRIEF_BREAKS = Pattern.compile("(?<=[。！？!?])");
    private static final Pattern BRIEF_PUNCTUATION = Pattern.compile("[\\s，。！？!,.]+");
    private static final Pattern BRIEF_SPACES = Pattern.compile("\\s+");
    private static final Pattern BRIEF_JOIN = Pattern.compile("。\\s*(?=[^\\s”」』])");
    private static final Pattern BRIEF_MORE = Pattern.compile("[！？!?].");

    private static boolean courtesy(String body) {
        if (body.isEmpty() || body.length() > 32) return false;
        boolean found = false;
        for (String part : BRIEF_PUNCTUATION.split(body)) {
            if (part.isEmpty()) continue;
            if (!BRIEF_PLEASANTRY.matcher(part).matches()) return false;
            found = true;
        }
        return found;
    }

    static int briefRank(String body, boolean file) {
        if (!file && courtesy(body)) return -1;
        if (!file && (body.endsWith("?") || body.endsWith("？"))) return 4;
        boolean tentative = BRIEF_SPECULATION.matcher(body).find();
        // 否定改动/反对方案（如「改成新的不行」「别改成方案B」）绝不能被 BRIEF_REVERSAL 倒判为已拍板决策
        if (BRIEF_NEGATED_CHANGE.matcher(body).find()) return 1;
        if (!tentative && BRIEF_REVERSAL.matcher(body).find()) return 0;
        if (BRIEF_CAUTION.matcher(body).find()) return 1;
        if (file) return 2;
        if (tentative) return 4;
        if (BRIEF_DECISION.matcher(body).find()) return 0;
        return BRIEF_DELIVERED.matcher(body).find() ? 2 : 3;
    }

    private static String briefLine(String body) {
        String raw = BRIEF_SPACES.matcher(body).replaceAll(" ");
        if (raw.isEmpty()) return "";
        String compact = BRIEF_JOIN.matcher(raw).replaceAll("，");
        if (compact.codePointCount(0, compact.length()) <= 80 && !BRIEF_MORE.matcher(compact).find())
            return compact;
        String[] parts = BRIEF_BREAKS.split(raw);
        int selected = 0;
        for (int i = 1; i < parts.length; i++) {
            if (BRIEF_REVERSAL.matcher(parts[i]).find() || BRIEF_CAUTION.matcher(parts[i]).find()
                    || parts[i].endsWith("？") || parts[i].endsWith("?")) selected = i;
        }
        String line = (selected > 0 ? "…" : "") + parts[selected].trim();
        int length = line.codePointCount(0, line.length());
        if (length > 80) return line.substring(0, line.offsetByCodePoints(0, 79)) + "…";
        return line + (selected + 1 < parts.length && length < 80 ? "…" : "");
    }

    private static HarnessV2Contracts.CatchupBrief localBrief(String room, String since,
                                                              List<HarnessV2Contracts.DualSpeedMessage> history) {
        if (history == null) return new HarnessV2Contracts.CatchupBrief(room, since, "offline", Collections.emptyList());
        int start = 0;
        if (!since.isEmpty()) {
            int index = -1;
            for (int i = history.size() - 1; i >= 0; i--) if (history.get(i).id.equals(since)) { index = i; break; }
            if (index < 0) return new HarnessV2Contracts.CatchupBrief(room, since, "offline_cursor_missing", Collections.emptyList());
            start = index + 1;
        }
        String[] labels = {"decision", "blocker", "deliverable", "update", "update"};
        List<List<HarnessV2Contracts.CatchupBullet>> buckets = new ArrayList<>();
        for (int i = 0; i < labels.length; i++) buckets.add(new ArrayList<>());
        Set<List<String>> used = new LinkedHashSet<>(), versions = new LinkedHashSet<>();
        Set<String> corrected = new LinkedHashSet<>();
        for (int i = history.size() - 1; i >= start; i--) {
            HarnessV2Contracts.DualSpeedMessage m = history.get(i);
            String body = safe(m.text);
            if (body.isEmpty() && m.attachments.isEmpty()) continue;
            int rank = briefRank(body, !m.attachments.isEmpty());
            if (rank < 0) continue;
            if (!m.threadId.isEmpty()) {
                if (corrected.contains(m.threadId) && (rank == 0 || !m.refVersionId.isEmpty())) continue;
                if (rank == 0 && BRIEF_REVERSAL.matcher(body).find()) corrected.add(m.threadId);
            }
            if (buckets.get(rank).size() >= 3) continue;
            String text = body.isEmpty() ? "新增了 " + m.attachments.size() + " 份附件" : briefLine(body);
            if (rank == 0 && !m.refVersionId.isEmpty()
                    && !versions.add(Arrays.asList(m.threadId, m.refVersionId))) continue;
            // Keep the latest blocker per discussion, while independent tasks and deadlines
            // in that discussion retain their own message anchors.
            List<String> key = rank == 1 && !m.threadId.isEmpty()
                    ? Arrays.asList("1", m.threadId)
                    : Arrays.asList(String.valueOf(rank), m.threadId, m.refVersionId, text);
            if (!used.add(key)) continue;
            buckets.get(rank).add(new HarnessV2Contracts.CatchupBullet(labels[rank], text,
                    m.id, m.refVersionId, m.threadId));
        }
        List<HarnessV2Contracts.CatchupBullet> bullets = new ArrayList<>();
        for (List<HarnessV2Contracts.CatchupBullet> bucket : buckets)
            for (HarnessV2Contracts.CatchupBullet bullet : bucket) {
                if (bullets.size() == 3) break;
                bullets.add(bullet);
            }
        return new HarnessV2Contracts.CatchupBrief(room, since, "offline_deterministic", bullets);
    }

    /**
     * Exports standard OpenAI function-calling tool schemas for all four barrier-free utilities so
     * the LLM can invoke them directly from natural conversation without slash commands.
     */
    public static JSONArray exportOpenAiToolSchemas() {
        JSONArray tools = new JSONArray();

        // 1. web_search_and_digest
        JSONObject webProps = new JSONObject();
        putQuiet(webProps, "query", jsonProp("string", "用户的自然语言搜索问题或关键词"));
        putQuiet(webProps, "max_results", jsonProp("integer", "最多返回的网页结果条数，建议 1 到 8，默认 5"));
        tools.put(buildOpenAiFunctionSchema(
                TOOL_WEB_SEARCH_AND_DIGEST,
                "实时联网检索并提取网页纯净正文摘录，不依赖模拟点击浏览器。",
                webProps,
                Collections.singletonList("query")
        ));

        // 2. read_local_document
        JSONObject docProps = new JSONObject();
        putQuiet(docProps, "file_path", jsonProp("string", "手机本地文档路径，支持 PDF、TXT、Markdown、CSV、JSON"));
        putQuiet(docProps, "max_chars", jsonProp("integer", "返回正文的最大字符数，默认 8000"));
        tools.put(buildOpenAiFunctionSchema(
                TOOL_READ_LOCAL_DOCUMENT,
                "纯本地直接读取手机中的 PDF、TXT、Markdown、CSV 或 JSON 文档并返回摘要片段。",
                docProps,
                Collections.singletonList("file_path")
        ));

        // 3. delegate_to_desktop_session
        JSONObject delProps = new JSONObject();
        putQuiet(delProps, "target_host_id", jsonProp("string", "已选原会话的宿主标识，如 antigravity、codex、dsh"));
        putQuiet(delProps, "target_session_id", jsonProp("string", "已核对的原会话编号，多个候选时先确认"));
        putQuiet(delProps, "workspace_dir", jsonProp("string", "可选的电脑项目目录路径"));
        putQuiet(delProps, "instruction", jsonProp("string", "用自然语言写清要交给电脑执行的任务或问题"));
        putQuiet(delProps, "ref_message_id", jsonProp("string", "可选，引用的原消息编号"));
        putQuiet(delProps, "ref_version_id", jsonProp("string", "可选，锁定的方案版本编号，防止意见漂移到其他版本"));
        putQuiet(delProps, "idempotency_key", jsonProp("string", "当前动作的稳定请求号，查收或重试时沿用"));
        JSONObject selected = jsonProp("array", "仅可选择用户本次明确附上的手机文件引用");
        putQuiet(selected, "items", jsonProp("string", "文件选择器授权的内容引用"));
        putQuiet(selected, "maxItems", ConversationMaterials.FILES);
        putQuiet(delProps, "attachment_uris", selected);
        putQuiet(delProps, "wait_for_reply", jsonProp("boolean", "是否短时等待电脑端返回初步结果，默认 false"));
        tools.put(buildOpenAiFunctionSchema(
                TOOL_DELEGATE_TO_DESKTOP_SESSION,
                "在手机对话中直接把图文或子任务发给电脑上的反重力、Codex 或 DSH 原会话并查回进展。",
                delProps,
                Arrays.asList("instruction", "target_host_id", "target_session_id", "idempotency_key")
        ));

        // 4. fetch_return_catchup
        JSONObject catchupProps = new JSONObject();
        putQuiet(catchupProps, "room_id", jsonProp("string", "房间或对话空间标识"));
        putQuiet(catchupProps, "since_message_id", jsonProp("string", "上次离开时看到的消息编号，留空则按最近未读拉取"));
        tools.put(buildOpenAiFunctionSchema(
                TOOL_FETCH_RETURN_CATCHUP,
                "离开一段时间回来后，按需拉取最多 3 句人话速览，快速看清最新进展与待拍板事项。",
                catchupProps,
                Collections.singletonList("room_id")
        ));

        return tools;
    }

    /** Request payload for composite tool: starting a project-free multi-brain / anonymous topic. */
    public static final class MultiBrainTopicRequest {
        public final String question;
        public final boolean anonymous;
        public final boolean blindFirstRound;
        public final List<String> preferredModels;
        public final String workspaceDir;
        public final String requestId;
        public final int timeoutMs;
        public final String preset;

        public MultiBrainTopicRequest(
                String question,
                boolean anonymous,
                List<String> preferredModels,
                String workspaceDir,
                String requestId,
                int timeoutMs
        ) {
            this(question, anonymous, preferredModels, workspaceDir, requestId, timeoutMs, "", false);
        }

        public MultiBrainTopicRequest(
                String question,
                boolean anonymous,
                List<String> preferredModels,
                String workspaceDir,
                String requestId,
                int timeoutMs,
                String preset
        ) {
            this(question, anonymous, preferredModels, workspaceDir, requestId, timeoutMs, preset,
                    "pair".equalsIgnoreCase(safe(preset)));
        }

        public MultiBrainTopicRequest(
                String question,
                boolean anonymous,
                List<String> preferredModels,
                String workspaceDir,
                String requestId,
                int timeoutMs,
                String preset,
                boolean blindFirstRound
        ) {
            this.question = question == null ? "" : question.trim();
            this.anonymous = anonymous;
            this.blindFirstRound = blindFirstRound;
            List<String> models = new ArrayList<>();
            if (preferredModels != null) {
                for (String m : preferredModels) {
                    String clean = safe(m);
                    if (!clean.isEmpty() && !models.contains(clean)) {
                        models.add(clean);
                    }
                }
            }
            this.preferredModels = models.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(models);
            this.workspaceDir = safe(workspaceDir);
            String cleanReq = safe(requestId);
            if (!cleanReq.matches("[A-Za-z0-9._:@-]{4,80}")) {
                cleanReq = "topic_" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
            }
            this.requestId = cleanReq;
            this.timeoutMs = timeoutMs > 0 ? timeoutMs : DEFAULT_DELEGATE_TIMEOUT_MS;
            this.preset = safe(preset).toLowerCase(Locale.ROOT);
        }

        public boolean isProjectFree() {
            return workspaceDir.isEmpty();
        }

        public String buildTopicTitle() {
            String base = question
                    .replaceAll("[\\r\\n\\t]+", " ")
                    .replaceAll("^(?:帮我|请|麻烦|可以|能不能)?(?:多找几个脑子想想|找几个脑子想想|叫几个\\s*ai\\s*一起讨论(?:一下)?|拉几个助手(?:一起)?讨论(?:一下)?|匿名讨论(?:一下)?|发起自由议题|开个自由帖(?:讨论(?:一下)?)?|发起议题|多脑讨论(?:一下)?)[：:，,。\\s]*", "")
                    .trim();
            if (base.isEmpty()) {
                base = question.replaceAll("[\\r\\n\\t]+", " ").trim();
            }
            String prefix = anonymous ? "匿名讨论：" : "自由议题：";
            if (base.isEmpty()) {
                return anonymous ? "匿名自由讨论" : "多脑自由议题";
            }
            return clip(prefix + base, 48);
        }

        public String buildFirstPostText() {
            StringBuilder sb = new StringBuilder();
            sb.append(anonymous ? "【匿名多脑讨论】" : "【多脑自由议题】");
            if (anonymous) {
                sb.append("请各位助手先独立匿名作答、给出不同视角与判断，再交叉互评。");
            } else {
                sb.append("免绑定项目发起讨论，请各位在线助手从各自角度给出判断与建议。");
            }
            if (!preferredModels.isEmpty()) {
                sb.append("\n优先关注视角：").append(String.join("、", preferredModels));
            }
            sb.append("\n\n议题正文：\n").append(question);
            return clip(sb.toString(), 5800);
        }

        public JSONObject toCreateGroupPayload(List<String> memberIds) {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "action", "create_group");
            putQuiet(obj, "title", buildTopicTitle());
            putQuiet(obj, "requestId", requestId + "_create");
            if (anonymous) {
                putQuiet(obj, "anonymous", true);
            }
            JSONArray members = new JSONArray();
            if (memberIds != null) {
                for (String id : memberIds) {
                    String clean = safe(id);
                    if (!clean.isEmpty()) members.put(clean);
                }
            }
            putQuiet(obj, "memberIds", members);
            return obj;
        }

        public JSONObject toFirstPostPayload(String roomId, List<String> memberIds, boolean broadcast) {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "action", "send");
            putQuiet(obj, "workspaceDir", safe(roomId));
            putQuiet(obj, "requestId", requestId + "_post");
            putQuiet(obj, "text", buildFirstPostText());
            if (anonymous) {
                putQuiet(obj, "anonymous", true);
            }
            JSONArray targets = new JSONArray();
            if (memberIds != null) {
                for (String id : memberIds) {
                    String clean = safe(id);
                    if (!clean.isEmpty()) targets.put(clean);
                }
            }
            putQuiet(obj, "targets", targets);
            // Never turn an explicit preferred-model selection into a room-wide broadcast.
            if (broadcast && preferredModels.isEmpty() && targets.length() > 0) {
                putQuiet(obj, "broadcast", true);
            }
            return obj;
        }

        public JSONObject toThoughtCreatePayload(List<ThoughtModelOption> matchedParticipants, boolean autoRun) {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "action", "create");
            putQuiet(obj, "question", question);
            putQuiet(obj, "title", buildTopicTitle());
            if (!workspaceDir.isEmpty()) {
                putQuiet(obj, "workspaceDir", workspaceDir);
            }
            JSONObject origin = new JSONObject();
            putQuiet(origin, "clientKind", workspaceDir.isEmpty() ? "mobile_assistant" : "mobile_room");
            if (!workspaceDir.isEmpty()) {
                putQuiet(origin, "roomId", workspaceDir);
            }
            putQuiet(obj, "origin", origin);
            putQuiet(obj, "anonymous", anonymous);
            putQuiet(obj, "blindFirstRound", blindFirstRound);
            boolean isPairPreset = "pair".equals(preset);
            if (!preset.isEmpty()) {
                putQuiet(obj, "preset", preset);
            }
            if (matchedParticipants != null && !matchedParticipants.isEmpty()) {
                JSONArray parts = new JSONArray();
                for (ThoughtModelOption opt : matchedParticipants) {
                    if (opt != null) {
                        parts.put(opt.toParticipantJson(""));
                    }
                }
                putQuiet(obj, "participants", parts);
            }
            putQuiet(obj, "autoRun", isPairPreset || autoRun);
            putQuiet(obj, "requestId", requestId);
            return obj;
        }

        public JSONObject toSurfaceAssembleFallbackPayload() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "protocol", HarnessV2Contracts.PROTOCOL);
            putQuiet(obj, "mode", "multi_brain_topic");
            putQuiet(obj, "topicId", requestId);
            putQuiet(obj, "title", buildTopicTitle());
            putQuiet(obj, "question", question);
            putQuiet(obj, "anonymous", anonymous);
            putQuiet(obj, "projectFree", isProjectFree());
            if (!workspaceDir.isEmpty()) {
                putQuiet(obj, "workspaceDir", workspaceDir);
            }
            JSONArray models = new JSONArray();
            for (String m : preferredModels) models.put(m);
            putQuiet(obj, "preferredModels", models);
            putQuiet(obj, "modules", new JSONArray().put("project-room"));
            putQuiet(obj, "reason", buildTopicTitle());
            return obj;
        }
    }

    /** Model option returned by {@code POST /api/exoskeleton/thought} {@code action="models"}. */
    public static final class ThoughtModelOption {
        public final String host;
        public final String model;
        public final String effort;
        public final String label;

        public ThoughtModelOption(String host, String model, String effort, String label) {
            this.host = safe(host);
            this.model = safe(model);
            this.effort = safe(effort);
            this.label = safe(label);
        }

        public String displayLabel() {
            if (!label.isEmpty()) return label;
            if (!host.isEmpty() && !model.isEmpty()) return host + " / " + model;
            return !model.isEmpty() ? model : host;
        }

        public JSONObject toParticipantJson(String perspective) {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "host", host);
            putQuiet(obj, "model", model);
            if (!effort.isEmpty()) putQuiet(obj, "effort", effort);
            String cleanPerspective = safe(perspective);
            // Never stuff a model/host/label name into perspective; include only explicit user-provided angles.
            if (!cleanPerspective.isEmpty()
                    && !cleanPerspective.equalsIgnoreCase(model)
                    && !cleanPerspective.equalsIgnoreCase(host)
                    && !cleanPerspective.equalsIgnoreCase(label)) {
                putQuiet(obj, "perspective", cleanPerspective);
            }
            return obj;
        }

        boolean matchesHint(String rawHint) {
            String needle = safe(rawHint).toLowerCase(Locale.ROOT);
            if (needle.isEmpty()) return false;
            String haystack = (host + " " + model + " " + effort + " " + label).toLowerCase(Locale.ROOT);
            return matchesModelHint(haystack, needle);
        }
    }

    /** Structured result for composite tool {@link #TOOL_START_MULTI_BRAIN_TOPIC}. */
    public static final class MultiBrainTopicResult {
        public final boolean ok;
        public final boolean offline;
        public final String status;
        public final String requestId;
        public final String topicId;
        public final String roomId;
        public final String title;
        public final String firstMessageId;
        public final boolean anonymous;
        public final boolean projectFree;
        public final List<String> invitedMemberIds;
        public final List<String> preferredModels;
        public final List<String> availableMembers;
        public final String openEntry;
        public final String openUrl;
        public final String message;
        public final String nextStepHint;
        public final String routeUsed;

        public MultiBrainTopicResult(
                boolean ok,
                boolean offline,
                String status,
                String topicId,
                String roomId,
                String title,
                String firstMessageId,
                boolean anonymous,
                boolean projectFree,
                List<String> invitedMemberIds,
                List<String> preferredModels,
                String openEntry,
                String message,
                String nextStepHint,
                String routeUsed
        ) {
            this(ok, offline, status, "", topicId, roomId, title, firstMessageId, anonymous, projectFree,
                    invitedMemberIds, preferredModels, Collections.emptyList(), openEntry, "", message, nextStepHint, routeUsed);
        }

        public MultiBrainTopicResult(
                boolean ok,
                boolean offline,
                String status,
                String requestId,
                String topicId,
                String roomId,
                String title,
                String firstMessageId,
                boolean anonymous,
                boolean projectFree,
                List<String> invitedMemberIds,
                List<String> preferredModels,
                List<String> availableMembers,
                String openEntry,
                String message,
                String nextStepHint,
                String routeUsed
        ) {
            this(ok, offline, status, requestId, topicId, roomId, title, firstMessageId, anonymous, projectFree,
                    invitedMemberIds, preferredModels, availableMembers, openEntry, "", message, nextStepHint, routeUsed);
        }

        public MultiBrainTopicResult(
                boolean ok,
                boolean offline,
                String status,
                String requestId,
                String topicId,
                String roomId,
                String title,
                String firstMessageId,
                boolean anonymous,
                boolean projectFree,
                List<String> invitedMemberIds,
                List<String> preferredModels,
                List<String> availableMembers,
                String openEntry,
                String openUrl,
                String message,
                String nextStepHint,
                String routeUsed
        ) {
            this.ok = ok;
            this.offline = offline;
            this.status = safe(status).isEmpty() ? (ok ? "created_and_posted" : "failed") : safe(status);
            this.requestId = safe(requestId);
            this.topicId = safe(topicId);
            this.roomId = safe(roomId);
            this.title = safe(title);
            this.firstMessageId = safe(firstMessageId);
            this.anonymous = anonymous;
            this.projectFree = projectFree;
            this.invitedMemberIds = invitedMemberIds == null || invitedMemberIds.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(invitedMemberIds));
            this.preferredModels = preferredModels == null || preferredModels.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(preferredModels));
            this.availableMembers = availableMembers == null || availableMembers.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(availableMembers));
            this.openEntry = safe(openEntry);
            this.openUrl = safe(openUrl);
            this.message = safe(message);
            this.nextStepHint = safe(nextStepHint);
            this.routeUsed = safe(routeUsed);
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "ok", ok);
            putQuiet(obj, "offline", offline);
            putQuiet(obj, "status", status);
            putQuiet(obj, "requestId", requestId);
            putQuiet(obj, "topicId", topicId);
            putQuiet(obj, "roomId", roomId);
            putQuiet(obj, "title", title);
            putQuiet(obj, "firstMessageId", firstMessageId);
            putQuiet(obj, "anonymous", anonymous);
            putQuiet(obj, "projectFree", projectFree);
            JSONArray invited = new JSONArray();
            for (String id : invitedMemberIds) invited.put(id);
            putQuiet(obj, "invitedMemberIds", invited);
            JSONArray models = new JSONArray();
            for (String m : preferredModels) models.put(m);
            putQuiet(obj, "preferredModels", models);
            JSONArray avail = new JSONArray();
            for (String m : availableMembers) avail.put(m);
            putQuiet(obj, "availableMembers", avail);
            putQuiet(obj, "openEntry", openEntry);
            putQuiet(obj, "openUrl", openUrl);
            putQuiet(obj, "message", message);
            putQuiet(obj, "nextStepHint", nextStepHint);
            putQuiet(obj, "routeUsed", routeUsed);
            return obj;
        }
    }

    private static final class RoomMemberCandidate {
        final String id;
        final String displayLabel;
        final String searchableText;

        RoomMemberCandidate(String id, String displayLabel, String searchableText) {
            this.id = id;
            this.displayLabel = displayLabel;
            this.searchableText = searchableText;
        }
    }

    private static final class RoomDiscoverySnapshot {
        final boolean discoveryOk;
        final boolean routeNotSupported;
        final boolean anonymousSupported;
        final List<RoomMemberCandidate> allCallable;
        final List<RoomMemberCandidate> matchedPreferred;

        RoomDiscoverySnapshot(
                boolean discoveryOk,
                boolean routeNotSupported,
                boolean anonymousSupported,
                List<RoomMemberCandidate> allCallable,
                List<RoomMemberCandidate> matchedPreferred
        ) {
            this.discoveryOk = discoveryOk;
            this.routeNotSupported = routeNotSupported;
            this.anonymousSupported = anonymousSupported;
            this.allCallable = allCallable == null ? Collections.emptyList() : Collections.unmodifiableList(allCallable);
            this.matchedPreferred = matchedPreferred == null ? Collections.emptyList() : Collections.unmodifiableList(matchedPreferred);
        }

        List<String> allCallableIds(int maxCount) {
            List<String> out = new ArrayList<>();
            for (RoomMemberCandidate c : allCallable) {
                if (out.size() >= maxCount) break;
                out.add(c.id);
            }
            return Collections.unmodifiableList(out);
        }

        List<String> matchedPreferredIds(int maxCount) {
            List<String> out = new ArrayList<>();
            for (RoomMemberCandidate c : matchedPreferred) {
                if (out.size() >= maxCount) break;
                out.add(c.id);
            }
            return Collections.unmodifiableList(out);
        }

        List<String> availableLabels() {
            List<String> out = new ArrayList<>();
            for (RoomMemberCandidate c : allCallable) {
                if (!c.displayLabel.isEmpty() && !out.contains(c.displayLabel)) {
                    out.add(c.displayLabel);
                }
            }
            return Collections.unmodifiableList(out);
        }
    }

    /**
     * Composite extension tool {@link #TOOL_START_MULTI_BRAIN_TOPIC}:
     * - Primary unified route: {@code POST /api/exoskeleton/thought} (shared desktop + mobile contract).
     * - Legacy fallback: ONLY when {@code /api/exoskeleton/thought} explicitly returns 404/405/501
     *   AND {@code anonymous == false}, smoothly degrades to {@code /api/exoskeleton/mobile/room}.
     * - Strict safety fences:
     *   1. Write timeout/unconfirmed outcome NEVER creates another topic/group and always preserves {@code requestId}.
     *   2. Anonymous discussion is blocked honestly whenever the backend lacks anonymous isolation
     *      ({@code anonymousSupported == false}, {@code anonymous_unsupported}, or 404 legacy host).
     *   3. Explicit {@code preferred_models} with zero online matches NEVER silently degrades to a broadcast.
     */
    public static MultiBrainTopicResult startMultiBrainTopic(
            MultiBrainTopicRequest req,
            DesktopTransportPort transport
    ) {
        if (req == null || req.question.isEmpty()) {
            return new MultiBrainTopicResult(
                    false, false, "invalid_request", "", "", "", "", "", false, true,
                    Collections.emptyList(), Collections.emptyList(), Collections.emptyList(), "", "",
                    "请先说明要讨论的问题或议题内容。",
                    "直接说出你想让几个助手一起讨论的问题即可，无需绑定项目。",
                    ""
            );
        }
        String topicTitle = req.buildTopicTitle();
        if (transport == null) {
            return new MultiBrainTopicResult(
                    false, true, "offline_single_brain", req.requestId, "", "", topicTitle, "",
                    req.anonymous, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                    Collections.emptyList(), "", "",
                    "当前仅手机单脑在线，电脑未连接，无法拉起多台电脑模型一起讨论。",
                    "可先记为本机待讨论议题（临时备忘），或先由手机单脑整理一版初稿；连上电脑后再一键拉群发起多脑讨论。",
                    "offline_local"
            );
        }

        int timeout = clamp(req.timeoutMs, 1500, 30_000);
        boolean thoughtRouteNotSupported = false;
        List<ThoughtModelOption> matchedModels = Collections.emptyList();
        List<String> thoughtAvailableLabels = Collections.emptyList();

        // Step 1a: If preferredModels is specified, discover concrete { host, model, effort } via thought action="models".
        if (!req.preferredModels.isEmpty()) {
            try {
                JSONObject modelsReq = new JSONObject();
                putQuiet(modelsReq, "action", "models");
                TransportReply modelsReply = transport.postJson(ROUTE_THOUGHT, modelsReq, Math.min(timeout, 8000));
                if (isRouteNotSupportedReply(modelsReply)) {
                    thoughtRouteNotSupported = true;
                } else {
                    JSONObject modelsJson = extractOkJson(modelsReply);
                    if (modelsJson == null) {
                        String detail = extractReplyError(modelsReply, "无法读取电脑可用模型清单");
                        return new MultiBrainTopicResult(
                                false, false, "failed", req.requestId, "", req.workspaceDir, topicTitle, "",
                                req.anonymous, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                                Collections.emptyList(), "", "",
                                "未能核对电脑可用模型清单（" + detail + "），为避免误发全群广播已暂停发起。",
                                "请确认电脑端服务在线后重试。",
                                ROUTE_THOUGHT
                        );
                    }
                    List<ThoughtModelOption> catalog = parseThoughtModels(modelsJson.optJSONArray("models"));
                    List<String> labels = new ArrayList<>();
                    List<ThoughtModelOption> hits = new ArrayList<>();
                    Set<String> seenHitKeys = new LinkedHashSet<>();
                    for (ThoughtModelOption opt : catalog) {
                        String disp = opt.displayLabel();
                        if (!disp.isEmpty() && !labels.contains(disp)) labels.add(disp);
                        for (String pref : req.preferredModels) {
                            if (opt.matchesHint(pref)) {
                                String key = opt.host + "\n" + opt.model + "\n" + opt.effort;
                                if (seenHitKeys.add(key)) hits.add(opt);
                                break;
                            }
                        }
                    }
                    thoughtAvailableLabels = Collections.unmodifiableList(labels);
                    if (hits.isEmpty()) {
                        String availText = thoughtAvailableLabels.isEmpty()
                                ? "当前暂无可用的电脑模型"
                                : ("当前电脑可用模型：" + String.join("、", thoughtAvailableLabels));
                        return new MultiBrainTopicResult(
                                false, false, "preferred_models_unmatched", req.requestId, "", req.workspaceDir, topicTitle, "",
                                req.anonymous, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                                thoughtAvailableLabels, "", "",
                                "未在当前可用模型中匹配到所指定模型（" + String.join("、", req.preferredModels)
                                        + "），已暂停发送且未转为全群广播。" + availText + "。",
                                "请从当前可用模型中重新指定，或去掉模型限制后再发起讨论。",
                                ROUTE_THOUGHT
                        );
                    }
                    matchedModels = Collections.unmodifiableList(hits);
                }
            } catch (IOException ioErr) {
                return new MultiBrainTopicResult(
                        false, true, "offline_single_brain", req.requestId, "", "", topicTitle, "",
                        req.anonymous, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                        Collections.emptyList(), "", "",
                        "当前未能连上电脑，仅手机单脑在线，暂时无法拉起多台电脑助手一起讨论。",
                        "可先记为本机待讨论议题，或先由手机单脑整理一版初稿，待电脑重新在线后再一键拉群。",
                        "offline_io_fallback"
                );
            }
        }

        // Step 1b: Primary unified route POST /api/exoskeleton/thought (action="create").
        if (!thoughtRouteNotSupported) {
            boolean isPairPreset = "pair".equals(req.preset);
            boolean autoRun = isPairPreset || !matchedModels.isEmpty();
            JSONObject createPayload = req.toThoughtCreatePayload(matchedModels, autoRun);
            try {
                TransportReply createReply = transport.postJson(ROUTE_THOUGHT, createPayload, timeout);
                if (isRouteNotSupportedReply(createReply)) {
                    thoughtRouteNotSupported = true;
                } else {
                    JSONObject createdJson = extractOkJson(createReply);
                    if (createdJson != null) {
                        if (req.anonymous && Boolean.FALSE.equals(createdJson.opt("anonymousSupported"))) {
                            return new MultiBrainTopicResult(
                                    false, false, "anonymous_unsupported", req.requestId, "", req.workspaceDir, topicTitle, "",
                                    true, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                                    thoughtAvailableLabels, "", "",
                                    "当前电脑端暂未开启匿名通道，已暂停发送以免暴露身份。",
                                    "请先在电脑端升级并开启匿名隔离通道，或改用实名方式发起多脑讨论。",
                                    ROUTE_THOUGHT
                            );
                        }
                        String topicId = safe(createdJson.optString("topicId", ""));
                        String roomId = safe(createdJson.optString("roomId", req.workspaceDir));
                        String savedTitle = safe(createdJson.optString("title", topicTitle));
                        if (savedTitle.isEmpty()) savedTitle = topicTitle;
                        String serverStatus = safe(createdJson.optString("status", ""));
                        String openUrl = safe(createdJson.optString("openUrl", ""));
                        List<String> invited = extractThoughtParticipantLabels(createdJson.optJSONArray("participants"), matchedModels);
                        String entry;
                        if (!roomId.isEmpty()) {
                            entry = "底部「" + ProductTruthRegistry.NAV_TAB_ROOMS + "」打开「" + savedTitle + "」";
                        } else if (!openUrl.isEmpty()) {
                            entry = "电脑端统一议题页「" + savedTitle + "」（" + openUrl + "）";
                        } else {
                            entry = "统一多脑议题「" + savedTitle + "」";
                        }
                        String desc = !invited.isEmpty()
                                ? ("已通过统一议题通道开帖落盘，已安排 " + invited.size() + " 位参与方进行"
                                        + (req.anonymous ? "匿名" : "") + "讨论。")
                                : (isPairPreset
                                        ? "已通过统一议题通道一键发起双脑首轮盲评讨论。"
                                        : "已通过统一议题通道开帖落盘（尚未自动调用模型，待选定阵容后开跑）。");
                        return new MultiBrainTopicResult(
                                true, false, serverStatus.isEmpty() ? "created" : serverStatus,
                                req.requestId, topicId.isEmpty() ? req.requestId : topicId, roomId,
                                savedTitle, "", req.anonymous, req.isProjectFree(),
                                invited, req.preferredModels, thoughtAvailableLabels,
                                entry, openUrl, desc,
                                "可随时刷新查回本议题各楼层进展与结贴成果。",
                                ROUTE_THOUGHT
                        );
                    }

                    // Check explicit 4xx / ok=false responses (never degrade anonymous or business rejections to legacy room).
                    JSONObject errJson = extractRawJson(createReply);
                    String errText = extractReplyError(createReply, "");
                    if (req.anonymous && isAnonymousUnsupportedPayload(errJson, errText)) {
                        return new MultiBrainTopicResult(
                                false, false, "anonymous_unsupported", req.requestId, "", req.workspaceDir, topicTitle, "",
                                true, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                                thoughtAvailableLabels, "", "",
                                "当前电脑端暂未开启匿名通道，已暂停发送以免暴露身份。",
                                "请先在电脑端升级并开启匿名隔离通道，或改用实名方式发起多脑讨论。",
                                ROUTE_THOUGHT
                        );
                    }
                    if (createReply != null && createReply.statusCode >= 400 && createReply.statusCode < 500) {
                        String detail = !errText.isEmpty() ? errText : ("HTTP " + createReply.statusCode);
                        return new MultiBrainTopicResult(
                                false, false, "failed", req.requestId, "", req.workspaceDir, topicTitle, "",
                                req.anonymous, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                                thoughtAvailableLabels, "", "",
                                "电脑端未接受本次议题创建请求（" + detail + "），未另建新帖。",
                                "请核对议题参数或电脑端状态后重试。",
                                ROUTE_THOUGHT
                        );
                    }
                    return new MultiBrainTopicResult(
                            false, false, "outcome_unknown", req.requestId, req.requestId, req.workspaceDir, topicTitle, "",
                            req.anonymous, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                            thoughtAvailableLabels, "", "",
                            "已发出但未确认结果（请求号：" + req.requestId + "），为避免重复未另建新帖，请先刷新核对。",
                            "请先刷新议题列表确认是否已创建成功，勿盲目重发。",
                            ROUTE_THOUGHT
                    );
                }
            } catch (IOException createTimeout) {
                return new MultiBrainTopicResult(
                        false, false, "outcome_unknown", req.requestId, req.requestId, req.workspaceDir, topicTitle, "",
                        req.anonymous, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                        thoughtAvailableLabels, "", "",
                        "已发出但未确认结果（请求号：" + req.requestId + "），为避免重复未另建新帖，请先刷新核对。",
                        "请先刷新议题列表确认是否已创建成功，勿盲目重发。",
                        ROUTE_THOUGHT
                );
            }
        }

        // Legacy fallback fence: when /api/exoskeleton/thought explicitly returns 404/405/501,
        // NEVER degrade an anonymous=true request into a legacy named room.
        if (req.anonymous) {
            return new MultiBrainTopicResult(
                    false, false, "anonymous_unsupported", req.requestId, "", req.workspaceDir, topicTitle, "",
                    true, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                    Collections.emptyList(), "", "",
                    "当前电脑端暂未开启匿名通道，已暂停发送以免暴露身份。",
                    "请先升级电脑端以支持统一匿名议题通道，或改用实名方式发起多脑讨论。",
                    ROUTE_THOUGHT
            );
        }

        return startMultiBrainTopicLegacyRoomFlow(req, transport, timeout);
    }

    private static MultiBrainTopicResult startMultiBrainTopicLegacyRoomFlow(
            MultiBrainTopicRequest req,
            DesktopTransportPort transport,
            int timeout
    ) {
        String topicTitle = req.buildTopicTitle();
        String discoveryScope = req.workspaceDir.isEmpty() ? "@all" : req.workspaceDir;

        // Read-only discovery first: verify backend anonymous isolation capability and real online member roster.
        RoomDiscoverySnapshot discovery;
        try {
            discovery = discoverRoomCapabilitiesAndMembers(transport, discoveryScope, req.preferredModels, timeout);
        } catch (IOException ioErr) {
            return new MultiBrainTopicResult(
                    false, true, "offline_single_brain", req.requestId, "", "", topicTitle, "",
                    req.anonymous, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                    Collections.emptyList(), "", "",
                    "当前未能连上电脑，仅手机单脑在线，暂时无法拉起多台电脑助手一起讨论。",
                    "可先记为本机待讨论议题，或先由手机单脑整理一版初稿，待电脑重新在线后再一键拉群。",
                    "offline_io_fallback"
            );
        }

        // Fence 2: Never post an anonymous request into a real-identity room unless backend explicitly supports anonymous isolation.
        if (req.anonymous && !discovery.anonymousSupported) {
            return new MultiBrainTopicResult(
                    false, false, "anonymous_unsupported", req.requestId, "", req.workspaceDir, topicTitle, "",
                    true, req.isProjectFree(), Collections.emptyList(), req.preferredModels,
                    discovery.availableLabels(), "", "",
                    "当前电脑端暂未开启匿名通道，已暂停发送以免暴露身份。",
                    "请先在电脑端升级并开启匿名隔离通道，或改用实名方式发起多脑讨论。",
                    ROUTE_MOBILE_ROOM
            );
        }

        // Fence 3: Never silently degrade an unmatched preferred_models request into a broadcast.
        if (!req.preferredModels.isEmpty() && discovery.matchedPreferred.isEmpty()) {
            List<String> avail = discovery.availableLabels();
            String availText = avail.isEmpty()
                    ? "当前暂无在线可收件的助手成员"
                    : ("当前在线可用成员：" + String.join("、", avail));
            return new MultiBrainTopicResult(
                    false, false, "preferred_models_unmatched", req.requestId, "", req.workspaceDir, topicTitle, "",
                    req.anonymous, req.isProjectFree(), Collections.emptyList(), req.preferredModels, avail, "", "",
                    "未在当前在线成员中匹配到所指定模型（" + String.join("、", req.preferredModels)
                            + "），已暂停发送且未转为全群广播。" + availText + "。",
                    "请从当前在线可用成员中重新指定，或去掉模型限制后再发起讨论。",
                    ROUTE_MOBILE_ROOM
            );
        }

        List<String> targetMemberIds = req.preferredModels.isEmpty()
                ? discovery.allCallableIds(8)
                : discovery.matchedPreferredIds(8);
        boolean allowBroadcast = req.preferredModels.isEmpty() && !targetMemberIds.isEmpty();

        // Fence 1: Explicit existing-room flow NEVER falls through to creating a new group on timeout or non-2xx.
        if (!req.workspaceDir.isEmpty()) {
            String postReqId = req.requestId + "_post";
            try {
                TransportReply postReply = transport.postJson(
                        ROUTE_MOBILE_ROOM,
                        req.toFirstPostPayload(req.workspaceDir, targetMemberIds, allowBroadcast),
                        timeout);
                JSONObject postJson = extractOkJson(postReply);
                if (postJson != null) {
                    String msgId = extractPostedMessageId(postJson);
                    String tid = !msgId.isEmpty() ? msgId : req.workspaceDir;
                    String entry = "底部「" + ProductTruthRegistry.NAV_TAB_ROOMS + "」打开「" + topicTitle + "」";
                    String modeNote = req.preferredModels.isEmpty()
                            ? ("共提醒 " + targetMemberIds.size() + " 位在线助手。")
                            : ("已定向提醒匹配模型对应的 " + targetMemberIds.size() + " 位在线助手（未全群广播）。");
                    return new MultiBrainTopicResult(
                            true, false, "posted_existing_room", postReqId, tid, req.workspaceDir, topicTitle, msgId,
                            req.anonymous, false, targetMemberIds, req.preferredModels, discovery.availableLabels(),
                            entry,
                            "已将议题首帖落盘到指定群聊，" + modeNote,
                            "可点下方按钮或从底部「" + ProductTruthRegistry.NAV_TAB_ROOMS + "」进入查看各方回复。",
                            ROUTE_MOBILE_ROOM
                    );
                }
                if (postReply != null && postReply.statusCode >= 400 && postReply.statusCode < 500) {
                    String detail = !postReply.error.isEmpty() ? postReply.error : ("HTTP " + postReply.statusCode);
                    return new MultiBrainTopicResult(
                            false, false, "failed", postReqId, "", req.workspaceDir, topicTitle, "",
                            req.anonymous, false, Collections.emptyList(), req.preferredModels,
                            discovery.availableLabels(), "",
                            "指定群聊未接受本次议题首帖（" + detail + "），未另建新群。",
                            "请核对指定群聊及成员状态后重试。",
                            ROUTE_MOBILE_ROOM
                    );
                }
                return new MultiBrainTopicResult(
                        false, false, "outcome_unknown", postReqId, postReqId, req.workspaceDir, topicTitle, "",
                        req.anonymous, false, targetMemberIds, req.preferredModels, discovery.availableLabels(), "",
                        "已发出但未确认结果（请求号：" + postReqId + "），为避免重复未另建新群，请先刷新核对。",
                        "请先在底部「" + ProductTruthRegistry.NAV_TAB_ROOMS + "」刷新原群聊确认消息是否已落盘，勿盲目重发或另建新群。",
                        ROUTE_MOBILE_ROOM
                );
            } catch (IOException postTimeout) {
                return new MultiBrainTopicResult(
                        false, false, "outcome_unknown", postReqId, postReqId, req.workspaceDir, topicTitle, "",
                        req.anonymous, false, targetMemberIds, req.preferredModels, discovery.availableLabels(), "",
                        "已发出但未确认结果（请求号：" + postReqId + "），为避免重复未另建新群，请先刷新核对。",
                        "请先在底部「" + ProductTruthRegistry.NAV_TAB_ROOMS + "」刷新原群聊确认消息是否已落盘，勿盲目重发或另建新群。",
                        ROUTE_MOBILE_ROOM
                );
            }
        }

        // 2. Project-free default flow: create custom topic group, then post opening topic.
        String createReqId = req.requestId + "_create";
        String postReqId = req.requestId + "_post";
        String roomRoute = ROUTE_MOBILE_ROOM;
        boolean allowSurfaceFallback = discovery.routeNotSupported;
        try {
            TransportReply createReply = null;
            if (!discovery.routeNotSupported) {
                createReply = transport.postJson(roomRoute, req.toCreateGroupPayload(targetMemberIds), timeout);
                if (createReply != null && !createReply.ok
                        && (createReply.statusCode == 404 || createReply.statusCode == 405 || createReply.statusCode == 501)) {
                    roomRoute = ROUTE_PROJECT_ROOM;
                    createReply = transport.postJson(roomRoute, req.toCreateGroupPayload(targetMemberIds), timeout);
                }
            }
            JSONObject createdJson = extractOkJson(createReply);
            if (createdJson != null) {
                JSONObject groupObj = createdJson.optJSONObject("group");
                String roomId = safe(createdJson.optString("workspaceDir",
                        groupObj != null ? groupObj.optString("id", "") : ""));
                String savedTitle = safe(groupObj != null ? groupObj.optString("title", topicTitle) : topicTitle);
                if (savedTitle.isEmpty()) savedTitle = topicTitle;
                List<String> actualMembers = extractGroupMemberIds(groupObj, targetMemberIds);
                if (!roomId.isEmpty()) {
                    String entry = "底部「" + ProductTruthRegistry.NAV_TAB_MESSAGES + "」筛选「群聊」打开「" + savedTitle + "」";
                    try {
                        TransportReply firstPostReply = transport.postJson(
                                roomRoute,
                                req.toFirstPostPayload(roomId, actualMembers, allowBroadcast && !actualMembers.isEmpty()),
                                timeout);
                        JSONObject firstPostJson = extractOkJson(firstPostReply);
                        String msgId = extractPostedMessageId(firstPostJson);
                        if (firstPostJson != null) {
                            String inviteDesc = actualMembers.isEmpty()
                                    ? "已建立免项目自由议题群并落盘首帖，进群后可按需点「邀请会话」拉入更多助手。"
                                    : ("已建立免项目自由议题群并落盘首帖，已邀请 " + actualMembers.size() + " 位在线助手参与"
                                            + (req.anonymous ? "匿名" : "") + "讨论。");
                            return new MultiBrainTopicResult(
                                    true, false, "created_and_posted", postReqId, roomId, roomId, savedTitle, msgId,
                                    req.anonymous, true, actualMembers, req.preferredModels, discovery.availableLabels(),
                                    entry,
                                    inviteDesc,
                                    "可随时在" + entry + "查看各助手观点与回执。",
                                    roomRoute
                            );
                        }
                    } catch (IOException ignoredPostTimeout) {
                        // Fall through to honest unconfirmed post status without creating another group.
                    }
                    return new MultiBrainTopicResult(
                            true, false, "created_post_unconfirmed", postReqId, roomId, roomId, savedTitle, "",
                            req.anonymous, true, actualMembers, req.preferredModels, discovery.availableLabels(),
                            entry,
                            "已建立自由议题群「" + savedTitle + "」，但首帖已发出未确认结果（请求号：" + postReqId
                                    + "），为避免重复未另建新群，请进入该群刷新核对。",
                            "打开" + entry + "确认首帖状态即可继续讨论。",
                            roomRoute
                    );
                }
            }

            if (createReply != null && !createReply.ok
                    && (createReply.statusCode == 404 || createReply.statusCode == 405 || createReply.statusCode == 501)) {
                allowSurfaceFallback = true;
            } else if (!allowSurfaceFallback
                    && (createReply == null || createReply.statusCode >= 500 || createReply.statusCode == 0)) {
                return new MultiBrainTopicResult(
                        false, false, "outcome_unknown", createReqId, createReqId, "", topicTitle, "",
                        req.anonymous, true, targetMemberIds, req.preferredModels, discovery.availableLabels(), "",
                        "已向电脑发出建群请求但未确认结果（请求号：" + createReqId + "），为避免重复未再另建新群，请先刷新群聊列表核对。",
                        "请先在底部「" + ProductTruthRegistry.NAV_TAB_ROOMS + "」刷新小群列表确认是否已创建成功。",
                        roomRoute
                );
            }

            // 3. Fallback ONLY when room route explicitly does not exist (404/405/501) and not anonymous-blocked.
            if (allowSurfaceFallback) {
                TransportReply surfaceReply = transport.postJson(
                        ROUTE_SURFACE_ASSEMBLE, req.toSurfaceAssembleFallbackPayload(), timeout);
                JSONObject surfaceJson = extractOkJson(surfaceReply);
                if (surfaceJson != null) {
                    String tid = safe(surfaceJson.optString("topicId",
                            surfaceJson.optString("scopeKey", req.requestId)));
                    if (tid.isEmpty()) tid = req.requestId;
                    String rid = safe(surfaceJson.optString("roomId", surfaceJson.optString("workspaceDir", "")));
                    String entry = !rid.isEmpty()
                            ? ("底部「" + ProductTruthRegistry.NAV_TAB_ROOMS + "」打开「" + topicTitle + "」")
                            : "电脑端外骨骼工作台「" + topicTitle + "」议题进度卡";
                    return new MultiBrainTopicResult(
                            true, false, "surface_assembled", req.requestId, tid, rid, topicTitle, "",
                            req.anonymous, true, targetMemberIds, req.preferredModels, discovery.availableLabels(),
                            entry,
                            "已通过电脑扩展接口挂起免项目多脑议题「" + topicTitle + "」。",
                            "可在" + entry + "跟进多助手讨论进展。",
                            ROUTE_SURFACE_ASSEMBLE
                    );
                }
            }

            String errDetail = (createReply != null && !createReply.error.isEmpty())
                    ? createReply.error
                    : "电脑暂未确认创建自由议题";
            return new MultiBrainTopicResult(
                    false, false, "failed", createReqId, "", "", topicTitle, "",
                    req.anonymous, true, Collections.emptyList(), req.preferredModels, discovery.availableLabels(), "",
                    "电脑在线但本次未能创建多脑议题：" + errDetail + "。",
                    "可先在底部「" + ProductTruthRegistry.NAV_TAB_ROOMS + "」确认群聊状态，或稍后重试。",
                    roomRoute
            );
        } catch (IOException ioErr) {
            return new MultiBrainTopicResult(
                    false, false, "outcome_unknown", createReqId, createReqId, "", topicTitle, "",
                    req.anonymous, true, targetMemberIds, req.preferredModels, discovery.availableLabels(), "",
                    "已向电脑发出建群请求但未确认结果（请求号：" + createReqId + "），为避免重复未另建新群，请先刷新核对。",
                    "请先检查电脑连接并在底部「" + ProductTruthRegistry.NAV_TAB_ROOMS + "」刷新小群列表核对。",
                    roomRoute
            );
        }
    }

    private static RoomDiscoverySnapshot discoverRoomCapabilitiesAndMembers(
            DesktopTransportPort transport,
            String workspaceDir,
            List<String> preferredModels,
            int timeoutMs
    ) throws IOException {
        JSONObject histReq = new JSONObject();
        putQuiet(histReq, "action", "history");
        putQuiet(histReq, "workspaceDir", workspaceDir);
        TransportReply rep = transport.postJson(ROUTE_MOBILE_ROOM, histReq, Math.min(timeoutMs, 6000));
        boolean notSupported = rep != null && !rep.ok
                && (rep.statusCode == 404 || rep.statusCode == 405 || rep.statusCode == 501);
        JSONObject data = extractOkJson(rep);
        if (data == null) {
            return new RoomDiscoverySnapshot(false, notSupported, false,
                    Collections.emptyList(), Collections.emptyList());
        }
        JSONObject caps = data.optJSONObject("capabilities");
        boolean anonymousSupported = Boolean.TRUE.equals(data.opt("anonymousSupported"))
                || Boolean.TRUE.equals(data.opt("anonymousRelaySupported"))
                || (caps != null && (Boolean.TRUE.equals(caps.opt("anonymousSupported"))
                        || Boolean.TRUE.equals(caps.opt("anonymousRoom"))));

        List<RoomMemberCandidate> allCallable = new ArrayList<>();
        List<RoomMemberCandidate> preferredMatched = new ArrayList<>();
        collectCallableMemberCandidates(data.optJSONArray("participants"), preferredModels, allCallable, preferredMatched);
        if (allCallable.isEmpty()) {
            collectCallableMemberCandidates(data.optJSONArray("candidates"), preferredModels, allCallable, preferredMatched);
        }
        return new RoomDiscoverySnapshot(true, false, anonymousSupported, allCallable, preferredMatched);
    }

    private static void collectCallableMemberCandidates(
            JSONArray arr,
            List<String> preferredModels,
            List<RoomMemberCandidate> allCallable,
            List<RoomMemberCandidate> preferredMatched
    ) {
        if (arr == null) return;
        Set<String> seenAll = new LinkedHashSet<>();
        for (RoomMemberCandidate existing : allCallable) seenAll.add(existing.id);
        Set<String> seenPref = new LinkedHashSet<>();
        for (RoomMemberCandidate existing : preferredMatched) seenPref.add(existing.id);

        for (int i = 0; i < arr.length(); i++) {
            JSONObject p = arr.optJSONObject(i);
            if (p == null) continue;
            String id = safe(p.optString("id", ""));
            if (id.isEmpty() || !p.optBoolean("canSend", true)) continue;
            String name = safe(p.optString("name", ""));
            String hostId = safe(p.optString("hostId", ""));
            String hint = safe(p.optString("sessionHint", ""));
            String label = !name.isEmpty() ? name : (!hostId.isEmpty() ? hostId : id);
            if (!hostId.isEmpty() && !label.toLowerCase(Locale.ROOT).contains(hostId.toLowerCase(Locale.ROOT))) {
                label = label + "（" + hostId + "）";
            }
            String haystack = (name + " " + hostId + " " + hint + " " + id).toLowerCase(Locale.ROOT);
            RoomMemberCandidate cand = new RoomMemberCandidate(id, label, haystack);
            if (seenAll.add(id)) {
                allCallable.add(cand);
            }
            if (preferredModels != null && !preferredModels.isEmpty()) {
                for (String pref : preferredModels) {
                    String needle = safe(pref).toLowerCase(Locale.ROOT);
                    if (!needle.isEmpty() && matchesModelHint(haystack, needle)) {
                        if (seenPref.add(id)) {
                            preferredMatched.add(cand);
                        }
                        break;
                    }
                }
            }
        }
    }

    private static boolean matchesModelHint(String haystack, String needle) {
        if (haystack.contains(needle)) return true;
        if ("antigravity".equals(needle) && haystack.contains("反重力")) return true;
        if ("反重力".equals(needle) && haystack.contains("antigravity")) return true;
        if ("deepseek".equals(needle) && (haystack.contains("dsh") || haystack.contains("深度求索"))) return true;
        return false;
    }

    private static boolean isRouteNotSupportedReply(TransportReply reply) {
        return reply != null && !reply.ok
                && (reply.statusCode == 404 || reply.statusCode == 405 || reply.statusCode == 501);
    }

    private static JSONObject extractRawJson(TransportReply reply) {
        if (reply == null) return null;
        return reply.json != null ? reply.json : parseJsonQuiet(reply.rawBody);
    }

    private static String extractReplyError(TransportReply reply, String fallback) {
        if (reply == null) return safe(fallback);
        JSONObject obj = extractRawJson(reply);
        if (obj != null) {
            String err = safe(obj.optString("error", obj.optString("message", "")));
            if (!err.isEmpty()) return err;
        }
        return !reply.error.isEmpty() ? reply.error : safe(fallback);
    }

    private static boolean isAnonymousUnsupportedPayload(JSONObject body, String errorText) {
        if (body != null) {
            if (Boolean.FALSE.equals(body.opt("anonymousSupported"))) return true;
            String reason = safe(body.optString("reason", "")).toLowerCase(Locale.ROOT);
            String st = safe(body.optString("status", "")).toLowerCase(Locale.ROOT);
            if ("anonymous_unsupported".equals(reason) || "anonymous_unsupported".equals(st)) return true;
            String err = safe(body.optString("error", body.optString("message", "")));
            if (err.contains("匿名") && (err.contains("不支持") || err.contains("未开启") || err.contains("暂未"))) {
                return true;
            }
        }
        String low = safe(errorText).toLowerCase(Locale.ROOT);
        return low.contains("anonymous_unsupported")
                || (safe(errorText).contains("匿名") && (safe(errorText).contains("不支持") || safe(errorText).contains("未开启")));
    }

    private static List<ThoughtModelOption> parseThoughtModels(JSONArray arr) {
        if (arr == null || arr.length() == 0) return Collections.emptyList();
        List<ThoughtModelOption> out = new ArrayList<>();
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            ThoughtModelOption opt = new ThoughtModelOption(
                    item.optString("host", ""),
                    item.optString("model", ""),
                    item.optString("effort", ""),
                    item.optString("label", "")
            );
            if (!opt.host.isEmpty() || !opt.model.isEmpty() || !opt.label.isEmpty()) {
                out.add(opt);
            }
        }
        return Collections.unmodifiableList(out);
    }

    private static List<String> extractThoughtParticipantLabels(
            JSONArray arr, List<ThoughtModelOption> fallbackModels) {
        List<String> out = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) {
                    String s = safe(arr.optString(i, ""));
                    if (!s.isEmpty() && !out.contains(s)) out.add(s);
                    continue;
                }
                String label = safe(item.optString("label", ""));
                if (label.isEmpty()) label = safe(item.optString("name", ""));
                if (label.isEmpty()) {
                    String host = safe(item.optString("host", item.optString("hostId", "")));
                    String model = safe(item.optString("model", item.optString("sessionId", "")));
                    label = (!host.isEmpty() && !model.isEmpty()) ? (host + " / " + model)
                            : (!model.isEmpty() ? model : host);
                }
                if (!label.isEmpty() && !out.contains(label)) out.add(label);
            }
        }
        if (out.isEmpty() && fallbackModels != null) {
            for (ThoughtModelOption opt : fallbackModels) {
                String d = opt.displayLabel();
                if (!d.isEmpty() && !out.contains(d)) out.add(d);
            }
        }
        return Collections.unmodifiableList(out);
    }

    /** Lightweight list response for {@code POST /api/exoskeleton/thought} {@code action="list"}. */
    public static final class ThoughtListResult {
        public final boolean ok;
        public final boolean offline;
        public final String status;
        public final List<JSONObject> topics;
        public final String message;

        public ThoughtListResult(boolean ok, boolean offline, String status, List<JSONObject> topics, String message) {
            this.ok = ok;
            this.offline = offline;
            this.status = safe(status).isEmpty() ? (ok ? "ok" : "failed") : safe(status);
            this.topics = topics == null || topics.isEmpty()
                    ? Collections.emptyList()
                    : Collections.unmodifiableList(new ArrayList<>(topics));
            this.message = safe(message);
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "ok", ok);
            putQuiet(obj, "offline", offline);
            putQuiet(obj, "status", status);
            JSONArray arr = new JSONArray();
            for (JSONObject t : topics) arr.put(t);
            putQuiet(obj, "topics", arr);
            putQuiet(obj, "message", message);
            return obj;
        }
    }

    /** Lightweight detail response for {@code POST /api/exoskeleton/thought} {@code action="read"}. */
    public static final class ThoughtDetailResult {
        public final boolean ok;
        public final boolean offline;
        public final String status;
        public final String topicId;
        public final JSONObject topic;
        public final JSONArray floors;
        public final JSONArray pendingVerifications;
        public final Object conclusion;
        public final boolean conclusionStale;
        public final String message;

        public ThoughtDetailResult(
                boolean ok,
                boolean offline,
                String status,
                String topicId,
                JSONObject topic,
                JSONArray floors,
                JSONArray pendingVerifications,
                Object conclusion,
                String message
        ) {
            this.ok = ok;
            this.offline = offline;
            this.status = safe(status).isEmpty() ? (ok ? "ok" : "failed") : safe(status);
            this.topicId = safe(topicId);
            this.topic = topic;
            this.floors = floors != null ? floors : new JSONArray();
            this.pendingVerifications = pendingVerifications != null ? pendingVerifications : new JSONArray();
            this.conclusion = conclusion;
            this.conclusionStale = (conclusion instanceof JSONObject)
                    && ((JSONObject) conclusion).optBoolean("stale", false);
            this.message = safe(message);
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "ok", ok);
            putQuiet(obj, "offline", offline);
            putQuiet(obj, "status", status);
            putQuiet(obj, "topicId", topicId);
            if (topic != null) putQuiet(obj, "topic", topic);
            putQuiet(obj, "floors", floors);
            putQuiet(obj, "pendingVerifications", pendingVerifications);
            if (conclusion != null) putQuiet(obj, "conclusion", conclusion);
            putQuiet(obj, "conclusionStale", conclusionStale);
            putQuiet(obj, "message", message);
            return obj;
        }
    }

    /** Lightweight reply/state-change result for {@code POST /api/exoskeleton/thought}. */
    public static final class ThoughtPostResult {
        public final boolean ok;
        public final boolean offline;
        public final String status;
        public final String topicId;
        public final String requestId;
        public final String floorId;
        public final boolean anonymous;
        public final String message;

        public ThoughtPostResult(
                boolean ok,
                boolean offline,
                String status,
                String topicId,
                String requestId,
                String floorId,
                boolean anonymous,
                String message
        ) {
            this.ok = ok;
            this.offline = offline;
            this.status = safe(status).isEmpty() ? (ok ? "ok" : "failed") : safe(status);
            this.topicId = safe(topicId);
            this.requestId = safe(requestId);
            this.floorId = safe(floorId);
            this.anonymous = anonymous;
            this.message = safe(message);
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            putQuiet(obj, "ok", ok);
            putQuiet(obj, "offline", offline);
            putQuiet(obj, "status", status);
            putQuiet(obj, "topicId", topicId);
            putQuiet(obj, "requestId", requestId);
            putQuiet(obj, "floorId", floorId);
            putQuiet(obj, "anonymous", anonymous);
            putQuiet(obj, "message", message);
            return obj;
        }
    }

    /** Lists unified thought topics via {@code POST /api/exoskeleton/thought} {@code action="list"}. */
    public static ThoughtListResult listThoughtTopics(String workspaceDir, DesktopTransportPort transport) {
        if (transport == null) {
            return new ThoughtListResult(false, true, "offline_single_brain", Collections.emptyList(),
                    "当前仅手机单脑在线，电脑未连接，无法拉取电脑议题列表。");
        }
        JSONObject req = new JSONObject();
        putQuiet(req, "action", "list");
        if (!safe(workspaceDir).isEmpty()) {
            putQuiet(req, "workspaceDir", safe(workspaceDir));
        }
        try {
            TransportReply rep = transport.postJson(ROUTE_THOUGHT, req, DEFAULT_CATCHUP_TIMEOUT_MS);
            JSONObject data = extractOkJson(rep);
            if (data == null) {
                return new ThoughtListResult(false, false,
                        isRouteNotSupportedReply(rep) ? "route_unsupported" : "failed",
                        Collections.emptyList(),
                        extractReplyError(rep, "暂时无法读取统一议题列表。"));
            }
            JSONArray rawTopics = data.optJSONArray("topics");
            List<JSONObject> list = new ArrayList<>();
            if (rawTopics != null) {
                for (int i = 0; i < rawTopics.length(); i++) {
                    JSONObject item = rawTopics.optJSONObject(i);
                    if (item != null) list.add(item);
                }
            }
            return new ThoughtListResult(true, false, "ok", list, "");
        } catch (IOException ioErr) {
            return new ThoughtListResult(false, true, "offline_single_brain", Collections.emptyList(),
                    "当前未能连上电脑，暂时无法刷新议题列表。");
        }
    }

    /** Reads full floors, pending verifications, and conclusion via {@code POST /api/exoskeleton/thought} {@code action="read"}. */
    public static ThoughtDetailResult readThoughtTopic(String topicId, DesktopTransportPort transport) {
        String cleanId = safe(topicId);
        if (cleanId.isEmpty()) {
            return new ThoughtDetailResult(false, false, "invalid_request", "", null, null, null, null,
                    "缺少要查看的议题编号。");
        }
        if (transport == null) {
            return new ThoughtDetailResult(false, true, "offline_single_brain", cleanId, null, null, null, null,
                    "当前仅手机单脑在线，电脑未连接，无法刷新该议题详情。");
        }
        JSONObject req = new JSONObject();
        putQuiet(req, "action", "read");
        putQuiet(req, "topicId", cleanId);
        try {
            TransportReply rep = transport.postJson(ROUTE_THOUGHT, req, DEFAULT_CATCHUP_TIMEOUT_MS);
            JSONObject data = extractOkJson(rep);
            if (data == null) {
                return new ThoughtDetailResult(false, false,
                        isRouteNotSupportedReply(rep) ? "route_unsupported" : "failed",
                        cleanId, null, null, null, null,
                        extractReplyError(rep, "暂时无法读取该议题详情。"));
            }
            JSONObject topic = data.optJSONObject("topic");
            JSONArray floors = data.optJSONArray("floors");
            JSONArray pending = data.optJSONArray("pendingVerifications");
            Object conclusion = data.isNull("conclusion") ? null : data.opt("conclusion");
            return new ThoughtDetailResult(true, false, "ok", cleanId, topic, floors, pending, conclusion, "");
        } catch (IOException ioErr) {
            return new ThoughtDetailResult(false, true, "offline_single_brain", cleanId, null, null, null, null,
                    "当前未能连上电脑，暂时无法刷新该议题内容。");
        }
    }

    /** Appends a new floor to a unified thought topic via {@code POST /api/exoskeleton/thought} {@code action="post"}. */
    public static ThoughtPostResult postThoughtReply(
            String topicId,
            String text,
            boolean anonymous,
            String requestId,
            DesktopTransportPort transport
    ) {
        String cleanId = safe(topicId);
        String cleanText = text == null ? "" : text.trim();
        String cleanReqId = safe(requestId);
        if (!cleanReqId.matches("[A-Za-z0-9._:@-]{4,80}")) {
            cleanReqId = "thought_post_" + UUID.randomUUID().toString().replace("-", "").substring(0, 14);
        }
        if (cleanId.isEmpty() || cleanText.isEmpty()) {
            return new ThoughtPostResult(false, false, "invalid_request", cleanId, cleanReqId, "", anonymous,
                    "请提供有效的议题编号和回复正文。");
        }
        if (transport == null) {
            return new ThoughtPostResult(false, true, "offline_single_brain", cleanId, cleanReqId, "", anonymous,
                    "当前仅手机单脑在线，电脑未连接，暂无法向该议题追加新楼。");
        }
        JSONObject body = new JSONObject();
        putQuiet(body, "action", "post");
        putQuiet(body, "topicId", cleanId);
        putQuiet(body, "text", clip(cleanText, 6000));
        putQuiet(body, "anonymous", anonymous);
        putQuiet(body, "requestId", cleanReqId);
        try {
            TransportReply rep = transport.postJson(ROUTE_THOUGHT, body, DEFAULT_DELEGATE_TIMEOUT_MS);
            JSONObject data = extractOkJson(rep);
            if (data != null) {
                if (anonymous && Boolean.FALSE.equals(data.opt("anonymousSupported"))) {
                    return new ThoughtPostResult(false, false, "anonymous_unsupported", cleanId, cleanReqId, "", true,
                            "当前电脑端暂未开启匿名通道，已暂停发送以免暴露身份。");
                }
                JSONObject floorObj = data.optJSONObject("floor");
                String floorId = safe(data.optString("floorId",
                        floorObj != null ? floorObj.optString("id", "") : data.optString("id", "")));
                return new ThoughtPostResult(true, false, "posted", cleanId, cleanReqId, floorId, anonymous,
                        "已向该议题追加新楼并落盘。");
            }
            JSONObject errJson = extractRawJson(rep);
            String errText = extractReplyError(rep, "");
            if (anonymous && isAnonymousUnsupportedPayload(errJson, errText)) {
                return new ThoughtPostResult(false, false, "anonymous_unsupported", cleanId, cleanReqId, "", true,
                        "当前电脑端暂未开启匿名通道，已暂停发送以免暴露身份。");
            }
            if (rep != null && rep.statusCode >= 400 && rep.statusCode < 500) {
                return new ThoughtPostResult(false, false, "failed", cleanId, cleanReqId, "", anonymous,
                        !errText.isEmpty() ? errText : ("议题未接受本次追加（HTTP " + rep.statusCode + "）。"));
            }
            return new ThoughtPostResult(false, false, "outcome_unknown", cleanId, cleanReqId, "", anonymous,
                    "回复已发出但未确认结果（请求号：" + cleanReqId + "），为避免重复未重发，请先刷新核对。");
        } catch (IOException ioErr) {
            return new ThoughtPostResult(false, false, "outcome_unknown", cleanId, cleanReqId, "", anonymous,
                    "回复已发出但未确认结果（请求号：" + cleanReqId + "），为避免重复未重发，请先刷新核对。");
        }
    }

    /** Triggers another deliberation round via {@code POST /api/exoskeleton/thought} {@code action="rethink"}. */
    public static ThoughtPostResult rethinkThoughtTopic(
            String topicId,
            String requestId,
            DesktopTransportPort transport
    ) {
        String cleanId = safe(topicId);
        String cleanReqId = safe(requestId);
        if (!cleanReqId.matches("[A-Za-z0-9._:@-]{4,80}")) {
            cleanReqId = "thought_rethink_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        }
        if (cleanId.isEmpty()) {
            return new ThoughtPostResult(false, false, "invalid_request", "", cleanReqId, "", false,
                    "缺少要重新思考的议题编号。");
        }
        if (transport == null) {
            return new ThoughtPostResult(false, true, "offline_single_brain", cleanId, cleanReqId, "", false,
                    "当前仅手机单脑在线，电脑未连接，暂无法发起新一轮多脑重审。");
        }
        JSONObject body = new JSONObject();
        putQuiet(body, "action", "rethink");
        putQuiet(body, "topicId", cleanId);
        putQuiet(body, "requestId", cleanReqId);
        try {
            TransportReply rep = transport.postJson(ROUTE_THOUGHT, body, DEFAULT_DELEGATE_TIMEOUT_MS);
            JSONObject data = extractOkJson(rep);
            if (data != null) {
                String st = safe(data.optString("status", "running"));
                String floorId = safe(data.optString("floorId", data.optString("roundId", "")));
                return new ThoughtPostResult(true, false, st.isEmpty() ? "running" : st, cleanId, cleanReqId, floorId, false,
                        "已发起新一轮多脑重新思考。");
            }
            if (rep != null && rep.statusCode >= 400 && rep.statusCode < 500) {
                String detail = extractReplyError(rep, "HTTP " + rep.statusCode);
                return new ThoughtPostResult(false, false, "failed", cleanId, cleanReqId, "", false,
                        "电脑端未接受重新思考请求（" + detail + "）。");
            }
            return new ThoughtPostResult(false, false, "outcome_unknown", cleanId, cleanReqId, "", false,
                    "重审请求已发出但未确认结果（请求号：" + cleanReqId + "），为避免重复未重发，请先刷新核对。");
        } catch (IOException ioErr) {
            return new ThoughtPostResult(false, false, "outcome_unknown", cleanId, cleanReqId, "", false,
                    "重审请求已发出但未确认结果（请求号：" + cleanReqId + "），为避免重复未重发，请先刷新核对。");
        }
    }

    private static List<String> extractGroupMemberIds(JSONObject groupObj, List<String> fallback) {
        if (groupObj == null) return fallback == null ? Collections.emptyList() : fallback;
        JSONArray members = groupObj.optJSONArray("members");
        if (members == null || members.length() == 0) {
            return fallback == null ? Collections.emptyList() : fallback;
        }
        List<String> out = new ArrayList<>();
        for (int i = 0; i < members.length(); i++) {
            JSONObject m = members.optJSONObject(i);
            if (m == null) continue;
            String id = safe(m.optString("id", ""));
            if (!id.isEmpty() && !out.contains(id)) out.add(id);
        }
        return out.isEmpty() ? (fallback == null ? Collections.emptyList() : fallback) : out;
    }

    private static JSONObject extractOkJson(TransportReply reply) {
        if (reply == null || !reply.ok || reply.statusCode < 200 || reply.statusCode >= 300) return null;
        JSONObject obj = reply.json != null ? reply.json : parseJsonQuiet(reply.rawBody);
        if (obj == null) return null;
        if (obj.has("ok") && !obj.optBoolean("ok", false)) return null;
        return obj;
    }

    private static String extractPostedMessageId(JSONObject postJson) {
        if (postJson == null) return "";
        String direct = safe(postJson.optString("messageId", ""));
        if (!direct.isEmpty()) return direct;
        JSONObject msg = postJson.optJSONObject("message");
        return msg != null ? safe(msg.optString("id", "")) : "";
    }

    /**
     * Exports the OpenAI function-calling schema for {@link #TOOL_START_MULTI_BRAIN_TOPIC}.
     * Kept separate from {@link #exportOpenAiToolSchemas()} so existing 4-tool contracts remain intact.
     */
    public static JSONObject exportMultiBrainTopicToolSchema() {
        JSONObject props = new JSONObject();
        putQuiet(props, "question", jsonProp("string", "要让多个助手一起思考或讨论的问题与背景"));
        putQuiet(props, "anonymous", jsonProp("boolean", "可选，是否开启匿名身份隔离（与首轮盲评独立），默认 false"));
        putQuiet(props, "blind_first_round", jsonProp("boolean", "可选，是否开启首轮盲评（首轮彼此不可见，与匿名身份独立），默认 false"));
        JSONObject prefModels = jsonProp("array", "可选，希望邀请参与讨论的助手或模型偏好列表，留空自动选择当前在线助手");
        putQuiet(prefModels, "items", jsonProp("string", "助手或模型名，如 codex、antigravity、dsh"));
        putQuiet(props, "preferred_models", prefModels);
        putQuiet(props, "workspace_dir", jsonProp("string", "可选的电脑项目目录；发起免项目自由议题时默认留空即可"));
        putQuiet(props, "preset", jsonProp("string", "可选快捷讨论预设，如 pair（一键双脑首轮盲评并立即开跑）；留空且未指定模型时仅开帖不暗中调模型"));
        return buildOpenAiFunctionSchema(
                TOOL_START_MULTI_BRAIN_TOPIC,
                "免绑定项目发起多脑自由议题或匿名讨论：电脑在线时在讨论区真实建群并落盘首帖，电脑离线时如实说明仅手机单脑在线并给出下一步引导。",
                props,
                Collections.singletonList("question")
        );
    }

    private static JSONObject buildOpenAiFunctionSchema(
            String name,
            String description,
            JSONObject properties,
            List<String> requiredFields
    ) {
        JSONObject params = new JSONObject();
        putQuiet(params, "type", "object");
        putQuiet(params, "properties", properties);
        JSONArray req = new JSONArray();
        for (String field : requiredFields) {
            req.put(field);
        }
        putQuiet(params, "required", req);

        JSONObject fn = new JSONObject();
        putQuiet(fn, "name", name);
        putQuiet(fn, "description", description);
        putQuiet(fn, "parameters", params);

        JSONObject wrapper = new JSONObject();
        putQuiet(wrapper, "type", "function");
        putQuiet(wrapper, "function", fn);
        return wrapper;
    }

    private static JSONObject jsonProp(String type, String description) {
        JSONObject prop = new JSONObject();
        putQuiet(prop, "type", type);
        putQuiet(prop, "description", description);
        return prop;
    }

    private static DocumentReadResult readEncodedText(File file, String format, long size, int budget) throws IOException {
        byte[] b = new byte[(int) Math.min(4096, size)];
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) { in.readFully(b); }
        String signature = new String(b, StandardCharsets.ISO_8859_1);
        if (signature.startsWith("\u00ef\u00bb\u00bf"))
            return decodeText(file, format, size, budget, StandardCharsets.UTF_8, 3);
        if (signature.startsWith("\u00ff\u00fe\u0000\u0000") || signature.startsWith("\u0000\u0000\u00fe\u00ff"))
            return decodeText(file, format, size, budget,
                    Charset.forName(b[0] == 0 ? "UTF-32BE" : "UTF-32LE"), 4);
        if (signature.startsWith("\u00ff\u00fe") || signature.startsWith("\u00fe\u00ff"))
            return decodeText(file, format, size, budget,
                    b[0] == -1 ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE, 2);
        int even = 0, odd = 0;
        for (int i = 0; i + 1 < b.length; i += 2) {
            if (b[i] == 0) even++;
            if (b[i + 1] == 0) odd++;
        }
        if (size % 2 == 0 && Math.max(even, odd) > Math.max(b.length / 20, Math.min(even, odd) * 4))
            return decodeText(file, format, size, budget,
                    odd > even ? StandardCharsets.UTF_16LE : StandardCharsets.UTF_16BE, 0);
        try { return decodeText(file, format, size, budget, StandardCharsets.UTF_8, 0); }
        catch (CharacterCodingException notUtf8) {
            // Validate the entire stream. A GB18030 file can start with many kilobytes of ASCII.
            return decodeText(file, format, size, budget, Charset.forName("GB18030"), 0);
        }
    }

    private static DocumentReadResult decodeText(File file, String format, long size, int budget,
                                                  Charset charset, int bom) throws IOException {
        StringBuilder prefix = new StringBuilder();
        int total = 0;
        int keep = "csv".equals(format) || "json".equals(format) ? Math.max(65536, budget + 1) : budget + 1;
        JsonKeys keys = "json".equals(format) ? new JsonKeys() : null;
        try (FileInputStream in = new FileInputStream(file)) {
            in.getChannel().position(bom);
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(in, charset.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT)))) {
                char[] block = new char[8192];
                int n;
                while ((n = reader.read(block)) >= 0) {
                    if (in.getChannel().position() > MAX_TEXT_FILE_BYTES || Thread.currentThread().isInterrupted())
                        throw new IOException();
                    for (int i = 0; i < n; i++) {
                        if (block[i] == '\0') throw new IOException();
                        if (keys != null) keys.accept(block[i]);
                    }
                    if (prefix.length() < keep) prefix.append(block, 0, Math.min(n, keep - prefix.length()));
                    total += n;
                }
                if (in.getChannel().position() != size || file.length() != size) throw new IOException();
            }
        }
        String text = prefix.toString();
        if (total > budget) {
            if (keys != null && !keys.names.isEmpty())
                text = "字段 " + String.join("、", keys.names) + "\n开头样本\n" + text;
            if ("csv".equals(format)) text = csvSample(text, budget);
        }
        return new DocumentReadResult(true, file.getName(), file.getPath(), format, size, total,
                total > budget, clip(text, budget), "");
    }

    // Streaming structural sample, never materialize the JSON tree or a huge quoted value.
    private static final class JsonKeys {
        final Set<String> names = new LinkedHashSet<>();
        final StringBuilder token = new StringBuilder();
        boolean quoted, escaped, possibleKey;
        void accept(char c) {
            if (names.size() >= 16) return;
            if (quoted) {
                if (!escaped && c == '"') { quoted = false; possibleKey = true; return; }
                if (token.length() < 49) token.append(c);
                escaped = !escaped && c == '\\';
            } else if (!Character.isWhitespace(c)) {
                if (possibleKey && c == ':' && token.length() > 0 && token.length() <= 48)
                    names.add(token.toString());
                possibleKey = false;
                if (c == '"') { token.setLength(0); quoted = true; }
            }
        }
    }

    private static String csvSample(String text, int budget) {
        StringBuilder sample = new StringBuilder("表头 ");
        boolean quoted = false;
        int start = 0, rows = 0;
        for (int i = 0; i <= text.length() && rows < 5; i++) {
            char c = i == text.length() ? '\n' : text.charAt(i);
            if (c == '"') quoted = !quoted;
            if ((c == '\n' || c == '\r') && !quoted) {
                String row = text.substring(start, i).trim();
                start = i + 1;
                if (row.isEmpty()) continue;
                if (rows == 1) sample.append("样本\n");
                sample.append(clip(row, Math.max(16, budget / (rows == 0 ? 2 : 4)))).append('\n');
                rows++;
            }
        }
        return rows == 0 ? text : sample.toString().trim();
    }

    interface PdfPages {
        int count();
        String text(int page) throws IOException;
        String ocr(int page, int timeoutMs) throws IOException;
        default String secondOcr(int page, int timeoutMs) throws IOException { return ""; }
    }

    private static final Pattern PDF_HEADER_FOOTER_LINE = Pattern.compile(
            "^(?:page\\s*\\d+(?:\\s*(?:of|/)\\s*\\d+)?|p\\.?\\s*\\d+|\\d{1,4}\\s*/\\s*\\d{1,4}"
            + "|[-—–·_=\\s]*\\d{1,4}[-—–·_=\\s]*"
            + "|\\d{4}[-/.]\\d{1,2}[-/.]\\d{1,2}(?:\\s+\\d{1,2}:\\d{2}(?::\\d{2})?)?"
            + "|https?://\\S+|www\\.\\S+"
            + "|(?:confidential|internal\\s+use\\s+only|draft|header|footer|copyright\\b.*))$",
            Pattern.CASE_INSENSITIVE);

    /**
     * 判定 PDF 页面原生抽取文本是否仅包含 ASCII 页眉/页脚/页码/日期/URL/乱码而缺失真正正文，
     * 用于避免扫描版或中文嵌入字体 PDF 因页眉含少量 ASCII 文本就直接跳过 OCR 丢失整页中文正文。
     */
    static boolean isLikelyHeaderFooterOrGarbledPdfText(String rawText) {
        String text = safe(rawText);
        if (text.isEmpty()) return true;
        int nonWs = 0;
        int cjkCount = 0;
        int garbledCount = 0;
        int alnumCount = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (Character.isWhitespace(c)) continue;
            nonWs++;
            if (c == '\uFFFD' || (c < 0x20 && c != '\n' && c != '\r' && c != '\t')) {
                garbledCount++;
            } else if (c >= '\u4e00' && c <= '\u9fff') {
                cjkCount++;
                alnumCount++;
            } else if (Character.isLetterOrDigit(c)) {
                alnumCount++;
            }
        }
        if (nonWs == 0) return true;
        if (garbledCount * 5 >= nonWs) return true; // >= 20% 乱码/替换符
        if (cjkCount >= 2) return false; // 已有可读中文正文
        if (alnumCount <= 4) return true; // 极短纯符号/单页码（如 "- 1 -", "P2"）

        String[] lines = text.split("\\r?\\n");
        int nonEmptyLines = 0;
        int headerLikeLines = 0;
        for (String rawLine : lines) {
            String line = rawLine.trim();
            if (line.isEmpty()) continue;
            nonEmptyLines++;
            if (PDF_HEADER_FOOTER_LINE.matcher(line).matches()) {
                headerLikeLines++;
            }
        }
        return nonEmptyLines > 0 && headerLikeLines == nonEmptyLines;
    }

    private static boolean allSimplePagesReadable(List<String> pages) {
        if (pages == null || pages.isEmpty()) return false;
        for (String page : pages) {
            if (isLikelyHeaderFooterOrGarbledPdfText(page)) {
                return false;
            }
        }
        return true;
    }

    private static DocumentReadResult readPdf(Context context, File file, int budget) {
        try {
            List<String> simple = Build.VERSION.SDK_INT < 35 ? simplePdfText(file) : Collections.emptyList();
            if (allSimplePagesReadable(simple)) {
                return readPdfPages(file, budget, new PdfPages() {
                    public int count() { return simple.size(); }
                    public String text(int i) { return simple.get(i); }
                    public String ocr(int i, int timeoutMs) { return ""; }
                });
            }
            try (ParcelFileDescriptor descriptor = ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY);
                 PdfRenderer renderer = new PdfRenderer(descriptor)) {
                return readPdfPages(file, budget, new PdfPages() {
                    public int count() { return renderer.getPageCount(); }
                    public String text(int i) {
                        if (Build.VERSION.SDK_INT < 35)
                            return simple.size() == count() ? simple.get(i) : "";
                        try (PdfRenderer.Page p = renderer.openPage(i)) {
                            StringBuilder text = new StringBuilder();
                            for (android.graphics.pdf.content.PdfPageTextContent part : p.getTextContents()) {
                                text.append(part.getText()).append('\n');
                                if (text.length() > MAX_DOC_CHARS) break;
                            }
                            return text.toString();
                        }
                    }
                    public String ocr(int i, int timeoutMs) {
                        return readBitmap(i, 1600, timeoutMs);
                    }
                    public String secondOcr(int i, int timeoutMs) {
                        return readBitmap(i, 800, timeoutMs);
                    }
                    private String readBitmap(int i, int longEdge, int timeoutMs) {
                        try (PdfRenderer.Page p = renderer.openPage(i)) {
                            int w = p.getWidth(), h = p.getHeight();
                            if (w <= 0 || h <= 0) return "";
                            double scale = (double) longEdge / Math.max(w, h);
                            Bitmap image = Bitmap.createBitmap(Math.max(1, (int) (w * scale)),
                                    Math.max(1, (int) (h * scale)), Bitmap.Config.ARGB_8888);
                            try {
                                image.eraseColor(Color.WHITE);
                                p.render(image, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY);
                                LocalOcrEngine.OcrResult result = LocalOcrEngine.recognizeBitmapSync(context, image, timeoutMs);
                                return result != null && result.ok ? String.join("\n", result.toLineTexts()) : "";
                            } finally { image.recycle(); }
                        }
                    }
                });
            }
        } catch (IOException | RuntimeException e) {
            return pdfError(file, "无法读取 PDF，请检查文件是否加密、损坏或不可访问");
        }
    }

    private static DocumentReadResult pdfError(File file, String reason) {
        return new DocumentReadResult(false, file.getName(), file.getPath(), "pdf", file.length(), 0, false, "", reason);
    }

    private static final int MAX_OCR_REVIEW_ITEMS = 8;
    private static final Pattern SCANNED_NUMBER = Pattern.compile("(?<![A-Za-z0-9])[0-9Oo]{3,32}(?![A-Za-z0-9])");

    private static boolean numericCandidate(String token) {
        boolean zeroLike = false;
        int digits = 0;
        for (int i = 0; i < token.length(); i++) {
            char c = token.charAt(i);
            if (c >= '0' && c <= '9') digits++;
            if (c == '0' || c == 'O' || c == 'o') zeroLike = true;
        }
        return zeroLike && digits >= 2;
    }

    private static boolean mayNeedSecondRead(String text, int visible) {
        Matcher m = SCANNED_NUMBER.matcher(text).region(0, Math.min(text.length(), visible + 1));
        while (m.find() && m.end() <= visible) if (numericCandidate(m.group())) return true;
        return false;
    }

    // Only compare the same line with identical surrounding text. A different line, a
    // changed digit, or a failed read cannot supply a candidate. Never rewrite the primary.
    private static void collectOcrReviews(List<OcrReadingReview> reviews, int page, int offset,
                                          String text, int visible, String second) {
        String[] lines = clip(text, MAX_DOC_CHARS + 1).split("\n", -1);
        String[] other = clip(second, MAX_DOC_CHARS + 1).split("\n", -1);
        int start = 0;
        for (int i = 0; i < lines.length && start < visible && reviews.size() < MAX_OCR_REVIEW_ITEMS; i++) {
            String line = lines[i];
            String comparison = i < other.length ? other[i] : "";
            boolean aligned = !comparison.isEmpty() && line.length() == comparison.length()
                    && line.replace('O', '0').replace('o', '0').equals(comparison.replace('O', '0').replace('o', '0'));
            Matcher m = SCANNED_NUMBER.matcher(line);
            while (reviews.size() < MAX_OCR_REVIEW_ITEMS && m.find() && start + m.end() <= visible) {
                String observed = m.group();
                if (!numericCandidate(observed)) continue;
                String alternate = aligned ? comparison.substring(m.start(), m.end()) : "";
                if (alternate.equals(observed)) alternate = "";
                if (alternate.isEmpty() && observed.indexOf('O') < 0 && observed.indexOf('o') < 0) continue;
                reviews.add(new OcrReadingReview(page, offset + start + m.start(), observed, alternate));
            }
            start += line.length() + 1;
        }
    }

    static DocumentReadResult readPdfPages(File file, int budget, PdfPages pages) {
        int count = pages.count(), scans = 0, total = 0, skipped = 0;
        long end = deadline(30000);
        List<Integer> ocrPages = new ArrayList<>();
        List<OcrReadingReview> reviews = new ArrayList<>();
        int secondReads = 0;
        StringBuilder result = new StringBuilder();
        int i = 0;
        for (; i < count && i < 64 && result.length() < budget && remaining(end) > 300; i++) {
            if (Thread.currentThread().isInterrupted()) break;
            String text = "";
            long scanEnd = 0;
            boolean scanned = false;
            try { text = safe(pages.text(i)); } catch (RuntimeException | IOException ignored) { }
            boolean needsOcrFallback = isLikelyHeaderFooterOrGarbledPdfText(text);
            if (needsOcrFallback && scans < 12 && remaining(end) > 300) {
                scans++;
                int timeout = Math.min(6500, remaining(end));
                scanEnd = deadline(timeout);
                String ocrText = "";
                try { ocrText = safe(pages.ocr(i, timeout)); }
                catch (RuntimeException | IOException ignored) { }
                if (!ocrText.isEmpty() && (text.isEmpty() || !isLikelyHeaderFooterOrGarbledPdfText(ocrText)
                        || ocrText.length() > text.length())) {
                    text = ocrText;
                    scanned = true;
                }
            }
            if (text.isEmpty()) { skipped++; continue; }
            String header = (result.length() > 0 ? "\n\n" : "") + (count > 1 ? "第 " + (i+1) + " 页\n" : "");
            int textOffset = result.length() + header.length();
            String section = header + text;
            total += section.length();
            result.append(clip(section, budget - result.length()));
            int visible = result.length() - textOffset;
            if (scanned && visible > 0) {
                ocrPages.add(i + 1);
                if (reviews.size() < MAX_OCR_REVIEW_ITEMS && mayNeedSecondRead(text, visible)) {
                    String second = "";
                    int remainingMs = Math.min(remaining(end), remaining(scanEnd));
                    if (secondReads < 4 && remainingMs > 300 && !Thread.currentThread().isInterrupted()) {
                        secondReads++;
                        try { second = safe(pages.secondOcr(i, Math.min(1500, remainingMs))); }
                        catch (IOException | RuntimeException ignored) { }
                    }
                    collectOcrReviews(reviews, i + 1, textOffset, text, visible, second);
                }
            }
        }
        if (result.length() == 0) return pdfError(file, "未提取到 PDF 文字，本机离线识别也未返回可读内容");
        return new DocumentReadResult(true, file.getName(), file.getPath(), "pdf", file.length(), total,
                i < count || skipped > 0 || total > result.length(), result.toString(),
                skipped > 0 ? "有 " + skipped + " 页未识别到正文" : "", ocrPages, reviews);
    }

    // On API 26–34 only handle a flat page tree and standard, single-byte Type 1 fonts.
    // A custom encoding, object stream, indirect page tree or encrypted document goes to PdfRenderer.
    private static List<String> simplePdfText(File file) throws IOException {
        if (file.length() > 2 * 1024 * 1024 || file.length() < 16) return Collections.emptyList();
        byte[] bytes = new byte[(int) file.length()];
        try (RandomAccessFile in = new RandomAccessFile(file, "r")) { in.readFully(bytes); }
        String pdf = new String(bytes, StandardCharsets.ISO_8859_1);
        if (!pdf.startsWith("%PDF-") || !pdf.contains("%%EOF") || pdf.contains("/Encrypt")
                || pdf.contains("/ToUnicode") || pdf.contains("/Differences") || pdf.contains("/Type0")
                || pdf.contains("/ObjStm") || pdf.contains("/Prev") || !pdf.contains("/Type1"))
            return Collections.emptyList();
        Map<String, String> objects = new LinkedHashMap<>();
        Matcher object = Pattern.compile("(?m)^[ \\t]*(\\d{1,9})\\s+0\\s+obj\\b").matcher(pdf);
        int from = 0;
        while (object.find(from)) {
            int stop = pdf.indexOf("endobj", object.end());
            if (stop < 0 || objects.size() >= 4000 || objects.put(object.group(1), pdf.substring(object.end(), stop)) != null)
                return Collections.emptyList();
            from = stop + 6;
        }
        Pattern reference = Pattern.compile("(\\d{1,9})\\s+0\\s+R\\b");
        Pattern contentRef = Pattern.compile("/Contents\\s+(\\d{1,9})\\s+0\\s+R\\b");
        Pattern kids = Pattern.compile("/Kids\\s*\\[([^]]+)]");
        List<String> pages = new ArrayList<>();
        int inflated = 0;
        for (String tree : objects.values()) {
            if (!tree.matches("(?s).*?/Type\\s*/Pages\\b.*")) continue;
            Matcher pageList = kids.matcher(tree);
            if (!pages.isEmpty() || !pageList.find()) return Collections.emptyList();
            Matcher ids = reference.matcher(pageList.group(1));
            while (ids.find()) {
                String page = objects.getOrDefault(ids.group(1), "");
                if (!page.matches("(?s).*?/Type\\s*/Page\\b.*") || pages.size() >= 64) return Collections.emptyList();
                Matcher ref = contentRef.matcher(page);
                String obj = ref.find() ? objects.getOrDefault(ref.group(1), "") : "";
                String text = "";
                int start = obj.indexOf("stream"), end = obj.lastIndexOf("endstream");
                if (start >= 0 && end > start + 6) {
                    String header = obj.substring(0, start);
                    start += 6;
                    if (obj.charAt(start) == '\r') start++;
                    if (obj.charAt(start) == '\n') start++;
                    if (!header.contains("/Filter") || header.matches("(?s).*?/Filter\\s*/FlateDecode\\b.*")) {
                        byte[] data = obj.substring(start, end).getBytes(StandardCharsets.ISO_8859_1);
                        try (InputStream raw = new ByteArrayInputStream(data);
                             InputStream decoded = header.contains("/FlateDecode") ? new InflaterInputStream(raw) : raw) {
                            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
                            byte[] block = new byte[8192];
                            int n;
                            while ((n = decoded.read(block)) > 0) {
                                inflated += n;
                                if (inflated > 2 * 1024 * 1024) return Collections.emptyList();
                                buffer.write(block, 0, n);
                            }
                            text = pdfOperators(new String(buffer.toByteArray(), StandardCharsets.ISO_8859_1));
                        } catch (IOException invalid) { return Collections.emptyList(); }
                    }
                }
                pages.add(text);
            }
        }
        return pages;
    }

    private static String pdfOperators(String stream) {
        StringBuilder text = new StringBuilder(), operand = new StringBuilder();
        boolean inText = false;
        for (int i = 0; i < stream.length() && text.length() <= MAX_DOC_CHARS;) {
            char c = stream.charAt(i++);
            if (c == '%') {
                while (i < stream.length() && "\r\n".indexOf(stream.charAt(i)) < 0) i++;
            } else if (c == '(') {
                int depth = 1;
                while (i < stream.length()) {
                    c = stream.charAt(i++);
                    if (c == ')' && --depth == 0) break;
                    if (c == '(') depth++;
                    if (c == '\\' && i < stream.length()) {
                        c = stream.charAt(i++);
                        if (c >= '0' && c <= '7') {
                            int code = c - '0';
                            for (int k = 0; k < 2 && i < stream.length() && stream.charAt(i) >= '0'
                                    && stream.charAt(i) <= '7'; k++) code = code * 8 + stream.charAt(i++) - '0';
                            c = (char) (code & 255);
                        } else if (c == 'n' || c == 'r' || c == 't') c = ' ';
                        else if (c == '\n' || c == '\r') continue;
                    }
                    if ((c < 32 && !Character.isWhitespace(c)) || c >= 127) return "";
                    if (inText) operand.append(c);
                }
                if (depth != 0) return "";
            } else if (c == '<' && inText) {
                int close = stream.indexOf('>', i);
                if (close < 0) return "";
                String hex = stream.substring(i, close).replaceAll("\\s", "");
                if (hex.length() % 2 != 0 || !hex.matches("[a-fA-F0-9]+")) return "";
                for (int j = 0; j < hex.length(); j += 2) {
                    int code = Integer.parseInt(hex.substring(j, j + 2), 16);
                    if (code < 32 || code >= 127) return "";
                    operand.append((char) code);
                }
                i = close + 1;
            } else if (Character.isLetter(c) || c == '\'' || c == '"') {
                int start = i - 1;
                while (i < stream.length() && Character.isLetter(stream.charAt(i))) i++;
                String op = stream.substring(start, i);
                if ("BI".equals(op)) return "";
                if ("BT".equals(op)) inText = true;
                if ("ET".equals(op)) inText = false;
                if (inText && ("Tj".equals(op) || "TJ".equals(op) || "'".equals(op) || "\"".equals(op))) {
                    if (text.length() > 0) text.append('\n');
                    text.append(operand);
                }
                operand.setLength(0);
            }
        }
        return text.toString().trim();
    }

    static String detectDocumentFormat(String fileName) {
        String lower = safe(fileName).toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        if (dot < 0 || dot == lower.length() - 1) {
            return "txt";
        }
        String ext = lower.substring(dot + 1);
        if ("markdown".equals(ext) || "md".equals(ext)) return "md";
        if ("txt".equals(ext) || "log".equals(ext)) return "txt";
        if ("csv".equals(ext) || "tsv".equals(ext)) return "csv";
        if ("json".equals(ext)) return "json";
        if ("pdf".equals(ext)) return "pdf";
        return ext;
    }

    private static boolean isSupportedPlainTextFormat(String format) {
        return "txt".equals(format)
                || "md".equals(format)
                || "csv".equals(format)
                || "json".equals(format);
    }

    private static String urlEncodeUtf8(String value) {
        try {
            return URLEncoder.encode(value, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return value;
        }
    }

    private static JSONObject parseJsonQuiet(String raw) {
        if (raw == null || raw.trim().isEmpty()) return null;
        try {
            return new JSONObject(raw.trim());
        } catch (JSONException e) {
            return null;
        }
    }

    private static void putQuiet(JSONObject obj, String key, Object value) {
        try {
            obj.put(key, value);
        } catch (JSONException ignored) {
            // Safe static keys and non-NaN values never throw in practice.
        }
    }

    private static int clamp(int value, int min, int max) {
        return Math.max(min, Math.min(max, value));
    }

    private static String safe(String s) {
        return s == null ? "" : s.trim();
    }
}
