package io.github.shellmind;

import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.URI;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * 实时联网信息来源卡片条构建器 (SourceCardsViewBuilder)：
 * 纯原生 HorizontalScrollView 横向卡片条，渲染 [{ title, url, domain, snippet }]，
 * 严格校验公开 https:// 外链并安全拉起外部浏览器，全面自适应暖纸白与深墨夜主题。
 */
public final class SourceCardsViewBuilder {

    private static final int MAX_VISIBLE_CARDS = 8;

    private SourceCardsViewBuilder() {}

    public interface OnSourceClickListener {
        void onSourceClick(SourceItem item);
    }

    public static final class SourceItem {
        public final String title;
        public final String url;
        public final String domain;
        public final String snippet;

        public SourceItem(String title, String url, String domain, String snippet) {
            this.url = url != null ? url.trim() : "";
            String cleanDomain = domain != null && !domain.trim().isEmpty()
                    ? domain.trim().toLowerCase(Locale.ROOT)
                    : extractCleanDomain(this.url);
            if (cleanDomain.startsWith("www.") && cleanDomain.length() > 4) {
                cleanDomain = cleanDomain.substring(4);
            }
            this.domain = cleanDomain;
            String cleanTitle = title != null ? MonoIcons.stripColorEmoji(title).trim() : "";
            this.title = cleanTitle.isEmpty() ? this.domain : cleanTitle;
            this.snippet = snippet != null ? MonoIcons.stripColorEmoji(snippet).trim() : "";
        }

        public JSONObject toJson() {
            JSONObject obj = new JSONObject();
            try {
                obj.put("title", title);
                obj.put("url", url);
                obj.put("domain", domain);
                obj.put("snippet", snippet);
            } catch (Throwable ignored) {}
            return obj;
        }
    }

    /**
     * 仅放行公开 https:// 外链，拒绝 http://、javascript:、file:、content:、intent:、data: 及内网地址。
     */
    public static boolean isSafeExternalHttpsUrl(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return false;
        String trimmed = rawUrl.trim();
        for (int i = 0; i < trimmed.length(); i++) {
            if (Character.isWhitespace(trimmed.charAt(i)) || Character.isISOControl(trimmed.charAt(i))) {
                return false;
            }
        }
        try {
            URI u = URI.create(trimmed);
            if (!"https".equalsIgnoreCase(u.getScheme())) return false;
            if (u.getUserInfo() != null) return false;
            int port = u.getPort();
            if (port != -1 && port != 443) return false;
            String host = u.getHost();
            if (host == null || host.trim().isEmpty()) return false;
            String h = host.trim().toLowerCase(Locale.ROOT);
            if (!h.contains(".") || h.endsWith(".local") || h.endsWith(".localhost")
                    || "localhost".equals(h) || h.matches("[0-9.]+") || h.contains(":")) {
                return false;
            }
            return true;
        } catch (IllegalArgumentException ignored) {
            return false;
        }
    }

    public static String extractCleanDomain(String rawUrl) {
        if (rawUrl == null || rawUrl.trim().isEmpty()) return "";
        try {
            URI u = URI.create(rawUrl.trim());
            String host = u.getHost();
            if (host == null) return "";
            String clean = host.trim().toLowerCase(Locale.ROOT);
            if (clean.startsWith("www.") && clean.length() > 4) {
                clean = clean.substring(4);
            }
            return clean;
        } catch (IllegalArgumentException ignored) {
            return "";
        }
    }

    /**
     * 解析并清洗 JSONArray 形式的来源列表 [{ title, url, domain, snippet }]，自动去重与过滤非法链接。
     */
    public static List<SourceItem> parseSources(JSONArray rawArray) {
        if (rawArray == null || rawArray.length() == 0) {
            return Collections.emptyList();
        }
        List<SourceItem> out = new ArrayList<>();
        Set<String> seenUrls = new LinkedHashSet<>();
        for (int i = 0; i < rawArray.length() && out.size() < MAX_VISIBLE_CARDS; i++) {
            JSONObject obj = rawArray.optJSONObject(i);
            if (obj == null) continue;
            String url = obj.optString("url", "").trim();
            if (!isSafeExternalHttpsUrl(url)) continue;
            if (!seenUrls.add(url)) continue;
            String title = obj.optString("title", "").trim();
            String domain = obj.optString("domain", "").trim();
            String snippet = obj.optString("snippet", obj.optString("excerpt", "")).trim();
            out.add(new SourceItem(title, url, domain, snippet));
        }
        return Collections.unmodifiableList(out);
    }

    /**
     * 兼容直接从 LocalUtilityToolPack.webSearchAndDigest(...).toJson() 字符串中提取来源卡片清单。
     */
    public static List<SourceItem> parseSourcesFromToolOutput(String rawJson) {
        if (rawJson == null || rawJson.trim().isEmpty()) {
            return Collections.emptyList();
        }
        try {
            JSONObject obj = new JSONObject(rawJson.trim());
            JSONArray sources = obj.optJSONArray("sources");
            if (sources != null && sources.length() > 0) {
                return parseSources(sources);
            }
            JSONArray items = obj.optJSONArray("items");
            if (items != null && items.length() > 0) {
                return parseSources(items);
            }
        } catch (Throwable ignored) {}
        return Collections.emptyList();
    }

    public static View buildStrip(Context ctx, JSONArray rawSources, ThemeManager theme) {
        return buildStrip(ctx, parseSources(rawSources), theme, null);
    }

    public static View buildStrip(
            Context ctx,
            List<SourceItem> sources,
            ThemeManager theme,
            OnSourceClickListener customListener
    ) {
        if (ctx == null || sources == null || sources.isEmpty()) {
            return null;
        }
        List<SourceItem> valid = new ArrayList<>();
        Set<String> seen = new LinkedHashSet<>();
        for (SourceItem item : sources) {
            if (item == null || !isSafeExternalHttpsUrl(item.url)) continue;
            if (seen.add(item.url)) {
                valid.add(item);
                if (valid.size() >= MAX_VISIBLE_CARDS) break;
            }
        }
        if (valid.isEmpty()) {
            return null;
        }

        ThemeManager t = theme != null ? theme : ThemeManager.load(ctx);
        float density = ctx.getResources().getDisplayMetrics().density;
        int textPrimary = ThemeManager.parseColorSafe(t.textPrimary, Color.BLACK);
        int textSub = ThemeManager.parseColorSafe(t.textSecondary, Color.GRAY);
        int cardBg = ThemeManager.parseColorSafe(t.isDark ? t.inputBg : t.bg, Color.WHITE);
        int borderColor = ThemeManager.parseColorSafe(t.border, Color.LTGRAY);
        int accentSoft = ThemeManager.parseColorSafe(t.accentSoftHex(), Color.LTGRAY);
        int accentText = ThemeManager.parseColorSafe(t.accentTextHex(), Color.DKGRAY);

        LinearLayout wrapper = new LinearLayout(ctx);
        wrapper.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        wlp.topMargin = dp(density, 8);
        wrapper.setLayoutParams(wlp);

        // 顶部轻标题行
        LinearLayout headerRow = new LinearLayout(ctx);
        headerRow.setOrientation(LinearLayout.HORIZONTAL);
        headerRow.setBaselineAligned(false);
        headerRow.setGravity(Gravity.CENTER_VERTICAL);
        headerRow.setPadding(0, 0, 0, dp(density, 6));

        ImageView ivGlobe = new ImageView(ctx);
        ivGlobe.setImageDrawable(MonoIcons.create(ctx, MonoIcons.Icon.GLOBE, 13, accentText));
        LinearLayout.LayoutParams glp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        glp.setMarginEnd(dp(density, 5));
        headerRow.addView(ivGlobe, glp);

        TextView tvHeader = new TextView(ctx);
        tvHeader.setText("参考来源（" + valid.size() + "）");
        tvHeader.setTextColor(textSub);
        tvHeader.setTextSize(11.5f * t.fontScale);
        tvHeader.setTypeface(null, Typeface.BOLD);
        headerRow.addView(tvHeader);
        wrapper.addView(headerRow);

        // 横向滚动信息来源卡片条
        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setOverScrollMode(View.OVER_SCROLL_IF_CONTENT_SCROLLS);
        LinearLayout strip = new LinearLayout(ctx);
        strip.setOrientation(LinearLayout.HORIZONTAL);
        strip.setBaselineAligned(false);
        strip.setPadding(0, 0, dp(density, 4), dp(density, 2));

        int cardWidthPx = dp(density, 208);
        for (int i = 0; i < valid.size(); i++) {
            final SourceItem item = valid.get(i);
            LinearLayout card = new LinearLayout(ctx);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setPadding(dp(density, 11), dp(density, 9), dp(density, 11), dp(density, 9));
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(cardBg);
            bg.setStroke(Math.max(1, dp(density, 1) / 2), borderColor);
            bg.setCornerRadius(dp(density, Math.min(14, t.cornerRadiusDp)));
            card.setBackground(bg);

            LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                    cardWidthPx, LinearLayout.LayoutParams.WRAP_CONTENT);
            if (i < valid.size() - 1) {
                clp.setMarginEnd(dp(density, 8));
            }
            card.setLayoutParams(clp);

            // 卡片顶行：森林青域名序号徽章 + 右箭头
            LinearLayout topRow = new LinearLayout(ctx);
            topRow.setOrientation(LinearLayout.HORIZONTAL);
            topRow.setBaselineAligned(false);
            topRow.setGravity(Gravity.CENTER_VERTICAL);

            TextView tvDomain = new TextView(ctx);
            tvDomain.setText((i + 1) + " · " + item.domain);
            tvDomain.setTextColor(accentText);
            tvDomain.setTextSize(10.8f * t.fontScale);
            tvDomain.setTypeface(null, Typeface.BOLD);
            tvDomain.setSingleLine(true);
            tvDomain.setEllipsize(TextUtils.TruncateAt.END);
            tvDomain.setPadding(dp(density, 6), dp(density, 2), dp(density, 6), dp(density, 2));
            GradientDrawable pillBg = new GradientDrawable();
            pillBg.setColor(accentSoft);
            pillBg.setCornerRadius(dp(density, 99));
            tvDomain.setBackground(pillBg);
            LinearLayout.LayoutParams dlp = new LinearLayout.LayoutParams(
                    0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            dlp.setMarginEnd(dp(density, 6));
            topRow.addView(tvDomain, dlp);

            ImageView ivArrow = new ImageView(ctx);
            ivArrow.setImageDrawable(MonoIcons.create(ctx, MonoIcons.Icon.CHEVRON_RIGHT, 12, textSub));
            topRow.addView(ivArrow, new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT));
            card.addView(topRow);

            // 卡片标题
            TextView tvTitle = new TextView(ctx);
            tvTitle.setText(item.title);
            tvTitle.setTextColor(textPrimary);
            tvTitle.setTextSize(12.6f * t.fontScale);
            tvTitle.setTypeface(null, Typeface.BOLD);
            tvTitle.setMaxLines(2);
            tvTitle.setEllipsize(TextUtils.TruncateAt.END);
            LinearLayout.LayoutParams tlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            tlp.topMargin = dp(density, 6);
            card.addView(tvTitle, tlp);

            // 卡片摘要
            if (!item.snippet.isEmpty()) {
                TextView tvSnippet = new TextView(ctx);
                tvSnippet.setText(item.snippet);
                tvSnippet.setTextColor(textSub);
                tvSnippet.setTextSize(11.3f * t.fontScale);
                tvSnippet.setMaxLines(2);
                tvSnippet.setEllipsize(TextUtils.TruncateAt.END);
                tvSnippet.setLineSpacing(dp(density, 1.5f), 1.0f);
                LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
                slp.topMargin = dp(density, 4);
                card.addView(tvSnippet, slp);
            }

            card.setContentDescription("来源 " + (i + 1) + "，" + item.title + "，来自 " + item.domain);
            card.setOnClickListener(v -> {
                if (customListener != null) {
                    customListener.onSourceClick(item);
                } else if (!openExternalHttpsUrl(ctx, item.url)) {
                    Toast.makeText(ctx, "无法打开该网页链接", Toast.LENGTH_SHORT).show();
                }
            });
            strip.addView(card);
        }

        hsv.addView(strip);
        wrapper.addView(hsv);
        return wrapper;
    }

    /** 安全调起外部浏览器打开公开 https:// 链接。 */
    public static boolean openExternalHttpsUrl(Context ctx, String url) {
        if (ctx == null || !isSafeExternalHttpsUrl(url)) return false;
        try {
            Intent intent = new Intent(Intent.ACTION_VIEW, Uri.parse(url.trim()));
            intent.addCategory(Intent.CATEGORY_BROWSABLE);
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(intent);
            return true;
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static int dp(float density, float value) {
        return Math.round(value * density);
    }
}
