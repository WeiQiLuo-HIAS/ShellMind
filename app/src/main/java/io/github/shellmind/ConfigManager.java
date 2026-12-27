package io.github.shellmind;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Iterator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * ShellMind（随身外骨骼 v3.3）全局模块化配置中心：
 * 1. 12 个零耦合独立零件开关（随时可关停任一零件而不影响其他链路）
 * 2. 3 套一键预设档位（默认：静默无感档 —— L0 微胶囊 + 禁 TTS 播报 + 分段微震）
 * 3. 多维用户自定义配置 + AI update_config 热补丁 + 脱敏 JSON 导入导出（强制剥离 api_key 与 hub_token）
 * 4. 限时限次 6 位配对码（5 分钟有效期 + 5 次错码自动作废刷新）与有线/无线候选地址分离存储
 */
public class ConfigManager {

    public static final String PREFS_NAME = "shellmind_cfg";
    public static final String DEFAULT_UPDATE_FEED_URL =
            "https://api.github.com/repos/WeiQiLuo-HIAS/ShellMind/releases/latest";
    public static final long PAIR_CODE_TTL_MS = 5L * 60L * 1000L;
    public static final int PAIR_CODE_MAX_FAILURES = 5;
    private static final int MAX_USB_CANDIDATES = 12;
    private static final int MAX_WIRELESS_CANDIDATES = 16;
    private static final SecureRandom PAIR_RNG = new SecureRandom();
    private static volatile String ephemeralUsbHubUrl = "";
    private static volatile String memoryFallbackPairCode = "";

    public static final class PairCodeVerifyResult {
        public final boolean ok;
        public final boolean expired;
        public final boolean rotated;
        public final int remainingAttempts;
        public final String error;

        public PairCodeVerifyResult(
                boolean ok, boolean expired, boolean rotated, int remainingAttempts, String error) {
            this.ok = ok;
            this.expired = expired;
            this.rotated = rotated;
            this.remainingAttempts = Math.max(0, remainingAttempts);
            this.error = error != null ? error : "";
        }
    }

    public static final String[][] PARTS = {
            {"overlay-hud", "悬浮球与语音小窗", "贴边悬浮球、语音小窗与屏幕操作指示"},
            {"wakeup-router", "多入口快速唤醒", "控制中心开关、桌面长按快捷方式、系统语音助手"},
            {"ime-voice", "输入法与系统语音直通", "调用本机输入法或语音识别服务直接听指令"},
            {"fast-nlu-assets", "本地秒执行与功能清单", "常见系统控制本地不联网秒完成，支持记下新快捷操作"},
            {"self-adb-shield", "免电脑长期授权与隐私隐身", "拔线长期有效授权、用完即关辅助权限、游戏银行隐身"},
            {"stock-assistant-scaffold", "手机自带语音助手协同", "自动识别并调用手机原厂助手完成简单系统指令"},
            {"x-ray-portal", "应用直达快捷入口", "扫描本机应用快捷入口，跳过开屏直达目标页面"},
            {"parallel-runner", "分步协同与剪贴板安全写入", "按步骤控制界面操作与安全填写文字"},
            {"notif-responder", "通知读取与锁屏快捷回复", "自动记下取件码并支持在通知里直接回复消息"},
            {"dual-memory", "临时备忘与长期偏好记忆", "自动清理临时待办，分开记录个人长期偏好"},
            {"exo-remote", "电脑无线联动", "连接你的电脑端工作台，支持借用电脑大模型聊天、远程遥控与拍照传图"},
            {"dropin-skills", "外观主题与备份导入导出", "支持随时更换界面风格，备份配置时自动保护个人密钥不外泄"}
    };

    public static final String PROFILE_SILENT = "SILENT_CAPSULE";
    public static final String PROFILE_HEADSET = "HEADSET_VOICE";
    public static final String PROFILE_GEEK = "GEEK_HARNESS";

    public static final String TTS_OFF = "OFF";
    public static final String TTS_HEADSET_ONLY = "HEADSET_ONLY";
    public static final String TTS_VOICE_WAKE_ONLY = "VOICE_WAKE_ONLY";
    public static final String TTS_ALWAYS = "ALWAYS";

    public static SharedPreferences prefs(Context ctx) {
        return ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE);
    }

    public static boolean isPartEnabled(Context ctx, String partId) {
        if (ctx == null) return true;
        SharedPreferences sp = prefs(ctx);
        return sp == null || sp.getBoolean("part_" + partId, true);
    }

    public static void setPartEnabled(Context ctx, String partId, boolean enabled) {
        prefs(ctx).edit().putBoolean("part_" + partId, enabled).apply();
    }

    public static String getProfile(Context ctx) {
        return prefs(ctx).getString("active_profile", PROFILE_SILENT);
    }

    public static void applyProfile(Context ctx, String profile) {
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (PROFILE_HEADSET.equals(profile)) {
            ed.putString("active_profile", PROFILE_HEADSET)
                    .putString("hud_default_level", "L0")
                    .putString("tts_mode", TTS_HEADSET_ONLY)
                    .putBoolean("haptic_enabled", true)
                    .putBoolean("target_halo_enabled", true);
        } else if (PROFILE_GEEK.equals(profile)) {
            ed.putString("active_profile", PROFILE_GEEK)
                    .putString("hud_default_level", "L1")
                    .putString("tts_mode", TTS_OFF)
                    .putBoolean("haptic_enabled", true)
                    .putBoolean("target_halo_enabled", true)
                    .putBoolean("exo_auto_poll", true);
        } else {
            ed.putString("active_profile", PROFILE_SILENT)
                    .putString("hud_default_level", "L0")
                    .putString("tts_mode", TTS_OFF)
                    .putBoolean("haptic_enabled", true)
                    .putBoolean("target_halo_enabled", true);
        }
        ed.apply();
    }

    public static String getTtsMode(Context ctx) {
        return prefs(ctx).getString("tts_mode", TTS_OFF);
    }

    public static void setTtsMode(Context ctx, String mode) {
        prefs(ctx).edit().putString("tts_mode", mode).apply();
    }

    public static boolean isContinuousVoiceMode(Context ctx) {
        if (ctx == null) return false;
        return prefs(ctx).getBoolean("continuous_voice_mode", false);
    }

    public static void setContinuousVoiceMode(Context ctx, boolean enabled) {
        if (ctx == null) return;
        prefs(ctx).edit().putBoolean("continuous_voice_mode", enabled).apply();
    }

    public static boolean isDeveloperModeEnabled(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences sp = prefs(ctx);
        return sp != null && sp.getBoolean("developer_mode_enabled", false);
    }

    public static void setDeveloperModeEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp != null) {
            sp.edit().putBoolean("developer_mode_enabled", enabled).apply();
        }
    }

    public static boolean isHapticEnabled(Context ctx) {
        return prefs(ctx).getBoolean("haptic_enabled", true);
    }

    public static boolean isTargetHaloEnabled(Context ctx) {
        return prefs(ctx).getBoolean("target_halo_enabled", true);
    }

    public static String getHudDefaultLevel(Context ctx) {
        return prefs(ctx).getString("hud_default_level", "L0");
    }

    public static float getHudAlpha(Context ctx) {
        return Math.max(0.45f, Math.min(1.0f, prefs(ctx).getFloat("hud_alpha", 0.92f)));
    }

    public static final int DEFAULT_AGENT_MAX_STEPS = 64;
    public static final int MIN_AGENT_MAX_STEPS = 16;
    public static final int MAX_AGENT_MAX_STEPS = 128;

    public static int getAgentMaxSteps(Context ctx) {
        if (ctx == null) return DEFAULT_AGENT_MAX_STEPS;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return DEFAULT_AGENT_MAX_STEPS;
        int raw = sp.getInt("agent_max_steps", DEFAULT_AGENT_MAX_STEPS);
        return Math.max(MIN_AGENT_MAX_STEPS, Math.min(MAX_AGENT_MAX_STEPS, raw));
    }

    public static void setAgentMaxSteps(Context ctx, int maxSteps) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return;
        int clamped = Math.max(MIN_AGENT_MAX_STEPS, Math.min(MAX_AGENT_MAX_STEPS, maxSteps));
        sp.edit().putInt("agent_max_steps", clamped).apply();
    }

    public static String getThinkingPolicy(Context ctx) {
        return prefs(ctx).getString("thinking_policy", "AUTO");
    }

    static String normalizeExoRouteMode(String mode) {
        if (mode == null) return "auto";
        String m = mode.trim().toLowerCase(java.util.Locale.ROOT);
        if ("prefer_exo".equals(m) || "desktop_first".equals(m)) return "prefer_exo";
        if ("local_only".equals(m)) return "local_only";
        return "auto";
    }

    public static String getExoRouteMode(Context ctx) {
        if (ctx == null) return "auto";
        return normalizeExoRouteMode(prefs(ctx).getString("exo_route_mode", "auto"));
    }

    public static void setExoRouteMode(Context ctx, String mode) {
        if (ctx == null) return;
        String next = normalizeExoRouteMode(mode);
        if ("local_only".equals(next)) ExoStreamHub.clearExplicitTargetSession();
        prefs(ctx).edit().putString("exo_route_mode", next).apply();
    }

    static String normalizeExoPreferredTier(String tier) {
        if (tier == null) return "auto";
        String t = tier.trim().toLowerCase(java.util.Locale.ROOT);
        if ("l1_web".equals(t) || "errand_no_qa".equals(t) || "l3_main".equals(t)) return t;
        return "auto";
    }

    public static String getExoPreferredTier(Context ctx) {
        if (ctx == null) return "auto";
        SharedPreferences sp = prefs(ctx);
        String raw = sp.contains("exo_preferred_tier")
                ? sp.getString("exo_preferred_tier", "auto")
                : sp.getString("exo_tier", "auto");
        return normalizeExoPreferredTier(raw);
    }

    public static void setExoPreferredTier(Context ctx, String tier) {
        if (ctx == null) return;
        String clean = normalizeExoPreferredTier(tier);
        prefs(ctx).edit()
                .putString("exo_preferred_tier", clean)
                .putString("exo_tier", clean)
                .apply();
    }

    public static String getExoTier(Context ctx) {
        return getExoPreferredTier(ctx);
    }

    static String normalizeExoContextMode(String mode) {
        if (mode == null) return "life";
        String m = mode.trim().toLowerCase(java.util.Locale.ROOT);
        return "engineering".equals(m) ? "engineering" : "life";
    }

    public static String getExoContextMode(Context ctx) {
        if (ctx == null) return "life";
        return normalizeExoContextMode(prefs(ctx).getString("exo_context_mode", "life"));
    }

    public static void setExoContextMode(Context ctx, String mode) {
        if (ctx == null) return;
        prefs(ctx).edit().putString("exo_context_mode", normalizeExoContextMode(mode)).apply();
    }

    public static String getApiProtocol(Context ctx) {
        return prefs(ctx).getString("api_protocol", "AUTO");
    }

    public static final String DEFAULT_PRIVACY_BLACKLIST_CSV =
            "com.unionpay,com.chinamworld.main,com.icbc,com.ccb.longjiLife";

    public static String getPrivacyBlacklist(Context ctx) {
        if (ctx == null) return DEFAULT_PRIVACY_BLACKLIST_CSV;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return DEFAULT_PRIVACY_BLACKLIST_CSV;
        return sp.getString("privacy_blacklist", DEFAULT_PRIVACY_BLACKLIST_CSV);
    }

    /** 以结构化 Set<String> 读取持久化隐私黑名单，供设置弹窗一键勾选与自动隐身读取。 */
    public static Set<String> getPrivacyBlacklistSet(Context ctx) {
        return parsePrivacyBlacklistCsv(getPrivacyBlacklist(ctx));
    }

    /** 持久化用户勾选的隐私黑名单包名集合（传入 null 或空集合表示清空）。 */
    public static void setPrivacyBlacklist(Context ctx, Set<String> packages) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return;
        sp.edit().putString("privacy_blacklist", serializePrivacyBlacklist(packages)).apply();
    }

    /** 新增或移除单个黑名单包名，返回更新后的完整集合。 */
    public static Set<String> togglePrivacyBlacklistPackage(Context ctx, String pkg, boolean blacklisted) {
        Set<String> current = new LinkedHashSet<>(getPrivacyBlacklistSet(ctx));
        String clean = pkg != null ? pkg.trim() : "";
        if (!clean.isEmpty()) {
            if (blacklisted) {
                current.add(clean);
            } else {
                current.removeIf(item -> item.equalsIgnoreCase(clean));
            }
            setPrivacyBlacklist(ctx, current);
        }
        return current;
    }

    public static Set<String> parsePrivacyBlacklistCsv(String csv) {
        Set<String> out = new LinkedHashSet<>();
        if (csv == null || csv.trim().isEmpty()) return out;
        for (String item : csv.split("[,;\\n]+")) {
            String t = item != null ? item.trim() : "";
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    public static String serializePrivacyBlacklist(Set<String> packages) {
        if (packages == null || packages.isEmpty()) return "";
        Set<String> dedup = new LinkedHashSet<>();
        for (String item : packages) {
            if (item == null) continue;
            String clean = item.trim();
            if (!clean.isEmpty()) {
                dedup.add(clean);
            }
        }
        StringBuilder sb = new StringBuilder();
        for (String item : dedup) {
            if (sb.length() > 0) sb.append(',');
            sb.append(item);
        }
        return sb.toString();
    }

    public static boolean isPackageBlacklisted(Context ctx, String pkg) {
        if (pkg == null || pkg.trim().isEmpty()) return false;
        String cleanPkg = pkg.trim().toLowerCase(Locale.ROOT);
        for (String item : getPrivacyBlacklistSet(ctx)) {
            String rule = item.trim().toLowerCase(Locale.ROOT);
            if (rule.isEmpty()) continue;
            if (rule.endsWith(".*")) {
                String prefix = rule.substring(0, rule.length() - 1);
                if (cleanPkg.startsWith(prefix)) return true;
            } else if (cleanPkg.equals(rule)) {
                return true;
            }
        }
        return false;
    }

    public static boolean isAutoStealthGamesEnabled(Context ctx) {
        if (ctx == null) return true;
        SharedPreferences sp = prefs(ctx);
        return sp == null || sp.getBoolean("auto_stealth_games_enabled", true);
    }

    public static void setAutoStealthGamesEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp != null) {
            sp.edit().putBoolean("auto_stealth_games_enabled", enabled).apply();
        }
    }

    public static void setEphemeralUsbHubUrl(String url) {
        String clean = url != null ? url.trim() : "";
        ephemeralUsbHubUrl = (!clean.isEmpty() && isUsbLoopbackUrl(clean)) ? clean : "";
    }

    public static String getEphemeralUsbHubUrl() {
        String cur = ephemeralUsbHubUrl;
        return cur != null ? cur.trim() : "";
    }

    public static void clearEphemeralUsbHubUrl() {
        ephemeralUsbHubUrl = "";
    }

    public static void setHubUrl(Context ctx, String url) {
        String trimmed = url != null ? url.trim() : "";
        if (trimmed.isEmpty()) {
            if (ctx != null) {
                prefs(ctx).edit().putString("hub_url", "").apply();
            }
            return;
        }
        if (isUsbLoopbackUrl(trimmed)) {
            setEphemeralUsbHubUrl(trimmed);
            return;
        }
        if (ctx != null) {
            prefs(ctx).edit().putString("hub_url", trimmed).apply();
        }
    }

    public static String getHubUrl(Context ctx) {
        if (ctx == null) return "";
        SharedPreferences sp = prefs(ctx);
        String raw = sp.getString("hub_url", "").trim();
        if (!raw.isEmpty() && isUsbLoopbackUrl(raw)) {
            sp.edit().putString("hub_url", "").apply();
            return "";
        }
        return raw;
    }

    public static String getEffectiveHubUrl(Context ctx) {
        String usb = getEphemeralUsbHubUrl();
        if (!usb.isEmpty()) return usb;
        return getHubUrl(ctx);
    }

    public static String getHubToken(Context ctx) {
        if (ctx == null) return "";
        return prefs(ctx).getString("hub_token", "").trim();
    }

    static String sanitizeHubWorkspace(String workspace, String desktopName) {
        String ws = workspace != null ? workspace.trim() : "";
        String dn = desktopName != null ? desktopName.trim() : "";
        if (!ws.isEmpty() && !dn.isEmpty() && ws.equalsIgnoreCase(dn)
                && !ws.contains("/") && !ws.contains("\\")) {
            return "";
        }
        return ws;
    }

    public static String getHubWorkspace(Context ctx) {
        if (ctx == null) return "";
        SharedPreferences sp = prefs(ctx);
        String ws = sp.getString("hub_workspace", "").trim();
        String dn = sp.getString("hub_desktop_name", "").trim();
        return sanitizeHubWorkspace(ws, dn);
    }

    public static boolean isExoPaired(Context ctx) {
        return ctx != null && isPartEnabled(ctx, "exo-remote") && !getHubToken(ctx).isEmpty();
    }

    public static boolean hasUsableHubConfig(Context ctx) {
        if (ctx == null || !isPartEnabled(ctx, "exo-remote")) return false;
        return !getHubToken(ctx).isEmpty()
                || !getHubUrl(ctx).isEmpty()
                || !getEphemeralUsbHubUrl().isEmpty()
                || MobileCompanionServer.isRunning();
    }

    public static String getHubDesktopName(Context ctx) {
        if (ctx == null) return "";
        SharedPreferences sp = prefs(ctx);
        return sp != null ? sp.getString("hub_desktop_name", "").trim() : "";
    }

    public static void setHubDesktopName(Context ctx, String desktopName) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return;
        String clean = desktopName != null ? MonoIcons.stripColorEmoji(desktopName).trim() : "";
        sp.edit().putString("hub_desktop_name", clean).apply();
    }

    /**
     * 轻量持久化已连接电脑的可读名称（与 hub_desktop_name 共享单一真值）。
     */
    public static void saveDesktopName(Context ctx, String desktopName) {
        setHubDesktopName(ctx, desktopName);
    }

    /**
     * 读取已持久化的电脑可读名称。
     */
    public static String getDesktopName(Context ctx) {
        return getHubDesktopName(ctx);
    }

    public static long getHubLastOnlineAt(Context ctx) {
        if (ctx == null) return 0L;
        return prefs(ctx).getLong("hub_last_online_at", 0L);
    }

    public static void setHubLastOnlineAt(Context ctx, long timestampMs) {
        if (ctx == null) return;
        prefs(ctx).edit().putLong("hub_last_online_at", Math.max(0L, timestampMs)).apply();
    }

    public static boolean isCleanShieldStealthActive(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences sp = prefs(ctx);
        return sp != null && sp.getBoolean("clean_shield_stealth_active", false);
    }

    public static void setCleanShieldStealthActive(Context ctx, boolean active) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp != null) {
            sp.edit().putBoolean("clean_shield_stealth_active", active).apply();
        }
        AutoStealthGuard.syncManualStealthOverride(active);
    }

    public static boolean isAutoStealthEnabled(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences sp = prefs(ctx);
        return sp != null && sp.getBoolean("auto_stealth_guard_enabled", false);
    }

    public static void setAutoStealthEnabled(Context ctx, boolean enabled) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp != null) {
            sp.edit().putBoolean("auto_stealth_guard_enabled", enabled).apply();
        }
    }

    public static boolean isAutoStealthDisableWifiAdb(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences sp = prefs(ctx);
        return sp != null && sp.getBoolean("auto_stealth_disable_wifi_adb", false);
    }

    public static void setAutoStealthDisableWifiAdb(Context ctx, boolean disable) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp != null) {
            sp.edit().putBoolean("auto_stealth_disable_wifi_adb", disable).apply();
        }
    }

    public static boolean isWirelessAdbPaired(Context ctx) {
        if (ctx == null) return false;
        SharedPreferences sp = prefs(ctx);
        return sp != null && sp.getBoolean("wireless_adb_paired", false);
    }

    public static void markWirelessAdbPaired(Context ctx, boolean paired) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp != null) {
            sp.edit().putBoolean("wireless_adb_paired", paired).apply();
        }
    }

    public static String getLastWirelessAdbHost(Context ctx) {
        if (ctx == null) return "";
        SharedPreferences sp = prefs(ctx);
        return sp != null ? sp.getString("last_wireless_adb_host", "").trim() : "";
    }

    public static int getLastWirelessAdbPort(Context ctx) {
        if (ctx == null) return 0;
        SharedPreferences sp = prefs(ctx);
        int port = sp != null ? sp.getInt("last_wireless_adb_port", 0) : 0;
        return (port > 0 && port <= 65535) ? port : 0;
    }

    public static void saveLastWirelessAdbEndpoint(Context ctx, String host, int port) {
        if (ctx == null || port <= 0 || port > 65535 || port == 5555) return;
        SharedPreferences sp = prefs(ctx);
        if (sp != null) {
            String cleanHost = (host != null && !host.trim().isEmpty()) ? host.trim() : "127.0.0.1";
            sp.edit()
                    .putString("last_wireless_adb_host", cleanHost)
                    .putInt("last_wireless_adb_port", port)
                    .apply();
        }
    }

    public static void clearLastWirelessAdbEndpoint(Context ctx) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp != null) {
            sp.edit()
                    .remove("last_wireless_adb_host")
                    .remove("last_wireless_adb_port")
                    .apply();
        }
    }

    public static void saveHubConfig(
            Context ctx, String url, String token, String workspace, String desktopName) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        SharedPreferences.Editor ed = sp.edit();
        String trimmedUrl = url != null ? url.trim() : "";
        if (!trimmedUrl.isEmpty()) {
            if (isUsbLoopbackUrl(trimmedUrl)) {
                setEphemeralUsbHubUrl(trimmedUrl);
            } else {
                ed.putString("hub_url", trimmedUrl);
            }
        }
        if (token != null) {
            ed.putString("hub_token", token.trim());
        }
        String effectiveDesktopName = desktopName != null
                ? desktopName.trim()
                : sp.getString("hub_desktop_name", "").trim();
        if (desktopName != null) {
            ed.putString("hub_desktop_name", effectiveDesktopName);
        }
        if (workspace != null) {
            ed.putString("hub_workspace", sanitizeHubWorkspace(workspace, effectiveDesktopName));
        }
        ed.apply();
        if (!trimmedUrl.isEmpty()) {
            mergeHubCandidatesSeparated(ctx, Collections.singletonList(trimmedUrl));
        }
    }

    public static void saveExoPairing(Context ctx, String url, String token, String workspace) {
        saveHubConfig(ctx, url, token, workspace, null);
    }

    public static void clearExoPairing(Context ctx) {
        clearEphemeralUsbHubUrl();
        ExoStreamHub.stopQuietly();
        RemoteRelayCommandPoller.stopQuietly();
        if (ctx == null) return;
        prefs(ctx).edit()
                .putString("hub_url", "")
                .putString("hub_token", "")
                .putString("hub_workspace", "")
                .putString("hub_desktop_name", "")
                .putLong("hub_last_online_at", 0L)
                .putString("hub_candidates", "")
                .putString("hub_usb_candidates", "")
                .putString("hub_wireless_candidates", "")
                .apply();
    }

    public static boolean isUsbLoopbackUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false;
        String clean = rawUrl.trim();
        if (!clean.contains("://")) {
            clean = "http://" + clean;
        }
        try {
            java.net.URI u = java.net.URI.create(clean);
            String host = u.getHost();
            if (host == null) return false;
            String h = host.trim().toLowerCase(Locale.ROOT);
            if (h.startsWith("[") && h.endsWith("]") && h.length() > 2) {
                h = h.substring(1, h.length() - 1);
            }
            return "127.0.0.1".equals(h) || "localhost".equals(h) || "::1".equals(h) || h.startsWith("127.");
        } catch (Throwable ignored) {
            String low = clean.toLowerCase(Locale.ROOT);
            return low.contains("://127.0.0.1") || low.contains("://localhost") || low.contains("://[::1]");
        }
    }

    private static List<String> parseCsvUrls(String csv) {
        List<String> out = new ArrayList<>();
        if (csv == null || csv.trim().isEmpty()) return out;
        for (String item : csv.split(",")) {
            String trimmed = item != null ? item.trim() : "";
            if (!trimmed.isEmpty()) {
                String norm = ExoRemoteClient.normalizeExoBaseUrl(trimmed);
                if (!norm.isEmpty() && !out.contains(norm)) {
                    out.add(norm);
                }
            }
        }
        return out;
    }

    private static String joinCsvUrls(List<String> urls, int maxCap) {
        if (urls == null || urls.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int count = 0;
        for (String u : urls) {
            if (u == null || u.trim().isEmpty()) continue;
            if (maxCap > 0 && count >= maxCap) break;
            if (sb.length() > 0) sb.append(',');
            sb.append(u.trim());
            count++;
        }
        return sb.toString();
    }

    public static synchronized List<String> getUsbHubCandidates(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        SharedPreferences sp = prefs(ctx);
        Set<String> out = new LinkedHashSet<>(parseCsvUrls(sp.getString("hub_usb_candidates", "")));
        // Migrate any legacy loopback entries stored in hub_candidates
        for (String legacy : parseCsvUrls(sp.getString("hub_candidates", ""))) {
            if (isUsbLoopbackUrl(legacy)) out.add(legacy);
        }
        return new ArrayList<>(out);
    }

    public static synchronized List<String> getWirelessHubCandidates(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        SharedPreferences sp = prefs(ctx);
        Set<String> out = new LinkedHashSet<>(parseCsvUrls(sp.getString("hub_wireless_candidates", "")));
        // Migrate any legacy non-loopback entries stored in hub_candidates
        for (String legacy : parseCsvUrls(sp.getString("hub_candidates", ""))) {
            if (!isUsbLoopbackUrl(legacy)) out.add(legacy);
        }
        return new ArrayList<>(out);
    }

    public static synchronized List<String> getAllSeparatedHubCandidates(Context ctx) {
        if (ctx == null) return Collections.emptyList();
        Set<String> merged = new LinkedHashSet<>();
        merged.addAll(getWirelessHubCandidates(ctx));
        merged.addAll(getUsbHubCandidates(ctx));
        return new ArrayList<>(merged);
    }

    public static synchronized void mergeHubCandidatesSeparated(Context ctx, List<String> incomingUrls) {
        if (ctx == null || incomingUrls == null || incomingUrls.isEmpty()) return;
        Set<String> usbSet = new LinkedHashSet<>();
        Set<String> wirelessSet = new LinkedHashSet<>();
        for (String raw : incomingUrls) {
            if (raw == null || raw.trim().isEmpty()) continue;
            String norm = ExoRemoteClient.normalizeExoBaseUrl(raw);
            if (norm.isEmpty()) continue;
            if (isUsbLoopbackUrl(norm)) {
                usbSet.add(norm);
            } else {
                wirelessSet.add(norm);
            }
        }
        // Append existing separated buckets AFTER new entries so USB updates NEVER erase wireless URLs & vice versa
        usbSet.addAll(getUsbHubCandidates(ctx));
        wirelessSet.addAll(getWirelessHubCandidates(ctx));

        List<String> usbList = new ArrayList<>(usbSet);
        if (usbList.size() > MAX_USB_CANDIDATES) {
            usbList = new ArrayList<>(usbList.subList(0, MAX_USB_CANDIDATES));
        }
        List<String> wirelessList = new ArrayList<>(wirelessSet);
        if (wirelessList.size() > MAX_WIRELESS_CANDIDATES) {
            wirelessList = new ArrayList<>(wirelessList.subList(0, MAX_WIRELESS_CANDIDATES));
        }

        List<String> combined = new ArrayList<>(wirelessList.size() + usbList.size());
        combined.addAll(wirelessList);
        combined.addAll(usbList);

        prefs(ctx).edit()
                .putString("hub_usb_candidates", joinCsvUrls(usbList, MAX_USB_CANDIDATES))
                .putString("hub_wireless_candidates", joinCsvUrls(wirelessList, MAX_WIRELESS_CANDIDATES))
                .putString("hub_candidates", joinCsvUrls(combined, MAX_USB_CANDIDATES + MAX_WIRELESS_CANDIDATES))
                .apply();
    }

    public static String getHubCandidates(Context ctx) {
        if (ctx == null) return "";
        List<String> all = getAllSeparatedHubCandidates(ctx);
        if (!all.isEmpty()) {
            return joinCsvUrls(all, MAX_USB_CANDIDATES + MAX_WIRELESS_CANDIDATES);
        }
        return prefs(ctx).getString("hub_candidates", "").trim();
    }

    static String describeHubUrlLabel(String rawUrl, boolean hasDiscoveryHints) {
        String clean = rawUrl != null ? rawUrl.trim() : "";
        if (clean.isEmpty()) {
            return hasDiscoveryHints ? "桌面端（自动协商动态端口）" : "尚未配对桌面端";
        }
        try {
            java.net.URI u = java.net.URI.create(clean);
            if (u.getHost() != null && !u.getHost().isEmpty()) {
                return u.getHost() + (u.getPort() > 0 ? (":" + u.getPort()) : "");
            }
        } catch (Throwable ignored) {}
        return clean;
    }

    static String formatCompanionServiceBanner(int activePort) {
        return activePort > 0
                ? ("手机伴侣服务（当前端口 " + activePort + " · 自动分配）")
                : "手机伴侣服务（启动中）";
    }

    public static synchronized void saveHubCandidates(Context ctx, String csvUrls) {
        if (ctx == null) return;
        String clean = csvUrls != null ? csvUrls.trim() : "";
        if (clean.isEmpty()) {
            prefs(ctx).edit()
                    .putString("hub_candidates", "")
                    .putString("hub_usb_candidates", "")
                    .putString("hub_wireless_candidates", "")
                    .apply();
            return;
        }
        mergeHubCandidatesSeparated(ctx, parseCsvUrls(clean));
    }

    /**
     * 随时直接返回当前有效的 6 位数字连接码：
     * 若尚未生成、失败次数超限或已过期，立即静默预计算并持久化新的 6 位数字码，无需用户手动点击按钮生成。
     */
    public static synchronized String ensurePrecomputedPairCode(Context ctx) {
        return ensurePrecomputedPairCode(ctx, System.currentTimeMillis());
    }

    static synchronized String ensurePrecomputedPairCode(Context ctx, long nowMs) {
        if (ctx == null || prefs(ctx) == null) {
            if (!memoryFallbackPairCode.matches("^[1-9]\\d{5}$")) {
                memoryFallbackPairCode = String.valueOf(100000 + PAIR_RNG.nextInt(900000));
            }
            return memoryFallbackPairCode;
        }
        String code = getOrCreateHubPairCode(ctx, nowMs);
        if (!code.matches("^[1-9]\\d{5}$")) {
            code = regenerateHubPairCode(ctx, nowMs);
        }
        return code;
    }

    public static synchronized String getOrCreateCompanionPairCode(Context ctx) {
        return getOrCreateHubPairCode(ctx);
    }

    public static synchronized String getOrCreateHubPairCode(Context ctx) {
        return getOrCreateHubPairCode(ctx, System.currentTimeMillis());
    }

    static synchronized String getOrCreateHubPairCode(Context ctx, long nowMs) {
        if (ctx == null) return "000000";
        SharedPreferences sp = prefs(ctx);
        if (sp == null) {
            if (!memoryFallbackPairCode.matches("^[1-9]\\d{5}$")) {
                memoryFallbackPairCode = String.valueOf(100000 + PAIR_RNG.nextInt(900000));
            }
            return memoryFallbackPairCode;
        }
        String cur = sp.getString("hub_pair_code", "").trim();
        long createdAt = sp.getLong("hub_pair_code_created_at", 0L);
        int failures = sp.getInt("hub_pair_code_failures", 0);
        if (cur.matches("^[1-9]\\d{5}$") && failures < PAIR_CODE_MAX_FAILURES) {
            if (createdAt <= 0L) {
                sp.edit().putLong("hub_pair_code_created_at", nowMs).apply();
                return cur;
            }
            if (nowMs >= createdAt && (nowMs - createdAt) < PAIR_CODE_TTL_MS) {
                return cur;
            }
        }
        return regenerateHubPairCode(ctx, nowMs);
    }

    public static synchronized long getHubPairCodeRemainingMs(Context ctx) {
        return getHubPairCodeRemainingMs(ctx, System.currentTimeMillis());
    }

    static synchronized long getHubPairCodeRemainingMs(Context ctx, long nowMs) {
        if (ctx == null) return 0L;
        SharedPreferences sp = prefs(ctx);
        String cur = sp.getString("hub_pair_code", "").trim();
        if (!cur.matches("^[1-9]\\d{5}$")) return 0L;
        long createdAt = sp.getLong("hub_pair_code_created_at", 0L);
        if (createdAt <= 0L) return PAIR_CODE_TTL_MS;
        long elapsed = Math.max(0L, nowMs - createdAt);
        return Math.max(0L, PAIR_CODE_TTL_MS - elapsed);
    }

    public static synchronized int getHubPairCodeFailureCount(Context ctx) {
        if (ctx == null) return 0;
        return prefs(ctx).getInt("hub_pair_code_failures", 0);
    }

    public static synchronized PairCodeVerifyResult verifyCompanionPairCode(Context ctx, String submittedCode) {
        return verifyCompanionPairCode(ctx, submittedCode, System.currentTimeMillis());
    }

    static synchronized PairCodeVerifyResult verifyCompanionPairCode(
            Context ctx, String submittedCode, long nowMs) {
        if (ctx == null) {
            return new PairCodeVerifyResult(false, false, false, 0, "missing_context");
        }
        SharedPreferences sp = prefs(ctx);
        String cur = sp.getString("hub_pair_code", "").trim();
        long createdAt = sp.getLong("hub_pair_code_created_at", 0L);
        int failures = sp.getInt("hub_pair_code_failures", 0);
        if (!cur.matches("^[1-9]\\d{5}$")) {
            regenerateHubPairCode(ctx, nowMs);
            return new PairCodeVerifyResult(false, false, true, PAIR_CODE_MAX_FAILURES, "invalid_pairing_code");
        }
        if (createdAt <= 0L) {
            createdAt = nowMs;
            sp.edit().putLong("hub_pair_code_created_at", createdAt).apply();
        }
        if (nowMs - createdAt >= PAIR_CODE_TTL_MS) {
            regenerateHubPairCode(ctx, nowMs);
            return new PairCodeVerifyResult(false, true, true, PAIR_CODE_MAX_FAILURES, "pairing_code_expired");
        }
        String sub = submittedCode != null ? submittedCode.trim() : "";
        if (!sub.isEmpty() && MobileCompanionServer.constantTimeEquals(cur, sub)) {
            sp.edit().putInt("hub_pair_code_failures", 0).apply();
            return new PairCodeVerifyResult(true, false, false, PAIR_CODE_MAX_FAILURES, "");
        }
        int nextFailures = failures + 1;
        if (nextFailures >= PAIR_CODE_MAX_FAILURES) {
            regenerateHubPairCode(ctx, nowMs);
            return new PairCodeVerifyResult(false, false, true, 0, "pairing_code_rotated_too_many_attempts");
        }
        sp.edit().putInt("hub_pair_code_failures", nextFailures).apply();
        return new PairCodeVerifyResult(
                false, false, false, PAIR_CODE_MAX_FAILURES - nextFailures, "invalid_pairing_code");
    }

    public static String getPreferredModel(Context ctx) {
        if (ctx == null) return ModelProfileManager.DEFAULT_GEMINI_MODEL;
        SharedPreferences sp = prefs(ctx);
        String raw = sp.getString("preferred_model", ModelProfileManager.DEFAULT_GEMINI_MODEL).trim();
        String migrated = ModelProfileManager.normalizeRealModelOrDefault(raw);
        if (!migrated.equals(raw)) {
            sp.edit().putString("preferred_model", migrated).apply();
        }
        return migrated;
    }

    public static synchronized String regenerateHubPairCode(Context ctx) {
        return regenerateHubPairCode(ctx, System.currentTimeMillis());
    }

    static synchronized String regenerateHubPairCode(Context ctx, long nowMs) {
        if (ctx == null) return "000000";
        SharedPreferences sp = prefs(ctx);
        String prev = sp.getString("hub_pair_code", "").trim();
        String code = String.valueOf(100000 + PAIR_RNG.nextInt(900000));
        if (code.equals(prev)) {
            code = String.valueOf(100000 + ((Integer.parseInt(code) - 100000 + 137) % 900000));
        }
        sp.edit()
                .putString("hub_pair_code", code)
                .putLong("hub_pair_code_created_at", nowMs)
                .putInt("hub_pair_code_failures", 0)
                .apply();
        return code;
    }

    public static String applyConfigPatch(Context ctx, JSONObject patch) {
        if (patch == null) return "未提供配置补丁";
        if (patch.has("profile")) {
            applyProfile(ctx, patch.optString("profile", PROFILE_SILENT));
        }
        SharedPreferences.Editor ed = prefs(ctx).edit();
        if (patch.has("tts_mode")) ed.putString("tts_mode", patch.optString("tts_mode", TTS_OFF).toUpperCase());
        if (patch.has("continuous_voice_mode")) {
            ed.putBoolean("continuous_voice_mode", patch.optBoolean("continuous_voice_mode", false));
        }
        if (patch.has("developer_mode_enabled")) {
            ed.putBoolean("developer_mode_enabled", patch.optBoolean("developer_mode_enabled", false));
        }
        if (patch.has("haptic_enabled")) ed.putBoolean("haptic_enabled", patch.optBoolean("haptic_enabled", true));
        if (patch.has("target_halo_enabled")) ed.putBoolean("target_halo_enabled", patch.optBoolean("target_halo_enabled", true));
        if (patch.has("hud_default_level")) ed.putString("hud_default_level", patch.optString("hud_default_level", "L0").toUpperCase());
        if (patch.has("hud_alpha")) ed.putFloat("hud_alpha", (float) patch.optDouble("hud_alpha", 0.92));
        if (patch.has("thinking_policy")) ed.putString("thinking_policy", patch.optString("thinking_policy", "AUTO").toUpperCase());
        if (patch.has("agent_max_steps")) {
            int rawSteps = patch.optInt("agent_max_steps", DEFAULT_AGENT_MAX_STEPS);
            ed.putInt("agent_max_steps", Math.max(MIN_AGENT_MAX_STEPS, Math.min(MAX_AGENT_MAX_STEPS, rawSteps)));
        }
        if (patch.has("exo_route_mode")) {
            ed.putString("exo_route_mode", normalizeExoRouteMode(patch.optString("exo_route_mode", "auto")));
        }
        if (patch.has("exo_preferred_tier") || patch.has("exo_tier")) {
            String rawTier = patch.has("exo_preferred_tier")
                    ? patch.optString("exo_preferred_tier", "auto")
                    : patch.optString("exo_tier", "auto");
            String cleanTier = normalizeExoPreferredTier(rawTier);
            ed.putString("exo_preferred_tier", cleanTier);
            ed.putString("exo_tier", cleanTier);
        }
        if (patch.has("exo_context_mode")) {
            ed.putString("exo_context_mode", normalizeExoContextMode(patch.optString("exo_context_mode", "life")));
        }
        if (patch.has("api_protocol")) ed.putString("api_protocol", patch.optString("api_protocol", "AUTO").toUpperCase());
        if (patch.has("auto_stealth_guard_enabled")) {
            ed.putBoolean("auto_stealth_guard_enabled", patch.optBoolean("auto_stealth_guard_enabled", false));
        }
        if (patch.has("auto_stealth_games_enabled")) {
            ed.putBoolean("auto_stealth_games_enabled", patch.optBoolean("auto_stealth_games_enabled", true));
        }
        if (patch.has("privacy_blacklist")) {
            Object rawBl = patch.opt("privacy_blacklist");
            if (rawBl instanceof JSONArray) {
                JSONArray arr = (JSONArray) rawBl;
                Set<String> set = new LinkedHashSet<>();
                for (int i = 0; i < arr.length(); i++) {
                    String s = arr.optString(i, "").trim();
                    if (!s.isEmpty()) set.add(s);
                }
                ed.putString("privacy_blacklist", serializePrivacyBlacklist(set));
            } else {
                ed.putString("privacy_blacklist", patch.optString("privacy_blacklist", ""));
            }
        }
        if (patch.has("hub_url")) {
            String patchHub = patch.optString("hub_url", "").trim();
            if (!patchHub.isEmpty() && isUsbLoopbackUrl(patchHub)) {
                setEphemeralUsbHubUrl(patchHub);
            } else {
                ed.putString("hub_url", patchHub);
            }
        }
        if (patch.has("hub_workspace")) {
            String dn = prefs(ctx).getString("hub_desktop_name", "").trim();
            ed.putString("hub_workspace", sanitizeHubWorkspace(patch.optString("hub_workspace"), dn));
        }

        JSONObject partsObj = patch.optJSONObject("parts");
        if (partsObj != null) {
            Iterator<String> it = partsObj.keys();
            while (it.hasNext()) {
                String k = it.next();
                ed.putBoolean("part_" + k, partsObj.optBoolean(k, true));
            }
        }
        ed.apply();
        return exportSanitizedJson(ctx).toString();
    }

    /**
     * 导出脱敏配置（严禁导出 api_key 与 hub_token 等凭证）
     */
    public static JSONObject exportSanitizedJson(Context ctx) {
        SharedPreferences sp = prefs(ctx);
        JSONObject out = new JSONObject();
        try {
            out.put("schema", "shellmind-config-v2");
            out.put("active_profile", getProfile(ctx));
            out.put("tts_mode", getTtsMode(ctx));
            out.put("continuous_voice_mode", isContinuousVoiceMode(ctx));
            out.put("developer_mode_enabled", isDeveloperModeEnabled(ctx));
            out.put("haptic_enabled", isHapticEnabled(ctx));
            out.put("target_halo_enabled", isTargetHaloEnabled(ctx));
            out.put("hud_default_level", getHudDefaultLevel(ctx));
            out.put("hud_alpha", Math.round(getHudAlpha(ctx) * 100.0) / 100.0);
            out.put("thinking_policy", getThinkingPolicy(ctx));
            out.put("exo_route_mode", getExoRouteMode(ctx));
            out.put("exo_preferred_tier", getExoPreferredTier(ctx));
            out.put("exo_tier", getExoPreferredTier(ctx));
            out.put("exo_context_mode", getExoContextMode(ctx));
            out.put("api_protocol", getApiProtocol(ctx));
            out.put("base_url", sp.getString("base_url", "https://generativelanguage.googleapis.com/v1beta"));
            out.put("privacy_blacklist", getPrivacyBlacklist(ctx));
            out.put("auto_stealth_guard_enabled", isAutoStealthEnabled(ctx));
            out.put("auto_stealth_games_enabled", isAutoStealthGamesEnabled(ctx));
            out.put("hub_url", getHubUrl(ctx));
            out.put("hub_workspace", getHubWorkspace(ctx));
            out.put("theme", ThemeManager.load(ctx).toJson());

            JSONObject parts = new JSONObject();
            for (String[] p : PARTS) {
                parts.put(p[0], isPartEnabled(ctx, p[0]));
            }
            out.put("parts", parts);
            out.put("redacted_secrets", new JSONArray().put("api_key").put("hub_token"));
        } catch (Exception ignored) {}
        return out;
    }

    public static String getUpdateFeedUrl(Context ctx) {
        if (ctx == null) return DEFAULT_UPDATE_FEED_URL;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return DEFAULT_UPDATE_FEED_URL;
        String custom = sp.getString("update_feed_url", "").trim();
        return custom.isEmpty() ? DEFAULT_UPDATE_FEED_URL : custom;
    }

    public static void setUpdateFeedUrl(Context ctx, String url) {
        if (ctx == null) return;
        SharedPreferences sp = prefs(ctx);
        if (sp == null) return;
        String clean = url != null ? url.trim() : "";
        sp.edit().putString("update_feed_url", clean).apply();
    }

    public static void importSanitizedJson(Context ctx, JSONObject json) {
        if (json == null) return;
        applyConfigPatch(ctx, json);
        if (json.has("base_url")) {
            prefs(ctx).edit().putString("base_url", json.optString("base_url")).apply();
        }
        if (json.has("theme")) {
            ThemeManager.applyPatchAndSave(ctx, json.optJSONObject("theme"));
        }
    }
}
