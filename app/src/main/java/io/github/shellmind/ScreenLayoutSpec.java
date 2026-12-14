package io.github.shellmind;

import org.json.JSONObject;

import java.util.Locale;

/**
 * 实时窗口自适应布局规格计算器（纯 Java，支持纯 JVM 单元测试）。
 * 不硬编码设备分档阈值，直接依据当前应用窗口实时像素宽高、屏幕密度、系统字体缩放
 * 与本机字体实测字符宽度（measuredCharWidthPx）进行物理除法推导，
 * 自然覆盖不同厂商字体（如 HarmonyOS Sans）、系统粗体、1.0x~1.5x 大字体与多窗分屏。
 */
public final class ScreenLayoutSpec {

    public static final String MODE_DUAL_PANE = "dual_pane";
    public static final String MODE_WIDE_GRID = "wide_grid";
    public static final String MODE_COMPACT = "compact";
    public static final String MODE_STANDARD = "standard";

    public static final String PREF_AUTO = "auto";
    public static final String PREF_DUAL = "dual";
    public static final String PREF_SINGLE = "single";

    public static final float DUAL_LEFT_WEIGHT = 0.46f;
    public static final float DUAL_RIGHT_WEIGHT = 0.54f;

    public final int windowWidthPx;
    public final int windowHeightPx;
    public final float density;
    public final float measuredCharWidthPx;
    public final float charDp;

    public final int widthDp;
    public final int heightDp;
    public final float fontScale;
    public final String dualPanePref;

    public final String mode;
    public final boolean dualPane;
    public final boolean canToggleDualPane;
    public final boolean narrowWidth;
    public final int tabCols;
    public final int cardCols;
    public final boolean compactTopBar;
    public final int chatMaxWidthDp;
    public final float leftPaneWeight;
    public final float rightPaneWeight;

    private ScreenLayoutSpec(
            int windowWidthPx,
            int windowHeightPx,
            float density,
            float measuredCharWidthPx,
            float charDp,
            int widthDp,
            int heightDp,
            float fontScale,
            String dualPanePref,
            String mode,
            boolean dualPane,
            boolean canToggleDualPane,
            boolean narrowWidth,
            int tabCols,
            int cardCols,
            boolean compactTopBar,
            int chatMaxWidthDp,
            float leftPaneWeight,
            float rightPaneWeight
    ) {
        this.windowWidthPx = windowWidthPx;
        this.windowHeightPx = windowHeightPx;
        this.density = density;
        this.measuredCharWidthPx = measuredCharWidthPx;
        this.charDp = charDp;
        this.widthDp = widthDp;
        this.heightDp = heightDp;
        this.fontScale = fontScale;
        this.dualPanePref = dualPanePref;
        this.mode = mode;
        this.dualPane = dualPane;
        this.canToggleDualPane = canToggleDualPane;
        this.narrowWidth = narrowWidth;
        this.tabCols = tabCols;
        this.cardCols = cardCols;
        this.compactTopBar = compactTopBar;
        this.chatMaxWidthDp = chatMaxWidthDp;
        this.leftPaneWeight = leftPaneWeight;
        this.rightPaneWeight = rightPaneWeight;
    }

    public static String normalizeDualPanePref(String raw) {
        if (raw == null) return PREF_AUTO;
        String clean = raw.trim().toLowerCase(Locale.ROOT);
        if (clean.isEmpty()) return PREF_AUTO;
        if (PREF_SINGLE.equals(clean) || "单栏".equals(clean) || "单页".equals(clean) || "全屏".equals(clean)) {
            return PREF_SINGLE;
        }
        if (PREF_DUAL.equals(clean) || "双栏".equals(clean) || "分栏".equals(clean)
                || "左右双栏".equals(clean) || "平板双栏".equals(clean)) {
            return PREF_DUAL;
        }
        return PREF_AUTO;
    }

    /**
     * 按本机实时窗口像素、屏幕密度、字体缩放与实测标准汉字宽度推导布局规格。
     *
     * @param windowWidthPx       实时可用窗口宽（px）
     * @param windowHeightPx      实时可用窗口高（px）
     * @param density             屏幕逻辑密度（DisplayMetrics.density）
     * @param fontScale           系统字体缩放（Configuration.fontScale）
     * @param measuredCharWidthPx 本机 TextPaint 实测 14sp 标准汉字宽度（px）；<= 0 时按 14f * density * fontScale 估算
     * @param dualPanePref        用户单/双栏偏好（auto / dual / single）
     */
    public static ScreenLayoutSpec computeFromMetrics(
            int windowWidthPx,
            int windowHeightPx,
            float density,
            float fontScale,
            float measuredCharWidthPx,
            String dualPanePref
    ) {
        int safeWPx = Math.max(1, windowWidthPx);
        int safeHPx = Math.max(1, windowHeightPx);
        float safeDensity = density > 0.1f ? density : 1.0f;
        float safeFont = fontScale > 0.1f ? fontScale : 1.0f;
        float safeMeasuredCharPx = measuredCharWidthPx > 0.5f
                ? measuredCharWidthPx
                : (14f * safeDensity * safeFont);
        String normPref = normalizeDualPanePref(dualPanePref);

        float widthDpF = safeWPx / safeDensity;
        float heightDpF = safeHPx / safeDensity;
        int widthDp = Math.max(1, Math.round(widthDpF));
        int heightDp = Math.max(1, Math.round(heightDpF));
        float charDp = Math.max(4f, safeMeasuredCharPx / safeDensity);

        // 1. 导航列数：按单标签舒适宽度自然排布
        float tabNeedDp = charDp * 7.2f + 16f;
        int fitCols = (int) Math.floor(widthDpF / tabNeedDp);
        final int tabCols;
        if (fitCols >= 6) {
            tabCols = 6;
        } else if (fitCols >= 3) {
            tabCols = 3;
        } else if (fitCols >= 2) {
            tabCols = 2;
        } else {
            tabCols = 1;
        }

        // 2. 是否开左右双栏：按左栏对话 + 右栏功能区舒适最小宽度与纵向最低可读高度推导
        float leftMinDp = charDp * 22f + 44f;
        float rightMinDp = charDp * 24f + 48f;
        float dualMinWidthDp = leftMinDp + rightMinDp;
        float minDualHeightDp = charDp * 24f + 44f;

        boolean autoDualEligible = widthDpF >= dualMinWidthDp && heightDpF >= minDualHeightDp;
        boolean manualDualEligible = widthDpF >= dualMinWidthDp * 0.85f
                && heightDpF >= minDualHeightDp * 0.9f;

        final boolean dualPane;
        if (PREF_SINGLE.equals(normPref)) {
            dualPane = false;
        } else if (PREF_DUAL.equals(normPref)) {
            dualPane = manualDualEligible;
        } else {
            dualPane = autoDualEligible;
        }

        float leftWeight = dualPane ? DUAL_LEFT_WEIGHT : 1.0f;
        float rightWeight = dualPane ? DUAL_RIGHT_WEIGHT : 1.0f;

        // 3. 卡片/直达网格列数：按当前功能面板实际可用宽度除以单卡舒适宽度
        float cardMinDp = charDp * 20f + 48f;
        float panelWidthDp = dualPane ? (widthDpF * rightWeight) : widthDpF;
        int cardCols = Math.max(1, Math.min(3, (int) Math.floor(panelWidthDp / cardMinDp)));

        // 4. 紧凑顶栏：按顶栏+导航区估算高度占可用高度比例，或横向容纳字数极窄自动开启
        float topBarDp = charDp * 2.8f + 12f;
        float tabRowDp = charDp * 2.4f + 12f;
        int tabRows = Math.max(1, (6 + tabCols - 1) / tabCols);
        float estChromeDp = topBarDp + tabRows * tabRowDp;
        boolean narrowWidth = widthDpF < charDp * 23f;
        boolean compactTopBar = (estChromeDp / heightDpF > 0.28f) || narrowWidth;

        // 5. 宽屏单栏聊天限宽：防超长横行阅读疲劳
        int chatMaxWidthDp = (!dualPane && widthDpF > charDp * 48f)
                ? Math.round(charDp * 48f)
                : 0;

        // 6. 实测布局形态标签
        final String mode;
        if (dualPane) {
            mode = MODE_DUAL_PANE;
        } else if (cardCols >= 2) {
            mode = MODE_WIDE_GRID;
        } else if (compactTopBar) {
            mode = MODE_COMPACT;
        } else {
            mode = MODE_STANDARD;
        }

        return new ScreenLayoutSpec(
                safeWPx,
                safeHPx,
                safeDensity,
                safeMeasuredCharPx,
                charDp,
                widthDp,
                heightDp,
                safeFont,
                normPref,
                mode,
                dualPane,
                manualDualEligible,
                narrowWidth,
                tabCols,
                cardCols,
                compactTopBar,
                chatMaxWidthDp,
                leftWeight,
                rightWeight
        );
    }

    /**
     * 便捷重载：在已有逻辑宽高（dp）与字体缩放时按默认标准字宽推导布局规格。
     */
    public static ScreenLayoutSpec compute(int widthDp, int heightDp, float fontScale, String dualPanePref) {
        return computeFromMetrics(
                Math.max(1, widthDp),
                Math.max(1, heightDp),
                1.0f,
                fontScale,
                0f,
                dualPanePref
        );
    }

    /**
     * 保留当前窗口实测像素、密度与字宽，仅替换单/双栏偏好后重新推导。
     */
    public ScreenLayoutSpec withDualPanePref(String nextDualPanePref) {
        return computeFromMetrics(
                windowWidthPx,
                windowHeightPx,
                density,
                fontScale,
                measuredCharWidthPx,
                nextDualPanePref
        );
    }

    /**
     * 当前窗口在当前字号下是否允许用户手动切换单/双栏。
     */
    public boolean supportsDualPaneToggle() {
        return canToggleDualPane;
    }

    /**
     * 判断两次计算的布局规格是否处于同一结构桶，避免微小像素抖动触发重复重绘。
     */
    public boolean equalsBucket(ScreenLayoutSpec other) {
        if (other == null) return false;
        return mode.equals(other.mode)
                && dualPane == other.dualPane
                && canToggleDualPane == other.canToggleDualPane
                && narrowWidth == other.narrowWidth
                && tabCols == other.tabCols
                && cardCols == other.cardCols
                && compactTopBar == other.compactTopBar
                && chatMaxWidthDp == other.chatMaxWidthDp
                && dualPanePref.equals(other.dualPanePref);
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("windowWidthPx", windowWidthPx);
            o.put("windowHeightPx", windowHeightPx);
            o.put("density", Math.round(density * 100f) / 100f);
            o.put("measuredCharWidthPx", Math.round(measuredCharWidthPx * 100f) / 100f);
            o.put("charDp", Math.round(charDp * 100f) / 100f);
            o.put("widthDp", widthDp);
            o.put("heightDp", heightDp);
            o.put("fontScale", Math.round(fontScale * 100f) / 100f);
            o.put("dualPanePref", dualPanePref);
            o.put("mode", mode);
            o.put("dualPane", dualPane);
            o.put("canToggleDualPane", canToggleDualPane);
            o.put("narrowWidth", narrowWidth);
            o.put("tabCols", tabCols);
            o.put("cardCols", cardCols);
            o.put("compactTopBar", compactTopBar);
            o.put("chatMaxWidthDp", chatMaxWidthDp);
            o.put("leftPaneWeight", leftPaneWeight);
            o.put("rightPaneWeight", rightPaneWeight);
        } catch (Throwable ignored) {}
        return o;
    }

    @Override
    public String toString() {
        return "ScreenLayoutSpec{" + widthDp + "x" + heightDp + "dp"
                + ", charDp=" + (Math.round(charDp * 10f) / 10f)
                + ", mode=" + mode
                + ", dualPane=" + dualPane
                + ", tabCols=" + tabCols
                + ", cardCols=" + cardCols
                + ", compactTopBar=" + compactTopBar
                + ", chatMaxWidthDp=" + chatMaxWidthDp
                + ", pref=" + dualPanePref + '}';
    }
}
