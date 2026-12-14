package io.github.shellmind;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 工作台功能模块装配配置与持久化（支持纯 JVM 单元测试）。
 * 管理 5 大功能模块（exo / console / apps / memory / doctor）的显示顺序、收起集合、
 * 平板双栏右侧默认模块、单双栏偏好及吊装动画开关，不改动核心对话模块。
 */
public final class WorkspaceLayoutConfig {

    public static final String PREFS_FILE = "shellmind_cfg";
    public static final String PREF_KEY_LAYOUT_JSON = "shellmind_workspace_layout_v1";

    public static final String MOD_EXO = "exo";
    public static final String MOD_CONSOLE = "console";
    public static final String MOD_APPS = "apps";
    public static final String MOD_MEMORY = "memory";
    public static final String MOD_DOCTOR = "doctor";

    public static final List<String> ALL_MODULES = Collections.unmodifiableList(
            Arrays.asList(MOD_EXO, MOD_CONSOLE, MOD_APPS, MOD_MEMORY, MOD_DOCTOR));

    private final List<String> moduleOrder = new ArrayList<>();
    private final Set<String> hiddenModules = new LinkedHashSet<>();
    private String sideModule = MOD_CONSOLE;
    private String dualPanePref = ScreenLayoutSpec.PREF_AUTO;
    private boolean craneAnimEnabled = true;

    public WorkspaceLayoutConfig() {
        reset();
    }

    public static WorkspaceLayoutConfig defaults() {
        return new WorkspaceLayoutConfig();
    }

    public WorkspaceLayoutConfig copy() {
        WorkspaceLayoutConfig c = new WorkspaceLayoutConfig();
        c.moduleOrder.clear();
        c.moduleOrder.addAll(this.moduleOrder);
        c.hiddenModules.clear();
        c.hiddenModules.addAll(this.hiddenModules);
        c.sideModule = this.sideModule;
        c.dualPanePref = this.dualPanePref;
        c.craneAnimEnabled = this.craneAnimEnabled;
        return c;
    }

    public void reset() {
        moduleOrder.clear();
        moduleOrder.addAll(ALL_MODULES);
        hiddenModules.clear();
        sideModule = MOD_CONSOLE;
        dualPanePref = ScreenLayoutSpec.PREF_AUTO;
        craneAnimEnabled = true;
    }

    public List<String> getModuleOrder() {
        return new ArrayList<>(moduleOrder);
    }

    public Set<String> getHiddenModules() {
        return new LinkedHashSet<>(hiddenModules);
    }

    public List<String> getVisibleModules() {
        List<String> visible = new ArrayList<>();
        for (String id : moduleOrder) {
            if (!hiddenModules.contains(id)) {
                visible.add(id);
            }
        }
        if (visible.isEmpty()) {
            visible.add(MOD_CONSOLE);
        }
        return visible;
    }

    public boolean isModuleVisible(String rawId) {
        String id = normalizeModuleId(rawId);
        return id != null && !hiddenModules.contains(id);
    }

    public String getSideModule() {
        if (sideModule == null || !ALL_MODULES.contains(sideModule) || hiddenModules.contains(sideModule)) {
            return getVisibleModules().get(0);
        }
        return sideModule;
    }

    public String getDualPanePref() {
        return dualPanePref;
    }

    public boolean isCraneAnimEnabled() {
        return craneAnimEnabled;
    }

    public void setCraneAnimEnabled(boolean enabled) {
        this.craneAnimEnabled = enabled;
    }

    /**
     * 将英文 ID 或中文自然语言别名归一化为标准模块 ID，未知返回 null。
     */
    public static String normalizeModuleId(String raw) {
        if (raw == null) return null;
        String clean = raw.trim()
                .replace("🖥", "")
                .replace("🎛", "")
                .replace("🗂", "")
                .replace("📒", "")
                .replace("🩺", "")
                .replace("「", "")
                .replace("」", "")
                .trim();
        if (clean.isEmpty()) return null;
        String low = clean.toLowerCase(Locale.ROOT);

        if (MOD_EXO.equals(low) || "tab_exo".equals(low) || "pc".equals(low) || "desktop".equals(low)
                || clean.contains("电脑联动") || clean.contains("电脑") || clean.contains("联动")) {
            return MOD_EXO;
        }
        if (MOD_CONSOLE.equals(low) || "quick".equals(low) || "controls".equals(low) || "shortcuts".equals(low)
                || clean.contains("快捷操作") || clean.contains("快捷开关") || clean.contains("控制台")
                || clean.equals("快捷") || clean.equals("开关") || clean.contains("系统开关")) {
            return MOD_CONSOLE;
        }
        if (MOD_APPS.equals(low) || "assets".equals(low) || "capabilities".equals(low)
                || "portals".equals(low) || "recipes".equals(low) || "app".equals(low)
                || clean.contains("能力清单") || clean.contains("应用直达") || clean.contains("应用配方")
                || clean.contains("快捷直达") || clean.equals("能力") || clean.equals("直达") || clean.equals("应用")) {
            return MOD_APPS;
        }
        if (MOD_MEMORY.equals(low) || "notes".equals(low) || "memo".equals(low) || "ledger".equals(low)
                || clean.contains("备忘习惯") || clean.contains("备忘") || clean.contains("习惯")
                || clean.contains("记忆") || clean.contains("待办")) {
            return MOD_MEMORY;
        }
        if (MOD_DOCTOR.equals(low) || "health".equals(low) || "permissions".equals(low) || "auth".equals(low)
                || clean.contains("体检授权") || clean.contains("体检") || clean.contains("授权")
                || clean.contains("权限") || clean.contains("诊断")) {
            return MOD_DOCTOR;
        }
        return null;
    }

    /**
     * 归一化单双栏模式（支持中文别名），非法值返回 null。
     */
    public static String parseDualPanePrefStrict(String raw) {
        if (raw == null) return null;
        String clean = raw.trim().toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) return null;
        if (ScreenLayoutSpec.PREF_AUTO.equals(clean) || "自动".equals(clean) || "默认".equals(clean)) {
            return ScreenLayoutSpec.PREF_AUTO;
        }
        if (ScreenLayoutSpec.PREF_DUAL.equals(clean) || "双栏".equals(clean) || "分栏".equals(clean)
                || "左右双栏".equals(clean) || "平板双栏".equals(clean)) {
            return ScreenLayoutSpec.PREF_DUAL;
        }
        if (ScreenLayoutSpec.PREF_SINGLE.equals(clean) || "单栏".equals(clean) || "单页".equals(clean)
                || "全屏".equals(clean)) {
            return ScreenLayoutSpec.PREF_SINGLE;
        }
        return null;
    }

    /**
     * 映射至 MainActivity 内部使用的标签页 ID（兼容既有 "assets" 标签）。
     */
    public static String toMainTabId(String rawModuleId) {
        String id = normalizeModuleId(rawModuleId);
        if (id == null) return "";
        return MOD_APPS.equals(id) ? "assets" : id;
    }

    /**
     * 从 MainActivity 内部标签页 ID 映射回标准模块 ID（"chat" 返回 null）。
     */
    public static String fromMainTabId(String tabId) {
        if (tabId == null || "chat".equalsIgnoreCase(tabId.trim())) return null;
        return normalizeModuleId(tabId);
    }

    public static String getModuleDisplayTitle(String rawId) {
        String id = normalizeModuleId(rawId);
        if (MOD_EXO.equals(id)) return "🖥 电脑联动";
        if (MOD_CONSOLE.equals(id)) return "🎛 快捷操作";
        if (MOD_APPS.equals(id)) return "🗂 能力清单";
        if (MOD_MEMORY.equals(id)) return "📒 备忘习惯";
        if (MOD_DOCTOR.equals(id)) return "🩺 体检授权";
        return rawId != null ? rawId : "";
    }

    public static String getModulePlainName(String rawId) {
        String id = normalizeModuleId(rawId);
        if (MOD_EXO.equals(id)) return "电脑联动";
        if (MOD_CONSOLE.equals(id)) return "快捷操作";
        if (MOD_APPS.equals(id)) return "能力清单";
        if (MOD_MEMORY.equals(id)) return "备忘习惯";
        if (MOD_DOCTOR.equals(id)) return "体检授权";
        return rawId != null ? rawId : "";
    }

    public boolean mountModule(String rawId) {
        return mountModule(rawId, null);
    }

    /**
     * 装入功能模块（从隐藏集合移除），可选指定插入位置（0-based）。
     */
    public boolean mountModule(String rawId, Integer index) {
        String id = normalizeModuleId(rawId);
        if (id == null) return false;
        hiddenModules.remove(id);
        if (index != null) {
            moduleOrder.remove(id);
            int safeIdx = Math.max(0, Math.min(moduleOrder.size(), index));
            moduleOrder.add(safeIdx, id);
        } else if (!moduleOrder.contains(id)) {
            moduleOrder.add(id);
        }
        ensureInvariant();
        return true;
    }

    /**
     * 临时收起功能模块；自动保护至少保留 1 个可见功能模块，防止全部删空。
     */
    public boolean unmountModule(String rawId) {
        String id = normalizeModuleId(rawId);
        if (id == null) return false;
        if (hiddenModules.contains(id)) {
            return true;
        }
        List<String> vis = getVisibleModules();
        if (vis.size() <= 1 && vis.contains(id)) {
            return false;
        }
        hiddenModules.add(id);
        ensureInvariant();
        return true;
    }

    /**
     * 按给定顺序重排模块；未列出的已知模块按原顺序保留在尾部。
     */
    public boolean reorderModules(List<String> rawOrder) {
        if (rawOrder == null || rawOrder.isEmpty()) return false;
        List<String> next = new ArrayList<>();
        for (String raw : rawOrder) {
            String id = normalizeModuleId(raw);
            if (id != null && !next.contains(id)) {
                next.add(id);
            }
        }
        if (next.isEmpty()) return false;
        for (String existing : moduleOrder) {
            if (!next.contains(existing)) {
                next.add(existing);
            }
        }
        for (String std : ALL_MODULES) {
            if (!next.contains(std)) {
                next.add(std);
            }
        }
        moduleOrder.clear();
        moduleOrder.addAll(next);
        ensureInvariant();
        return true;
    }

    /**
     * 设置平板双栏时右侧展示的功能模块，若该模块原本已收起则自动装回。
     */
    public boolean setSideModule(String rawId) {
        String id = normalizeModuleId(rawId);
        if (id == null) return false;
        hiddenModules.remove(id);
        sideModule = id;
        ensureInvariant();
        return true;
    }

    public boolean setDualPanePref(String rawPref) {
        String parsed = parseDualPanePrefStrict(rawPref);
        if (parsed == null) return false;
        dualPanePref = parsed;
        return true;
    }

    private void ensureInvariant() {
        List<String> dedup = new ArrayList<>();
        for (String id : moduleOrder) {
            if (ALL_MODULES.contains(id) && !dedup.contains(id)) {
                dedup.add(id);
            }
        }
        for (String std : ALL_MODULES) {
            if (!dedup.contains(std)) {
                dedup.add(std);
            }
        }
        moduleOrder.clear();
        moduleOrder.addAll(dedup);

        hiddenModules.retainAll(ALL_MODULES);
        if (hiddenModules.size() >= ALL_MODULES.size()) {
            String keep = (sideModule != null && ALL_MODULES.contains(sideModule)) ? sideModule : MOD_CONSOLE;
            hiddenModules.remove(keep);
        }

        if (sideModule == null || !ALL_MODULES.contains(sideModule) || hiddenModules.contains(sideModule)) {
            for (String id : moduleOrder) {
                if (!hiddenModules.contains(id)) {
                    sideModule = id;
                    break;
                }
            }
        }
        dualPanePref = ScreenLayoutSpec.normalizeDualPanePref(dualPanePref);
    }

    public JSONObject toJson() {
        ensureInvariant();
        JSONObject obj = new JSONObject();
        try {
            obj.put("version", 1);
            JSONArray orderArr = new JSONArray();
            for (String id : moduleOrder) orderArr.put(id);
            obj.put("moduleOrder", orderArr);

            JSONArray hiddenArr = new JSONArray();
            for (String id : hiddenModules) hiddenArr.put(id);
            obj.put("hiddenModules", hiddenArr);

            JSONArray visArr = new JSONArray();
            for (String id : getVisibleModules()) visArr.put(id);
            obj.put("visibleModules", visArr);

            obj.put("sideModule", sideModule);
            obj.put("dualPanePref", dualPanePref);
            obj.put("craneAnimEnabled", craneAnimEnabled);
        } catch (Throwable ignored) {}
        return obj;
    }

    public String toJsonString() {
        return toJson().toString();
    }

    public static WorkspaceLayoutConfig fromJson(String jsonStr) {
        WorkspaceLayoutConfig cfg = defaults();
        if (jsonStr == null || jsonStr.trim().isEmpty()) {
            return cfg;
        }
        try {
            JSONObject obj = new JSONObject(jsonStr);
            JSONArray orderArr = obj.optJSONArray("moduleOrder");
            if (orderArr != null && orderArr.length() > 0) {
                List<String> parsedOrder = new ArrayList<>();
                for (int i = 0; i < orderArr.length(); i++) {
                    String norm = normalizeModuleId(orderArr.optString(i, ""));
                    if (norm != null && !parsedOrder.contains(norm)) {
                        parsedOrder.add(norm);
                    }
                }
                if (!parsedOrder.isEmpty()) {
                    cfg.moduleOrder.clear();
                    cfg.moduleOrder.addAll(parsedOrder);
                }
            }

            JSONArray hiddenArr = obj.optJSONArray("hiddenModules");
            cfg.hiddenModules.clear();
            if (hiddenArr != null) {
                for (int i = 0; i < hiddenArr.length(); i++) {
                    String norm = normalizeModuleId(hiddenArr.optString(i, ""));
                    if (norm != null) {
                        cfg.hiddenModules.add(norm);
                    }
                }
            }

            String side = normalizeModuleId(obj.optString("sideModule", ""));
            if (side != null) {
                cfg.sideModule = side;
            }
            cfg.dualPanePref = ScreenLayoutSpec.normalizeDualPanePref(
                    obj.optString("dualPanePref", ScreenLayoutSpec.PREF_AUTO));
            cfg.craneAnimEnabled = obj.optBoolean("craneAnimEnabled", true);
            cfg.ensureInvariant();
        } catch (Throwable ignored) {
            return defaults();
        }
        return cfg;
    }

    public static WorkspaceLayoutConfig load(Context ctx) {
        if (ctx == null) return defaults();
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
            return fromJson(sp.getString(PREF_KEY_LAYOUT_JSON, ""));
        } catch (Throwable ignored) {
            return defaults();
        }
    }

    public static void save(Context ctx, WorkspaceLayoutConfig cfg) {
        if (ctx == null || cfg == null) return;
        try {
            SharedPreferences sp = ctx.getApplicationContext().getSharedPreferences(PREFS_FILE, Context.MODE_PRIVATE);
            sp.edit().putString(PREF_KEY_LAYOUT_JSON, cfg.toJsonString()).apply();
        } catch (Throwable ignored) {}
    }
}
