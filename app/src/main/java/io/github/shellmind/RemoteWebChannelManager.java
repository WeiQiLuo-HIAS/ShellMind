package io.github.shellmind;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * BYOT 零服务器远程网页通道管理器 (RemoteWebChannelManager)：
 * 1. 纯 Java 实现，零第三方库依赖：使用 Android 原生 Intent 与标准公开 Extra 启动 Chrome Custom Tabs；
 * 2. 100% 开源中立、零商业网站与零商业浏览器包名硬编码：通过 PackageManager 动态发现支持 Custom Tabs 的本机浏览器；
 * 3. 绝不读取、截留或保存账号密码与 Cookie，认证 100% 交由本机正版浏览器完成；
 * 4. 严格四层传输路由优先级：USB > LAN > REMOTE_RELAY > REMOTE_CCT > LOCAL。
 */
public final class RemoteWebChannelManager {

    public static final String DEFAULT_LABEL = "远程通道";

    // 标准公开 Custom Tabs Action 与 Extra（零依赖直写，与 AndroidX Browser 规范字节一致）
    public static final String ACTION_CUSTOM_TABS_SERVICE =
            "android.support.customtabs.action.CustomTabsService";
    public static final String EXTRA_SESSION =
            "android.support.customtabs.extra.SESSION";
    public static final String EXTRA_TOOLBAR_COLOR =
            "android.support.customtabs.extra.TOOLBAR_COLOR";
    public static final String EXTRA_COLOR_SCHEME =
            "android.support.customtabs.extra.COLOR_SCHEME";
    public static final String EXTRA_TITLE_VISIBILITY =
            "android.support.customtabs.extra.TITLE_VISIBILITY";
    public static final String EXTRA_SHARE_MENU_ITEM =
            "android.support.customtabs.extra.SHARE_MENU_ITEM";

    public static final int TOOLBAR_COLOR_LIGHT = 0xFFFFFFFF;
    public static final int TOOLBAR_COLOR_DARK = 0xFF111215;
    public static final int COLOR_SCHEME_LIGHT = 1;
    public static final int COLOR_SCHEME_DARK = 2;
    public static final int TITLE_SHOW_PAGE_TITLE = 1;

    private static final String KEY_URL = "remote_web_channel_url";
    private static final String KEY_LABEL = "remote_web_channel_label";
    private static final String KEY_RELAY_ENABLED = "remote_web_channel_relay_enabled";
    private static final String KEY_PREFERRED_BROWSER = "remote_web_channel_browser_pkg";

    private static final Pattern URL_EXTRACT_PATTERN = Pattern.compile(
            "(?i)\\bhttps?://[A-Za-z0-9\\-._~:/?#@!$&'*+,;=%]+");

    public enum TransportMode {
        USB,
        LAN,
        REMOTE_RELAY,
        REMOTE_CCT,
        LOCAL
    }

    public static final class Config {
        public final String url;
        public final String label;
        public final boolean relayEnabled;
        public final String preferredBrowserPackage;

        public Config(String url, String label, boolean relayEnabled, String preferredBrowserPackage) {
            this.url = sanitizeAndValidateUrl(url);
            String cleanLabel = label != null ? MonoIcons.stripColorEmoji(label).trim() : "";
            this.label = cleanLabel.isEmpty() ? DEFAULT_LABEL : cleanLabel;
            this.relayEnabled = relayEnabled;
            String cleanPkg = preferredBrowserPackage != null ? preferredBrowserPackage.trim() : "";
            this.preferredBrowserPackage = PrivilegeExecutor.isValidPackageOrComponent(cleanPkg) ? cleanPkg : "";
        }

        public boolean hasValidUrl() {
            return !url.isEmpty();
        }

        public String effectiveLabel() {
            return label.isEmpty() ? DEFAULT_LABEL : label;
        }
    }

    public static final class BrowserInfo {
        public final String packageName;
        public final String label;
        public final boolean supportsCustomTabs;

        public BrowserInfo(String packageName, String label, boolean supportsCustomTabs) {
            this.packageName = packageName != null ? packageName.trim() : "";
            String cleanLabel = label != null ? label.trim() : "";
            this.label = cleanLabel.isEmpty() ? this.packageName : cleanLabel;
            this.supportsCustomTabs = supportsCustomTabs;
        }
    }

    public static final class TransportResolution {
        public final TransportMode mode;
        public final String pillText;
        public final boolean showPillBorder;
        public final String dotColorHex;

        public TransportResolution(
                TransportMode mode, String pillText, boolean showPillBorder, String dotColorHex) {
            this.mode = mode != null ? mode : TransportMode.LOCAL;
            this.pillText = pillText != null ? pillText : "随身助理";
            this.showPillBorder = showPillBorder;
            this.dotColorHex = dotColorHex != null ? dotColorHex : "";
        }
    }

    /**
     * 纯 Java 可测试的 Custom Tabs 意图规格对象，避免纯 JVM 单元测试受 android.jar Stub 影响。
     */
    public static final class CustomTabsIntentSpec {
        public final String action;
        public final String url;
        public final String targetPackage;
        public final boolean hasSessionExtra;
        public final int toolbarColor;
        public final int colorScheme;
        public final int titleVisibility;
        public final boolean shareMenuItem;

        public CustomTabsIntentSpec(
                String action,
                String url,
                String targetPackage,
                boolean hasSessionExtra,
                int toolbarColor,
                int colorScheme,
                int titleVisibility,
                boolean shareMenuItem
        ) {
            this.action = action;
            this.url = url;
            this.targetPackage = targetPackage != null ? targetPackage : "";
            this.hasSessionExtra = hasSessionExtra;
            this.toolbarColor = toolbarColor;
            this.colorScheme = colorScheme;
            this.titleVisibility = titleVisibility;
            this.shareMenuItem = shareMenuItem;
        }
    }

    private RemoteWebChannelManager() {}

    /**
     * 校验并规范化远程网页地址：
     * - 放行标准 https:// 网页地址；
     * - 仅允许本地回环/私网局域网 http://（127.0.0.1 / localhost / ::1 / 私有局域网 IP）用于本地调试测试；
     * - 严格拦截 javascript: / file: / content: / data: / intent: / 公网明文 http:// / 含换行或空串等地址。
     */
    public static String sanitizeAndValidateUrl(String rawUrl) {
        if (rawUrl == null) return "";
        String trimmed = rawUrl.trim();
        if (trimmed.isEmpty() || trimmed.length() > 2048) return "";
        for (int i = 0; i < trimmed.length(); i++) {
            char ch = trimmed.charAt(i);
            if (ch <= 0x20 || ch == 0x7F) {
                return "";
            }
        }
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if (lower.startsWith("javascript:")
                || lower.startsWith("file:")
                || lower.startsWith("content:")
                || lower.startsWith("data:")
                || lower.startsWith("intent:")
                || lower.startsWith("blob:")
                || lower.startsWith("about:")) {
            return "";
        }
        try {
            URI uri = URI.create(trimmed);
            String scheme = uri.getScheme();
            if (scheme == null) return "";
            String lowScheme = scheme.toLowerCase(Locale.ROOT);
            String host = uri.getHost();
            if (host == null || host.trim().isEmpty()) {
                return "";
            }
            String lowHost = host.trim().toLowerCase(Locale.ROOT);
            if (lowHost.startsWith("[") && lowHost.endsWith("]") && lowHost.length() > 2) {
                lowHost = lowHost.substring(1, lowHost.length() - 1);
            }
            if ("https".equals(lowScheme)) {
                return trimmed;
            }
            if ("http".equals(lowScheme) && isLocalLoopbackOrPrivateHost(lowHost)) {
                return trimmed;
            }
            return "";
        } catch (Throwable ignored) {
            return "";
        }
    }

    public static boolean isValidUrl(String rawUrl) {
        return !sanitizeAndValidateUrl(rawUrl).isEmpty();
    }

    static boolean isLocalLoopbackOrPrivateHost(String lowHost) {
        if (lowHost == null || lowHost.isEmpty()) return false;
        if ("localhost".equals(lowHost)
                || "127.0.0.1".equals(lowHost)
                || "::1".equals(lowHost)
                || lowHost.startsWith("127.")) {
            return true;
        }
        if (lowHost.startsWith("192.168.") || lowHost.startsWith("10.")) {
            return isValidIpv4(lowHost);
        }
        if (lowHost.startsWith("172.")) {
            String[] parts = lowHost.split("\\.");
            if (parts.length == 4 && isValidIpv4(lowHost)) {
                try {
                    int second = Integer.parseInt(parts[1]);
                    return second >= 16 && second <= 31;
                } catch (NumberFormatException ignored) {
                    return false;
                }
            }
        }
        return false;
    }

    private static boolean isValidIpv4(String host) {
        String[] parts = host.split("\\.");
        if (parts.length != 4) return false;
        for (String p : parts) {
            try {
                int v = Integer.parseInt(p);
                if (v < 0 || v > 255) return false;
            } catch (NumberFormatException e) {
                return false;
            }
        }
        return true;
    }

    /**
     * 从剪贴板文本中静默嗅探并提取第一条合法的远程通道地址（与 extractFirstValidUrlFromText 等价）。
     */
    public static String extractUrlFromClipboardText(String rawText) {
        return extractFirstValidUrlFromText(rawText);
    }

    /**
     * 从剪贴板或整段分享文本中提取第一条合法的远程通道地址。
     */
    public static String extractFirstValidUrlFromText(String rawText) {
        if (rawText == null || rawText.trim().isEmpty()) return "";
        String direct = sanitizeAndValidateUrl(rawText);
        if (!direct.isEmpty()) return direct;
        Matcher m = URL_EXTRACT_PATTERN.matcher(rawText);
        while (m.find()) {
            String candidate = m.group();
            while (!candidate.isEmpty()) {
                char last = candidate.charAt(candidate.length() - 1);
                if (last == '.' || last == ',' || last == ';' || last == '。' || last == '，' || last == '！' || last == '？') {
                    candidate = candidate.substring(0, candidate.length() - 1);
                } else {
                    break;
                }
            }
            String valid = sanitizeAndValidateUrl(candidate);
            if (!valid.isEmpty()) return valid;
        }
        return "";
    }

    public static Config loadConfig(Context ctx) {
        if (ctx == null) {
            return new Config("", DEFAULT_LABEL, false, "");
        }
        SharedPreferences sp = ConfigManager.prefs(ctx);
        if (sp == null) {
            return new Config("", DEFAULT_LABEL, false, "");
        }
        String url = sp.getString(KEY_URL, "");
        String label = sp.getString(KEY_LABEL, DEFAULT_LABEL);
        boolean relayEnabled = sp.getBoolean(KEY_RELAY_ENABLED, false);
        String browserPkg = sp.getString(KEY_PREFERRED_BROWSER, "");
        return new Config(url, label, relayEnabled, browserPkg);
    }

    public static Config saveConfig(
            Context ctx,
            String rawUrl,
            String label,
            boolean relayEnabled,
            String preferredBrowserPackage
    ) {
        Config cfg = new Config(rawUrl, label, relayEnabled, preferredBrowserPackage);
        if (ctx != null) {
            SharedPreferences sp = ConfigManager.prefs(ctx);
            if (sp != null) {
                sp.edit()
                        .putString(KEY_URL, cfg.url)
                        .putString(KEY_LABEL, cfg.label)
                        .putBoolean(KEY_RELAY_ENABLED, cfg.relayEnabled)
                        .putString(KEY_PREFERRED_BROWSER, cfg.preferredBrowserPackage)
                        .apply();
            }
        }
        return cfg;
    }

    public static void clearConfig(Context ctx) {
        if (ctx == null) return;
        SharedPreferences sp = ConfigManager.prefs(ctx);
        if (sp != null) {
            sp.edit()
                    .putString(KEY_URL, "")
                    .putString(KEY_LABEL, DEFAULT_LABEL)
                    .putBoolean(KEY_RELAY_ENABLED, false)
                    .putString(KEY_PREFERRED_BROWSER, "")
                    .apply();
        }
    }

    /**
     * 四层自动路由解析：USB > LAN > REMOTE_RELAY > REMOTE_CCT > LOCAL。
     */
    public static TransportResolution resolveActiveTransport(
            boolean usbOnline,
            boolean lanOnline,
            Config cfg,
            boolean bgDisplayReady
    ) {
        if (usbOnline) {
            return new TransportResolution(
                    TransportMode.USB, "已连上电脑 · 有线", true, ThemeManager.SEMANTIC_GREEN);
        }
        if (lanOnline) {
            return new TransportResolution(
                    TransportMode.LAN, "已连上电脑", true, ThemeManager.SEMANTIC_GREEN);
        }
        if (cfg != null && cfg.hasValidUrl()) {
            String lbl = cfg.effectiveLabel();
            if (cfg.relayEnabled && bgDisplayReady) {
                return new TransportResolution(
                        TransportMode.REMOTE_RELAY,
                        "远程中继 · " + lbl,
                        true,
                        ThemeManager.SEMANTIC_GREEN);
            }
            return new TransportResolution(
                    TransportMode.REMOTE_CCT,
                    "远程通道 · " + lbl,
                    true,
                    ThemeManager.SEMANTIC_AMBER);
        }
        return new TransportResolution(TransportMode.LOCAL, "随身助理", false, "");
    }

    /**
     * 通过系统 PackageManager 动态枚举本机支持 Custom Tabs 与 HTTPS 浏览的正版浏览器（零商业包名硬编码）。
     */
    public static List<BrowserInfo> queryCustomTabsBrowsers(Context ctx) {
        List<BrowserInfo> result = new ArrayList<>();
        if (ctx == null) return result;
        PackageManager pm = ctx.getPackageManager();
        if (pm == null) return result;

        String selfPkg = ctx.getPackageName() != null ? ctx.getPackageName() : "io.github.shellmind";
        Set<String> cctPackages = new LinkedHashSet<>();

        try {
            Intent serviceIntent = new Intent(ACTION_CUSTOM_TABS_SERVICE);
            List<ResolveInfo> services = pm.queryIntentServices(serviceIntent, 0);
            if (services != null) {
                for (ResolveInfo ri : services) {
                    if (ri == null || ri.serviceInfo == null || ri.serviceInfo.packageName == null) continue;
                    String pkg = ri.serviceInfo.packageName.trim();
                    if (!pkg.isEmpty() && !selfPkg.equals(pkg)) {
                        cctPackages.add(pkg);
                    }
                }
            }
        } catch (Throwable ignored) {}

        Map<String, BrowserInfo> byPkg = new LinkedHashMap<>();
        try {
            Intent viewIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org"));
            int flags = Build.VERSION.SDK_INT >= Build.VERSION_CODES.M ? PackageManager.MATCH_ALL : 0;
            List<ResolveInfo> activities;
            try {
                activities = pm.queryIntentActivities(viewIntent, flags);
            } catch (Throwable ignored) {
                activities = pm.queryIntentActivities(viewIntent, 0);
            }
            if (activities != null) {
                for (ResolveInfo ri : activities) {
                    if (ri == null || ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                    String pkg = ri.activityInfo.packageName.trim();
                    if (pkg.isEmpty() || selfPkg.equals(pkg) || byPkg.containsKey(pkg)) continue;
                    String label = "";
                    try {
                        CharSequence cs = ri.loadLabel(pm);
                        if (cs != null) label = cs.toString().trim();
                    } catch (Throwable ignored) {}
                    if (label.isEmpty() && ri.activityInfo.applicationInfo != null) {
                        try {
                            CharSequence acs = pm.getApplicationLabel(ri.activityInfo.applicationInfo);
                            if (acs != null) label = acs.toString().trim();
                        } catch (Throwable ignored) {}
                    }
                    byPkg.put(pkg, new BrowserInfo(pkg, label, cctPackages.contains(pkg)));
                }
            }
        } catch (Throwable ignored) {}

        // 兜底补充只通过 CustomTabsService 发现但未出现在 ACTION_VIEW 列表中的浏览器
        for (String pkg : cctPackages) {
            if (byPkg.containsKey(pkg)) continue;
            String label = pkg;
            try {
                CharSequence cs = pm.getApplicationLabel(pm.getApplicationInfo(pkg, 0));
                if (cs != null && !cs.toString().trim().isEmpty()) {
                    label = cs.toString().trim();
                }
            } catch (Throwable ignored) {}
            byPkg.put(pkg, new BrowserInfo(pkg, label, true));
        }

        result.addAll(byPkg.values());
        Collections.sort(result, new Comparator<BrowserInfo>() {
            @Override
            public int compare(BrowserInfo a, BrowserInfo b) {
                if (a.supportsCustomTabs != b.supportsCustomTabs) {
                    return a.supportsCustomTabs ? -1 : 1;
                }
                return a.label.compareToIgnoreCase(b.label);
            }
        });
        return result;
    }

    /**
     * 优选目标浏览器包名：优先用户指定且已安装的浏览器，其次系统默认且支持 Custom Tabs 的浏览器，
     * 再其次本机首个支持 Custom Tabs 的浏览器；均未发现时返回空串（交由系统默认选择）。
     */
    public static String selectBrowserPackage(Context ctx, String preferredPkg) {
        if (ctx == null) return "";
        List<BrowserInfo> browsers = queryCustomTabsBrowsers(ctx);
        String cleanPreferred = preferredPkg != null ? preferredPkg.trim() : "";

        if (!cleanPreferred.isEmpty()) {
            for (BrowserInfo info : browsers) {
                if (cleanPreferred.equals(info.packageName)) {
                    return info.packageName;
                }
            }
        }

        // 尝试读取系统默认 https 浏览器，若其支持 Custom Tabs 则优先使用
        try {
            PackageManager pm = ctx.getPackageManager();
            if (pm != null) {
                Intent viewIntent = new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.org"));
                ResolveInfo def = pm.resolveActivity(viewIntent, PackageManager.MATCH_DEFAULT_ONLY);
                if (def != null && def.activityInfo != null && def.activityInfo.packageName != null) {
                    String defPkg = def.activityInfo.packageName.trim();
                    for (BrowserInfo info : browsers) {
                        if (defPkg.equals(info.packageName) && info.supportsCustomTabs) {
                            return info.packageName;
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        for (BrowserInfo info : browsers) {
            if (info.supportsCustomTabs) {
                return info.packageName;
            }
        }
        return "";
    }

    /**
     * 构造纯 Java 可验证的 Custom Tabs 规格对象。
     */
    public static CustomTabsIntentSpec buildCustomTabsSpec(
            Context ctx, String url, boolean isDark, String preferredPkg) {
        String validUrl = sanitizeAndValidateUrl(url);
        if (validUrl.isEmpty()) return null;

        String targetPkg = "";
        if (ctx != null) {
            List<BrowserInfo> browsers = queryCustomTabsBrowsers(ctx);
            String cleanPref = preferredPkg != null ? preferredPkg.trim() : "";
            if (!cleanPref.isEmpty()) {
                for (BrowserInfo b : browsers) {
                    if (cleanPref.equals(b.packageName) && b.supportsCustomTabs) {
                        targetPkg = b.packageName;
                        break;
                    }
                }
            }
            if (targetPkg.isEmpty()) {
                targetPkg = selectBrowserPackage(ctx, "");
            }
        }

        return new CustomTabsIntentSpec(
                Intent.ACTION_VIEW,
                validUrl,
                targetPkg,
                true,
                isDark ? TOOLBAR_COLOR_DARK : TOOLBAR_COLOR_LIGHT,
                isDark ? COLOR_SCHEME_DARK : COLOR_SCHEME_LIGHT,
                TITLE_SHOW_PAGE_TITLE,
                true
        );
    }

    /**
     * 零第三方依赖构造标准 Chrome Custom Tabs Intent；非法地址返回 null。
     */
    public static Intent buildCustomTabsIntent(
            Context ctx, String url, boolean isDark, String preferredPkg) {
        CustomTabsIntentSpec spec = buildCustomTabsSpec(ctx, url, isDark, preferredPkg);
        if (spec == null) return null;

        Intent intent = new Intent(spec.action, Uri.parse(spec.url));
        Bundle extras = new Bundle();
        extras.putBinder(EXTRA_SESSION, null);
        intent.putExtras(extras);
        intent.putExtra(EXTRA_TOOLBAR_COLOR, spec.toolbarColor);
        intent.putExtra(EXTRA_COLOR_SCHEME, spec.colorScheme);
        intent.putExtra(EXTRA_TITLE_VISIBILITY, spec.titleVisibility);
        intent.putExtra(EXTRA_SHARE_MENU_ITEM, spec.shareMenuItem);
        if (!spec.targetPackage.isEmpty()) {
            intent.setPackage(spec.targetPackage);
        }
        return intent;
    }

    public static boolean openInCustomTab(Context ctx, String url, boolean isDark) {
        if (ctx == null) return false;
        Config cfg = loadConfig(ctx);
        return openInCustomTab(ctx, url, isDark, cfg.preferredBrowserPackage);
    }

    public static boolean openInCustomTab(
            Context ctx, String url, boolean isDark, String preferredPkg) {
        if (ctx == null) return false;
        Intent intent = buildCustomTabsIntent(ctx, url, isDark, preferredPkg);
        if (intent == null) return false;
        if (!(ctx instanceof Activity)) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        }
        try {
            ctx.startActivity(intent);
            return true;
        } catch (ActivityNotFoundException e) {
            // 若指定浏览器被停用或拒绝处理，优雅回退至系统默认浏览器
            try {
                intent.setPackage(null);
                ctx.startActivity(intent);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        } catch (Throwable ignored) {
            return false;
        }
    }
}
