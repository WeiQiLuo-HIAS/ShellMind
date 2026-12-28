package io.github.shellmind;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 多电脑外骨骼主机配置仓库 (ExoHostProfileStore)：
 * 1. 支持保存、切换、更新与删除多台外骨骼电脑主机（含 USB / 局域网 / 远程加密地址、访问令牌、E2EE 密钥与目标宿主选择）；
 * 2. 首次读取时自动无损迁移旧版单机 ConfigManager 中的 hub_url / hub_token / desktopName / 候选地址，老用户零丢失；
 * 3. 切换或更新当前活跃主机时同步镜像基础字段回 ConfigManager，保证所有历史链路平滑兼容。
 */
public final class ExoHostProfileStore {

    private static final String PREF_HOSTS_JSON = "exo_host_profiles_v2_json";
    private static final String PREF_ACTIVE_HOST_ID = "exo_active_host_id_v2";
    private static final String PREF_MIGRATED_LEGACY = "exo_host_profiles_v2_migrated";

    public static final String DEFAULT_AGENT_HOST_ID = "auto";
    public static final String DEFAULT_AGENT_HOST_NAME = "自动分派";
    public static final String DEFAULT_HOST_NAME = "我的电脑";

    public static final String CHANNEL_USB = "USB";
    public static final String CHANNEL_LAN = "LAN";
    public static final String CHANNEL_REMOTE = "REMOTE";
    public static final String CHANNEL_OFFLINE = "OFFLINE";

    /** 局域网与远程候选地址数量上限，防止长期累积历史旧网段僵尸 IP 拖慢探活。 */
    public static final int MAX_LAN_URLS = 4;
    public static final int MAX_REMOTE_URLS = 6;
    public static final int LAN_URL_PRUNE_FAILURE_THRESHOLD = 3;

    private static final java.util.concurrent.ConcurrentHashMap<String, Integer> LAN_URL_FAIL_COUNTS =
            new java.util.concurrent.ConcurrentHashMap<>();

    private static final Pattern HEX_FINGERPRINT_PREFIX_PATTERN =
            Pattern.compile("^\\s*#[0-9A-Fa-f]{6}\\s*[·•\\-|]\\s*");
    private static final Pattern BARE_HEX_FINGERPRINT_PATTERN =
            Pattern.compile("^\\s*#[0-9A-Fa-f]{6}\\s*$");

    /** 剥离电脑名上可能残留的系统十六进制指纹前缀（如 "#E4A91B · 主力电脑" -> "主力电脑"）。 */
    public static String stripHexFingerprintPrefix(String rawName) {
        if (rawName == null) return "";
        String cleaned = MonoIcons.stripColorEmoji(rawName).trim();
        if (cleaned.isEmpty() || BARE_HEX_FINGERPRINT_PATTERN.matcher(cleaned).matches()) {
            return "";
        }
        String stripped = HEX_FINGERPRINT_PREFIX_PATTERN.matcher(cleaned).replaceFirst("").trim();
        if (BARE_HEX_FINGERPRINT_PATTERN.matcher(stripped).matches()) {
            return "";
        }
        return stripped;
    }

    /** 面向人类界面的电脑可读名：单台直出干净电脑名，多台同名自动附加简洁序号（如「主力电脑 (2)」）。 */
    public static String humanDisplayName(HostProfile host, List<HostProfile> allHosts) {
        if (host == null) return DEFAULT_HOST_NAME;
        return host.humanDisplayName(allHosts);
    }

    /** 结合当前已配对列表生成面向人类的电脑可读名（绝不带 #XXXXXX 十六进制指纹前缀）。 */
    public static String humanDisplayName(Context ctx, HostProfile host) {
        if (host == null) return DEFAULT_HOST_NAME;
        if (ctx == null) return host.displayName();
        return host.humanDisplayName(listHosts(ctx));
    }

    public static final class HostProfile {
        public final String hostId;
        public final String hostName;
        public final String usbUrl;
        public final List<String> lanUrls;
        public final List<String> remoteUrls;
        public final String token;
        public final String e2eeKey;
        public final String keyId;
        public final String selectedAgentHostId;
        public final String selectedAgentHostName;
        public final String lastActiveChannel;
        public final long lastOnlineAtMs;
        public final String customFrpUrl;

        public HostProfile(
                String hostId,
                String hostName,
                String usbUrl,
                List<String> lanUrls,
                List<String> remoteUrls,
                String token,
                String e2eeKey,
                String keyId,
                String selectedAgentHostId
        ) {
            this(hostId, hostName, usbUrl, lanUrls, remoteUrls, token, e2eeKey, keyId,
                    selectedAgentHostId, resolveDefaultAgentLabel(selectedAgentHostId), CHANNEL_OFFLINE, 0L, "");
        }

        public HostProfile(
                String hostId,
                String hostName,
                String usbUrl,
                List<String> lanUrls,
                List<String> remoteUrls,
                String token,
                String e2eeKey,
                String keyId,
                String selectedAgentHostId,
                String selectedAgentHostName,
                String lastActiveChannel,
                long lastOnlineAtMs
        ) {
            this(hostId, hostName, usbUrl, lanUrls, remoteUrls, token, e2eeKey, keyId,
                    selectedAgentHostId, selectedAgentHostName, lastActiveChannel, lastOnlineAtMs, "");
        }

        public HostProfile(
                String hostId,
                String hostName,
                String usbUrl,
                List<String> lanUrls,
                List<String> remoteUrls,
                String token,
                String e2eeKey,
                String keyId,
                String selectedAgentHostId,
                String selectedAgentHostName,
                String lastActiveChannel,
                long lastOnlineAtMs,
                String customFrpUrl
        ) {
            String cleanId = hostId != null ? hostId.trim() : "";
            this.hostId = cleanId.isEmpty() ? ("host-" + UUID.randomUUID().toString().substring(0, 8)) : cleanId;
            String cleanName = stripHexFingerprintPrefix(hostName);
            this.hostName = cleanName.isEmpty() ? DEFAULT_HOST_NAME : cleanName;
            this.usbUrl = normalizeUsbUrl(usbUrl);
            this.token = token != null ? token.trim() : "";
            this.e2eeKey = e2eeKey != null ? e2eeKey.trim() : "";
            this.keyId = keyId != null ? keyId.trim().toLowerCase(Locale.ROOT) : "";
            boolean allowPublicFrp = ExoE2eeCrypto.isValidKeyBase64(this.e2eeKey)
                    && ExoE2eeCrypto.isValidKeyId(this.keyId);
            String normCustomFrp = normalizeCustomFrpUrl(customFrpUrl, allowPublicFrp);
            this.customFrpUrl = normCustomFrp;
            this.lanUrls = Collections.unmodifiableList(dedupeNormalizedUrls(lanUrls, false, false));
            List<String> mergedRemoteRaw = new ArrayList<>();
            if (!normCustomFrp.isEmpty()) mergedRemoteRaw.add(normCustomFrp);
            if (remoteUrls != null) mergedRemoteRaw.addAll(remoteUrls);
            this.remoteUrls = Collections.unmodifiableList(dedupeNormalizedUrls(mergedRemoteRaw, true, allowPublicFrp));
            String cleanAgentId = selectedAgentHostId != null ? selectedAgentHostId.trim() : "";
            this.selectedAgentHostId = cleanAgentId.isEmpty() ? DEFAULT_AGENT_HOST_ID : cleanAgentId;
            String cleanAgentName = selectedAgentHostName != null
                    ? MonoIcons.stripColorEmoji(selectedAgentHostName).trim()
                    : "";
            this.selectedAgentHostName = cleanAgentName.isEmpty()
                    ? resolveDefaultAgentLabel(this.selectedAgentHostId)
                    : cleanAgentName;
            this.lastActiveChannel = normalizeChannel(lastActiveChannel);
            this.lastOnlineAtMs = Math.max(0L, lastOnlineAtMs);
        }

        public boolean hasUsb() {
            return !usbUrl.isEmpty();
        }

        public boolean hasLan() {
            return !lanUrls.isEmpty();
        }

        public boolean hasRemoteEngine() {
            return !remoteUrls.isEmpty();
        }

        public boolean hasToken() {
            return !token.isEmpty();
        }

        /** A stable display label derived only from the public computer ID (kept for verification logs & legacy tests). */
        public String shortLabel() {
            return "#"+UUID.nameUUIDFromBytes(("computer-label\n"+hostId)
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString().substring(0,6).toUpperCase(Locale.ROOT);
        }
        public String identityLabel() { return shortLabel()+" · "+hostName; }

        /** 面向人类界面的干净电脑名（不含 #XXXXXX 十六进制指纹前缀）。 */
        public String displayName() {
            String clean = stripHexFingerprintPrefix(hostName);
            return clean.isEmpty() ? DEFAULT_HOST_NAME : clean;
        }

        /**
         * 面向人类界面的电脑显示名：
         * 普通界面直接返回干净的电脑名称（如「主力电脑」）；
         * 仅当已配对列表中存在多台同名电脑时自动附加简洁序号（如「主力电脑 (2)」）。
         */
        public String humanDisplayName(List<HostProfile> allHosts) {
            String base = displayName();
            if (allHosts == null || allHosts.isEmpty()) {
                return base;
            }
            List<String> sameNameHostIds = new ArrayList<>();
            for (HostProfile other : allHosts) {
                if (other == null) continue;
                if (!base.equalsIgnoreCase(other.displayName())) continue;
                if (!sameNameHostIds.contains(other.hostId)) {
                    sameNameHostIds.add(other.hostId);
                }
            }
            int selfIndex = sameNameHostIds.indexOf(this.hostId);
            if (selfIndex < 0) {
                return sameNameHostIds.isEmpty() ? base : (base + " (" + (sameNameHostIds.size() + 1) + ")");
            }
            if (sameNameHostIds.size() <= 1 || selfIndex == 0) {
                return base;
            }
            return base + " (" + (selfIndex + 1) + ")";
        }
        boolean samePair(HostProfile other) {
            return other!=null && hostId.equals(other.hostId) && keyId.equalsIgnoreCase(other.keyId)
                    && token.equals(other.token) && e2eeKey.equals(other.e2eeKey);
        }

        public boolean hasE2ee() {
            return ExoE2eeCrypto.isValidKeyBase64(e2eeKey) && ExoE2eeCrypto.isValidKeyId(keyId);
        }

        public boolean hasAnyEndpoint() {
            return hasUsb() || hasLan() || hasRemoteEngine();
        }

        public String primaryLanUrl() {
            return lanUrls.isEmpty() ? "" : lanUrls.get(0);
        }

        public String primaryRemoteUrl() {
            return remoteUrls.isEmpty() ? "" : remoteUrls.get(0);
        }

        public boolean hasFrpRemote() {
            if (!customFrpUrl.isEmpty()) return true;
            for (String u : remoteUrls) {
                if (ExoE2eeCrypto.isFrpPublicEndpoint(u)) return true;
            }
            return false;
        }

        public String primaryFrpUrl() {
            if (!customFrpUrl.isEmpty()) return customFrpUrl;
            for (String u : remoteUrls) {
                if (ExoE2eeCrypto.isFrpPublicEndpoint(u)) return u;
            }
            return "";
        }

        public String channelDisplayLabel() {
            if (CHANNEL_USB.equals(lastActiveChannel)) return "数据线已连";
            if (CHANNEL_LAN.equals(lastActiveChannel)) return "局域网已连";
            if (CHANNEL_REMOTE.equals(lastActiveChannel)) return "远程已连";
            return "暂未连接";
        }

        public HostProfile withSelectedAgentHost(String agentHostId, String agentHostName) {
            String cleanId = agentHostId != null ? agentHostId.trim() : "";
            if (cleanId.isEmpty()) cleanId = DEFAULT_AGENT_HOST_ID;
            String effectiveName = agentHostName != null ? MonoIcons.stripColorEmoji(agentHostName).trim() : "";
            if (cleanId.equalsIgnoreCase(this.selectedAgentHostId)
                    && !isFriendlyAgentDisplayName(cleanId, effectiveName)
                    && isFriendlyAgentDisplayName(this.selectedAgentHostId, this.selectedAgentHostName)) {
                effectiveName = this.selectedAgentHostName;
            }
            return new HostProfile(
                    hostId, hostName, usbUrl, lanUrls, remoteUrls,
                    token, e2eeKey, keyId,
                    cleanId, effectiveName, lastActiveChannel, lastOnlineAtMs, customFrpUrl);
        }

        public HostProfile withChannelStatus(String channel, long onlineAtMs) {
            return new HostProfile(
                    hostId, hostName, usbUrl, lanUrls, remoteUrls,
                    token, e2eeKey, keyId,
                    selectedAgentHostId, selectedAgentHostName,
                    channel, onlineAtMs > 0L ? onlineAtMs : lastOnlineAtMs, customFrpUrl);
        }

        public HostProfile withCustomFrpUrl(String rawFrpUrl) {
            String cleanRaw = rawFrpUrl != null ? rawFrpUrl.trim() : "";
            String nextFrp = cleanRaw.isEmpty()
                    ? ""
                    : normalizeCustomFrpUrl(cleanRaw, hasE2ee());
            List<String> nextRemote = new ArrayList<>();
            if (!nextFrp.isEmpty()) {
                nextRemote.add(nextFrp);
            }
            for (String u : remoteUrls) {
                if (!customFrpUrl.isEmpty() && customFrpUrl.equals(u)) continue;
                if (!nextRemote.contains(u)) nextRemote.add(u);
            }
            return new HostProfile(
                    hostId, hostName, usbUrl, lanUrls, nextRemote,
                    token, e2eeKey, keyId,
                    selectedAgentHostId, selectedAgentHostName,
                    lastActiveChannel, lastOnlineAtMs, nextFrp);
        }

        /** 将最近验签成功的局域网地址置顶并自动去重截断至上限。 */
        public HostProfile withPromotedLanUrl(String verifiedLanUrl) {
            String norm = normalizeLanOnlyUrl(verifiedLanUrl);
            if (norm.isEmpty()) return this;
            List<String> nextLan = new ArrayList<>();
            nextLan.add(norm);
            nextLan.addAll(lanUrls);
            return new HostProfile(
                    hostId, hostName, usbUrl, nextLan, remoteUrls,
                    token, e2eeKey, keyId,
                    selectedAgentHostId, selectedAgentHostName,
                    lastActiveChannel, lastOnlineAtMs, customFrpUrl);
        }

        /** 主动淘汰指定的长期不可达过期局域网地址。 */
        public HostProfile withPrunedLanUrls(java.util.Collection<String> deadUrls) {
            if (deadUrls == null || deadUrls.isEmpty() || lanUrls.isEmpty()) return this;
            Set<String> normalizedDead = new LinkedHashSet<>();
            for (String d : deadUrls) {
                String n = ExoE2eeCrypto.normalizeEngineOriginOrBase(d);
                if (!n.isEmpty()) normalizedDead.add(n);
                if (d != null && !d.trim().isEmpty()) normalizedDead.add(d.trim());
            }
            List<String> kept = new ArrayList<>();
            boolean removedAny = false;
            for (String cur : lanUrls) {
                if (normalizedDead.contains(cur)) {
                    removedAny = true;
                } else {
                    kept.add(cur);
                }
            }
            if (!removedAny) return this;
            return new HostProfile(
                    hostId, hostName, usbUrl, kept, remoteUrls,
                    token, e2eeKey, keyId,
                    selectedAgentHostId, selectedAgentHostName,
                    lastActiveChannel, lastOnlineAtMs, customFrpUrl);
        }

        public HostProfile mergeWith(HostProfile incoming) {
            if (incoming == null) return this;
            String nextName = (!incoming.hostName.isEmpty() && !DEFAULT_HOST_NAME.equals(incoming.hostName))
                    ? incoming.hostName : hostName;
            String nextUsb = !incoming.usbUrl.isEmpty() ? incoming.usbUrl : usbUrl;
            List<String> mergedLan = new ArrayList<>(incoming.lanUrls);
            mergedLan.addAll(lanUrls);
            List<String> mergedRemote = new ArrayList<>(incoming.remoteUrls);
            mergedRemote.addAll(remoteUrls);
            String nextToken = !incoming.token.isEmpty() ? incoming.token : token;
            String nextKey = !incoming.e2eeKey.isEmpty() ? incoming.e2eeKey : e2eeKey;
            String nextKeyId = !incoming.keyId.isEmpty() ? incoming.keyId : keyId;
            String nextCustomFrp = !incoming.customFrpUrl.isEmpty() ? incoming.customFrpUrl : customFrpUrl;
            String nextAgentId = !DEFAULT_AGENT_HOST_ID.equals(incoming.selectedAgentHostId)
                    ? incoming.selectedAgentHostId : selectedAgentHostId;
            String nextAgentName;
            if (!DEFAULT_AGENT_HOST_ID.equals(incoming.selectedAgentHostId)) {
                if (incoming.selectedAgentHostId.equalsIgnoreCase(selectedAgentHostId)
                        && !isFriendlyAgentDisplayName(nextAgentId, incoming.selectedAgentHostName)
                        && isFriendlyAgentDisplayName(selectedAgentHostId, selectedAgentHostName)) {
                    nextAgentName = selectedAgentHostName;
                } else {
                    nextAgentName = incoming.selectedAgentHostName;
                }
            } else {
                nextAgentName = selectedAgentHostName;
            }
            String nextChannel = !CHANNEL_OFFLINE.equals(incoming.lastActiveChannel)
                    ? incoming.lastActiveChannel : lastActiveChannel;
            long nextOnline = Math.max(lastOnlineAtMs, incoming.lastOnlineAtMs);
            return new HostProfile(
                    hostId, nextName, nextUsb, mergedLan, mergedRemote,
                    nextToken, nextKey, nextKeyId,
                    nextAgentId, nextAgentName, nextChannel, nextOnline, nextCustomFrp);
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("hostId", hostId);
                obj.put("hostName", hostName);
                obj.put("usbUrl", usbUrl);
                obj.put("lanUrls", toJsonArray(lanUrls));
                obj.put("remoteUrls", toJsonArray(remoteUrls));
                obj.put("token", token);
                obj.put("e2eeKey", e2eeKey);
                obj.put("keyId", keyId);
                obj.put("selectedAgentHostId", selectedAgentHostId);
                obj.put("selectedAgentHostName", selectedAgentHostName);
                obj.put("lastActiveChannel", lastActiveChannel);
                obj.put("lastOnlineAtMs", lastOnlineAtMs);
                if (!customFrpUrl.isEmpty()) obj.put("customFrpUrl", customFrpUrl);
            } catch (Throwable ignored) {}
            return obj;
        }

        public static HostProfile fromJson(JSONObject obj) {
            if (obj == null) return null;
            String hostId = obj.optString("hostId", "").trim();
            if (hostId.isEmpty()) return null;
            return new HostProfile(
                    hostId,
                    obj.optString("hostName", DEFAULT_HOST_NAME),
                    obj.optString("usbUrl", ""),
                    fromJsonArray(obj.optJSONArray("lanUrls")),
                    fromJsonArray(obj.optJSONArray("remoteUrls")),
                    obj.optString("token", ""),
                    obj.optString("e2eeKey", ""),
                    obj.optString("keyId", ""),
                    obj.optString("selectedAgentHostId", DEFAULT_AGENT_HOST_ID),
                    obj.optString("selectedAgentHostName", ""),
                    obj.optString("lastActiveChannel", CHANNEL_OFFLINE),
                    obj.optLong("lastOnlineAtMs", 0L),
                    obj.optString("customFrpUrl", "")
            );
        }
    }

    private ExoHostProfileStore() {}

    private static boolean isConcreteHostName(String name) {
        if (name == null) return false;
        String s = name.trim();
        return !s.isEmpty()
                && !DEFAULT_HOST_NAME.equals(s)
                && !"有线连接电脑".equals(s)
                && !"本地电脑".equals(s);
    }

    private static boolean isLegacyOrSyntheticHostId(String hostId) {
        if (hostId == null) return true;
        String id = hostId.trim().toLowerCase(Locale.ROOT);
        return id.isEmpty() || "legacy-default".equals(id) || "usb-direct".equals(id);
    }

    /** A repeated endpoint or display name is not proof of a paired computer. */
    static boolean isSamePhysicalHost(HostProfile a, HostProfile b) {
        if (a == null || b == null) return false;
        if (a.hostId.equals(b.hostId)) return true;
        if (a.hasE2ee() && b.hasE2ee()) {
            return a.keyId.equalsIgnoreCase(b.keyId) && a.e2eeKey.equals(b.e2eeKey);
        }
        // If either carries a distinct non-empty keyId, never merge across different hostIds.
        if (!a.keyId.isEmpty() && !b.keyId.isEmpty() && !a.keyId.equalsIgnoreCase(b.keyId)) {
            return false;
        }
        // Never merge two concrete (non-legacy) hostIds solely because they share a display name.
        boolean eitherLegacy = isLegacyOrSyntheticHostId(a.hostId) || isLegacyOrSyntheticHostId(b.hostId);
        if (!eitherLegacy) {
            return false;
        }
        return isConcreteHostName(a.hostName) && a.hostName.equalsIgnoreCase(b.hostName);
    }

    private static int hostPrimaryScore(HostProfile p, String preferredActiveHostId) {
        int score = 0;
        if (p.hasE2ee()) score += 40;
        if (!isLegacyOrSyntheticHostId(p.hostId)) score += 20;
        if (!p.customFrpUrl.isEmpty()) score += 10;
        if (preferredActiveHostId != null && preferredActiveHostId.equals(p.hostId)) score += 8;
        if (p.lastOnlineAtMs > 0L) score += 5;
        return score;
    }

    static final class DedupeResult {
        final List<HostProfile> hosts;
        final String resolvedActiveHostId;
        final boolean changed;

        DedupeResult(List<HostProfile> hosts, String resolvedActiveHostId, boolean changed) {
            this.hosts = hosts;
            this.resolvedActiveHostId = resolvedActiveHostId;
            this.changed = changed;
        }
    }

    private static HostProfile mergePreservingPrimary(HostProfile primary, HostProfile secondary) {
        return mergePreservingPrimary(primary, secondary, false);
    }

    private static HostProfile mergePreservingPrimary(
            HostProfile primary, HostProfile secondary, boolean preferSecondaryUrlsFirst) {
        if (secondary == null) return primary;
        if (primary == null) return secondary;
        // 以 secondary 为底、primary 作为高信任方覆盖核心身份与加密凭据，再确保 hostId 严格保留 primary.hostId
        HostProfile m = secondary.mergeWith(primary);
        List<String> finalLan = m.lanUrls;
        List<String> finalRemote = m.remoteUrls;
        if (preferSecondaryUrlsFirst) {
            List<String> lanFirst = new ArrayList<>(secondary.lanUrls);
            lanFirst.addAll(primary.lanUrls);
            finalLan = lanFirst;
            List<String> remFirst = new ArrayList<>(secondary.remoteUrls);
            remFirst.addAll(primary.remoteUrls);
            finalRemote = remFirst;
        }
        return new HostProfile(
                primary.hostId, m.hostName, m.usbUrl, finalLan, finalRemote,
                m.token, m.e2eeKey, m.keyId,
                m.selectedAgentHostId, m.selectedAgentHostName,
                m.lastActiveChannel, m.lastOnlineAtMs, m.customFrpUrl);
    }

    /**
     * 无损合并指向同一台物理电脑的重复档案，保留更可靠的主 hostId 并自动迁移 activeHostId。
     */
    static DedupeResult deduplicateHosts(List<HostProfile> raw, String preferredActiveHostId) {
        List<HostProfile> result = new ArrayList<>();
        String activeId = preferredActiveHostId != null ? preferredActiveHostId.trim() : "";
        boolean changed = false;
        if (raw == null || raw.isEmpty()) {
            return new DedupeResult(result, activeId, false);
        }
        for (HostProfile incoming : raw) {
            if (incoming == null) {
                changed = true;
                continue;
            }
            int matchIdx = -1;
            for (int i = 0; i < result.size(); i++) {
                if (isSamePhysicalHost(result.get(i), incoming)) {
                    matchIdx = i;
                    break;
                }
            }
            if (matchIdx < 0) {
                result.add(incoming);
            } else {
                changed = true;
                HostProfile existing = result.get(matchIdx);
                int existScore = hostPrimaryScore(existing, activeId);
                int incScore = hostPrimaryScore(incoming, activeId);
                HostProfile primary = (incScore > existScore
                        || (incScore == existScore && incoming.lastOnlineAtMs > existing.lastOnlineAtMs))
                        ? incoming : existing;
                HostProfile secondary = (primary == incoming) ? existing : incoming;
                HostProfile merged = mergePreservingPrimary(primary, secondary);
                result.set(matchIdx, merged);
                if (!activeId.isEmpty() && activeId.equals(secondary.hostId)) {
                    activeId = merged.hostId;
                }
            }
        }
        return new DedupeResult(result, activeId, changed);
    }

    /**
     * 列出全部已保存电脑主机（首次调用自动从旧版单机 ConfigManager 无损迁移，并自动合并重复同名分身）。
     */
    public static synchronized List<HostProfile> listHosts(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        ensureLegacyMigratedLocked(ctx);
        return Collections.unmodifiableList(loadAndHealListLocked(ctx));
    }

    /**
     * 获取当前激活的电脑主机；若无主机返回 null。
     */
    public static synchronized HostProfile getActiveHost(Context ctx) {
        if (ctx == null) return null;
        ensureLegacyMigratedLocked(ctx);
        List<HostProfile> all = loadAndHealListLocked(ctx);
        if (all.isEmpty()) return null;
        SharedPreferences sp = ConfigManager.prefs(ctx);
        String activeId = sp != null ? sp.getString(PREF_ACTIVE_HOST_ID, "").trim() : "";
        if (!activeId.isEmpty()) {
            for (HostProfile p : all) {
                if (activeId.equals(p.hostId)) return p;
            }
        }
        HostProfile first = all.get(0);
        if (sp != null) {
            sp.edit().putString(PREF_ACTIVE_HOST_ID, first.hostId).apply();
        }
        return first;
    }

    public static synchronized HostProfile getHostById(Context ctx, String hostId) {
        if (ctx == null || hostId == null || hostId.trim().isEmpty()) return null;
        String target = hostId.trim();
        for (HostProfile p : listHosts(ctx)) {
            if (target.equals(p.hostId)) return p;
        }
        return null;
    }

    /**
     * 针对持有开窗时原始配对身份（pinnedHost）的长生命周期组件（如群聊/单聊/更新弹窗）：
     * 仅比对一次传入的最新活跃主机档案快照，若活跃档案为空或不再属于同一配对电脑返回 null（调用方必须直接中止，零网络发出）；
     * 若仍为同一配对电脑，返回最新活跃快照（携带已更新的 lanUrls / remoteUrls / usbUrl），绝不拿旧快照压过新地址。
     */
    public static HostProfile resolveFreshSamePairHost(HostProfile pinnedHost, HostProfile activeSnapshot) {
        if (pinnedHost == null || activeSnapshot == null) return null;
        return pinnedHost.samePair(activeSnapshot) ? activeSnapshot : null;
    }

    public static HostProfile resolveFreshSamePairHost(Context ctx, HostProfile pinnedHost) {
        if (ctx == null || pinnedHost == null) return null;
        return resolveFreshSamePairHost(pinnedHost, getActiveHost(ctx));
    }

    /**
     * 判断是否已配置任意可用的电脑外骨骼主机（包含 USB / 局域网 / 远程 E2EE 通道）。
     */
    public static synchronized boolean hasAnyConfiguredHost(Context ctx) {
        if (ctx == null) return false;
        HostProfile active = getActiveHost(ctx);
        if (active != null && active.hasAnyEndpoint()) return true;
        for (HostProfile p : listHosts(ctx)) {
            if (p != null && p.hasAnyEndpoint()) return true;
        }
        return false;
    }

    private static boolean hasExplicitCredentials(HostProfile p) {
        return p != null && (!p.token.isEmpty() || p.hasE2ee() || !p.e2eeKey.isEmpty() || !p.keyId.isEmpty());
    }

    /**
     * 权威覆盖合并（用于显式扫码/重导入/携带新凭据的更新）：
     * 新导入的 token / e2eeKey / keyId 无条件覆盖旧档案，绝不被历史高分倒盖回旧密钥；
     * 若新凭据确实变更，自动重置旧在线态避免滞留假绿灯。
     */
    static HostProfile mergeAuthoritativeIncoming(HostProfile existing, HostProfile incoming) {
        if (existing == null) return incoming;
        if (incoming == null) return existing;
        String nextHostId = !isLegacyOrSyntheticHostId(incoming.hostId) ? incoming.hostId : existing.hostId;
        String nextName = (!incoming.hostName.isEmpty() && !DEFAULT_HOST_NAME.equals(incoming.hostName))
                ? incoming.hostName : existing.hostName;
        String nextUsb = !incoming.usbUrl.isEmpty() ? incoming.usbUrl : existing.usbUrl;

        List<String> mergedLan = new ArrayList<>(incoming.lanUrls);
        mergedLan.addAll(existing.lanUrls);
        List<String> mergedRemote = new ArrayList<>(incoming.remoteUrls);
        mergedRemote.addAll(existing.remoteUrls);

        String nextToken = !incoming.token.isEmpty() ? incoming.token : existing.token;
        String nextKey;
        String nextKeyId;
        if (incoming.hasE2ee()) {
            nextKey = incoming.e2eeKey;
            nextKeyId = incoming.keyId;
        } else {
            nextKey = !incoming.e2eeKey.isEmpty() ? incoming.e2eeKey : existing.e2eeKey;
            nextKeyId = !incoming.keyId.isEmpty() ? incoming.keyId : existing.keyId;
        }
        String nextCustomFrp = !incoming.customFrpUrl.isEmpty() ? incoming.customFrpUrl : existing.customFrpUrl;

        String nextAgentId = !DEFAULT_AGENT_HOST_ID.equals(incoming.selectedAgentHostId)
                ? incoming.selectedAgentHostId : existing.selectedAgentHostId;
        String nextAgentName;
        if (!DEFAULT_AGENT_HOST_ID.equals(incoming.selectedAgentHostId)) {
            if (incoming.selectedAgentHostId.equalsIgnoreCase(existing.selectedAgentHostId)
                    && !isFriendlyAgentDisplayName(nextAgentId, incoming.selectedAgentHostName)
                    && isFriendlyAgentDisplayName(existing.selectedAgentHostId, existing.selectedAgentHostName)) {
                nextAgentName = existing.selectedAgentHostName;
            } else {
                nextAgentName = incoming.selectedAgentHostName;
            }
        } else {
            nextAgentName = existing.selectedAgentHostName;
        }

        boolean credentialsChanged = !existing.token.equals(nextToken)
                || !existing.e2eeKey.equals(nextKey)
                || !existing.keyId.equalsIgnoreCase(nextKeyId);
        String nextChannel = credentialsChanged
                ? CHANNEL_OFFLINE
                : (!CHANNEL_OFFLINE.equals(incoming.lastActiveChannel)
                        ? incoming.lastActiveChannel : existing.lastActiveChannel);
        long nextOnline = credentialsChanged
                ? 0L
                : Math.max(existing.lastOnlineAtMs, incoming.lastOnlineAtMs);

        return new HostProfile(
                nextHostId, nextName, nextUsb, mergedLan, mergedRemote,
                nextToken, nextKey, nextKeyId,
                nextAgentId, nextAgentName, nextChannel, nextOnline, nextCustomFrp);
    }

    /**
     * 新增或按物理电脑身份合并更新电脑主机，并可选立即切换为当前活跃主机。
     */
    public static synchronized HostProfile upsertHost(Context ctx, HostProfile profile, boolean makeActive) {
        return upsertHostInternal(ctx, profile, makeActive, false);
    }

    private static synchronized HostProfile upsertHostInternal(
            Context ctx, HostProfile profile, boolean makeActive, boolean authoritativeImport) {
        if (ctx == null || profile == null) return null;
        ensureLegacyMigratedLocked(ctx);
        SharedPreferences sp = ConfigManager.prefs(ctx);
        String curActiveId = sp != null ? sp.getString(PREF_ACTIVE_HOST_ID, "").trim() : "";
        List<HostProfile> list = loadAndHealListLocked(ctx);

        int existingIdx = -1;
        for (int i = 0; i < list.size(); i++) {
            HostProfile cur = list.get(i);
            if (isSamePhysicalHost(cur, profile)) {
                existingIdx = i;
                break;
            }
        }

        boolean credentialsChanged = false;
        HostProfile saved;
        boolean incomingAuthoritative = authoritativeImport || hasExplicitCredentials(profile);
        if (existingIdx >= 0) {
            HostProfile existing = list.get(existingIdx);
            if (incomingAuthoritative) {
                saved = mergeAuthoritativeIncoming(existing, profile);
                credentialsChanged = !existing.token.equals(saved.token)
                        || !existing.e2eeKey.equals(saved.e2eeKey)
                        || !existing.keyId.equalsIgnoreCase(saved.keyId);
            } else {
                int existScore = hostPrimaryScore(existing, curActiveId);
                int incScore = hostPrimaryScore(profile, curActiveId);
                if (incScore >= existScore) {
                    saved = mergePreservingPrimary(profile, existing, false);
                } else {
                    saved = mergePreservingPrimary(existing, profile, true);
                }
            }
            list.set(existingIdx, saved);
            // 若列表里还有其余指向同一物理机的旧迁移残余，立即归并到 saved 下，防止二次按分倒盖新凭据
            if (incomingAuthoritative) {
                for (int i = list.size() - 1; i >= 0; i--) {
                    if (i == existingIdx) continue;
                    HostProfile other = list.get(i);
                    if (isSamePhysicalHost(other, saved)) {
                        saved = mergeAuthoritativeIncoming(other, saved);
                        list.set(existingIdx, saved);
                        list.remove(i);
                        if (i < existingIdx) existingIdx--;
                    }
                }
            }
        } else {
            saved = profile;
            list.add(saved);
        }

        DedupeResult deduped = deduplicateHosts(list, makeActive ? saved.hostId : curActiveId);
        list = deduped.hosts;
        for (int i = 0; i < list.size(); i++) {
            HostProfile p = list.get(i);
            if (isSamePhysicalHost(p, saved)) {
                if (incomingAuthoritative
                        && (!p.token.equals(saved.token)
                                || !p.e2eeKey.equals(saved.e2eeKey)
                                || !p.keyId.equalsIgnoreCase(saved.keyId))) {
                    saved = mergeAuthoritativeIncoming(p, saved);
                    list.set(i, saved);
                } else {
                    saved = p;
                }
                break;
            }
        }

        saveRawListLocked(ctx, list);
        boolean shouldActivate = makeActive || list.size() == 1
                || deduped.resolvedActiveHostId.isEmpty()
                || (sp != null && sp.getString(PREF_ACTIVE_HOST_ID, "").trim().isEmpty());
        if (shouldActivate && sp != null) {
            ExoStreamHub.ExplicitTarget selected = ExoStreamHub.explicitTarget();
            if (selected != null && (!saved.hostId.equals(selected.computerId) || credentialsChanged)) {
                ExoStreamHub.clearExplicitTargetSession();
            }
            sp.edit().putString(PREF_ACTIVE_HOST_ID, saved.hostId).apply();
            mirrorActiveHostToLegacyConfig(ctx, saved);
            if (!saved.hostId.equals(curActiveId) || credentialsChanged) {
                ExoRemoteClient.clearActiveEngineChannelCache();
                ExoRemoteClient.clearUsbDirectCache();
                ExoConnectionResilienceEngine.global().onHostSwitched(saved);
            }
        } else if (sp != null) {
            if (!deduped.resolvedActiveHostId.equals(curActiveId)) {
                sp.edit().putString(PREF_ACTIVE_HOST_ID, deduped.resolvedActiveHostId).apply();
            }
            if (credentialsChanged && saved.hostId.equals(curActiveId)) {
                mirrorActiveHostToLegacyConfig(ctx, saved);
                ExoRemoteClient.clearActiveEngineChannelCache();
                ExoRemoteClient.clearUsbDirectCache();
                ExoConnectionResilienceEngine.global().onHostSwitched(saved);
            }
        }
        return saved;
    }

    /**
     * 将 exo://pair?... 或 JSON/远程 URL 解析结果直接导入为电脑主机档案。
     */
    public static synchronized HostProfile importPairPayload(
            Context ctx, ExoE2eeCrypto.PairPayload payload, boolean makeActive) {
        if (ctx == null || payload == null || !payload.ok) return null;
        String hostId = !payload.hostId.isEmpty()
                ? payload.hostId
                : deriveStableHostId(payload.hostName, payload.lanUrls, payload.remoteUrls);
        String hostName = !payload.hostName.isEmpty()
                ? payload.hostName
                : deriveHostNameFallback(payload.lanUrls, payload.remoteUrls);
        HostProfile incoming = new HostProfile(
                hostId,
                hostName,
                payload.usbUrl,
                payload.lanUrls,
                payload.remoteUrls,
                payload.token,
                payload.e2eeKey,
                payload.keyId,
                DEFAULT_AGENT_HOST_ID
        );
        return upsertHostInternal(ctx, incoming, makeActive, true);
    }

    /**
     * 切换当前活跃电脑主机，并同步镜像到旧版 ConfigManager 保证历史链路兼容。
     */
    public static synchronized HostProfile setActiveHost(Context ctx, String hostId) {
        if (ctx == null || hostId == null || hostId.trim().isEmpty()) return null;
        ensureLegacyMigratedLocked(ctx);
        String target = hostId.trim();
        List<HostProfile> list = loadRawListLocked(ctx);
        for (HostProfile p : list) {
            if (target.equals(p.hostId)) {
                ExoStreamHub.ExplicitTarget targetSession = ExoStreamHub.explicitTarget();
                if (targetSession != null && !targetSession.computerId.equals(target)) ExoStreamHub.clearExplicitTargetSession();
                SharedPreferences sp = ConfigManager.prefs(ctx);
                if (sp != null) {
                    sp.edit().putString(PREF_ACTIVE_HOST_ID, p.hostId).apply();
                }
                mirrorActiveHostToLegacyConfig(ctx, p);
                ExoConnectionResilienceEngine.global().onHostSwitched(p);
                return p;
            }
        }
        return null;
    }

    /**
     * 删除指定电脑主机；若删掉的是当前活跃主机，自动切到剩余第一台（无剩余则清空活跃 ID）。
     */
    public static synchronized boolean removeHost(Context ctx, String hostId) {
        if (ctx == null || hostId == null || hostId.trim().isEmpty()) return false;
        ensureLegacyMigratedLocked(ctx);
        String target = hostId.trim();
        List<HostProfile> list = loadRawListLocked(ctx);
        boolean removed = false;
        for (int i = list.size() - 1; i >= 0; i--) {
            if (target.equals(list.get(i).hostId)) {
                TurnReplyAlerts.forget(ctx,list.get(i));
                list.remove(i);
                removed = true;
            }
        }
        if (!removed) return false;
        saveRawListLocked(ctx, list);

        SharedPreferences sp = ConfigManager.prefs(ctx);
        if (sp != null) {
            String activeId = sp.getString(PREF_ACTIVE_HOST_ID, "").trim();
            if (target.equals(activeId)) {
                ExoStreamHub.clearExplicitTargetSession();
                if (list.isEmpty()) {
                    sp.edit().putString(PREF_ACTIVE_HOST_ID, "").apply();
                    ConfigManager.clearExoPairing(ctx);
                    ExoConnectionResilienceEngine.global().clearForStealthOrUnpaired();
                    ExoStreamHub.stopQuietly();
                    RemoteRelayCommandPoller.stopQuietly();
                } else {
                    HostProfile next = list.get(0);
                    sp.edit().putString(PREF_ACTIVE_HOST_ID, next.hostId).apply();
                    mirrorActiveHostToLegacyConfig(ctx, next);
                    ExoConnectionResilienceEngine.global().onHostSwitched(next);
                    RemoteRelayCommandPoller.ensureSyncedWithHostState(ctx);
                    ExoStreamHub.ensureSyncedWithHostState(ctx);
                }
            }
        }
        return true;
    }

    public static synchronized HostProfile updateSelectedAgentHost(
            Context ctx, String hostId, String agentHostId, String agentHostName) {
        if (ctx == null) return null;
        ensureLegacyMigratedLocked(ctx);
        List<HostProfile> list = loadRawListLocked(ctx);
        if (list.isEmpty()) return null;
        String targetId = (hostId != null && !hostId.trim().isEmpty()) ? hostId.trim() : "";
        if (targetId.isEmpty()) {
            HostProfile active = getActiveHost(ctx);
            targetId = active != null ? active.hostId : list.get(0).hostId;
        }
        for (int i = 0; i < list.size(); i++) {
            HostProfile cur = list.get(i);
            if (targetId.equals(cur.hostId)) {
                if (!cur.selectedAgentHostId.equals(agentHostId)) {
                    ExoStreamHub.ExplicitTarget selected = ExoStreamHub.explicitTarget();
                    if (selected != null && selected.computerId.equals(targetId)) ExoStreamHub.clearExplicitTargetSession();
                }
                HostProfile updated = cur.withSelectedAgentHost(agentHostId, agentHostName);
                list.set(i, updated);
                saveRawListLocked(ctx, list);
                return updated;
            }
        }
        return null;
    }

    /**
     * 更新指定主机的「自建公网中转地址（如阿里云 frp）」：
     * 完整保留已配对的 E2EE 密钥、Token、局域网与 USB 地址零丢失；传入空字符串可清除自定义公网地址。
     */
    public static synchronized HostProfile updateHostCustomFrpUrl(
            Context ctx, String hostId, String rawFrpUrl) {
        if (ctx == null) return null;
        ensureLegacyMigratedLocked(ctx);
        List<HostProfile> list = loadRawListLocked(ctx);
        if (list.isEmpty()) return null;
        String targetId = (hostId != null && !hostId.trim().isEmpty()) ? hostId.trim() : "";
        if (targetId.isEmpty()) {
            HostProfile active = getActiveHost(ctx);
            targetId = active != null ? active.hostId : list.get(0).hostId;
        }
        for (int i = 0; i < list.size(); i++) {
            HostProfile cur = list.get(i);
            if (targetId.equals(cur.hostId)) {
                HostProfile updated = cur.withCustomFrpUrl(rawFrpUrl);
                list.set(i, updated);
                saveRawListLocked(ctx, list);
                SharedPreferences sp = ConfigManager.prefs(ctx);
                String activeId = sp != null ? sp.getString(PREF_ACTIVE_HOST_ID, "").trim() : "";
                if (targetId.equals(activeId)) {
                    mirrorActiveHostToLegacyConfig(ctx, updated);
                }
                return updated;
            }
        }
        return null;
    }

    public static synchronized HostProfile updateLastChannelStatus(
            Context ctx, String hostId, String channel, long onlineAtMs) {
        if (ctx == null) return null;
        ensureLegacyMigratedLocked(ctx);
        List<HostProfile> list = loadRawListLocked(ctx);
        if (list.isEmpty()) return null;
        String targetId = (hostId != null && !hostId.trim().isEmpty()) ? hostId.trim() : "";
        if (targetId.isEmpty()) {
            HostProfile active = getActiveHost(ctx);
            targetId = active != null ? active.hostId : list.get(0).hostId;
        }
        for (int i = 0; i < list.size(); i++) {
            HostProfile cur = list.get(i);
            if (targetId.equals(cur.hostId)) {
                HostProfile updated = cur.withChannelStatus(channel, onlineAtMs);
                list.set(i, updated);
                saveRawListLocked(ctx, list);
                return updated;
            }
        }
        return null;
    }

    /**
     * 将最近验签成功的局域网地址置顶并清零其连续失败计数。
     */
    public static synchronized HostProfile promoteLanUrl(Context ctx, String hostId, String verifiedLanUrl) {
        String norm = normalizeLanOnlyUrl(verifiedLanUrl);
        if (norm.isEmpty()) return null;
        String cleanHostId = hostId != null ? hostId.trim() : "";
        if (!cleanHostId.isEmpty()) {
            LAN_URL_FAIL_COUNTS.remove(cleanHostId + "|" + norm);
        }
        if (ctx == null) return null;
        ensureLegacyMigratedLocked(ctx);
        List<HostProfile> list = loadRawListLocked(ctx);
        if (list.isEmpty()) return null;
        if (cleanHostId.isEmpty()) {
            HostProfile active = getActiveHost(ctx);
            cleanHostId = active != null ? active.hostId : list.get(0).hostId;
        }
        for (int i = 0; i < list.size(); i++) {
            HostProfile cur = list.get(i);
            if (cleanHostId.equals(cur.hostId)) {
                HostProfile updated = cur.withPromotedLanUrl(norm);
                list.set(i, updated);
                saveRawListLocked(ctx, list);
                return updated;
            }
        }
        return null;
    }

    /**
     * 记录某条局域网地址不可达失败；当同一历史旧网段 IP 连续失败达到阈值且主机仍存在其他可用候选时自动淘汰。
     */
    public static synchronized HostProfile recordLanUrlFailureAndPrune(
            Context ctx, String hostId, String failedLanUrl) {
        String norm = normalizeLanOnlyUrl(failedLanUrl);
        if (norm.isEmpty()) return null;
        String cleanHostId = hostId != null ? hostId.trim() : "";
        if (ctx == null) return null;
        ensureLegacyMigratedLocked(ctx);
        List<HostProfile> list = loadRawListLocked(ctx);
        if (list.isEmpty()) return null;
        if (cleanHostId.isEmpty()) {
            HostProfile active = getActiveHost(ctx);
            cleanHostId = active != null ? active.hostId : list.get(0).hostId;
        }
        String key = cleanHostId + "|" + norm;
        int fails = LAN_URL_FAIL_COUNTS.getOrDefault(key, 0) + 1;
        LAN_URL_FAIL_COUNTS.put(key, fails);
        if (fails < LAN_URL_PRUNE_FAILURE_THRESHOLD) {
            return null;
        }
        for (int i = 0; i < list.size(); i++) {
            HostProfile cur = list.get(i);
            if (cleanHostId.equals(cur.hostId)) {
                // 若该主机仅剩这一条唯一地址且无任何远程/USB 备份，不删成完全空壳；否则立即淘汰僵尸 IP
                boolean hasAlternative = cur.lanUrls.size() > 1 || cur.hasRemoteEngine() || cur.hasUsb();
                if (!hasAlternative) return cur;
                HostProfile pruned = cur.withPrunedLanUrls(Collections.singletonList(norm));
                if (pruned != cur) {
                    LAN_URL_FAIL_COUNTS.remove(key);
                    list.set(i, pruned);
                    saveRawListLocked(ctx, list);
                }
                return pruned;
            }
        }
        return null;
    }

    /**
     * 主动淘汰指定的过期局域网地址列表并持久化。
     */
    public static synchronized HostProfile pruneDeadLanUrls(
            Context ctx, String hostId, java.util.Collection<String> deadUrls) {
        if (ctx == null || deadUrls == null || deadUrls.isEmpty()) return null;
        ensureLegacyMigratedLocked(ctx);
        List<HostProfile> list = loadRawListLocked(ctx);
        if (list.isEmpty()) return null;
        String targetId = (hostId != null && !hostId.trim().isEmpty()) ? hostId.trim() : "";
        if (targetId.isEmpty()) {
            HostProfile active = getActiveHost(ctx);
            targetId = active != null ? active.hostId : list.get(0).hostId;
        }
        for (int i = 0; i < list.size(); i++) {
            HostProfile cur = list.get(i);
            if (targetId.equals(cur.hostId)) {
                HostProfile pruned = cur.withPrunedLanUrls(deadUrls);
                if (pruned != cur) {
                    list.set(i, pruned);
                    saveRawListLocked(ctx, list);
                }
                return pruned;
            }
        }
        return null;
    }

    static void resetLanUrlFailCountsForTest() {
        LAN_URL_FAIL_COUNTS.clear();
    }

    /**
     * 供局域网老链路（6 位码配对、弹窗确认等）同步写入/刷新活跃主机档案。
     */
    public static synchronized HostProfile syncFromLegacyPairing(
            Context ctx, String hubUrl, String token, String desktopName, List<String> extraUrls) {
        if (ctx == null) return null;
        ensureLegacyMigratedLocked(ctx);
        Set<String> lanSet = new LinkedHashSet<>();
        Set<String> remoteSet = new LinkedHashSet<>();
        String usbUrl = "";
        List<String> allIncoming = new ArrayList<>();
        if (hubUrl != null && !hubUrl.trim().isEmpty()) allIncoming.add(hubUrl.trim());
        if (extraUrls != null) allIncoming.addAll(extraUrls);
        for (String u : allIncoming) {
            String norm = ExoE2eeCrypto.normalizeEngineOriginOrBase(u);
            if (norm.isEmpty()) continue;
            if (ConfigManager.isUsbLoopbackUrl(norm)) {
                if (usbUrl.isEmpty()) usbUrl = norm;
            } else if (ExoRemoteClient.isRfc1918PrivateLanHost(norm)) {
                lanSet.add(norm);
            } else {
                remoteSet.add(norm);
            }
        }
        HostProfile active = getActiveHost(ctx);
        String targetId = active != null
                ? active.hostId
                : deriveStableHostId(desktopName, new ArrayList<>(lanSet), new ArrayList<>(remoteSet));
        String effectiveName = (desktopName != null && !desktopName.trim().isEmpty())
                ? desktopName.trim()
                : (active != null ? active.hostName : DEFAULT_HOST_NAME);
        HostProfile incoming = new HostProfile(
                targetId,
                effectiveName,
                usbUrl,
                new ArrayList<>(lanSet),
                new ArrayList<>(remoteSet),
                token != null ? token.trim() : "",
                "",
                "",
                active != null ? active.selectedAgentHostId : DEFAULT_AGENT_HOST_ID,
                active != null ? active.selectedAgentHostName : DEFAULT_AGENT_HOST_NAME,
                active != null ? active.lastActiveChannel : CHANNEL_OFFLINE,
                active != null ? active.lastOnlineAtMs : 0L
        );
        return upsertHost(ctx, incoming, true);
    }

    // ==================== 内部持久化与无损迁移 ====================

    private static void ensureLegacyMigratedLocked(Context ctx) {
        SharedPreferences sp = ConfigManager.prefs(ctx);
        if (sp == null) return;
        if (sp.getBoolean(PREF_MIGRATED_LEGACY, false)) return;

        List<HostProfile> existing = loadRawListLocked(ctx);
        if (!existing.isEmpty()) {
            sp.edit().putBoolean(PREF_MIGRATED_LEGACY, true).apply();
            return;
        }

        String legacyHubUrl = ConfigManager.getHubUrl(ctx);
        String legacyToken = ConfigManager.getHubToken(ctx);
        String legacyDesktopName = ConfigManager.getDesktopName(ctx);
        List<String> legacyWireless = ConfigManager.getWirelessHubCandidates(ctx);
        List<String> legacyUsb = ConfigManager.getUsbHubCandidates(ctx);

        boolean hasLegacy = !legacyHubUrl.isEmpty()
                || !legacyToken.isEmpty()
                || !legacyWireless.isEmpty()
                || !legacyUsb.isEmpty();

        if (hasLegacy) {
            Set<String> lanSet = new LinkedHashSet<>();
            Set<String> remoteSet = new LinkedHashSet<>();
            String usbUrl = "";
            if (!legacyUsb.isEmpty()) {
                usbUrl = ExoE2eeCrypto.normalizeEngineOriginOrBase(legacyUsb.get(0));
            }
            List<String> candidates = new ArrayList<>();
            if (!legacyHubUrl.isEmpty()) candidates.add(legacyHubUrl);
            candidates.addAll(legacyWireless);
            for (String u : candidates) {
                String norm = ExoE2eeCrypto.normalizeEngineOriginOrBase(u);
                if (norm.isEmpty() || ConfigManager.isUsbLoopbackUrl(norm)) continue;
                if (ExoRemoteClient.isRfc1918PrivateLanHost(norm)) {
                    lanSet.add(norm);
                } else {
                    remoteSet.add(norm);
                }
            }
            HostProfile migrated = new HostProfile(
                    "legacy-default",
                    !legacyDesktopName.isEmpty() ? legacyDesktopName : DEFAULT_HOST_NAME,
                    usbUrl,
                    new ArrayList<>(lanSet),
                    new ArrayList<>(remoteSet),
                    legacyToken,
                    "",
                    "",
                    DEFAULT_AGENT_HOST_ID,
                    DEFAULT_AGENT_HOST_NAME,
                    CHANNEL_OFFLINE,
                    ConfigManager.getHubLastOnlineAt(ctx)
            );
            List<HostProfile> migratedList = new ArrayList<>();
            migratedList.add(migrated);
            saveRawListLocked(ctx, migratedList);
            sp.edit()
                    .putString(PREF_ACTIVE_HOST_ID, migrated.hostId)
                    .putBoolean(PREF_MIGRATED_LEGACY, true)
                    .apply();
        } else {
            sp.edit().putBoolean(PREF_MIGRATED_LEGACY, true).apply();
        }
    }

    private static List<HostProfile> loadAndHealListLocked(Context ctx) {
        List<HostProfile> raw = loadRawListLocked(ctx);
        if (raw.size() <= 1) return raw;
        SharedPreferences sp = ConfigManager.prefs(ctx);
        String activeId = sp != null ? sp.getString(PREF_ACTIVE_HOST_ID, "").trim() : "";
        DedupeResult deduped = deduplicateHosts(raw, activeId);
        if (deduped.changed) {
            saveRawListLocked(ctx, deduped.hosts);
            if (sp != null && !deduped.resolvedActiveHostId.equals(activeId)) {
                sp.edit().putString(PREF_ACTIVE_HOST_ID, deduped.resolvedActiveHostId).apply();
            }
        }
        return deduped.hosts;
    }

    private static List<HostProfile> loadRawListLocked(Context ctx) {
        List<HostProfile> out = new ArrayList<>();
        SharedPreferences sp = ConfigManager.prefs(ctx);
        if (sp == null) return out;
        String raw = sp.getString(PREF_HOSTS_JSON, "").trim();
        if (raw.isEmpty()) return out;
        try {
            JSONArray arr = new JSONArray(raw);
            for (int i = 0; i < arr.length(); i++) {
                HostProfile p = HostProfile.fromJson(arr.optJSONObject(i));
                if (p != null) out.add(p);
            }
        } catch (Throwable ignored) {}
        return out;
    }

    private static void saveRawListLocked(Context ctx, List<HostProfile> list) {
        SharedPreferences sp = ConfigManager.prefs(ctx);
        if (sp == null) return;
        JSONArray arr = new JSONArray();
        if (list != null) {
            for (HostProfile p : list) {
                if (p != null) arr.put(p.toJson());
            }
        }
        sp.edit().putString(PREF_HOSTS_JSON, arr.toString()).apply();
    }

    private static void mirrorActiveHostToLegacyConfig(Context ctx, HostProfile host) {
        if (ctx == null || host == null) return;
        String primaryLan = host.primaryLanUrl();
        String hubUrlForLegacy = !primaryLan.isEmpty()
                ? ExoRemoteClient.normalizeExoBaseUrl(primaryLan)
                : (!host.primaryRemoteUrl().isEmpty() ? ExoRemoteClient.normalizeExoBaseUrl(host.primaryRemoteUrl()) : "");
        ConfigManager.saveHubConfig(
                ctx,
                !hubUrlForLegacy.isEmpty() ? hubUrlForLegacy : null,
                !host.token.isEmpty() ? host.token : null,
                null,
                host.hostName
        );
        List<String> allCandidates = new ArrayList<>();
        for (String u : host.lanUrls) allCandidates.add(ExoRemoteClient.normalizeExoBaseUrl(u));
        for (String u : host.remoteUrls) allCandidates.add(ExoRemoteClient.normalizeExoBaseUrl(u));
        if (!host.usbUrl.isEmpty()) {
            allCandidates.add(ExoRemoteClient.normalizeExoBaseUrl(host.usbUrl));
        }
        if (!allCandidates.isEmpty()) {
            ConfigManager.mergeHubCandidatesSeparated(ctx, allCandidates);
        }
    }

    private static String normalizeUsbUrl(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String norm = ExoE2eeCrypto.normalizeEngineOriginOrBase(raw);
        return (!norm.isEmpty() && ConfigManager.isUsbLoopbackUrl(norm)) ? norm : "";
    }

    private static String normalizeCustomFrpUrl(String raw, boolean allowPublicFrp) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String norm = allowPublicFrp
                ? ExoE2eeCrypto.normalizeFrpRemoteOriginOrBase(raw)
                : ExoE2eeCrypto.normalizeEngineOriginOrBase(raw);
        return (!norm.isEmpty() && !ConfigManager.isUsbLoopbackUrl(norm)) ? norm : "";
    }

    private static String normalizeLanOnlyUrl(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        String norm = ExoE2eeCrypto.normalizeEngineOriginOrBase(raw);
        if (norm.isEmpty()) return "";
        if (isDisallowedLanHost(norm)) return "";
        String host = ExoRemoteClient.extractHostFromUrlOrHost(norm).toLowerCase(Locale.ROOT);
        if (!ExoRemoteClient.isRfc1918PrivateLanHost(norm) && !host.endsWith(".internal")) return "";
        return norm;
    }

    private static boolean isDisallowedLanHost(String url) {
        if (ConfigManager.isUsbLoopbackUrl(url)) return true;
        String host = ExoRemoteClient.extractHostFromUrlOrHost(url).toLowerCase(Locale.ROOT);
        if (host.isEmpty()) return true;
        return "0.0.0.0".equals(host)
                || "127.0.0.1".equals(host)
                || host.startsWith("127.")
                || "localhost".equals(host)
                || "::1".equals(host)
                || "::".equals(host);
    }

    private static List<String> dedupeNormalizedUrls(List<String> rawList, boolean remoteBucket, boolean allowPublicFrp) {
        Set<String> set = new LinkedHashSet<>();
        int maxCount = remoteBucket ? MAX_REMOTE_URLS : MAX_LAN_URLS;
        if (rawList != null) {
            for (String u : rawList) {
                if (set.size() >= maxCount) break;
                if (u == null || u.trim().isEmpty()) continue;
                String norm;
                if (remoteBucket) {
                    norm = allowPublicFrp
                            ? ExoE2eeCrypto.normalizeFrpRemoteOriginOrBase(u)
                            : ExoE2eeCrypto.normalizeEngineOriginOrBase(u);
                    if (norm.isEmpty() || isDisallowedLanHost(norm)) continue;
                } else {
                    norm = normalizeLanOnlyUrl(u);
                    if (norm.isEmpty()) continue;
                }
                set.add(norm);
            }
        }
        return new ArrayList<>(set);
    }

    private static String normalizeChannel(String raw) {
        if (raw == null) return CHANNEL_OFFLINE;
        String u = raw.trim().toUpperCase(Locale.ROOT);
        if (CHANNEL_USB.equals(u) || CHANNEL_LAN.equals(u) || CHANNEL_REMOTE.equals(u)) return u;
        return CHANNEL_OFFLINE;
    }

    public static String resolveDefaultAgentLabel(String agentHostId) {
        if (agentHostId == null || agentHostId.trim().isEmpty()
                || DEFAULT_AGENT_HOST_ID.equalsIgnoreCase(agentHostId.trim())) {
            return DEFAULT_AGENT_HOST_NAME;
        }
        return agentHostId.trim();
    }

    /**
     * 判断候选名称是否是比原始 hostId 更友好的显示名（非空且不等于原始 hostId）。
     */
    public static boolean isFriendlyAgentDisplayName(String agentHostId, String candidateName) {
        String cleanName = candidateName != null ? MonoIcons.stripColorEmoji(candidateName).trim() : "";
        if (cleanName.isEmpty()) return false;
        String cleanId = agentHostId != null ? agentHostId.trim() : "";
        if (cleanId.isEmpty() || DEFAULT_AGENT_HOST_ID.equalsIgnoreCase(cleanId)) {
            return DEFAULT_AGENT_HOST_NAME.equals(cleanName);
        }
        return !cleanName.equalsIgnoreCase(cleanId);
    }

    /**
     * 解析并保留选中宿主的友好显示名：
     * 1. auto/空 ID 始终返回「自动分派」；
     * 2. 若最新在线宿主列表中仍包含当前选中的 hostId，且带有非原始 ID 的友好 displayName/hostName，优先使用；
     * 3. 若最新列表缺失或仅返回原始 hostId，而本地缓存已有友好中文名，则保留缓存中文名，绝不被原始 hostId 覆盖；
     * 4. 最后回退到列表项名称或默认标签。
     */
    public static String resolvePreferredAgentHostDisplayName(
            String selectedAgentHostId,
            String cachedAgentHostName,
            List<ExoRemoteClient.AgentHostInfo> liveHosts
    ) {
        String cleanId = selectedAgentHostId != null ? selectedAgentHostId.trim() : "";
        if (cleanId.isEmpty() || DEFAULT_AGENT_HOST_ID.equalsIgnoreCase(cleanId)) {
            return DEFAULT_AGENT_HOST_NAME;
        }
        String liveMatchedName = "";
        if (liveHosts != null) {
            for (ExoRemoteClient.AgentHostInfo item : liveHosts) {
                if (item != null && cleanId.equalsIgnoreCase(item.hostId)) {
                    String candidate = item.hostName != null
                            ? MonoIcons.stripColorEmoji(item.hostName).trim() : "";
                    if (isFriendlyAgentDisplayName(cleanId, candidate)) {
                        return candidate;
                    }
                    if (!candidate.isEmpty() && liveMatchedName.isEmpty()) {
                        liveMatchedName = candidate;
                    }
                }
            }
        }
        String cleanCached = cachedAgentHostName != null
                ? MonoIcons.stripColorEmoji(cachedAgentHostName).trim() : "";
        if (isFriendlyAgentDisplayName(cleanId, cleanCached)) {
            return cleanCached;
        }
        if (!liveMatchedName.isEmpty()) {
            return liveMatchedName;
        }
        if (!cleanCached.isEmpty()) {
            return cleanCached;
        }
        return resolveDefaultAgentLabel(cleanId);
    }

    private static String deriveStableHostId(String hostName, List<String> lanUrls, List<String> remoteUrls) {
        String seed = (hostName != null ? hostName.trim() : "")
                + "|" + (lanUrls != null && !lanUrls.isEmpty() ? lanUrls.get(0) : "")
                + "|" + (remoteUrls != null && !remoteUrls.isEmpty() ? remoteUrls.get(0) : "");
        if ("||".equals(seed)) {
            return "host-" + UUID.randomUUID().toString().substring(0, 8);
        }
        return "host-" + Integer.toHexString(seed.hashCode());
    }

    private static String deriveHostNameFallback(List<String> lanUrls, List<String> remoteUrls) {
        String url = (remoteUrls != null && !remoteUrls.isEmpty())
                ? remoteUrls.get(0)
                : ((lanUrls != null && !lanUrls.isEmpty()) ? lanUrls.get(0) : "");
        String host = ExoRemoteClient.extractHostFromUrlOrHost(url);
        return !host.isEmpty() ? host : DEFAULT_HOST_NAME;
    }

    private static JSONArray toJsonArray(List<String> list) {
        JSONArray arr = new JSONArray();
        if (list != null) {
            for (String s : list) arr.put(s);
        }
        return arr;
    }

    private static List<String> fromJsonArray(JSONArray arr) {
        List<String> out = new ArrayList<>();
        if (arr == null) return out;
        for (int i = 0; i < arr.length(); i++) {
            String s = arr.optString(i, "").trim();
            if (!s.isEmpty()) out.add(s);
        }
        return out;
    }
}
