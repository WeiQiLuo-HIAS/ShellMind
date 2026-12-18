package io.github.shellmind;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Display;
import android.view.accessibility.AccessibilityNodeInfo;
import android.view.accessibility.AccessibilityWindowInfo;

import org.json.JSONArray;
import org.json.JSONObject;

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
 * 手机隐身后台副屏总控引擎 (BgVirtualDisplayManager v3.2.0)：
 * 100% 零商业包名硬编码，支持自然应用名动态解析、本地配方库沉淀、开屏/弹窗自动清理、
 * 一步 bg_search、紧凑 pageDigest + JPEG 截图返回、0 节点自动视觉兜底、on-demand bg_catalog 与自描述 Manifest。
 */
public class BgVirtualDisplayManager {

    private static final String RECENT_APPS_PREF_KEY = "bg_recent_touched_apps";
    private static final int MAX_RECENT_APPS = 10;
    private static final List<JSONObject> recentTouchedAppsMemory = new ArrayList<>();

    private static final String PAYMENT_BLOCKED_MSG =
            "已拦截最终付款扣款点击（价格与页面信息可正常读取），如需付款请调用 handoff_human 交由机主本人确认";

    private static final Pattern DUMPSYS_RESUMED_PKG_PATTERN =
            Pattern.compile("\\bu\\d+\\s+([A-Za-z0-9._$]+)/");

    static PrivilegeExecutor.Mode resolveBgExecMode() {
        if (PrivilegeExecutor.isShizukuGranted()) {
            return PrivilegeExecutor.Mode.SHIZUKU;
        }
        return PrivilegeExecutor.detectBestMode();
    }

    private static boolean isShellInputSuccess(String r) {
        if (r == null) return false;
        return !r.contains("失败") && !r.contains("Error")
                && !r.contains("Exception") && !r.contains("SecurityException");
    }

    private static boolean pasteTextOnBgDisplayFallback(
            Context app, PrivilegeExecutor.Mode mode, int displayId, String text
    ) {
        if (app == null || text == null) return false;
        try {
            final ClipboardManager cm = (ClipboardManager) app.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm == null) return false;
            ClipData oldClip = null;
            try {
                if (cm.hasPrimaryClip()) oldClip = cm.getPrimaryClip();
            } catch (Throwable ignored) {}
            final ClipData snapshot = oldClip;
            cm.setPrimaryClip(ClipData.newPlainText("sm_bg_paste", text));
            String r = PrivilegeExecutor.execute(mode, "input -d " + displayId + " keyevent 279");
            new Handler(Looper.getMainLooper()).postDelayed(() -> {
                try {
                    if (snapshot != null) {
                        cm.setPrimaryClip(snapshot);
                    } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        cm.clearPrimaryClip();
                    }
                } catch (Throwable ignored) {}
            }, 300);
            return isShellInputSuccess(r);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int ensureBgDisplayWithAutoRevive(Context app, int w, int h, int dpi) {
        ensureSecondaryDisplayResizeability(app);
        int resolvedDisplayId = PrivilegeExecutor.isShizukuGranted()
                ? PrivilegeExecutor.ensureBgDisplay(w, h, dpi)
                : -1;
        if (resolvedDisplayId <= 0) {
            SelfAdbReviver.autoEnsureShizukuHub(app, false);
            if (PrivilegeExecutor.isShizukuGranted()) {
                PrivilegeExecutor.ensureUserServiceAsync();
                try { Thread.sleep(350); } catch (InterruptedException ignored) {}
            }
            resolvedDisplayId = PrivilegeExecutor.ensureBgDisplay(w, h, dpi);
        }
        return resolvedDisplayId;
    }

    private static int autoBootBgDisplayForOp(Context app, JSONObject safeArgs, String pkg) throws Exception {
        if (pkg == null || pkg.isEmpty() || !PrivilegeExecutor.isValidPackageOrComponent(pkg)) {
            return -1;
        }
        int w = safeArgs.optInt("width", 720);
        int h = safeArgs.optInt("height", 1600);
        int dpi = safeArgs.optInt("dpi", 320);
        int displayId = ensureBgDisplayWithAutoRevive(app, w, h, dpi);
        if (displayId <= 0) {
            return -1;
        }
        final PrivilegeExecutor.Mode mode = resolveBgExecMode();
        final JSONObject recipe = AppRecipeVault.getRecipe(app, pkg);
        final String uri = safeArgs.optString("uri", "").trim();
        if (PrivilegeSeedManager.hasWriteSecureSettings(app)) {
            PrivilegeSeedManager.withAccessibilityPulse(app, 2500, svc -> {
                String lOut = launchOnBgDisplay(app, mode, displayId, pkg, uri, svc);
                if (lOut != null && !lOut.contains("Error") && !lOut.contains("Exception")) {
                    waitAndAutoCleanBgPage(svc, displayId, pkg, recipe, mode, 700);
                }
                return null;
            });
        } else {
            launchOnBgDisplay(app, mode, displayId, pkg, uri, null);
        }
        return displayId;
    }

    private static void ensureSecondaryDisplayResizeability(Context app) {
        if (app == null) return;
        try {
            if (!"1".equals(Settings.Global.getString(app.getContentResolver(), "force_resizable_activities"))) {
                PrivilegeSeedManager.putGlobal(app, "force_resizable_activities", "1");
            }
            if (!"1".equals(Settings.Global.getString(app.getContentResolver(), "enable_freeform_support"))) {
                PrivilegeSeedManager.putGlobal(app, "enable_freeform_support", "1");
            }
        } catch (Throwable ignored) {
            PrivilegeSeedManager.putGlobal(app, "force_resizable_activities", "1");
            PrivilegeSeedManager.putGlobal(app, "enable_freeform_support", "1");
        }
    }

    static String parseForegroundPackageFromDumpsys(String dumpsysOut) {
        if (dumpsysOut == null || dumpsysOut.trim().isEmpty()) return "";
        String[] lines = dumpsysOut.split("\\r?\\n");
        String fallback = "";
        for (String line : lines) {
            if (line == null) continue;
            String trimmed = line.trim();
            Matcher m = DUMPSYS_RESUMED_PKG_PATTERN.matcher(trimmed);
            if (!m.find()) continue;
            String pkg = m.group(1);
            if (trimmed.contains("topResumedActivity")) {
                return pkg;
            }
            if (fallback.isEmpty()) {
                fallback = pkg;
            }
        }
        return fallback;
    }

    private static boolean hasActiveWindowOnDisplay(ShellMindAccessibilityService svc, int displayId, String pkg) {
        if (svc == null || displayId <= 0 || pkg == null || pkg.isEmpty()) return false;
        try {
            List<AccessibilityWindowInfo> windows = svc.getWindowsForDisplay(displayId);
            if (windows != null) {
                for (AccessibilityWindowInfo win : windows) {
                    if (win == null) continue;
                    AccessibilityNodeInfo root = win.getRoot();
                    if (root == null) continue;
                    CharSequence wp = root.getPackageName();
                    if (wp != null && pkg.equals(wp.toString())) {
                        return true;
                    }
                }
            }
            JSONObject quickSnap = svc.dumpDisplaySnapshotJson(displayId, pkg, 10);
            if (pkg.equals(quickSnap.optString("package", "")) && quickSnap.optInt("nodeCount", 0) > 0) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    private static boolean isPackageForegroundOnDisplay0(
            PrivilegeExecutor.Mode mode,
            ShellMindAccessibilityService svc,
            String pkg
    ) {
        if (pkg == null || pkg.isEmpty()) return false;
        if (svc != null) {
            try {
                List<AccessibilityWindowInfo> d0Windows = svc.getWindowsForDisplay(Display.DEFAULT_DISPLAY);
                if (d0Windows != null) {
                    for (AccessibilityWindowInfo win : d0Windows) {
                        if (win == null || win.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                        if (!win.isActive() && !win.isFocused()) continue;
                        AccessibilityNodeInfo root = win.getRoot();
                        if (root != null && root.getPackageName() != null
                                && pkg.equals(root.getPackageName().toString())) {
                            return true;
                        }
                    }
                }
                AccessibilityNodeInfo activeRoot = svc.getRootInActiveWindow();
                if (activeRoot != null && activeRoot.getPackageName() != null
                        && pkg.equals(activeRoot.getPackageName().toString())) {
                    return true;
                }
            } catch (Throwable ignored) {}
        }
        try {
            String dump = PrivilegeExecutor.execute(
                    mode, "dumpsys activity activities | grep -E \"mResumedActivity|topResumedActivity\"");
            String topPkg = parseForegroundPackageFromDumpsys(dump);
            if (pkg.equals(topPkg)) {
                return true;
            }
        } catch (Throwable ignored) {}
        return false;
    }

    static String firstNonEmptyArg(JSONObject obj, String... keys) {
        if (obj == null || keys == null) return "";
        for (String key : keys) {
            if (key == null) continue;
            String val = obj.optString(key, "").trim();
            if (!val.isEmpty()) return val;
        }
        return "";
    }

    static String normalizeOp(String rawOp) {
        if (rawOp == null) return "";
        String low = rawOp.trim().toLowerCase(Locale.ROOT);
        switch (low) {
            case "open":
            case "bg_open":
                return "bg_open";
            case "search":
            case "bg_search":
                return "bg_search";
            case "snapshot":
            case "bg_snapshot":
                return "bg_snapshot";
            case "act":
            case "act_batch":
            case "bg_action":
            case "bg_act_batch":
                return "bg_act_batch";
            case "recipe":
            case "bg_recipe":
                return "bg_recipe";
            case "handoff":
            case "handoff_human":
            case "bg_handoff_human":
                return "bg_handoff_human";
            case "catalog":
            case "bg_catalog":
                return "bg_catalog";
            case "scroll_collect":
            case "bg_scroll_collect":
                return "bg_scroll_collect";
            case "close":
            case "bg_close":
                return "bg_close";
            default:
                return low;
        }
    }

    static String normalizeAppLabel(String raw) {
        if (raw == null) return "";
        return raw.trim().toLowerCase(Locale.ROOT)
                .replaceAll("[\\s\\p{Punct}·•—–（）()【】\\[\\]]+", "");
    }

    private static boolean isPackageInstalledOnDevice(PackageManager pm, String rawPkg) {
        if (pm == null || rawPkg == null || rawPkg.trim().isEmpty()) return false;
        String basePkg = rawPkg.trim();
        int slashIdx = basePkg.indexOf('/');
        if (slashIdx > 0) basePkg = basePkg.substring(0, slashIdx);
        try {
            if (pm.getLaunchIntentForPackage(basePkg) != null) return true;
        } catch (Throwable ignored) {}
        try {
            return pm.getApplicationInfo(basePkg, 0) != null;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static String resolveLabelViaPackageManager(PackageManager pm, String trimmed) {
        if (pm == null || trimmed == null || trimmed.isEmpty()) return "";
        String normQuery = normalizeAppLabel(trimmed);
        String lowQuery = trimmed.toLowerCase(Locale.ROOT);
        List<Map.Entry<String, String>> candidates = new ArrayList<>();

        try {
            Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
            mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> resolved = pm.queryIntentActivities(mainIntent, 0);
            if (resolved != null) {
                for (ResolveInfo ri : resolved) {
                    if (ri == null || ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                    String pkg = ri.activityInfo.packageName.trim();
                    if (pkg.isEmpty()) continue;
                    CharSequence actLabelCs = ri.loadLabel(pm);
                    String actLabel = actLabelCs != null ? actLabelCs.toString().trim() : "";
                    if (!actLabel.isEmpty()) {
                        if (actLabel.equalsIgnoreCase(trimmed)) return pkg;
                        candidates.add(new java.util.AbstractMap.SimpleEntry<>(actLabel, pkg));
                    }
                    if (ri.activityInfo.applicationInfo != null) {
                        CharSequence appLabelCs = pm.getApplicationLabel(ri.activityInfo.applicationInfo);
                        String appLabel = appLabelCs != null ? appLabelCs.toString().trim() : "";
                        if (!appLabel.isEmpty() && !appLabel.equals(actLabel)) {
                            if (appLabel.equalsIgnoreCase(trimmed)) return pkg;
                            candidates.add(new java.util.AbstractMap.SimpleEntry<>(appLabel, pkg));
                        }
                    }
                }
            }
        } catch (Throwable ignored) {}

        if (!normQuery.isEmpty()) {
            for (Map.Entry<String, String> c : candidates) {
                if (normalizeAppLabel(c.getKey()).equals(normQuery)) {
                    return c.getValue();
                }
            }
        }
        for (Map.Entry<String, String> c : candidates) {
            String lbl = c.getKey();
            if (lbl.toLowerCase(Locale.ROOT).contains(lowQuery)
                    || (!normQuery.isEmpty() && normalizeAppLabel(lbl).contains(normQuery))) {
                return c.getValue();
            }
        }

        try {
            List<ApplicationInfo> apps = pm.getInstalledApplications(0);
            if (apps != null) {
                for (ApplicationInfo ai : apps) {
                    if (ai == null || ai.packageName == null) continue;
                    if (pm.getLaunchIntentForPackage(ai.packageName) == null) continue;
                    CharSequence labelCs = pm.getApplicationLabel(ai);
                    String label = labelCs != null ? labelCs.toString().trim() : "";
                    if (label.isEmpty()) continue;
                    if (label.equalsIgnoreCase(trimmed)
                            || (!normQuery.isEmpty() && normalizeAppLabel(label).equals(normQuery))
                            || label.toLowerCase(Locale.ROOT).contains(lowQuery)) {
                        return ai.packageName;
                    }
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    /**
     * 零硬编码动态解析应用名或包名：
     * 1. 若含 '.' 且为本机已安装包名，直接返回；
     * 2. 匹配用户本地 AppRecipeVault 沉淀配方（recipeId / displayName / aliases / packageName）；
     * 3. 匹配本机已安装应用标签（DeviceAssetCard + PackageManager 启动器精确/归一化/子串匹配）。
     */
    public static String resolvePackageOrAppName(Context app, String rawAppOrPkg) {
        if (rawAppOrPkg == null) return "";
        String trimmed = rawAppOrPkg.trim();
        if (trimmed.isEmpty() || app == null) return "";
        PackageManager pm = app.getPackageManager();

        if (trimmed.contains(".") && pm != null && isPackageInstalledOnDevice(pm, trimmed)) {
            return trimmed;
        }

        try {
            JSONArray recipes = AppRecipeVault.listRecipesFull(app);
            for (int i = 0; i < recipes.length(); i++) {
                JSONObject r = recipes.optJSONObject(i);
                if (r == null) continue;
                if (AppRecipeVault.matchesRecipeIdentifier(r, trimmed)) {
                    String rPkg = r.optString("pkg", "").trim();
                    if (!rPkg.isEmpty() && (pm == null || isPackageInstalledOnDevice(pm, rPkg))) {
                        return rPkg;
                    }
                }
            }
        } catch (Throwable ignored) {}

        if (pm == null) return "";

        Map<String, String> installed = DeviceAssetCard.getInstalledAppMap(app);
        for (Map.Entry<String, String> e : installed.entrySet()) {
            if (e.getKey() != null && e.getKey().equalsIgnoreCase(trimmed)) {
                String p = e.getValue();
                if (p != null && isPackageInstalledOnDevice(pm, p)) {
                    return p;
                }
            }
        }

        String normQuery = normalizeAppLabel(trimmed);
        if (!normQuery.isEmpty()) {
            for (Map.Entry<String, String> e : installed.entrySet()) {
                if (e.getKey() != null && normalizeAppLabel(e.getKey()).equals(normQuery)) {
                    String p = e.getValue();
                    if (p != null && isPackageInstalledOnDevice(pm, p)) {
                        return p;
                    }
                }
            }
        }

        String pmResolved = resolveLabelViaPackageManager(pm, trimmed);
        if (!pmResolved.isEmpty()) {
            return pmResolved;
        }

        Map.Entry<String, String> subHit = FastNluEngine.resolveAppMatch(installed, trimmed);
        if (subHit != null && subHit.getValue() != null
                && isPackageInstalledOnDevice(pm, subHit.getValue())) {
            return subHit.getValue();
        }
        return "";
    }

    private static boolean shouldSkipRecentApp(String pkg) {
        if (pkg == null || pkg.isEmpty()) return true;
        return "io.github.shellmind".equals(pkg)
                || "com.android.settings".equals(pkg)
                || "com.android.systemui".equals(pkg)
                || "com.android.permissioncontroller".equals(pkg)
                || "com.google.android.permissioncontroller".equals(pkg)
                || "com.android.packageinstaller".equals(pkg);
    }

    private static String resolveDisplayLabelForPkg(Context ctx, String pkg, String fallbackLabel) {
        String clean = fallbackLabel != null ? fallbackLabel.trim() : "";
        if (!clean.isEmpty() && !clean.equals(pkg)) return clean;
        if (ctx != null && pkg != null && !pkg.isEmpty()) {
            try {
                PackageManager pm = ctx.getPackageManager();
                if (pm != null) {
                    ApplicationInfo ai = pm.getApplicationInfo(pkg, 0);
                    CharSequence cs = pm.getApplicationLabel(ai);
                    if (cs != null && !cs.toString().trim().isEmpty()) {
                        return cs.toString().trim();
                    }
                }
            } catch (Throwable ignored) {}
        }
        return pkg != null ? pkg : "";
    }

    private static List<JSONObject> loadRecentAppsLocked(Context ctx) {
        if (!recentTouchedAppsMemory.isEmpty() || ctx == null) {
            return recentTouchedAppsMemory;
        }
        try {
            SharedPreferences sp = ConfigManager.prefs(ctx);
            String raw = sp.getString(RECENT_APPS_PREF_KEY, "");
            if (raw != null && !raw.trim().isEmpty()) {
                JSONArray arr = new JSONArray(raw);
                for (int i = 0; i < arr.length() && recentTouchedAppsMemory.size() < MAX_RECENT_APPS; i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    String p = item.optString("packageName", "").trim();
                    String l = item.optString("app", p).trim();
                    if (!p.isEmpty() && !shouldSkipRecentApp(p)) {
                        recentTouchedAppsMemory.add(new JSONObject().put("app", l).put("packageName", p));
                    }
                }
            }
        } catch (Throwable ignored) {}
        return recentTouchedAppsMemory;
    }

    public static synchronized void recordRecentTouchedApp(Context ctx, String pkg, String label) {
        if (pkg == null) return;
        String cleanPkg = pkg.trim();
        int slashIdx = cleanPkg.indexOf('/');
        if (slashIdx > 0) cleanPkg = cleanPkg.substring(0, slashIdx);
        if (cleanPkg.isEmpty() || !cleanPkg.contains(".")
                || !PrivilegeExecutor.isValidPackageOrComponent(cleanPkg)
                || shouldSkipRecentApp(cleanPkg)) {
            return;
        }
        String finalLabel = resolveDisplayLabelForPkg(ctx, cleanPkg, label);
        List<JSONObject> list = loadRecentAppsLocked(ctx);
        for (int i = list.size() - 1; i >= 0; i--) {
            if (cleanPkg.equals(list.get(i).optString("packageName"))) {
                list.remove(i);
            }
        }
        try {
            list.add(0, new JSONObject().put("app", finalLabel).put("packageName", cleanPkg));
            while (list.size() > MAX_RECENT_APPS) {
                list.remove(list.size() - 1);
            }
            if (ctx != null) {
                JSONArray persisted = new JSONArray();
                for (JSONObject o : list) persisted.put(o);
                ConfigManager.prefs(ctx).edit().putString(RECENT_APPS_PREF_KEY, persisted.toString()).apply();
            }
        } catch (Throwable ignored) {}
    }

    public static synchronized JSONArray getRecentTouchedApps(Context ctx) {
        JSONArray out = new JSONArray();
        List<JSONObject> list = loadRecentAppsLocked(ctx);
        for (JSONObject o : list) {
            out.put(o);
        }
        return out;
    }

    static boolean shouldIncludeBgScreenshot(JSONObject safeArgs) {
        if (safeArgs == null) return true;
        if (safeArgs.optBoolean("registerPreview", false)
                || safeArgs.optBoolean("upload_to_exo", false)
                || safeArgs.optBoolean("uploadToExo", false)) {
            return true;
        }
        String[] keys = {"screenshot", "includeImage", "include_image", "includeScreenshot", "include_screenshot"};
        for (String k : keys) {
            if (safeArgs.has(k) && !safeArgs.optBoolean(k, true)) {
                return false;
            }
        }
        return true;
    }

    private static JSONArray collectInstalledLaunchableApps(Context app, String query, int limit) {
        JSONArray out = new JSONArray();
        if (app == null) return out;
        PackageManager pm = app.getPackageManager();
        if (pm == null) return out;

        Map<String, String> pkgToLabel = new LinkedHashMap<>();
        try {
            Intent mainIntent = new Intent(Intent.ACTION_MAIN, null);
            mainIntent.addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(mainIntent, 0);
            if (list != null) {
                for (ResolveInfo ri : list) {
                    if (ri == null || ri.activityInfo == null || ri.activityInfo.packageName == null) continue;
                    String pkg = ri.activityInfo.packageName.trim();
                    if (pkg.isEmpty() || pkgToLabel.containsKey(pkg)) continue;
                    CharSequence cs = ri.loadLabel(pm);
                    String lbl = cs != null ? cs.toString().trim() : "";
                    if (lbl.isEmpty() && ri.activityInfo.applicationInfo != null) {
                        CharSequence acs = pm.getApplicationLabel(ri.activityInfo.applicationInfo);
                        lbl = acs != null ? acs.toString().trim() : "";
                    }
                    if (lbl.isEmpty()) lbl = pkg;
                    pkgToLabel.put(pkg, lbl);
                }
            }
        } catch (Throwable ignored) {}

        Map<String, String> assetApps = DeviceAssetCard.getInstalledAppMap(app);
        for (Map.Entry<String, String> e : assetApps.entrySet()) {
            String lbl = e.getKey() != null ? e.getKey().trim() : "";
            String pkg = e.getValue() != null ? e.getValue().trim() : "";
            if (!pkg.isEmpty() && !pkgToLabel.containsKey(pkg)) {
                pkgToLabel.put(pkg, lbl.isEmpty() ? pkg : lbl);
            }
        }

        List<Map.Entry<String, String>> entries = new ArrayList<>(pkgToLabel.entrySet());
        entries.sort(Comparator.comparing(e -> e.getValue().toLowerCase(Locale.ROOT)));
        String lowQ = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        int clampedLimit = Math.max(1, Math.min(200, limit <= 0 ? 50 : limit));
        for (Map.Entry<String, String> e : entries) {
            if (out.length() >= clampedLimit) break;
            if (!lowQ.isEmpty()
                    && !e.getValue().toLowerCase(Locale.ROOT).contains(lowQ)
                    && !e.getKey().toLowerCase(Locale.ROOT).contains(lowQ)) {
                continue;
            }
            try {
                out.put(new JSONObject()
                        .put("app", e.getValue())
                        .put("packageName", e.getKey()));
            } catch (Throwable ignored) {}
        }
        return out;
    }

    private static JSONArray filterRecipesSummary(Context app, String query) {
        JSONArray all = AppRecipeVault.listRecipesSummary(app);
        String lowQ = query != null ? query.trim().toLowerCase(Locale.ROOT) : "";
        if (lowQ.isEmpty()) return all;
        JSONArray filtered = new JSONArray();
        for (int i = 0; i < all.length(); i++) {
            JSONObject r = all.optJSONObject(i);
            if (r == null) continue;
            if (r.optString("displayName", "").toLowerCase(Locale.ROOT).contains(lowQ)
                    || r.optString("appName", "").toLowerCase(Locale.ROOT).contains(lowQ)
                    || r.optString("packageName", "").toLowerCase(Locale.ROOT).contains(lowQ)
                    || r.optString("id", "").toLowerCase(Locale.ROOT).contains(lowQ)) {
                filtered.put(r);
            }
        }
        return filtered;
    }

    private static JSONObject opDesc(String summary, String... params) {
        JSONObject o = new JSONObject();
        try {
            o.put("summary", summary);
            o.put("description", summary);
            JSONArray pArr = new JSONArray();
            for (String p : params) pArr.put(p);
            o.put("params", pArr);
        } catch (Throwable ignored) {}
        return o;
    }

    private static JSONObject opArrayItem(String mcpName, String bgOp, String summary, String... params) {
        JSONObject o = opDesc(summary, params);
        try {
            o.put("name", mcpName);
            o.put("bgOp", bgOp);
        } catch (Throwable ignored) {}
        return o;
    }

    /**
     * 构建 100% 零硬编码的自描述伴侣 Manifest（供 MCP / /companion/manifest / 远程 poll 使用）。
     */
    public static JSONObject buildCompanionManifest(Context ctx, int activeHttpPort, JSONArray companionUrls) {
        JSONObject manifest = new JSONObject();
        try {
            boolean vdReady = false;
            try {
                vdReady = PrivilegeExecutor.isShizukuGranted();
            } catch (Throwable ignored) {}

            manifest.put("name", "ShellMind");
            manifest.put("version", BuildConfig.VERSION_NAME);
            manifest.put("contractVersion", 2);
            manifest.put("port", activeHttpPort);
            manifest.put("mcpPath", "/mcp");
            manifest.put("skillPath", "/companion/skill.md");
            manifest.put("virtualDisplayReady", vdReady);
            manifest.put("localOcrReady", LocalOcrEngine.isAvailable(ctx));
            manifest.put("localOcrEngine", LocalOcrEngine.getActiveEngineName());
            manifest.put("companionUrls", companionUrls != null ? companionUrls : new JSONArray());
            manifest.put("summary",
                    "ShellMind exposes an isolated offscreen Android virtual display that keeps Display 0 untouched. "
                            + "Pass any natural app display name directly to bg_search(app, query) or bg_open(app) with automatic splash-popup dismissal. "
                            + "Context hygiene: run a single quick check directly, or delegate multi-step UI navigation to an isolated lightweight subagent/worker if supported and return only compact summaries/screenshots. "
                            + "bg_handoff_human pauses safely on login/CAPTCHA, and final payment confirm buttons are physically guarded.");

            JSONArray compactRecipes = new JSONArray();
            if (ctx != null) {
                JSONArray fullSummary = AppRecipeVault.listRecipesSummary(ctx);
                for (int i = 0; i < fullSummary.length(); i++) {
                    JSONObject r = fullSummary.optJSONObject(i);
                    if (r == null) continue;
                    compactRecipes.put(new JSONObject()
                            .put("id", r.optString("id", r.optString("recipeId", "")))
                            .put("displayName", r.optString("displayName", r.optString("appName", "")))
                            .put("packageName", r.optString("packageName", r.optString("pkg", ""))));
                }
            }
            manifest.put("savedRecipes", compactRecipes);
            manifest.put("recentApps", getRecentTouchedApps(ctx));

            String searchDesc = "Launch an app by natural display name on the offscreen display, dismiss splash popups, and search query.";
            String openDesc = "Open an app or deep-link URI on the offscreen virtual display.";
            String actDesc = "Execute batched UI steps (click_text, tap_xy, set_text, swipe, back, enter, wait) offscreen.";
            String snapDesc = "Capture the offscreen UI tree digest (with automatic offline local Chinese OCR fallback on sparse non-sensitive screens) and optional JPEG screenshot.";
            String recipeDesc = "List, get, save, or delete device-local app navigation recipes.";
            String handoffDesc = "Hand off login, verification, or manual confirmation safely to the phone user.";
            String catalogDesc = "On-demand lookup of saved recipes and installed launchable apps filtered by query.";
            String scrollCollectDesc = "Text-first structured collection across multiple offscreen scroll pages with automatic local offline Chinese OCR fallback on sparse non-sensitive screens, deduplication, and bottom detection (no screenshots by default).";
            String closeDesc = "Release the offscreen virtual display session.";

            JSONArray opsArr = new JSONArray();
            opsArr.put(opArrayItem("mobile_search", "bg_search", searchDesc,
                    "app", "query", "recipeId", "includeScreenshot", "registerPreview"));
            opsArr.put(opArrayItem("mobile_open", "bg_open", openDesc,
                    "app", "packageName", "recipeId", "uri", "includeScreenshot", "registerPreview"));
            opsArr.put(opArrayItem("mobile_act", "bg_act_batch", actDesc,
                    "steps", "app", "packageName", "includeScreenshot", "registerPreview"));
            opsArr.put(opArrayItem("mobile_snapshot", "bg_snapshot", snapDesc,
                    "includeImage", "includeScreenshot", "registerPreview", "previewLabel"));
            opsArr.put(opArrayItem("mobile_scroll_collect", "bg_scroll_collect", scrollCollectDesc,
                    "app", "packageName", "query", "maxPages", "direction", "stopKeywords", "includeScreenshot"));
            opsArr.put(opArrayItem("mobile_recipe", "bg_recipe", recipeDesc,
                    "action", "app", "packageName", "recipeId", "recipe"));
            opsArr.put(opArrayItem("mobile_handoff", "bg_handoff_human", handoffDesc,
                    "app", "packageName", "reason"));
            opsArr.put(opArrayItem("mobile_catalog", "bg_catalog", catalogDesc,
                    "query", "limit"));
            opsArr.put(opArrayItem("mobile_close", "bg_close", closeDesc));
            manifest.put("ops", opsArr);

            JSONObject opsMap = new JSONObject();
            opsMap.put("bg_search", opDesc(searchDesc,
                    "app", "query", "recipeId", "includeScreenshot", "registerPreview"));
            opsMap.put("bg_open", opDesc(openDesc,
                    "app", "packageName", "recipeId", "uri", "includeScreenshot", "registerPreview"));
            opsMap.put("bg_act_batch", opDesc(actDesc,
                    "steps", "app", "packageName", "includeScreenshot", "registerPreview"));
            opsMap.put("bg_snapshot", opDesc(snapDesc,
                    "includeImage", "includeScreenshot", "registerPreview", "previewLabel"));
            opsMap.put("bg_scroll_collect", opDesc(scrollCollectDesc,
                    "app", "packageName", "query", "maxPages", "direction", "stopKeywords", "includeScreenshot"));
            opsMap.put("bg_recipe", opDesc(recipeDesc,
                    "action", "app", "packageName", "recipeId", "recipe"));
            opsMap.put("bg_handoff_human", opDesc(handoffDesc,
                    "app", "packageName", "reason"));
            opsMap.put("bg_catalog", opDesc(catalogDesc,
                    "query", "limit"));
            opsMap.put("bg_close", opDesc(closeDesc));
            manifest.put("opsMap", opsMap);
        } catch (Throwable ignored) {}
        return manifest;
    }

    /**
     * 从全量快照节点构建紧凑去重的页面摘要（最多约 45 条有意义的文本/交互项及坐标）。
     */
    static JSONArray buildCompactPageDigest(JSONObject snap) {
        JSONArray digest = new JSONArray();
        if (snap == null) return digest;
        JSONArray nodes = snap.optJSONArray("nodes");
        if (nodes == null || nodes.length() == 0) return digest;

        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < nodes.length() && digest.length() < 45; i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            String text = n.optString("text", "").trim();
            String desc = n.optString("desc", "").trim();
            String id = n.optString("id", "").trim();
            boolean click = n.optBoolean("click", false);
            boolean edit = n.optBoolean("edit", false);
            int cx = n.optInt("cx", -1);
            int cy = n.optInt("cy", -1);

            String label = !text.isEmpty() ? text : desc;
            if (label.isEmpty() && edit) {
                label = !id.isEmpty() ? ("输入框(" + id + ")") : "输入框";
            } else if (!text.isEmpty() && !desc.isEmpty() && !desc.equals(text) && desc.length() <= 24) {
                label = text + "/" + desc;
            }
            if (label.isEmpty()) continue;

            String dedupKey = label + "|" + click + "|" + edit;
            if (!seen.add(dedupKey)) continue;

            StringBuilder sb = new StringBuilder(label);
            if (edit) sb.append(" [输入]");
            else if (click) sb.append(" [可点]");
            if (cx >= 0 && cy >= 0) {
                sb.append(" [").append(cx).append(",").append(cy).append("]");
            }
            digest.put(sb.toString());
        }
        return digest;
    }

    private static JSONArray buildConciseNodes(JSONObject snap, int maxCount) {
        JSONArray out = new JSONArray();
        if (snap == null) return out;
        JSONArray nodes = snap.optJSONArray("nodes");
        if (nodes == null) return out;
        int limit = Math.min(maxCount, nodes.length());
        for (int i = 0; i < limit; i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            try {
                JSONObject c = new JSONObject();
                String text = n.optString("text", "").trim();
                String desc = n.optString("desc", "").trim();
                String id = n.optString("id", "").trim();
                if (!text.isEmpty()) c.put("text", text);
                if (!desc.isEmpty()) c.put("desc", desc);
                if (!id.isEmpty()) c.put("id", id);
                if (n.optBoolean("click", false)) c.put("click", true);
                if (n.optBoolean("edit", false)) c.put("edit", true);
                c.put("cx", n.optInt("cx", -1));
                c.put("cy", n.optInt("cy", -1));
                out.put(c);
            } catch (Throwable ignored) {}
        }
        return out;
    }

    static int countReadableTextLabels(JSONObject snap) {
        if (snap == null) return 0;
        JSONArray nodes = snap.optJSONArray("nodes");
        if (nodes == null || nodes.length() == 0) return 0;
        int count = 0;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            String text = n.optString("text", "").trim();
            String desc = n.optString("desc", "").trim();
            if (!text.isEmpty() || !desc.isEmpty()) {
                count++;
            }
        }
        return count;
    }

    static boolean needsVisionFallback(JSONObject snap) {
        if (snap == null) return true;
        String guardState = snap.optString("guardState", "normal");
        if ("payment_blocked".equals(guardState)) return false;
        int nodeCount = snap.optInt("nodeCount", 0);
        if (nodeCount <= 0) return true;
        return countReadableTextLabels(snap) == 0;
    }

    static void applyVisionFallback(JSONObject target, JSONObject snap, String capturedB64) {
        if (target == null || !needsVisionFallback(snap)) return;
        try {
            target.put("visionFallback", true);
            target.put("visionHint", "当前界面无可读取文字节点，已自动附带副屏截图，请直接看图按坐标操作。");
            if (capturedB64 != null && !capturedB64.trim().isEmpty()) {
                String clean = capturedB64.trim();
                target.put("imageJpegB64", clean);
                target.put("screenshotJpegB64", clean);
                target.put("jpegBase64", clean);
            }
        } catch (Throwable ignored) {}
    }

    static boolean isExplicitScreenshotRequested(JSONObject safeArgs) {
        if (safeArgs == null) return false;
        return safeArgs.optBoolean("includeScreenshot", false)
                || safeArgs.optBoolean("include_screenshot", false)
                || safeArgs.optBoolean("includeImage", false)
                || safeArgs.optBoolean("include_image", false)
                || safeArgs.optBoolean("registerPreview", false)
                || safeArgs.optBoolean("screenshot", false)
                || safeArgs.optBoolean("upload_to_exo", false)
                || safeArgs.optBoolean("uploadToExo", false);
    }

    static void applyScreenshotOrVisionFallback(
            JSONObject target, JSONObject snap, JSONObject safeArgs, String capturedB64) {
        if (target == null) return;
        String guardState = snap != null
                ? snap.optString("guardState", target.optString("guardState", "normal"))
                : target.optString("guardState", "normal");
        if ("payment_blocked".equals(guardState)) return;

        if (needsVisionFallback(snap)) {
            applyVisionFallback(target, snap, capturedB64);
            return;
        }
        if (isExplicitScreenshotRequested(safeArgs) && capturedB64 != null && !capturedB64.trim().isEmpty()) {
            try {
                String clean = capturedB64.trim();
                target.put("imageJpegB64", clean);
                target.put("screenshotJpegB64", clean);
                target.put("jpegBase64", clean);
                target.put("screenshotAttached", true);
            } catch (Throwable ignored) {}
        }
    }

    private static void maybeAttachScreenshotOrVisionFallback(
            JSONObject target, JSONObject snap, JSONObject safeArgs) {
        if (target == null) return;
        String guardState = snap != null
                ? snap.optString("guardState", target.optString("guardState", "normal"))
                : target.optString("guardState", "normal");
        if ("payment_blocked".equals(guardState)) return;
        boolean needShot = needsVisionFallback(snap) || isExplicitScreenshotRequested(safeArgs);
        if (!needShot) return;
        String b64 = null;
        try {
            b64 = PrivilegeExecutor.captureBgDisplayJpegBase64(1024, 76);
        } catch (Throwable ignored) {}
        applyScreenshotOrVisionFallback(target, snap, safeArgs, b64);
    }

    private static void attachSnapshotSummary(JSONObject target, JSONObject snap, String fallbackPkg) {
        if (target == null || snap == null) return;
        try {
            String snapPkg = snap.optString("package", "").trim();
            if (!snapPkg.isEmpty()) target.put("packageName", snapPkg);
            else if (fallbackPkg != null && !fallbackPkg.isEmpty()) target.put("packageName", fallbackPkg);

            String guardState = snap.optString("guardState", "normal").trim();
            if (guardState.isEmpty()) guardState = "normal";
            target.put("guardState", guardState);
            if (snap.has("guardReason")) target.put("guardReason", snap.optString("guardReason"));
            target.put("loginOrCaptchaHint", snap.optBoolean("loginOrCaptchaHint", false));
            target.put("hasPaymentButton", snap.optBoolean("hasPaymentButton", false));
            target.put("nodeCount", snap.optInt("nodeCount", 0));
            target.put("pageDigest", buildCompactPageDigest(snap));
            target.put("nodes", buildConciseNodes(snap, 45));
        } catch (Throwable ignored) {}
    }

    private static JSONObject waitAndAutoCleanBgPage(
            ShellMindAccessibilityService svc,
            int displayId,
            String preferPkg,
            JSONObject recipe,
            PrivilegeExecutor.Mode mode,
            int initialWaitMs
    ) throws InterruptedException {
        if (initialWaitMs > 0) {
            Thread.sleep(initialWaitMs);
        }
        JSONObject snap = svc.dumpDisplaySnapshotJson(displayId, preferPkg, 65);
        for (int r = 0; r < 5; r++) {
            if (snap.optInt("nodeCount", 0) > 0 || "payment_blocked".equals(snap.optString("guardState"))) {
                break;
            }
            Thread.sleep(350);
            snap = svc.dumpDisplaySnapshotJson(displayId, preferPkg, 65);
        }

        if ("payment_blocked".equals(snap.optString("guardState"))) {
            return snap;
        }

        int autoClicks = 0;
        JSONArray ads = snap.optJSONArray("adCandidates");
        if (ads != null && ads.length() > 0) {
            for (int i = 0; i < Math.min(2, ads.length()) && autoClicks < 2; i++) {
                JSONObject ad = ads.optJSONObject(i);
                if (ad == null) continue;
                String adText = ad.optString("text", ad.optString("desc", "")).trim();
                if (ShellMindAccessibilityService.isPaymentConfirmText(adText)) continue;
                int cx = ad.optInt("cx", -1);
                int cy = ad.optInt("cy", -1);
                if (cx >= 0 && cy >= 0 && !svc.isPointOnPaymentConfirmButton(displayId, cx, cy)) {
                    boolean tapped = svc.dispatchTapOnDisplay(displayId, cx, cy)
                            || isShellInputSuccess(PrivilegeExecutor.execute(mode, "input -d " + displayId + " tap " + cx + " " + cy));
                    if (tapped) {
                        autoClicks++;
                        Thread.sleep(450);
                        snap = svc.dumpDisplaySnapshotJson(displayId, preferPkg, 65);
                        if ("payment_blocked".equals(snap.optString("guardState"))) return snap;
                    }
                }
            }
        }

        JSONArray dismissHints = recipe != null ? recipe.optJSONArray("dismissHints") : null;
        if (dismissHints != null && dismissHints.length() > 0) {
            for (int h = 0; h < dismissHints.length() && autoClicks < 3; h++) {
                String hint = dismissHints.optString(h, "").trim();
                if (hint.isEmpty() || hint.length() > 6 || ShellMindAccessibilityService.isPaymentConfirmText(hint)) {
                    continue;
                }
                JSONObject hitNode = findMatchingNode(snap.optJSONArray("nodes"), hint);
                if (hitNode == null) continue;
                boolean clicked = svc.clickNodeByTextOnDisplay(displayId, hint);
                if (!clicked) {
                    int cx = hitNode.optInt("cx", -1);
                    int cy = hitNode.optInt("cy", -1);
                    if (cx >= 0 && cy >= 0 && !svc.isPointOnPaymentConfirmButton(displayId, cx, cy)) {
                        clicked = svc.dispatchTapOnDisplay(displayId, cx, cy)
                                || isShellInputSuccess(PrivilegeExecutor.execute(mode, "input -d " + displayId + " tap " + cx + " " + cy));
                    }
                }
                if (clicked) {
                    autoClicks++;
                    Thread.sleep(450);
                    snap = svc.dumpDisplaySnapshotJson(displayId, preferPkg, 65);
                    if ("payment_blocked".equals(snap.optString("guardState"))) return snap;
                }
            }
        }
        return snap;
    }

    private static JSONObject findMatchingNode(JSONArray nodes, String hint) {
        if (nodes == null || hint == null || hint.isEmpty()) return null;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            String text = n.optString("text", "").trim();
            String desc = n.optString("desc", "").trim();
            if (hint.length() == 1) {
                if (hint.equals(text) || hint.equals(desc)) return n;
            } else {
                if (text.contains(hint) || desc.contains(hint)) return n;
            }
        }
        return null;
    }

    private static JSONObject findSearchTriggerNode(JSONArray nodes) {
        if (nodes == null) return null;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            if (n.optBoolean("edit", false)) return n;
        }
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            String text = n.optString("text", "").trim();
            String desc = n.optString("desc", "").trim();
            String id = n.optString("id", "").toLowerCase(Locale.ROOT);
            if (ShellMindAccessibilityService.isPaymentConfirmText(text)
                    || ShellMindAccessibilityService.isPaymentConfirmText(desc)) {
                continue;
            }
            if (text.contains("搜索") || text.equals("搜") || desc.contains("搜索")
                    || id.contains("search")) {
                return n;
            }
        }
        return null;
    }

    private static JSONObject findExactClickableButton(JSONArray nodes, String targetText) {
        if (nodes == null || targetText == null) return null;
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null || n.optBoolean("edit", false)) continue;
            String text = n.optString("text", "").trim();
            String desc = n.optString("desc", "").trim();
            if (n.optBoolean("click", false) && (targetText.equals(text) || targetText.equals(desc))) {
                return n;
            }
        }
        return null;
    }

    private static String executeAmStartOnDisplay(
            Context app,
            PrivilegeExecutor.Mode mode,
            int displayId,
            String pkg,
            String uri,
            boolean forceStop
    ) {
        String stopFlag = forceStop ? " -S" : "";
        if (uri != null && !uri.isEmpty()
                && uri.indexOf('\n') < 0 && uri.indexOf('\r') < 0 && uri.indexOf('\0') < 0) {
            String pkgFlag = (!pkg.isEmpty() && PrivilegeExecutor.isValidPackageOrComponent(pkg))
                    ? (" -p " + PrivilegeExecutor.shQuote(pkg)) : "";
            String cmd = "am start" + stopFlag + " --user 0 --display " + displayId + pkgFlag
                    + " -a android.intent.action.VIEW -d " + PrivilegeExecutor.shQuote(uri);
            return PrivilegeExecutor.execute(mode, cmd);
        }
        if (!pkg.isEmpty() && PrivilegeExecutor.isValidPackageOrComponent(pkg)) {
            String comp = pkg;
            if (!pkg.contains("/") && app.getPackageManager() != null) {
                Intent li = app.getPackageManager().getLaunchIntentForPackage(pkg);
                if (li != null && li.getComponent() != null) {
                    comp = li.getComponent().flattenToShortString();
                }
            }
            String startArg = comp.contains("/")
                    ? ("-n " + PrivilegeExecutor.shQuote(comp))
                    : ("-p " + PrivilegeExecutor.shQuote(pkg)
                            + " -a android.intent.action.MAIN -c android.intent.category.LAUNCHER");
            String cmd = "am start" + stopFlag + " --user 0 --display " + displayId + " " + startArg;
            return PrivilegeExecutor.execute(mode, cmd);
        }
        return "Error: missing package or uri";
    }

    private static String launchOnBgDisplay(
            Context app,
            PrivilegeExecutor.Mode mode,
            int displayId,
            String pkg,
            String uri,
            ShellMindAccessibilityService svc
    ) {
        boolean canIsolateSingleTask = displayId > 0
                && pkg != null && !pkg.isEmpty()
                && !"io.github.shellmind".equals(pkg);
        boolean alreadyOnBg = canIsolateSingleTask && hasActiveWindowOnDisplay(svc, displayId, pkg);
        boolean activeOnDisplay0 = canIsolateSingleTask && isPackageForegroundOnDisplay0(mode, svc, pkg);
        boolean useForceStop = canIsolateSingleTask && !alreadyOnBg && !activeOnDisplay0;

        String launchOut = executeAmStartOnDisplay(app, mode, displayId, pkg, uri, useForceStop);
        String lowOut = launchOut != null ? launchOut.toLowerCase(Locale.ROOT) : "";
        boolean deliveredToExisting = lowOut.contains("delivered to currently running")
                || lowOut.contains("brought to the front");
        if (!useForceStop && deliveredToExisting && canIsolateSingleTask
                && !hasActiveWindowOnDisplay(svc, displayId, pkg)
                && !isPackageForegroundOnDisplay0(mode, svc, pkg)) {
            launchOut = executeAmStartOnDisplay(app, mode, displayId, pkg, uri, true);
        }
        return launchOut;
    }

    static JSONArray resolveActionSteps(JSONObject safeArgs) {
        JSONArray steps = safeArgs.optJSONArray("steps");
        if (steps == null) {
            try {
                String raw = safeArgs.optString("steps_json", "").trim();
                if (!raw.isEmpty()) steps = new JSONArray(raw);
            } catch (Throwable ignored) {}
        }
        if (steps != null && steps.length() > 0) {
            return steps;
        }
        JSONArray synth = new JSONArray();
        try {
            String clickText = safeArgs.optString("click_text", "").trim();
            if (!clickText.isEmpty()) {
                synth.put(new JSONObject().put("op", "click_text").put("target", clickText));
            }
            String inputText = safeArgs.optString("input_text", "").trim();
            if (!inputText.isEmpty()) {
                synth.put(new JSONObject().put("op", "set_text").put("text", inputText));
            }
            String keyAction = safeArgs.optString("key_action", "").trim().toLowerCase(Locale.ROOT);
            if (!keyAction.isEmpty()) {
                if ("back".equals(keyAction)) {
                    synth.put(new JSONObject().put("op", "back"));
                } else if ("enter".equals(keyAction)) {
                    synth.put(new JSONObject().put("op", "enter"));
                } else if ("scroll_down".equals(keyAction) || "scroll_up".equals(keyAction)) {
                    int bgW = PrivilegeExecutor.getBgDisplayWidth();
                    int bgH = PrivilegeExecutor.getBgDisplayHeight();
                    int defX = bgW / 2;
                    int lowY = (int) Math.round(bgH * 0.75);
                    int highY = (int) Math.round(bgH * 0.2625);
                    boolean isUp = "scroll_up".equals(keyAction);
                    synth.put(new JSONObject().put("op", "swipe")
                            .put("x1", defX).put("y1", isUp ? highY : lowY)
                            .put("x2", defX).put("y2", isUp ? lowY : highY)
                            .put("ms", 350));
                }
            }
        } catch (Throwable ignored) {}
        return synth;
    }

    /**
     * 规范化单步后台副屏动作参数：统一 tap/click/click_xy 别名及 x/cx、y/cy 坐标字段。
     */
    static JSONObject normalizeActionStep(JSONObject rawStep) {
        JSONObject out = new JSONObject();
        if (rawStep == null) return out;
        try {
            java.util.Iterator<String> keys = rawStep.keys();
            while (keys.hasNext()) {
                String k = keys.next();
                out.put(k, rawStep.opt(k));
            }
            String rawActOp = rawStep.optString("op", "").trim().toLowerCase(Locale.ROOT);
            String textOrTarget = rawStep.optString("target", rawStep.optString("text", ""));
            String actOp = rawActOp;
            if ("tap".equals(rawActOp) || "click_xy".equals(rawActOp)) {
                actOp = "tap_xy";
            } else if ("click".equals(rawActOp)) {
                actOp = !textOrTarget.trim().isEmpty() ? "click_text" : "tap_xy";
            }
            out.put("op", actOp);
            if (!textOrTarget.isEmpty() && !out.has("target")) {
                out.put("target", textOrTarget);
            }
            int x = rawStep.has("x") ? rawStep.optInt("x", -1) : rawStep.optInt("cx", -1);
            int y = rawStep.has("y") ? rawStep.optInt("y", -1) : rawStep.optInt("cy", -1);
            if (x >= 0) out.put("x", x);
            if (y >= 0) out.put("y", y);
        } catch (Throwable ignored) {}
        return out;
    }

    public static JSONObject executeMobileOp(Context ctx, String rawOp, JSONObject args) {
        JSONObject out = new JSONObject();
        String op = normalizeOp(rawOp);
        if (ctx == null || op.isEmpty()) {
            try { out.put("ok", false).put("error", "invalid_args"); } catch (Throwable ignored) {}
            return out;
        }
        Context app = ctx.getApplicationContext();
        JSONObject safeArgs = args != null ? args : new JSONObject();

        try {
            if ("bg_open".equals(op) || "bg_search".equals(op)) {
                boolean isSearch = "bg_search".equals(op);
                String rawApp = firstNonEmptyArg(safeArgs, "pkg", "package", "packageName", "app", "recipeId");
                String pkg = resolvePackageOrAppName(app, rawApp);
                String query = firstNonEmptyArg(safeArgs, "query", "keyword", "text", "q");
                String uri = safeArgs.optString("uri", "").trim();

                if ((pkg.isEmpty() || !PrivilegeExecutor.isValidPackageOrComponent(pkg)) && uri.isEmpty()) {
                    out.put("ok", false);
                    out.put("error", "app_not_found");
                    out.put("message", "未在本机找到应用: " + rawApp);
                    return out;
                }

                int w = safeArgs.optInt("width", 720);
                int h = safeArgs.optInt("height", 1600);
                int dpi = safeArgs.optInt("dpi", 320);
                final int displayId = ensureBgDisplayWithAutoRevive(app, w, h, dpi);
                String bgDiag = PrivilegeExecutor.getBgDisplayDiag();
                if (displayId <= 0) {
                    out.put("ok", false);
                    out.put("virtualDisplayReady", false);
                    out.put("bgDiag", bgDiag);
                    out.put("diag", bgDiag);
                    out.put("message", "当前未唤醒 uid=2000 权限共享或系统限制虚拟副屏，请先在「快捷开关」或连无线调试唤醒后再试");
                    return out;
                }

                JSONObject recipe = !pkg.isEmpty() ? AppRecipeVault.getRecipe(app, pkg) : null;
                boolean launchedViaSearchUri = false;
                if (!uri.isEmpty()) {
                    if (!query.isEmpty() && (uri.contains("{query}") || uri.contains("%s"))) {
                        uri = AppRecipeVault.renderEntryUri(uri, query);
                        launchedViaSearchUri = !uri.isEmpty();
                    }
                } else if (recipe != null && !query.isEmpty()) {
                    String tpl = recipe.optString("entryUriTemplate", "").trim();
                    if (!tpl.isEmpty()) {
                        uri = AppRecipeVault.renderEntryUri(tpl, query);
                        launchedViaSearchUri = !uri.isEmpty();
                    }
                }

                final PrivilegeExecutor.Mode mode = resolveBgExecMode();
                final String finalPkg = pkg;
                final String finalUri = uri;
                final String finalQuery = query;
                final boolean needUiSearch = isSearch && !finalQuery.isEmpty() && !launchedViaSearchUri;

                final String[] launchOutHolder = new String[]{""};
                JSONObject snap = null;
                if (PrivilegeSeedManager.hasWriteSecureSettings(app)) {
                    snap = PrivilegeSeedManager.withAccessibilityPulse(app, 2500, svc -> {
                        String lOut = launchOnBgDisplay(app, mode, displayId, finalPkg, finalUri, svc);
                        launchOutHolder[0] = lOut;
                        boolean lOk = lOut != null && !lOut.contains("Error") && !lOut.contains("Exception");
                        if (!lOk) {
                            return null;
                        }
                        JSONObject firstSnap = waitAndAutoCleanBgPage(svc, displayId, finalPkg, recipe, mode, 700);
                        if (!needUiSearch || "payment_blocked".equals(firstSnap.optString("guardState"))) {
                            return firstSnap;
                        }

                        JSONArray nodes = firstSnap.optJSONArray("nodes");
                        boolean hasEditable = false;
                        if (nodes != null) {
                            for (int i = 0; i < nodes.length(); i++) {
                                JSONObject n = nodes.optJSONObject(i);
                                if (n != null && n.optBoolean("edit", false)) {
                                    hasEditable = true;
                                    break;
                                }
                            }
                        }
                        if (!hasEditable) {
                            JSONObject trigger = findSearchTriggerNode(nodes);
                            if (trigger != null) {
                                int tx = trigger.optInt("cx", -1);
                                int ty = trigger.optInt("cy", -1);
                                if (tx >= 0 && ty >= 0 && !svc.isPointOnPaymentConfirmButton(displayId, tx, ty)) {
                                    if (!svc.dispatchTapOnDisplay(displayId, tx, ty)) {
                                        PrivilegeExecutor.execute(mode, "input -d " + displayId + " tap " + tx + " " + ty);
                                    }
                                    Thread.sleep(500);
                                }
                            } else if (svc.clickNodeByTextOnDisplay(displayId, "搜索")) {
                                Thread.sleep(500);
                            }
                        }

                        boolean typed = svc.inputTextOnDisplay(displayId, finalQuery);
                        if (!typed) {
                            JSONObject midSnap = svc.dumpDisplaySnapshotJson(displayId, finalPkg, 45);
                            JSONObject trigger = findSearchTriggerNode(midSnap.optJSONArray("nodes"));
                            if (trigger != null && trigger.optBoolean("edit", false)) {
                                int tx = trigger.optInt("cx", -1);
                                int ty = trigger.optInt("cy", -1);
                                if (tx >= 0 && ty >= 0) {
                                    if (!svc.dispatchTapOnDisplay(displayId, tx, ty)) {
                                        PrivilegeExecutor.execute(mode, "input -d " + displayId + " tap " + tx + " " + ty);
                                    }
                                    Thread.sleep(250);
                                    typed = svc.inputTextOnDisplay(displayId, finalQuery);
                                }
                            }
                        }
                        if (!typed && !finalQuery.isEmpty()) {
                            typed = pasteTextOnBgDisplayFallback(app, mode, displayId, finalQuery);
                        }
                        Thread.sleep(250);

                        JSONObject afterInputSnap = svc.dumpDisplaySnapshotJson(displayId, finalPkg, 35);
                        JSONObject submitBtn = findExactClickableButton(afterInputSnap.optJSONArray("nodes"), "搜索");
                        boolean submitted = false;
                        if (submitBtn != null) {
                            int bx = submitBtn.optInt("cx", -1);
                            int by = submitBtn.optInt("cy", -1);
                            if (bx >= 0 && by >= 0 && !svc.isPointOnPaymentConfirmButton(displayId, bx, by)) {
                                submitted = svc.dispatchTapOnDisplay(displayId, bx, by)
                                        || isShellInputSuccess(PrivilegeExecutor.execute(mode, "input -d " + displayId + " tap " + bx + " " + by));
                            }
                        }
                        if (!submitted && !svc.clickNodeByTextOnDisplay(displayId, "搜索")) {
                            PrivilegeExecutor.execute(mode, "input -d " + displayId + " keyevent 66");
                        }
                        return waitAndAutoCleanBgPage(svc, displayId, finalPkg, recipe, mode, 1400);
                    });
                } else {
                    launchOutHolder[0] = launchOnBgDisplay(app, mode, displayId, finalPkg, finalUri, null);
                }

                String launchOut = launchOutHolder[0] != null ? launchOutHolder[0] : "";
                boolean launchOk = !launchOut.contains("Error") && !launchOut.contains("Exception");
                if (launchOk && !pkg.isEmpty()) {
                    recordRecentTouchedApp(app, pkg, rawApp.equals(pkg) ? "" : rawApp);
                }
                out.put("ok", launchOk);
                out.put("virtualDisplayReady", true);
                out.put("displayId", displayId);
                out.put("packageName", pkg);
                out.put("bgDiag", bgDiag);
                out.put("diag", bgDiag);
                if (bgDiag.contains("public=false")) {
                    out.put("displayWarning", "后台虚拟副屏当前处于 PRIVATE 模式（" + bgDiag + "），部分系统可能拒绝跨应用启动到该副屏");
                }
                out.put("launchOutput", launchOut);
                if (recipe != null) out.put("recipe", recipe);
                if (launchOk) {
                    if (snap != null) {
                        attachSnapshotSummary(out, snap, pkg);
                        maybeAttachScreenshotOrVisionFallback(out, snap, safeArgs);
                    } else {
                        out.put("guardState", "normal");
                        maybeAttachScreenshotOrVisionFallback(out, new JSONObject().put("guardState", "normal"), safeArgs);
                    }
                    if (!out.has("guardState") || out.optString("guardState", "").trim().isEmpty()) {
                        out.put("guardState", "normal");
                    }
                    if (isSearch && !query.isEmpty()) out.put("query", query);
                }
                return out;
            }

            if ("bg_snapshot".equals(op)) {
                String rawAppArg = firstNonEmptyArg(safeArgs, "app", "pkg", "package", "packageName");
                String rawPrefer = firstNonEmptyArg(safeArgs, "prefer_pkg", "pkg", "package", "packageName", "app");
                final String preferPkg = rawPrefer.isEmpty() ? "" : resolvePackageOrAppName(app, rawPrefer);
                int resolvedDid = safeArgs.optInt("displayId", PrivilegeExecutor.getActiveBgDisplayId());
                if (resolvedDid <= 0 && !rawAppArg.isEmpty()) {
                    resolvedDid = autoBootBgDisplayForOp(app, safeArgs, preferPkg);
                }
                final int displayId = resolvedDid;
                if (displayId <= 0) {
                    out.put("ok", false).put("error", "no_active_bg_display");
                    return out;
                }
                int maxNodes = safeArgs.optInt("max_nodes", safeArgs.optInt("maxNodes", 70));
                boolean wantScreenshot = shouldIncludeBgScreenshot(safeArgs);
                boolean uploadToExo = safeArgs.optBoolean("upload_to_exo",
                        safeArgs.optBoolean("uploadToExo", false));

                JSONObject tree = null;
                try {
                    tree = PrivilegeSeedManager.withAccessibilityPulse(app, 1200,
                            svc -> svc.dumpDisplaySnapshotJson(displayId, preferPkg, maxNodes));
                } catch (Throwable ignored) {}
                if (tree == null) tree = new JSONObject();
                String guardState = tree.optString("guardState", "normal");
                String snapPkg = tree.optString("package", "").trim();
                String effectivePkg = !snapPkg.isEmpty() ? snapPkg : preferPkg;
                List<String> a11yLines = extractReadableLinesFromSnapshot(tree);

                String capturedB64 = null;
                boolean ocrFallbackUsed = false;
                LocalOcrEngine.OcrResult ocrResult = null;
                boolean sensitiveForOcr = isSensitiveForOcr(app, tree, effectivePkg, a11yLines);
                if (!sensitiveForOcr
                        && isTextTooSparseForAccessibilityOnly(a11yLines)
                        && LocalOcrEngine.isAvailable(app)) {
                    try {
                        capturedB64 = PrivilegeExecutor.captureBgDisplayJpegBase64(
                                LocalOcrEngine.DEFAULT_MAX_LONG_SIDE_PX, 82);
                    } catch (Throwable ignored) {}
                    if (capturedB64 != null && !capturedB64.trim().isEmpty()) {
                        int bgW = PrivilegeExecutor.getBgDisplayWidth();
                        int bgH = PrivilegeExecutor.getBgDisplayHeight();
                        ocrResult = LocalOcrEngine.recognizeJpegBase64Sync(
                                app, capturedB64, bgW, bgH, LocalOcrEngine.recommendedFallbackTimeoutMs());
                        if (isOcrResultSensitive(ocrResult)) {
                            guardState = "payment_blocked";
                            tree.put("guardState", guardState);
                            tree.put("guardReason", "离线识字检测到支付/密码敏感画面，已安全中止");
                            tree.put("nodeCount", 0);
                            tree.put("nodes", new JSONArray());
                            capturedB64 = null;
                            ocrResult = null;
                        } else if (ocrResult != null && ocrResult.hasReadableText()) {
                            tree = mergeOcrResultIntoSnapshot(tree, ocrResult);
                            ocrFallbackUsed = true;
                        }
                    }
                }

                out.put("ok", true);
                out.put("displayId", displayId);
                attachSnapshotSummary(out, tree, preferPkg);
                out.put("source", ocrFallbackUsed ? "ocr_fallback" : "accessibility");
                out.put("ocrFallbackUsed", ocrFallbackUsed);
                if (ocrFallbackUsed && ocrResult != null) {
                    out.put("ocrEngine", ocrResult.engineName);
                    out.put("ocrLineCount", ocrResult.lineCount());
                    out.put("ocrElapsedMs", ocrResult.elapsedMs);
                    out.put("ocrText", ocrResult.compactText);
                    out.put("ocrNodes", LocalOcrEngine.toCompactNodesJson(ocrResult));
                }
                out.put("uiTree", tree);

                if (wantScreenshot && !"payment_blocked".equals(guardState)) {
                    String b64 = (capturedB64 != null && !capturedB64.trim().isEmpty()) ? capturedB64.trim() : null;
                    if (b64 == null) {
                        try {
                            b64 = PrivilegeExecutor.captureBgDisplayJpegBase64(1024, 76);
                        } catch (Throwable ignored) {}
                    }
                    if (b64 != null && !b64.isEmpty()) {
                        out.put("imageJpegB64", b64);
                        out.put("screenshotJpegB64", b64);
                        out.put("jpegBase64", b64);
                        if (uploadToExo) {
                            String label = firstNonEmptyArg(safeArgs, "label", "previewLabel", "app", "prefer_pkg");
                            String ticketId = firstNonEmptyArg(safeArgs, "ticket_id", "ticketId");
                            String note = firstNonEmptyArg(safeArgs, "note", "query");
                            JSONObject art = ExoRemoteClient.uploadMobileArtifact(
                                    app, b64, label, ticketId, note, null);
                            out.put("exoArtifact", art);
                        }
                    }
                }
                return out;
            }

            if ("bg_act_batch".equals(op)) {
                String rawAppArg = firstNonEmptyArg(safeArgs, "app", "pkg", "package", "packageName");
                String rawPrefer = firstNonEmptyArg(safeArgs, "prefer_pkg", "pkg", "package", "packageName", "app");
                final String preferPkg = rawPrefer.isEmpty() ? "" : resolvePackageOrAppName(app, rawPrefer);
                int resolvedDid = safeArgs.optInt("displayId", PrivilegeExecutor.getActiveBgDisplayId());
                if (resolvedDid <= 0 && !rawAppArg.isEmpty()) {
                    resolvedDid = autoBootBgDisplayForOp(app, safeArgs, preferPkg);
                }
                final int displayId = resolvedDid;
                if (displayId <= 0) {
                    out.put("ok", false).put("error", "no_active_bg_display");
                    return out;
                }
                if (!preferPkg.isEmpty()) {
                    recordRecentTouchedApp(app, preferPkg, rawPrefer.equals(preferPkg) ? "" : rawPrefer);
                }
                final JSONArray finalSteps = resolveActionSteps(safeArgs);
                final JSONObject recipe = !preferPkg.isEmpty() ? AppRecipeVault.getRecipe(app, preferPkg) : null;

                PrivilegeExecutor.Mode mode = resolveBgExecMode();
                JSONObject actResult = PrivilegeSeedManager.withAccessibilityPulse(app, 1600, svc -> {
                    JSONObject res = new JSONObject();
                    StringBuilder log = new StringBuilder();
                    int limit = Math.min(8, finalSteps.length());
                    int bgW = PrivilegeExecutor.getBgDisplayWidth();
                    int bgH = PrivilegeExecutor.getBgDisplayHeight();
                    int defX = bgW / 2;
                    int lowY = (int) Math.round(bgH * 0.75);
                    int highY = (int) Math.round(bgH * 0.2625);
                    for (int i = 0; i < limit; i++) {
                        JSONObject rawSt = finalSteps.optJSONObject(i);
                        if (rawSt == null) continue;
                        JSONObject st = normalizeActionStep(rawSt);
                        String actOp = st.optString("op", "");
                        String textOrTarget = st.optString("target", st.optString("text", ""));
                        boolean stepOk = false;

                        JSONObject midGuardCheck = svc.dumpDisplaySnapshotJson(displayId, preferPkg, 8);
                        String midGuard = midGuardCheck.optString("guardState", "normal");
                        if ("payment_blocked".equals(midGuard) && !"back".equals(actOp)) {
                            res.put("ok", false);
                            res.put("guardState", "payment_blocked");
                            res.put("guardReason", midGuardCheck.optString("guardReason", "支付/密码界面安全冻结"));
                            res.put("message", PAYMENT_BLOCKED_MSG);
                            res.put("log", log.toString());
                            attachSnapshotSummary(res, midGuardCheck, preferPkg);
                            return res;
                        }

                        if ("click_text".equals(actOp)) {
                            if (ShellMindAccessibilityService.isPaymentConfirmText(textOrTarget)) {
                                res.put("ok", false);
                                res.put("guardState", "payment_blocked");
                                res.put("message", PAYMENT_BLOCKED_MSG);
                                res.put("log", log.toString());
                                attachSnapshotSummary(res, midGuardCheck, preferPkg);
                                return res;
                            }
                            stepOk = svc.clickNodeByTextOnDisplay(displayId, textOrTarget);
                        } else if ("tap_xy".equals(actOp) || "click_xy".equals(actOp)) {
                            int x = st.has("x") ? st.optInt("x", -1) : st.optInt("cx", -1);
                            int y = st.has("y") ? st.optInt("y", -1) : st.optInt("cy", -1);
                            if (x >= 0 && y >= 0) {
                                if (svc.isPointOnPaymentConfirmButton(displayId, x, y)) {
                                    res.put("ok", false);
                                    res.put("guardState", "payment_blocked");
                                    res.put("message", PAYMENT_BLOCKED_MSG);
                                    res.put("log", log.toString());
                                    attachSnapshotSummary(res, midGuardCheck, preferPkg);
                                    return res;
                                }
                                stepOk = svc.dispatchTapOnDisplay(displayId, x, y);
                                if (!stepOk) {
                                    String r = PrivilegeExecutor.execute(mode, "input -d " + displayId + " tap " + x + " " + y);
                                    stepOk = isShellInputSuccess(r);
                                }
                            }
                        } else if ("swipe".equals(actOp) || "scroll_down".equals(actOp) || "scroll_up".equals(actOp)) {
                            boolean isUp = "scroll_up".equals(actOp);
                            int x1 = st.optInt("x1", defX), y1 = st.optInt("y1", isUp ? highY : lowY);
                            int x2 = st.optInt("x2", defX), y2 = st.optInt("y2", isUp ? lowY : highY);
                            int ms = Math.min(1800, Math.max(120, st.optInt("ms", 340)));
                            stepOk = svc.dispatchSwipeOnDisplay(displayId, x1, y1, x2, y2, ms);
                            if (!stepOk) {
                                String r = PrivilegeExecutor.execute(mode,
                                        "input -d " + displayId + " swipe " + x1 + " " + y1 + " " + x2 + " " + y2 + " " + ms);
                                stepOk = isShellInputSuccess(r);
                            }
                        } else if ("set_text".equals(actOp) || "paste_text".equals(actOp) || "input_text".equals(actOp)) {
                            String inputStr = st.optString("text", st.optString("target", ""));
                            stepOk = svc.inputTextOnDisplay(displayId, inputStr);
                            if (!stepOk && !inputStr.isEmpty()) {
                                stepOk = pasteTextOnBgDisplayFallback(app, mode, displayId, inputStr);
                            }
                        } else if ("enter".equals(actOp)) {
                            String r = PrivilegeExecutor.execute(mode, "input -d " + displayId + " keyevent 66");
                            stepOk = isShellInputSuccess(r);
                        } else if ("back".equals(actOp)) {
                            String r = PrivilegeExecutor.execute(mode, "input -d " + displayId + " keyevent 4");
                            stepOk = isShellInputSuccess(r);
                        } else if ("wait".equals(actOp)) {
                            Thread.sleep(Math.min(3000, Math.max(100, st.optInt("ms", 450))));
                            stepOk = true;
                        }
                        log.append("Step ").append(i + 1).append(" [").append(actOp).append("]: ")
                                .append(stepOk ? "OK" : "MISS").append('\n');
                        Thread.sleep(240);
                    }
                    JSONObject postSnap = waitAndAutoCleanBgPage(svc, displayId, preferPkg, recipe, mode, 350);
                    res.put("ok", true);
                    res.put("displayId", displayId);
                    res.put("log", log.toString());
                    attachSnapshotSummary(res, postSnap, preferPkg);
                    if (!res.has("guardState") || res.optString("guardState", "").trim().isEmpty()) {
                        res.put("guardState", "normal");
                    }
                    maybeAttachScreenshotOrVisionFallback(res, postSnap, safeArgs);
                    return res;
                });
                return actResult;
            }

            if ("bg_recipe".equals(op)) {
                String rawPkg = firstNonEmptyArg(safeArgs, "pkg", "package", "packageName", "app", "recipeId");
                String targetPkg = !rawPkg.isEmpty() ? resolvePackageOrAppName(app, rawPkg) : "";
                if (targetPkg.isEmpty()) targetPkg = rawPkg;

                String defaultAction = safeArgs.has("recipe") ? "save" : (!targetPkg.isEmpty() ? "get" : "list");
                String action = safeArgs.optString("action", defaultAction);
                if (action.trim().isEmpty()) action = defaultAction;

                if ("save".equalsIgnoreCase(action)) {
                    JSONObject rawRecipe = safeArgs.optJSONObject("recipe") != null
                            ? new JSONObject(safeArgs.optJSONObject("recipe").toString())
                            : new JSONObject(safeArgs.toString());
                    String recipeApp = firstNonEmptyArg(rawRecipe, "pkg", "package", "packageName", "app", "displayName", "appName");
                    String resolvedRecipePkg = !recipeApp.isEmpty() ? resolvePackageOrAppName(app, recipeApp) : "";
                    String finalRecipePkg = !resolvedRecipePkg.isEmpty() ? resolvedRecipePkg : targetPkg;
                    if (!finalRecipePkg.isEmpty() && PrivilegeExecutor.isValidPackageOrComponent(finalRecipePkg)
                            && rawRecipe.optString("pkg", "").trim().isEmpty()
                            && rawRecipe.optString("packageName", "").trim().isEmpty()) {
                        rawRecipe.put("pkg", finalRecipePkg);
                    }
                    if (!rawPkg.isEmpty() && !rawPkg.contains(".")
                            && rawRecipe.optString("appName", "").trim().isEmpty()
                            && rawRecipe.optString("displayName", "").trim().isEmpty()) {
                        rawRecipe.put("displayName", rawPkg);
                    }
                    JSONObject saved = AppRecipeVault.saveRecipe(app, rawRecipe);
                    out.put("ok", saved != null);
                    if (saved != null) {
                        out.put("recipe", saved);
                        out.put("guardState", "normal");
                    }
                } else if ("get".equalsIgnoreCase(action)) {
                    JSONObject found = AppRecipeVault.getRecipe(app, targetPkg);
                    if (found == null && !rawPkg.isEmpty() && !rawPkg.equals(targetPkg)) {
                        found = AppRecipeVault.getRecipe(app, rawPkg);
                    }
                    out.put("ok", found != null);
                    if (found != null) {
                        out.put("recipe", found);
                        out.put("guardState", "normal");
                    }
                } else if ("delete".equalsIgnoreCase(action)) {
                    boolean deleted = AppRecipeVault.deleteRecipe(app, targetPkg);
                    if (!deleted && !rawPkg.isEmpty() && !rawPkg.equals(targetPkg)) {
                        deleted = AppRecipeVault.deleteRecipe(app, rawPkg);
                    }
                    out.put("ok", deleted);
                    out.put("deleted", deleted);
                    if (deleted) out.put("guardState", "normal");
                } else {
                    out.put("ok", true);
                    out.put("guardState", "normal");
                    out.put("recipes", AppRecipeVault.listRecipesSummary(app));
                }
                return out;
            }

            if ("bg_catalog".equals(op)) {
                String query = firstNonEmptyArg(safeArgs, "query", "keyword", "q");
                int limit = safeArgs.optInt("limit", 50);
                out.put("ok", true);
                out.put("guardState", "normal");
                out.put("savedRecipes", filterRecipesSummary(app, query));
                out.put("installedApps", collectInstalledLaunchableApps(app, query, limit));
                return out;
            }

            if ("bg_scroll_collect".equals(op)) {
                return executeBgScrollCollect(app, safeArgs);
            }

            if ("bg_handoff_human".equals(op)) {
                String rawPkg = firstNonEmptyArg(safeArgs, "pkg", "package", "packageName", "app");
                String pkg = resolvePackageOrAppName(app, rawPkg);
                if (pkg.isEmpty()) {
                    pkg = resolveActiveBgDisplayPackage(app, resolveBgExecMode());
                }
                String reason = safeArgs.optString("reason", "遇到登录、验证或最终确认支付界面，请顺手操作一下").trim();
                String displayLabel = resolveDisplayLabelForPkg(
                        app, pkg, (!rawPkg.isEmpty() && !rawPkg.equals(pkg)) ? rawPkg : "");
                if (!pkg.isEmpty()) {
                    recordRecentTouchedApp(app, pkg, displayLabel);
                }
                if (PrivilegeSeedManager.hasWriteSecureSettings(app)) {
                    PrivilegeSeedManager.putGlobal(app, "enable_freeform_support", "1");
                }
                String launchRes = !pkg.isEmpty()
                        ? ParallelWindowRunner.launchFreeform(app, pkg, "center")
                        : "请直接切到目标应用处理";
                OverlayHudManager.updateStatus(app, "需您顺手处理", reason);
                return buildHandoffResult(pkg, displayLabel, reason, launchRes);
            }

            if ("bg_close".equals(op)) {
                PrivilegeExecutor.releaseBgDisplay();
                out.put("ok", true).put("displayId", -1).put("guardState", "normal");
                return out;
            }

            out.put("ok", false).put("error", "unsupported_op: " + rawOp);
        } catch (Throwable t) {
            try { out.put("ok", false).put("error", t.getMessage()); } catch (Throwable ignored) {}
        }
        return out;
    }

    static String parseDisplayTopPackageFromDumpsys(String dumpsysOut, int targetDisplayId) {
        if (dumpsysOut == null || dumpsysOut.trim().isEmpty() || targetDisplayId <= 0) return "";
        String[] lines = dumpsysOut.split("\\r?\\n");
        boolean inTargetDisplay = false;
        String fallback = "";
        String marker1 = "display #" + targetDisplayId;
        String marker2 = "displayid=" + targetDisplayId;
        for (String line : lines) {
            if (line == null) continue;
            String trimmed = line.trim();
            String low = trimmed.toLowerCase(Locale.ROOT);
            if (low.startsWith("display #") || low.contains("displaycontent{")) {
                inTargetDisplay = low.contains(marker1) || low.contains(marker2);
                continue;
            }
            if (!inTargetDisplay) continue;
            if (!low.contains("resumedactivity") && !low.contains("topactivity") && !low.contains("focusedapp")) {
                continue;
            }
            Matcher m = DUMPSYS_RESUMED_PKG_PATTERN.matcher(trimmed);
            if (!m.find()) continue;
            String pkg = m.group(1);
            if (pkg == null || pkg.isEmpty() || shouldSkipRecentApp(pkg)) continue;
            if (low.contains("topresumedactivity") || low.contains("mresumedactivity")) {
                return pkg;
            }
            if (fallback.isEmpty()) fallback = pkg;
        }
        return fallback;
    }

    private static String resolveActiveBgDisplayPackage(Context app, PrivilegeExecutor.Mode mode) {
        if (app == null) return "";
        final int activeDid = PrivilegeExecutor.getActiveBgDisplayId();
        if (activeDid > 0 && PrivilegeSeedManager.hasWriteSecureSettings(app)) {
            try {
                String a11yPkg = PrivilegeSeedManager.withAccessibilityPulse(app, 700, svc -> {
                    if (svc == null) return "";
                    List<AccessibilityWindowInfo> windows = svc.getWindowsForDisplay(activeDid);
                    if (windows != null) {
                        for (AccessibilityWindowInfo win : windows) {
                            if (win == null || win.getType() != AccessibilityWindowInfo.TYPE_APPLICATION) continue;
                            AccessibilityNodeInfo root = win.getRoot();
                            if (root != null && root.getPackageName() != null) {
                                String p = root.getPackageName().toString().trim();
                                if (!p.isEmpty() && !shouldSkipRecentApp(p)) {
                                    return p;
                                }
                            }
                        }
                    }
                    JSONObject snap = svc.dumpDisplaySnapshotJson(activeDid, "", 6);
                    String sp = snap != null ? snap.optString("package", "").trim() : "";
                    return (!sp.isEmpty() && !shouldSkipRecentApp(sp)) ? sp : "";
                });
                if (a11yPkg != null && !a11yPkg.trim().isEmpty()) {
                    return a11yPkg.trim();
                }
            } catch (Throwable ignored) {}
        }
        if (activeDid > 0) {
            try {
                String dump = PrivilegeExecutor.execute(
                        mode, "dumpsys activity activities | grep -E \"Display #|mResumedActivity|topResumedActivity|mFocusedApp\"");
                String parsed = parseDisplayTopPackageFromDumpsys(dump, activeDid);
                if (!parsed.isEmpty()) return parsed;
            } catch (Throwable ignored) {}
        }
        try {
            JSONArray recent = getRecentTouchedApps(app);
            if (recent != null && recent.length() > 0) {
                JSONObject top = recent.optJSONObject(0);
                if (top != null) {
                    String p = top.optString("packageName", "").trim();
                    if (!p.isEmpty() && !shouldSkipRecentApp(p)) return p;
                }
            }
        } catch (Throwable ignored) {}
        return "";
    }

    static JSONObject buildHandoffResult(String pkg, String appName, String reason, String launchRes) {
        JSONObject out = new JSONObject();
        try {
            String cleanPkg = pkg != null ? pkg.trim() : "";
            String cleanApp = appName != null ? appName.trim() : "";
            String cleanReason = reason != null ? reason.trim() : "";
            out.put("ok", true);
            out.put("handedOff", true);
            out.put("guardState", "captcha_or_login");
            out.put("reason", cleanReason);
            out.put("message", launchRes != null ? launchRes : "");
            if (!cleanPkg.isEmpty()) {
                out.put("packageName", cleanPkg);
                out.put("currentApp", cleanPkg);
            }
            if (!cleanApp.isEmpty()) {
                out.put("appName", cleanApp);
            }
            JSONObject target = new JSONObject();
            if (!cleanPkg.isEmpty()) target.put("packageName", cleanPkg);
            if (!cleanApp.isEmpty()) target.put("appName", cleanApp);
            if (!cleanReason.isEmpty()) target.put("reason", cleanReason);
            out.put("handoffTarget", target);
        } catch (Throwable ignored) {}
        return out;
    }

    // ==================== 无图优先结构化采集与端侧批量滚屏 (bg_scroll_collect) ====================

    static final int OCR_FALLBACK_MIN_TEXT_NODES = 4;
    static final int OCR_FALLBACK_MIN_TOTAL_CHARS = 24;

    private static final Pattern XML_TEXT_OR_DESC_ATTR =
            Pattern.compile("\\b(?:text|content-desc)=\"([^\"]+)\"");

    /**
     * 判断当前无障碍提取文本是否过于稀疏，需要自动启用本地离线中文 OCR 兜底（纯 JVM 可单测）：
     * 有效行数 < 4 或总字符数 < 24 时判定需要 OCR 补齐。
     */
    static boolean isTextTooSparseForAccessibilityOnly(List<String> lines) {
        if (lines == null || lines.isEmpty()) return true;
        int validCount = 0;
        int totalChars = 0;
        for (String raw : lines) {
            String clean = normalizeCollectLine(raw);
            if (!clean.isEmpty()) {
                validCount++;
                totalChars += clean.length();
            }
        }
        return validCount < OCR_FALLBACK_MIN_TEXT_NODES || totalChars < OCR_FALLBACK_MIN_TOTAL_CHARS;
    }

    /**
     * 隐私与敏感页面安全门控（纯 JVM 可单测）：
     * 支付/密码/银行/用户黑名单/隐身保护态下严禁触发截帧与 OCR。
     */
    static boolean isSensitivePackageOrScreenForOcr(
            String guardState,
            String packageName,
            String appLabel,
            int appCategory,
            Set<String> customProtectedSet,
            boolean manualStealthActive,
            boolean autoStealthActive,
            List<String> a11yLines
    ) {
        if ("payment_blocked".equals(guardState)) return true;
        if (manualStealthActive || autoStealthActive) return true;
        if (a11yLines != null) {
            for (String line : a11yLines) {
                if (line == null || line.trim().isEmpty()) continue;
                if ("payment_blocked".equals(ShellMindAccessibilityService.classifyGuardState(false, line))) {
                    return true;
                }
            }
        }
        String pkg = packageName != null ? packageName.trim() : "";
        if (!pkg.isEmpty()) {
            AutoStealthGuard.Decision d = AutoStealthGuard.evaluate(pkg, appCategory, appLabel, customProtectedSet);
            if (d.shouldStealth && ("finance".equals(d.category) || "custom".equals(d.category))) {
                return true;
            }
        }
        return false;
    }

    /**
     * 综合决定当前页面是否允许且需要自动启用本地离线中文 OCR 兜底（纯 JVM 可单测）。
     */
    static boolean shouldTriggerOcrFallback(
            String guardState,
            String packageName,
            String appLabel,
            int appCategory,
            Set<String> customProtectedSet,
            boolean manualStealthActive,
            boolean autoStealthActive,
            List<String> a11yLines
    ) {
        if (isSensitivePackageOrScreenForOcr(guardState, packageName, appLabel, appCategory,
                customProtectedSet, manualStealthActive, autoStealthActive, a11yLines)) {
            return false;
        }
        return isTextTooSparseForAccessibilityOnly(a11yLines);
    }

    /**
     * 运行态隐私安全门控：结合无障碍 guardState、AutoStealthGuard 与隐私黑名单，
     * 严禁在敏感支付/银行/密码屏触发本地 OCR。
     */
    static boolean isSensitiveForOcr(Context app, JSONObject snap, String pkg, List<String> a11yLines) {
        String guardState = snap != null ? snap.optString("guardState", "normal") : "normal";
        if ("payment_blocked".equals(guardState)) return true;

        String cleanPkg = pkg != null ? pkg.trim() : "";
        if (cleanPkg.isEmpty() && snap != null) {
            cleanPkg = snap.optString("package", "").trim();
        }
        boolean manualStealth = app != null && AutoStealthGuard.isLevel1ManualStealthActive(app);
        boolean autoStealth = AutoStealthGuard.isAutoStealthCurrentlyActive();
        if (manualStealth || autoStealth) return true;
        if (app != null && !cleanPkg.isEmpty() && ConfigManager.isPackageBlacklisted(app, cleanPkg)) {
            return true;
        }

        String appLabel = "";
        int appCategory = AutoStealthGuard.CATEGORY_UNDEFINED_COMPAT;
        Set<String> customSet = Collections.emptySet();
        if (app != null) {
            customSet = AutoStealthGuard.parseCustomProtectedSet(ConfigManager.getPrivacyBlacklist(app));
            if (!cleanPkg.isEmpty()) {
                try {
                    PackageManager pm = app.getPackageManager();
                    if (pm != null) {
                        ApplicationInfo ai = pm.getApplicationInfo(cleanPkg, 0);
                        if (ai != null) {
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                appCategory = ai.category;
                            }
                            CharSequence cs = pm.getApplicationLabel(ai);
                            if (cs != null) appLabel = cs.toString().trim();
                        }
                    }
                } catch (Throwable ignored) {}
            }
        }
        return isSensitivePackageOrScreenForOcr(
                guardState, cleanPkg, appLabel, appCategory, customSet, manualStealth, autoStealth, a11yLines);
    }

    /**
     * OCR 识字后二次敏感筛查：若自绘画面本身为支付密码弹窗，立刻阻断并清空结果。
     */
    static boolean isOcrResultSensitive(LocalOcrEngine.OcrResult ocrResult) {
        if (ocrResult == null || !ocrResult.ok || ocrResult.compactText.isEmpty()) return false;
        return "payment_blocked".equals(
                ShellMindAccessibilityService.classifyGuardState(false, ocrResult.compactText));
    }

    /**
     * 将本地 OCR 识别出的行与坐标节点按无障碍语义树统一风格去重合入快照 JSON（纯 JVM 可单测）。
     */
    static JSONObject mergeOcrResultIntoSnapshot(JSONObject baseSnap, LocalOcrEngine.OcrResult ocrResult) {
        JSONObject merged = new JSONObject();
        try {
            if (baseSnap != null) {
                java.util.Iterator<String> keys = baseSnap.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    merged.put(k, baseSnap.opt(k));
                }
            }
            JSONArray outNodes = new JSONArray();
            Set<String> seenFp = new LinkedHashSet<>();
            JSONArray existing = baseSnap != null ? baseSnap.optJSONArray("nodes") : null;
            if (existing != null) {
                for (int i = 0; i < existing.length(); i++) {
                    JSONObject n = existing.optJSONObject(i);
                    if (n == null) continue;
                    outNodes.put(n);
                    String fpT = computeCollectFingerprint(n.optString("text", ""));
                    String fpD = computeCollectFingerprint(n.optString("desc", ""));
                    if (!fpT.isEmpty()) seenFp.add(fpT);
                    if (!fpD.isEmpty()) seenFp.add(fpD);
                }
            }
            int addedOcrNodes = 0;
            if (ocrResult != null && ocrResult.ok) {
                JSONObject compact = LocalOcrEngine.toCompactNodesJson(ocrResult);
                JSONArray ocrNodes = compact.optJSONArray("nodes");
                if (ocrNodes != null) {
                    for (int i = 0; i < ocrNodes.length(); i++) {
                        JSONObject on = ocrNodes.optJSONObject(i);
                        if (on == null) continue;
                        String text = normalizeCollectLine(on.optString("text", ""));
                        String fp = computeCollectFingerprint(text);
                        if (fp.isEmpty() || !seenFp.add(fp)) continue;
                        outNodes.put(on);
                        addedOcrNodes++;
                    }
                }
                merged.put("ocrEngine", ocrResult.engineName);
                merged.put("ocrLineCount", ocrResult.lineCount());
                merged.put("ocrElapsedMs", ocrResult.elapsedMs);
            }
            merged.put("nodes", outNodes);
            merged.put("nodeCount", outNodes.length());
            if (addedOcrNodes > 0 || (ocrResult != null && ocrResult.hasReadableText())) {
                merged.put("source", "ocr_fallback");
                merged.put("ocrFallbackUsed", true);
            }
        } catch (Throwable ignored) {}
        return merged;
    }

    static String normalizeCollectLine(String raw) {
        if (raw == null) return "";
        String cleaned = raw.replaceAll("[\\r\\n\\t\\u00A0]+", " ")
                .replaceAll("\\s{2,}", " ")
                .trim();
        if (cleaned.isEmpty()) return "";
        if (cleaned.length() > 180) {
            cleaned = cleaned.substring(0, 180).trim();
        }
        return cleaned;
    }

    static String computeCollectFingerprint(String line) {
        String norm = normalizeCollectLine(line);
        if (norm.isEmpty()) return "";
        return norm.toLowerCase(Locale.ROOT).replaceAll("[\\s\\p{Punct}·•—–]+", "");
    }

    static String decodeBasicXmlEntities(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        String s = raw.replace("&amp;", "&")
                .replace("&lt;", "<")
                .replace("&gt;", ">")
                .replace("&quot;", "\"")
                .replace("&apos;", "'");
        if (s.contains("&#")) {
            Matcher m = Pattern.compile("&#(\\d+);").matcher(s);
            StringBuffer sb = new StringBuffer();
            while (m.find()) {
                try {
                    int cp = Integer.parseInt(m.group(1));
                    if (cp >= 32 && cp <= 0x10FFFF) {
                        m.appendReplacement(sb, Matcher.quoteReplacement(new String(Character.toChars(cp))));
                        continue;
                    }
                } catch (Throwable ignored) {}
                m.appendReplacement(sb, "");
            }
            m.appendTail(sb);
            s = sb.toString();
        }
        return s;
    }

    /**
     * 轻量解析 uiautomator dump XML 中的 text / content-desc 文本节点（纯 JVM 可单测）。
     */
    static List<String> parseUiAutomatorXmlTexts(String xmlContent, int maxLines) {
        List<String> out = new ArrayList<>();
        if (xmlContent == null || xmlContent.trim().isEmpty()) return out;
        int limit = Math.max(1, Math.min(500, maxLines > 0 ? maxLines : 120));
        Matcher m = XML_TEXT_OR_DESC_ATTR.matcher(xmlContent);
        Set<String> pageSeen = new LinkedHashSet<>();
        while (m.find() && out.size() < limit) {
            String decoded = decodeBasicXmlEntities(m.group(1));
            String norm = normalizeCollectLine(decoded);
            if (norm.isEmpty()) continue;
            String fp = computeCollectFingerprint(norm);
            if (!fp.isEmpty() && pageSeen.add(fp)) {
                out.add(norm);
            }
        }
        return out;
    }

    static List<String> extractReadableLinesFromSnapshot(JSONObject snap) {
        List<String> out = new ArrayList<>();
        if (snap == null) return out;
        JSONArray nodes = snap.optJSONArray("nodes");
        if (nodes == null) return out;
        Set<String> seen = new LinkedHashSet<>();
        for (int i = 0; i < nodes.length(); i++) {
            JSONObject n = nodes.optJSONObject(i);
            if (n == null) continue;
            String text = normalizeCollectLine(n.optString("text", ""));
            String desc = normalizeCollectLine(n.optString("desc", ""));
            if (!text.isEmpty()) {
                String fp = computeCollectFingerprint(text);
                if (!fp.isEmpty() && seen.add(fp)) out.add(text);
            }
            if (!desc.isEmpty() && !desc.equals(text)) {
                String fp = computeCollectFingerprint(desc);
                if (!fp.isEmpty() && seen.add(fp)) out.add(desc);
            }
        }
        return out;
    }

    static List<String> parseStopKeywords(JSONObject safeArgs) {
        List<String> out = new ArrayList<>();
        if (safeArgs == null) return out;
        JSONArray arr = safeArgs.optJSONArray("stopKeywords");
        if (arr == null) arr = safeArgs.optJSONArray("stop_keywords");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                String kw = arr.optString(i, "").trim();
                if (!kw.isEmpty()) out.add(kw);
            }
        } else {
            String csv = firstNonEmptyArg(safeArgs, "stopKeywords", "stop_keywords");
            if (!csv.isEmpty()) {
                for (String p : csv.split("[,;，；\\n]+")) {
                    String kw = p != null ? p.trim() : "";
                    if (!kw.isEmpty()) out.add(kw);
                }
            }
        }
        return out;
    }

    static boolean shouldAttachScrollCollectFallbackImage(int uniqueLinesCount, JSONObject safeArgs) {
        boolean explicitInclude = safeArgs != null
                && (safeArgs.optBoolean("includeScreenshot", false)
                || safeArgs.optBoolean("include_screenshot", false)
                || safeArgs.optBoolean("includeImage", false)
                || safeArgs.optBoolean("include_image", false));
        if (explicitInclude) return true;
        if (uniqueLinesCount > 0) return false;
        if (safeArgs != null
                && ((safeArgs.has("includeScreenshot") && !safeArgs.optBoolean("includeScreenshot", false))
                || (safeArgs.has("include_screenshot") && !safeArgs.optBoolean("include_screenshot", false)))) {
            // 仅在显式要求禁止截图时仍可标记 fallbackImageNeeded=true，但默认 0 文本兜底允许附 1 张图
            return false;
        }
        return true;
    }

    /**
     * 端侧批量滚屏去重合并器与触底判定器（纯 JVM 可直接单测，支持无障碍与本地 OCR 兜底融合去重）。
     */
    static final class ScrollCollectAccumulator {
        private final Set<String> seenFingerprints = new LinkedHashSet<>();
        private final List<String> uniqueLines = new ArrayList<>();
        private final List<JSONObject> ocrNodes = new ArrayList<>();
        private final Set<String> seenOcrNodeFingerprints = new LinkedHashSet<>();
        private final int maxTotalLines;
        int pagesScanned = 0;
        int consecutiveNoNewPages = 0;
        boolean reachedBottom = false;
        String stoppedByKeyword = "";
        int ocrFallbackPages = 0;
        int ocrExtractedLines = 0;
        String lastOcrEngine = "";

        ScrollCollectAccumulator(int maxTotalLines) {
            this.maxTotalLines = Math.max(20, Math.min(800, maxTotalLines));
        }

        int mergePage(List<String> pageLines, List<String> stopKeywords) {
            pagesScanned++;
            int added = 0;
            if (pageLines != null) {
                for (String raw : pageLines) {
                    String norm = normalizeCollectLine(raw);
                    if (norm.isEmpty()) continue;
                    String fp = computeCollectFingerprint(norm);
                    if (fp.isEmpty()) continue;
                    if (seenFingerprints.add(fp) && uniqueLines.size() < maxTotalLines) {
                        uniqueLines.add(norm);
                        added++;
                    }
                    if (stoppedByKeyword.isEmpty() && stopKeywords != null && !stopKeywords.isEmpty()) {
                        String lowNorm = norm.toLowerCase(Locale.ROOT);
                        for (String kw : stopKeywords) {
                            if (kw != null && !kw.trim().isEmpty()
                                    && lowNorm.contains(kw.trim().toLowerCase(Locale.ROOT))) {
                                stoppedByKeyword = kw.trim();
                                break;
                            }
                        }
                    }
                }
            }
            if (added == 0) {
                consecutiveNoNewPages++;
                if (consecutiveNoNewPages >= 2) {
                    reachedBottom = true;
                }
            } else {
                consecutiveNoNewPages = 0;
            }
            return added;
        }

        /**
         * 将本页稀疏无障碍文本与本地离线 OCR 识别结果融合去重后喂入累计器，并保留带坐标 OCR 节点摘要。
         */
        int mergePageWithOcrFallback(
                List<String> a11yLines,
                LocalOcrEngine.OcrResult ocrResult,
                List<String> stopKeywords
        ) {
            List<String> combined = new ArrayList<>();
            Set<String> pageSeen = new LinkedHashSet<>();
            if (a11yLines != null) {
                for (String raw : a11yLines) {
                    String norm = normalizeCollectLine(raw);
                    String fp = computeCollectFingerprint(norm);
                    if (!fp.isEmpty() && pageSeen.add(fp)) {
                        combined.add(norm);
                    }
                }
            }
            if (ocrResult != null && ocrResult.hasReadableText()) {
                int ocrUniqueInPage = 0;
                for (LocalOcrEngine.OcrLine line : ocrResult.lines) {
                    if (line == null) continue;
                    String norm = normalizeCollectLine(line.text);
                    String fp = computeCollectFingerprint(norm);
                    if (fp.isEmpty()) continue;
                    if (pageSeen.add(fp)) {
                        combined.add(norm);
                        ocrUniqueInPage++;
                    }
                    if (ocrNodes.size() < 45 && seenOcrNodeFingerprints.add(fp)) {
                        ocrNodes.add(line.toNodeJson());
                    }
                }
                if (ocrUniqueInPage > 0 || (a11yLines == null || a11yLines.isEmpty())) {
                    ocrFallbackPages++;
                    ocrExtractedLines += Math.max(ocrUniqueInPage, ocrResult.lineCount());
                    lastOcrEngine = ocrResult.engineName;
                }
            }
            return mergePage(combined, stopKeywords);
        }

        boolean usedOcrFallback() {
            return ocrFallbackPages > 0 && ocrExtractedLines > 0;
        }

        String resolveSourceLabel() {
            return usedOcrFallback() ? "ocr_fallback" : "accessibility";
        }

        boolean shouldStop() {
            return reachedBottom || !stoppedByKeyword.isEmpty() || uniqueLines.size() >= maxTotalLines;
        }

        int getUniqueLinesCount() {
            return uniqueLines.size();
        }

        JSONArray toItemsJsonArray() {
            JSONArray arr = new JSONArray();
            for (String line : uniqueLines) {
                arr.put(line);
            }
            return arr;
        }

        JSONArray toOcrNodesJsonArray() {
            JSONArray arr = new JSONArray();
            for (JSONObject n : ocrNodes) {
                arr.put(n);
            }
            return arr;
        }

        String toCollectedText() {
            StringBuilder sb = new StringBuilder();
            for (String line : uniqueLines) {
                if (sb.length() > 0) sb.append('\n');
                sb.append(line);
            }
            return sb.toString();
        }
    }

    /**
     * 安全门控：uiautomator dump 默认只能抓取主屏 Display 0，绝不允许在后台副屏（displayId > 0）调用，
     * 防止把用户主屏隐私内容误抓回来冒充副屏结果。
     */
    static boolean isUiAutomatorDumpAllowedForDisplay(int displayId) {
        return displayId <= 0;
    }

    private static List<String> trySupplementViaUiAutomatorDump(PrivilegeExecutor.Mode mode, int displayId) {
        if (!isUiAutomatorDumpAllowedForDisplay(displayId)) {
            return Collections.emptyList();
        }
        if (mode != PrivilegeExecutor.Mode.SHIZUKU && mode != PrivilegeExecutor.Mode.ROOT) {
            return Collections.emptyList();
        }
        String[] paths = {"/data/local/tmp/sm_uidump.xml", "/sdcard/Download/sm_uidump.xml"};
        for (String path : paths) {
            try {
                String dumpOut = PrivilegeExecutor.execute(mode, "uiautomator dump " + path);
                if (dumpOut != null && dumpOut.contains("dumped to")) {
                    String xml = PrivilegeExecutor.execute(mode, "cat " + path);
                    PrivilegeExecutor.execute(mode, "rm -f " + path);
                    List<String> lines = parseUiAutomatorXmlTexts(xml, 160);
                    if (!lines.isEmpty()) {
                        return lines;
                    }
                }
            } catch (Throwable ignored) {}
        }
        return Collections.emptyList();
    }

    private static JSONObject executeBgScrollCollect(Context app, JSONObject safeArgs) throws Exception {
        JSONObject out = new JSONObject();
        String rawApp = firstNonEmptyArg(safeArgs, "app", "packageName", "pkg", "package", "recipeId");
        String pkg = rawApp.isEmpty() ? "" : resolvePackageOrAppName(app, rawApp);
        String query = firstNonEmptyArg(safeArgs, "query", "keyword", "q");
        int maxPages = Math.max(1, Math.min(12, safeArgs.optInt("maxPages", safeArgs.optInt("max_pages", 5))));
        String direction = safeArgs.optString("direction", "down").trim().toLowerCase(Locale.ROOT);
        boolean scrollUp = "up".equals(direction) || "scroll_up".equals(direction);
        List<String> stopKeywords = parseStopKeywords(safeArgs);

        int resolvedDid = safeArgs.optInt("displayId", PrivilegeExecutor.getActiveBgDisplayId());
        if (!rawApp.isEmpty() && !query.isEmpty()) {
            JSONObject searchArgs = new JSONObject(safeArgs.toString());
            searchArgs.put("includeScreenshot", false);
            searchArgs.put("include_screenshot", false);
            JSONObject searchRes = executeMobileOp(app, "bg_search", searchArgs);
            if (!searchRes.optBoolean("ok", false)) {
                return searchRes;
            }
            resolvedDid = searchRes.optInt("displayId", PrivilegeExecutor.getActiveBgDisplayId());
            if (pkg.isEmpty()) pkg = searchRes.optString("packageName", "");
        } else if (resolvedDid <= 0 && !pkg.isEmpty()) {
            resolvedDid = autoBootBgDisplayForOp(app, safeArgs, pkg);
        } else if (resolvedDid <= 0 && rawApp.isEmpty()) {
            resolvedDid = ensureBgDisplayWithAutoRevive(app, 720, 1600, 320);
        }

        final int displayId = resolvedDid;
        if (displayId <= 0) {
            out.put("ok", false);
            out.put("virtualDisplayReady", false);
            out.put("error", "no_active_bg_display");
            out.put("message", "后台自动查看暂未就绪，请先开启手机后台自动操作后再试");
            return out;
        }

        final String finalPkg = pkg;
        final PrivilegeExecutor.Mode mode = resolveBgExecMode();
        final ScrollCollectAccumulator acc = new ScrollCollectAccumulator(360);
        final String[] guardStateHolder = new String[]{"normal"};
        final String[] guardReasonHolder = new String[]{""};
        final String[] detectedPkgHolder = new String[]{finalPkg};

        int bgW = PrivilegeExecutor.getBgDisplayWidth();
        int bgH = PrivilegeExecutor.getBgDisplayHeight();
        int defX = Math.max(100, bgW / 2);
        int lowY = (int) Math.round(bgH * 0.78);
        int highY = (int) Math.round(bgH * 0.24);

        final boolean hasA11yPulse = PrivilegeSeedManager.hasWriteSecureSettings(app);
        final boolean localOcrAvailable = LocalOcrEngine.isAvailable(app);
        if (hasA11yPulse) {
            PrivilegeSeedManager.withAccessibilityPulse(app, 2500, svc -> {
                for (int page = 0; page < maxPages; page++) {
                    JSONObject snap = svc.dumpDisplaySnapshotJson(displayId, finalPkg, 95);
                    String gs = snap.optString("guardState", "normal");
                    String sp = snap.optString("package", "").trim();
                    if (!sp.isEmpty()) detectedPkgHolder[0] = sp;
                    if ("payment_blocked".equals(gs)) {
                        guardStateHolder[0] = gs;
                        guardReasonHolder[0] = snap.optString("guardReason", "支付/密码界面安全冻结");
                        break;
                    }
                    List<String> lines = extractReadableLinesFromSnapshot(snap);
                    // 后台副屏（displayId > 0）严禁回退调用仅抓主屏 Display 0 的 uiautomator dump
                    if (lines.isEmpty() && isUiAutomatorDumpAllowedForDisplay(displayId)) {
                        lines = trySupplementViaUiAutomatorDump(mode, displayId);
                    }
                    boolean sensitiveForOcr = isSensitiveForOcr(app, snap, detectedPkgHolder[0], lines);
                    if (!sensitiveForOcr
                            && isTextTooSparseForAccessibilityOnly(lines)
                            && localOcrAvailable) {
                        String frameB64 = null;
                        try {
                            frameB64 = PrivilegeExecutor.captureBgDisplayJpegBase64(
                                    LocalOcrEngine.DEFAULT_MAX_LONG_SIDE_PX, 80);
                        } catch (Throwable ignored) {}
                        if (frameB64 != null && !frameB64.trim().isEmpty()) {
                            LocalOcrEngine.OcrResult ocrRes = LocalOcrEngine.recognizeJpegBase64Sync(
                                    app, frameB64, bgW, bgH, LocalOcrEngine.recommendedFallbackTimeoutMs());
                            if (isOcrResultSensitive(ocrRes)) {
                                guardStateHolder[0] = "payment_blocked";
                                guardReasonHolder[0] = "离线识字检测到支付/密码敏感画面，已安全中止";
                                break;
                            }
                            acc.mergePageWithOcrFallback(lines, ocrRes, stopKeywords);
                        } else {
                            acc.mergePage(lines, stopKeywords);
                        }
                    } else {
                        acc.mergePage(lines, stopKeywords);
                    }
                    if (acc.shouldStop() || page == maxPages - 1) {
                        break;
                    }
                    int y1 = scrollUp ? highY : lowY;
                    int y2 = scrollUp ? lowY : highY;
                    boolean swiped = svc.dispatchSwipeOnDisplay(displayId, defX, y1, defX, y2, 340);
                    if (!swiped) {
                        PrivilegeExecutor.execute(mode,
                                "input -d " + displayId + " swipe " + defX + " " + y1 + " " + defX + " " + y2 + " 340");
                    }
                    Thread.sleep(420);
                }
                return null;
            });
        } else if (localOcrAvailable
                && !isSensitiveForOcr(app, null, detectedPkgHolder[0], Collections.emptyList())) {
            // 未授无障碍脉冲权限时，对非敏感后台副屏自动走本地离线中文 OCR 逐页去重采集（不回退抓主屏）
            SelfDiagnostics.log("BG_DISPLAY",
                    "bg_scroll_collect using local offline OCR fallback on displayId=" + displayId);
            for (int page = 0; page < maxPages; page++) {
                if (isSensitiveForOcr(app, null, detectedPkgHolder[0], Collections.emptyList())) {
                    break;
                }
                String frameB64 = null;
                try {
                    frameB64 = PrivilegeExecutor.captureBgDisplayJpegBase64(
                            LocalOcrEngine.DEFAULT_MAX_LONG_SIDE_PX, 80);
                } catch (Throwable ignored) {}
                if (frameB64 == null || frameB64.trim().isEmpty()) {
                    acc.mergePage(Collections.emptyList(), stopKeywords);
                } else {
                    LocalOcrEngine.OcrResult ocrRes = LocalOcrEngine.recognizeJpegBase64Sync(
                            app, frameB64, bgW, bgH, LocalOcrEngine.recommendedFallbackTimeoutMs());
                    if (isOcrResultSensitive(ocrRes)) {
                        guardStateHolder[0] = "payment_blocked";
                        guardReasonHolder[0] = "离线识字检测到支付/密码敏感画面，已安全中止";
                        break;
                    }
                    acc.mergePageWithOcrFallback(Collections.emptyList(), ocrRes, stopKeywords);
                }
                if (acc.shouldStop() || page == maxPages - 1) {
                    break;
                }
                int y1 = scrollUp ? highY : lowY;
                int y2 = scrollUp ? lowY : highY;
                PrivilegeExecutor.execute(mode,
                        "input -d " + displayId + " swipe " + defX + " " + y1 + " " + defX + " " + y2 + " 340");
                Thread.sleep(420);
            }
        } else {
            // 后台副屏拿不到无障碍节点且不满足离线 OCR 兜底条件时，绝不回退抓取主屏 Display 0
            SelfDiagnostics.log("BG_DISPLAY",
                    "bg_scroll_collect skipped uiautomator dump on displayId=" + displayId + " (missing pulse a11y)");
        }

        if (!detectedPkgHolder[0].isEmpty()) {
            recordRecentTouchedApp(app, detectedPkgHolder[0], rawApp.equals(detectedPkgHolder[0]) ? "" : rawApp);
        }

        int uniqueCount = acc.getUniqueLinesCount();
        boolean paymentBlocked = "payment_blocked".equals(guardStateHolder[0]);
        boolean fallbackNeeded = !paymentBlocked && uniqueCount == 0;

        out.put("ok", !paymentBlocked);
        out.put("displayId", displayId);
        out.put("packageName", detectedPkgHolder[0]);
        out.put("guardState", guardStateHolder[0]);
        if (!guardReasonHolder[0].isEmpty()) {
            out.put("guardReason", guardReasonHolder[0]);
        }
        out.put("source", acc.resolveSourceLabel());
        out.put("ocrFallbackUsed", acc.usedOcrFallback());
        out.put("ocrFallbackPages", acc.ocrFallbackPages);
        out.put("ocrExtractedLines", acc.ocrExtractedLines);
        if (acc.usedOcrFallback()) {
            out.put("ocrEngine", acc.lastOcrEngine);
            out.put("ocrNodes", acc.toOcrNodesJsonArray());
        }
        out.put("pagesScanned", acc.pagesScanned);
        out.put("uniqueLinesCount", uniqueCount);
        out.put("items", acc.toItemsJsonArray());
        out.put("collectedText", acc.toCollectedText());
        out.put("reachedBottom", acc.reachedBottom);
        if (!acc.stoppedByKeyword.isEmpty()) {
            out.put("stoppedByKeyword", acc.stoppedByKeyword);
        }
        out.put("fallbackImageNeeded", fallbackNeeded);
        if (fallbackNeeded) {
            out.put("accessibilityTreeEmpty", true);
            out.put("mainScreenDumpBlocked", true);
            out.put("suggestedNextAction", "bg_snapshot_or_handoff");
            out.put("message", hasA11yPulse
                    ? "当前后台副屏目标页未提取到可读文字（已跳过抓主屏），建议改用单次 bg_snapshot 或交由机主处理。"
                    : "当前尚未授予后台副屏无障碍脉冲权限且离线识字未提取到文字，为避免错抓主屏已停止采集；建议改用单次 bg_snapshot 或交由机主处理。");
        }

        if (!paymentBlocked && shouldAttachScrollCollectFallbackImage(uniqueCount, safeArgs)) {
            try {
                String b64 = PrivilegeExecutor.captureBgDisplayJpegBase64(1024, 72);
                if (b64 != null && !b64.trim().isEmpty()) {
                    String clean = b64.trim();
                    out.put("imageJpegB64", clean);
                    out.put("screenshotJpegB64", clean);
                    out.put("jpegBase64", clean);
                    out.put("screenshotAttached", true);
                }
            } catch (Throwable ignored) {}
        }
        return out;
    }
}
