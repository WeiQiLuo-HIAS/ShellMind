package io.github.shellmind;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 外置皮层双向记忆同步客户端（/api/exoskeleton/memory/*）：
 * 负责拉取电脑记忆卡、提交手机端新偏好提案与同步标记过期，通过 {@link ExoRemoteClient}
 * 对外保持 100% 兼容静态门面。
 */
final class ExoMemorySyncClient {

    private static final String LOG_AREA = "MemorySync";

    private ExoMemorySyncClient() {}

    static String resolveExoskeletonOriginUrl(String hubUrl) {
        if (hubUrl == null || hubUrl.trim().isEmpty()) return "";
        String norm = ExoRemoteClient.normalizeExoBaseUrl(hubUrl);
        if (norm.isEmpty()) return "";
        try {
            URL u = new URL(norm);
            StringBuilder sb = new StringBuilder();
            sb.append(u.getProtocol().toLowerCase(Locale.ROOT))
                    .append("://")
                    .append(u.getHost());
            if (u.getPort() > 0) {
                sb.append(':').append(u.getPort());
            }
            return sb.toString();
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "resolveExoskeletonOriginUrl", err);
            return "";
        }
    }

    static boolean canSyncDesktopMemory(Context ctx) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)) {
            return false;
        }
        if (ExoHostProfileStore.hasAnyConfiguredHost(ctx)) {
            return true;
        }
        return ConfigManager.isExoPaired(ctx) || ExoRemoteClient.isUsbDirectDetected();
    }

    private static List<DualMemoryVault.MemoryCard> parseMemoryCardsFromEngineJson(JSONObject data) {
        if (data == null) return Collections.emptyList();
        JSONArray wrappedArr = data.optJSONArray("value");
        if (wrappedArr != null) {
            return DualMemoryVault.parseRemoteMemoryCardsJson(wrappedArr.toString());
        }
        return DualMemoryVault.parseRemoteMemoryCardsJson(data.toString());
    }

    private static ExoHostProfileStore.HostProfile resolveMemorySyncHostProfile(Context ctx) {
        if (ctx == null) return null;
        ExoHostProfileStore.HostProfile activeHost = ExoHostProfileStore.getActiveHost(ctx);
        if (activeHost != null && activeHost.hasAnyEndpoint()) {
            return activeHost;
        }
        String usbOrigin = ExoRemoteClient.getLastDetectedUsbOrigin();
        if (usbOrigin.isEmpty()) {
            usbOrigin = ConfigManager.getEphemeralUsbHubUrl();
        }
        if (!usbOrigin.isEmpty()) {
            return new ExoHostProfileStore.HostProfile(
                    "ephemeral-usb",
                    ConfigManager.getDesktopName(ctx),
                    usbOrigin,
                    Collections.emptyList(),
                    Collections.emptyList(),
                    ConfigManager.getHubToken(ctx),
                    "",
                    "",
                    ExoHostProfileStore.DEFAULT_AGENT_HOST_ID);
        }
        return null;
    }

    static ExoRemoteClient.MemoryCardsSyncResult fetchExoskeletonMemoryCards(Context ctx) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new ExoRemoteClient.MemoryCardsSyncResult(false, true, 0, Collections.emptyList(), "offline_or_unpaired");
        }
        // 优先走多通道外骨骼引擎（自动路由 USB / 局域网 / 4G 远程 E2EE），失败时仅对非 E2EE 旧单机配置兼容回退
        ExoHostProfileStore.HostProfile activeHost = resolveMemorySyncHostProfile(ctx);
        if (activeHost != null && activeHost.hasAnyEndpoint()) {
            ExoRemoteClient.EngineJsonResponse er = ExoRemoteClient.requestEngineJson(
                    ctx, activeHost, "GET", "/api/exoskeleton/memory/cards", null);
            if (er.ok) {
                List<DualMemoryVault.MemoryCard> cards = parseMemoryCardsFromEngineJson(er.data);
                return new ExoRemoteClient.MemoryCardsSyncResult(true, false, er.status, cards, "synced");
            }
            if (er.status == 404) {
                return new ExoRemoteClient.MemoryCardsSyncResult(false, true, er.status, Collections.emptyList(), "legacy_hub_404_fallback");
            }
            if (er.status == 401 || er.status == 403 || activeHost.hasE2ee()) {
                return new ExoRemoteClient.MemoryCardsSyncResult(false, true, er.status, Collections.emptyList(),
                        !er.error.isEmpty() ? er.error : ("http_" + er.status));
            }
        }
        if (!ConfigManager.isExoPaired(ctx)) {
            return new ExoRemoteClient.MemoryCardsSyncResult(false, true, 0, Collections.emptyList(), "offline_or_unpaired");
        }
        String hubUrl = ConfigManager.getEffectiveHubUrl(ctx);
        String token = ConfigManager.getHubToken(ctx);
        return fetchExoskeletonMemoryCardsFromUrl(ctx, hubUrl, token);
    }

    static ExoRemoteClient.MemoryCardsSyncResult fetchExoskeletonMemoryCardsFromUrl(
            Context ctx, String hubUrl, String token
    ) {
        String origin = resolveExoskeletonOriginUrl(hubUrl);
        if (origin.isEmpty()) {
            return new ExoRemoteClient.MemoryCardsSyncResult(false, true, 0, Collections.emptyList(), "missing_origin");
        }
        String endpoint = origin + "/api/exoskeleton/memory/cards";
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Accept", "application/json");
        if (token != null && !token.trim().isEmpty()) {
            headers.put("Authorization", "Bearer " + token.trim());
        }
        try {
            ExoRemoteClient.HttpWireResponse resp = ExoRemoteClient.executeHttpRequest(
                    ctx, endpoint, "GET", headers, null, 1800, 3200);
            if (resp.code >= 200 && resp.code < 300) {
                List<DualMemoryVault.MemoryCard> cards = DualMemoryVault.parseRemoteMemoryCardsJson(resp.body);
                return new ExoRemoteClient.MemoryCardsSyncResult(true, false, resp.code, cards, "synced");
            }
            // 旧中枢 404 或未开启接口时静默降级回本地 DualMemoryVault，绝不报错
            return new ExoRemoteClient.MemoryCardsSyncResult(false, true, resp.code, Collections.emptyList(),
                    resp.code == 404 ? "legacy_hub_404_fallback" : ("http_" + resp.code));
        } catch (Throwable t) {
            ExoRemoteClient.logWarn(LOG_AREA, "fetchMemoryCardsFromUrl", t);
            return new ExoRemoteClient.MemoryCardsSyncResult(false, true, 0, Collections.emptyList(),
                    "network_fallback: " + (t.getMessage() != null ? t.getMessage() : "io"));
        }
    }

    static JSONObject buildMemoryMarkStalePayload(
            String remotePath,
            String cardId,
            String cardText,
            boolean stale,
            boolean confirmed,
            String actor
    ) {
        String cleanPath = remotePath != null ? remotePath.trim() : "";
        String cleanId = cardId != null ? cardId.trim() : "";
        if (cleanPath.isEmpty()) cleanPath = cleanId;
        if (cleanId.isEmpty()) cleanId = cleanPath;
        String cleanActor = (actor != null && !actor.trim().isEmpty()) ? actor.trim() : "human";
        JSONObject payload = new JSONObject();
        try {
            payload.put("path", cleanPath);
            payload.put("id", cleanId);
            payload.put("cardId", cleanId);
            payload.put("text", cardText != null ? cardText.trim() : "");
            payload.put("stale", stale);
            payload.put("source", "shellmind-mobile");
            payload.put("actor", cleanActor);
            if (confirmed) {
                payload.put("confirmed", true);
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildMemoryMarkStalePayload", err);
        }
        return payload;
    }

    static ExoRemoteClient.MemoryMarkStaleResult syncMemoryCardMarkStale(
            Context ctx,
            String remotePath,
            String cardId,
            String cardText,
            boolean stale,
            boolean confirmed
    ) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new ExoRemoteClient.MemoryMarkStaleResult(false, true, 0, "offline_or_unpaired");
        }
        // 优先走多通道外骨骼引擎（支持 USB / 局域网 / 4G 远程 E2EE），失败再按安全边界回退旧单机 hubUrl
        ExoHostProfileStore.HostProfile activeHost = resolveMemorySyncHostProfile(ctx);
        if (activeHost != null && activeHost.hasAnyEndpoint()) {
            JSONObject payload = buildMemoryMarkStalePayload(remotePath, cardId, cardText, stale, confirmed, "human");
            ExoRemoteClient.EngineJsonResponse er = ExoRemoteClient.requestEngineJson(
                    ctx, activeHost, "POST", "/api/exoskeleton/memory/mark-stale", payload);
            if (er.ok) {
                return new ExoRemoteClient.MemoryMarkStaleResult(true, false, er.status, "synced");
            }
            if (er.outcomeUnknown) {
                return new ExoRemoteClient.MemoryMarkStaleResult(false, true, er.status, "unknown_timeout");
            }
            if (er.status == 401 || er.status == 403 || er.status == 404 || activeHost.hasE2ee()) {
                return new ExoRemoteClient.MemoryMarkStaleResult(false, true, er.status,
                        er.status == 404 ? "legacy_hub_404_fallback"
                                : (!er.error.isEmpty() ? er.error : ("http_" + er.status)));
            }
        }
        if (!ConfigManager.isExoPaired(ctx)) {
            return new ExoRemoteClient.MemoryMarkStaleResult(false, true, 0, "offline_or_unpaired");
        }
        String hubUrl = ConfigManager.getEffectiveHubUrl(ctx);
        String token = ConfigManager.getHubToken(ctx);
        return syncMemoryCardMarkStaleToUrl(ctx, hubUrl, token, remotePath, cardId, cardText, stale, confirmed);
    }

    static ExoRemoteClient.MemoryMarkStaleResult syncMemoryCardMarkStaleToUrl(
            Context ctx,
            String hubUrl,
            String token,
            String remotePath,
            String cardId,
            String cardText,
            boolean stale,
            boolean confirmed
    ) {
        String origin = resolveExoskeletonOriginUrl(hubUrl);
        if (origin.isEmpty()) {
            return new ExoRemoteClient.MemoryMarkStaleResult(false, true, 0, "missing_origin");
        }
        String endpoint = origin + "/api/exoskeleton/memory/mark-stale";
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("Accept", "application/json");
        if (token != null && !token.trim().isEmpty()) {
            headers.put("Authorization", "Bearer " + token.trim());
        }
        try {
            JSONObject payload = buildMemoryMarkStalePayload(remotePath, cardId, cardText, stale, confirmed, "human");
            ExoRemoteClient.HttpWireResponse resp = ExoRemoteClient.executeHttpRequest(
                    ctx, endpoint, "POST", headers,
                    payload.toString().getBytes(StandardCharsets.UTF_8), 1800, 3200);
            if (resp.code >= 200 && resp.code < 300) {
                return new ExoRemoteClient.MemoryMarkStaleResult(true, false, resp.code, "synced");
            }
            // 旧中枢 404 时静默退回本地，绝不报错
            return new ExoRemoteClient.MemoryMarkStaleResult(false, true, resp.code,
                    resp.code == 404 ? "legacy_hub_404_fallback" : ("http_" + resp.code));
        } catch (Throwable t) {
            ExoRemoteClient.logWarn(LOG_AREA, "syncMemoryCardMarkStaleToUrl", t);
            return new ExoRemoteClient.MemoryMarkStaleResult(false, true, 0,
                    "network_fallback: " + (t.getMessage() != null ? t.getMessage() : "io"));
        }
    }

    /**
     * 按记忆领域映射到桌面端外置皮层合法相对路径（符合 cortex/store.mjs 规范，拒绝空 path 导致 400）。
     */
    static String resolveMemoryProposalPath(String domain) {
        String raw = domain != null ? domain.trim().toLowerCase(Locale.ROOT) : "";
        if (raw.isEmpty()
                || "mobile".equals(raw)
                || "mobile-notes".equals(raw)
                || "notes".equals(raw)
                || "mobile-preferences".equals(raw)
                || "preferences".equals(raw)
                || "preference".equals(raw)) {
            return "domains/mobile-notes.md";
        }
        if ("work".equals(raw) || "engineering".equals(raw) || "code".equals(raw) || "project".equals(raw)) {
            return "domains/work.md";
        }
        if ("life".equals(raw) || "personal".equals(raw) || "daily".equals(raw)) {
            return "domains/life.md";
        }
        if ("research".equals(raw) || "study".equals(raw) || "chemistry".equals(raw)) {
            return "domains/research.md";
        }
        String slug = raw.replaceAll("[^a-z0-9_-]+", "-")
                .replaceAll("-{2,}", "-")
                .replaceAll("^-+|-+$", "");
        if (slug.isEmpty() || "00_index".equals(slug) || "archive".equals(slug)) {
            return "domains/mobile-notes.md";
        }
        if (slug.length() > 40) {
            slug = slug.substring(0, 40).replaceAll("-+$", "");
        }
        return slug.isEmpty() ? "domains/mobile-notes.md" : ("domains/" + slug + ".md");
    }

    private static String extractProposeErrorDetail(JSONObject bodyJson, String fallbackErr, int httpCode) {
        String detail = "";
        if (bodyJson != null) {
            detail = ExoRemoteClient.firstNonEmpty(
                    bodyJson.optString("error", ""),
                    bodyJson.optString("message", ""),
                    bodyJson.optString("reason", ""));
        }
        if (detail.isEmpty() && fallbackErr != null && !fallbackErr.trim().isEmpty()) {
            detail = fallbackErr.trim();
        }
        if (httpCode >= 400) {
            return detail.isEmpty()
                    ? ("http_" + httpCode)
                    : (detail.startsWith("http_") || detail.startsWith("HTTP ") ? detail : ("HTTP " + httpCode + ": " + detail));
        }
        return !detail.isEmpty() ? detail : "propose_failed";
    }

    static final class MemorySourceProvenance {
        final String sourceRoomId;
        final String sourceThreadId;
        final String sourceMessageId;

        MemorySourceProvenance(String sourceRoomId, String sourceThreadId, String sourceMessageId) {
            this.sourceRoomId = sourceRoomId != null ? sourceRoomId.trim() : "";
            this.sourceThreadId = sourceThreadId != null ? sourceThreadId.trim() : "";
            this.sourceMessageId = sourceMessageId != null ? sourceMessageId.trim() : "";
        }

        boolean isEmpty() {
            return sourceRoomId.isEmpty() && sourceThreadId.isEmpty() && sourceMessageId.isEmpty();
        }
    }

    static JSONObject buildMemoryProposePayload(String domain, String title, String content) {
        return buildMemoryProposePayload(domain, title, content, null);
    }

    static JSONObject buildMemoryProposePayload(
            String domain,
            String title,
            String content,
            MemorySourceProvenance provenance
    ) {
        String cleanDomain = (domain != null && !domain.trim().isEmpty()) ? domain.trim() : "mobile-preferences";
        String cleanTitle = (title != null && !title.trim().isEmpty()) ? title.trim() : "手机端偏好记录";
        String cleanContent = content != null ? content.trim() : "";
        String targetPath = resolveMemoryProposalPath(cleanDomain);
        JSONObject payload = new JSONObject();
        try {
            payload.put("path", targetPath);
            payload.put("mode", "append");
            payload.put("domain", cleanDomain);
            payload.put("title", cleanTitle);
            payload.put("content", cleanContent);
            payload.put("summary", cleanContent);
            payload.put("source", "shellmind-mobile");
            payload.put("actor", "human");
            if (provenance != null && !provenance.isEmpty()) {
                if (!provenance.sourceRoomId.isEmpty()) {
                    payload.put("sourceRoomId", provenance.sourceRoomId);
                }
                if (!provenance.sourceThreadId.isEmpty()) {
                    payload.put("sourceThreadId", provenance.sourceThreadId);
                }
                if (!provenance.sourceMessageId.isEmpty()) {
                    payload.put("sourceMessageId", provenance.sourceMessageId);
                }
            }
        } catch (Throwable err) {
            ExoRemoteClient.logWarn(LOG_AREA, "buildMemoryProposePayload", err);
        }
        return payload;
    }

    static ExoRemoteClient.MemoryProposeResult proposeMemoryCardToDesktopUrl(
            Context ctx,
            String hubUrl,
            String token,
            String domain,
            String title,
            String content
    ) {
        return proposeMemoryCardToDesktopUrl(ctx, hubUrl, token, domain, title, content, null);
    }

    static ExoRemoteClient.MemoryProposeResult proposeMemoryCardToDesktopUrl(
            Context ctx,
            String hubUrl,
            String token,
            String domain,
            String title,
            String content,
            MemorySourceProvenance provenance
    ) {
        if (content == null || content.trim().isEmpty()) {
            return new ExoRemoteClient.MemoryProposeResult(false, true, 0, "empty_content");
        }
        String origin = resolveExoskeletonOriginUrl(hubUrl);
        if (origin.isEmpty()) {
            return new ExoRemoteClient.MemoryProposeResult(false, true, 0, "missing_origin");
        }
        String endpoint = origin + "/api/exoskeleton/memory/propose";
        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Content-Type", "application/json; charset=UTF-8");
        headers.put("Accept", "application/json");
        if (token != null && !token.trim().isEmpty()) {
            headers.put("Authorization", "Bearer " + token.trim());
        }
        try {
            JSONObject payload = buildMemoryProposePayload(domain, title, content, provenance);
            ExoRemoteClient.HttpWireResponse resp = ExoRemoteClient.executeHttpRequest(
                    ctx, endpoint, "POST", headers,
                    payload.toString().getBytes(StandardCharsets.UTF_8), 2000, 3500);
            JSONObject bodyJson = ExoRemoteClient.parseJsonSafe(resp.body);
            if (resp.code >= 200 && resp.code < 300) {
                boolean rejectedInBody = bodyJson != null
                        && (bodyJson.optBoolean("blocked", false)
                        || (bodyJson.has("ok") && !bodyJson.optBoolean("ok", true)));
                if (rejectedInBody) {
                    return new ExoRemoteClient.MemoryProposeResult(false, false, resp.code,
                            extractProposeErrorDetail(bodyJson, "rejected", resp.code));
                }
                return new ExoRemoteClient.MemoryProposeResult(true, false, resp.code, "proposed");
            }
            if (resp.code == 404) {
                return new ExoRemoteClient.MemoryProposeResult(false, true, 404, "legacy_hub_404_fallback");
            }
            // HTTP 4xx/5xx（含 400/401/403/500）返回真实失败结果与错误文案，绝不静默吞掉
            return new ExoRemoteClient.MemoryProposeResult(false, false, resp.code,
                    extractProposeErrorDetail(bodyJson, resp.body, resp.code));
        } catch (Throwable t) {
            ExoRemoteClient.logWarn(LOG_AREA, "proposeMemoryCardToDesktopUrl", t);
            return new ExoRemoteClient.MemoryProposeResult(false, true, 0,
                    "network_fallback: " + (t.getMessage() != null ? t.getMessage() : "io"));
        }
    }

    static ExoRemoteClient.MemoryProposeResult proposeMemoryCardToDesktop(
            Context ctx,
            String domain,
            String title,
            String content
    ) {
        return proposeMemoryCardToDesktop(ctx, domain, title, content, null);
    }

    static ExoRemoteClient.MemoryProposeResult proposeMemoryCardToDesktop(
            Context ctx,
            String domain,
            String title,
            String content,
            String sourceRoomId,
            String sourceThreadId,
            String sourceMessageId
    ) {
        return proposeMemoryCardToDesktop(
                ctx, domain, title, content,
                new MemorySourceProvenance(sourceRoomId, sourceThreadId, sourceMessageId));
    }

    static ExoRemoteClient.MemoryProposeResult proposeMemoryCardToDesktop(
            Context ctx,
            String domain,
            String title,
            String content,
            MemorySourceProvenance provenance
    ) {
        if (ctx == null || ConfigManager.isCleanShieldStealthActive(ctx)) {
            return new ExoRemoteClient.MemoryProposeResult(false, true, 0, "offline_or_unpaired");
        }
        if (content == null || content.trim().isEmpty()) {
            return new ExoRemoteClient.MemoryProposeResult(false, true, 0, "empty_content");
        }
        // 优先走多通道外骨骼引擎（自动路由 USB / 局域网 / 4G 远程 E2EE），失败再按安全边界回退旧单机 hubUrl
        ExoHostProfileStore.HostProfile activeHost = resolveMemorySyncHostProfile(ctx);
        if (activeHost != null && activeHost.hasAnyEndpoint()) {
            JSONObject payload = buildMemoryProposePayload(domain, title, content, provenance);
            ExoRemoteClient.EngineJsonResponse er = ExoRemoteClient.requestEngineJson(
                    ctx, activeHost, "POST", "/api/exoskeleton/memory/propose", payload);
            if (er.ok) {
                boolean rejectedInBody = er.data != null
                        && (er.data.optBoolean("blocked", false)
                        || (er.data.has("ok") && !er.data.optBoolean("ok", true)));
                if (rejectedInBody) {
                    return new ExoRemoteClient.MemoryProposeResult(false, false, er.status,
                            extractProposeErrorDetail(er.data, er.error, er.status));
                }
                return new ExoRemoteClient.MemoryProposeResult(true, false, er.status, "proposed");
            }
            if (er.outcomeUnknown) {
                return new ExoRemoteClient.MemoryProposeResult(false, false, er.status, "unknown_timeout");
            }
            if (er.status == 404) {
                return new ExoRemoteClient.MemoryProposeResult(false, true, 404, "legacy_hub_404_fallback");
            }
            // 任何来自桌面端的 4xx/5xx 错误必须如实返回错误码与详情，绝不跌落覆盖或静默吞 400！
            if (er.status >= 400) {
                return new ExoRemoteClient.MemoryProposeResult(false, false, er.status,
                        extractProposeErrorDetail(er.data, er.error, er.status));
            }
            if (activeHost.hasE2ee()) {
                return new ExoRemoteClient.MemoryProposeResult(false, true, er.status,
                        !er.error.isEmpty() ? er.error : ("http_" + er.status));
            }
        }
        if (!ConfigManager.isExoPaired(ctx)) {
            return new ExoRemoteClient.MemoryProposeResult(false, true, 0, "offline_or_unpaired");
        }
        String hubUrl = ConfigManager.getEffectiveHubUrl(ctx);
        String token = ConfigManager.getHubToken(ctx);
        return proposeMemoryCardToDesktopUrl(ctx, hubUrl, token, domain, title, content, provenance);
    }

    static void proposeMemoryCardToDesktopAsync(
            Context ctx,
            String domain,
            String title,
            String content
    ) {
        proposeMemoryCardToDesktopAsync(ctx, domain, title, content, null);
    }

    static void proposeMemoryCardToDesktopAsync(
            Context ctx,
            String domain,
            String title,
            String content,
            MemorySourceProvenance provenance
    ) {
        if (ctx == null || content == null || content.trim().isEmpty()) return;
        final Context appCtx = ctx.getApplicationContext() != null ? ctx.getApplicationContext() : ctx;
        if (!canSyncDesktopMemory(appCtx)) {
            return;
        }
        ExoRemoteClient.BOOTSTRAP_SYNC_EXECUTOR.execute(() -> {
            try {
                ExoRemoteClient.MemoryProposeResult res = proposeMemoryCardToDesktop(
                        appCtx, domain, title, content, provenance);
                if (res != null && !res.synced && res.httpCode >= 400) {
                    ExoRemoteClient.logWarn(LOG_AREA, "proposeMemoryCardToDesktopAsync",
                            new RuntimeException("http=" + res.httpCode + " msg=" + res.message));
                }
            } catch (Throwable err) {
                ExoRemoteClient.logWarn(LOG_AREA, "proposeMemoryCardToDesktopAsync", err);
            }
        });
    }
}
