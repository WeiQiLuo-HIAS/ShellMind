package io.github.shellmind;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Color;

import org.json.JSONObject;

import java.util.Locale;

/**
 * ShellMind 4.0 极简亮暗双态主题引擎：
 * - 默认跟随系统亮/暗模式（uiMode），支持抽屉底部一键切换亮/暗；
 * - 严格执行极简克制色板与黑白反色主按钮，仅在状态点、确认与真实错误上使用低噪语义色；
 * - 100% 向后兼容既有自定义 JSON 补丁与持久化字段。
 */
public class ThemeManager {

    public static final String MODE_SYSTEM = "system";
    public static final String MODE_LIGHT = "light";
    public static final String MODE_DARK = "dark";

    // 定稿亮色色板
    public static final String LIGHT_BG = "#FFFFFF";
    public static final String LIGHT_SURFACE = "#F7F7F8";
    public static final String LIGHT_INPUT_BG = "#F2F3F5";
    public static final String LIGHT_TEXT = "#111214";
    public static final String LIGHT_TEXT_SUB = "#666A73";
    public static final String LIGHT_TEXT_MUTED = "#9499A3";
    public static final String LIGHT_BORDER = "#E6E8EC";
    public static final String LIGHT_BORDER_STRONG = "#D5D9E0";
    public static final String LIGHT_PRIMARY_BG = "#111214";
    public static final String LIGHT_PRIMARY_FG = "#FFFFFF";

    // 定稿暗色色板
    public static final String DARK_BG = "#111215";
    public static final String DARK_SURFACE = "#181A1F";
    public static final String DARK_INPUT_BG = "#1F2228";
    public static final String DARK_TEXT = "#F2F3F5";
    public static final String DARK_TEXT_SUB = "#8D93A0";
    public static final String DARK_TEXT_MUTED = "#646A76";
    public static final String DARK_BORDER = "#272B33";
    public static final String DARK_BORDER_STRONG = "#353A45";
    public static final String DARK_PRIMARY_BG = "#F2F3F5";
    public static final String DARK_PRIMARY_FG = "#111215";

    // 极克制语义色（仅用于状态点、成功确认、提醒、撤回与真实错误）
    public static final String SEMANTIC_GREEN = "#22A06B";
    public static final String SEMANTIC_GREEN_TEXT_LIGHT = "#16794F";
    public static final String SEMANTIC_GREEN_TEXT_DARK = "#3DD696";
    public static final String SEMANTIC_GREEN_SOFT_LIGHT = "#1A22A06B";
    public static final String SEMANTIC_GREEN_SOFT_DARK = "#2922A06B";

    public static final String SEMANTIC_AMBER = "#D97706";
    public static final String SEMANTIC_AMBER_TEXT_LIGHT = "#B45309";
    public static final String SEMANTIC_AMBER_TEXT_DARK = "#F59E0B";
    public static final String SEMANTIC_AMBER_SOFT_LIGHT = "#1AD97706";
    public static final String SEMANTIC_AMBER_SOFT_DARK = "#29D97706";

    public static final String SEMANTIC_RED = "#DC2626";
    public static final String SEMANTIC_RED_TEXT_LIGHT = "#B91C1C";
    public static final String SEMANTIC_RED_TEXT_DARK = "#F87171";
    public static final String SEMANTIC_RED_SOFT_LIGHT = "#17DC2626";
    public static final String SEMANTIC_RED_SOFT_DARK = "#29DC2626";

    public static final String[] PRESET_NAMES = {
            "跟随系统（推荐）",
            "极简亮色",
            "极简暗色"
    };

    public final String name;
    public final String bg;
    public final String surface;
    public final String card;
    public final String userCard;
    public final String border;
    public final String borderStrong;
    public final String inputBg;
    public final String accent;
    public final String textPrimary;
    public final String textSecondary;
    public final String textMuted;
    public final String primaryBtnBg;
    public final String primaryBtnFg;
    public final boolean isDark;
    public final int cornerRadiusDp;
    public final float fontScale;

    public ThemeManager(
            String name,
            String bg,
            String surface,
            String card,
            String userCard,
            String border,
            String accent,
            int cornerRadiusDp,
            float fontScale
    ) {
        this(name, bg, surface, card, userCard, border, accent,
                inferIsDarkHex(bg), null, null, null, null, null, null, null,
                cornerRadiusDp, fontScale);
    }

    public ThemeManager(
            String name,
            String bg,
            String surface,
            String card,
            String userCard,
            String border,
            String accent,
            boolean isDark,
            String borderStrong,
            String inputBg,
            String textPrimary,
            String textSecondary,
            String textMuted,
            String primaryBtnBg,
            String primaryBtnFg,
            int cornerRadiusDp,
            float fontScale
    ) {
        this.isDark = isDark;
        this.name = name != null && !name.isEmpty() ? name : (isDark ? "极简暗色" : "极简亮色");
        this.bg = normalizeHex(bg, isDark ? DARK_BG : LIGHT_BG);
        this.surface = normalizeHex(surface, isDark ? DARK_SURFACE : LIGHT_SURFACE);
        this.card = normalizeHex(card, isDark ? DARK_SURFACE : LIGHT_SURFACE);
        this.userCard = normalizeHex(userCard, isDark ? DARK_INPUT_BG : LIGHT_INPUT_BG);
        this.border = normalizeHex(border, isDark ? DARK_BORDER : LIGHT_BORDER);
        this.borderStrong = normalizeHex(borderStrong, isDark ? DARK_BORDER_STRONG : LIGHT_BORDER_STRONG);
        this.inputBg = normalizeHex(inputBg, isDark ? DARK_INPUT_BG : LIGHT_INPUT_BG);
        this.accent = normalizeHex(accent, isDark ? DARK_PRIMARY_BG : LIGHT_PRIMARY_BG);
        this.textPrimary = normalizeHex(textPrimary, isDark ? DARK_TEXT : LIGHT_TEXT);
        this.textSecondary = normalizeHex(textSecondary, isDark ? DARK_TEXT_SUB : LIGHT_TEXT_SUB);
        this.textMuted = normalizeHex(textMuted, isDark ? DARK_TEXT_MUTED : LIGHT_TEXT_MUTED);
        this.primaryBtnBg = normalizeHex(primaryBtnBg, isDark ? DARK_PRIMARY_BG : LIGHT_PRIMARY_BG);
        this.primaryBtnFg = normalizeHex(primaryBtnFg, isDark ? DARK_PRIMARY_FG : LIGHT_PRIMARY_FG);
        this.cornerRadiusDp = Math.max(4, Math.min(24, cornerRadiusDp));
        this.fontScale = Math.max(0.85f, Math.min(1.30f, fontScale));
    }

    public static ThemeManager lightPalette() {
        return new ThemeManager(
                "极简亮色",
                LIGHT_BG,
                LIGHT_SURFACE,
                LIGHT_SURFACE,
                LIGHT_INPUT_BG,
                LIGHT_BORDER,
                LIGHT_PRIMARY_BG,
                false,
                LIGHT_BORDER_STRONG,
                LIGHT_INPUT_BG,
                LIGHT_TEXT,
                LIGHT_TEXT_SUB,
                LIGHT_TEXT_MUTED,
                LIGHT_PRIMARY_BG,
                LIGHT_PRIMARY_FG,
                16,
                1.0f
        );
    }

    public static ThemeManager darkPalette() {
        return new ThemeManager(
                "极简暗色",
                DARK_BG,
                DARK_SURFACE,
                DARK_SURFACE,
                DARK_INPUT_BG,
                DARK_BORDER,
                DARK_PRIMARY_BG,
                true,
                DARK_BORDER_STRONG,
                DARK_INPUT_BG,
                DARK_TEXT,
                DARK_TEXT_SUB,
                DARK_TEXT_MUTED,
                DARK_PRIMARY_BG,
                DARK_PRIMARY_FG,
                16,
                1.0f
        );
    }

    public static String normalizeThemeMode(String raw) {
        if (raw == null) return MODE_SYSTEM;
        String low = raw.trim().toLowerCase(Locale.ROOT);
        if (MODE_LIGHT.equals(low) || "亮色".equals(low) || "浅色".equals(low)) return MODE_LIGHT;
        if (MODE_DARK.equals(low) || "暗色".equals(low) || "深色".equals(low)) return MODE_DARK;
        return MODE_SYSTEM;
    }

    public static ThemeManager resolveForUiMode(String mode, boolean systemDark) {
        String norm = normalizeThemeMode(mode);
        if (MODE_LIGHT.equals(norm)) return lightPalette();
        if (MODE_DARK.equals(norm)) return darkPalette();
        return systemDark ? darkPalette() : lightPalette();
    }

    public static boolean isSystemDark(Context ctx) {
        if (ctx == null) return false;
        try {
            Configuration cfg = ctx.getResources() != null ? ctx.getResources().getConfiguration() : null;
            if (cfg == null) return false;
            return (cfg.uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static String getThemeMode(Context ctx) {
        if (ctx == null) return MODE_SYSTEM;
        SharedPreferences sp = ctx.getSharedPreferences("shellmind_cfg", Context.MODE_PRIVATE);
        if (sp == null) return MODE_SYSTEM;
        return normalizeThemeMode(sp.getString("theme_mode", MODE_SYSTEM));
    }

    public static void setThemeMode(Context ctx, String mode) {
        if (ctx == null) return;
        String norm = normalizeThemeMode(mode);
        int preset = MODE_LIGHT.equals(norm) ? 1 : (MODE_DARK.equals(norm) ? 2 : 0);
        ctx.getSharedPreferences("shellmind_cfg", Context.MODE_PRIVATE)
                .edit()
                .putString("theme_mode", norm)
                .putInt("theme_preset", preset)
                .apply();
    }

    public static ThemeManager toggleLightDark(Context ctx) {
        ThemeManager cur = load(ctx);
        String nextMode = cur.isDark ? MODE_LIGHT : MODE_DARK;
        setThemeMode(ctx, nextMode);
        return load(ctx);
    }

    public static String describeThemeMode(Context ctx) {
        String mode = getThemeMode(ctx);
        if (MODE_LIGHT.equals(mode)) return "亮色";
        if (MODE_DARK.equals(mode)) return "暗色";
        return isSystemDark(ctx) ? "跟随系统（暗色）" : "跟随系统（亮色）";
    }

    public static ThemeManager fromPreset(int preset) {
        if (preset == 1) {
            return lightPalette();
        }
        if (preset == 2) {
            return darkPalette();
        }
        return lightPalette();
    }

    public static ThemeManager load(Context ctx) {
        if (ctx == null) return lightPalette();
        SharedPreferences sp = ctx.getSharedPreferences("shellmind_cfg", Context.MODE_PRIVATE);
        if (sp == null) return resolveForUiMode(MODE_SYSTEM, isSystemDark(ctx));
        int preset = sp.getInt("theme_preset", 0);
        String mode = normalizeThemeMode(sp.getString("theme_mode", MODE_SYSTEM));
        ThemeManager base = resolveForUiMode(mode, isSystemDark(ctx));
        if (preset == -1) {
            String raw = sp.getString("theme_json", "");
            if (!raw.isEmpty()) {
                try {
                    return fromJson(new JSONObject(raw), base);
                } catch (Exception ignored) {}
            }
        }
        if (preset == 1) return lightPalette();
        if (preset == 2) return darkPalette();
        return base;
    }

    public static void savePreset(Context ctx, int preset) {
        if (ctx == null) return;
        if (preset == 1) {
            setThemeMode(ctx, MODE_LIGHT);
        } else if (preset == 2) {
            setThemeMode(ctx, MODE_DARK);
        } else {
            setThemeMode(ctx, MODE_SYSTEM);
        }
    }

    public static ThemeManager applyPatchAndSave(Context ctx, JSONObject patch) {
        ThemeManager base = load(ctx);
        if (patch != null && patch.has("mode") && !patch.isNull("mode")) {
            String mode = normalizeThemeMode(patch.optString("mode", MODE_SYSTEM));
            setThemeMode(ctx, mode);
            if (patch.length() == 1) {
                return load(ctx);
            }
            base = load(ctx);
        }
        ThemeManager updated = fromJson(patch, base);
        if (ctx != null) {
            ctx.getSharedPreferences("shellmind_cfg", Context.MODE_PRIVATE)
                    .edit()
                    .putInt("theme_preset", -1)
                    .putString("theme_json", updated.toJsonString())
                    .apply();
        }
        return updated;
    }

    public String greenTextHex() {
        return isDark ? SEMANTIC_GREEN_TEXT_DARK : SEMANTIC_GREEN_TEXT_LIGHT;
    }

    public String greenSoftHex() {
        return isDark ? SEMANTIC_GREEN_SOFT_DARK : SEMANTIC_GREEN_SOFT_LIGHT;
    }

    public String amberTextHex() {
        return isDark ? SEMANTIC_AMBER_TEXT_DARK : SEMANTIC_AMBER_TEXT_LIGHT;
    }

    public String amberSoftHex() {
        return isDark ? SEMANTIC_AMBER_SOFT_DARK : SEMANTIC_AMBER_SOFT_LIGHT;
    }

    public String redTextHex() {
        return isDark ? SEMANTIC_RED_TEXT_DARK : SEMANTIC_RED_TEXT_LIGHT;
    }

    public String redSoftHex() {
        return isDark ? SEMANTIC_RED_SOFT_DARK : SEMANTIC_RED_SOFT_LIGHT;
    }

    public String scrimHex() {
        return isDark ? "#8A000000" : "#52111214";
    }

    private static String optNonNullString(JSONObject obj, String key, String fallback) {
        if (obj == null || !obj.has(key) || obj.isNull(key)) return fallback;
        String v = obj.optString(key, "").trim();
        return v.isEmpty() ? fallback : v;
    }

    public static ThemeManager fromJson(JSONObject obj, ThemeManager fallback) {
        ThemeManager safeBase = fallback != null ? fallback : lightPalette();
        if (obj == null) return safeBase;
        String nextBg = normalizeHex(optNonNullString(obj, "bg", safeBase.bg), safeBase.bg);
        boolean nextDark = obj.has("isDark") && !obj.isNull("isDark")
                ? obj.optBoolean("isDark", inferIsDarkHex(nextBg))
                : (nextBg.equals(safeBase.bg) ? safeBase.isDark : inferIsDarkHex(nextBg));
        ThemeManager paletteFallback = nextDark ? darkPalette() : lightPalette();
        boolean switchedPolarity = nextDark != safeBase.isDark;
        return new ThemeManager(
                optNonNullString(obj, "name", safeBase.name),
                nextBg,
                optNonNullString(obj, "surface", switchedPolarity ? paletteFallback.surface : safeBase.surface),
                optNonNullString(obj, "card", switchedPolarity ? paletteFallback.card : safeBase.card),
                optNonNullString(obj, "userCard", switchedPolarity ? paletteFallback.userCard : safeBase.userCard),
                optNonNullString(obj, "border", switchedPolarity ? paletteFallback.border : safeBase.border),
                optNonNullString(obj, "accent", switchedPolarity ? paletteFallback.accent : safeBase.accent),
                nextDark,
                optNonNullString(obj, "borderStrong", switchedPolarity ? paletteFallback.borderStrong : safeBase.borderStrong),
                optNonNullString(obj, "inputBg", switchedPolarity ? paletteFallback.inputBg : safeBase.inputBg),
                optNonNullString(obj, "textPrimary", switchedPolarity ? paletteFallback.textPrimary : safeBase.textPrimary),
                optNonNullString(obj, "textSecondary", switchedPolarity ? paletteFallback.textSecondary : safeBase.textSecondary),
                optNonNullString(obj, "textMuted", switchedPolarity ? paletteFallback.textMuted : safeBase.textMuted),
                optNonNullString(obj, "primaryBtnBg", switchedPolarity ? paletteFallback.primaryBtnBg : safeBase.primaryBtnBg),
                optNonNullString(obj, "primaryBtnFg", switchedPolarity ? paletteFallback.primaryBtnFg : safeBase.primaryBtnFg),
                obj.has("cornerRadiusDp") && !obj.isNull("cornerRadiusDp") ? obj.optInt("cornerRadiusDp", safeBase.cornerRadiusDp) : safeBase.cornerRadiusDp,
                obj.has("fontScale") && !obj.isNull("fontScale") ? (float) obj.optDouble("fontScale", safeBase.fontScale) : safeBase.fontScale
        );
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("isDark", isDark);
            o.put("bg", bg);
            o.put("surface", surface);
            o.put("card", card);
            o.put("userCard", userCard);
            o.put("border", border);
            o.put("borderStrong", borderStrong);
            o.put("inputBg", inputBg);
            o.put("accent", accent);
            o.put("textPrimary", textPrimary);
            o.put("textSecondary", textSecondary);
            o.put("textMuted", textMuted);
            o.put("primaryBtnBg", primaryBtnBg);
            o.put("primaryBtnFg", primaryBtnFg);
            o.put("cornerRadiusDp", cornerRadiusDp);
            o.put("fontScale", Math.round(fontScale * 100.0) / 100.0);
        } catch (Exception ignored) {}
        return o;
    }

    public String toJsonString() {
        try {
            return toJson().toString(2);
        } catch (Exception e) {
            return toJson().toString();
        }
    }

    static boolean inferIsDarkHex(String hex) {
        String norm = normalizeHex(hex, LIGHT_BG);
        try {
            String rgb = norm.length() == 9 ? norm.substring(3) : norm.substring(1);
            int r = Integer.parseInt(rgb.substring(0, 2), 16);
            int g = Integer.parseInt(rgb.substring(2, 4), 16);
            int b = Integer.parseInt(rgb.substring(4, 6), 16);
            double lum = (0.299 * r + 0.587 * g + 0.114 * b);
            return lum < 128.0;
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static int parseColorSafe(String hex, int fallbackColor) {
        try {
            return Color.parseColor(hex);
        } catch (Exception e) {
            return fallbackColor;
        }
    }

    public static String normalizeHex(String raw, String fallback) {
        if (raw == null) return fallback;
        String s = raw.trim();
        if (s.isEmpty()) return fallback;
        if (!s.startsWith("#")) s = "#" + s;
        if (s.matches("^#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$")) {
            return s.toUpperCase(Locale.ROOT);
        }
        return fallback;
    }
}
