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

    private ExoMobileFilesClient() {}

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

    static ExoRemoteClient.DesktopFileDownloadResult downloadDesktopFile(
            Context ctx,
            ExoHostProfileStore.HostProfile hostProfile,
            String fileId
    ) {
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
            return new ExoRemoteClient.DesktopFileDownloadResult(false, fileId, "", "", new byte[0], false, false, err);
        }
        JSONObject d = r.data;
        String b64 = d.optString("dataB64", "").trim();
        if (b64.isEmpty()) {
            return new ExoRemoteClient.DesktopFileDownloadResult(false, fileId, d.optString("name", ""), "", new byte[0], false, false, "文件正文为空");
        }
        try {
            byte[] raw = ExoE2eeCrypto.decodeBase64(b64);
            return new ExoRemoteClient.DesktopFileDownloadResult(
                    true,
                    d.optString("fileId", fileId),
                    d.optString("name", "desktop_file"),
                    d.optString("mime", "application/octet-stream"),
                    raw,
                    d.optBoolean("isImage", false),
                    d.optBoolean("isPdf", false),
                    "");
        } catch (Throwable t) {
            ExoRemoteClient.logWarn(LOG_AREA, "decodeDesktopFileBase64", t);
            return new ExoRemoteClient.DesktopFileDownloadResult(false, fileId, d.optString("name", ""), "", new byte[0], false, false, "解码文件失败：" + t.getMessage());
        }
    }
}
