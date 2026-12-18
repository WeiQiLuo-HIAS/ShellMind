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
                    selectedAgentHostId, resolveDefaultAgentLabel(selectedAgentHostId), CHANNEL_OFFLINE, 0L);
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
            String cleanId = hostId != null ? hostId.trim() : "";
            this.hostId = cleanId.isEmpty() ? ("host-" + UUID.randomUUID().toString().substring(0, 8)) : cleanId;
            String cleanName = hostName != null ? MonoIcons.stripColorEmoji(hostName).trim() : "";
            this.hostName = cleanName.isEmpty() ? DEFAULT_HOST_NAME : cleanName;
            this.usbUrl = normalizeUsbUrl(usbUrl);
            this.lanUrls = Collections.unmodifiableList(dedupeNormalizedUrls(lanUrls, false));
            this.remoteUrls = Collections.unmodifiableList(dedupeNormalizedUrls(remoteUrls, true));
            this.token = token != null ? token.trim() : "";
            this.e2eeKey = e2eeKey != null ? e2eeKey.trim() : "";
            this.keyId = keyId != null ? keyId.trim().toLowerCase(Locale.ROOT) : "";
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

        public String channelDisplayLabel() {
            if (CHANNEL_USB.equals(lastActiveChannel)) return "USB 有线";
            if (CHANNEL_LAN.equals(lastActiveChannel)) return "局域网直连";
            if (CHANNEL_REMOTE.equals(lastActiveChannel)) return "远程加密直连";
            return "暂未连上";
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
                    cleanId, effectiveName, lastActiveChannel, lastOnlineAtMs);
        }

        public HostProfile withChannelStatus(String channel, long onlineAtMs) {
            return new HostProfile(
                    hostId, hostName, usbUrl, lanUrls, remoteUrls,
                    token, e2eeKey, keyId,
                    selectedAgentHostId, selectedAgentHostName,
                    channel, onlineAtMs > 0L ? onlineAtMs : lastOnlineAtMs);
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
                    nextAgentId, nextAgentName, nextChannel, nextOnline);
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
                    obj.optLong("lastOnlineAtMs", 0L)
            );
        }
    }

    private ExoHostProfileStore() {}

    /**
     * 列出全部已保存电脑主机（首次调用自动从旧版单机 ConfigManager 无损迁移）。
     */
    public static synchronized List<HostProfile> listHosts(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        ensureLegacyMigratedLocked(ctx);
        return Collections.unmodifiableList(loadRawListLocked(ctx));
    }

    /**
     * 获取当前激活的电脑主机；若无主机返回 null。
     */
    public static synchronized HostProfile getActiveHost(Context ctx) {
        if (ctx == null) return null;
        ensureLegacyMigratedLocked(ctx);
        List<HostProfile> all = loadRawListLocked(ctx);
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
     * 新增或按 hostId 合并更新电脑主机，并可选立即切换为当前活跃主机。
     */
    public static synchronized HostProfile upsertHost(Context ctx, HostProfile profile, boolean makeActive) {
        if (ctx == null || profile == null) return null;
        ensureLegacyMigratedLocked(ctx);
        List<HostProfile> list = loadRawListLocked(ctx);

        int existingIdx = -1;
        for (int i = 0; i < list.size(); i++) {
            HostProfile cur = list.get(i);
            if (cur.hostId.equals(profile.hostId)) {
                existingIdx = i;
                break;
            }
        }

        HostProfile saved;
        if (existingIdx >= 0) {
            saved = list.get(existingIdx).mergeWith(profile);
            list.set(existingIdx, saved);
        } else {
            saved = profile;
            list.add(saved);
        }

        saveRawListLocked(ctx, list);
        SharedPreferences sp = ConfigManager.prefs(ctx);
        boolean shouldActivate = makeActive || list.size() == 1
                || (sp != null && sp.getString(PREF_ACTIVE_HOST_ID, "").trim().isEmpty());
        if (shouldActivate && sp != null) {
            sp.edit().putString(PREF_ACTIVE_HOST_ID, saved.hostId).apply();
            mirrorActiveHostToLegacyConfig(ctx, saved);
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
        return upsertHost(ctx, incoming, makeActive);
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
                SharedPreferences sp = ConfigManager.prefs(ctx);
                if (sp != null) {
                    sp.edit().putString(PREF_ACTIVE_HOST_ID, p.hostId).apply();
                }
                mirrorActiveHostToLegacyConfig(ctx, p);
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
                if (list.isEmpty()) {
                    sp.edit().putString(PREF_ACTIVE_HOST_ID, "").apply();
                    ConfigManager.clearExoPairing(ctx);
                } else {
                    HostProfile next = list.get(0);
                    sp.edit().putString(PREF_ACTIVE_HOST_ID, next.hostId).apply();
                    mirrorActiveHostToLegacyConfig(ctx, next);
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
                HostProfile updated = cur.withSelectedAgentHost(agentHostId, agentHostName);
                list.set(i, updated);
                saveRawListLocked(ctx, list);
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

    private static List<String> dedupeNormalizedUrls(List<String> rawList, boolean remoteBucket) {
        Set<String> set = new LinkedHashSet<>();
        if (rawList != null) {
            for (String u : rawList) {
                if (u == null || u.trim().isEmpty()) continue;
                String norm = ExoE2eeCrypto.normalizeEngineOriginOrBase(u);
                if (norm.isEmpty()) continue;
                if (ConfigManager.isUsbLoopbackUrl(norm)) continue;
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
