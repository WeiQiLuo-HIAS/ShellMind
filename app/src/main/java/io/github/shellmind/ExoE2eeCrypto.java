package io.github.shellmind;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * 外骨骼引擎端到端加密信封 (exo-e2ee-v1) 与一码全包配对链接解析器 (exo://pair?v=1&d=...)：
 * 1. 纯 JDK/Android javax.crypto 实现，零第三方依赖，纯 JVM 单元测试与 Android API 26+ 100% 一致；
 * 2. AES-256-GCM (12 字节 IV + 128 位 AuthTag)，输出 ciphertext || 16B authTag 与桌面 Node.js 字节级对齐；
 * 3. 请求与响应均使用带 keyId / ts / nonce 绑定的独立 AAD，并在解密时严格校验时间窗与 nonce 匹配防重放；
 * 4. 支持解析 exo://pair?v=1&d=<base64url(JSON)>、纯 JSON 文本、普通远程引擎地址与 6 位配对码。
 */
public final class ExoE2eeCrypto {

    public static final int ENVELOPE_VERSION = 1;
    public static final int KEY_BYTES = 32;
    public static final int IV_BYTES = 12;
    public static final int GCM_TAG_BITS = 128;
    public static final int NONCE_BYTES = 16;
    public static final long DEFAULT_MAX_CLOCK_SKEW_MS = 300_000L;

    public static final String E2EE_ENDPOINT_PATH = "/api/exoskeleton/v1/e2ee";
    public static final String HEADER_ENC = "X-Exo-Enc";
    public static final String HEADER_KEY_ID = "X-Exo-Key-Id";
    public static final String ENC_SCHEME_VALUE = "aes-256-gcm-v1";
    public static final String REQ_AAD_PREFIX = "exo-e2ee-v1:";
    public static final String RESP_AAD_PREFIX = "exo-e2ee-v1-resp:";

    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final char[] HEX_CHARS = "0123456789abcdef".toCharArray();
    private static final Pattern EXO_PAIR_URI_PATTERN = Pattern.compile(
            "(?i)exo://pair\\?[A-Za-z0-9\\-._~%!$&'()*+,;=/?@]+");
    private static final Pattern HTTP_URL_PATTERN = Pattern.compile(
            "(?i)\\bhttps?://[A-Za-z0-9\\-._~:/?#@!$&'*+,;=%\\[\\]]+");
    private static final Pattern SIX_DIGIT_CODE_PATTERN = Pattern.compile("^\\d{6}$");

    public static final class EncryptedEnvelope {
        public final JSONObject bodyJson;
        public final String ivBase64;
        public final String ctBase64;
        public final long ts;
        public final String nonce;
        public final String keyId;
        public final String aadText;
        public final Map<String, String> headers;

        public EncryptedEnvelope(
                JSONObject bodyJson,
                String ivBase64,
                String ctBase64,
                long ts,
                String nonce,
                String keyId,
                String aadText,
                Map<String, String> headers
        ) {
            this.bodyJson = bodyJson;
            this.ivBase64 = ivBase64;
            this.ctBase64 = ctBase64;
            this.ts = ts;
            this.nonce = nonce;
            this.keyId = keyId;
            this.aadText = aadText;
            this.headers = headers != null
                    ? Collections.unmodifiableMap(new LinkedHashMap<>(headers))
                    : Collections.emptyMap();
        }
    }

    public static final class DecryptedResponse {
        public final int status;
        public final JSONObject data;
        public final long respTs;
        public final String nonce;
        public final String rawPlaintext;

        public DecryptedResponse(int status, JSONObject data, long respTs, String nonce, String rawPlaintext) {
            this.status = status;
            this.data = data != null ? data : new JSONObject();
            this.respTs = respTs;
            this.nonce = nonce != null ? nonce : "";
            this.rawPlaintext = rawPlaintext != null ? rawPlaintext : "";
        }
    }

    public static final class PairPayload {
        public final boolean ok;
        public final String sourceKind; // "exo_uri" | "json" | "remote_url" | "pair_code" | ""
        public final int version;
        public final String hostId;
        public final String hostName;
        public final List<String> lanUrls;
        public final String usbUrl;
        public final List<String> remoteUrls;
        public final String token;
        public final String e2eeKey;
        public final String keyId;
        public final String pairCode;
        public final String error;

        public PairPayload(
                boolean ok,
                String sourceKind,
                int version,
                String hostId,
                String hostName,
                List<String> lanUrls,
                String usbUrl,
                List<String> remoteUrls,
                String token,
                String e2eeKey,
                String keyId,
                String pairCode,
                String error
        ) {
            this.ok = ok;
            this.sourceKind = sourceKind != null ? sourceKind : "";
            this.version = version > 0 ? version : 1;
            this.hostId = hostId != null ? hostId.trim() : "";
            this.hostName = cleanHumanText(hostName);
            this.lanUrls = lanUrls != null
                    ? Collections.unmodifiableList(new ArrayList<>(lanUrls))
                    : Collections.emptyList();
            this.usbUrl = usbUrl != null ? usbUrl.trim() : "";
            this.remoteUrls = remoteUrls != null
                    ? Collections.unmodifiableList(new ArrayList<>(remoteUrls))
                    : Collections.emptyList();
            this.token = token != null ? token.trim() : "";
            this.e2eeKey = e2eeKey != null ? e2eeKey.trim() : "";
            this.keyId = keyId != null ? keyId.trim().toLowerCase(Locale.ROOT) : "";
            this.pairCode = pairCode != null ? pairCode.trim() : "";
            this.error = error != null ? error.trim() : "";
        }

        public static PairPayload fail(String error) {
            return new PairPayload(false, "", 1, "", "",
                    Collections.emptyList(), "", Collections.emptyList(),
                    "", "", "", "", error);
        }

        public boolean hasE2ee() {
            return isValidKeyBase64(e2eeKey) && isValidKeyId(keyId);
        }
    }

    private ExoE2eeCrypto() {}

    // ==================== 纯 Java Base64 / Base64Url / Hex ====================

    public static String encodeBase64(byte[] raw) {
        if (raw == null) return "";
        return Base64.getEncoder().encodeToString(raw);
    }

    public static byte[] decodeBase64(String b64) {
        if (b64 == null) throw new IllegalArgumentException("empty_base64");
        String cleaned = b64.replaceAll("\\s+", "");
        if (cleaned.isEmpty()) throw new IllegalArgumentException("empty_base64");
        return Base64.getDecoder().decode(cleaned);
    }

    public static String encodeBase64Url(byte[] raw) {
        if (raw == null) return "";
        return Base64.getUrlEncoder().withoutPadding().encodeToString(raw);
    }

    public static byte[] decodeBase64Url(String raw) {
        if (raw == null) throw new IllegalArgumentException("empty_base64url");
        String cleaned = raw.replaceAll("\\s+", "")
                .replace('+', '-')
                .replace('/', '_');
        if (cleaned.isEmpty()) throw new IllegalArgumentException("empty_base64url");
        int mod = cleaned.length() % 4;
        if (mod == 2) cleaned += "==";
        else if (mod == 3) cleaned += "=";
        else if (mod == 1) throw new IllegalArgumentException("invalid_base64url_length");
        return Base64.getUrlDecoder().decode(cleaned);
    }

    public static String bytesToHex(byte[] bytes) {
        if (bytes == null || bytes.length == 0) return "";
        char[] out = new char[bytes.length * 2];
        for (int i = 0; i < bytes.length; i++) {
            int v = bytes[i] & 0xFF;
            out[i * 2] = HEX_CHARS[v >>> 4];
            out[i * 2 + 1] = HEX_CHARS[v & 0x0F];
        }
        return new String(out);
    }

    public static String generateRandomNonceHex() {
        byte[] buf = new byte[NONCE_BYTES];
        SECURE_RANDOM.nextBytes(buf);
        return bytesToHex(buf);
    }

    public static byte[] generateRandomIv12() {
        byte[] iv = new byte[IV_BYTES];
        SECURE_RANDOM.nextBytes(iv);
        return iv;
    }

    public static boolean isValidKeyBase64(String keyBase64) {
        if (keyBase64 == null || keyBase64.trim().isEmpty()) return false;
        try {
            byte[] decoded = decodeBase64(keyBase64);
            return decoded.length == KEY_BYTES;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isValidKeyId(String keyId) {
        if (keyId == null) return false;
        return keyId.trim().matches("^[0-9a-fA-F]{8}$");
    }

    public static String buildRequestAad(String keyId, long ts, String nonce) {
        return REQ_AAD_PREFIX + normalizeKeyId(keyId) + ":" + ts + ":" + safeTrim(nonce);
    }

    public static String buildResponseAad(String keyId, long respTs, String nonce) {
        return RESP_AAD_PREFIX + normalizeKeyId(keyId) + ":" + respTs + ":" + safeTrim(nonce);
    }

    // ==================== AES-256-GCM 加解密核心 ====================

    public static byte[] encryptAesGcm(byte[] key32, byte[] iv12, byte[] aad, byte[] plaintext) throws Exception {
        validateKeyAndIv(key32, iv12);
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        SecretKeySpec keySpec = new SecretKeySpec(key32, "AES");
        GCMParameterSpec gcmSpec = new GCMParameterSpec(GCM_TAG_BITS, iv12);
        cipher.init(Cipher.ENCRYPT_MODE, keySpec, gcmSpec);
        if (aad != null && aad.length > 0) {
            cipher.updateAAD(aad);
        }
        return cipher.doFinal(plaintext != null ? plaintext : new byte[0]);
    }

    public static byte[] decryptAesGcm(byte[] key32, byte[] iv12, byte[] aad, byte[] cipherWithTag) throws Exception {
        validateKeyAndIv(key32, iv12);
        if (cipherWithTag == null || cipherWithTag.length < (GCM_TAG_BITS / 8)) {
            throw new SecurityException("e2ee_ciphertext_too_short");
        }
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        SecretKeySpec keySpec = new SecretKeySpec(key32, "AES");
        GCMParameterSpec gcmSpec = new GCMParameterSpec(GCM_TAG_BITS, iv12);
        cipher.init(Cipher.DECRYPT_MODE, keySpec, gcmSpec);
        if (aad != null && aad.length > 0) {
            cipher.updateAAD(aad);
        }
        return cipher.doFinal(cipherWithTag);
    }

    /**
     * 加密标准外骨骼请求信封（随机 12B IV + 随机 16B hex nonce + 当前时间戳）。
     */
    public static EncryptedEnvelope encryptRequestEnvelope(
            String e2eeKeyB64,
            String keyId,
            String bearerToken,
            String method,
            String path,
            JSONObject bodyObj
    ) throws Exception {
        byte[] key32 = decodeAndValidateKey(e2eeKeyB64);
        byte[] iv12 = generateRandomIv12();
        long ts = System.currentTimeMillis();
        String nonce = generateRandomNonceHex();
        return encryptRequestEnvelopeDeterministic(
                key32, keyId, bearerToken, method, path, bodyObj, iv12, ts, nonce);
    }

    /**
     * 确定性加密请求信封（允许外部传入固定 key32 / iv12 / ts / nonce，便于跨端与 Node.js 字节级对拍测试）。
     */
    public static EncryptedEnvelope encryptRequestEnvelopeDeterministic(
            byte[] key32,
            String keyId,
            String bearerToken,
            String method,
            String path,
            JSONObject bodyObj,
            byte[] iv12,
            long ts,
            String nonce
    ) throws Exception {
        String normKeyId = normalizeKeyId(keyId);
        if (!isValidKeyId(normKeyId)) {
            throw new IllegalArgumentException("invalid_key_id");
        }
        String normMethod = safeTrim(method).toUpperCase(Locale.ROOT);
        if (normMethod.isEmpty()) normMethod = "GET";
        String normPath = safeTrim(path);
        if (normPath.isEmpty() || !normPath.startsWith("/")) {
            throw new IllegalArgumentException("invalid_request_path");
        }
        String safeNonce = safeTrim(nonce);
        if (safeNonce.isEmpty()) {
            throw new IllegalArgumentException("empty_nonce");
        }

        JSONObject inner = new JSONObject();
        inner.put("method", normMethod);
        inner.put("path", normPath);
        if (bodyObj != null) {
            inner.put("body", bodyObj);
        }
        byte[] plaintextBytes = inner.toString().getBytes(StandardCharsets.UTF_8);

        return encryptRawRequestPayloadDeterministic(
                key32, normKeyId, bearerToken, plaintextBytes, iv12, ts, safeNonce);
    }

    /**
     * 对已序列化明文字节做确定性请求信封封装（供固定跨端向量测试使用）。
     */
    public static EncryptedEnvelope encryptRawRequestPayloadDeterministic(
            byte[] key32,
            String keyId,
            String bearerToken,
            byte[] plaintextBytes,
            byte[] iv12,
            long ts,
            String nonce
    ) throws Exception {
        String normKeyId = normalizeKeyId(keyId);
        if (!isValidKeyId(normKeyId)) {
            throw new IllegalArgumentException("invalid_key_id");
        }
        String aadText = buildRequestAad(normKeyId, ts, nonce);
        byte[] aadBytes = aadText.getBytes(StandardCharsets.UTF_8);
        byte[] ctBytes = encryptAesGcm(key32, iv12, aadBytes, plaintextBytes);

        String ivB64 = encodeBase64(iv12);
        String ctB64 = encodeBase64(ctBytes);

        JSONObject env = new JSONObject();
        env.put("v", ENVELOPE_VERSION);
        env.put("iv", ivB64);
        env.put("ct", ctB64);
        env.put("ts", ts);
        env.put("nonce", nonce);

        Map<String, String> headers = new LinkedHashMap<>();
        if (bearerToken != null && !bearerToken.trim().isEmpty()) {
            headers.put("Authorization", "Bearer " + bearerToken.trim());
        }
        headers.put(HEADER_ENC, ENC_SCHEME_VALUE);
        headers.put(HEADER_KEY_ID, normKeyId);
        headers.put("Content-Type", "application/json; charset=utf-8");
        headers.put("Accept", "application/json");

        return new EncryptedEnvelope(env, ivB64, ctB64, ts, nonce, normKeyId, aadText, headers);
    }

    /**
     * 服务端响应加密辅助方法（主要用于纯 JVM 双向加密与防篡改测试，字节格式与桌面 Node.js 一致）。
     */
    public static JSONObject encryptResponseEnvelopeDeterministic(
            byte[] key32,
            String keyId,
            int status,
            JSONObject dataObj,
            byte[] iv12,
            long respTs,
            String nonce
    ) throws Exception {
        String normKeyId = normalizeKeyId(keyId);
        JSONObject inner = new JSONObject();
        inner.put("status", status);
        inner.put("data", dataObj != null ? dataObj : new JSONObject());
        byte[] pt = inner.toString().getBytes(StandardCharsets.UTF_8);
        byte[] aad = buildResponseAad(normKeyId, respTs, nonce).getBytes(StandardCharsets.UTF_8);
        byte[] ct = encryptAesGcm(key32, iv12, aad, pt);

        JSONObject env = new JSONObject();
        env.put("v", ENVELOPE_VERSION);
        env.put("iv", encodeBase64(iv12));
        env.put("ct", encodeBase64(ct));
        env.put("ts", respTs);
        env.put("nonce", nonce);
        return env;
    }

    /**
     * 解密并校验外骨骼响应信封（默认 5 分钟时间窗 + 严格 nonce 匹配 + AES-GCM AuthTag 验签）。
     */
    public static DecryptedResponse decryptResponseEnvelope(
            String e2eeKeyB64,
            String keyId,
            String expectedNonce,
            JSONObject respEnvelope
    ) throws Exception {
        return decryptResponseEnvelope(
                e2eeKeyB64,
                keyId,
                expectedNonce,
                respEnvelope,
                System.currentTimeMillis(),
                DEFAULT_MAX_CLOCK_SKEW_MS
        );
    }

    public static DecryptedResponse decryptResponseEnvelope(
            String e2eeKeyB64,
            String keyId,
            String expectedNonce,
            JSONObject respEnvelope,
            long nowMs,
            long maxSkewMs
    ) throws Exception {
        if (respEnvelope == null) {
            throw new SecurityException("e2ee_empty_response");
        }
        byte[] key32 = decodeAndValidateKey(e2eeKeyB64);
        String normKeyId = normalizeKeyId(keyId);
        if (!isValidKeyId(normKeyId)) {
            throw new IllegalArgumentException("invalid_key_id");
        }

        int version = respEnvelope.optInt("v", ENVELOPE_VERSION);
        if (version != ENVELOPE_VERSION) {
            throw new SecurityException("e2ee_unsupported_version:" + version);
        }

        String ivB64 = respEnvelope.optString("iv", "").trim();
        String ctB64 = respEnvelope.optString("ct", "").trim();
        String respNonce = respEnvelope.optString("nonce", "").trim();
        long respTs = respEnvelope.optLong("ts", -1L);
        if (ivB64.isEmpty() || ctB64.isEmpty() || respNonce.isEmpty() || respTs <= 0L) {
            throw new SecurityException("e2ee_malformed_envelope");
        }

        long allowedSkew = maxSkewMs > 0L ? maxSkewMs : DEFAULT_MAX_CLOCK_SKEW_MS;
        if (Math.abs(nowMs - respTs) > allowedSkew) {
            throw new SecurityException("e2ee_timestamp_out_of_window");
        }
        String cleanExpectedNonce = safeTrim(expectedNonce);
        if (!cleanExpectedNonce.isEmpty() && !constantTimeEquals(cleanExpectedNonce, respNonce)) {
            throw new SecurityException("e2ee_nonce_mismatch");
        }

        byte[] iv12 = decodeBase64(ivB64);
        byte[] ctBytes = decodeBase64(ctB64);
        byte[] aadBytes = buildResponseAad(normKeyId, respTs, respNonce).getBytes(StandardCharsets.UTF_8);

        byte[] ptBytes;
        try {
            ptBytes = decryptAesGcm(key32, iv12, aadBytes, ctBytes);
        } catch (SecurityException se) {
            throw se;
        } catch (Exception ex) {
            throw new SecurityException("e2ee_decrypt_failed", ex);
        }

        String plainText = new String(ptBytes, StandardCharsets.UTF_8);
        JSONObject inner = new JSONObject(plainText);
        int status = inner.optInt("status", 200);
        JSONObject dataObj = inner.optJSONObject("data");
        if (dataObj == null) {
            Object rawData = inner.opt("data");
            dataObj = new JSONObject();
            if (rawData != null && rawData != JSONObject.NULL) {
                dataObj.put("value", rawData);
            }
        }
        return new DecryptedResponse(status, dataObj, respTs, respNonce, plainText);
    }

    /**
     * 解密请求信封（辅助验证与跨端测试用，严格使用请求侧 AAD 与时间窗校验）。
     */
    public static JSONObject decryptRequestEnvelopeForVerify(
            byte[] key32,
            String keyId,
            JSONObject reqEnvelope,
            long nowMs,
            long maxSkewMs
    ) throws Exception {
        if (reqEnvelope == null) throw new SecurityException("e2ee_empty_request");
        String normKeyId = normalizeKeyId(keyId);
        String ivB64 = reqEnvelope.optString("iv", "").trim();
        String ctB64 = reqEnvelope.optString("ct", "").trim();
        String nonce = reqEnvelope.optString("nonce", "").trim();
        long ts = reqEnvelope.optLong("ts", -1L);
        if (ivB64.isEmpty() || ctB64.isEmpty() || nonce.isEmpty() || ts <= 0L) {
            throw new SecurityException("e2ee_malformed_envelope");
        }
        long allowedSkew = maxSkewMs > 0L ? maxSkewMs : DEFAULT_MAX_CLOCK_SKEW_MS;
        if (Math.abs(nowMs - ts) > allowedSkew) {
            throw new SecurityException("e2ee_timestamp_out_of_window");
        }
        byte[] iv12 = decodeBase64(ivB64);
        byte[] ctBytes = decodeBase64(ctB64);
        byte[] aadBytes = buildRequestAad(normKeyId, ts, nonce).getBytes(StandardCharsets.UTF_8);
        byte[] ptBytes;
        try {
            ptBytes = decryptAesGcm(key32, iv12, aadBytes, ctBytes);
        } catch (Exception ex) {
            throw new SecurityException("e2ee_decrypt_failed", ex);
        }
        return new JSONObject(new String(ptBytes, StandardCharsets.UTF_8));
    }

    // ==================== 一码全包配对链接解析 exo://pair?v=1&d=... ====================

    /**
     * 解析剪贴板或深链中的配对信息，按优先级支持：
     * 1. exo://pair?v=1&d=<base64url(JSON)>
     * 2. 纯 JSON 文本
     * 3. 普通远程引擎 URL（https://... / Tailscale / IPv6 / 私网局域网）
     * 4. 纯 6 位数字配对码
     */
    public static PairPayload parsePairUri(String rawInput) {
        if (rawInput == null || rawInput.trim().isEmpty()) {
            return PairPayload.fail("内容为空，请粘贴电脑端生成的配对链接或远程地址");
        }
        String trimmed = rawInput.trim();

        // 1. 检测 exo://pair?... 链接（支持前后夹杂说明文字）
        Matcher uriMatcher = EXO_PAIR_URI_PATTERN.matcher(trimmed);
        if (uriMatcher.find()) {
            String candidateUri = trimTrailingPunctuation(uriMatcher.group());
            return parseExoPairUriStrict(candidateUri);
        }

        // 2. 纯 JSON 文本
        if (trimmed.startsWith("{") && trimmed.endsWith("}")) {
            try {
                JSONObject obj = new JSONObject(trimmed);
                return parsePayloadJson(obj, "json");
            } catch (Throwable t) {
                return PairPayload.fail("配对信息格式有误，请重新从电脑端复制");
            }
        }

        // 3. 纯 6 位数字配对码
        String digitsOnly = trimmed.replaceAll("\\s+", "");
        if (SIX_DIGIT_CODE_PATTERN.matcher(digitsOnly).matches()) {
            return new PairPayload(true, "pair_code", 1, "", "",
                    Collections.emptyList(), "", Collections.emptyList(),
                    "", "", "", digitsOnly, "");
        }

        // 4. 文本或整串中提取普通远程引擎地址
        String extractedUrl = extractSafeEngineUrl(trimmed);
        if (!extractedUrl.isEmpty()) {
            List<String> lanUrls = new ArrayList<>();
            List<String> remoteUrls = new ArrayList<>();
            String usbUrl = "";
            classifyEngineUrl(extractedUrl, lanUrls, remoteUrls);
            if (ConfigManager.isUsbLoopbackUrl(extractedUrl)) {
                usbUrl = normalizeEngineOriginOrBase(extractedUrl);
            }
            return new PairPayload(true, "remote_url", 1, "", "",
                    lanUrls, usbUrl, remoteUrls, "", "", "", "", "");
        }

        return PairPayload.fail("未识别到有效的配对链接、JSON 或远程地址");
    }

    /**
     * 快速嗅探剪贴板文本是否包含一码全包 exo://pair 链接或有效配对 JSON。
     */
    public static boolean looksLikePairClipboardText(String raw) {
        if (raw == null || raw.trim().isEmpty()) return false;
        String t = raw.trim();
        if (EXO_PAIR_URI_PATTERN.matcher(t).find()) return true;
        if (t.startsWith("{") && t.endsWith("}")) {
            PairPayload parsed = parsePairUri(t);
            return parsed.ok && ("json".equals(parsed.sourceKind));
        }
        return false;
    }

    /**
     * 构造标准的 exo://pair?v=1&d=<base64url(JSON)> 配对链接（用于往返测试与分享导出）。
     */
    public static String buildPairUri(PairPayload payload) {
        if (payload == null) return "";
        try {
            JSONObject obj = new JSONObject();
            obj.put("v", payload.version > 0 ? payload.version : 1);
            if (!payload.hostId.isEmpty()) obj.put("hostId", payload.hostId);
            if (!payload.hostName.isEmpty()) obj.put("hostName", payload.hostName);
            if (!payload.lanUrls.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (String u : payload.lanUrls) arr.put(u);
                obj.put("lanUrls", arr);
            }
            if (!payload.usbUrl.isEmpty()) obj.put("usbUrl", payload.usbUrl);
            if (!payload.remoteUrls.isEmpty()) {
                JSONArray arr = new JSONArray();
                for (String u : payload.remoteUrls) arr.put(u);
                obj.put("remoteUrls", arr);
            }
            if (!payload.token.isEmpty()) obj.put("token", payload.token);
            if (!payload.e2eeKey.isEmpty()) obj.put("e2eeKey", payload.e2eeKey);
            if (!payload.keyId.isEmpty()) obj.put("keyId", payload.keyId);
            if (!payload.pairCode.isEmpty()) obj.put("pairCode", payload.pairCode);
            String encoded = encodeBase64Url(obj.toString().getBytes(StandardCharsets.UTF_8));
            return "exo://pair?v=" + (payload.version > 0 ? payload.version : 1) + "&d=" + encoded;
        } catch (Throwable ignored) {
            return "";
        }
    }

    private static PairPayload parseExoPairUriStrict(String uriStr) {
        try {
            URI uri = URI.create(uriStr);
            if (!"exo".equalsIgnoreCase(uri.getScheme()) || !"pair".equalsIgnoreCase(uri.getHost())) {
                return PairPayload.fail("不是有效的外骨骼配对链接");
            }
            String rawQuery = uri.getRawQuery();
            if (rawQuery == null || rawQuery.trim().isEmpty()) {
                return PairPayload.fail("配对链接缺少参数");
            }
            String dParam = "";
            for (String pair : rawQuery.split("&")) {
                int eq = pair.indexOf('=');
                if (eq <= 0) continue;
                String k = pair.substring(0, eq).trim();
                String v = pair.substring(eq + 1).trim();
                if ("d".equals(k)) {
                    dParam = v.contains("%")
                            ? URLDecoder.decode(v, "UTF-8")
                            : v;
                    break;
                }
            }
            if (dParam.isEmpty()) {
                return PairPayload.fail("配对链接缺少配置数据");
            }
            byte[] jsonBytes = decodeBase64Url(dParam);
            JSONObject obj = new JSONObject(new String(jsonBytes, StandardCharsets.UTF_8));
            return parsePayloadJson(obj, "exo_uri");
        } catch (Throwable t) {
            return PairPayload.fail("无法解析配对链接，请重新从电脑端复制");
        }
    }

    private static PairPayload parsePayloadJson(JSONObject root, String sourceKind) {
        if (root == null) return PairPayload.fail("配置内容为空");
        JSONObject obj = root.optJSONObject("bootstrapBundle");
        if (obj == null) obj = root;

        int version = obj.optInt("v", root.optInt("v", 1));
        String hostId = firstNonEmpty(
                obj.optString("hostId", ""),
                root.optString("hostId", ""),
                obj.optString("deviceId", ""));
        String hostName = firstNonEmpty(
                obj.optString("hostName", ""),
                obj.optString("desktopName", ""),
                obj.optString("machineName", ""),
                root.optString("hostName", ""),
                root.optString("desktopName", ""));
        String token = firstNonEmpty(
                obj.optString("token", ""),
                obj.optString("apiToken", ""),
                obj.optString("hubToken", ""),
                root.optString("token", ""),
                root.optString("hubToken", ""));
        String e2eeKey = firstNonEmpty(
                obj.optString("e2eeKey", ""),
                root.optString("e2eeKey", ""));
        String keyId = firstNonEmpty(
                obj.optString("keyId", ""),
                root.optString("keyId", "")).toLowerCase(Locale.ROOT);
        String pairCode = firstNonEmpty(
                obj.optString("pairCode", ""),
                obj.optString("pairingCode", ""),
                root.optString("pairCode", ""));

        Set<String> lanSet = new LinkedHashSet<>();
        Set<String> remoteSet = new LinkedHashSet<>();
        String usbUrl = "";

        String rawUsb = firstNonEmpty(obj.optString("usbUrl", ""), root.optString("usbUrl", ""));
        if (!rawUsb.isEmpty()) {
            String safeUsb = normalizeEngineOriginOrBase(rawUsb);
            if (!safeUsb.isEmpty() && ConfigManager.isUsbLoopbackUrl(safeUsb)) {
                usbUrl = safeUsb;
            }
        }

        collectUrlsIntoSet(obj.optJSONArray("lanUrls"), lanSet, false);
        collectSingleUrlIntoSet(obj.optString("lanUrl", ""), lanSet, false);
        collectSingleUrlIntoSet(obj.optString("hubUrl", ""), lanSet, false);
        collectUrlsIntoSet(obj.optJSONArray("remoteUrls"), remoteSet, true);
        collectSingleUrlIntoSet(obj.optString("remoteUrl", ""), remoteSet, true);
        collectSingleUrlIntoSet(obj.optString("remoteEngineUrl", ""), remoteSet, true);

        // 兼容旧版 candidateUrls / hubUrls，自动分桶
        for (String arrayKey : new String[]{"candidateUrls", "hubUrls"}) {
            JSONArray arr = obj.optJSONArray(arrayKey);
            if (arr == null) continue;
            for (int i = 0; i < arr.length(); i++) {
                String raw = arr.optString(i, "").trim();
                if (raw.isEmpty()) continue;
                String safe = sanitizeEngineUrl(raw);
                if (safe.isEmpty()) continue;
                if (ConfigManager.isUsbLoopbackUrl(safe)) {
                    if (usbUrl.isEmpty()) usbUrl = normalizeEngineOriginOrBase(safe);
                } else {
                    classifyEngineUrl(safe, lanSet, remoteSet);
                }
            }
        }

        // 若没有放任何 e2eeKey 但提供了非法 key 则清空并报错提示
        if (!e2eeKey.isEmpty() && !isValidKeyBase64(e2eeKey)) {
            return PairPayload.fail("端到端加密密钥长度无效（需 32 字节 Base64）");
        }
        if (!keyId.isEmpty() && !isValidKeyId(keyId)) {
            return PairPayload.fail("端到端密钥标识无效（需 8 位十六进制）");
        }

        boolean hasAnyPayload = !lanSet.isEmpty()
                || !remoteSet.isEmpty()
                || !usbUrl.isEmpty()
                || !token.isEmpty()
                || !pairCode.isEmpty();
        if (!hasAnyPayload) {
            return PairPayload.fail("配对内容缺少有效的电脑地址或令牌");
        }

        return new PairPayload(
                true,
                sourceKind,
                version,
                hostId,
                hostName,
                new ArrayList<>(lanSet),
                usbUrl,
                new ArrayList<>(remoteSet),
                token,
                e2eeKey,
                keyId,
                pairCode,
                ""
        );
    }

    /**
     * 安全校验并规范化外骨骼引擎地址（用于 USB / LAN / 远程引擎通道）：
     * - 放行 https:// 任意合法主机；
     * - 放行 http:// 局域网私网、Tailscale (100.64.0.0/10, .ts.net)、IPv6 ULA/link-local 与 127.0.0.1 回环；
     * - 严格拦截 javascript: / file: / content: / data: / intent: / 公网明文 http:// 等危险或不安全地址。
     */
    public static String sanitizeEngineUrl(String rawUrl) {
        if (rawUrl == null) return "";
        String trimmed = trimTrailingPunctuation(rawUrl.trim());
        if (trimmed.isEmpty() || trimmed.length() > 2048) return "";
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch <= 0x20 || ch == 0x7F) return "";
        }
        String low = trimmed.toLowerCase(Locale.ROOT);
        if (low.startsWith("javascript:")
                || low.startsWith("file:")
                || low.startsWith("content:")
                || low.startsWith("data:")
                || low.startsWith("intent:")
                || low.startsWith("blob:")
                || low.startsWith("about:")) {
            return "";
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            if (scheme == null || host == null || host.trim().isEmpty()) return "";
            String lowScheme = scheme.toLowerCase(Locale.ROOT);
            if ("https".equals(lowScheme)) {
                return stripTrailingSlash(trimmed);
            }
            if ("http".equals(lowScheme)) {
                if (ExoRemoteClient.isLocalOrVirtualLanHost(host)
                        || ConfigManager.isUsbLoopbackUrl(trimmed)) {
                    return stripTrailingSlash(trimmed);
                }
            }
            return "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    /**
     * 提取规范化引擎根地址（去掉末尾 `/api/workbench-v2` 与末尾斜杠，保留自定义子路径前缀）。
     */
    public static String normalizeEngineOriginOrBase(String rawUrl) {
        String safe = sanitizeEngineUrl(rawUrl);
        if (safe.isEmpty()) return "";
        String low = safe.toLowerCase(Locale.ROOT);
        if (low.endsWith("/api/workbench-v2")) {
            safe = safe.substring(0, safe.length() - "/api/workbench-v2".length());
        } else if (low.endsWith("/api/exoskeleton/v1/e2ee")) {
            safe = safe.substring(0, safe.length() - "/api/exoskeleton/v1/e2ee".length());
        }
        return stripTrailingSlash(safe);
    }

    public static String extractSafeEngineUrl(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return "";
        String direct = sanitizeEngineUrl(rawText);
        if (!direct.isEmpty()) return normalizeEngineOriginOrBase(direct);
        Matcher m = HTTP_URL_PATTERN.matcher(rawText);
        while (m.find()) {
            String candidate = trimTrailingPunctuation(m.group());
            String valid = sanitizeEngineUrl(candidate);
            if (!valid.isEmpty()) {
                return normalizeEngineOriginOrBase(valid);
            }
        }
        return "";
    }

    private static void classifyEngineUrl(String rawUrl, java.util.Collection<String> lanOut, java.util.Collection<String> remoteOut) {
        String norm = normalizeEngineOriginOrBase(rawUrl);
        if (norm.isEmpty() || ConfigManager.isUsbLoopbackUrl(norm)) return;
        String host = ExoRemoteClient.extractHostFromUrlOrHost(norm);
        if (ExoRemoteClient.isRfc1918PrivateLanHost(host)) {
            lanOut.add(norm);
        } else {
            remoteOut.add(norm);
        }
    }

    private static void collectUrlsIntoSet(JSONArray arr, Set<String> out, boolean isRemote) {
        if (arr == null) return;
        for (int i = 0; i < arr.length(); i++) {
            collectSingleUrlIntoSet(arr.optString(i, ""), out, isRemote);
        }
    }

    private static void collectSingleUrlIntoSet(String raw, Set<String> out, boolean isRemote) {
        if (raw == null || raw.trim().isEmpty()) return;
        String norm = normalizeEngineOriginOrBase(raw);
        if (norm.isEmpty()) return;
        if (!isRemote && ConfigManager.isUsbLoopbackUrl(norm)) return;
        if (isRemote && ConfigManager.isUsbLoopbackUrl(norm)) return;
        out.add(norm);
    }

    private static byte[] decodeAndValidateKey(String keyBase64) {
        byte[] decoded = decodeBase64(keyBase64);
        if (decoded.length != KEY_BYTES) {
            throw new IllegalArgumentException("e2ee_key_must_be_32_bytes");
        }
        return decoded;
    }

    private static void validateKeyAndIv(byte[] key32, byte[] iv12) {
        if (key32 == null || key32.length != KEY_BYTES) {
            throw new IllegalArgumentException("e2ee_key_must_be_32_bytes");
        }
        if (iv12 == null || iv12.length != IV_BYTES) {
            throw new IllegalArgumentException("e2ee_iv_must_be_12_bytes");
        }
    }

    private static String normalizeKeyId(String keyId) {
        return keyId != null ? keyId.trim().toLowerCase(Locale.ROOT) : "";
    }

    private static String safeTrim(String s) {
        return s != null ? s.trim() : "";
    }

    private static String cleanHumanText(String s) {
        if (s == null) return "";
        return MonoIcons.stripColorEmoji(s).trim();
    }

    private static String stripTrailingSlash(String s) {
        String out = s;
        while (out.endsWith("/")) {
            out = out.substring(0, out.length() - 1);
        }
        return out;
    }

    private static String trimTrailingPunctuation(String s) {
        String out = s != null ? s.trim() : "";
        while (!out.isEmpty()) {
            char last = out.charAt(out.length() - 1);
            if (last == '.' || last == ',' || last == ';' || last == '。'
                    || last == '，' || last == '！' || last == '？' || last == ')' || last == '）') {
                out = out.substring(0, out.length() - 1);
            } else {
                break;
            }
        }
        return out;
    }

    private static String firstNonEmpty(String... values) {
        if (values == null) return "";
        for (String v : values) {
            if (v != null && !v.trim().isEmpty()) return v.trim();
        }
        return "";
    }

    public static boolean constantTimeEquals(String a, String b) {
        if (a == null || b == null) return false;
        byte[] ba = a.getBytes(StandardCharsets.UTF_8);
        byte[] bb = b.getBytes(StandardCharsets.UTF_8);
        if (ba.length != bb.length) return false;
        int diff = 0;
        for (int i = 0; i < ba.length; i++) {
            diff |= (ba[i] ^ bb[i]);
        }
        return diff == 0;
    }
}
