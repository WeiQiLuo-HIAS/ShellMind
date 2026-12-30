package io.github.shellmind;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.Proxy;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 外骨骼多模型容灾路由器 (AiRouterClient)：
 * 1. 6s 超时 / 503 / 429 自动无感降级瀑布流：首选模型 ➔ gemini-2.5-flash ➔ gemini-2.0-flash ➔ gemini-2.5-flash-lite；
 * 2. AUTO 大小脑思考深度自适应（简单动作走 LOW 秒回，多步跨应用/排障走 HIGH/XHIGH）；
 * 3. 双协议原生兼容：Google Gemini (:generateContent) + OpenAI/DeepSeek/SiliconFlow (/chat/completions) 工具调用无缝互转；
 * 4. 物理工具收束 (RoleConfinement)：敏感收银台/密码界面从物理 Schema 上摘除 UI 点击工具；
 * 5. 会话首轮冻结「本机资产卡」+「USER.md」前缀，保障 96%+ KV Cache 命中率。
 */
public class AiRouterClient {

    public static class RouteResponse {
        public final JSONObject normalizedGeminiResponse;
        public final String actualModelUsed;
        public final boolean degraded;

        public RouteResponse(JSONObject normalizedGeminiResponse, String actualModelUsed, boolean degraded) {
            this.normalizedGeminiResponse = normalizedGeminiResponse;
            this.actualModelUsed = actualModelUsed;
            this.degraded = degraded;
        }
    }

    public static class UnsupportedModalityException extends Exception {
        public final String modality;
        public UnsupportedModalityException(String modality, String message) {
            super(message);
            this.modality = modality;
        }
    }

    /** SSE 流式文本回调接口（兼容 OpenAI stream:true 与 Gemini streamGenerateContent?alt=sse）。 */
    public interface StreamListener {
        void onDelta(String textChunk);

        void onComplete(String fullText);

        void onError(String err);
    }

    /** 单行 SSE 事件解析结果（纯静态无副作用，便于单元测试）。 */
    public static final class SseParseResult {
        public static final SseParseResult EMPTY = new SseParseResult("", "", false);

        public final String deltaText;
        public final String thoughtChunk;
        public final boolean done;

        public SseParseResult(String deltaText, String thoughtChunk, boolean done) {
            this.deltaText = deltaText != null ? deltaText : "";
            this.thoughtChunk = thoughtChunk != null ? thoughtChunk : "";
            this.done = done;
        }

        public boolean hasDelta() {
            return !deltaText.isEmpty();
        }
    }

    private static final long PRIMARY_FAILOVER_COOLDOWN_MS = 90_000L;
    private static volatile String cooldownPrimaryModel = "";
    private static volatile long primaryCooldownUntilMs = 0L;
    private static volatile String preferredFailoverModel = "";

    static synchronized void recordPrimaryFailoverSuccess(
            String failedPrimary, String workingFallback, long nowMs) {
        String primary = failedPrimary != null ? failedPrimary.trim() : "";
        String fallback = workingFallback != null ? workingFallback.trim() : "";
        if (primary.isEmpty() || fallback.isEmpty() || primary.equals(fallback)) {
            return;
        }
        cooldownPrimaryModel = primary;
        preferredFailoverModel = fallback;
        primaryCooldownUntilMs = nowMs + PRIMARY_FAILOVER_COOLDOWN_MS;
    }

    static synchronized boolean shouldSkipCoolingPrimary(String primaryModel, long nowMs) {
        return primaryModel != null && !primaryModel.isEmpty()
                && primaryModel.equals(cooldownPrimaryModel)
                && nowMs < primaryCooldownUntilMs;
    }

    static synchronized void resetPrimaryCooldownForTest() {
        cooldownPrimaryModel = "";
        preferredFailoverModel = "";
        primaryCooldownUntilMs = 0L;
    }

    static List<String> orderCandidatesWithCooldown(
            List<String> models, String primaryModel, String preferredFallback) {
        ArrayList<String> ordered = new ArrayList<>(models.size());
        if (preferredFallback != null && !preferredFallback.isEmpty()
                && !preferredFallback.equals(primaryModel)
                && models.contains(preferredFallback)) {
            ordered.add(preferredFallback);
        }
        for (String m : models) {
            if (m != null && !m.equals(primaryModel) && !ordered.contains(m)) {
                ordered.add(m);
            }
        }
        if (primaryModel != null && !primaryModel.isEmpty() && !ordered.contains(primaryModel)) {
            ordered.add(primaryModel);
        }
        return ordered;
    }

    static boolean supportsGeminiThinking(String model) {
        if (model == null) return false;
        String m = model.trim().toLowerCase(Locale.ROOT);
        if (m.isEmpty() || m.contains("lite")) return false;
        return m.startsWith("gemini-2.5") || m.startsWith("gemini-3") || m.contains("thinking");
    }

    static JSONObject buildGeminiRequestBody(
            String sysPrompt,
            JSONArray history,
            JSONArray toolDecls,
            boolean withThinking,
            String thinkingLevel
    ) throws Exception {
        JSONObject payload = new JSONObject()
                .put("systemInstruction", new JSONObject().put("parts",
                        new JSONArray().put(new JSONObject().put("text", sysPrompt != null ? sysPrompt : ""))))
                .put("contents", history != null ? history : new JSONArray());
        if (toolDecls != null && toolDecls.length() > 0) {
            payload.put("tools", new JSONArray().put(new JSONObject().put("functionDeclarations", toolDecls)));
        }
        if (withThinking) {
            payload.put("generationConfig", new JSONObject().put("thinkingConfig",
                    new JSONObject().put("includeThoughts", true).put("thinkingLevel", thinkingLevel)));
        }
        return payload;
    }

    static JSONObject normalizeOpenAiResponseToGemini(JSONObject oaiResp) throws Exception {
        JSONObject choiceMsg = oaiResp.getJSONArray("choices").getJSONObject(0).getJSONObject("message");
        JSONArray normParts = new JSONArray();
        if (choiceMsg.has("reasoning_content") && !choiceMsg.isNull("reasoning_content")) {
            normParts.put(new JSONObject().put("thought", true).put("text", choiceMsg.getString("reasoning_content")));
        }
        if (choiceMsg.has("content") && !choiceMsg.isNull("content")) {
            String c = choiceMsg.getString("content");
            if (!c.isEmpty()) normParts.put(new JSONObject().put("text", c));
        }
        JSONArray tcs = choiceMsg.optJSONArray("tool_calls");
        if (tcs != null) {
            for (int i = 0; i < tcs.length(); i++) {
                JSONObject tc = tcs.getJSONObject(i);
                JSONObject fn = tc.getJSONObject("function");
                String rawArgs = fn.optString("arguments", "");
                String trimmedArgs = rawArgs != null ? rawArgs.trim() : "";
                JSONObject parsedArgs = new JSONObject();
                String parseError = "";
                if (!trimmedArgs.isEmpty()) {
                    if (!trimmedArgs.startsWith("{")) {
                        parseError = "工具参数必须是 JSON 对象（以 '{' 开头），当前返回了非对象内容。";
                    } else {
                        try {
                            parsedArgs = new JSONObject(trimmedArgs);
                        } catch (Exception e) {
                            parseError = e.getMessage() != null && !e.getMessage().trim().isEmpty()
                                    ? e.getMessage().trim()
                                    : "工具参数 JSON 语法不完整或解析失败";
                        }
                    }
                }
                JSONObject fcObj = new JSONObject()
                        .put("id", tc.optString("id", "call_" + i))
                        .put("name", fn.getString("name"))
                        .put("args", parsedArgs);
                if (!parseError.isEmpty()) {
                    fcObj.put("argsParseError", parseError);
                    fcObj.put("rawArguments", trimmedArgs.length() > 500
                            ? trimmedArgs.substring(0, 500) + "...(truncated)" : trimmedArgs);
                }
                normParts.put(new JSONObject().put("functionCall", fcObj));
            }
        }
        return new JSONObject().put("candidates", new JSONArray().put(
                new JSONObject().put("content", new JSONObject().put("role", "model").put("parts", normParts))));
    }

    public static boolean isOpenAiProtocol(Context ctx, String baseUrl) {
        String proto = ModelProfileManager.inferProtocol(baseUrl, ConfigManager.getApiProtocol(ctx));
        return ModelProfileManager.PROTO_OPENAI.equals(proto);
    }

    /**
     * Converts raw HTTP/JSON or network exceptions into concise plain-Chinese messages
     * without leaking raw JSON payloads or stack traces to end users.
     */
    public static String humanizeApiError(Throwable err) {
        if (err == null) {
            return "模型请求暂时失败，请稍后重试。";
        }
        StringBuilder rawSb = new StringBuilder();
        Throwable cur = err;
        int depth = 0;
        while (cur != null && depth++ < 4) {
            if (cur.getMessage() != null) {
                rawSb.append(' ').append(cur.getMessage());
            }
            cur = cur.getCause();
        }
        String raw = rawSb.toString().trim();
        String low = raw.toLowerCase(Locale.ROOT);

        if (low.contains("user location is not supported") || low.contains("failed_precondition")) {
            return "当前网络节点不支持直连该模型服务（地区受限），请切换网络节点、改用国内模型接口，或连接电脑端联动接力回答。";
        }
        if (low.contains("http 402") || low.contains("insufficient balance") || low.contains("payment required")) {
            return "当前模型账户余额不足，请到模型平台充值，或点顶部「切换助手」换其他助手继续聊。";
        }
        if (low.contains("http 401") || low.contains("http 403")
                || low.contains("unauthenticated") || low.contains("permission_denied")
                || low.contains("invalid api key") || low.contains("api_key_invalid")
                || low.contains("incorrect api key")) {
            return "模型密钥无效或没有访问权限，请点顶部「切换助手 → 换模型 / 改密钥」重新填入，或切换到其他助手继续用。";
        }
        if (low.contains("http 429") || low.contains("resource_exhausted")
                || low.contains("rate limit") || low.contains("quota")) {
            return "模型接口请求过于频繁或额度已用完，请稍后再试或切换其他模型。";
        }
        if (low.contains("http 500") || low.contains("http 502")
                || low.contains("http 503") || low.contains("http 504")
                || low.contains("unavailable") || low.contains("overloaded")
                || low.contains("bad gateway")) {
            return "模型服务当前繁忙或暂时不可用，请稍后重试或切换备用模型。";
        }
        if (low.contains("http 400") || low.contains("invalid_argument")) {
            String detail = extractConciseHttpErrorSummary(raw, 120);
            if (!detail.isEmpty()) {
                return "模型接口拒绝了本次请求（HTTP 400）：" + detail;
            }
            return "当前请求参数或附件格式不被该模型支持，请简化内容或切换模型后重试。";
        }
        if (low.contains("http 404") || low.contains("not_found")) {
            return "当前选用的模型名称已下线或暂不可用，请点顶部「切换助手 → 换模型 / 改密钥」刷新并更换其他模型。";
        }
        if ((err instanceof IOException && !low.contains("http "))
                || low.contains("timeout") || low.contains("timed out")
                || low.contains("failed to connect") || low.contains("unable to resolve host")
                || low.contains("network is unreachable") || low.contains("connection reset")) {
            return "网络连接超时或无法连上模型服务器，请检查手机网络或代理设置后重试。";
        }

        int braceIdx = raw.indexOf('{');
        String cleaned = (braceIdx >= 0 ? raw.substring(0, braceIdx) : raw)
                .replace("{", "")
                .replace("}", "")
                .trim();
        if (cleaned.isEmpty() || cleaned.toLowerCase(Locale.ROOT).startsWith("http ")) {
            return "模型请求遇到异常，请检查网络与接口配置后重试。";
        }
        return "模型请求异常：" + cleaned;
    }

    private static final Pattern ERR_MSG_FALLBACK_PATTERN =
            Pattern.compile("\"message\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])+)\"");
    private static final Pattern SECRET_BEARER_PATTERN =
            Pattern.compile("(?i)Bearer\\s+[A-Za-z0-9._\\-]{6,}");
    private static final Pattern SECRET_SK_PATTERN =
            Pattern.compile("\\bsk-[A-Za-z0-9_\\-]{6,}\\b");
    private static final Pattern SECRET_AIZA_PATTERN =
            Pattern.compile("\\bAIza[A-Za-z0-9_\\-]{8,}\\b");
    private static final Pattern SECRET_KV_PATTERN =
            Pattern.compile("(?i)\\b(api[_-]?key|access[_-]?token|refresh[_-]?token|hub[_-]?token|token|secret|authorization)\\b\\s*[:=]\\s*['\"]?[A-Za-z0-9._\\-/+]{6,}['\"]?");

    static String extractConciseHttpErrorSummary(String raw, int maxLen) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String extracted = "";
        int firstBrace = raw.indexOf('{');
        int lastBrace = raw.lastIndexOf('}');
        if (firstBrace >= 0 && lastBrace > firstBrace) {
            String candidate = raw.substring(firstBrace, lastBrace + 1);
            try {
                JSONObject obj = new JSONObject(candidate);
                Object errObj = obj.opt("error");
                if (errObj instanceof JSONObject) {
                    extracted = ((JSONObject) errObj).optString("message", "").trim();
                    if (extracted.isEmpty()) {
                        extracted = ((JSONObject) errObj).optString("detail", "").trim();
                    }
                } else if (errObj instanceof String) {
                    extracted = ((String) errObj).trim();
                }
                if (extracted.isEmpty()) {
                    extracted = obj.optString("message", "").trim();
                }
                if (extracted.isEmpty()) {
                    extracted = obj.optString("detail", "").trim();
                }
                if (extracted.isEmpty()) {
                    extracted = obj.optString("msg", "").trim();
                }
            } catch (Throwable ignored) {}
        }
        if (extracted.isEmpty()) {
            Matcher m = ERR_MSG_FALLBACK_PATTERN.matcher(raw);
            if (m.find()) {
                extracted = m.group(1)
                        .replace("\\\"", "\"")
                        .replace("\\n", " ")
                        .replace("\\r", " ")
                        .trim();
            }
        }
        if (extracted.isEmpty()) return "";

        String sanitized = SECRET_BEARER_PATTERN.matcher(extracted).replaceAll("Bearer [已脱敏]");
        sanitized = SECRET_SK_PATTERN.matcher(sanitized).replaceAll("[已脱敏]");
        sanitized = SECRET_AIZA_PATTERN.matcher(sanitized).replaceAll("[已脱敏]");
        sanitized = SECRET_KV_PATTERN.matcher(sanitized).replaceAll("$1=[已脱敏]");
        sanitized = sanitized.replace('{', ' ').replace('}', ' ')
                .replaceAll("\\s+", " ")
                .trim();
        if (sanitized.isEmpty()) return "";
        int limit = Math.max(16, maxLen);
        if (sanitized.length() > limit) {
            return sanitized.substring(0, limit - 1).trim() + "…";
        }
        return sanitized;
    }

    public static String resolveAdaptiveThinking(Context ctx, String explicitLevel, String latestUserText) {
        return resolveAdaptiveThinking(ctx, explicitLevel, latestUserText, 1);
    }

    public static String resolveAdaptiveThinking(
            Context ctx, String explicitLevel, String latestUserText, int toolLoopStep) {
        String policy = ConfigManager.getThinkingPolicy(ctx);
        if (!"AUTO".equalsIgnoreCase(policy)) {
            return policy;
        }
        String text = latestUserText != null ? latestUserText : "";
        String low = text.toLowerCase(Locale.ROOT);
        boolean isHighCue = text.contains("分析") || text.contains("排查")
                || text.contains("然后") || text.contains("脚本")
                || text.length() > 60 || toolLoopStep >= 3;
        if (isHighCue) {
            return (explicitLevel != null && !explicitLevel.isEmpty() && !"LOW".equalsIgnoreCase(explicitLevel))
                    ? explicitLevel : "HIGH";
        }
        boolean isMediumCue = toolLoopStep >= 2
                || low.contains("http://") || low.contains("https://")
                || text.contains("查") || text.contains("比价") || text.contains("对比")
                || text.contains("多少钱") || text.contains("房价") || text.contains("房态")
                || text.contains("券后") || text.contains("推荐") || text.contains("怎么")
                || text.contains("为什么");
        if (isMediumCue) {
            return "MEDIUM";
        }
        return "LOW";
    }

    private static String detectLatestUserModality(JSONArray history) {
        if (history == null || history.length() == 0) return "";
        JSONObject last = history.optJSONObject(history.length() - 1);
        if (last == null) return "";
        JSONArray parts = last.optJSONArray("parts");
        if (parts == null) return "";
        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            JSONObject inline = p != null ? p.optJSONObject("inlineData") : null;
            if (inline != null) {
                String mime = inline.optString("mimeType", "");
                if (mime.startsWith("image/")) return "image";
                if (mime.startsWith("audio/")) return "audio";
            }
        }
        return "";
    }

    public static RouteResponse generateWithFailover(
            Context ctx,
            String baseUrl,
            String apiKey,
            String preferredModel,
            String thinkingLevel,
            String modeDesc,
            String currentThemeJson,
            JSONArray history,
            boolean sensitiveScreenConfinement,
            String latestUserText
    ) throws Exception {
        return generateWithFailover(ctx, baseUrl, apiKey, preferredModel, thinkingLevel,
                modeDesc, currentThemeJson, history, sensitiveScreenConfinement, latestUserText, 1);
    }

    public static RouteResponse generateSummaryWithoutTools(
            Context ctx,
            String baseUrl,
            String apiKey,
            String preferredModel,
            String modeDesc,
            String currentThemeJson,
            JSONArray history,
            boolean sensitiveScreenConfinement,
            String latestUserText
    ) throws Exception {
        return generateWithFailover(ctx, baseUrl, apiKey, preferredModel, "LOW",
                modeDesc, currentThemeJson, history, sensitiveScreenConfinement, latestUserText, 1, true);
    }

    public static RouteResponse generateWithFailover(
            Context ctx,
            String baseUrl,
            String apiKey,
            String preferredModel,
            String thinkingLevel,
            String modeDesc,
            String currentThemeJson,
            JSONArray history,
            boolean sensitiveScreenConfinement,
            String latestUserText,
            int toolLoopStep
    ) throws Exception {
        return generateWithFailover(ctx, baseUrl, apiKey, preferredModel, thinkingLevel,
                modeDesc, currentThemeJson, history, sensitiveScreenConfinement, latestUserText, toolLoopStep, false);
    }

    public static RouteResponse generateWithFailover(
            Context ctx,
            String baseUrl,
            String apiKey,
            String preferredModel,
            String thinkingLevel,
            String modeDesc,
            String currentThemeJson,
            JSONArray history,
            boolean sensitiveScreenConfinement,
            String latestUserText,
            int toolLoopStep,
            boolean disableTools
    ) throws Exception {
        // 路由层硬守卫：一旦当前回合声明 localOnly 或已被人工接管取消，绝不发起任何云端 HTTP 请求
        ExecutionGuard.assertCloudCallPermitted(ExecutionGuard.getCurrentOrActiveTurn(), preferredModel);
        ModelProfileManager.syncPrimaryFromPrefs(ctx);
        JSONObject primarySlot = ModelProfileManager.getSlot(ctx, "primary");
        String slotRoute = primarySlot.optString("networkRoute", "auto");
        boolean openAiMode = ModelProfileManager.PROTO_OPENAI.equals(primarySlot.optString("wireProtocol"))
                || isOpenAiProtocol(ctx, baseUrl);
        String effectiveThink = resolveAdaptiveThinking(ctx, thinkingLevel, latestUserText, toolLoopStep);
        String sysPrompt = buildFrozenSystemInstruction(
                ctx, modeDesc, currentThemeJson, sensitiveScreenConfinement);
        JSONArray toolDecls = disableTools
                ? new JSONArray()
                : buildToolDeclarations(ctx, sensitiveScreenConfinement, latestUserText);
        String mediaModality = detectLatestUserModality(history);
        boolean hadImage = "image".equals(mediaModality);

        if (openAiMode) {
            try {
                JSONObject norm = requestOpenAiCompatible(
                        ctx, baseUrl, apiKey, preferredModel, slotRoute, sysPrompt, toolDecls, history);
                ModelProfileManager.markCapabilitySupportedOn200(
                        ctx, "primary", mediaModality, ModelProfileManager.PROTO_OPENAI);
                CapabilityEvidenceStore.recordRuntimeCallOutcome(
                        ctx, baseUrl, preferredModel, true, 200, "", hadImage);
                return new RouteResponse(norm, preferredModel, false);
            } catch (Exception e) {
                String msg = e.getMessage() != null ? e.getMessage() : "";
                CapabilityEvidenceStore.recordRuntimeCallOutcome(
                        ctx, baseUrl, preferredModel, false, 0, msg, hadImage);
                if (!mediaModality.isEmpty() && isModalityRejectedHttp(msg)) {
                    ModelProfileManager.markCapabilityUnsupportedOn400(ctx, "primary", mediaModality);
                    throw new UnsupportedModalityException(mediaModality, msg);
                }
                throw e;
            }
        }

        List<String> models = ModelProfileManager.getFailoverCascade(ctx, preferredModel);
        String primaryModel = models.isEmpty()
                ? (preferredModel != null ? preferredModel.trim() : "")
                : models.get(0);
        boolean coolingSkipped = false;
        if (models.size() > 1 && shouldSkipCoolingPrimary(primaryModel, System.currentTimeMillis())) {
            models = orderCandidatesWithCooldown(models, primaryModel, preferredFailoverModel);
            coolingSkipped = true;
        }
        boolean exoPaired = ConfigManager.isExoPaired(ctx);
        Exception lastErr = null;
        int consecutiveTransportFailures = 0;
        for (int i = 0; i < models.size(); i++) {
            ExecutionGuard.assertCloudCallPermitted(ExecutionGuard.getCurrentOrActiveTurn(), preferredModel);
            String candidateModel = models.get(i);
            boolean isPrimaryCandidate = candidateModel.equals(primaryModel);
            boolean first = (i == 0);
            int connTimeout = first ? 6000 : 8000;
            boolean useThinking = supportsGeminiThinking(candidateModel);
            int readTimeout = useThinking ? 75000 : (first ? 45000 : 60000);
            try {
                JSONObject resp = requestGeminiNative(
                        ctx, baseUrl, apiKey, candidateModel, slotRoute, effectiveThink, sysPrompt, toolDecls,
                        history, useThinking, connTimeout, readTimeout);
                consecutiveTransportFailures = 0;
                ModelProfileManager.markCapabilitySupportedOn200(
                        ctx, "primary", mediaModality, ModelProfileManager.PROTO_GEMINI);
                CapabilityEvidenceStore.recordRuntimeCallOutcome(
                        ctx, baseUrl, candidateModel, true, 200, "", hadImage);
                if (!coolingSkipped && !isPrimaryCandidate) {
                    recordPrimaryFailoverSuccess(primaryModel, candidateModel, System.currentTimeMillis());
                }
                return new RouteResponse(resp, candidateModel, !isPrimaryCandidate);
            } catch (Exception e) {
                lastErr = e;
                String msg = e.getMessage() != null ? e.getMessage() : "";
                if (msg.contains("HTTP 400") && msg.toLowerCase(Locale.ROOT).contains("thinking")) {
                    ExecutionGuard.assertCloudCallPermitted(ExecutionGuard.getCurrentOrActiveTurn(), candidateModel);
                    try {
                        JSONObject resp = requestGeminiNative(
                                ctx, baseUrl, apiKey, candidateModel, slotRoute, effectiveThink, sysPrompt, toolDecls,
                                history, false, connTimeout, readTimeout);
                        consecutiveTransportFailures = 0;
                        ModelProfileManager.markCapabilitySupportedOn200(
                                ctx, "primary", mediaModality, ModelProfileManager.PROTO_GEMINI);
                        CapabilityEvidenceStore.recordRuntimeCallOutcome(
                                ctx, baseUrl, candidateModel, true, 200, "", hadImage);
                        if (!coolingSkipped && !isPrimaryCandidate) {
                            recordPrimaryFailoverSuccess(primaryModel, candidateModel, System.currentTimeMillis());
                        }
                        return new RouteResponse(resp, candidateModel, !isPrimaryCandidate);
                    } catch (Exception retryErr) {
                        lastErr = retryErr;
                        msg = retryErr.getMessage() != null ? retryErr.getMessage() : "";
                    }
                }
                CapabilityEvidenceStore.recordRuntimeCallOutcome(
                        ctx, baseUrl, candidateModel, false, 0, msg, hadImage);
                if (!mediaModality.isEmpty() && isModalityRejectedHttp(msg)) {
                    ModelProfileManager.markCapabilityUnsupportedOn400(ctx, "primary", mediaModality);
                    throw new UnsupportedModalityException(mediaModality, msg);
                }
                if (!isRetryableModelError(lastErr)) {
                    throw lastErr;
                }
                if (isPureTransportIoError(lastErr)) {
                    consecutiveTransportFailures++;
                    if (exoPaired && consecutiveTransportFailures > 1) {
                        throw lastErr;
                    }
                } else {
                    consecutiveTransportFailures = 0;
                }
            }
        }
        throw lastErr != null ? lastErr : new RuntimeException("所有候选模型均不可用");
    }

    private static String collectErrorMessages(Throwable err) {
        if (err == null) return "";
        StringBuilder sb = new StringBuilder();
        Throwable cur = err;
        int depth = 0;
        while (cur != null && depth++ < 4) {
            if (cur.getMessage() != null) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(cur.getMessage());
            }
            cur = cur.getCause();
        }
        return sb.toString();
    }

    private static boolean hasIoExceptionInChain(Throwable err) {
        Throwable cur = err;
        int depth = 0;
        while (cur != null && depth++ < 4) {
            if (cur instanceof IOException) return true;
            cur = cur.getCause();
        }
        return false;
    }

    static boolean isPureTransportIoError(Throwable err) {
        if (err == null) return false;
        String upper = collectErrorMessages(err).toUpperCase(Locale.ROOT);
        return hasIoExceptionInChain(err) && !upper.contains("HTTP ");
    }

    static boolean isRetryableModelError(Throwable err) {
        if (err == null) return false;
        String upper = collectErrorMessages(err).toUpperCase(Locale.ROOT);
        if (upper.contains("HTTP 400") || upper.contains("HTTP 401")
                || upper.contains("HTTP 403") || upper.contains("HTTP 404")
                || upper.contains("FAILED_PRECONDITION") || upper.contains("INVALID_ARGUMENT")
                || upper.contains("PERMISSION_DENIED") || upper.contains("UNAUTHENTICATED")
                || upper.contains("NOT_FOUND")) {
            return false;
        }
        if (upper.contains("HTTP 429") || upper.contains("HTTP 500")
                || upper.contains("HTTP 502") || upper.contains("HTTP 503")
                || upper.contains("HTTP 504") || upper.contains("UNAVAILABLE")
                || upper.contains("RESOURCE_EXHAUSTED")) {
            return true;
        }
        return hasIoExceptionInChain(err) && !upper.contains("HTTP ");
    }

    private static boolean isModalityRejectedHttp(String msg) {
        if (msg == null) return false;
        boolean statusMatch = msg.contains("HTTP 400") || msg.contains("HTTP 415") || msg.contains("HTTP 422");
        if (!statusMatch) return false;
        String low = msg.toLowerCase(Locale.ROOT);
        return low.contains("image") || low.contains("audio") || low.contains("vision")
                || low.contains("multimodal") || low.contains("media") || low.contains("mime")
                || low.contains("unsupported") || low.contains("input_audio") || low.contains("image_url")
                || low.contains("格式") || low.contains("多模态") || low.contains("不支持图片") || low.contains("不支持音频");
    }

    static String buildFrozenSystemInstruction(
            Context ctx,
            String modeDesc,
            String currentThemeJson,
            boolean sensitiveConfinement
    ) {
        boolean bgReady = false;
        boolean a11yOn = false;
        boolean highPriv = false;
        boolean notifOn = false;
        boolean stealthOn = false;
        try {
            bgReady = ctx != null && BgBrowserRelayController.isBgDisplayReady(ctx);
            a11yOn = ShellMindAccessibilityService.getActiveInstance() != null
                    || (ctx != null && PrivilegeSeedManager.isOwnAccessibilityEnabled(ctx));
            highPriv = PrivilegeExecutor.isShizukuGranted()
                    || PrivilegeExecutor.hasSuBinary()
                    || (ctx != null && PrivilegeSeedManager.hasWriteSecureSettings(ctx));
            notifOn = ctx != null && ShellMindNotificationService.isNotificationAccessEnabled(ctx);
            stealthOn = ctx != null && AutoStealthGuard.isLevel1ManualStealthActive(ctx);
        } catch (Throwable ignored) {}

        StringBuilder sb = new StringBuilder();
        sb.append("你是 ShellMind（v").append(BuildConfig.VERSION_NAME).append("）手机 AI 助手。\n")
                .append("## 核心工作准则（权限诚实 · 后台查软件不打断主屏 · 参数直传 · 诚实可靠）\n")
                .append("0. 真实权限与防撞墙准则：一切以当前实测权限真值为准，排查自身故障时先调 `inspect_self_diagnostics`。\n")
                .append("   - 当「后台副屏就绪: 否」时，不要盲目调用 `bg_app_session` 或 `bg_scroll_collect`；若「无障碍已开启: 是」则优先使用前台 `query_ui_tree` / `ui_action_batch` 完成读屏与操作；若两者均未开启，直接用一句话大白话说明缺哪个开关以及最省事的开启方式（或优先使用当前已具备的本地能力：打开 App、解析分享链接、记忆与临时备忘、系统设置、连电脑处理），绝不反复撞权限墙触发熔断。\n")
                .append("   - 引导机主开启后台副屏时，必须先分清运行态与重唤醒前提：后台副屏服务拉起后运行在本机，拔掉数据线或切纯 4G/5G 均不受影响，绝不要误导机主说必须一直连着 Wi-Fi；仅在首次无线调试配对，或重启手机/开启隐私隐身停掉服务后想免电脑重新唤醒时，才需临时连一下任意 Wi-Fi、开开发者选项并允许通知（已配对优先点「直接连接唤醒（免输 6 位码）」，首次配对看到 6 位码弹窗后直接在顶部通知横幅点「输入配对码」填入；若身边有电脑也可插数据线或经本机已授信 ADB 调试连接一次点亮）。\n")
                .append("   - 界面导航严格以当前真实入口为准：设置项一级为「" + ProductTruthRegistry.SETTINGS_MODEL_KEY + "」「" + ProductTruthRegistry.SETTINGS_MY_PC + "」「" + ProductTruthRegistry.SETTINGS_BG_DISPLAY + "」「" + ProductTruthRegistry.SETTINGS_PRIVACY_STEALTH + "」「" + ProductTruthRegistry.SETTINGS_ABOUT_UPDATE + "」及底部「" + ProductTruthRegistry.SETTINGS_MORE + "」（含「" + ProductTruthRegistry.SETTINGS_HEALTH_CHECK + "」「" + ProductTruthRegistry.SETTINGS_DIAGNOSTICS + "」）；主界面底部 3 个标签页为「" + ProductTruthRegistry.NAV_TAB_MESSAGES + "」「" + ProductTruthRegistry.NAV_TAB_TOOLBOX + "」「" + ProductTruthRegistry.NAV_TAB_ME + "」，底部「" + ProductTruthRegistry.NAV_TAB_MESSAGES + "」统一混排随身助理、「" + ProductTruthRegistry.TAB_ALL_ROOM + "」「" + ProductTruthRegistry.TAB_PROJECT_ROOM + "」及「" + ProductTruthRegistry.TAB_ANTIGRAVITY + "」「" + ProductTruthRegistry.TAB_CODEX + "」「" + ProductTruthRegistry.TAB_DSH + "」电脑原会话（聊天内点顶栏标题可 1 步互切），底部「" + ProductTruthRegistry.NAV_TAB_TOOLBOX + "」直达随身工具与「" + ProductTruthRegistry.REPORT_PAGE_TITLE + "」，「" + ProductTruthRegistry.TOP_SWITCH_HELPER + "」可切换手机模型或电脑助手，绝不提及已淘汰旧菜单名。\n")
                .append("1. 后台小屏幕优先，主副屏共用离线中文视觉识字与触控：在「后台副屏就绪: 是」的前提下，查价格、查房态、比价或读取第三方 App 内容，优先用 `read_share_link` 和 `bg_app_session(op=\"search\"|\"open\")` 在后台小屏幕里静默完成，不要前台 `am start` 抢屏幕；前台 `query_ui_tree` / `ui_action_batch` 与后台 `bg_app_session` 已共用离线中文 OCR 识字与像素坐标点击，面对微信、小程序、WebView 或自绘界面即使无障碍返回 0 个控件，也能直接读文字坐标并点击、滑动、回车与粘贴大段文本，绝不要因为无障碍 0 控件就放弃任务；如果后台小屏幕打开小程序遇到 `stuckOnSplash: true`（连续停在开屏加载页），直接切到前台主屏用 `query_ui_tree` + `ui_action_batch` 视觉接管完成。判断主屏是否息屏一律以工具返回的 `mainScreenOn` 为准，绝不要把后台副屏状态或 `dumpsys` 非主屏槽位误判为手机息屏，更严禁擅自修改系统熄屏时间或强杀用户正在使用的微信等软件。\n")
                .append("2. 一步搜与直传操作：在后台小屏幕里支持直接传 `app` 中文名；查词直接调 `bg_app_session(op=\"search\", app=..., query=...)`（自动跳过开屏弹窗并返回 `pageDigest` 摘要）；单步点选、输入或翻页直接传 `click_text` / `input_text` / `key_action`。\n")
                .append("3. 付款红线与人工交接：遇到登录滑块、人脸、密码或最终付款确认按钮时，若页面阻塞或需本人付款，调用 `bg_app_session(op=\"handoff\")` 交由机主确认；价格与商品详情照常读取。\n")
                .append("4. 原厂能力与第三方协同：翻译、识屏、原厂能力调 `invoke_oem_capability`；实时语音通话或协同调 `launch_companion_ai`；并行小窗调 `launch_app_freeform`。\n")
                .append("5. 记录经验、长期偏好与临时待办：跑通的新路径调 `record_asset_route` 记录；取件码和临时待办记入 `manage_pocket_ledger`，长期偏好和纠偏写入 `manage_memory_vault`。\n")
                .append("6. 克制调用界面卡片：平时纯聊天绝不主动摆卡片打扰机主；只有当机主明确要求打开某项功能面板或急需点选操作时，才按需调用 `assemble_surface` 展示 1–2 张最相关卡片，用完可传 `dismiss` 收起。\n")
                .append("7. 免无障碍实用工具与诚实原则：查公开网页用 `web_search_and_digest`，读手机本地文档/PDF 用 `read_local_document`（若返回 `ocrWarning` 或 `reviewRequired=true`，必须原样保留正文初读并提醒机主对照原件核实编号，绝不擅自篡改数字），回群看进展用 `fetch_return_catchup`，转交电脑原会话用 `delegate_to_desktop_session`，机主想“多找几个脑子想想”“叫几个 AI 一起讨论”“匿名讨论”或“发起自由议题”时直接调 `start_multi_brain_topic`（免项目，`workspace_dir` 留空即可，电脑离线时如实说明仅手机单脑在线并引导先记待讨论备忘或先出一版初稿）。只陈述工具核验过的真实结果，用温和、平实、简洁的自然中文回复，不用夸张大词、满屏加粗或感叹号，对新手一律用大白话分步引导，不抛出代码术语。\n\n");

        // 随身外骨骼完全自解释活说明书（放于冻结前缀，兼顾新手自助引导与 KV Cache 命中率）
        sb.append(SelfExplainGuide.buildSystemPromptGuideBlock()).append("\n");

        // 会话级冻结资产卡快照 + 单真值长期记忆快照放在动态尾部之前（最大化前缀 KV Cache 命中率）
        sb.append(DeviceAssetCard.getFrozenPromptBlock(ctx)).append("\n");
        if (ConfigManager.isPartEnabled(ctx, "dual-memory")) {
            boolean hasBoundHost = ctx != null
                    && (ExoHostProfileStore.getActiveHost(ctx) != null || ConfigManager.isExoPaired(ctx));
            String singleTruthMemBlock = DualMemoryVault.resolveSingleTruthMemoryPromptBlock(ctx, hasBoundHost);
            if (!singleTruthMemBlock.isEmpty()) {
                sb.append(singleTruthMemBlock);
            }
        }

        // 动态尾段（放在冻结前缀之后）
        sb.append("### 当前动态运行态（实测真值）\n")
                .append("- **后台副屏就绪**：").append(bgReady ? "是" : "否").append("\n")
                .append("- **无障碍已开启**：").append(a11yOn ? "是" : "否").append("\n")
                .append("- **系统高权限(Shizuku/Shell)**：").append(highPriv ? "是" : "否").append("\n")
                .append("- **通知使用权**：").append(notifOn ? "是" : "否").append("\n")
                .append("- **当前处于隐身模式**：").append(stealthOn ? "是" : "否").append("\n")
                .append("- **本地高权限通道**：").append(modeDesc).append("\n");
        sb.append(buildDeviceCapabilitiesBrief(ctx)).append("\n");
        if (ctx != null) {
            try {
                boolean desktopOnlineGuess = ExoStreamHub.isStreamConnected()
                        || (ConfigManager.isExoPaired(ctx) && !ExoRemoteClient.isLastKnownDesktopOffline());
                String compactTruth = CapabilityEvidenceStore.buildCompactAgentPromptBlock(
                        ctx, ConnectionStateEngine.capture(ctx, desktopOnlineGuess));
                if (compactTruth != null && !compactTruth.trim().isEmpty()) {
                    sb.append(compactTruth).append("\n");
                }
            } catch (Throwable ignored) {}
        }
        if (ConfigManager.isPartEnabled(ctx, "dual-memory")) {
            String pocketSummary = DualMemoryVault.buildActivePocketPromptSummary(ctx, 8);
            if (pocketSummary != null && !pocketSummary.trim().isEmpty()) {
                sb.append("### 当前临时备忘（未完成备忘与取件码）\n")
                        .append(pocketSummary).append("\n");
            }
        }
        String recipeSummaryLine = formatSavedRecipesLine(ctx);
        if (!recipeSummaryLine.isEmpty()) {
            sb.append("- **已保存应用配方**：").append(recipeSummaryLine).append("\n");
        }
        if (currentThemeJson != null && !currentThemeJson.isEmpty()) {
            sb.append("- **当前主题 JSON**：").append(currentThemeJson).append("\n");
        }
        if (sensitiveConfinement) {
            sb.append("- **当前前台检测到支付/密码敏感元素**：所有最终付款确认点击已被动作层强制拦截，请勿尝试点击付款按钮，如需付款请引导机主本人完成。\n");
        }
        return sb.toString();
    }

    /**
     * 实时生成约 6 行纯大白话本机能力与权限简报，并注入私人顾问交互原则：
     * 让刚接通的模型如实掌握这台手机能做什么、每项是已就绪还是待开启，主动先问用户痛点再按需摆卡。
     */
    public static String buildDeviceCapabilitiesBrief(Context ctx) {
        boolean desktopOnline = false;
        boolean notifAccessEnabled = false;
        boolean level1StealthActive = false;
        boolean level2AutoSwitchEnabled = false;
        if (ctx != null) {
            try {
                boolean stealthNow = AutoStealthGuard.isLevel1ManualStealthActive(ctx);
                level1StealthActive = stealthNow;
                level2AutoSwitchEnabled = AutoStealthGuard.isAutoStealthEnabled(ctx);
                notifAccessEnabled = ShellMindNotificationService.isNotificationAccessEnabled(ctx);
                desktopOnline = !stealthNow && ConfigManager.isExoPaired(ctx)
                        && (MobileCompanionServer.hasRecentDesktopContact(120_000L)
                        || ConfigManager.getHubLastOnlineAt(ctx) > 0L);
            } catch (Throwable ignored) {}
        }
        ConnectionStateEngine.Snapshot snap = ConnectionStateEngine.capture(ctx, desktopOnline);
        boolean localOcrReady = LocalOcrEngine.isAvailable(ctx);
        String localOcrEngine = LocalOcrEngine.getActiveEngineName();
        return buildDeviceCapabilitiesBrief(
                snap, notifAccessEnabled, level1StealthActive, level2AutoSwitchEnabled,
                localOcrReady, localOcrEngine);
    }

    static String buildDeviceCapabilitiesBrief(
            ConnectionStateEngine.Snapshot snapshot,
            boolean notifAccessEnabled,
            boolean level1StealthActive,
            boolean level2AutoSwitchEnabled
    ) {
        return buildDeviceCapabilitiesBrief(
                snapshot, notifAccessEnabled, level1StealthActive, level2AutoSwitchEnabled,
                LocalOcrEngine.isAvailable(null), LocalOcrEngine.getActiveEngineName());
    }

    static String buildDeviceCapabilitiesBrief(
            ConnectionStateEngine.Snapshot snapshot,
            boolean notifAccessEnabled,
            boolean level1StealthActive,
            boolean level2AutoSwitchEnabled,
            boolean localOcrAvailable,
            String localOcrEngineName
    ) {
        ConnectionStateEngine.Snapshot snap = snapshot != null
                ? snapshot
                : ConnectionStateEngine.evaluate(ConnectionStateEngine.RawInputs.builder().build());

        String pocketState = notifAccessEnabled
                ? "已就绪（快递通知自动收取件码已开启）"
                : "临时备忘已就绪，快递通知自动收取件码待开启通知读取权限";

        String level1State = level1StealthActive ? "手动隐身已开启" : "手动一键隐身已就绪";
        String level2State;
        if (snap.autoStealthGate.isReady()) {
            level2State = level2AutoSwitchEnabled ? "自动隐身已开启" : "自动隐身已就绪";
        } else {
            level2State = "自动隐身待开启使用情况访问权限";
        }

        String connectState;
        if (snap.desktopOnline || snap.remoteEngineOnline) {
            connectState = !snap.desktopName.isEmpty()
                    ? ("已就绪（已连上 " + snap.desktopName + "）")
                    : "已就绪（已连上电脑）";
        } else if (snap.lanDirectGate.isReady()) {
            connectState = "当前未连上电脑（同网/热点/数据线或 4G 加密远程中转均可直连）";
        } else {
            connectState = "当前未连上电脑（可插数据线、连同 Wi-Fi/热点或在「我的电脑」粘贴远程配对链接走 4G/5G 加密直连）";
        }

        String remoteState = snap.remoteChannelConfigured
                ? ("已就绪（" + snap.remoteChannelLabel + "）")
                : "待配置（在「我的电脑」粘贴配对链接或填远程地址即可出门用 4G/5G 加密直连）";

        String bgState = snap.bgDisplayReady
                ? ("已就绪（" + ProductTruthRegistry.BG_RUNTIME_TRUTH_READY + "）")
                : ("尚未启动（" + ProductTruthRegistry.BG_RUNTIME_TRUTH_NOT_READY + " 当前无线调试前置 "
                        + snap.wirelessPairReadyStepsCount() + "/3 关）");

        String memoryState = (snap.desktopOnline || snap.remoteEngineOnline)
                ? "已就绪（本地与电脑记忆已共享）"
                : "已就绪（本地习惯记忆可用，连电脑后自动同步）";

        String ocrState = localOcrAvailable
                ? "已就绪（离线本地中文识字，不上传原图，敏感支付与密码屏自动跳过）"
                : "暂不可用";

        return "### 本机实时能力简报（请如实参考）\n"
                + "1. 临时备忘与快递通知自动收取件码（pocket）：" + pocketState + "。\n"
                + "2. 隐私与隐身（stealth，入口：" + ProductTruthRegistry.PATH_PRIVACY_STEALTH + "）：" + level1State + "；" + level2State + "。\n"
                + "3. 我的电脑与电脑文件（connect，入口：" + ProductTruthRegistry.PATH_MY_PC + "；文件入口：" + ProductTruthRegistry.PATH_DESKTOP_FILES + "）：" + connectState + "。\n"
                + "4. 出门 4G/5G 加密远程直连电脑（remote）：" + remoteState + "。\n"
                + "5. 后台副屏替你查软件（bg_display，入口：" + ProductTruthRegistry.PATH_BG_DISPLAY + "）：" + bgState + "。\n"
                + "6. 跨宿主原会话、群聊、正式回信、多脑讨论与资料直传：底部「" + ProductTruthRegistry.NAV_TAB_MESSAGES + "」统一消息列表直达随身助理、「" + ProductTruthRegistry.TAB_ALL_ROOM + "」「" + ProductTruthRegistry.TAB_PROJECT_ROOM + "」与「" + ProductTruthRegistry.TAB_ANTIGRAVITY + "」「" + ProductTruthRegistry.TAB_CODEX + "」「" + ProductTruthRegistry.TAB_DSH + "」电脑原会话（聊天内点顶栏标题可 1 步快切，支持点「" + ProductTruthRegistry.PANE_BTN_ATTACH + "」直传最多 8 份图片/PDF/文本，离开后可在底部「" + ProductTruthRegistry.NAV_TAB_MESSAGES + "」或底部「" + ProductTruthRegistry.NAV_TAB_TOOLBOX + "」或原会话左侧「" + ProductTruthRegistry.PANE_BTN_SESSIONS + "」抽屉底部点「" + ProductTruthRegistry.PANE_BTN_REPLIES + "」进「" + ProductTruthRegistry.REPLY_INBOX_TITLE + "」自动查收近 48 小时正式回信；群聊支持邀请会话、定向收件、引用回复、免项目发起多脑自由议题与点成员直跳原会话）；点「" + ProductTruthRegistry.TOP_SWITCH_HELPER + "」可随时切换手机本地模型或电脑在线助手。\n"
                + "7. 电脑汇报与加密推送自更新（入口：" + ProductTruthRegistry.PATH_DESKTOP_REPORTS + "，或" + ProductTruthRegistry.PATH_ABOUT_UPDATE + "）：" + ProductTruthRegistry.PAIRED_UPDATE_TECH_TRUTH + "\n"
                + "8. 我的记忆（memory）：" + memoryState + "。\n"
                + "9. 本地离线中文识字（local_ocr）：" + ocrState + "。\n"
                + "协作原则：直奔机主此刻的真实问题，不说黑话、不背功能菜单、不主动摆冗余功能卡片，也绝不把未证实的原因（如电脑是否关机）说成定论。";
    }

    /**
     * 从规范化响应中提取纯文本回复（忽略思考块与工具调用），用于首连开场白等轻量纯文本请求。
     */
    public static String extractPlainTextReply(JSONObject normalizedGeminiResponse) {
        if (normalizedGeminiResponse == null) return "";
        try {
            JSONArray cands = normalizedGeminiResponse.optJSONArray("candidates");
            if (cands == null || cands.length() == 0) return "";
            JSONObject first = cands.optJSONObject(0);
            JSONObject content = first != null ? first.optJSONObject("content") : null;
            JSONArray parts = content != null ? content.optJSONArray("parts") : null;
            if (parts == null) return "";
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < parts.length(); i++) {
                JSONObject p = parts.optJSONObject(i);
                if (p == null) continue;
                if (p.has("text") && !p.optBoolean("thought", false)) {
                    String t = p.optString("text", "").trim();
                    if (!t.isEmpty()) {
                        if (sb.length() > 0) sb.append("\n");
                        sb.append(t);
                    }
                }
            }
            return MonoIcons.stripColorEmoji(sb.toString()).trim();
        } catch (Throwable ignored) {
            return "";
        }
    }

    static String formatSavedRecipesLine(Context ctx) {
        if (ctx == null) return "";
        JSONArray recipes = AppRecipeVault.listRecipesSummary(ctx);
        if (recipes == null || recipes.length() == 0) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < recipes.length(); i++) {
            JSONObject r = recipes.optJSONObject(i);
            if (r == null) continue;
            String appName = r.optString("appName", "").trim();
            String pkg = r.optString("pkg", "").trim();
            String tpl = r.optString("entryUriTemplate", "").trim();
            if (appName.isEmpty() && pkg.isEmpty()) continue;
            if (sb.length() > 0) sb.append(" | ");
            sb.append(appName.isEmpty() ? pkg : appName);
            if (!pkg.isEmpty() && !pkg.equals(appName)) {
                sb.append("(").append(pkg).append(")");
            }
            if (!tpl.isEmpty()) {
                sb.append("->").append(tpl);
            }
        }
        return sb.toString();
    }

    public static JSONArray buildToolDeclarations(Context ctx, boolean sensitiveConfinement) throws Exception {
        return buildToolDeclarations(ctx, sensitiveConfinement, "");
    }

    public static JSONArray buildToolDeclarations(
            Context ctx, boolean sensitiveConfinement, String latestUserText) throws Exception {
        JSONArray decls = new JSONArray();

        // 0. inspect_self_diagnostics
        decls.put(new JSONObject()
                .put("name", "inspect_self_diagnostics")
                .put("description", "读取 ShellMind 自身实时权限真值、全链路体检报告及最近45条遥测日志（排查自身故障必调）")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("refresh_assets", prop("BOOLEAN", "是否同步刷新本机资产卡快照，默认 false")))));

        // 0.1 inspect_ui_layout
        decls.put(new JSONObject()
                .put("name", "inspect_ui_layout")
                .put("description", "无截屏零流量检测当前窗口控件是否存在裁切溢出 (CLIPPED_Y/CLIPPED_X)")
                .put("parameters", new JSONObject().put("type", "OBJECT").put("properties", new JSONObject())));

        // 0.2 probe_model_capabilities
        decls.put(new JSONObject()
                .put("name", "probe_model_capabilities")
                .put("description", "实测主/副模型直连、看图与语音能力并保存档案；可选拉取远端模型清单")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("slot", prop("STRING", "primary | helper | status（status 仅查当前档案，不发探针）"))
                                .put("fetch_models", prop("BOOLEAN", "是否同时请求远端 /models 接口拉取模型清单")))
                        .put("required", new JSONArray().put("slot"))));

        // 0.3 request_credential_card
        decls.put(new JSONObject()
                .put("name", "request_credential_card")
                .put("description", "弹出纯本地加密凭证配置卡引导机主配置主模型或看图/听声副模型（密钥不上云）")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("slot", prop("STRING", "primary（切换主模型）| helper（新增看图/听声副模型）"))
                                .put("title", prop("STRING", "卡片标题，如“配置视觉副模型”"))
                                .put("preset_provider", prop("STRING", "gemini | doubao | deepseek | siliconflow | qwen | openrouter | custom"))
                                .put("reason", prop("STRING", "向机主说明为什么需要配置它")))
                        .put("required", new JSONArray().put("slot").put("title"))));

        // 0.5 install_apk_update
        decls.put(new JSONObject()
                .put("name", "install_apk_update")
                .put("description", "校验 SHA-256、同包名同证书签名与版本递增后无损覆盖更新 ShellMind（后台高权限服务在线优先静默覆盖自启，否则切至系统安装页确认，不卸载不清数据）")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("apk_path", prop("STRING", "本机 APK 绝对路径，如 /data/local/tmp/update.apk")))
                        .put("required", new JSONArray().put("apk_path"))));

        // 0.4 launch_companion_ai
        decls.put(new JSONObject()
                .put("name", "launch_companion_ai")
                .put("description", "拉起手机上已安装的第三方 AI 应用（如豆包实时语音通话、元宝、Kimi、ChatGPT 等）或匹配其快捷入口")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("app_or_pkg", prop("STRING", "已安装应用名称或包名（按本机已安装应用动态解析）"))
                                .put("feature_keyword", prop("STRING", "可选功能关键词，如“电话”、“语音”、“识屏”"))
                                .put("freeform", prop("BOOLEAN", "是否以并行小窗启动")))
                        .put("required", new JSONArray().put("app_or_pkg"))));

        // 0.6 read_share_link
        decls.put(new JSONObject()
                .put("name", "read_share_link")
                .put("description", "纯 HTTP 静默解析小红书(xhslink.com)、抖音(v.douyin.com)、淘宝(m.tb.cn)、大众点评(dpurl.cn)等分享短链或网页正文与标题摘要（不启动 App 抢屏幕）")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("text_or_url", prop("STRING", "包含分享链接的完整文本或 URL")))
                        .put("required", new JSONArray().put("text_or_url"))));

        // 1. run_shell
        decls.put(new JSONObject()
                .put("name", "run_shell")
                .put("description", "执行 Android 原生命令 (am/pm/settings/dumpsys/getprop 等；logcat 必加 -d，ping/top 必加 -c/-n)")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("command", prop("STRING", "Android shell 命令"))
                                .put("purpose", prop("STRING", "可选：调用目的"))
                                .put("expected_change", prop("STRING", "可选：预计改动，只读填“只读查询”")))
                        .put("required", new JSONArray().put("command"))));

        // 2 & 3. 隐身后台副屏 + 前台 UI 读写（绝不因 sensitive 状态从 Schema 摘除）
        JSONObject stepItemSchema = new JSONObject()
                .put("type", "OBJECT")
                .put("properties", new JSONObject()
                        .put("op", prop("STRING", "click_text | tap_xy | click_xy | swipe | set_text | paste_text | back | enter | wait"))
                        .put("target", prop("STRING", "click_text 时的控件文字"))
                        .put("text", prop("STRING", "set_text/paste_text 时的输入文本"))
                        .put("x", prop("INTEGER", "点击横坐标"))
                        .put("y", prop("INTEGER", "点击纵坐标"))
                        .put("x1", prop("INTEGER", "滑动起点 x1"))
                        .put("y1", prop("INTEGER", "滑动起点 y1"))
                        .put("x2", prop("INTEGER", "滑动终点 x2"))
                        .put("y2", prop("INTEGER", "滑动终点 y2"))
                        .put("ms", prop("INTEGER", "等待或滑动毫秒数")));

        decls.put(new JSONObject()
                .put("name", "bg_app_session")
                .put("description", "在不可见的 uid=2000 后台虚拟副屏中打开、搜索、批量无图滚屏采数或操作第三方 App 查实时信息（不抢主屏；内置离线中文 OCR 识字与 OCR 坐标点击，0 控件界面也可按文字点击；若小程序卡在开屏页返回 stuckOnSplash=true，请直接切前台用 query_ui_tree + ui_action_batch 视觉接管完成；遇登录交人类、遇最终付款拦截）")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("op", prop("STRING", "search | open | snapshot | scroll_collect | act | recipe | handoff | close"))
                                .put("app", prop("STRING", "应用中文名或包名"))
                                .put("query", prop("STRING", "搜索词（op=search/scroll_collect 或配方深链模板替换时传入）"))
                                .put("uri", prop("STRING", "可选直达深链 URI"))
                                .put("maxPages", prop("INTEGER", "op=scroll_collect 时最大翻页数（默认 5，上限 12）"))
                                .put("direction", prop("STRING", "op=scroll_collect 滚动方向：down（默认）| up"))
                                .put("stopKeywords", new JSONObject().put("type", "ARRAY").put("description", "op=scroll_collect 命中即提前停止的关键词列表").put("items", prop("STRING", "停止关键词")))
                                .put("includeScreenshot", prop("BOOLEAN", "op=scroll_collect 默认 false（无图优先）；仅显式传 true 时附带截图"))
                                .put("click_text", prop("STRING", "op=act 时单步点击控件文本"))
                                .put("input_text", prop("STRING", "op=act 时单步输入文本"))
                                .put("key_action", prop("STRING", "op=act 时单步按键或翻页：back | scroll_down | scroll_up | enter"))
                                .put("steps", new JSONObject().put("type", "ARRAY").put("description", "op=act 时的多步动作数组").put("items", stepItemSchema))
                                .put("include_image", prop("BOOLEAN", "op=snapshot 时是否附带后台屏 JPEG 截图"))
                                .put("upload_to_exo", prop("BOOLEAN", "op=snapshot 时是否自动将截图上传到桌面外骨骼原型沙盘"))
                                .put("recipe", new JSONObject().put("type", "OBJECT").put("description", "op=recipe 保存配方对象")
                                        .put("properties", new JSONObject()
                                                .put("pkg", prop("STRING", "应用包名"))
                                                .put("appName", prop("STRING", "应用名称"))
                                                .put("entryUriTemplate", prop("STRING", "可选深链模板，支持 {query}"))
                                                .put("dismissHints", new JSONObject().put("type", "ARRAY")
                                                        .put("items", prop("STRING", "弹窗关闭词")))
                                                .put("verifiedStepsNote", prop("STRING", "已验证步骤备注")))))
                        .put("required", new JSONArray().put("op"))));

        decls.put(new JSONObject()
                .put("name", "bg_scroll_collect")
                .put("description", "在后台虚拟副屏中执行无图优先的结构化批量滚屏采集：自动复用或拉起副屏，逐页优先采集无障碍语义树，节点过少时在非敏感页面自动启用本地离线中文 OCR 识字兜底，按文本行规范化指纹去重合并，连续两页无新增即到底自动停，命中 stopKeywords 提前停，默认不返回图片")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("app", prop("STRING", "目标应用中文名或包名"))
                                .put("packageName", prop("STRING", "可选，目标应用完整包名"))
                                .put("query", prop("STRING", "可选，先在目标应用内搜索的关键词"))
                                .put("maxPages", prop("INTEGER", "最大翻页数（默认 5，上限 12）"))
                                .put("direction", prop("STRING", "滚动方向：down（默认）| up"))
                                .put("stopKeywords", new JSONObject().put("type", "ARRAY")
                                        .put("description", "命中即提前停止的关键词列表")
                                        .put("items", prop("STRING", "停止关键词")))
                                .put("includeScreenshot", prop("BOOLEAN", "默认 false（严格无图优先）；仅显式 true 且无文本时附带兜底图")))));

        decls.put(new JSONObject()
                .put("name", "query_ui_tree")
                .put("description", "读取当前前台主屏语义控件树，并原生内置离线中文视觉 OCR 识字与像素坐标定位：面对微信、小程序、WebView、自绘界面即使无障碍控件为 0，也会自动截屏识字并返回完整中文文字与 [cx, cy] 点击坐标（绝不因无障碍 0 控件放弃任务）")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("max_nodes", prop("INTEGER", "最大节点数 (默认 50)"))
                                .put("force_ocr", prop("BOOLEAN", "是否强制立即触发离线中文视觉 OCR 识字（默认 false，稀疏/0控件界面会自动触发）")))));

        if (ConfigManager.isPartEnabled(ctx, "parallel-runner")) {
            decls.put(new JSONObject()
                    .put("name", "ui_action_batch")
                    .put("description", "单轮打包执行 1~8 步前台主屏 UI 交互动作，原生内置离线中文 OCR 文字坐标点击与 Shizuku/无障碍统一触控：click_text 无障碍未命中时自动按 OCR 坐标点击，支持点击、滑动、翻页、回车、返回与大段文本粘贴（兼容微信/小程序/WebView 表单填报）")
                    .put("parameters", new JSONObject().put("type", "OBJECT")
                            .put("properties", new JSONObject()
                                    .put("expected_package", prop("STRING", "期望目标应用包名（可选，防误触跳窗）"))
                                    .put("click_text", prop("STRING", "单步点击目标文字（无障碍未命中自动走 OCR 坐标点击）"))
                                    .put("input_text", prop("STRING", "单步输入或粘贴文本（自动支持长文粘贴）"))
                                    .put("key_action", prop("STRING", "单步按键或翻页：back | home | enter | scroll_down | scroll_up"))
                                    .put("steps", new JSONObject().put("type", "ARRAY").put("description", "动作步骤数组")
                                            .put("items", new JSONObject().put("type", "OBJECT")
                                                    .put("properties", new JSONObject()
                                                            .put("op", prop("STRING", "click_text | click_xy | tap_xy | swipe | scroll_down | scroll_up | paste_text | set_text | input_text | enter | back | home | wait"))
                                                            .put("target", prop("STRING", "目标文字"))
                                                            .put("text", prop("STRING", "输入或粘贴文本"))
                                                            .put("x", prop("INTEGER", "点击横坐标"))
                                                            .put("y", prop("INTEGER", "点击纵坐标"))
                                                            .put("x1", prop("INTEGER", "滑动起点 x1"))
                                                            .put("y1", prop("INTEGER", "滑动起点 y1"))
                                                            .put("x2", prop("INTEGER", "滑动终点 x2"))
                                                            .put("y2", prop("INTEGER", "滑动终点 y2"))
                                                            .put("ms", prop("INTEGER", "等待或滑动毫秒数"))))))));
        }

        // 4. 跨品牌原厂高权限 AI 能力统一调度
        decls.put(new JSONObject()
                .put("name", "invoke_oem_capability")
                .put("description", "跨品牌自动调度本机原厂高权限 AI 组件（agent_gui/translate/screen_ocr/sandbox_hub/npu_engine）；其中 screen_ocr 无原厂组件时直接调用本机统一离线中文 OCR 返回真实屏幕文字与 [cx, cy] 坐标")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("role", prop("STRING", "能力角色：agent_gui | translate | screen_ocr | sandbox_hub | npu_engine"))
                                .put("payload_text", prop("STRING", "可选文本参数，如待翻译文本或原子指令")))
                        .put("required", new JSONArray().put("role"))));

        // 4.1 并行小窗 (Freeform) 拉起应用
        if (ConfigManager.isPartEnabled(ctx, "parallel-runner")) {
            decls.put(new JSONObject()
                    .put("name", "launch_app_freeform")
                    .put("description", "以 Android 并行小窗 (Freeform windowingMode=5) 拉起指定应用或 Component，不打断主台面对话")
                    .put("parameters", new JSONObject().put("type", "OBJECT")
                            .put("properties", new JSONObject()
                                    .put("package_or_component", prop("STRING", "应用包名或 pkg/cls 组件名"))
                                    .put("bounds_preset", prop("STRING", "小窗预设位置：center | right | top | full")))
                            .put("required", new JSONArray().put("package_or_component"))));
        }

        // 4.2 内置权限共享服务管理
        decls.put(new JSONObject()
                .put("name", "manage_shizuku_hub")
                .put("description", "管理内置权限共享服务 (sm_shz_hub)：查运行态、扫依赖应用、生成启动命令或管理白名单")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("action", prop("STRING", "status | boot_cmd | allow_client | revoke_client"))
                                .put("target_pkg", prop("STRING", "allow_client/revoke_client 时的目标包名")))
                        .put("required", new JSONArray().put("action"))));

        // 4.3 原厂助手委派（保留兼容）
        if (ConfigManager.isPartEnabled(ctx, "stock-assistant-scaffold")) {
            decls.put(new JSONObject()
                    .put("name", "delegate_stock_assistant")
                    .put("description", "将单句原子系统控制指令委派给本机原厂语音助手（如小爱/小布/YOYO/Bixby 或自学习助手）并监督执行")
                    .put("parameters", new JSONObject().put("type", "OBJECT")
                            .put("properties", new JSONObject()
                                    .put("atomic_command", prop("STRING", "简短单句原子指令，如“打开勿扰模式”")))
                            .put("required", new JSONArray().put("atomic_command"))));
        }

        // 5. 资产卡写回
        if (ConfigManager.isPartEnabled(ctx, "fast-nlu-assets")) {
            decls.put(new JSONObject()
                    .put("name", "record_asset_route")
                    .put("description", "将新验证成功的应用深链或确定性操作路径写回本机资产卡")
                    .put("parameters", new JSONObject().put("type", "OBJECT")
                            .put("properties", new JSONObject()
                                    .put("intent_key", prop("STRING", "意图键名，如 app:某功能"))
                                    .put("action_spec", prop("STRING", "可直接复用的命令或 URI"))
                                    .put("note", prop("STRING", "简短备注")))
                            .put("required", new JSONArray().put("intent_key").put("action_spec"))));
        }

        // 6 & 7. 长期记忆与临时待办
        if (ConfigManager.isPartEnabled(ctx, "dual-memory")) {
            decls.put(new JSONObject()
                    .put("name", "manage_pocket_ledger")
                    .put("description", "管理「临时待办本」(取件码/房间号/临时待办，不进长期记忆)：action=add|done|list")
                    .put("parameters", new JSONObject().put("type", "OBJECT")
                            .put("properties", new JSONObject()
                                    .put("action", prop("STRING", "add | done | list"))
                                    .put("topic", prop("STRING", "简短标题或要划掉的关键词/ID"))
                                    .put("note", prop("STRING", "详情内容"))
                                    .put("ttl_hours", prop("INTEGER", "有效小时数，默认 24")))
                            .put("required", new JSONArray().put("action"))));

            decls.put(new JSONObject()
                    .put("name", "manage_memory_vault")
                    .put("description", "检索或归档长期记忆库 (SQLite FTS5 + USER.md)：action=search|remember")
                    .put("parameters", new JSONObject().put("type", "OBJECT")
                            .put("properties", new JSONObject()
                                    .put("action", prop("STRING", "search | remember"))
                                    .put("query_or_title", prop("STRING", "搜索词或记忆标题"))
                                    .put("body", prop("STRING", "要记住的机主习惯/纠偏经验"))
                                    .put("pin_to_user_md", prop("BOOLEAN", "是否同步钉入 USER.md 头部")))
                            .put("required", new JSONArray().put("action").put("query_or_title"))));
        }

        // 8. 通知读取与免解锁秒回
        if (ConfigManager.isPartEnabled(ctx, "notif-responder")) {
            decls.put(new JSONObject()
                    .put("name", "notif_quick_reply")
                    .put("description", "查看近期通知或通过 RemoteInput 免解锁后台秒回消息：action=list|reply")
                    .put("parameters", new JSONObject().put("type", "OBJECT")
                            .put("properties", new JSONObject()
                                    .put("action", prop("STRING", "list | reply"))
                                    .put("target", prop("STRING", "发送人名称、包名或通知 key（留空默认最新可回复通知）"))
                                    .put("message", prop("STRING", "回复文本")))
                            .put("required", new JSONArray().put("action"))));
        }

        // 9. 桌面外骨骼远控
        if (ConfigManager.isPartEnabled(ctx, "exo-remote")) {
            decls.put(buildExoRemoteToolDeclaration());
        }

        // 10 & 11. 热配置与热换肤
        if (ConfigManager.isPartEnabled(ctx, "dropin-skills")) {
            decls.put(new JSONObject()
                    .put("name", "update_config")
                    .put("description", "热修改语音播报、连续语音对话、震动、透明度、思考深度、桌面外骨骼路由及档位等配置")
                    .put("parameters", new JSONObject().put("type", "OBJECT")
                            .put("properties", new JSONObject()
                                    .put("tts_mode", prop("STRING", "OFF | HEADSET_ONLY | VOICE_WAKE_ONLY | ALWAYS"))
                                    .put("continuous_voice_mode", prop("BOOLEAN", "是否开启免手点连续语音对话"))
                                    .put("haptic_enabled", prop("BOOLEAN", "是否开启触觉反馈"))
                                    .put("hud_alpha", prop("NUMBER", "悬浮窗透明度 0.45~1.0"))
                                    .put("thinking_policy", prop("STRING", "AUTO | LOW | HIGH | XHIGH"))
                                    .put("exo_route_mode", prop("STRING", "桌面外骨骼路由模式：auto（优先手机，失败转电脑） | prefer_exo（优先电脑，离线回落手机，兼容旧值 desktop_first） | local_only（仅手机）"))
                                    .put("exo_tier", prop("STRING", "桌面外骨骼默认档位：auto | l1_web | errand_no_qa | l3_main"))
                                    .put("patch", new JSONObject().put("type", "OBJECT")
                                            .put("description", "可选配置补丁对象（如 profile、parts 等）")))));
        }

        decls.put(new JSONObject()
                .put("name", "update_theme")
                .put("description", "实时热更新界面配色、圆角与字号倍率")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("purpose", prop("STRING", "修改说明"))
                                .put("name", prop("STRING", "主题名"))
                                .put("bg", prop("STRING", "主背景 #RRGGBB"))
                                .put("surface", prop("STRING", "顶底栏 #RRGGBB"))
                                .put("card", prop("STRING", "AI卡片 #RRGGBB"))
                                .put("userCard", prop("STRING", "用户卡片 #RRGGBB"))
                                .put("border", prop("STRING", "描边 #RRGGBB"))
                                .put("accent", prop("STRING", "强调色 #RRGGBB"))
                                .put("cornerRadiusDp", prop("INTEGER", "圆角 4~24"))
                                .put("fontScale", prop("NUMBER", "字号倍率 0.85~1.30")))
                        .put("required", new JSONArray().put("purpose"))));

        JSONArray surfaceModuleEnum = new JSONArray()
                .put(DynamicSurfaceAssembler.MODULE_REMOTE)
                .put(DynamicSurfaceAssembler.MODULE_STEALTH)
                .put(DynamicSurfaceAssembler.MODULE_POCKET)
                .put(DynamicSurfaceAssembler.MODULE_CONNECT)
                .put(DynamicSurfaceAssembler.MODULE_BG_DISPLAY)
                .put(DynamicSurfaceAssembler.MODULE_MEMORY);
        decls.put(new JSONObject()
                .put("name", "assemble_surface")
                .put("description", "当用户当前需求需要直观操作手机上的远程连接电脑、银行与游戏隐身、临时备忘、电脑直连、后台副屏或我的记忆时，主动调用此工具在主界面顶部显示 1–3 张最相关功能卡片，用完可传 dismiss 收起")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("modules", new JSONObject().put("type", "ARRAY")
                                        .put("description", "要在主界面显示的 1–3 张功能卡片 ID：remote | stealth | pocket | connect | bg_display | memory")
                                        .put("items", new JSONObject().put("type", "STRING")
                                                .put("description", "功能卡片 ID：remote | stealth | pocket | connect | bg_display | memory")
                                                .put("enum", surfaceModuleEnum)))
                                .put("dismiss", new JSONObject().put("type", "ARRAY")
                                        .put("description", "可选：要从主界面收起的功能卡片 ID 列表")
                                        .put("items", new JSONObject().put("type", "STRING")
                                                .put("description", "要收起的功能卡片 ID")
                                                .put("enum", surfaceModuleEnum)))
                                .put("reason", prop("STRING", "简短中文说明为什么显示或收起这些功能卡片")))));

        decls.put(new JSONObject()
                .put("name", "configure_workspace")
                .put("description", "按机主自然语言现场装入、收起或调整功能模块顺序，或在宽屏平板上切换单双栏与右侧默认模块（伴随顶部吊装落位动画实时生效）")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("action", prop("STRING", "get | mount | unmount | reorder | set_side_module | set_layout | reset"))
                                .put("module", prop("STRING", "功能模块：exo（电脑联动）| console（快捷操作）| apps（能力清单/应用直达）| memory（备忘习惯）| doctor（体检授权），容错中文别名"))
                                .put("modules", new JSONObject().put("type", "ARRAY")
                                        .put("description", "可选：reorder 排序数组或批量 mount/unmount 的模块列表")
                                        .put("items", prop("STRING", "模块 ID 或中文别名")))
                                .put("position", prop("INTEGER", "可选：mount 时的插入位置（从 0 开始）"))
                                .put("layout", prop("STRING", "set_layout 时的布局模式：auto | dual | single")))
                        .put("required", new JSONArray().put("action"))));

        decls.put(buildShellmindControlToolDeclaration());
        appendLocalUtilityToolDeclarations(decls);
        appendMultiBrainTopicToolDeclaration(decls);

        return decls;
    }

    /**
     * 挂载组合扩展工具 {@link LocalUtilityToolPack#TOOL_START_MULTI_BRAIN_TOPIC}，支持无项目发起多脑/匿名议题讨论。
     */
    static void appendMultiBrainTopicToolDeclaration(JSONArray decls) throws Exception {
        if (decls == null) return;
        JSONObject wrapper = LocalUtilityToolPack.exportMultiBrainTopicToolSchema();
        JSONObject fn = wrapper != null ? wrapper.optJSONObject("function") : null;
        if (fn == null) return;
        String name = fn.optString("name", "").trim();
        if (name.isEmpty()) return;
        decls.put(new JSONObject()
                .put("name", name)
                .put("description", fn.optString("description", ""))
                .put("parameters", upperSchemaTypes(fn.optJSONObject("parameters"))));
    }

    /**
     * 将 F3 {@link LocalUtilityToolPack} 提供的 4 类免无障碍本地实用工具正式挂入本机工具声明：
     * 1. web_search_and_digest（联网直查）
     * 2. read_local_document（本机文档/PDF/扫描件读取）
     * 3. delegate_to_desktop_session（跨端会话委派）
     * 4. fetch_return_catchup（群聊三句速览）
     */
    static void appendLocalUtilityToolDeclarations(JSONArray decls) throws Exception {
        if (decls == null) return;
        JSONArray openAiTools = LocalUtilityToolPack.exportOpenAiToolSchemas();
        for (int i = 0; i < openAiTools.length(); i++) {
            JSONObject wrapper = openAiTools.optJSONObject(i);
            if (wrapper == null) continue;
            JSONObject fn = wrapper.optJSONObject("function");
            if (fn == null) continue;
            String name = fn.optString("name", "").trim();
            if (name.isEmpty()) continue;
            JSONObject decl = new JSONObject()
                    .put("name", name)
                    .put("description", fn.optString("description", ""))
                    .put("parameters", upperSchemaTypes(fn.optJSONObject("parameters")));
            decls.put(decl);
        }
    }

    private static JSONObject upperSchemaTypes(JSONObject schema) throws Exception {
        if (schema == null) return new JSONObject().put("type", "OBJECT").put("properties", new JSONObject());
        JSONObject copy = new JSONObject(schema.toString());
        if (copy.has("type")) {
            copy.put("type", copy.getString("type").toUpperCase(Locale.ROOT));
        }
        JSONObject props = copy.optJSONObject("properties");
        if (props != null) {
            JSONArray names = props.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String k = names.getString(i);
                    JSONObject child = props.optJSONObject(k);
                    if (child != null) {
                        props.put(k, upperSchemaTypes(child));
                    }
                }
            }
        }
        if (copy.has("items") && copy.optJSONObject("items") != null) {
            copy.put("items", upperSchemaTypes(copy.optJSONObject("items")));
        }
        return copy;
    }

    static JSONObject buildShellmindControlToolDeclaration() throws Exception {
        JSONArray actionEnum = new JSONArray()
                .put("inspect_capabilities")
                .put("discover_engines")
                .put("connect_host")
                .put("switch_agent_host")
                .put("revive_bg_display");
        return new JSONObject()
                .put("name", "shellmind_control")
                .put("description", "通用声明式手机端自控原语：一次性读取当前设备实时连接态/主机清单/权限与副屏现状、动态发现局域网与热点中的桌面外骨骼引擎、按最优通道连接电脑主机、按引擎实际返回清单切换目标宿主，或按本机已授权限合法唤醒后台副屏（无需翻找配置文件）")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("action", new JSONObject()
                                        .put("type", "STRING")
                                        .put("description", "自控动作：inspect_capabilities | discover_engines | connect_host | switch_agent_host | revive_bg_display")
                                        .put("enum", actionEnum))
                                .put("host_id", prop("STRING", "可选：目标电脑主机 hostId（留空则使用当前活跃主机或自动选择最优通道）"))
                                .put("agent_host_id", prop("STRING", "switch_agent_host 时要切换的目标执行宿主 ID（支持 auto 或引擎实际返回的任一 hostId）"))
                                .put("agent_host_name", prop("STRING", "可选：目标执行宿主的显示名称"))
                                .put("timeout_ms", prop("INTEGER", "discover_engines 时的探测毫秒数（300~3000，默认 1200）")))
                        .put("required", new JSONArray().put("action")));
    }

    static JSONObject buildExoRemoteToolDeclaration() throws Exception {
        return new JSONObject()
                .put("name", "exo_remote")
                .put("description", "联动已连接的电脑端外骨骼中枢：查状态、发指令、拍板确认、跨角色对话及图文同步")
                .put("parameters", new JSONObject().put("type", "OBJECT")
                        .put("properties", new JSONObject()
                                .put("action", prop("STRING", "state | command | decide | dialogue_send | dialogue_list | artifact_upload"))
                                .put("command", prop("STRING", "command 时的远控指令如 /continue 或 /compact"))
                                .put("question_id", prop("STRING", "decide 拍板时的 questionId"))
                                .put("option_index", prop("INTEGER", "decide 拍板时的 1-based 选项序号"))
                                .put("target", prop("STRING", "目标角色或工单：@coordinator | @worker.errand | @qa.blackbox | @T-..."))
                                .put("message", prop("STRING", "dialogue_send 时的消息内容"))
                                .put("ticket_id", prop("STRING", "可选工单 ID（如 T-...）"))
                                .put("urgent", prop("BOOLEAN", "是否加急对话"))
                                .put("label", prop("STRING", "artifact_upload 时的产物标签/标题"))
                                .put("note", prop("STRING", "artifact_upload 时的补充说明"))
                                .put("image_b64", prop("STRING", "artifact_upload 时的可选 JPEG Base64（留空则自动截取当前后台副屏）"))
                                .put("tier", prop("STRING", "执行档位：auto | l1_web | errand_no_qa | l3_main"))
                                .put("context_mode", prop("STRING", "上下文模式：life | engineering")))
                        .put("required", new JSONArray().put("action")));
    }

    private static JSONObject prop(String type, String desc) throws Exception {
        return new JSONObject().put("type", type).put("description", desc);
    }

    private static JSONObject requestGeminiNative(
            Context ctx,
            String baseUrl,
            String apiKey,
            String model,
            String networkRoute,
            String thinkingLevel,
            String sysPrompt,
            JSONArray toolDecls,
            JSONArray history,
            boolean withThinking,
            int connectTimeoutMs,
            int readTimeoutMs
    ) throws Exception {
        String cleanBase = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        URL url = new URL(cleanBase + "/models/" + model + ":generateContent");
        Proxy proxy = ModelProfileManager.resolveProxy(ctx, cleanBase, networkRoute);
        try {
            return executeGeminiNativeOnce(url, apiKey, thinkingLevel, sysPrompt, toolDecls,
                    history, withThinking, connectTimeoutMs, readTimeoutMs, proxy);
        } catch (IOException transportErr) {
            if (proxy != Proxy.NO_PROXY) {
                ExecutionGuard.assertCloudCallPermitted(ExecutionGuard.getCurrentOrActiveTurn(), model);
                ModelProfileManager.invalidateHostRoute(cleanBase);
                return executeGeminiNativeOnce(url, apiKey, thinkingLevel, sysPrompt, toolDecls,
                        history, withThinking, connectTimeoutMs, readTimeoutMs, Proxy.NO_PROXY);
            }
            throw transportErr;
        }
    }

    private static JSONObject executeGeminiNativeOnce(
            URL url,
            String apiKey,
            String thinkingLevel,
            String sysPrompt,
            JSONArray toolDecls,
            JSONArray history,
            boolean withThinking,
            int connectTimeoutMs,
            int readTimeoutMs,
            Proxy proxy
    ) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) (proxy == Proxy.NO_PROXY ? url.openConnection() : url.openConnection(proxy));
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("x-goog-api-key", apiKey);

            JSONObject payload = buildGeminiRequestBody(
                    sysPrompt, history, toolDecls, withThinking, thinkingLevel);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            String body = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
            if (code < 200 || code >= 300) {
                throw new RuntimeException("HTTP " + code + ": " + body);
            }
            return new JSONObject(body);
        } finally {
            conn.disconnect();
        }
    }

    /**
     * OpenAI / 火山方舟豆包 / DeepSeek / 通义 / OpenRouter (/chat/completions) 请求体构建（纯静态可测）
     */
    static JSONObject buildOpenAiRequestBody(
            String model,
            String sysPrompt,
            JSONArray geminiHistory,
            JSONArray geminiDecls
    ) throws Exception {
        List<JSONObject> rawMessages = new ArrayList<>();
        rawMessages.add(new JSONObject().put("role", "system").put("content", sysPrompt != null ? sysPrompt : ""));

        int lastUserPromptIdx = findLastPureUserPromptIndex(geminiHistory);
        ArrayDeque<String> pendingCallIds = new ArrayDeque<>();
        int len = geminiHistory != null ? geminiHistory.length() : 0;
        for (int i = 0; i < len; i++) {
            JSONObject turn = geminiHistory.optJSONObject(i);
            if (turn == null) continue;
            String role = turn.optString("role", "user");
            JSONArray parts = turn.optJSONArray("parts");
            if (parts == null) continue;

            if ("model".equals(role)) {
                StringBuilder textBuf = new StringBuilder();
                StringBuilder reasoningBuf = new StringBuilder();
                JSONArray toolCalls = new JSONArray();
                for (int p = 0; p < parts.length(); p++) {
                    JSONObject part = parts.optJSONObject(p);
                    if (part == null) continue;
                    if (part.has("text")) {
                        if (part.optBoolean("thought", false)) {
                            String thoughtText = part.optString("text", "");
                            if (!thoughtText.isEmpty()) {
                                if (reasoningBuf.length() > 0) reasoningBuf.append('\n');
                                reasoningBuf.append(thoughtText);
                            }
                        } else {
                            textBuf.append(part.optString("text"));
                        }
                    }
                    if (part.has("functionCall")) {
                        JSONObject fc = part.getJSONObject("functionCall");
                        String callId = fc.optString("id", "").trim();
                        if (callId.isEmpty()) callId = "call_" + i + "_" + p;
                        pendingCallIds.addLast(callId);
                        toolCalls.put(new JSONObject()
                                .put("id", callId)
                                .put("type", "function")
                                .put("function", new JSONObject()
                                        .put("name", fc.getString("name"))
                                        .put("arguments", fc.optJSONObject("args") != null
                                                ? fc.getJSONObject("args").toString() : "{}")));
                    }
                }
                if (textBuf.length() == 0 && toolCalls.length() == 0) {
                    continue;
                }
                JSONObject assistantMsg = new JSONObject().put("role", "assistant");
                assistantMsg.put("content", textBuf.length() > 0 ? textBuf.toString() : JSONObject.NULL);
                if (toolCalls.length() > 0) {
                    assistantMsg.put("tool_calls", toolCalls);
                    if (i >= lastUserPromptIdx && reasoningBuf.length() > 0) {
                        assistantMsg.put("reasoning_content", reasoningBuf.toString());
                    }
                }
                rawMessages.add(assistantMsg);
            } else {
                StringBuilder userTextOnly = new StringBuilder();
                JSONArray multimodalContent = new JSONArray();
                boolean hasMedia = false;

                for (int p = 0; p < parts.length(); p++) {
                    JSONObject part = parts.optJSONObject(p);
                    if (part == null) continue;
                    if (part.has("text")) {
                        String t = part.getString("text");
                        userTextOnly.append(userTextOnly.length() > 0 ? "\n" : "").append(t);
                        multimodalContent.put(new JSONObject().put("type", "text").put("text", t));
                    } else if (part.has("inlineData")) {
                        hasMedia = true;
                        JSONObject inline = part.getJSONObject("inlineData");
                        String mime = inline.optString("mimeType", "image/jpeg");
                        String b64 = inline.optString("data", "");
                        if (mime.startsWith("image/")) {
                            multimodalContent.put(new JSONObject()
                                    .put("type", "image_url")
                                    .put("image_url", new JSONObject()
                                            .put("url", "data:" + mime + ";base64," + b64)));
                        } else if (mime.startsWith("audio/")) {
                            String fmt = mime.contains("mp3") ? "mp3" : "wav";
                            multimodalContent.put(new JSONObject()
                                    .put("type", "input_audio")
                                    .put("input_audio", new JSONObject()
                                            .put("data", b64)
                                            .put("format", fmt)));
                        }
                    } else if (part.has("functionResponse")) {
                        JSONObject fr = part.getJSONObject("functionResponse");
                        String respId = fr.optString("id", "").trim();
                        if (respId.isEmpty()) {
                            respId = !pendingCallIds.isEmpty() ? pendingCallIds.pollFirst() : ("call_prev_" + p);
                        } else {
                            pendingCallIds.remove(respId);
                        }
                        rawMessages.add(new JSONObject()
                                .put("role", "tool")
                                .put("tool_call_id", respId)
                                .put("content", fr.optJSONObject("response") != null
                                        ? fr.getJSONObject("response").toString() : "{}"));
                    }
                }

                if (hasMedia) {
                    rawMessages.add(new JSONObject().put("role", "user").put("content", multimodalContent));
                } else if (userTextOnly.length() > 0) {
                    rawMessages.add(new JSONObject().put("role", "user").put("content", userTextOnly.toString()));
                }
            }
        }

        JSONArray messages = sanitizeOpenAiMessages(rawMessages);

        JSONObject req = new JSONObject()
                .put("model", model)
                .put("messages", messages);

        if (geminiDecls != null && geminiDecls.length() > 0) {
            JSONArray oaiTools = new JSONArray();
            for (int i = 0; i < geminiDecls.length(); i++) {
                JSONObject d = geminiDecls.getJSONObject(i);
                oaiTools.put(new JSONObject()
                        .put("type", "function")
                        .put("function", new JSONObject()
                                .put("name", d.getString("name"))
                                .put("description", d.optString("description"))
                                .put("parameters", lowerSchemaTypes(d.optJSONObject("parameters")))));
            }
            if (oaiTools.length() > 0) {
                req.put("tools", oaiTools);
            }
        }
        return req;
    }

    private static int findLastPureUserPromptIndex(JSONArray geminiHistory) {
        if (geminiHistory == null) return -1;
        int lastIdx = -1;
        for (int i = 0; i < geminiHistory.length(); i++) {
            JSONObject turn = geminiHistory.optJSONObject(i);
            if (turn == null) continue;
            if ("model".equals(turn.optString("role", "user"))) continue;
            JSONArray parts = turn.optJSONArray("parts");
            if (parts == null) continue;
            boolean hasFuncResp = false;
            boolean hasUserContent = false;
            for (int p = 0; p < parts.length(); p++) {
                JSONObject part = parts.optJSONObject(p);
                if (part == null) continue;
                if (part.has("functionResponse")) {
                    hasFuncResp = true;
                    break;
                }
                if (part.has("text") || part.has("inlineData")) {
                    hasUserContent = true;
                }
            }
            if (!hasFuncResp && hasUserContent) {
                lastIdx = i;
            }
        }
        return lastIdx;
    }

    /**
     * 协议自愈消毒：剥离任何未完整配对 role="tool" 响应的孤立 assistant.tool_calls，
     * 同时跳过所有缺少有效前置 tool_calls 的孤立 role="tool" 消息，防止残缺历史引发永久 HTTP 400。
     */
    private static JSONArray sanitizeOpenAiMessages(List<JSONObject> rawMessages) throws Exception {
        JSONArray clean = new JSONArray();
        if (rawMessages == null || rawMessages.isEmpty()) return clean;
        int n = rawMessages.size();
        for (int i = 0; i < n; i++) {
            JSONObject msg = rawMessages.get(i);
            if (msg == null) continue;
            String role = msg.optString("role", "");
            if ("tool".equals(role)) {
                // 没有任何已接受前置 assistant.tool_calls 的孤立 tool 响应直接跳过
                continue;
            }
            if ("assistant".equals(role)) {
                JSONArray tcs = msg.optJSONArray("tool_calls");
                if (tcs != null && tcs.length() > 0) {
                    Set<String> expectedIds = new LinkedHashSet<>();
                    boolean hasBlankId = false;
                    for (int k = 0; k < tcs.length(); k++) {
                        JSONObject tc = tcs.optJSONObject(k);
                        String cid = tc != null ? tc.optString("id", "").trim() : "";
                        if (cid.isEmpty()) {
                            hasBlankId = true;
                        } else {
                            expectedIds.add(cid);
                        }
                    }

                    Map<String, JSONObject> matchedTools = new LinkedHashMap<>();
                    int j = i + 1;
                    while (j < n) {
                        JSONObject next = rawMessages.get(j);
                        if (next == null || !"tool".equals(next.optString("role", ""))) {
                            break;
                        }
                        String tid = next.optString("tool_call_id", "").trim();
                        if (expectedIds.contains(tid) && !matchedTools.containsKey(tid)) {
                            matchedTools.put(tid, next);
                        }
                        j++;
                    }

                    boolean complete = !hasBlankId
                            && !expectedIds.isEmpty()
                            && matchedTools.size() == expectedIds.size();
                    if (complete) {
                        clean.put(msg);
                        for (JSONObject toolMsg : matchedTools.values()) {
                            clean.put(toolMsg);
                        }
                    } else {
                        // 存在孤立/未配对 tool_calls：剥离 tool_calls 与 reasoning_content，仅在有正文时保留
                        boolean hasTextContent = msg.has("content")
                                && !msg.isNull("content")
                                && !msg.optString("content", "").trim().isEmpty();
                        if (hasTextContent) {
                            JSONObject stripped = new JSONObject(msg.toString());
                            stripped.remove("tool_calls");
                            stripped.remove("reasoning_content");
                            clean.put(stripped);
                        }
                    }
                    i = j - 1;
                    continue;
                }
            }
            clean.put(msg);
        }
        return clean;
    }

    /**
     * OpenAI / 火山方舟豆包 / DeepSeek / 通义 / OpenRouter (/chat/completions) 工具调用 + 图文/音频桥接器
     */
    private static JSONObject requestOpenAiCompatible(
            Context ctx,
            String baseUrl,
            String apiKey,
            String model,
            String networkRoute,
            String sysPrompt,
            JSONArray geminiDecls,
            JSONArray geminiHistory
    ) throws Exception {
        String cleanBase = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
        String endpoint = cleanBase.endsWith("/chat/completions") ? cleanBase : (cleanBase + "/chat/completions");
        URL url = new URL(endpoint);
        Proxy proxy = ModelProfileManager.resolveProxy(ctx, cleanBase, networkRoute);
        try {
            return executeOpenAiCompatibleOnce(url, apiKey, model, sysPrompt, geminiDecls, geminiHistory, proxy);
        } catch (IOException transportErr) {
            if (proxy != Proxy.NO_PROXY) {
                ExecutionGuard.assertCloudCallPermitted(ExecutionGuard.getCurrentOrActiveTurn(), model);
                ModelProfileManager.invalidateHostRoute(cleanBase);
                return executeOpenAiCompatibleOnce(url, apiKey, model, sysPrompt, geminiDecls, geminiHistory, Proxy.NO_PROXY);
            }
            throw transportErr;
        }
    }

    private static JSONObject executeOpenAiCompatibleOnce(
            URL url,
            String apiKey,
            String model,
            String sysPrompt,
            JSONArray geminiDecls,
            JSONArray geminiHistory,
            Proxy proxy
    ) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) (proxy == Proxy.NO_PROXY
                ? url.openConnection() : url.openConnection(proxy));
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(60000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);

            JSONObject req = buildOpenAiRequestBody(model, sysPrompt, geminiHistory, geminiDecls);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(req.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            String body = readStream(code >= 200 && code < 300 ? conn.getInputStream() : conn.getErrorStream());
            if (code < 200 || code >= 300) {
                throw new RuntimeException("OpenAI-API HTTP " + code + ": " + body);
            }

            // 归一化为 Gemini candidates 结构，供上层零分叉处理；畸形工具参数附带错误字段供执行层拒执自纠
            JSONObject oaiResp = new JSONObject(body);
            return normalizeOpenAiResponseToGemini(oaiResp);
        } finally {
            conn.disconnect();
        }
    }

    public static String describeImageWithHelper(Context ctx, String jpegBase64, String userQuestion) throws Exception {
        JSONObject helper = ModelProfileManager.getSlot(ctx, "helper");
        String baseUrl = helper.optString("baseUrl", "").trim();
        String model = helper.optString("model", "").trim();
        String proto = helper.optString("wireProtocol", ModelProfileManager.PROTO_OPENAI);
        String route = helper.optString("networkRoute", "auto");
        String apiKey = ModelProfileManager.getApiKeyForSlot(ctx, "helper");
        if (baseUrl.isEmpty() || model.isEmpty() || apiKey.isEmpty()) return "";

        String prompt = "你是只负责客观看图描述的视觉副手。请精准提取图中的所有文字、按钮、报错信息和界面布局，回答用户问题："
                + (userQuestion != null ? userQuestion : "");
        JSONArray parts = new JSONArray()
                .put(new JSONObject().put("text", prompt))
                .put(new JSONObject().put("inlineData", new JSONObject()
                        .put("mimeType", "image/jpeg")
                        .put("data", jpegBase64)));
        JSONArray hist = new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts));

        JSONObject resp = ModelProfileManager.PROTO_GEMINI.equals(proto)
                ? requestGeminiNative(ctx, baseUrl, apiKey, model, route, "LOW", "客观准确看图汇报", new JSONArray(), hist, false, 6000, 15000)
                : requestOpenAiCompatible(ctx, baseUrl, apiKey, model, route, "客观准确看图汇报", new JSONArray(), hist);
        return extractPlainText(resp);
    }

    public static String transcribeAudioWithHelper(Context ctx, byte[] wavBytes) throws Exception {
        JSONObject helper = ModelProfileManager.getSlot(ctx, "helper");
        String baseUrl = helper.optString("baseUrl", "").trim();
        String model = helper.optString("model", "").trim();
        String proto = helper.optString("wireProtocol", ModelProfileManager.PROTO_OPENAI);
        String route = helper.optString("networkRoute", "auto");
        String apiKey = ModelProfileManager.getApiKeyForSlot(ctx, "helper");
        if (baseUrl.isEmpty() || model.isEmpty() || apiKey.isEmpty()) return "";

        String b64 = android.util.Base64.encodeToString(wavBytes, android.util.Base64.NO_WRAP);
        JSONArray parts = new JSONArray()
                .put(new JSONObject().put("text", "请逐字转写这段中文语音为纯文本，不要额外解释。"))
                .put(new JSONObject().put("inlineData", new JSONObject()
                        .put("mimeType", "audio/wav")
                        .put("data", b64)));
        JSONArray hist = new JSONArray().put(new JSONObject().put("role", "user").put("parts", parts));

        JSONObject resp = ModelProfileManager.PROTO_GEMINI.equals(proto)
                ? requestGeminiNative(ctx, baseUrl, apiKey, model, route, "LOW", "精确语音转写", new JSONArray(), hist, false, 6000, 12000)
                : requestOpenAiCompatible(ctx, baseUrl, apiKey, model, route, "精确语音转写", new JSONArray(), hist);
        return extractPlainText(resp);
    }

    private static String extractPlainText(JSONObject geminiNormalized) {
        if (geminiNormalized == null) return "";
        JSONArray cands = geminiNormalized.optJSONArray("candidates");
        if (cands == null || cands.length() == 0) return "";
        JSONArray parts = cands.optJSONObject(0).optJSONObject("content") != null
                ? cands.optJSONObject(0).optJSONObject("content").optJSONArray("parts") : null;
        if (parts == null) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < parts.length(); i++) {
            JSONObject p = parts.optJSONObject(i);
            if (p != null && p.has("text") && !p.optBoolean("thought", false)) {
                sb.append(p.optString("text"));
            }
        }
        return sb.toString().trim();
    }

    private static JSONObject lowerSchemaTypes(JSONObject schema) throws Exception {
        if (schema == null) return new JSONObject().put("type", "object");
        JSONObject copy = new JSONObject(schema.toString());
        if (copy.has("type")) {
            copy.put("type", copy.getString("type").toLowerCase());
        }
        JSONObject props = copy.optJSONObject("properties");
        if (props != null) {
            JSONArray names = props.names();
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    String k = names.getString(i);
                    props.put(k, lowerSchemaTypes(props.optJSONObject(k)));
                }
            }
        }
        if (copy.has("items") && copy.optJSONObject("items") != null) {
            copy.put("items", lowerSchemaTypes(copy.optJSONObject("items")));
        }
        return copy;
    }

    private static String readStream(InputStream is) throws Exception {
        if (is == null) return "";
        StringBuilder sb = new StringBuilder();
        try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
            String line;
            while ((line = br.readLine()) != null) sb.append(line);
        }
        return sb.toString();
    }

    /**
     * 纯静态 OpenAI SSE 行解析器：支持 `data: {...}` 增量提取 `choices[0].delta.content`、
     * 思考流 `reasoning_content` 与 `data: [DONE]` 结束标记。
     */
    public static SseParseResult parseOpenAiSseLine(String rawLine) {
        if (rawLine == null) return SseParseResult.EMPTY;
        String trimmed = rawLine.trim();
        if (trimmed.isEmpty() || trimmed.startsWith(":") || !trimmed.startsWith("data:")) {
            return SseParseResult.EMPTY;
        }
        String payload = trimmed.substring(5).trim();
        if (payload.isEmpty()) return SseParseResult.EMPTY;
        if ("[DONE]".equals(payload)) {
            return new SseParseResult("", "", true);
        }
        try {
            JSONObject obj = new JSONObject(payload);
            JSONArray choices = obj.optJSONArray("choices");
            if (choices == null || choices.length() == 0) {
                return SseParseResult.EMPTY;
            }
            JSONObject first = choices.optJSONObject(0);
            if (first == null) return SseParseResult.EMPTY;
            JSONObject delta = first.optJSONObject("delta");
            if (delta == null) {
                delta = first.optJSONObject("message");
            }
            String content = "";
            String thought = "";
            if (delta != null) {
                if (delta.has("content") && !delta.isNull("content")) {
                    content = delta.optString("content", "");
                }
                if (delta.has("reasoning_content") && !delta.isNull("reasoning_content")) {
                    thought = delta.optString("reasoning_content", "");
                }
            }
            String finishReason = first.isNull("finish_reason") ? "" : first.optString("finish_reason", "").trim();
            boolean done = !finishReason.isEmpty() && !"null".equalsIgnoreCase(finishReason);
            if (content.isEmpty() && thought.isEmpty() && !done) {
                return SseParseResult.EMPTY;
            }
            return new SseParseResult(content, thought, done);
        } catch (Throwable ignored) {
            return SseParseResult.EMPTY;
        }
    }

    /**
     * 纯静态 Gemini SSE 行解析器：支持 `streamGenerateContent?alt=sse` 返回的 `data: {...}`，
     * 过滤 `thought=true` 思考块并提取正文增量片段。
     */
    public static SseParseResult parseGeminiSseLine(String rawLine) {
        if (rawLine == null) return SseParseResult.EMPTY;
        String trimmed = rawLine.trim();
        if (trimmed.isEmpty() || trimmed.startsWith(":") || !trimmed.startsWith("data:")) {
            return SseParseResult.EMPTY;
        }
        String payload = trimmed.substring(5).trim();
        if (payload.isEmpty()) return SseParseResult.EMPTY;
        if ("[DONE]".equals(payload)) {
            return new SseParseResult("", "", true);
        }
        try {
            JSONObject obj = new JSONObject(payload);
            JSONArray candidates = obj.optJSONArray("candidates");
            if (candidates == null || candidates.length() == 0) {
                return SseParseResult.EMPTY;
            }
            JSONObject first = candidates.optJSONObject(0);
            if (first == null) return SseParseResult.EMPTY;
            JSONObject content = first.optJSONObject("content");
            JSONArray parts = content != null ? content.optJSONArray("parts") : null;
            StringBuilder deltaBuf = new StringBuilder();
            StringBuilder thoughtBuf = new StringBuilder();
            if (parts != null) {
                for (int i = 0; i < parts.length(); i++) {
                    JSONObject p = parts.optJSONObject(i);
                    if (p == null || !p.has("text") || p.isNull("text")) continue;
                    String piece = p.optString("text", "");
                    if (piece.isEmpty()) continue;
                    if (p.optBoolean("thought", false)) {
                        thoughtBuf.append(piece);
                    } else {
                        deltaBuf.append(piece);
                    }
                }
            }
            String finishReason = first.isNull("finishReason") ? "" : first.optString("finishReason", "").trim();
            boolean done = !finishReason.isEmpty() && !"null".equalsIgnoreCase(finishReason);
            if (deltaBuf.length() == 0 && thoughtBuf.length() == 0 && !done) {
                return SseParseResult.EMPTY;
            }
            return new SseParseResult(deltaBuf.toString(), thoughtBuf.toString(), done);
        } catch (Throwable ignored) {
            return SseParseResult.EMPTY;
        }
    }

    /**
     * 纯静态 SSE 流消费器：逐行读取输入流并按协议分发 onDelta，流结束触发 onComplete。
     * 若上游代理不支持 SSE 而直接返回完整 JSON 响应，亦自动容错抽取正文。
     */
    public static String consumeSseStream(
            InputStream is,
            boolean openAiMode,
            StreamListener listener
    ) throws IOException {
        StringBuilder fullText = new StringBuilder();
        StringBuilder nonSseFallback = new StringBuilder();
        boolean sawSseDataLine = false;
        if (is != null) {
            try (BufferedReader br = new BufferedReader(new InputStreamReader(is, StandardCharsets.UTF_8))) {
                String line;
                while ((line = br.readLine()) != null) {
                    String trimmed = line.trim();
                    if (trimmed.startsWith("data:")) {
                        sawSseDataLine = true;
                        SseParseResult parsed = openAiMode
                                ? parseOpenAiSseLine(trimmed)
                                : parseGeminiSseLine(trimmed);
                        if (parsed.hasDelta()) {
                            fullText.append(parsed.deltaText);
                            if (listener != null) {
                                listener.onDelta(parsed.deltaText);
                            }
                        }
                        if (parsed.done && "[DONE]".equals(trimmed.substring(5).trim())) {
                            break;
                        }
                    } else if (!sawSseDataLine && nonSseFallback.length() < 262_144) {
                        nonSseFallback.append(line);
                    }
                }
            }
        }
        if (!sawSseDataLine && nonSseFallback.length() > 0) {
            String fallbackText = extractFallbackNonSseText(nonSseFallback.toString(), openAiMode);
            if (!fallbackText.isEmpty()) {
                fullText.append(fallbackText);
                if (listener != null) {
                    listener.onDelta(fallbackText);
                }
            }
        }
        String finalText = fullText.toString();
        if (listener != null) {
            listener.onComplete(finalText);
        }
        return finalText;
    }

    private static String extractFallbackNonSseText(String rawJson, boolean openAiMode) {
        if (rawJson == null || rawJson.trim().isEmpty()) return "";
        try {
            JSONObject obj = new JSONObject(rawJson.trim());
            if (openAiMode) {
                JSONArray choices = obj.optJSONArray("choices");
                if (choices != null && choices.length() > 0) {
                    JSONObject msg = choices.optJSONObject(0).optJSONObject("message");
                    if (msg != null && msg.has("content") && !msg.isNull("content")) {
                        return msg.optString("content", "");
                    }
                }
                return "";
            }
            return extractPlainText(obj);
        } catch (Throwable ignored) {
            return "";
        }
    }

    static JSONObject buildOpenAiStreamingRequestBody(
            String model,
            String sysPrompt,
            JSONArray geminiHistory,
            JSONArray geminiDecls
    ) throws Exception {
        JSONObject req = buildOpenAiRequestBody(model, sysPrompt, geminiHistory, geminiDecls);
        req.put("stream", true);
        return req;
    }

    static String buildGeminiStreamingUrl(String baseUrl, String model) {
        String cleanBase = baseUrl != null && baseUrl.endsWith("/")
                ? baseUrl.substring(0, baseUrl.length() - 1)
                : (baseUrl != null ? baseUrl : "");
        return cleanBase + "/models/" + model + ":streamGenerateContent?alt=sse";
    }

    /**
     * SSE 流式对话调用入口（同时兼容 OpenAI stream:true 与 Gemini streamGenerateContent?alt=sse），
     * 保留原有同步 generateWithFailover 100% 兼容，供语音流式抢跑播报与逐字打字机上屏接入。
     */
    public static String generateStreaming(
            Context ctx,
            String baseUrl,
            String apiKey,
            String preferredModel,
            String thinkingLevel,
            String modeDesc,
            String currentThemeJson,
            JSONArray history,
            boolean sensitiveScreenConfinement,
            String latestUserText,
            StreamListener listener
    ) {
        return generateStreaming(
                ctx, baseUrl, apiKey, preferredModel, thinkingLevel,
                modeDesc, currentThemeJson, history, sensitiveScreenConfinement,
                latestUserText, true, listener
        );
    }

    public static String generateStreaming(
            Context ctx,
            String baseUrl,
            String apiKey,
            String preferredModel,
            String thinkingLevel,
            String modeDesc,
            String currentThemeJson,
            JSONArray history,
            boolean sensitiveScreenConfinement,
            String latestUserText,
            boolean disableTools,
            StreamListener listener
    ) {
        try {
            ExecutionGuard.assertCloudCallPermitted(ExecutionGuard.getCurrentOrActiveTurn(), preferredModel);
            ModelProfileManager.syncPrimaryFromPrefs(ctx);
            JSONObject primarySlot = ModelProfileManager.getSlot(ctx, "primary");
            String slotRoute = primarySlot.optString("networkRoute", "auto");
            boolean openAiMode = ModelProfileManager.PROTO_OPENAI.equals(primarySlot.optString("wireProtocol"))
                    || isOpenAiProtocol(ctx, baseUrl);
            String effectiveThink = resolveAdaptiveThinking(ctx, thinkingLevel, latestUserText, 1);
            String sysPrompt = buildFrozenSystemInstruction(
                    ctx, modeDesc, currentThemeJson, sensitiveScreenConfinement);
            JSONArray toolDecls = disableTools
                    ? new JSONArray()
                    : buildToolDeclarations(ctx, sensitiveScreenConfinement, latestUserText);

            if (openAiMode) {
                String cleanBase = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
                String endpoint = cleanBase.endsWith("/chat/completions") ? cleanBase : (cleanBase + "/chat/completions");
                URL url = new URL(endpoint);
                Proxy proxy = ModelProfileManager.resolveProxy(ctx, cleanBase, slotRoute);
                final boolean[] emitted = {false};
                StreamListener guardListener = wrapEmissionTracker(listener, emitted);
                try {
                    return executeOpenAiStreamingOnce(
                            url, apiKey, preferredModel, sysPrompt, toolDecls, history, proxy, guardListener);
                } catch (IOException transportErr) {
                    if (!emitted[0] && proxy != Proxy.NO_PROXY) {
                        ExecutionGuard.assertCloudCallPermitted(ExecutionGuard.getCurrentOrActiveTurn(), preferredModel);
                        ModelProfileManager.invalidateHostRoute(cleanBase);
                        return executeOpenAiStreamingOnce(
                                url, apiKey, preferredModel, sysPrompt, toolDecls, history, Proxy.NO_PROXY, guardListener);
                    }
                    throw transportErr;
                }
            }

            List<String> models = ModelProfileManager.getFailoverCascade(ctx, preferredModel);
            String primaryModel = models.isEmpty()
                    ? (preferredModel != null ? preferredModel.trim() : "")
                    : models.get(0);
            if (models.size() > 1 && shouldSkipCoolingPrimary(primaryModel, System.currentTimeMillis())) {
                models = orderCandidatesWithCooldown(models, primaryModel, preferredFailoverModel);
            }
            Exception lastErr = null;
            for (int i = 0; i < models.size(); i++) {
                ExecutionGuard.assertCloudCallPermitted(ExecutionGuard.getCurrentOrActiveTurn(), preferredModel);
                String candidateModel = models.get(i);
                URL url = new URL(buildGeminiStreamingUrl(baseUrl, candidateModel));
                String cleanBase = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
                Proxy proxy = ModelProfileManager.resolveProxy(ctx, cleanBase, slotRoute);
                final boolean[] emitted = {false};
                StreamListener guardListener = wrapEmissionTracker(listener, emitted);
                int connTimeout = i == 0 ? 6000 : 8000;
                int readTimeout = 60_000;
                boolean useThinking = supportsGeminiThinking(candidateModel);
                try {
                    return executeGeminiStreamingOnce(
                            url, apiKey, effectiveThink, sysPrompt, toolDecls, history,
                            useThinking, connTimeout, readTimeout, proxy, guardListener);
                } catch (IOException transportErr) {
                    if (!emitted[0] && proxy != Proxy.NO_PROXY) {
                        try {
                            ModelProfileManager.invalidateHostRoute(cleanBase);
                            return executeGeminiStreamingOnce(
                                    url, apiKey, effectiveThink, sysPrompt, toolDecls, history,
                                    useThinking, connTimeout, readTimeout, Proxy.NO_PROXY, guardListener);
                        } catch (Exception retryErr) {
                            lastErr = retryErr;
                        }
                    } else {
                        lastErr = transportErr;
                    }
                } catch (Exception e) {
                    lastErr = e;
                }
                if (emitted[0] || !isRetryableModelError(lastErr)) {
                    throw lastErr;
                }
            }
            throw lastErr != null ? lastErr : new RuntimeException("所有候选流式模型均不可用");
        } catch (Exception e) {
            if (listener != null) {
                listener.onError(humanizeApiError(e));
            }
            return "";
        }
    }

    private static StreamListener wrapEmissionTracker(StreamListener delegate, boolean[] emitted) {
        return new StreamListener() {
            @Override
            public void onDelta(String textChunk) {
                if (textChunk != null && !textChunk.isEmpty()) {
                    emitted[0] = true;
                }
                if (delegate != null) delegate.onDelta(textChunk);
            }

            @Override
            public void onComplete(String fullText) {
                if (delegate != null) delegate.onComplete(fullText);
            }

            @Override
            public void onError(String err) {
                if (delegate != null) delegate.onError(err);
            }
        };
    }

    private static String executeOpenAiStreamingOnce(
            URL url,
            String apiKey,
            String model,
            String sysPrompt,
            JSONArray geminiDecls,
            JSONArray geminiHistory,
            Proxy proxy,
            StreamListener listener
    ) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) (proxy == Proxy.NO_PROXY
                ? url.openConnection() : url.openConnection(proxy));
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(8000);
            conn.setReadTimeout(60_000);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Accept", "text/event-stream");
            conn.setRequestProperty("Authorization", "Bearer " + apiKey);

            JSONObject req = buildOpenAiStreamingRequestBody(model, sysPrompt, geminiHistory, geminiDecls);
            try (OutputStream os = conn.getOutputStream()) {
                os.write(req.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String errBody = readStream(conn.getErrorStream());
                throw new RuntimeException("OpenAI-API HTTP " + code + ": " + errBody);
            }
            return consumeSseStream(conn.getInputStream(), true, listener);
        } finally {
            conn.disconnect();
        }
    }

    private static String executeGeminiStreamingOnce(
            URL url,
            String apiKey,
            String thinkingLevel,
            String sysPrompt,
            JSONArray toolDecls,
            JSONArray history,
            boolean withThinking,
            int connectTimeoutMs,
            int readTimeoutMs,
            Proxy proxy,
            StreamListener listener
    ) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) (proxy == Proxy.NO_PROXY
                ? url.openConnection() : url.openConnection(proxy));
        try {
            conn.setRequestMethod("POST");
            conn.setConnectTimeout(connectTimeoutMs);
            conn.setReadTimeout(readTimeoutMs);
            conn.setDoOutput(true);
            conn.setRequestProperty("Content-Type", "application/json; charset=UTF-8");
            conn.setRequestProperty("Accept", "text/event-stream");
            conn.setRequestProperty("x-goog-api-key", apiKey);

            JSONObject payload = buildGeminiRequestBody(
                    sysPrompt, history, toolDecls, withThinking, thinkingLevel);

            try (OutputStream os = conn.getOutputStream()) {
                os.write(payload.toString().getBytes(StandardCharsets.UTF_8));
            }

            int code = conn.getResponseCode();
            if (code < 200 || code >= 300) {
                String errBody = readStream(conn.getErrorStream());
                throw new RuntimeException("HTTP " + code + ": " + errBody);
            }
            return consumeSseStream(conn.getInputStream(), false, listener);
        } finally {
            conn.disconnect();
        }
    }
}
