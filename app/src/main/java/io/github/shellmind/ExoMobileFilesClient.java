package io.github.shellmind;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.UUID;

/**
 * 电脑近期文件与成品回传客户端（/api/exoskeleton/mobile/files/*、/remote/mobile/artifact、/usb-ignite）：
 * 负责电脑近期文件速览/下载、手机拍照与成品上传唤醒，以及 USB 免 Wi-Fi 点亮后台副屏。
 * 由 {@link ExoRemoteClient} 对外暴露统一门面签名。
 */
final class ExoMobileFilesClient {

    private static final String LOG_AREA = "MobileFiles";
    static final int MAX_PREVIEW_DOWNLOAD_BYTES = 12 * 1024 * 1024;

    private ExoMobileFilesClient() {}

    static boolean isHtmlHint(String name, String mime) {
        String lowMime = mime == null ? "" : mime.trim().toLowerCase(java.util.Locale.ROOT);
        if (lowMime.startsWith("text/html") || lowMime.contains("xhtml")) return true;
        String lowName = name == null ? "" : name.trim().toLowerCase(java.util.Locale.ROOT);
        return lowName.endsWith(".html") || lowName.endsWith(".htm");
    }

    static boolean isImageHint(String name, String mime) {
        String lowMime = mime == null ? "" : mime.trim().toLowerCase(java.util.Locale.ROOT);
        if (lowMime.startsWith("image/")) return true;
        String lowName = name == null ? "" : name.trim().toLowerCase(java.util.Locale.ROOT);
        return lowName.endsWith(".png") || lowName.endsWith(".jpg") || lowName.endsWith(".jpeg")
                || lowName.endsWith(".webp") || lowName.endsWith(".gif") || lowName.endsWith(".bmp")
                || lowName.endsWith(".svg");
    }

    static boolean isPdfHint(String name, String mime) {
        String lowMime = mime == null ? "" : mime.trim().toLowerCase(java.util.Locale.ROOT);
        if ("application/pdf".equals(lowMime)) return true;
        String lowName = name == null ? "" : name.trim().toLowerCase(java.util.Locale.ROOT);
        return lowName.endsWith(".pdf");
    }

    private static String extractWorkspaceLeaf(String workspaceDir) {
        if (workspaceDir == null || workspaceDir.trim().isEmpty()) return "";
        String norm = workspaceDir.trim().replace('\\', '/');
        while (norm.endsWith("/") && norm.length() > 1) {
            norm = norm.substring(0, norm.length() - 1);
        }
        int slash = norm.lastIndexOf('/');
        return slash >= 0 ? norm.substring(slash + 1) : norm;
    }

    public static final class PushedPreviewFile {
        public final String fileId;
        public final String name;
        public final String label;
        public final String mime;
        public final long size;
        public final boolean isImage;
        public final boolean isPdf;
        public final boolean isHtml;

        public PushedPreviewFile(
                String fileId,
                String name,
                String label,
                String mime,
                long size,
                boolean isImage,
                boolean isPdf,
                boolean isHtml
        ) {
            this.fileId = fileId != null ? fileId.trim() : "";
            this.name = name != null ? name.trim() : "";
            this.label = label != null ? label.trim() : "";
            this.mime = mime != null && !mime.trim().isEmpty() ? mime.trim() : "application/octet-stream";
            this.size = Math.max(0L, size);
            this.isImage = isImage || isImageHint(this.name, this.mime);
            this.isPdf = isPdf || isPdfHint(this.name, this.mime);
            this.isHtml = isHtml || isHtmlHint(this.name, this.mime);
        }

        public String displayName() {
            if (!label.isEmpty()) return label;
            if (!name.isEmpty()) return name;
            return "推送文件";
        }
    }

    public static final class PushedPreviewItem {
        public final String versionId;
        public final String label;
        public final String kind;
        public final String workspaceDir;
        public final String workspaceName;
        public final String registeredAt;
        public final boolean isCurrent;
        public final boolean isApproved;
        public final String primaryFileId;
        public final String primaryName;
        public final String primaryMime;
        public final long primarySize;
        public final boolean isHtml;
        public final boolean isImage;
        public final boolean isPdf;
        public final List<PushedPreviewFile> files;

        public PushedPreviewItem(
                String versionId,
                String label,
                String kind,
                String workspaceDir,
                String workspaceName,
                String registeredAt,
                boolean isCurrent,
                boolean isApproved,
                String primaryFileId,
                String primaryName,
                String primaryMime,
                long primarySize,
                boolean isHtml,
                boolean isImage,
                boolean isPdf,
                List<PushedPreviewFile> files
        ) {
            this.versionId = versionId != null ? versionId.trim() : "";
            this.label = label != null ? label.trim() : "";
            this.kind = kind != null ? kind.trim().toLowerCase(java.util.Locale.ROOT) : "";
            this.workspaceDir = workspaceDir != null ? workspaceDir.trim() : "";
            String wsName = workspaceName != null ? workspaceName.trim() : "";
            this.workspaceName = !wsName.isEmpty() ? wsName : extractWorkspaceLeaf(this.workspaceDir);
            this.registeredAt = registeredAt != null ? registeredAt.trim() : "";
            this.isCurrent = isCurrent;
            this.isApproved = isApproved;
            List<PushedPreviewFile> safeFiles = files != null
                    ? Collections.unmodifiableList(new ArrayList<>(files))
                    : Collections.emptyList();
            this.files = safeFiles;
            PushedPreviewFile first = !safeFiles.isEmpty() ? safeFiles.get(0) : null;
            this.primaryFileId = (primaryFileId != null && !primaryFileId.trim().isEmpty())
                    ? primaryFileId.trim() : (first != null ? first.fileId : "");
            this.primaryName = (primaryName != null && !primaryName.trim().isEmpty())
                    ? primaryName.trim() : (first != null ? first.name : "");
            this.primaryMime = (primaryMime != null && !primaryMime.trim().isEmpty())
                    ? primaryMime.trim() : (first != null ? first.mime : "application/octet-stream");
            this.primarySize = primarySize > 0L ? primarySize : (first != null ? first.size : 0L);
            this.isHtml = isHtml || (first != null && first.isHtml)
                    || isHtmlHint(this.primaryName, this.primaryMime)
                    || "html".equals(this.kind) || "gallery".equals(this.kind);
            this.isImage = isImage || (first != null && first.isImage)
                    || isImageHint(this.primaryName, this.primaryMime)
                    || "image".equals(this.kind) || "images".equals(this.kind);
            this.isPdf = isPdf || (first != null && first.isPdf)
                    || isPdfHint(this.primaryName, this.primaryMime)
                    || "pdf".equals(this.kind);
        }

        public String displayTitle() {
            if (!label.isEmpty()) return label;
            if (!primaryName.isEmpty()) return primaryName;
            if (!workspaceName.isEmpty()) return workspaceName + " 推送成品";
            return "电脑推送成品";
        }

        public String kindBadgeLabel() {
            if (isHtml) return "交互画廊";
            if (isImage && files.size() > 1) return "图集 · " + files.size() + " 张";
            if (isImage) return "图片";
            if (isPdf) return "PDF";
            if ("markdown".equals(kind) || "table".equals(kind)) return "精排文档";
            return "文档";
        }
    }

    public static final class PushedPreviewsResult {
        public final boolean ok;
        public final List<PushedPreviewItem> items;
        public final String error;
        public final String channelUsed;
        public final boolean encrypted;

        public PushedPreviewsResult(
                boolean ok,
                List<PushedPreviewItem> items,
                String error,
                String channelUsed,
                boolean encrypted
        ) {
            this.ok = ok;
            this.items = items != null
                    ? Collections.unmodifiableList(new ArrayList<>(items))
                    : Collections.emptyList();
            this.error = error != null ? error.trim() : "";
            this.channelUsed = channelUsed != null ? channelUsed.trim() : "";
            this.encrypted = encrypted;
        }
    }

    static String stripDataUriPrefix(String raw) {
        if (raw == null) return "";
        String s = raw.trim();
        if (s.startsWith("data:")) {
            int comma = s.indexOf(',');
            if (comma >= 0 && comma + 1 < s.length()) {
                return s.substring(comma + 1).trim();
            }
        }
        return s;
    }

    static JSONObject uploadMobileArtifact(
            Context ctx,
            String mediaBase64,
            String mimeType,
            String filename,
            String note
    ) {
        ExoRemoteClient.captureAppContext(ctx);
        String rawB64 = stripDataUriPrefix(mediaBase64);
        if (rawB64.isEmpty()) {
            return ExoApprovalAndStatusClient.buildDialogueErrorJson("empty_artifact_payload");
        }
        if (ctx == null) {
            return ExoApprovalAndStatusClient.buildDialogueErrorJson("missing_context");
        }
        String cleanMime = (mimeType != null && !mimeType.trim().isEmpty())
                ? mimeType.trim() : "application/octet-stream";
        String cleanName = filename != null ? filename.trim() : "";
        String cleanNote = note != null ? note.trim() : "";

        JSONObject body = new JSONObject();
        try {
            body.put("mimeType", cleanMime);
            body.put("idempotencyKey", "art:" + UUID.randomUUID().toString());
            String ws = ConfigManager.getHubWorkspace(ctx);
            if (!ws.isEmpty()) body.put("workspaceDir", ws);
            if (!cleanName.isEmpty()) {
                body.put("filename", cleanName);
                body.put("label", cleanName);
            } else if (!cleanNote.isEmpty()) {
                body.put("label", cleanNote);
            }
            if (!cleanNote.isEmpty()) body.put("note", cleanNote);
            body.put("mediaBase64", rawB64);
            if (cleanMime.startsWith("image/")) {
                body.put("imageJpegB64", rawB64);
            } else if (cleanMime.startsWith("audio/")) {
                body.put("audioWavB64", rawB64);
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildUploadArtifactPayload", err);
        }

        return postArtifactBody(ctx, body);
    }

    static JSONObject uploadMobileArtifactInternal(
            Context ctx,
            String imageJpegB64,
            String label,
            String ticketId,
            String note,
            String html,
            boolean wakeCoordinator,
            String wakeText
    ) {
        ExoRemoteClient.captureAppContext(ctx);
        String img = stripDataUriPrefix(imageJpegB64);
        String htmlStr = html != null ? html.trim() : "";
        if (img.isEmpty() && htmlStr.isEmpty()) {
            return ExoApprovalAndStatusClient.buildDialogueErrorJson("empty_artifact_payload");
        }
        if (ctx == null) {
            return ExoApprovalAndStatusClient.buildDialogueErrorJson("missing_context");
        }

        JSONObject body = new JSONObject();
        try {
            body.put("imageJpegB64", img);
            body.put("idempotencyKey", "art:" + UUID.randomUUID().toString());
            if (!img.isEmpty()) {
                body.put("mimeType", "image/jpeg");
            }
            String ws = ConfigManager.getHubWorkspace(ctx);
            if (!ws.isEmpty()) body.put("workspaceDir", ws);
            if (label != null && !label.trim().isEmpty()) body.put("label", label.trim());
            if (ticketId != null && !ticketId.trim().isEmpty()) body.put("ticketId", ticketId.trim());
            if (note != null && !note.trim().isEmpty()) body.put("note", note.trim());
            if (!htmlStr.isEmpty()) body.put("html", htmlStr);
            if (wakeCoordinator) {
                String cleanWake = (wakeText != null && !wakeText.trim().isEmpty())
                        ? wakeText.trim()
                        : ((note != null && !note.trim().isEmpty())
                                ? note.trim()
                                : "我刚用手机传了一张照片进预览窗口，请查看并处理");
                body.put("wakeCoordinator", true);
                body.put("wakeText", cleanWake);
                body.put("wakeTarget", "@coordinator");
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildUploadImagePayload", err);
        }

        return postArtifactBody(ctx, body);
    }

    static ExoRemoteClient.PhotoUploadWakeResult evaluatePhotoUploadWake(
            JSONObject artResp,
            String wakePrompt,
            java.util.function.Supplier<JSONObject> legacyDialogueFallback
    ) {
        boolean uploadOk = artResp != null && artResp.optBoolean("ok", false);
        if (!uploadOk) {
            String err = artResp != null
                    ? ExoRemoteClient.firstNonEmpty(artResp.optString("error", ""), "HTTP " + artResp.optInt("httpCode", -1))
                    : "请检查电脑连接";
            return new ExoRemoteClient.PhotoUploadWakeResult(
                    false, false, artResp, null, wakePrompt, err, "传图失败: " + err);
        }

        if (artResp.has("coordinatorWoken")) {
            boolean woken = artResp.optBoolean("coordinatorWoken", false);
            if (woken) {
                return new ExoRemoteClient.PhotoUploadWakeResult(
                        true, true, artResp, null, wakePrompt, "",
                        "照片已传到电脑预览窗口并通知电脑助手");
            }
            String wakeErr = ExoRemoteClient.firstNonEmpty(
                    artResp.optString("wakeError", ""),
                    artResp.optString("error", ""),
                    "电脑端暂未通知电脑助手");
            return new ExoRemoteClient.PhotoUploadWakeResult(
                    true, false, artResp, null, wakePrompt, wakeErr,
                    "照片已传到电脑预览窗口，但暂未通知电脑助手（" + wakeErr + "）");
        }

        // 兼容不支持原子唤醒的旧版工作台：再调 /remote/dialogue 并严格校验 ok === true
        JSONObject wakeResp = legacyDialogueFallback != null ? legacyDialogueFallback.get() : null;
        boolean wakeOk = wakeResp != null && wakeResp.optBoolean("ok", false);
        if (wakeOk) {
            return new ExoRemoteClient.PhotoUploadWakeResult(
                    true, true, artResp, wakeResp, wakePrompt, "",
                    "照片已传到电脑预览窗口并通知电脑助手");
        }
        String wakeErr = wakeResp != null
                ? ExoRemoteClient.firstNonEmpty(wakeResp.optString("error", ""),
                        wakeResp.optString("reply", ""),
                        "HTTP " + wakeResp.optInt("httpCode", -1))
                : "未收到唤醒确认";
        return new ExoRemoteClient.PhotoUploadWakeResult(
                true, false, artResp, wakeResp, wakePrompt, wakeErr,
                "照片已传到电脑预览窗口，但暂未通知电脑助手（" + wakeErr + "）");
    }

    static ExoRemoteClient.PhotoUploadWakeResult uploadPhotoAndWakeCoordinator(
            Context ctx,
            String imageJpegB64,
            String label,
            String note
    ) {
        String cleanNote = note != null ? note.trim() : "";
        String baseWakeText = cleanNote.isEmpty()
                ? "我刚用手机传了一张照片进预览窗口，请查看并处理"
                : cleanNote;
        JSONObject art = ExoRemoteClient.uploadMobileArtifactAndWake(
                ctx,
                imageJpegB64,
                label,
                "",
                cleanNote.isEmpty() ? label : cleanNote,
                true,
                baseWakeText);
        String wakePrompt = CommandCoordinator.appendArtifactReference(
                baseWakeText,
                art,
                "手机现场传图附件");
        return evaluatePhotoUploadWake(art, wakePrompt, () ->
                ExoRemoteClient.sendRoleDialogue(ctx, "@coordinator", wakePrompt, "", false));
    }

    private static JSONObject postArtifactBody(Context ctx, JSONObject body) {
        if (body != null && !body.has("idempotencyKey")) {
            try {
                body.put("idempotencyKey", "art:" + UUID.randomUUID().toString());
            } catch (Throwable err) {
                ExoRemoteClient.logWarn(LOG_AREA, "attachIdempotencyKey", err);
            }
        }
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
            JSONObject rev = tryReverseArtifactRelay(body);
            if (rev != null) {
                return rev;
            }
            return ExoApprovalAndStatusClient.buildDialogueErrorJson("not_paired_with_desktop");
        }
        String token = ConfigManager.getHubToken(ctx);
        String ws = ConfigManager.getHubWorkspace(ctx);
        JSONObject directResp;
        try {
            directResp = postArtifactOnceWithWorkspaceHeal(ctx, base, token, ws, body);
            int code = directResp.optInt("httpCode", 200);
            if (code >= 200 && code < 300) {
                ExoRemoteClient.markDesktopOnline();
                return directResp;
            }
            if (code != 404 && code < 500) {
                return directResp;
            }
            // HTTP 404 / 5xx 允许平滑降级走反向中继
            JSONObject revOnHttpErr = tryReverseArtifactRelay(body, ConfigManager.getHubWorkspace(ctx));
            if (revOnHttpErr != null) {
                return revOnHttpErr;
            }
            return directResp;
        } catch (IOException firstIoErr) {
            if (tryingEphemeralUsb) {
                ConfigManager.clearEphemeralUsbHubUrl();
                if (!savedLan.isEmpty() && !savedLan.equals(base)) {
                    try {
                        JSONObject lanRes = postArtifactOnceWithWorkspaceHeal(
                                ctx, savedLan, token, ConfigManager.getHubWorkspace(ctx), body);
                        int lanCode = lanRes.optInt("httpCode", 200);
                        if (lanCode >= 200 && lanCode < 300) {
                            ExoRemoteClient.markDesktopOnline();
                            return lanRes;
                        }
                    } catch (Throwable lanErr) {
                        ExoRemoteClient.logWarn(LOG_AREA, "postArtifactLanFallback", lanErr);
                    }
                }
            }
            String disc = ExoRemoteClient.discoverDesktopExoUrl(ctx);
            if (ExoPairingDiscoveryClient.isDiscoverySuccessText(disc)) {
                String newBase = ExoRemoteClient.trimSlash(ConfigManager.getEffectiveHubUrl(ctx));
                String freshWs = ConfigManager.getHubWorkspace(ctx);
                try {
                    JSONObject retryRes = postArtifactOnceWithWorkspaceHeal(ctx, newBase, token, freshWs, body);
                    int retryCode = retryRes.optInt("httpCode", 200);
                    if (retryCode >= 200 && retryCode < 300) {
                        return retryRes;
                    }
                    if (retryCode != 404 && retryCode < 500) {
                        return retryRes;
                    }
                    JSONObject rev = tryReverseArtifactRelay(body, ConfigManager.getHubWorkspace(ctx));
                    if (rev != null) return rev;
                    return retryRes;
                } catch (IOException retryIoErr) {
                    JSONObject rev = tryReverseArtifactRelay(body, ConfigManager.getHubWorkspace(ctx));
                    if (rev != null) {
                        return rev;
                    }
                    String errMsg = retryIoErr.getMessage() != null ? retryIoErr.getMessage() : retryIoErr.getClass().getSimpleName();
                    return ExoApprovalAndStatusClient.buildDialogueErrorJson(errMsg);
                } catch (Throwable retryErr) {
                    ExoRemoteClient.logWarn(LOG_AREA, "postArtifactRetry", retryErr);
                    String errMsg = retryErr.getMessage() != null ? retryErr.getMessage() : retryErr.getClass().getSimpleName();
                    return ExoApprovalAndStatusClient.buildDialogueErrorJson(errMsg);
                }
            }
            JSONObject rev = tryReverseArtifactRelay(body, ConfigManager.getHubWorkspace(ctx));
            if (rev != null) {
                return rev;
            }
            String errMsg = firstIoErr.getMessage() != null ? firstIoErr.getMessage() : firstIoErr.getClass().getSimpleName();
            return ExoApprovalAndStatusClient.buildDialogueErrorJson(errMsg);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "postArtifactBody", err);
            String errMsg = err.getMessage() != null ? err.getMessage() : err.getClass().getSimpleName();
            return ExoApprovalAndStatusClient.buildDialogueErrorJson(errMsg);
        }
    }

    private static JSONObject postArtifactOnceWithWorkspaceHeal(
            Context ctx, String base, String token, String ws, JSONObject body) throws Exception {
        String urlStr = base + "/remote/mobile/artifact"
                + (ws != null && !ws.isEmpty() ? ("?workspaceDir=" + ExoRemoteClient.encodeQueryParam(ws)) : "");
        JSONObject res = ExoRemoteClient.postJsonWithHeaders(urlStr, token, body, 2500, 12000);
        if (ws != null && !ws.isEmpty() && res.optInt("httpCode", 0) == 404) {
            if (ctx != null) {
                ConfigManager.saveHubConfig(ctx, null, null, "", null);
            }
            return ExoRemoteClient.postJsonWithHeaders(base + "/remote/mobile/artifact", token, body, 2500, 12000);
        }
        return res;
    }

    static JSONObject buildArtifactReverseRelayPayload(JSONObject body, String workspaceDir) {
        String effectiveWs = (workspaceDir != null && !workspaceDir.trim().isEmpty())
                ? workspaceDir.trim()
                : (body != null ? body.optString("workspaceDir", "").trim() : "");
        String relPath = ExoApprovalAndStatusClient.appendWorkspaceQuery("/remote/mobile/artifact", effectiveWs);
        JSONObject relayPayload = new JSONObject();
        try {
            relayPayload.put("path", relPath);
            relayPayload.put("method", "POST");
            relayPayload.put("body", body);
            if (!effectiveWs.isEmpty()) {
                relayPayload.put("workspaceDir", effectiveWs);
            }
            if (body != null) {
                for (String k : new String[]{
                        "idempotencyKey", "mimeType", "filename", "label", "note", "ticketId",
                        "wakeCoordinator", "wakeText", "wakeTarget"
                }) {
                    if (body.has(k)) {
                        relayPayload.put(k, body.opt(k));
                    }
                }
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildArtifactReverseRelayPayload", err);
        }
        return relayPayload;
    }

    private static JSONObject tryReverseArtifactRelay(JSONObject body) {
        return tryReverseArtifactRelay(body, body != null ? body.optString("workspaceDir", "") : "");
    }

    private static JSONObject tryReverseArtifactRelay(JSONObject body, String ws) {
        if (!MobileCompanionServer.isRunning() || body == null) return null;
        JSONObject relayPayload = buildArtifactReverseRelayPayload(body, ws);
        JSONObject revResp = MobileCompanionServer.enqueueReverseCommandAndAwait(relayPayload, 16000L);
        return ExoApprovalAndStatusClient.normalizeReverseDialogueResponse(revResp);
    }

    static ExoRemoteClient.UsbIgniteResult requestDesktopUsbIgniteBgDisplay(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile
    ) {
        JSONObject body = new JSONObject();
        try {
            body.put("enableTcpip5555", true);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildUsbIgnitePayload", err);
        }
        ExoRemoteClient.EngineJsonResponse r = ExoRemoteClient.requestEngineJson(
                ctx, hostProfile, "POST", "/api/exoskeleton/mobile/usb-ignite", body);
        return parseUsbIgniteResponse(r);
    }

    static ExoRemoteClient.UsbIgniteResult parseUsbIgniteResponse(ExoRemoteClient.EngineJsonResponse r) {
        if (r == null) {
            return new ExoRemoteClient.UsbIgniteResult(false, 0, "empty_response", "", false, 0, false,
                    "", "电脑端未返回响应，请确认电脑外骨骼服务运行中");
        }
        return parseUsbIgniteJson(r.data, r.status, r.ok, r.error);
    }

    static ExoRemoteClient.UsbIgniteResult parseUsbIgniteJson(
            JSONObject data, int httpStatus, boolean transportOk, String fallbackErr) {
        JSONObject d = data != null ? data : new JSONObject();
        boolean bodyOk = d.optBoolean("ok", false);
        boolean hubAlive = d.optBoolean("hubAlive", false);
        String status = d.optString("status", "").trim();
        String serial = d.optString("serial", "").trim();
        int hubPid = d.optInt("hubPid", 0);
        boolean tcpip = d.optBoolean("tcpip5555Enabled", false);
        String msg = d.optString("message", "").trim();
        String err = d.optString("error", "").trim();
        boolean ok = transportOk && bodyOk && hubAlive;
        if (ok) {
            if (status.isEmpty()) status = "ignited";
            if (msg.isEmpty()) {
                msg = tcpip
                        ? "已通过电脑 USB 免 Wi-Fi 点亮后台副屏（拔线后纯 4G/5G 仍可保持）"
                        : "已通过电脑 USB 免 Wi-Fi 点亮后台副屏";
            }
            return new ExoRemoteClient.UsbIgniteResult(true, httpStatus > 0 ? httpStatus : 200, status, serial,
                    true, hubPid, tcpip, msg, "");
        }
        if (err.isEmpty()) {
            err = fallbackErr != null && !fallbackErr.trim().isEmpty()
                    ? fallbackErr.trim()
                    : "电脑端未能通过 USB 激活后台副屏，请确认已插好数据线并允许 USB 调试";
        }
        if (status.isEmpty()) status = "failed";
        return new ExoRemoteClient.UsbIgniteResult(false, httpStatus, status, serial, hubAlive, hubPid, tcpip, msg, err);
    }

    static ExoRemoteClient.DesktopFileListResult listDesktopRecentFiles(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String query,
            String kind
    ) {
        JSONObject body = new JSONObject();
        try {
            if (query != null && !query.trim().isEmpty()) body.put("query", query.trim());
            if (kind != null && !kind.trim().isEmpty()) body.put("kind", kind.trim());
            body.put("limit", 30);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildListFilesPayload", err);
        }
        ExoRemoteClient.EngineJsonResponse r = PairedUpdate.hasEncryptedUpdateChannel(hostProfile)
                ? ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                        ctx, hostProfile, "POST", "/api/exoskeleton/mobile/files/recent", body, 25_000, true)
                : ExoRemoteClient.requestEngineJsonForRelay(
                        ctx, hostProfile, "POST", "/api/exoskeleton/mobile/files/recent", body, 25_000);
        if (r == null || !r.ok || r.data == null) {
            String err = (r != null && r.data != null)
                    ? r.data.optString("error", r.error)
                    : (r != null ? r.error : "无法读取电脑文件列表");
            return new ExoRemoteClient.DesktopFileListResult(false, Collections.emptyList(), err);
        }
        JSONArray arr = r.data.optJSONArray("files");
        List<ExoRemoteClient.DesktopFileEntry> list = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                String fid = o.optString("fileId", "").trim();
                String name = o.optString("name", "").trim();
                if (fid.isEmpty() || name.isEmpty()) continue;
                list.add(new ExoRemoteClient.DesktopFileEntry(
                        fid,
                        name,
                        o.optString("ext", ""),
                        o.optString("mime", "application/octet-stream"),
                        o.optLong("size", 0L),
                        o.optString("modifiedAt", ""),
                        o.optString("folderLabel", ""),
                        o.optBoolean("isImage", false),
                        o.optBoolean("isPdf", false)
                ));
            }
        }
        return new ExoRemoteClient.DesktopFileListResult(true, list, "", r.channelUsed, r.encrypted);
    }

    static PushedPreviewsResult parsePushedPreviewsJson(
            JSONObject data,
            String channelUsed,
            boolean encrypted,
            String fallbackErr
    ) {
        if (data == null) {
            return new PushedPreviewsResult(false, Collections.emptyList(),
                    fallbackErr != null && !fallbackErr.trim().isEmpty() ? fallbackErr : "无法读取电脑推送成品",
                    channelUsed, encrypted);
        }
        if (data.has("ok") && !data.optBoolean("ok", true)) {
            String err = data.optString("error", fallbackErr != null ? fallbackErr : "无法读取电脑推送成品");
            return new PushedPreviewsResult(false, Collections.emptyList(), err, channelUsed, encrypted);
        }
        JSONArray arr = data.optJSONArray("previews");
        if (arr == null) arr = data.optJSONArray("items");
        List<PushedPreviewItem> out = new ArrayList<>();
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) continue;
                List<PushedPreviewFile> fileList = new ArrayList<>();
                JSONArray fArr = o.optJSONArray("files");
                if (fArr != null) {
                    for (int j = 0; j < fArr.length(); j++) {
                        JSONObject fo = fArr.optJSONObject(j);
                        if (fo == null) continue;
                        String ffid = fo.optString("fileId", fo.optString("id", "")).trim();
                        String fname = fo.optString("name", "").trim();
                        if (ffid.isEmpty() && fname.isEmpty()) continue;
                        fileList.add(new PushedPreviewFile(
                                ffid,
                                fname,
                                fo.optString("label", fo.optString("title", "")),
                                fo.optString("mime", "application/octet-stream"),
                                fo.optLong("size", 0L),
                                fo.optBoolean("isImage", false),
                                fo.optBoolean("isPdf", false),
                                fo.optBoolean("isHtml", false)
                        ));
                    }
                }
                String verId = o.optString("versionId", o.optString("id", "")).trim();
                String primaryFileId = o.optString("primaryFileId", o.optString("fileId", "")).trim();
                if (verId.isEmpty() && primaryFileId.isEmpty() && fileList.isEmpty()) continue;
                out.add(new PushedPreviewItem(
                        verId,
                        o.optString("label", o.optString("title", "")),
                        o.optString("kind", o.optString("type", "")),
                        o.optString("workspaceDir", o.optString("workspace", "")),
                        o.optString("workspaceName", o.optString("projectName", "")),
                        o.optString("registeredAt", o.optString("updatedAt", o.optString("createdAt", ""))),
                        o.optBoolean("isCurrent", o.optBoolean("current", false)),
                        o.optBoolean("isApproved", o.optBoolean("approved", false)),
                        primaryFileId,
                        o.optString("primaryName", o.optString("name", "")),
                        o.optString("primaryMime", o.optString("mime", "")),
                        o.optLong("primarySize", o.optLong("size", 0L)),
                        o.optBoolean("isHtml", false),
                        o.optBoolean("isImage", false),
                        o.optBoolean("isPdf", false),
                        fileList
                ));
            }
        }
        return new PushedPreviewsResult(true, out, "", channelUsed, encrypted);
    }

    static PushedPreviewsResult fetchPushedPreviews(
            Context ctx,
            String workspaceDir,
            int limit
    ) {
        ExoHostProfileStore.HostProfile host = ctx != null
                ? ExoHostProfileStore.getActiveHost(ctx.getApplicationContext())
                : null;
        return fetchPushedPreviews(ctx, host, workspaceDir, limit);
    }

    static PushedPreviewsResult fetchPushedPreviews(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String workspaceDir,
            int limit
    ) {
        if (hostProfile == null || !hostProfile.hasAnyEndpoint()) {
            return new PushedPreviewsResult(false, Collections.emptyList(), "尚未连接电脑", "", false);
        }
        JSONObject body = new JSONObject();
        try {
            if (workspaceDir != null && !workspaceDir.trim().isEmpty()) {
                body.put("workspaceDir", workspaceDir.trim());
            }
            body.put("limit", limit > 0 ? Math.min(limit, 80) : 20);
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildFetchPushedPreviewsPayload", err);
        }
        ExoRemoteClient.EngineJsonResponse r = PairedUpdate.hasEncryptedUpdateChannel(hostProfile)
                ? ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                        ctx, hostProfile, "POST", "/api/exoskeleton/mobile/previews", body, 25_000, true)
                : ExoRemoteClient.requestEngineJsonForRelay(
                        ctx, hostProfile, "POST", "/api/exoskeleton/mobile/previews", body, 25_000);
        if (r == null || !r.ok || r.data == null) {
            String err = (r != null && r.data != null)
                    ? r.data.optString("error", r.error)
                    : (r != null ? r.error : "无法读取电脑推送成品");
            return new PushedPreviewsResult(false, Collections.emptyList(), err,
                    r != null ? r.channelUsed : "", r != null && r.encrypted);
        }
        return parsePushedPreviewsJson(r.data, r.channelUsed, r.encrypted, r.error);
    }

    static ExoRemoteClient.DesktopFileDownloadResult downloadFile(
            Context ctx,
            String fileId
    ) {
        ExoHostProfileStore.HostProfile host = ctx != null
                ? ExoHostProfileStore.getActiveHost(ctx.getApplicationContext())
                : null;
        return downloadDesktopFile(ctx, host, fileId);
    }

    static ExoRemoteClient.DesktopFileDownloadResult downloadDesktopFile(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String fileId
    ) {
        if (hostProfile == null || !hostProfile.hasAnyEndpoint()) {
            return new ExoRemoteClient.DesktopFileDownloadResult(false, fileId, "", "", new byte[0], false, false, false, "尚未连接电脑");
        }
        JSONObject body = new JSONObject();
        try {
            body.put("fileId", fileId != null ? fileId.trim() : "");
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildDownloadFilePayload", err);
        }
        ExoRemoteClient.EngineJsonResponse r = PairedUpdate.hasEncryptedUpdateChannel(hostProfile)
                ? ExoRemoteClient.requestEngineJsonOverPairedE2ee(
                        ctx, hostProfile, "POST", "/api/exoskeleton/mobile/files/download", body, 45_000, true)
                : ExoRemoteClient.requestEngineJsonForRelay(
                        ctx, hostProfile, "POST", "/api/exoskeleton/mobile/files/download", body, 45_000);
        if (r == null || !r.ok || r.data == null || !r.data.optBoolean("ok", false)) {
            String err = (r != null && r.data != null)
                    ? r.data.optString("error", r.error)
                    : (r != null ? r.error : "下载电脑文件失败");
            return new ExoRemoteClient.DesktopFileDownloadResult(false, fileId, "", "", new byte[0], false, false, false, err);
        }
        JSONObject d = r.data;
        String name = d.optString("name", "desktop_file");
        String mime = d.optString("mime", "application/octet-stream");
        boolean isHtml = d.optBoolean("isHtml", isHtmlHint(name, mime));
        boolean isImage = d.optBoolean("isImage", isImageHint(name, mime));
        boolean isPdf = d.optBoolean("isPdf", isPdfHint(name, mime));
        String b64 = d.optString("dataB64", "").trim();
        byte[] raw;
        if (!b64.isEmpty()) {
            if (b64.length() > (MAX_PREVIEW_DOWNLOAD_BYTES * 4L / 3L) + 64L) {
                return new ExoRemoteClient.DesktopFileDownloadResult(false, fileId, name, mime, new byte[0],
                        isImage, isPdf, isHtml, "文件体积超过 12 MB 预览上限");
            }
            try {
                raw = ExoE2eeCrypto.decodeBase64(b64);
            } catch (Throwable t) {
                ExoRemoteClient.logWarn(LOG_AREA, "decodeDesktopFileBase64", t);
                return new ExoRemoteClient.DesktopFileDownloadResult(false, fileId, name, mime, new byte[0],
                        isImage, isPdf, isHtml, "解码文件失败：" + t.getMessage());
            }
        } else {
            String inlineText = d.optString("html", d.optString("content", ""));
            if (inlineText.isEmpty()) {
                return new ExoRemoteClient.DesktopFileDownloadResult(false, fileId, name, mime, new byte[0],
                        isImage, isPdf, isHtml, "文件正文为空");
            }
            raw = inlineText.getBytes(java.nio.charset.StandardCharsets.UTF_8);
        }
        if (raw.length > MAX_PREVIEW_DOWNLOAD_BYTES) {
            return new ExoRemoteClient.DesktopFileDownloadResult(false, fileId, name, mime, new byte[0],
                    isImage, isPdf, isHtml, "文件体积超过 12 MB 预览上限");
        }
        return new ExoRemoteClient.DesktopFileDownloadResult(
                true,
                d.optString("fileId", fileId),
                name,
                mime,
                raw,
                isImage,
                isPdf,
                isHtml,
                "");
    }
}
