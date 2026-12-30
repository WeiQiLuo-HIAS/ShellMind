package io.github.shellmind;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 电脑端审批提交、角色对话、待办回信监听、远端状态解析与引擎级原生多宿主 API 客户端：
 * 统一承载 /remote/dialogue、/remote/approve、/remote/replies 与 /api/exoskeleton/mobile/{status,hosts,chat,approve}，
 * 由 {@link ExoRemoteClient} 对外暴露统一门面签名。
 */
final class ExoApprovalAndStatusClient {

    private static final String LOG_AREA = "ApprovalStatus";

    private ExoApprovalAndStatusClient() {}

    static String appendWorkspaceQuery(String relPath, String workspaceDir) {
        if (relPath == null || relPath.isEmpty()) return "";
        String cleanWs = workspaceDir != null ? workspaceDir.trim() : "";
        if (cleanWs.isEmpty() || relPath.contains("workspaceDir=")) return relPath;
        return relPath + (relPath.contains("?") ? "&" : "?") + "workspaceDir=" + ExoRemoteClient.encodeQueryParam(cleanWs);
    }

    static String stripWorkspaceQuery(String relPath) {
        if (relPath == null || !relPath.contains("workspaceDir=")) return relPath;
        String cleaned = relPath.replaceAll("([?&])workspaceDir=[^&]*&?", "$1");
        if (cleaned.endsWith("?") || cleaned.endsWith("&")) {
            cleaned = cleaned.substring(0, cleaned.length() - 1);
        }
        return cleaned;
    }

    static String buildRoleDialogueGetPath(String target, String ticketId, int limit, String workspaceDir) {
        int clampLimit = Math.max(1, Math.min(200, limit <= 0 ? 50 : limit));
        StringBuilder pathSb = new StringBuilder("/remote/dialogue?limit=").append(clampLimit);
        if (target != null && !target.trim().isEmpty()) {
            pathSb.append("&target=").append(ExoRemoteClient.encodeQueryParam(target.trim()));
        }
        if (ticketId != null && !ticketId.trim().isEmpty()) {
            pathSb.append("&ticketId=").append(ExoRemoteClient.encodeQueryParam(ticketId.trim()));
        }
        return appendWorkspaceQuery(pathSb.toString(), workspaceDir);
    }

    static JSONObject sendRoleDialogue(
            Context ctx,
            String target,
            String message,
            String ticketId,
            boolean urgent
    ) {
        ExoRemoteClient.captureAppContext(ctx);
        if (ctx == null) return buildDialogueErrorJson("missing_context");
        String msg = message != null ? message.trim() : "";
        if (msg.isEmpty()) return buildDialogueErrorJson("empty_message");

        String cleanTarget = target != null ? target.trim() : "";
        String cleanTicket = ticketId != null ? ticketId.trim() : "";
        String ws = ConfigManager.getHubWorkspace(ctx);
        String idemKey = "dlg:" + UUID.randomUUID().toString();
        String relPath = appendWorkspaceQuery("/remote/dialogue", ws);

        JSONObject bodyPayload = new JSONObject();
        try {
            bodyPayload.put("target", cleanTarget);
            bodyPayload.put("message", msg);
            if (!cleanTicket.isEmpty()) bodyPayload.put("ticketId", cleanTicket);
            if (!ws.isEmpty()) bodyPayload.put("workspaceDir", ws);
            bodyPayload.put("urgent", urgent);
            bodyPayload.put("actor", "shellmind");
            bodyPayload.put("idempotencyKey", idemKey);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildRoleDialogueBody", err);
        }

        JSONObject relayPayload = new JSONObject();
        try {
            relayPayload.put("path", relPath);
            relayPayload.put("method", "POST");
            relayPayload.put("body", bodyPayload);
            relayPayload.put("target", cleanTarget);
            relayPayload.put("message", msg);
            if (!cleanTicket.isEmpty()) relayPayload.put("ticketId", cleanTicket);
            if (!ws.isEmpty()) relayPayload.put("workspaceDir", ws);
            relayPayload.put("urgent", urgent);
            relayPayload.put("actor", "shellmind");
            relayPayload.put("idempotencyKey", idemKey);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildRoleDialogueRelay", err);
        }

        return executeDialogueWithFallback(ctx, "POST", relPath, bodyPayload, relayPayload);
    }

    static JSONObject fetchRoleDialogue(
            Context ctx,
            String target,
            String ticketId,
            int limit
    ) {
        ExoRemoteClient.captureAppContext(ctx);
        if (ctx == null) return buildDialogueErrorJson("missing_context");

        String ws = ConfigManager.getHubWorkspace(ctx);
        String relPath = buildRoleDialogueGetPath(target, ticketId, limit, ws);

        JSONObject relayPayload = new JSONObject();
        try {
            relayPayload.put("path", relPath);
            relayPayload.put("method", "GET");
            if (!ws.isEmpty()) relayPayload.put("workspaceDir", ws);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildFetchRoleDialogueRelay", err);
        }

        return executeDialogueWithFallback(ctx, "GET", relPath, null, relayPayload);
    }

    static JSONObject buildApprovePayload(String approvalId, boolean approved, String idempotencyKey) {
        String cleanId = approvalId != null ? approvalId.trim() : "";
        String decision = approved ? "approve" : "reject";
        String idem = (idempotencyKey != null && !idempotencyKey.trim().isEmpty())
                ? idempotencyKey.trim()
                : ("apr:" + UUID.randomUUID().toString());
        JSONObject bodyPayload = new JSONObject();
        try {
            bodyPayload.put("approvalId", cleanId);
            bodyPayload.put("decision", decision);
            bodyPayload.put("approved", approved);
            bodyPayload.put("idempotencyKey", idem);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildApprovePayload", err);
        }
        return bodyPayload;
    }

    static boolean isApprovalExpiredOrMissing(JSONObject resp) {
        if (resp == null) return false;
        if (resp.optBoolean("expired", false)) return true;
        if (resp.has("found") && !resp.optBoolean("found", true)) return true;
        JSONObject dataObj = resp.optJSONObject("data");
        if (dataObj != null) {
            if (dataObj.optBoolean("expired", false)) return true;
            if (dataObj.has("found") && !dataObj.optBoolean("found", true)) return true;
        }
        int code = resp.optInt("httpCode", 200);
        if (code == 404 || code == 410) return true;
        String combined = (resp.optString("status", "") + " "
                + resp.optString("error", "") + " "
                + resp.optString("code", "") + " "
                + resp.optString("message", "") + " "
                + (dataObj != null ? (dataObj.optString("status", "") + " " + dataObj.optString("error", "")) : ""))
                .toLowerCase(Locale.ROOT);
        return combined.contains("expired")
                || combined.contains("not_found")
                || combined.contains("not found")
                || combined.contains("已过期")
                || combined.contains("超时")
                || combined.contains("不存在");
    }

    static JSONObject approveRemoteAction(Context ctx, String approvalId, boolean approved) {
        ExoRemoteClient.captureAppContext(ctx);
        if (ctx == null) return buildDialogueErrorJson("missing_context");
        String cleanId = approvalId != null ? approvalId.trim() : "";
        if (cleanId.isEmpty()) return buildDialogueErrorJson("missing_approval_id");
        String decision = approved ? "approve" : "reject";
        String idemKey = "apr:" + UUID.randomUUID().toString();

        JSONObject bodyPayload = buildApprovePayload(cleanId, approved, idemKey);

        JSONObject relayPayload = new JSONObject();
        try {
            relayPayload.put("path", "/remote/approve");
            relayPayload.put("method", "POST");
            relayPayload.put("body", bodyPayload);
            relayPayload.put("approvalId", cleanId);
            relayPayload.put("decision", decision);
            relayPayload.put("approved", approved);
            relayPayload.put("idempotencyKey", idemKey);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildApproveRelayPayload", err);
        }

        return executeDialogueWithFallback(ctx, "POST", "/remote/approve", bodyPayload, relayPayload);
    }

    static void approveRemoteActionAsync(
            Context ctx, String approvalId, boolean approved, ExoRemoteClient.ApprovalActionCallback callback) {
        if (ctx == null || approvalId == null || approvalId.trim().isEmpty()) return;
        final Context appCtx = ctx.getApplicationContext();
        final String cleanId = approvalId.trim();
        Thread t = new Thread(() -> {
            JSONObject resp = approveRemoteAction(appCtx, cleanId, approved);
            boolean expired = isApprovalExpiredOrMissing(resp);
            boolean ok = resp != null && resp.optBoolean("ok", false) && !expired;
            if (ok) {
                CommandCoordinator.dismissApprovalAlert(appCtx, cleanId, approved);
                OverlayHudManager.updateStatus(appCtx,
                        approved ? "已批准电脑执行" : "已拒绝并拦截执行",
                        approved ? "电脑端将继续处理…" : "已拦截本次高危操作");
            } else if (expired) {
                CommandCoordinator.dismissApprovalAlert(appCtx, cleanId, approved);
                OverlayHudManager.updateStatus(appCtx, "审批已超时", "正在自动处理或清理过期审批…");
            } else {
                String err = resp != null ? resp.optString("error", "请求未成功") : "请求未成功";
                OverlayHudManager.updateStatus(appCtx, "审批发送异常", err);
            }
            if (callback != null) {
                try {
                    callback.onApprovalResult(resp, expired);
                } catch (Throwable cbErr) {
                    ExoRemoteClient.logWarn(LOG_AREA, "approvalActionCallback", cbErr);
                }
            }
        }, "sm_exo_approve_" + cleanId.substring(0, Math.min(8, cleanId.length())));
        t.setDaemon(true);
        t.start();
    }

    static JSONObject buildFetchRemoteReplyRelayPayload(String requestId) {
        String cleanReqId = requestId != null ? requestId.trim() : "";
        String relPath = "/remote/replies?requestId=" + ExoRemoteClient.encodeQueryParam(cleanReqId);
        JSONObject relayPayload = new JSONObject();
        try {
            relayPayload.put("path", relPath);
            relayPayload.put("method", "GET");
            relayPayload.put("requestId", cleanReqId);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildFetchReplyRelay", err);
        }
        return relayPayload;
    }

    static JSONObject fetchRemoteReply(Context ctx, String requestId) {
        ExoRemoteClient.captureAppContext(ctx);
        if (ctx == null) return buildDialogueErrorJson("missing_context");
        String cleanReqId = requestId != null ? requestId.trim() : "";
        if (cleanReqId.isEmpty()) return buildDialogueErrorJson("missing_request_id");

        String relPath = "/remote/replies?requestId=" + ExoRemoteClient.encodeQueryParam(cleanReqId);
        JSONObject relayPayload = buildFetchRemoteReplyRelayPayload(cleanReqId);

        return executeDialogueWithFallback(ctx, "GET", relPath, null, relayPayload);
    }

    static void watchPendingReplyAsync(Context app, String requestId) {
        ExoRemoteClient.captureAppContext(app);
        if (app == null || requestId == null || requestId.trim().isEmpty()) return;
        final Context appCtx = app.getApplicationContext();
        final String cleanReqId = requestId.trim();
        if (CommandCoordinator.isDesktopRequestDelivered(cleanReqId)) return;
        if (!ExoRemoteClient.ACTIVE_REPLY_WATCHERS.add(cleanReqId)) return;

        Thread t = new Thread(() -> {
            long startMs = System.currentTimeMillis();
            long deadlineMs = startMs + 5L * 60L * 1000L;
            String lastProgressStep = "";
            try {
                while (!CommandCoordinator.isDesktopRequestDelivered(cleanReqId)) {
                    long now = System.currentTimeMillis();
                    if (now >= deadlineMs) break;
                    long sleepMs = (now - startMs < 30_000L) ? 2500L : 4000L;
                    try {
                        Thread.sleep(sleepMs);
                    } catch (InterruptedException ie) {
                        break;
                    }
                    if (CommandCoordinator.isDesktopRequestDelivered(cleanReqId)) break;

                    JSONObject resp = fetchRemoteReply(appCtx, cleanReqId);
                    if (resp == null || !resp.optBoolean("ok", false)) continue;

                    JSONObject item = resp.optJSONObject("item");
                    if (item == null) {
                        JSONArray items = resp.optJSONArray("items");
                        if (items != null && items.length() > 0) {
                            for (int i = 0; i < items.length(); i++) {
                                JSONObject cand = items.optJSONObject(i);
                                if (cand != null && (cleanReqId.equals(cand.optString("requestId", "")) || items.length() == 1)) {
                                    item = cand;
                                    break;
                                }
                            }
                        }
                    }
                    JSONObject src = item != null ? item : resp;
                    String status = ExoRemoteClient.firstNonEmpty(
                            src.optString("status", ""),
                            resp.optString("status", "")).toLowerCase(Locale.ROOT);
                    boolean isPendingStatus = "pending".equals(status)
                            || (status.isEmpty() && src.optBoolean("pending", resp.optBoolean("pending", false)));
                    if (isPendingStatus) {
                        String progressText = ExoRemoteClient.firstNonEmpty(
                                src.optString("progressText", ""),
                                src.optString("stepText", ""),
                                resp.optString("progressText", ""),
                                resp.optString("stepText", ""));
                        String pendingApprovalId = ExoRemoteClient.firstNonEmpty(
                                src.optString("approvalId", ""),
                                resp.optString("approvalId", ""));
                        String progressKey = progressText + "|" + pendingApprovalId;
                        if ((!progressText.isEmpty() || !pendingApprovalId.isEmpty())
                                && !progressKey.equals(lastProgressStep)) {
                            lastProgressStep = progressKey;
                            String mobileSessionId = ExoRemoteClient.firstNonEmpty(
                                    src.optString("mobileSessionId", ""),
                                    resp.optString("mobileSessionId", ""));
                            boolean backgroundAppActive = src.has("backgroundAppActive")
                                    ? src.optBoolean("backgroundAppActive", false)
                                    : resp.optBoolean("backgroundAppActive", false);
                            String appName = ExoRemoteClient.firstNonEmpty(
                                    src.optString("appName", ""),
                                    resp.optString("appName", ""));
                            String approvalSummary = ExoRemoteClient.firstNonEmpty(
                                    src.optString("approvalSummary", ""),
                                    resp.optString("approvalSummary", ""),
                                    progressText);
                            String humanReason = ExoRemoteClient.firstNonEmpty(
                                    src.optString("humanReason", ""),
                                    resp.optString("humanReason", ""),
                                    approvalSummary);
                            String riskLevel = ExoRemoteClient.firstNonEmpty(
                                    src.optString("riskLevel", ""),
                                    resp.optString("riskLevel", ""));
                            String stepReached = ExoRemoteClient.firstNonEmpty(
                                    src.optString("stepReached", ""),
                                    resp.optString("stepReached", ""),
                                    progressText);
                            CommandCoordinator.onDesktopProgress(
                                    appCtx, cleanReqId, mobileSessionId, progressText, backgroundAppActive, appName,
                                    pendingApprovalId, approvalSummary, humanReason, riskLevel, stepReached);
                        }
                    } else if ("done".equals(status) || "error".equals(status) || "input_required".equals(status)) {
                        boolean replyOk = "done".equals(status) && src.optBoolean("ok", true);
                        String mobileSessionId = ExoRemoteClient.firstNonEmpty(
                                src.optString("mobileSessionId", ""),
                                resp.optString("mobileSessionId", ""));
                        String reply = ExoRemoteClient.firstNonEmpty(
                                src.optString("reply", ""),
                                src.optString("answer", ""),
                                src.optString("summary", ""),
                                src.optString("message", ""),
                                resp.optString("reply", ""),
                                resp.optString("answer", ""));
                        String model = ExoRemoteClient.firstNonEmpty(
                                src.optString("model", ""),
                                resp.optString("model", ""));
                        String tier = ExoRemoteClient.firstNonEmpty(
                                src.optString("tier", ""),
                                src.optString("effectiveTier", ""),
                                resp.optString("tier", ""));
                        String sessionScope = ExoRemoteClient.firstNonEmpty(
                                src.optString("sessionScope", ""),
                                resp.optString("sessionScope", ""));
                        String error = ExoRemoteClient.firstNonEmpty(
                                src.optString("error", ""),
                                resp.optString("error", ""));
                        String failureKind = ExoRemoteClient.firstNonEmpty(
                                src.optString("failureKind", ""),
                                resp.optString("failureKind", ""));
                        String stepReached = ExoRemoteClient.firstNonEmpty(
                                src.optString("stepReached", ""),
                                resp.optString("stepReached", ""));
                        String humanReason = ExoRemoteClient.firstNonEmpty(
                                src.optString("humanReason", ""),
                                resp.optString("humanReason", ""));
                        String handoffPackage = ExoRemoteClient.extractHandoffPackage(appCtx, src, resp);
                        String approvalId = ExoRemoteClient.firstNonEmpty(
                                src.optString("approvalId", ""),
                                resp.optString("approvalId", ""));
                        if (!replyOk || "input_required".equals(status) || "error".equals(status)
                                || !failureKind.isEmpty() || !approvalId.isEmpty()) {
                            failureKind = CommandCoordinator.normalizeFailureKind(
                                    failureKind, approvalId, handoffPackage);
                            if ("input_required".equals(status) && reply.isEmpty() && humanReason.isEmpty()) {
                                reply = !error.isEmpty() ? error : "电脑端需要您进一步确认或接手，请选择下方通道处理。";
                            }
                        }
                        CommandCoordinator.onDesktopAsyncReply(
                                appCtx, cleanReqId, mobileSessionId, replyOk, reply, model, tier, sessionScope, error,
                                failureKind, stepReached, humanReason, handoffPackage, approvalId);
                        break;
                    }
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn(LOG_AREA, "watchPendingReplyAsync", err);
            } finally {
                ExoRemoteClient.ACTIVE_REPLY_WATCHERS.remove(cleanReqId);
            }
        }, "sm_exo_reply_watcher_" + cleanReqId.substring(0, Math.min(8, cleanReqId.length())));
        t.setDaemon(true);
        t.start();
    }

    static JSONObject executeDialogueWithFallback(
            Context ctx,
            String method,
            String relPath,
            JSONObject postBody,
            JSONObject relayPayload
    ) {
        String ephemeralUsb = ExoRemoteClient.trimSlash(ConfigManager.getEphemeralUsbHubUrl());
        String savedLan = ExoRemoteClient.trimSlash(ConfigManager.getHubUrl(ctx));
        String base = !ephemeralUsb.isEmpty() ? ephemeralUsb : savedLan;
        boolean tryingEphemeralUsb = !ephemeralUsb.isEmpty();
        if (base.isEmpty()) {
            String disc = ExoRemoteClient.discoverDesktopExoUrl(ctx);
            if (ExoPairingDiscoveryClient.isDiscoverySuccessText(disc)) {
                base = ExoRemoteClient.trimSlash(ConfigManager.getEffectiveHubUrl(ctx));
                tryingEphemeralUsb = !base.isEmpty() && ConfigManager.isUsbLoopbackUrl(base);
            }
        }
        if (base.isEmpty()) {
            if (MobileCompanionServer.isRunning() && relayPayload != null) {
                JSONObject revResp = MobileCompanionServer.enqueueReverseCommandAndAwait(relayPayload, 10000L);
                JSONObject normalized = normalizeReverseDialogueResponse(revResp);
                if (normalized != null) {
                    return normalized;
                }
            }
            return buildDialogueErrorJson("not_paired_with_desktop");
        }
        String token = ConfigManager.getHubToken(ctx);
        JSONObject directResp = null;
        Throwable firstErr = null;
        try {
            directResp = requestDialogueOnce(base + relPath, method, token, postBody);
            if (directResp.optInt("httpCode", 0) == 404 && relPath.contains("workspaceDir=")) {
                String strippedPath = stripWorkspaceQuery(relPath);
                if (ctx != null) {
                    ConfigManager.saveHubConfig(ctx, null, null, "", null);
                }
                JSONObject cleanedBody = postBody;
                if (postBody != null && postBody.has("workspaceDir")) {
                    try {
                        cleanedBody = new JSONObject(postBody.toString());
                        cleanedBody.remove("workspaceDir");
                    } catch (Throwable cloneErr) {
                        ExoRemoteClient.logWarn(LOG_AREA, "stripWorkspaceFromBody", cloneErr);
                    }
                }
                directResp = requestDialogueOnce(base + strippedPath, method, token, cleanedBody);
                if (relayPayload != null) {
                    try {
                        relayPayload.put("path", strippedPath);
                        relayPayload.remove("workspaceDir");
                    } catch (Throwable relayErr) {
                        ExoRemoteClient.logWarn(LOG_AREA, "stripWorkspaceFromRelay", relayErr);
                    }
                }
            }
            int code = directResp.optInt("httpCode", 200);
            if (code >= 200 && code < 300) {
                ExoRemoteClient.markDesktopOnline();
                return directResp;
            }
            // Allow graceful reverse-relay fallback on HTTP 404 or 5xx (or client transport failure)
            if (code != 404 && code < 500) {
                return directResp;
            }
        } catch (Throwable err) {
            firstErr = err;
            if (tryingEphemeralUsb) {
                ConfigManager.clearEphemeralUsbHubUrl();
                if (!savedLan.isEmpty() && !savedLan.equals(base)) {
                    try {
                        JSONObject lanResp = requestDialogueOnce(savedLan + relPath, method, token, postBody);
                        int lanCode = lanResp.optInt("httpCode", 200);
                        if (lanCode >= 200 && lanCode < 300) {
                            ExoRemoteClient.markDesktopOnline();
                            return lanResp;
                        }
                        directResp = lanResp;
                    } catch (Throwable lanErr) {
                        ExoRemoteClient.logWarn(LOG_AREA, "dialogueLanFallback", lanErr);
                    }
                }
            }
        }

        if (firstErr != null || (directResp != null && directResp.optInt("httpCode", 0) >= 500)) {
            String disc = ExoRemoteClient.discoverDesktopExoUrl(ctx);
            if (ExoPairingDiscoveryClient.isDiscoverySuccessText(disc)) {
                String newBase = ExoRemoteClient.trimSlash(ConfigManager.getEffectiveHubUrl(ctx));
                if (!newBase.isEmpty() && !newBase.equals(base)) {
                    try {
                        JSONObject retryResp = requestDialogueOnce(newBase + relPath, method, token, postBody);
                        int retryCode = retryResp.optInt("httpCode", 200);
                        if (retryCode >= 200 && retryCode < 300) {
                            return retryResp;
                        }
                        directResp = retryResp;
                    } catch (Throwable retryErr) {
                        ExoRemoteClient.logWarn(LOG_AREA, "dialogueRediscoverRetry", retryErr);
                    }
                }
            }
        }

        if (MobileCompanionServer.isRunning() && relayPayload != null) {
            JSONObject revResp = MobileCompanionServer.enqueueReverseCommandAndAwait(relayPayload, 10000L);
            JSONObject normalized = normalizeReverseDialogueResponse(revResp);
            if (normalized != null) {
                return normalized;
            }
        }
        if (directResp != null) {
            return directResp;
        }
        String errMsg = (firstErr != null && firstErr.getMessage() != null)
                ? firstErr.getMessage()
                : (firstErr != null ? firstErr.getClass().getSimpleName() : "request_failed");
        return buildDialogueErrorJson(errMsg);
    }

    private static JSONObject requestDialogueOnce(
            String urlStr,
            String method,
            String token,
            JSONObject postBody
    ) throws Exception {
        Map<String, String> headers = new LinkedHashMap<>();
        if (token != null && !token.isEmpty()) {
            headers.put("Authorization", "Bearer " + token);
        }
        byte[] payloadBytes = null;
        if (!"GET".equals(method) && postBody != null) {
            headers.put("Content-Type", "application/json; charset=UTF-8");
            headers.put("x-workbench-remote", "1");
            payloadBytes = postBody.toString().getBytes(StandardCharsets.UTF_8);
        }
        ExoRemoteClient.HttpWireResponse resp = ExoRemoteClient.executeHttpRequest(
                ExoRemoteClient.sAppContext, urlStr, method, headers, payloadBytes,
                2200, "GET".equals(method) ? 6000 : 8000);
        return parseDialogueResponse(resp);
    }

    static JSONObject normalizeReverseDialogueResponse(JSONObject revResp) {
        if (revResp == null) return null;
        JSONObject dataObj = revResp.optJSONObject("data");
        boolean outerOk = !revResp.has("ok") || revResp.optBoolean("ok", true);
        boolean dataOk = dataObj == null || !dataObj.has("ok") || dataObj.optBoolean("ok", true);
        Object rawStatus = revResp.opt("status");
        int status = (rawStatus instanceof Number)
                ? ((Number) rawStatus).intValue()
                : (outerOk && dataOk ? 200 : 500);
        boolean ok = outerOk && dataOk && status < 400;

        JSONObject out = new JSONObject();
        if (dataObj != null) {
            Iterator<String> it = dataObj.keys();
            while (it.hasNext()) {
                String k = it.next();
                try {
                    out.put(k, dataObj.get(k));
                } catch (Throwable copyErr) {
                    ExoRemoteClient.logWarn(LOG_AREA, "copyReverseDataField:" + k, copyErr);
                }
            }
        }
        // 全字段零丢失透传顶层业务字段（跳过中继信封内部字段 reqId/data 与数字态 HTTP status）
        Iterator<String> topKeys = revResp.keys();
        while (topKeys.hasNext()) {
            String k = topKeys.next();
            if ("data".equals(k) || "reqId".equals(k) || "ok".equals(k)) continue;
            if ("status".equals(k) && !(revResp.opt(k) instanceof String)) continue;
            if (!out.has(k)) {
                try {
                    out.put(k, revResp.get(k));
                } catch (Throwable copyErr) {
                    ExoRemoteClient.logWarn(LOG_AREA, "copyReverseTopField:" + k, copyErr);
                }
            }
        }
        try {
            out.put("ok", ok);
            out.put("httpCode", status);
            out.put("viaReverseRelay", true);
            if (!ok && !out.has("error")) {
                String errTxt = ExoRemoteClient.firstNonEmpty(
                        revResp.optString("error", ""),
                        dataObj != null ? dataObj.optString("error", "") : "",
                        revResp.optString("reply", ""),
                        dataObj != null ? dataObj.optString("reply", "") : "",
                        "HTTP " + status);
                out.put("error", errTxt);
            }
        } catch (Throwable putErr) {
            ExoRemoteClient.logWarn(LOG_AREA, "finalizeReverseDialogueResponse", putErr);
        }
        return out;
    }

    static JSONObject buildDialogueErrorJson(String message) {
        JSONObject err = new JSONObject();
        try {
            err.put("ok", false)
                    .put("httpCode", -1)
                    .put("error", message != null ? message : "unknown");
        } catch (Throwable putErr) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildDialogueErrorJson", putErr);
        }
        return err;
    }

    static JSONObject parseDialogueResponse(ExoRemoteClient.HttpWireResponse resp) throws Exception {
        int code = resp.code;
        boolean isSuccess = code >= 200 && code < 300;
        String body = resp.body;
        JSONObject out = null;
        if (!body.isEmpty()) {
            try {
                out = new JSONObject(body);
            } catch (Throwable parseErr) {
                ExoRemoteClient.logWarn(LOG_AREA, "parseDialogueJsonBody(http=" + code + ")", parseErr);
            }
        }
        if (out == null) {
            out = new JSONObject();
            if (!body.isEmpty()) {
                out.put(isSuccess ? "body" : "error", body);
            }
        }
        if (!out.has("ok")) {
            out.put("ok", isSuccess);
        } else if (!isSuccess) {
            out.put("ok", false);
        }
        out.put("httpCode", code);
        if (!isSuccess && !out.has("error")) {
            out.put("error", body.isEmpty() ? ("HTTP " + code) : body);
        }
        return out;
    }

    static long extractStateLatestSeq(JSONObject state, long fallbackSeq) {
        if (state == null) return fallbackSeq;
        if (state.has("latestSeq") && !state.isNull("latestSeq")) {
            return state.optLong("latestSeq", fallbackSeq);
        }
        JSONObject board = state.optJSONObject("board");
        if (board != null && board.has("latestSeq") && !board.isNull("latestSeq")) {
            return board.optLong("latestSeq", fallbackSeq);
        }
        if (state.has("seq") && !state.isNull("seq")) {
            return state.optLong("seq", fallbackSeq);
        }
        return fallbackSeq;
    }

    static String extractEventKind(JSONObject ev) {
        if (ev == null) return "";
        return ExoRemoteClient.firstNonEmpty(
                ev.optString("kind", ""),
                ev.optString("topic", ""),
                ev.optString("type", ""));
    }

    private static int readCountOrArrayLength(JSONObject obj, String key, int fallback) {
        if (obj == null || key == null || !obj.has(key) || obj.isNull(key)) return fallback;
        Object raw = obj.opt(key);
        if (raw instanceof Number) return Math.max(0, ((Number) raw).intValue());
        if (raw instanceof JSONArray) return ((JSONArray) raw).length();
        if (raw instanceof String) {
            try {
                return Math.max(0, Integer.parseInt(((String) raw).trim()));
            } catch (NumberFormatException nfe) {
                ExoRemoteClient.logWarn(LOG_AREA, "readCountOrArrayLength:" + key, nfe);
            }
        }
        return fallback;
    }

    static List<JSONObject> extractPendingApprovals(JSONObject state) {
        List<JSONObject> out = new ArrayList<>();
        if (state == null) return out;
        Set<String> seenIds = new LinkedHashSet<>();
        JSONObject board = state.optJSONObject("board");
        JSONArray[] sources = new JSONArray[]{
                state.optJSONArray("pendingApprovals"),
                board != null ? board.optJSONArray("pendingApprovals") : null,
                state.optJSONArray("approvals")
        };
        for (JSONArray arr : sources) {
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                JSONObject item = arr.optJSONObject(i);
                if (item == null) continue;
                String status = item.optString("status", "").trim().toLowerCase(Locale.ROOT);
                if ("approved".equals(status) || "rejected".equals(status)
                        || "expired".equals(status) || "resolved".equals(status)
                        || "closed".equals(status) || "decided".equals(status)) {
                    continue;
                }
                String aid = ExoRemoteClient.firstNonEmpty(item.optString("approvalId", ""), item.optString("id", ""));
                if (aid.isEmpty()) continue;
                if (seenIds.add(aid)) {
                    out.add(item);
                }
            }
        }
        return out;
    }

    static ExoRemoteClient.RemoteStateSnapshot parseRemoteState(JSONObject state) {
        if (state == null) {
            return new ExoRemoteClient.RemoteStateSnapshot(0L, "", 0, 0, 0, 0, 0, false,
                    Collections.emptyList(), Collections.emptyList(),
                    Collections.emptyList(), Collections.emptyList());
        }
        long seq = extractStateLatestSeq(state, 0L);
        JSONObject board = state.optJSONObject("board");

        String workspaceName = ExoRemoteClient.firstNonEmpty(
                board != null ? board.optString("workspaceName", "") : "",
                state.optString("workspaceName", ""),
                state.optString("desktopName", ""),
                state.optString("hostName", ""));

        int backlog = readCountOrArrayLength(board, "backlog", readCountOrArrayLength(state, "backlog", -1));
        int inProgress = readCountOrArrayLength(board, "inProgress", readCountOrArrayLength(state, "inProgress", -1));
        int inReview = readCountOrArrayLength(board, "inReview", readCountOrArrayLength(state, "inReview", -1));
        int done = readCountOrArrayLength(board, "done", readCountOrArrayLength(state, "done", -1));

        int busyWorkers = readCountOrArrayLength(board, "busyWorkers", readCountOrArrayLength(state, "busyWorkers", -1));
        if (busyWorkers < 0) {
            JSONArray legacyWorkers = state.optJSONArray("workers");
            if (legacyWorkers == null) legacyWorkers = state.optJSONArray("members");
            if (legacyWorkers == null && state.optJSONObject("swarm") != null) {
                legacyWorkers = state.optJSONObject("swarm").optJSONArray("members");
            }
            busyWorkers = legacyWorkers != null ? legacyWorkers.length() : 0;
        }

        boolean hasBoardSummary = board != null
                || backlog >= 0 || inProgress >= 0 || inReview >= 0 || done >= 0;

        List<JSONObject> activeTickets = new ArrayList<>();
        JSONArray ticketArr = board != null ? board.optJSONArray("activeTickets") : null;
        if (ticketArr == null) ticketArr = state.optJSONArray("activeTickets");
        if (ticketArr == null) ticketArr = state.optJSONArray("tickets");
        if (ticketArr == null) ticketArr = state.optJSONArray("tasks");
        if (ticketArr != null) {
            for (int i = 0; i < ticketArr.length(); i++) {
                JSONObject t = ticketArr.optJSONObject(i);
                if (t != null) activeTickets.add(t);
            }
        }

        List<JSONObject> pendingQuestions = extractPendingQuestions(state);
        List<JSONObject> pendingApprovals = extractPendingApprovals(state);

        List<JSONObject> recentEvents = new ArrayList<>();
        JSONArray eventsArr = state.optJSONArray("events");
        if (eventsArr != null) {
            for (int i = 0; i < eventsArr.length(); i++) {
                JSONObject ev = eventsArr.optJSONObject(i);
                if (ev != null) recentEvents.add(ev);
            }
        }

        return new ExoRemoteClient.RemoteStateSnapshot(
                seq,
                workspaceName,
                Math.max(0, backlog),
                Math.max(0, inProgress),
                Math.max(0, inReview),
                Math.max(0, done),
                Math.max(0, busyWorkers),
                hasBoardSummary,
                activeTickets,
                pendingQuestions,
                pendingApprovals,
                recentEvents
        );
    }

    static List<JSONObject> extractPendingQuestions(JSONObject state) {
        List<JSONObject> out = new ArrayList<>();
        if (state == null) return out;
        Set<String> seenIds = new LinkedHashSet<>();
        JSONObject board = state.optJSONObject("board");

        JSONObject[] openCandidates = new JSONObject[]{
                state.optJSONObject("openQuestion"),
                board != null ? board.optJSONObject("openQuestion") : null
        };
        for (JSONObject q : openCandidates) {
            if (q == null) continue;
            String qid = ExoRemoteClient.firstNonEmpty(q.optString("questionId", ""), q.optString("id", ""));
            if (!qid.isEmpty() && !seenIds.add(qid)) continue;
            out.add(q);
        }

        JSONArray[] questionArrays = new JSONArray[]{
                board != null ? board.optJSONArray("questions") : null,
                state.optJSONArray("questions")
        };
        for (JSONArray questions : questionArrays) {
            if (questions == null) continue;
            for (int i = 0; i < questions.length(); i++) {
                JSONObject qi = questions.optJSONObject(i);
                if (qi == null) continue;
                String status = qi.optString("status", "").trim().toLowerCase(Locale.ROOT);
                if ("answered".equals(status) || "resolved".equals(status) || "closed".equals(status)) continue;
                String qid = ExoRemoteClient.firstNonEmpty(qi.optString("questionId", ""), qi.optString("id", ""));
                if (!qid.isEmpty() && !seenIds.add(qid)) continue;
                out.add(qi);
            }
        }
        if (out.isEmpty()) {
            JSONArray events = state.optJSONArray("events");
            if (events != null) {
                for (int i = events.length() - 1; i >= 0; i--) {
                    JSONObject ev = events.optJSONObject(i);
                    if (ev == null) continue;
                    String evKind = extractEventKind(ev);
                    if ("question.opened".equals(evKind) || "question_opened".equals(evKind)) {
                        out.add(ev.optJSONObject("payload") != null ? ev.optJSONObject("payload") : ev);
                        break;
                    }
                }
            }
        }
        return out;
    }

    static JSONObject extractOpenQuestion(JSONObject state) {
        List<JSONObject> list = extractPendingQuestions(state);
        return list.isEmpty() ? null : list.get(0);
    }

    // ==================== 引擎级原生多宿主 API ====================

    static String checkPairedUsb(Context ctx, ExoHostProfileStore.HostProfile host) {
        if (ctx != null && ConfigManager.isCleanShieldStealthActive(ctx)) return "当前已隐身，没有发起连接。";
        if (host == null || host.token.isEmpty()) return "需要先配对这台电脑。";
        String base = host.usbUrl;
        if (base.isEmpty()) base = "http://127.0.0.1:" + ExoRemoteClient.DEFAULT_ENGINE_PORT;
        if (!ConfigManager.isUsbLoopbackUrl(base)) return "这台电脑没有可用的 USB 地址。";
        int port;
        try {
            port = new URL(base).getPort();
        } catch (Exception e) {
            ExoRemoteClient.logWarn(LOG_AREA, "checkPairedUsb:parseUrl", e);
            return "请检查这台电脑的 USB 地址。";
        }
        if (port < 1024 || port > 65535) return "请检查这台电脑的 USB 端口。";
        String local = "http://127.0.0.1:" + port;
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.executePlainEngineRequest(
                ctx, local, "GET", "/api/exoskeleton/mobile/status",
                null, host.token, ExoHostProfileStore.CHANNEL_USB, 700, 2000);
        if (r.status == 401 || r.status == 403) return "已连到电脑，但配对校验未通过。请检查是否选对电脑。";
        if (!r.ok || !r.data.optBoolean("ok", false)) {
            return "USB 暂未连上。请检查数据线及 USB 授权，在电脑的外骨骼项目目录执行以下命令，再点“只测 USB”。\nnode bin/exo.mjs usb --device-port " + port + " --read-only";
        }
        if (!host.hostId.equals(r.data.optString("hostId", ""))) return "USB 连接的电脑和所选电脑不一致，已停止。";
        return "USB 已连通，电脑身份已核对。仅检测了数据线，没有尝试其他网络。";
    }

    static ExoRemoteClient.EngineStatusResult fetchEngineStatus(Context ctx, ExoHostProfileStore.HostProfile hostProfile) {
        ExoHostProfileStore.HostProfile target = hostProfile != null
                ? hostProfile
                : (ctx != null ? ExoHostProfileStore.getActiveHost(ctx) : null);
        if (target != null && target.hasE2ee()) {
            ExoConnectionResilienceEngine.RaceResult race =
                    ExoRemoteClient.probePairedHostWithHappyEyeballs(ctx, target);
            if (!race.connected || race.winner == null) {
                int status = 0;
                String err = race.diagnostic != null && !race.diagnostic.detail.isEmpty()
                        ? race.diagnostic.detail : "unreachable";
                for (ExoConnectionResilienceEngine.ProbeOutcome att : race.attempts) {
                    if (att != null && att.httpStatus > 0) {
                        status = att.httpStatus;
                        if (status == 401 || status == 403 || status == 400) break;
                    }
                }
                return new ExoRemoteClient.EngineStatusResult(false, status, "", "", "NONE", true,
                        Collections.emptyList(), null, Collections.emptyList(), Collections.emptyList(), err);
            }
            ExoConnectionResilienceEngine.ProbeOutcome w = race.winner;
            JSONObject d = w.payload;
            String hostId = d.optString("hostId", target.hostId);
            String hostName = d.optString("hostName", d.optString("desktopName", target.hostName));
            if (ctx != null && !hostName.trim().isEmpty()) {
                ConfigManager.saveDesktopName(ctx, hostName.trim());
            }
            List<ExoRemoteClient.AgentHostInfo> hosts = parseAgentHostsArray(d.optJSONArray("hosts"));
            ExoRemoteClient.TaskGlassInfo glass = parseTaskGlass(d.optJSONObject("taskGlass"));
            List<ExoRemoteClient.EngineQuestion> questions = parseEngineQuestions(d.optJSONArray("questions"));
            JSONArray resolvedArr = d.optJSONArray("recentlyResolvedApprovals");
            if (resolvedArr == null) resolvedArr = d.optJSONArray("resolvedApprovals");
            if (resolvedArr == null) resolvedArr = d.optJSONArray("resolvedQuestionIds");
            List<String> resolvedIds = parseResolvedApprovalIds(resolvedArr);
            return new ExoRemoteClient.EngineStatusResult(true, w.httpStatus, hostId, hostName,
                    w.candidate.channel, w.encrypted, hosts, glass, questions, resolvedIds, "");
        }
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJson(
                ctx, hostProfile, "GET", "/api/exoskeleton/mobile/status", null);
        if (!r.ok) {
            return new ExoRemoteClient.EngineStatusResult(false, r.status, "", "", r.channelUsed, r.encrypted,
                    Collections.emptyList(), null, Collections.emptyList(), Collections.emptyList(), r.error);
        }
        JSONObject d = r.data;
        if (target != null && !target.hostId.isEmpty()
                && !"legacy-default".equalsIgnoreCase(target.hostId)
                && !"usb-direct".equalsIgnoreCase(target.hostId)) {
            String respHostId = d.optString("hostId", "").trim();
            if (!d.optBoolean("ok", false) || (!respHostId.isEmpty() && !target.hostId.equals(respHostId))) {
                return new ExoRemoteClient.EngineStatusResult(false, r.status, "", "", "NONE", r.encrypted,
                        Collections.emptyList(), null, Collections.emptyList(), Collections.emptyList(),
                        "host_identity_mismatch");
            }
        }
        String hostId = d.optString("hostId", hostProfile != null ? hostProfile.hostId : "");
        String hostName = d.optString("hostName", d.optString("desktopName",
                hostProfile != null ? hostProfile.hostName : ""));
        if (ctx != null && !hostName.trim().isEmpty()) {
            ConfigManager.saveDesktopName(ctx, hostName.trim());
        }
        List<ExoRemoteClient.AgentHostInfo> hosts = parseAgentHostsArray(d.optJSONArray("hosts"));
        ExoRemoteClient.TaskGlassInfo glass = parseTaskGlass(d.optJSONObject("taskGlass"));
        List<ExoRemoteClient.EngineQuestion> questions = parseEngineQuestions(d.optJSONArray("questions"));
        JSONArray resolvedArr = d.optJSONArray("recentlyResolvedApprovals");
        if (resolvedArr == null) resolvedArr = d.optJSONArray("resolvedApprovals");
        if (resolvedArr == null) resolvedArr = d.optJSONArray("resolvedQuestionIds");
        List<String> resolvedIds = parseResolvedApprovalIds(resolvedArr);
        return new ExoRemoteClient.EngineStatusResult(true, r.status, hostId, hostName, r.channelUsed, r.encrypted,
                hosts, glass, questions, resolvedIds, "");
    }

    static ExoRemoteClient.EngineHostsResult fetchEngineHosts(Context ctx, ExoHostProfileStore.HostProfile hostProfile) {
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJson(
                ctx, hostProfile, "GET", "/api/exoskeleton/mobile/hosts", null);
        if (!r.ok) {
            return new ExoRemoteClient.EngineHostsResult(false, r.status, r.channelUsed, r.encrypted, Collections.emptyList(), r.error);
        }
        JSONArray arr = r.data.optJSONArray("hosts");
        if (arr == null && r.data.opt("value") instanceof JSONArray) {
            arr = (JSONArray) r.data.opt("value");
        }
        List<ExoRemoteClient.AgentHostInfo> hosts = parseAgentHostsArray(arr);
        return new ExoRemoteClient.EngineHostsResult(true, r.status, r.channelUsed, r.encrypted, hosts, "");
    }

    static JSONObject engineChatBody(String host, String sid, String workspace, String text, String requestId) {
        JSONObject body = new JSONObject();
        try {
            body.put("targetHostId", host);
            if (sid != null && !sid.trim().isEmpty()) {
                body.put("sessionId", sid.trim());
                body.put("mode", "existing");
                body.put("workspaceDir", workspace == null ? "" : workspace.trim());
                body.put("requestId", requestId);
                body.put("idempotencyKey", requestId);
                body.put("autoActivateIdle", true);
            }
            body.put("text", text != null ? text : "");
            return body;
        } catch (Exception invalid) {
            throw new IllegalArgumentException("无法生成手机投递请求", invalid);
        }
    }

    static ExoRemoteClient.EngineChatResult sendEngineChat(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String targetHostId,
            String sessionId,
            String workspaceDir,
            String text,
            String requestId
    ) {
        String cleanTarget = (targetHostId != null && !targetHostId.trim().isEmpty())
                ? targetHostId.trim() : ExoHostProfileStore.DEFAULT_AGENT_HOST_ID;
        String cleanSid = sessionId != null ? sessionId.trim() : "";
        JSONObject body = engineChatBody(cleanTarget, cleanSid, workspaceDir, text, requestId);
        // 关键发送 POST：通道感知读超时自动放宽至 USB/LAN 26_000ms、REMOTE 32_000ms，高于电脑端同步投递上限
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJson(
                ctx, hostProfile, "POST", "/api/exoskeleton/mobile/chat", body);
        if (!r.ok) {
            return new ExoRemoteClient.EngineChatResult(false, r.status, "", "", "", false, "",
                    r.channelUsed, r.encrypted, Collections.emptyList(), Collections.emptyList(),
                    r.outcomeUnknown, r.error);
        }
        if (ctx != null && ExoHostProfileStore.CHANNEL_REMOTE.equals(r.channelUsed)) {
            try {
                ExoStreamHub.ensureSyncedWithHostState(ctx);
            } catch (Throwable syncErr) {
                ExoRemoteClient.logWarn(LOG_AREA, "ensureStreamSyncedAfterChat", syncErr);
            }
        }
        JSONObject d = r.data;
        MobileDeliveryReceipt receipt = new MobileDeliveryReceipt(d, cleanTarget, cleanSid);
        boolean ok = d.optBoolean("ok", cleanSid.isEmpty()) && receipt.validationError.isEmpty();
        String respHostId = d.optString("hostId", cleanTarget);
        String respHostName = resolveFriendlyAgentHostName(d, respHostId);
        if (respHostName.isEmpty()) {
            respHostName = ExoHostProfileStore.resolveDefaultAgentLabel(respHostId);
        }
        String reply = receipt.displayText(d.optString("reply", d.optString("message", "")));
        boolean queued = receipt.queued;
        String taskId = d.optString("taskId", d.optString("requestId", ""));
        List<ExoRemoteClient.EngineQuestion> questions = parseEngineQuestions(d.optJSONArray("questions"));
        JSONArray memRefArr = d.optJSONArray("memoryRefs");
        if (memRefArr == null) memRefArr = d.optJSONArray("memory_refs");
        List<ExoRemoteClient.MemoryRef> memoryRefs = parseMemoryRefs(memRefArr);
        String err = ok ? "" : (!receipt.validationError.isEmpty() ? receipt.validationError : d.optString("error", "chat_rejected"));
        return new ExoRemoteClient.EngineChatResult(ok, r.status, respHostId, respHostName, reply, queued,
                receipt.deliveryId.isEmpty() ? taskId : receipt.deliveryId,
                r.channelUsed, r.encrypted, questions, memoryRefs, false, err, receipt);
    }

    static ExoRemoteClient.EngineApprovalResult submitEngineApproval(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String questionId,
            String choice,
            String note,
            String seenArtifactVersion,
            String workspaceDir
    ) {
        JSONObject body = new JSONObject();
        try {
            if (workspaceDir != null && !workspaceDir.trim().isEmpty()) body.put("workspaceDir", workspaceDir.trim());
            body.put("questionId", questionId != null ? questionId.trim() : "");
            body.put("choice", choice != null ? choice.trim() : "");
            body.put("note", note != null ? note.trim() : "");
            if (seenArtifactVersion != null && !seenArtifactVersion.trim().isEmpty()) {
                body.put("seenArtifactVersion", seenArtifactVersion.trim());
                body.put("artifactVersion", seenArtifactVersion.trim());
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildSubmitEngineApprovalBody", err);
        }
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJson(
                ctx, hostProfile, "POST", "/api/exoskeleton/mobile/approve", body);
        return parseEngineApprovalResponse(r);
    }

    static ExoRemoteClient.EngineApprovalResult parseEngineApprovalResponse(ExoRemoteClient.EngineJsonResponse r) {
        if (r == null) {
            return new ExoRemoteClient.EngineApprovalResult(false, 0, "", "empty_response", false, false, "error");
        }
        JSONObject d = r.data != null ? r.data : new JSONObject();
        String rawStatus = d.optString("status", "").trim().toLowerCase(Locale.ROOT);
        boolean hasExplicitMatched = d.has("matched");
        boolean hasExplicitResolved = d.has("resolved");
        boolean rawMatched = hasExplicitMatched && d.optBoolean("matched", false);
        boolean rawResolved = hasExplicitResolved && d.optBoolean("resolved", false);
        String msg = d.optString("message", "");
        String bodyErr = d.optString("error", "");

        if (r.status == 404 || "not_found".equals(rawStatus)) {
            return new ExoRemoteClient.EngineApprovalResult(
                    false, r.status, msg,
                    !bodyErr.isEmpty() ? bodyErr : (!r.error.isEmpty() ? r.error : "not_found"),
                    false, false, "not_found");
        }
        if (r.status == 409 || "conflict".equals(rawStatus)) {
            return new ExoRemoteClient.EngineApprovalResult(
                    false, r.status, msg,
                    !bodyErr.isEmpty() ? bodyErr : (!r.error.isEmpty() ? r.error : "conflict"),
                    hasExplicitMatched ? rawMatched : true, false, "conflict");
        }
        if (!r.ok) {
            String errStatus = !rawStatus.isEmpty() ? rawStatus : "error";
            return new ExoRemoteClient.EngineApprovalResult(
                    false, r.status, msg,
                    !bodyErr.isEmpty() ? bodyErr : (!r.error.isEmpty() ? r.error : "approve_failed"),
                    false, false, errStatus);
        }

        boolean bodyOk = d.optBoolean("ok", true);
        if (!bodyOk) {
            String errStatus = !rawStatus.isEmpty() ? rawStatus : (hasExplicitMatched && !rawMatched ? "not_found" : "error");
            return new ExoRemoteClient.EngineApprovalResult(
                    false, r.status, msg,
                    !bodyErr.isEmpty() ? bodyErr : "approve_failed",
                    rawMatched, false, errStatus);
        }

        // 严禁把服务端明确返回 matched=false 或 resolved=false 的 200 响应误判为生效！
        if ((hasExplicitMatched && !rawMatched) || (hasExplicitResolved && !rawResolved)) {
            String errStatus = !rawStatus.isEmpty()
                    ? rawStatus
                    : (hasExplicitMatched && !rawMatched ? "not_found" : "error");
            return new ExoRemoteClient.EngineApprovalResult(
                    false, r.status, msg,
                    !bodyErr.isEmpty() ? bodyErr : errStatus,
                    hasExplicitMatched && rawMatched,
                    false,
                    errStatus);
        }

        if ("applied".equals(rawStatus) || "already_resolved".equals(rawStatus)) {
            return new ExoRemoteClient.EngineApprovalResult(
                    true, r.status,
                    !msg.isEmpty() ? msg : "已提交你的选择",
                    "",
                    hasExplicitMatched ? rawMatched : true,
                    hasExplicitResolved ? rawResolved : true,
                    rawStatus);
        }

        if (hasExplicitResolved && rawResolved) {
            return new ExoRemoteClient.EngineApprovalResult(
                    true, r.status,
                    !msg.isEmpty() ? msg : "已提交你的选择",
                    "",
                    hasExplicitMatched ? rawMatched : true,
                    true,
                    !rawStatus.isEmpty() ? rawStatus : "applied");
        }

        // 兼容老版仅返回 { ok: true, message } 不带 status/matched/resolved 的桌面端
        if (!hasExplicitMatched && !hasExplicitResolved && rawStatus.isEmpty()) {
            return new ExoRemoteClient.EngineApprovalResult(
                    true, r.status,
                    !msg.isEmpty() ? msg : "已提交你的选择",
                    "",
                    true, true, "applied");
        }

        return new ExoRemoteClient.EngineApprovalResult(
                false, r.status, msg,
                !bodyErr.isEmpty() ? bodyErr : (!rawStatus.isEmpty() ? rawStatus : "approve_not_resolved"),
                rawMatched, false, !rawStatus.isEmpty() ? rawStatus : "error");
    }

    static String cleanHumanHostMeta(String raw) {
        if (raw == null) return "";
        String s = MonoIcons.stripColorEmoji(raw).trim();
        if (s.isEmpty()) return "";
        if ((s.startsWith("{") && s.endsWith("}")) || (s.startsWith("[") && s.endsWith("]"))) {
            return "";
        }
        s = ExoRemoteClient.INTERNAL_URL_PATTERN.matcher(s).replaceAll("");
        s = ExoRemoteClient.LOOPBACK_HOST_PATTERN.matcher(s).replaceAll("");
        s = s.replace("{", "").replace("}", "").replaceAll("\\s+", " ").trim();
        if (s.endsWith(":") || s.endsWith("·") || s.endsWith("/")) {
            s = s.substring(0, s.length() - 1).trim();
        }
        return s;
    }

    static String sanitizeProvideLabel(Object rawElement) {
        if (rawElement == null || JSONObject.NULL.equals(rawElement)) return "";
        JSONObject obj = null;
        if (rawElement instanceof JSONObject) {
            obj = (JSONObject) rawElement;
        } else {
            String s = String.valueOf(rawElement).trim();
            if (s.isEmpty()) return "";
            if (s.startsWith("{") && s.endsWith("}")) {
                obj = ExoRemoteClient.parseJsonSafe(s);
                if (obj == null) return "";
            } else {
                String cleaned = cleanHumanHostMeta(s);
                if (cleaned.isEmpty() || cleaned.contains("\":")) return "";
                return cleaned.length() > 36 ? cleaned.substring(0, 35).trim() + "…" : cleaned;
            }
        }
        if (obj != null) {
            String[] keys = {"label", "title", "description", "name", "id"};
            for (String k : keys) {
                String val = obj.optString(k, "").trim();
                if (val.isEmpty()) continue;
                String cleaned = cleanHumanHostMeta(val);
                if (!cleaned.isEmpty() && !cleaned.contains("\":")) {
                    return cleaned.length() > 36 ? cleaned.substring(0, 35).trim() + "…" : cleaned;
                }
            }
        }
        return "";
    }

    static String formatHostSubtitle(ExoRemoteClient.AgentHostInfo item) {
        if (item == null) return "";
        String mode = cleanHumanHostMeta(item.mode);
        List<String> labels = new ArrayList<>();
        for (String p : item.provides) {
            String clean = sanitizeProvideLabel(p);
            if (!clean.isEmpty() && !labels.contains(clean)) {
                labels.add(clean);
            }
        }
        String capSummary = "";
        if (labels.size() == 1) {
            capSummary = labels.get(0);
        } else if (labels.size() == 2 && (labels.get(0).length() + labels.get(1).length()) <= 24) {
            capSummary = labels.get(0) + " / " + labels.get(1);
        } else if (labels.size() >= 2) {
            capSummary = "支持 " + labels.size() + " 项能力";
        }
        if (!mode.isEmpty() && !capSummary.isEmpty()) {
            return mode + " · " + capSummary;
        }
        return !capSummary.isEmpty() ? capSummary : mode;
    }

    static String resolveFriendlyAgentHostName(JSONObject item, String hostId) {
        String cleanId = hostId != null ? hostId.trim() : "";
        if (item == null) {
            return cleanId;
        }
        String[] keys = {"displayName", "display_name", "hostName", "label", "name"};
        String firstNonEmpty = "";
        for (String k : keys) {
            String raw = item.optString(k, "");
            String cleaned = MonoIcons.stripColorEmoji(raw).trim();
            if (cleaned.isEmpty()) continue;
            if (firstNonEmpty.isEmpty()) firstNonEmpty = cleaned;
            if (cleanId.isEmpty() || !cleaned.equalsIgnoreCase(cleanId)) {
                return cleaned;
            }
        }
        return !firstNonEmpty.isEmpty() ? firstNonEmpty : cleanId;
    }

    static List<ExoRemoteClient.AgentHostInfo> parseAgentHostsArray(JSONArray arr) {
        List<ExoRemoteClient.AgentHostInfo> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject item = arr.optJSONObject(i);
            if (item == null) continue;
            String id = item.optString("hostId", item.optString("id", "")).trim();
            if (id.isEmpty()) continue;
            String name = resolveFriendlyAgentHostName(item, id);
            boolean callable = item.optBoolean("callable", true);
            List<String> provides = new ArrayList<>();
            JSONArray pa = item.optJSONArray("provides");
            if (pa != null) {
                for (int j = 0; j < pa.length(); j++) {
                    String pv = sanitizeProvideLabel(pa.opt(j));
                    if (!pv.isEmpty() && !provides.contains(pv)) {
                        provides.add(pv);
                    }
                }
            }
            String mode = cleanHumanHostMeta(item.optString("mode", ""));
            String status = item.optString("status", callable ? "在线" : "离线");
            out.add(new ExoRemoteClient.AgentHostInfo(id, name, callable, provides, mode, status));
        }
        return out;
    }

    static List<ExoRemoteClient.MemoryRef> parseMemoryRefs(JSONArray arr) {
        List<ExoRemoteClient.MemoryRef> out = new ArrayList<>();
        if (arr == null) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            Object raw = arr.opt(i);
            if (raw == null || JSONObject.NULL.equals(raw)) continue;
            if (raw instanceof JSONObject) {
                JSONObject o = (JSONObject) raw;
                String id = o.optString("id", o.optString("cardId", "")).trim();
                String path = o.optString("path", o.optString("remotePath", "")).trim();
                String title = o.optString("title", o.optString("label", "")).trim();
                String summary = o.optString("summary",
                        o.optString("excerpt", o.optString("text", o.optString("content", "")))).trim();
                String category = o.optString("category", o.optString("domain", "")).trim();
                boolean stale = o.optBoolean("stale", false);
                if (id.isEmpty() && path.isEmpty() && title.isEmpty() && summary.isEmpty()) continue;
                String key = !path.isEmpty() ? path : (!id.isEmpty() ? id : (title + "|" + summary));
                if (!seen.add(key)) continue;
                out.add(new ExoRemoteClient.MemoryRef(id, path, title, summary, category, stale));
            } else {
                String s = MonoIcons.stripColorEmoji(String.valueOf(raw)).trim();
                if (s.isEmpty() || !seen.add(s)) continue;
                String path = s.startsWith("cortex/") ? s : "";
                out.add(new ExoRemoteClient.MemoryRef(s, path, s, s, "电脑记忆", false));
            }
        }
        return out;
    }

    static List<String> parseResolvedApprovalIds(JSONArray arr) {
        List<String> out = new ArrayList<>();
        if (arr == null) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < arr.length(); i++) {
            Object raw = arr.opt(i);
            if (raw == null || JSONObject.NULL.equals(raw)) continue;
            String id;
            if (raw instanceof JSONObject) {
                JSONObject o = (JSONObject) raw;
                id = o.optString("questionId", o.optString("approvalId", o.optString("id", ""))).trim();
            } else {
                id = String.valueOf(raw).trim();
            }
            if (!id.isEmpty() && seen.add(id)) {
                out.add(id);
            }
        }
        return out;
    }

    private static ExoRemoteClient.TaskGlassInfo parseTaskGlass(JSONObject obj) {
        if (obj == null) return null;
        boolean active = obj.optBoolean("active", false);
        String hostName = obj.optString("displayName",
                obj.optString("hostName", obj.optString("actor", "")));
        String summary = obj.optString("summary", obj.optString("title", ""));
        String detail = obj.optString("detail", obj.optString("step", ""));
        long elapsedMs = obj.optLong("elapsedMs", 0L);
        int progressMax = obj.optInt("progressMax", obj.optInt("totalSteps", obj.optInt("max", 0)));
        int progressCur = obj.optInt("progressCurrent", obj.optInt("currentStep", obj.optInt("progress", 0)));
        if (!active && summary.isEmpty()) return null;
        return new ExoRemoteClient.TaskGlassInfo(active, hostName, summary, detail, elapsedMs, progressCur, progressMax);
    }

    private static List<ExoRemoteClient.EngineQuestion> parseEngineQuestions(JSONArray arr) {
        List<ExoRemoteClient.EngineQuestion> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            JSONObject q = arr.optJSONObject(i);
            if (q == null) continue;
            String qid = q.optString("questionId", q.optString("id", "")).trim();
            if (qid.isEmpty()) continue;
            String title = q.optString("title", q.optString("question", q.optString("prompt", "")));
            String detail = q.optString("detail", q.optString("context", ""));
            String hostName = q.optString("displayName",
                    q.optString("hostName", q.optString("sourceHost", "")));
            List<String> opts = new ArrayList<>();
            JSONArray oa = q.optJSONArray("options");
            if (oa != null) {
                for (int j = 0; j < oa.length(); j++) {
                    Object rawOpt = oa.opt(j);
                    if (rawOpt instanceof JSONObject) {
                        String lbl = ((JSONObject) rawOpt).optString("label",
                                ((JSONObject) rawOpt).optString("value", "")).trim();
                        if (!lbl.isEmpty()) opts.add(lbl);
                    } else if (rawOpt != null) {
                        String lbl = String.valueOf(rawOpt).trim();
                        if (!lbl.isEmpty()) opts.add(lbl);
                    }
                }
            }
            if (opts.isEmpty()) {
                opts.add("同意继续");
                opts.add("暂不执行");
            }
            String artifactVer = q.optString("artifactVersion", "").trim();
            out.add(new ExoRemoteClient.EngineQuestion(qid, title, detail, hostName, opts, artifactVer, "", q.optString("workspaceDir", "")));
        }
        return out;
    }
}
