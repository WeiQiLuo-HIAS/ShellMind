package io.github.shellmind;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Looper;
import android.text.Layout;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewParent;
import android.widget.AbsListView;
import android.widget.AdapterView;
import android.widget.Button;
import android.widget.EditText;
import android.widget.HorizontalScrollView;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * 零视觉 Token 本机 UI 几何排版自检器 (UiLayoutInspector v2.5)：
 * 1. 遍历当前前台 Activity 的 View 树，检测 CLIPPED_Y / CLIPPED_X / ELLIPSIZED / PARENT_CLIPPED 四类裁切与截断；
 * 2. 保留 inspectCurrentActivityJson 供 AI 工具调用向下兼容；
 * 3. 提供 inspectAllTabsSummary 全 6 页轮扫与大白话汇总（先扫当前可见页，绝不在扫描前误切页）。
 */
public class UiLayoutInspector {

    public interface TabSwitchRunner {
        void switchToTab(String tabId);
    }

    public interface AllTabsSummaryCallback {
        void onComplete(String humanSummary, List<TabReport> reports);
    }

    public static class TabReport {
        public final String tabId;
        public final String tabTitle;
        public final JSONObject report;

        public TabReport(String tabId, String tabTitle, JSONObject report) {
            this.tabId = tabId != null ? tabId : "";
            this.tabTitle = tabTitle != null ? tabTitle : this.tabId;
            this.report = report != null ? report : new JSONObject();
        }
    }

    private static volatile WeakReference<Activity> fgActivityRef = new WeakReference<>(null);

    public static void registerForeground(Activity activity) {
        fgActivityRef = new WeakReference<>(activity);
    }

    public static void clearForeground(Activity activity) {
        Activity cur = fgActivityRef.get();
        if (cur == activity) {
            fgActivityRef = new WeakReference<>(null);
        }
    }

    public static Activity getForegroundActivity() {
        Activity cur = fgActivityRef.get();
        if (cur == null || cur.isFinishing() || cur.isDestroyed()) return null;
        return cur;
    }

    public static JSONObject inspectCurrentActivityJson(Activity explicitActivity) {
        final Activity target = explicitActivity != null ? explicitActivity : getForegroundActivity();
        final JSONObject result = new JSONObject();
        if (target == null || target.getWindow() == null) {
            try {
                result.put("error", "当前无活跃的前台 ShellMind Activity 窗口");
                result.put("checkedViews", 0);
                result.put("clippedCount", 0);
                result.put("issues", new JSONArray());
            } catch (Throwable ignored) {}
            return result;
        }

        if (Looper.myLooper() == Looper.getMainLooper()) {
            collectOnUiThread(target, result);
            return result;
        }

        final CountDownLatch latch = new CountDownLatch(1);
        target.runOnUiThread(() -> {
            try {
                collectOnUiThread(target, result);
            } finally {
                latch.countDown();
            }
        });
        try {
            latch.await(1500, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {}
        return result;
    }

    /**
     * 轮扫全部标签页并输出平实大白话结果：
     * 优先直接测量当前已渲染的标签页（绝不在扫描前先切走），再依次静默切换测量其余页面，
     * 全部完成后切回聊天页并按原标签顺序分组汇报。
     */
    public static void inspectAllTabsSummary(
            Activity activity,
            String[][] tabs,
            String currentTabId,
            TabSwitchRunner switcher,
            Runnable onFinishRestoreChat,
            AllTabsSummaryCallback callback
    ) {
        if (activity == null || activity.getWindow() == null || tabs == null || tabs.length == 0) {
            if (callback != null) {
                callback.onComplete("当前界面尚未准备好，暂时无法进行显示自检。", new ArrayList<>());
            }
            return;
        }

        final List<String[]> scanOrder = new ArrayList<>();
        String normalizedCurrent = currentTabId != null ? currentTabId : "";
        for (String[] tab : tabs) {
            if (tab != null && tab.length >= 2 && normalizedCurrent.equals(tab[0])) {
                scanOrder.add(tab);
            }
        }
        for (String[] tab : tabs) {
            if (tab != null && tab.length >= 2 && !normalizedCurrent.equals(tab[0])) {
                scanOrder.add(tab);
            }
        }

        final Map<String, TabReport> collectedById = new LinkedHashMap<>();
        activity.runOnUiThread(() -> stepInspectTabs(
                activity,
                tabs,
                scanOrder,
                0,
                normalizedCurrent,
                switcher,
                onFinishRestoreChat,
                collectedById,
                callback));
    }

    private static void stepInspectTabs(
            Activity activity,
            String[][] originalTabs,
            List<String[]> scanOrder,
            int index,
            String initialTabId,
            TabSwitchRunner switcher,
            Runnable onFinishRestoreChat,
            Map<String, TabReport> collectedById,
            AllTabsSummaryCallback callback
    ) {
        if (activity.isFinishing() || activity.isDestroyed() || activity.getWindow() == null) {
            return;
        }

        if (index >= scanOrder.size()) {
            if (onFinishRestoreChat != null) {
                onFinishRestoreChat.run();
            }
            List<TabReport> ordered = new ArrayList<>();
            for (String[] tab : originalTabs) {
                if (tab != null && tab.length >= 2) {
                    TabReport tr = collectedById.get(tab[0]);
                    if (tr != null) ordered.add(tr);
                }
            }
            String summary = formatAllTabsSummary(ordered);
            if (callback != null) {
                callback.onComplete(summary, ordered);
            }
            return;
        }

        final String[] targetTab = scanOrder.get(index);
        final String tabId = targetTab[0];
        final String tabTitle = targetTab[1];
        final View decor = activity.getWindow().getDecorView();

        boolean alreadyVisibleInitial = (index == 0 && tabId.equals(initialTabId));
        if (!alreadyVisibleInitial && switcher != null) {
            switcher.switchToTab(tabId);
        }

        Runnable measureAndProceed = () -> {
            if (activity.isFinishing() || activity.isDestroyed() || activity.getWindow() == null) {
                return;
            }
            ensureLaidOutForInspection(activity);
            JSONObject report = inspectCurrentActivityJson(activity);
            collectedById.put(tabId, new TabReport(tabId, tabTitle, report));
            stepInspectTabs(
                    activity,
                    originalTabs,
                    scanOrder,
                    index + 1,
                    initialTabId,
                    switcher,
                    onFinishRestoreChat,
                    collectedById,
                    callback);
        };

        if (alreadyVisibleInitial) {
            decor.post(measureAndProceed);
        } else {
            // 等待 120ms 确保切换标签后的异步卡片、measure/layout 与文字折行全部稳定
            decor.postDelayed(measureAndProceed, 120L);
        }
    }

    private static void ensureLaidOutForInspection(Activity activity) {
        try {
            View decor = activity.getWindow().getDecorView();
            View content = decor.findViewById(android.R.id.content);
            View root = content != null ? content : decor;
            int w = root.getWidth();
            int h = root.getHeight();
            if (w > 0 && h > 0 && root.isLayoutRequested()) {
                root.measure(
                        View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY),
                        View.MeasureSpec.makeMeasureSpec(h, View.MeasureSpec.EXACTLY));
                root.layout(root.getLeft(), root.getTop(), root.getRight(), root.getBottom());
            }
        } catch (Throwable ignored) {}
    }

    private static void collectOnUiThread(Activity activity, JSONObject out) {
        try {
            View decor = activity.getWindow().getDecorView();
            View content = decor.findViewById(android.R.id.content);
            View root = content != null ? content : decor;

            JSONArray issues = new JSONArray();
            int[] stats = new int[1]; // checkedViews
            traverseView(root, stats, issues);

            out.put("windowSize", decor.getWidth() + "x" + decor.getHeight());
            out.put("checkedViews", stats[0]);
            out.put("clippedCount", issues.length());
            out.put("issues", issues);
        } catch (Throwable e) {
            try {
                out.put("error", e.getMessage());
            } catch (Throwable ignored) {}
        }
    }

    private static void traverseView(View v, int[] stats, JSONArray issues) {
        if (v == null || v.getVisibility() != View.VISIBLE) return;
        int w = v.getWidth();
        int h = v.getHeight();
        if (w <= 0 || h <= 0) return;

        if (v instanceof TextView) {
            TextView tv = (TextView) v;
            CharSequence cs = tv.getText();
            String txt = cs != null ? cs.toString().trim() : "";
            if (!txt.isEmpty()) {
                stats[0]++;
                int padTop = tv.getCompoundPaddingTop();
                int padBot = tv.getCompoundPaddingBottom();
                int padLeft = tv.getCompoundPaddingLeft();
                int padRight = tv.getCompoundPaddingRight();

                int availH = h - padTop - padBot;
                int availW = w - padLeft - padRight;
                Layout layout = tv.getLayout();
                int textH = layout != null
                        ? layout.getHeight()
                        : Math.round(tv.getPaint().getFontSpacing());

                if (isClippedY(availH, textH)) {
                    pushIssue(issues, "CLIPPED_Y", v, txt, w, h, padTop, padBot, availH, textH);
                }

                boolean isEditable = tv instanceof EditText;
                if (!isEditable) {
                    float textW = tv.getPaint().measureText(txt);
                    boolean clippedX = isClippedX(availW, textW, tv.getLineCount(), tv.getEllipsize() != null);
                    if (clippedX) {
                        pushIssue(issues, "CLIPPED_X", v, txt, w, h, padTop, padBot, availW, Math.round(textW));
                    }

                    float density = 1f;
                    try {
                        if (v.getResources() != null && v.getResources().getDisplayMetrics() != null) {
                            density = v.getResources().getDisplayMetrics().density;
                        }
                    } catch (Throwable ignored) {}
                    if (!clippedX && isSqueezedText(
                            w, availW, textW, txt, tv instanceof Button, tv.getMaxLines(), density)) {
                        pushIssue(issues, "SQUEEZED_TEXT", v, txt, w, h, padTop, padBot,
                                Math.max(0, availW), Math.round(textW));
                    }

                    if (layout != null && layout.getLineCount() > 0) {
                        int[] ellipsisCounts = new int[layout.getLineCount()];
                        for (int i = 0; i < ellipsisCounts.length; i++) {
                            ellipsisCounts[i] = layout.getEllipsisCount(i);
                        }
                        if (isEllipsized(ellipsisCounts, isEllipsizeAllowed(tv))) {
                            int neededW = Math.max(availW + 1, Math.round(textW));
                            pushIssue(issues, "ELLIPSIZED", v, txt, w, h, padTop, padBot, availW, neededW);
                        }
                    }
                }

                if (tv.getAlpha() > 0.05f) {
                    Integer bgColor = resolveEffectiveSolidBackgroundColor(tv);
                    if (bgColor != null) {
                        int fgColor = tv.getCurrentTextColor();
                        double contrast = computeContrastRatio(fgColor, bgColor);
                        if (isLowContrast(fgColor, bgColor)) {
                            pushContrastIssue(issues, v, txt, w, h, padTop, padBot, contrast);
                        }
                    }
                }

                checkParentClipped(tv, txt, w, h, padTop, padBot, issues);
            }
        }

        if (v instanceof ViewGroup) {
            ViewGroup vg = (ViewGroup) v;
            for (int i = 0; i < vg.getChildCount(); i++) {
                traverseView(vg.getChildAt(i), stats, issues);
            }
        }
    }

    private static boolean isEllipsizeAllowed(TextView tv) {
        if (tv instanceof EditText) return true;
        if ("allow_ellipsize".equals(tv.getTag())) return true;
        if (tv.getId() == R.id.tvPreviewTitle || tv.getId() == R.id.tvConnStatus) return true;
        ViewParent p = tv.getParent();
        while (p != null) {
            if (p instanceof Spinner || p instanceof AdapterView) {
                return true;
            }
            p = p.getParent();
        }
        return false;
    }

    private static void checkParentClipped(
            TextView tv,
            String txt,
            int w,
            int h,
            int padTop,
            int padBot,
            JSONArray issues
    ) {
        int relL = tv.getLeft();
        int relT = tv.getTop();
        int relR = tv.getRight();
        int relB = tv.getBottom();
        boolean checkX = true;
        boolean checkY = true;
        boolean isDirectParent = true;

        ViewParent cur = tv.getParent();
        while (cur instanceof ViewGroup && (checkX || checkY)) {
            ViewGroup vg = (ViewGroup) cur;
            if (vg instanceof Spinner) {
                break;
            }
            String clsName = vg.getClass().getSimpleName();
            if (vg instanceof ScrollView
                    || vg instanceof AbsListView
                    || isVerticalScrollableClassName(clsName)) {
                checkY = false;
            }
            if (vg instanceof HorizontalScrollView
                    || isHorizontalScrollableClassName(clsName)) {
                checkX = false;
            }

            int vgW = vg.getWidth();
            int vgH = vg.getHeight();
            int scrollX = vg.getScrollX();
            int scrollY = vg.getScrollY();
            int visL = relL - scrollX;
            int visR = relR - scrollX;
            int visT = relT - scrollY;
            int visB = relB - scrollY;

            if (vgW > 0 && vgH > 0 && (checkX || checkY)) {
                boolean clipsBounds = vg.getClipChildren() || (isDirectParent && vg.getClipToPadding());
                if (clipsBounds) {
                    int allowL = (isDirectParent && vg.getClipToPadding()) ? vg.getPaddingLeft() : 0;
                    int allowT = (isDirectParent && vg.getClipToPadding()) ? vg.getPaddingTop() : 0;
                    int allowR = (isDirectParent && vg.getClipToPadding()) ? (vgW - vg.getPaddingRight()) : vgW;
                    int allowB = (isDirectParent && vg.getClipToPadding()) ? (vgH - vg.getPaddingBottom()) : vgH;

                    int overflowX = checkX ? computeParentOverflowPx(visL, visR, allowL, allowR) : 0;
                    int overflowY = checkY ? computeParentOverflowPx(visT, visB, allowT, allowB) : 0;

                    if (isParentClipped(overflowX, overflowY, checkX, checkY)) {
                        int availPx;
                        int needPx;
                        if (overflowY >= overflowX) {
                            availPx = Math.max(0, allowB - allowT);
                            needPx = availPx + overflowY;
                        } else {
                            availPx = Math.max(0, allowR - allowL);
                            needPx = availPx + overflowX;
                        }
                        pushIssue(issues, "PARENT_CLIPPED", tv, txt, w, h, padTop, padBot, availPx, needPx);
                        break;
                    }
                }
            }

            relL = visL + vg.getLeft();
            relR = visR + vg.getLeft();
            relT = visT + vg.getTop();
            relB = visB + vg.getTop();
            isDirectParent = false;
            cur = vg.getParent();
        }
    }

    // ==================== 纯 Java 判定与大白话格式化辅助（便于单元测试覆盖） ====================

    public static boolean isClippedY(int availH, int textH) {
        return textH > availH + 2;
    }

    public static boolean isClippedX(int availW, float textW, int lineCount, boolean hasEllipsize) {
        return lineCount == 1 && !hasEllipsize && textW > availW + 4;
    }

    public static int countEllipsizedChars(int[] lineEllipsisCounts) {
        if (lineEllipsisCounts == null) return 0;
        int total = 0;
        for (int c : lineEllipsisCounts) {
            if (c > 0) total += c;
        }
        return total;
    }

    public static boolean isEllipsized(int[] lineEllipsisCounts, boolean allowEllipsize) {
        return !allowEllipsize && countEllipsizedChars(lineEllipsisCounts) > 0;
    }

    public static int computeParentOverflowPx(int relStart, int relEnd, int allowStart, int allowEnd) {
        return Math.max(allowStart - relStart, relEnd - allowEnd);
    }

    public static boolean isParentClipped(int overflowX, int overflowY, boolean checkX, boolean checkY) {
        return (checkX && overflowX > 3) || (checkY && overflowY > 3);
    }

    public static boolean isVerticalScrollableClassName(String simpleName) {
        if (simpleName == null || simpleName.isEmpty()) return false;
        if (simpleName.contains("HorizontalScrollView")) return false;
        return simpleName.contains("ScrollView")
                || simpleName.contains("RecyclerView")
                || simpleName.contains("ListView")
                || simpleName.contains("GridView")
                || simpleName.contains("AbsListView");
    }

    public static boolean isHorizontalScrollableClassName(String simpleName) {
        if (simpleName == null || simpleName.isEmpty()) return false;
        return simpleName.contains("HorizontalScrollView") || simpleName.contains("ViewPager");
    }

    public static final double MIN_READABLE_CONTRAST = 2.2;

    /**
     * 过窄挤压检测：
     * 1. 若控件总宽 < 32dp 却包含 3 个及以上汉字，判定为挤压截断；
     * 2. 若属于按钮 / 单行控件 / 短文案（长度 2~10）且实际渲染或可用宽 < textW * 0.72，判定为挤压截断；
     *    正常多行长段落（> 10 字且非按钮、非单行）不误报。
     */
    public static boolean isSqueezedText(
            int viewWidthPx,
            int availWidthPx,
            float singleLineTextWidthPx,
            String text,
            boolean isButton,
            int maxLines,
            float density
    ) {
        if (text == null) return false;
        String clean = text.trim();
        if (clean.length() < 2 || viewWidthPx <= 0) return false;
        float safeDensity = density > 0f ? density : 1f;
        int dp32Px = Math.round(32f * safeDensity);
        int cjkCount = countCjkChars(clean);
        if (viewWidthPx < dp32Px && cjkCount >= 3) {
            return true;
        }
        if (singleLineTextWidthPx <= 0f) return false;
        boolean compactLabelOrButton = isButton || maxLines == 1 || clean.length() <= 10;
        if (!compactLabelOrButton) return false;
        int effectiveW = availWidthPx > 0 ? Math.min(viewWidthPx, availWidthPx) : viewWidthPx;
        return effectiveW < singleLineTextWidthPx * 0.72f;
    }

    static int countCjkChars(String text) {
        if (text == null || text.isEmpty()) return 0;
        int count = 0;
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c >= 0x4E00 && c <= 0x9FFF) {
                count++;
            }
        }
        return count;
    }

    /**
     * 计算 WCAG 2.0 相对亮度对比度（支持带 Alpha 的前景色与背景色叠加合成）。
     */
    public static double computeContrastRatio(int fgColor, int bgColor) {
        int opaqueBg = compositeOver(bgColor, 0xFFFFFFFF);
        int blendedFg = compositeOver(fgColor, opaqueBg);
        double l1 = relativeLuminance(blendedFg);
        double l2 = relativeLuminance(opaqueBg);
        double lighter = Math.max(l1, l2);
        double darker = Math.min(l1, l2);
        return (lighter + 0.05) / (darker + 0.05);
    }

    public static boolean isLowContrast(int fgColor, int bgColor) {
        return computeContrastRatio(fgColor, bgColor) < MIN_READABLE_CONTRAST;
    }

    private static int compositeOver(int fg, int bg) {
        int fgA = (fg >>> 24) & 0xFF;
        if (fgA >= 255) return fg | 0xFF000000;
        if (fgA <= 0) return bg | 0xFF000000;
        double a = fgA / 255.0;
        double inv = 1.0 - a;
        int r = (int) Math.round(((fg >>> 16) & 0xFF) * a + ((bg >>> 16) & 0xFF) * inv);
        int g = (int) Math.round(((fg >>> 8) & 0xFF) * a + ((bg >>> 8) & 0xFF) * inv);
        int b = (int) Math.round((fg & 0xFF) * a + (bg & 0xFF) * inv);
        return (0xFF << 24) | ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
    }

    private static double relativeLuminance(int argb) {
        double r = linearizeChannel(((argb >>> 16) & 0xFF) / 255.0);
        double g = linearizeChannel(((argb >>> 8) & 0xFF) / 255.0);
        double b = linearizeChannel((argb & 0xFF) / 255.0);
        return 0.2126 * r + 0.7152 * g + 0.0722 * b;
    }

    private static double linearizeChannel(double c) {
        return c <= 0.03928 ? (c / 12.92) : Math.pow((c + 0.055) / 1.055, 2.4);
    }

    private static Integer resolveEffectiveSolidBackgroundColor(View view) {
        if (view == null) return null;
        List<Integer> layers = new ArrayList<>();
        View cur = view;
        int depth = 0;
        while (cur != null && depth++ < 12) {
            Integer solid = extractSolidColor(cur.getBackground());
            if (solid != null) {
                int alpha = (solid >>> 24) & 0xFF;
                if (alpha > 0) {
                    layers.add(solid);
                    if (alpha >= 250) {
                        break;
                    }
                }
            }
            ViewParent p = cur.getParent();
            cur = (p instanceof View) ? (View) p : null;
        }
        if (layers.isEmpty()) return null;
        int acc = layers.get(layers.size() - 1);
        if (((acc >>> 24) & 0xFF) < 250) {
            return null;
        }
        for (int i = layers.size() - 2; i >= 0; i--) {
            acc = compositeOver(layers.get(i), acc);
        }
        return acc;
    }

    private static Integer extractSolidColor(Drawable bg) {
        if (bg == null) return null;
        if (bg instanceof ColorDrawable) {
            return ((ColorDrawable) bg).getColor();
        }
        if (bg instanceof GradientDrawable && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) {
            try {
                ColorStateList csl = ((GradientDrawable) bg).getColor();
                if (csl != null) {
                    return csl.getDefaultColor();
                }
            } catch (Throwable ignored) {}
        }
        return null;
    }

    public static String describeIssueTypePlain(String type) {
        if ("CLIPPED_Y".equals(type)) return "高度不够，文字纵向被截断";
        if ("CLIPPED_X".equals(type)) return "宽度不够，文字横向超出";
        if ("ELLIPSIZED".equals(type)) return "文字显示不全，被省略号截断";
        if ("PARENT_CLIPPED".equals(type)) return "超出外框边界，被遮挡裁切";
        if ("SQUEEZED_TEXT".equals(type)) return "挤压截断（控件过窄，文字被压碎）";
        if ("LOW_CONTRAST".equals(type)) return "字色与背景相近，难以看清";
        return "文字显示区域不足";
    }

    public static String formatAllTabsSummary(List<TabReport> reports) {
        if (reports == null || reports.isEmpty()) {
            return "未检测到可检查的页面。";
        }
        int totalPages = reports.size();
        int totalChecked = 0;
        int totalIssues = 0;
        int okPages = 0;

        StringBuilder issueBlocks = new StringBuilder();
        for (TabReport tr : reports) {
            if (tr == null) continue;
            JSONObject rep = tr.report;
            totalChecked += rep.optInt("checkedViews", 0);
            JSONArray arr = rep.optJSONArray("issues");
            int cnt = arr != null ? arr.length() : 0;
            String err = rep.optString("error", "").trim();
            if (cnt == 0 && err.isEmpty()) {
                okPages++;
                continue;
            }
            totalIssues += cnt;
            if (issueBlocks.length() > 0) issueBlocks.append("\n\n");
            issueBlocks.append("【").append(tr.tabTitle).append("】");
            if (!err.isEmpty()) {
                issueBlocks.append("\n• 检测异常：").append(err);
            }
            if (cnt > 0 && arr != null) {
                issueBlocks.append("（发现 ").append(cnt).append(" 处）");
                int limit = Math.min(cnt, 12);
                for (int i = 0; i < limit; i++) {
                    JSONObject item = arr.optJSONObject(i);
                    if (item == null) continue;
                    String text = item.optString("text", "").trim();
                    String type = item.optString("type", "");
                    int avail = item.optInt("availPx", -1);
                    int need = item.optInt("neededPx", -1);
                    issueBlocks.append("\n• 「")
                            .append(text.isEmpty() ? "未命名控件" : text)
                            .append("」：")
                            .append(describeIssueTypePlain(type));
                    if (avail >= 0 && need > avail) {
                        issueBlocks.append("（当前 ").append(avail).append("px，至少需要 ").append(need).append("px）");
                    }
                }
                if (cnt > limit) {
                    issueBlocks.append("\n• 其余 ").append(cnt - limit).append(" 处已折叠");
                }
            }
        }

        if (totalIssues == 0 && issueBlocks.length() == 0) {
            return "已检查全部 " + totalPages + " 个页面（共检查 " + totalChecked
                    + " 个文字控件）：全部显示正常，未发现遮挡或截断。";
        }

        StringBuilder sb = new StringBuilder();
        sb.append("已检查全部 ").append(totalPages).append(" 个页面（共检查 ")
                .append(totalChecked).append(" 个文字控件），发现 ").append(totalIssues).append(" 处显示问题：\n\n")
                .append(issueBlocks);
        if (okPages > 0) {
            sb.append("\n\n其余 ").append(okPages).append(" 个页面显示正常。");
        }
        return sb.toString();
    }

    private static void pushContrastIssue(
            JSONArray issues,
            View v,
            String text,
            int w,
            int h,
            int padTop,
            int padBot,
            double contrastRatio
    ) {
        try {
            String snippet = text.length() > 28 ? text.substring(0, 28) + "…" : text;
            double rounded = Math.round(contrastRatio * 100.0) / 100.0;
            issues.put(new JSONObject()
                    .put("type", "LOW_CONTRAST")
                    .put("viewClass", v.getClass().getSimpleName())
                    .put("text", snippet)
                    .put("widthPx", w)
                    .put("heightPx", h)
                    .put("padTopPx", padTop)
                    .put("padBottomPx", padBot)
                    .put("availPx", -1)
                    .put("neededPx", -1)
                    .put("contrastRatio", rounded));
        } catch (Throwable ignored) {}
    }

    private static void pushIssue(
            JSONArray issues,
            String kind,
            View v,
            String text,
            int w,
            int h,
            int padTop,
            int padBot,
            int availPx,
            int needPx
    ) {
        try {
            String snippet = text.length() > 28 ? text.substring(0, 28) + "…" : text;
            issues.put(new JSONObject()
                    .put("type", kind)
                    .put("viewClass", v.getClass().getSimpleName())
                    .put("text", snippet)
                    .put("widthPx", w)
                    .put("heightPx", h)
                    .put("padTopPx", padTop)
                    .put("padBottomPx", padBot)
                    .put("availPx", availPx)
                    .put("neededPx", needPx));
        } catch (Throwable ignored) {}
    }
}
