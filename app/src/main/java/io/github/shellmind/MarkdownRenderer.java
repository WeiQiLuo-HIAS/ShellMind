package io.github.shellmind;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.TextPaint;
import android.text.method.LinkMovementMethod;
import android.text.style.BackgroundColorSpan;
import android.text.style.ClickableSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.TypefaceSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量零依赖原生 Markdown 渲染器（4.0 亮暗双态自适应版）：
 * 支持代码块（带语言标签与一键复制）、标题（# / ## / ###）、无序/有序列表、引用块、
 * 粗体、斜体、行内代码、可点击 Markdown 安全链接（森林青下划线）与底部信息来源卡片条。
 */
public class MarkdownRenderer {

    private static final Pattern MD_LINK_EXTRACT_PATTERN =
            Pattern.compile("\\[([^\\]\\n]+)]\\(([^)\\s]+)\\)");

    /** 提取到的安全 Markdown 外链模型（供纯 JVM 单测校验）。 */
    public static final class MarkdownLink {
        public final String label;
        public final String url;

        public MarkdownLink(String label, String url) {
            this.label = label != null ? label : "";
            this.url = url != null ? url : "";
        }
    }

    /** 仅放行公开的 http/https 链接，过滤 javascript:/file:/intent:/内网地址。 */
    public static boolean isSafeExternalUrl(String url) {
        return LocalUtilityToolPack.isSafeWebUrl(url);
    }

    /** 从 Markdown 文本中提取全部合法可点击外链（自动跳过非法 scheme）。 */
    public static List<MarkdownLink> extractMarkdownLinks(String markdown) {
        if (markdown == null || markdown.isEmpty()) {
            return Collections.emptyList();
        }
        List<MarkdownLink> out = new ArrayList<>();
        Matcher m = MD_LINK_EXTRACT_PATTERN.matcher(markdown);
        while (m.find()) {
            String label = m.group(1) != null ? m.group(1).trim() : "";
            String url = m.group(2) != null ? m.group(2).trim() : "";
            if (!label.isEmpty() && isSafeExternalUrl(url)) {
                out.add(new MarkdownLink(label, url));
            }
        }
        return out;
    }

    /** 安全调起外部浏览器打开合法外链。 */
    public static boolean openExternalUrlSafely(Context ctx, String url) {
        if (ctx == null || !isSafeExternalUrl(url)) return false;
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

    public static void renderInto(
            Context ctx,
            LinearLayout container,
            String rawMarkdown,
            ThemeManager theme,
            float baseTextSp,
            String defaultTextHex
    ) {
        renderInto(ctx, container, rawMarkdown, null, theme, baseTextSp, defaultTextHex);
    }

    /**
     * 渲染 Markdown 正文，并在存在联网来源数组时于底部自动追加横向信息来源卡片条。
     */
    public static void renderInto(
            Context ctx,
            LinearLayout container,
            String rawMarkdown,
            JSONArray sources,
            ThemeManager theme,
            float baseTextSp,
            String defaultTextHex
    ) {
        container.removeAllViews();
        ThemeManager safeTheme = theme != null ? theme : ThemeManager.lightPalette();
        if (rawMarkdown != null && !rawMarkdown.isEmpty()) {
            float density = ctx.getResources().getDisplayMetrics().density;
            float scaledSp = baseTextSp * safeTheme.fontScale;
            String resolvedHex = (defaultTextHex != null && !defaultTextHex.isEmpty())
                    ? defaultTextHex : safeTheme.textPrimary;
            int defaultColor = ThemeManager.parseColorSafe(resolvedHex,
                    ThemeManager.parseColorSafe(safeTheme.textPrimary, Color.BLACK));

            String normalized = rawMarkdown.replace("\r\n", "\n");
            String[] lines = normalized.split("\n", -1);

            boolean inCodeBlock = false;
            String codeLang = "";
            StringBuilder codeBuf = new StringBuilder();
            StringBuilder proseBuf = new StringBuilder();

            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.startsWith("```")) {
                    if (!inCodeBlock) {
                        flushProse(ctx, container, proseBuf, safeTheme, scaledSp, defaultColor, density);
                        inCodeBlock = true;
                        codeLang = trimmed.substring(3).trim();
                        codeBuf.setLength(0);
                    } else {
                        addCodeBlockView(ctx, container, codeLang, codeBuf.toString(), safeTheme, scaledSp, density);
                        inCodeBlock = false;
                        codeLang = "";
                        codeBuf.setLength(0);
                    }
                } else if (inCodeBlock) {
                    if (codeBuf.length() > 0) codeBuf.append('\n');
                    codeBuf.append(line);
                } else {
                    if (proseBuf.length() > 0) proseBuf.append('\n');
                    proseBuf.append(line);
                }
            }

            if (inCodeBlock) {
                addCodeBlockView(ctx, container, codeLang, codeBuf.toString(), safeTheme, scaledSp, density);
            } else {
                flushProse(ctx, container, proseBuf, safeTheme, scaledSp, defaultColor, density);
            }
        }

        if (sources != null && sources.length() > 0) {
            View strip = SourceCardsViewBuilder.buildStrip(ctx, sources, safeTheme);
            if (strip != null) {
                container.addView(strip);
            }
        }
    }

    private static void flushProse(
            Context ctx,
            LinearLayout container,
            StringBuilder proseBuf,
            ThemeManager theme,
            float scaledSp,
            int defaultColor,
            float density
    ) {
        String text = proseBuf.toString().trim();
        proseBuf.setLength(0);
        if (text.isEmpty()) return;

        String[] lines = text.split("\n");
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        int mutedColor = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        for (String line : lines) {
            String trimmed = line.trim();

            if (trimmed.equals("---") || trimmed.equals("***")) {
                if (ssb.length() > 0) {
                    addSelectableTextView(ctx, container, ssb, scaledSp, defaultColor, density);
                    ssb = new SpannableStringBuilder();
                }
                View hr = new View(ctx);
                hr.setBackgroundColor(ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(0.5f * density)));
                int vMargin = Math.round(6 * density);
                lp.setMargins(0, vMargin, 0, vMargin);
                hr.setLayoutParams(lp);
                container.addView(hr);
                continue;
            }

            if (trimmed.startsWith("> ")) {
                if (ssb.length() > 0) {
                    addSelectableTextView(ctx, container, ssb, scaledSp, defaultColor, density);
                    ssb = new SpannableStringBuilder();
                }
                addQuoteView(ctx, container, trimmed.substring(2), theme, scaledSp, density);
                continue;
            }

            if (ssb.length() > 0) ssb.append('\n');

            if (trimmed.startsWith("### ")) {
                appendHeading(ctx, ssb, trimmed.substring(4), 1.05f, theme.textPrimary, theme);
            } else if (trimmed.startsWith("## ")) {
                appendHeading(ctx, ssb, trimmed.substring(3), 1.12f, theme.textPrimary, theme);
            } else if (trimmed.startsWith("# ")) {
                appendHeading(ctx, ssb, trimmed.substring(2), 1.18f, theme.textPrimary, theme);
            } else if (trimmed.startsWith("- ") || trimmed.startsWith("* ")) {
                int bulletStart = ssb.length();
                ssb.append("  • ");
                ssb.setSpan(new ForegroundColorSpan(mutedColor),
                        bulletStart, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new StyleSpan(Typeface.BOLD),
                        bulletStart, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                appendInline(ctx, ssb, trimmed.substring(2), theme);
            } else if (trimmed.matches("^\\d+\\.\\s+.*")) {
                int dotIdx = trimmed.indexOf('.');
                int numStart = ssb.length();
                ssb.append("  ").append(trimmed, 0, dotIdx + 1).append(' ');
                ssb.setSpan(new ForegroundColorSpan(mutedColor),
                        numStart, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new StyleSpan(Typeface.BOLD),
                        numStart, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                appendInline(ctx, ssb, trimmed.substring(dotIdx + 1).trim(), theme);
            } else {
                appendInline(ctx, ssb, line, theme);
            }
        }

        if (ssb.length() > 0) {
            addSelectableTextView(ctx, container, ssb, scaledSp, defaultColor, density);
        }
    }

    private static void appendHeading(
            Context ctx,
            SpannableStringBuilder ssb,
            String content,
            float scale,
            String colorHex,
            ThemeManager theme
    ) {
        int start = ssb.length();
        appendInline(ctx, ssb, content, theme);
        int end = ssb.length();
        if (end > start) {
            ssb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ssb.setSpan(new RelativeSizeSpan(scale), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            ssb.setSpan(new ForegroundColorSpan(ThemeManager.parseColorSafe(colorHex, Color.BLACK)),
                    start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        }
    }

    private static void appendInline(Context ctx, SpannableStringBuilder ssb, String text, ThemeManager theme) {
        int i = 0;
        int n = text.length();
        int codeBg = ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY);
        int codeFg = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int boldFg = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int linkFg = ThemeManager.parseColorSafe(theme.accentTextHex(),
                ThemeManager.parseColorSafe(ThemeManager.LIGHT_ACCENT_TEXT, Color.BLUE));

        while (i < n) {
            // Markdown 链接 [标题](https://...)
            if (text.charAt(i) == '[') {
                int labelClose = text.indexOf(']', i + 1);
                if (labelClose > i + 1 && labelClose + 1 < n && text.charAt(labelClose + 1) == '(') {
                    int urlClose = text.indexOf(')', labelClose + 2);
                    if (urlClose > labelClose + 2) {
                        String label = text.substring(i + 1, labelClose);
                        String url = text.substring(labelClose + 2, urlClose).trim();
                        int start = ssb.length();
                        ssb.append(label);
                        int end = ssb.length();
                        if (end > start && isSafeExternalUrl(url)) {
                            final String safeUrl = url;
                            final int spanColor = linkFg;
                            ssb.setSpan(new ClickableSpan() {
                                @Override
                                public void onClick(View widget) {
                                    Context clickCtx = widget != null ? widget.getContext() : ctx;
                                    if (!openExternalUrlSafely(clickCtx, safeUrl) && clickCtx != null) {
                                        Toast.makeText(clickCtx, "无法打开该网页链接", Toast.LENGTH_SHORT).show();
                                    }
                                }

                                @Override
                                public void updateDrawState(TextPaint ds) {
                                    super.updateDrawState(ds);
                                    ds.setColor(spanColor);
                                    ds.setUnderlineText(true);
                                }
                            }, start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        }
                        i = urlClose + 1;
                        continue;
                    }
                }
            }
            if (text.charAt(i) == '`') {
                int close = text.indexOf('`', i + 1);
                if (close > i + 1) {
                    int start = ssb.length();
                    ssb.append('\u00A0').append(text, i + 1, close).append('\u00A0');
                    int end = ssb.length();
                    ssb.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new BackgroundColorSpan(codeBg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new ForegroundColorSpan(codeFg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new RelativeSizeSpan(0.92f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = close + 1;
                    continue;
                }
            }
            if (i + 1 < n && text.charAt(i) == '*' && text.charAt(i + 1) == '*') {
                int close = text.indexOf("**", i + 2);
                if (close > i + 2) {
                    int start = ssb.length();
                    appendInline(ctx, ssb, text.substring(i + 2, close), theme);
                    int end = ssb.length();
                    ssb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new ForegroundColorSpan(boldFg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = close + 2;
                    continue;
                }
            }
            if (text.charAt(i) == '*' && (i + 1 < n && text.charAt(i + 1) != ' ')) {
                int close = text.indexOf('*', i + 1);
                if (close > i + 1) {
                    int start = ssb.length();
                    ssb.append(text, i + 1, close);
                    int end = ssb.length();
                    ssb.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    i = close + 1;
                    continue;
                }
            }
            ssb.append(text.charAt(i));
            i++;
        }
    }

    private static boolean hasClickableLinks(CharSequence text) {
        if (!(text instanceof Spanned)) return false;
        Spanned spanned = (Spanned) text;
        ClickableSpan[] spans = spanned.getSpans(0, spanned.length(), ClickableSpan.class);
        return spans != null && spans.length > 0;
    }

    private static void addSelectableTextView(
            Context ctx,
            LinearLayout container,
            CharSequence text,
            float sizeSp,
            int textColor,
            float density
    ) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(sizeSp);
        tv.setLineSpacing(Math.round(3.5f * density), 1.0f);
        tv.setPadding(0, Math.round(2 * density), 0, Math.round(2 * density));
        if (hasClickableLinks(text)) {
            tv.setLinksClickable(true);
            tv.setMovementMethod(LinkMovementMethod.getInstance());
            tv.setHighlightColor(Color.TRANSPARENT);
        } else {
            tv.setTextIsSelectable(true);
        }
        container.addView(tv);
    }

    private static void addQuoteView(
            Context ctx,
            LinearLayout container,
            String content,
            ThemeManager theme,
            float sizeSp,
            float density
    ) {
        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, Math.round(4 * density), 0, Math.round(4 * density));
        row.setLayoutParams(rlp);

        View bar = new View(ctx);
        bar.setBackgroundColor(ThemeManager.parseColorSafe(theme.borderStrong, Color.GRAY));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                Math.round(2.5f * density), LinearLayout.LayoutParams.MATCH_PARENT);
        blp.setMarginEnd(Math.round(8 * density));
        bar.setLayoutParams(blp);

        SpannableStringBuilder ssb = new SpannableStringBuilder();
        appendInline(ctx, ssb, content, theme);

        TextView tv = new TextView(ctx);
        tv.setText(ssb);
        tv.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tv.setTextSize(sizeSp * 0.95f);
        if (hasClickableLinks(ssb)) {
            tv.setLinksClickable(true);
            tv.setMovementMethod(LinkMovementMethod.getInstance());
            tv.setHighlightColor(Color.TRANSPARENT);
        } else {
            tv.setTextIsSelectable(true);
        }

        row.addView(bar);
        row.addView(tv);
        container.addView(row);
    }

    private static void addCodeBlockView(
            Context ctx,
            LinearLayout container,
            String lang,
            String code,
            ThemeManager theme,
            float baseSp,
            float density
    ) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.LTGRAY));
        bg.setStroke(Math.max(1, Math.round(0.5f * density)),
                ThemeManager.parseColorSafe(theme.border, Color.GRAY));
        bg.setCornerRadius(Math.round(12 * density));
        card.setBackground(bg);

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, Math.round(6 * density), 0, Math.round(6 * density));
        card.setLayoutParams(clp);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setBaselineAligned(false);
        header.setGravity(Gravity.CENTER_VERTICAL);
        int hp = Math.round(11 * density);
        int vp = Math.round(6 * density);
        header.setPadding(hp, vp, hp, vp);

        GradientDrawable hbg = new GradientDrawable();
        hbg.setColor(ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY));
        float r = Math.round(12 * density);
        hbg.setCornerRadii(new float[]{r, r, r, r, 0, 0, 0, 0});
        header.setBackground(hbg);

        TextView tvLang = new TextView(ctx);
        tvLang.setText(lang == null || lang.isEmpty() ? "code" : lang.toLowerCase());
        tvLang.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvLang.setTextSize(11f);
        tvLang.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvLang.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        TextView btnCopy = new TextView(ctx);
        btnCopy.setText("复制");
        btnCopy.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        btnCopy.setTextSize(11.5f);
        btnCopy.setTypeface(null, Typeface.BOLD);
        btnCopy.setPadding(Math.round(6 * density), Math.round(2 * density), Math.round(2 * density), Math.round(2 * density));
        btnCopy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ShellMind Code", code));
                btnCopy.setText("已复制");
                btnCopy.postDelayed(() -> btnCopy.setText("复制"), 1600);
            } else {
                Toast.makeText(ctx, "复制失败", Toast.LENGTH_SHORT).show();
            }
        });

        header.addView(tvLang);
        header.addView(btnCopy);
        card.addView(header);

        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);

        TextView tvCode = new TextView(ctx);
        tvCode.setText(code);
        tvCode.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvCode.setTextSize(Math.max(11f, baseSp * 0.86f));
        tvCode.setTypeface(Typeface.MONOSPACE);
        tvCode.setPadding(hp, Math.round(8 * density), hp, Math.round(8 * density));
        tvCode.setTextIsSelectable(true);

        hsv.addView(tvCode);
        card.addView(hsv);
        container.addView(card);
    }
}
