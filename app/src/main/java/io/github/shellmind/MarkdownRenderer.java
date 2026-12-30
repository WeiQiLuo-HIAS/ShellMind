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
import android.text.style.StrikethroughSpan;
import android.text.style.StyleSpan;
import android.text.style.SubscriptSpan;
import android.text.style.SuperscriptSpan;
import android.text.style.TypefaceSpan;
import android.text.style.UnderlineSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.TableLayout;
import android.widget.TableRow;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 轻量零依赖全场景原生 Markdown / LaTeX / 安全 HTML 富文本渲染器（v4.6.1）：
 * - 代码围栏：支持 ```、````（含 carousel 自动展开）、~~~，代码块与行内代码 100% 原样保护；
 * - 数学与化学公式：块级 $$...$$ / \[...\] / \begin{align*|cases|equation} 与行内 $...$ / \(...\) / \ce / \pu；
 * - 完整 GFM：1~6 级标题、删除线 ~~、粗斜体 ***、边界安全 __ / _、任务复选框与多级缩进列表、
 *   合并连续引用块与 GitHub Alerts 提示卡、原生横向可滚表格、图片标记与自动链接、反斜杠转义；
 * - 安全 HTML 与实体：<sub>/<sup>/<b>/<i>/<u>/<s>/<code>/<mark>/<br>/<hr>/<span abbr>/<a href>/<details>/<summary>、
 *   HTML 注释剥离与命名/数字实体解码，绝不误伤数学比较符 `a < b` 或泛型 `List<String>`；
 * - 零第三方依赖、亮暗双态自适应、流式渲染零闪烁，并提供 `toPlainSummary` 单行摘要净化。
 */
public class MarkdownRenderer {

    private static final Pattern MD_LINK_EXTRACT_PATTERN =
            Pattern.compile("\\[([^\\]\\n]+)]\\(([^)\\s]+)\\)");
    private static final Pattern HORIZONTAL_RULE_HTML_PATTERN =
            Pattern.compile("(?i)^<hr\\s*/?>$");
    private static final Pattern DETAILS_OPEN_ONLY_PATTERN =
            Pattern.compile("(?i)^<details(?:\\s+[^>]*)?>$");
    private static final Pattern DETAILS_CLOSE_ONLY_PATTERN =
            Pattern.compile("(?i)^</details>$");
    private static final Pattern SUMMARY_LINE_PATTERN =
            Pattern.compile("(?i)^(?:<details(?:\\s+[^>]*)?>\\s*)?<summary(?:\\s+[^>]*)?>(.*?)</summary>(?:\\s*</details>)?$");

    private static final float HTML_SCRIPT_RELATIVE_SIZE = 0.76f;
    static final int CODE_COLLAPSE_THRESHOLD_LINES = 20;
    static final int CODE_PREVIEW_LINES = 16;
    private static final java.util.Set<String> PYTHON_DUNDER_NAMES = new java.util.HashSet<>(
            java.util.Arrays.asList(
                    "init", "new", "del", "main", "name", "file", "doc", "all", "path",
                    "str", "repr", "len", "call", "dict", "class", "slots", "version",
                    "enter", "exit", "iter", "next", "eq", "ne", "lt", "le", "gt", "ge",
                    "hash", "bool", "getitem", "setitem", "delitem", "getattr", "setattr",
                    "getattribute", "contains", "add", "sub", "mul", "truediv", "future"
            ));

    /** 富媒体离线精排/可视化预览类型（供离线 WebView KaTeX/Mermaid/SVG/HTML 模块挂接）。 */
    public enum VisualPreviewKind {
        LATEX_DISPLAY,
        MERMAID,
        SVG,
        HTML
    }

    /** 富媒体离线精排/可视化预览静态回调接口（默认安全兜底，支持外部无冲突热挂接）。 */
    public interface RichVisualPreviewHook {
        boolean openPreview(Context ctx, VisualPreviewKind kind, String source, ThemeManager theme);
    }

    private static volatile RichVisualPreviewHook sRichVisualPreviewHook;

    public static void setRichVisualPreviewHook(RichVisualPreviewHook hook) {
        sRichVisualPreviewHook = hook;
    }

    public static RichVisualPreviewHook getRichVisualPreviewHook() {
        return sRichVisualPreviewHook;
    }

    /** 分发离线精排/可视化预览请求；返回 true 表示外部精排视图已接管。 */
    public static boolean dispatchVisualPreview(
            Context ctx,
            VisualPreviewKind kind,
            String source,
            ThemeManager theme
    ) {
        RichVisualPreviewHook hook = sRichVisualPreviewHook;
        if (hook == null || ctx == null || kind == null || source == null) {
            return false;
        }
        try {
            return hook.openPreview(ctx, kind, source, theme != null ? theme : ThemeManager.lightPalette());
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final Map<String, String> HTML_ENTITIES = new HashMap<>();

    static {
        HTML_ENTITIES.put("nbsp", " ");
        HTML_ENTITIES.put("amp", "&");
        HTML_ENTITIES.put("lt", "<");
        HTML_ENTITIES.put("gt", ">");
        HTML_ENTITIES.put("quot", "\"");
        HTML_ENTITIES.put("apos", "'");
        HTML_ENTITIES.put("times", "×");
        HTML_ENTITIES.put("divide", "÷");
        HTML_ENTITIES.put("plusmn", "±");
        HTML_ENTITIES.put("deg", "°");
        HTML_ENTITIES.put("micro", "µ");
        HTML_ENTITIES.put("rarr", "→");
        HTML_ENTITIES.put("larr", "←");
        HTML_ENTITIES.put("harr", "↔");
        HTML_ENTITIES.put("uarr", "↑");
        HTML_ENTITIES.put("darr", "↓");
        HTML_ENTITIES.put("rArr", "⇒");
        HTML_ENTITIES.put("lArr", "⇐");
        HTML_ENTITIES.put("hArr", "⇔");
        HTML_ENTITIES.put("le", "≤");
        HTML_ENTITIES.put("ge", "≥");
        HTML_ENTITIES.put("ne", "≠");
        HTML_ENTITIES.put("asymp", "≈");
        HTML_ENTITIES.put("approx", "≈");
        HTML_ENTITIES.put("equiv", "≡");
        HTML_ENTITIES.put("infin", "∞");
        HTML_ENTITIES.put("minus", "−");
        HTML_ENTITIES.put("middot", "·");
        HTML_ENTITIES.put("bull", "•");
        HTML_ENTITIES.put("mdash", "—");
        HTML_ENTITIES.put("ndash", "–");
        HTML_ENTITIES.put("hellip", "…");
        HTML_ENTITIES.put("copy", "©");
        HTML_ENTITIES.put("reg", "®");
        HTML_ENTITIES.put("trade", "™");
        HTML_ENTITIES.put("permil", "‰");
        HTML_ENTITIES.put("angst", "Å");
        HTML_ENTITIES.put("radic", "√");
        HTML_ENTITIES.put("sum", "∑");
        HTML_ENTITIES.put("prod", "∏");
        HTML_ENTITIES.put("int", "∫");
        HTML_ENTITIES.put("part", "∂");
        HTML_ENTITIES.put("nabla", "∇");
        HTML_ENTITIES.put("forall", "∀");
        HTML_ENTITIES.put("exist", "∃");
        HTML_ENTITIES.put("isin", "∈");
        HTML_ENTITIES.put("notin", "∉");
        HTML_ENTITIES.put("sub", "⊂");
        HTML_ENTITIES.put("sup", "⊃");
        HTML_ENTITIES.put("sube", "⊆");
        HTML_ENTITIES.put("supe", "⊇");
        HTML_ENTITIES.put("cap", "∩");
        HTML_ENTITIES.put("cup", "∪");
        HTML_ENTITIES.put("prop", "∝");
        HTML_ENTITIES.put("sim", "∼");
        HTML_ENTITIES.put("cong", "≅");
        HTML_ENTITIES.put("perp", "⊥");
        HTML_ENTITIES.put("ang", "∠");

        // 希腊字母 HTML 实体
        HTML_ENTITIES.put("alpha", "α");
        HTML_ENTITIES.put("beta", "β");
        HTML_ENTITIES.put("gamma", "γ");
        HTML_ENTITIES.put("delta", "δ");
        HTML_ENTITIES.put("epsilon", "ε");
        HTML_ENTITIES.put("zeta", "ζ");
        HTML_ENTITIES.put("eta", "η");
        HTML_ENTITIES.put("theta", "θ");
        HTML_ENTITIES.put("iota", "ι");
        HTML_ENTITIES.put("kappa", "κ");
        HTML_ENTITIES.put("lambda", "λ");
        HTML_ENTITIES.put("mu", "μ");
        HTML_ENTITIES.put("nu", "ν");
        HTML_ENTITIES.put("xi", "ξ");
        HTML_ENTITIES.put("omicron", "ο");
        HTML_ENTITIES.put("pi", "π");
        HTML_ENTITIES.put("rho", "ρ");
        HTML_ENTITIES.put("sigma", "σ");
        HTML_ENTITIES.put("tau", "τ");
        HTML_ENTITIES.put("upsilon", "υ");
        HTML_ENTITIES.put("phi", "φ");
        HTML_ENTITIES.put("chi", "χ");
        HTML_ENTITIES.put("psi", "ψ");
        HTML_ENTITIES.put("omega", "ω");
        HTML_ENTITIES.put("Alpha", "Α");
        HTML_ENTITIES.put("Beta", "Β");
        HTML_ENTITIES.put("Gamma", "Γ");
        HTML_ENTITIES.put("Delta", "Δ");
        HTML_ENTITIES.put("Epsilon", "Ε");
        HTML_ENTITIES.put("Zeta", "Ζ");
        HTML_ENTITIES.put("Eta", "Η");
        HTML_ENTITIES.put("Theta", "Θ");
        HTML_ENTITIES.put("Iota", "Ι");
        HTML_ENTITIES.put("Kappa", "Κ");
        HTML_ENTITIES.put("Lambda", "Λ");
        HTML_ENTITIES.put("Mu", "Μ");
        HTML_ENTITIES.put("Nu", "Ν");
        HTML_ENTITIES.put("Xi", "Ξ");
        HTML_ENTITIES.put("Omicron", "Ο");
        HTML_ENTITIES.put("Pi", "Π");
        HTML_ENTITIES.put("Rho", "Ρ");
        HTML_ENTITIES.put("Sigma", "Σ");
        HTML_ENTITIES.put("Tau", "Τ");
        HTML_ENTITIES.put("Upsilon", "Υ");
        HTML_ENTITIES.put("Phi", "Φ");
        HTML_ENTITIES.put("Chi", "Χ");
        HTML_ENTITIES.put("Psi", "Ψ");
        HTML_ENTITIES.put("Omega", "Ω");
    }

    /** 提取到的安全 Markdown 外链模型（供纯 JVM 单测校验）。 */
    public static final class MarkdownLink {
        public final String label;
        public final String url;

        public MarkdownLink(String label, String url) {
            this.label = label != null ? label : "";
            this.url = url != null ? url : "";
        }
    }

    /** 表格列对齐方式。 */
    public enum TableAlign {
        LEFT,
        CENTER,
        RIGHT
    }

    /** GitHub Alert 提示卡语义类型。 */
    public enum AlertType {
        NONE(""),
        NOTE("说明"),
        TIP("建议"),
        IMPORTANT("重要"),
        WARNING("注意"),
        CAUTION("警告");

        public final String zhLabel;

        AlertType(String zhLabel) {
            this.zhLabel = zhLabel;
        }
    }

    /** 标准 Markdown 表格纯 Java 数据模型（供纯 JVM 单测与原生 TableLayout 渲染共用）。 */
    public static final class TableData {
        public final List<String> headers;
        public final List<TableAlign> alignments;
        public final List<List<String>> rows;

        public TableData(List<String> headers, List<TableAlign> alignments, List<List<String>> rows) {
            this.headers = headers != null ? Collections.unmodifiableList(headers) : Collections.emptyList();
            this.alignments = alignments != null ? Collections.unmodifiableList(alignments) : Collections.emptyList();
            this.rows = rows != null ? Collections.unmodifiableList(rows) : Collections.emptyList();
        }
    }

    /** Markdown 顶层块类型。 */
    public enum BlockType {
        PROSE,
        CODE,
        DISPLAY_MATH,
        TABLE,
        QUOTE,
        THINK
    }

    /** Markdown 顶层解析块（纯 JVM 可测）。 */
    public static final class Block {
        public final BlockType type;
        public final String content;
        public final String codeLang;
        public final TableData table;
        public final AlertType alertType;
        public final boolean streamingOpen;

        private Block(
                BlockType type,
                String content,
                String codeLang,
                TableData table,
                AlertType alertType,
                boolean streamingOpen
        ) {
            this.type = type;
            this.content = content != null ? content : "";
            this.codeLang = codeLang != null ? codeLang : "";
            this.table = table;
            this.alertType = alertType != null ? alertType : AlertType.NONE;
            this.streamingOpen = streamingOpen;
        }

        public static Block prose(String text) {
            return new Block(BlockType.PROSE, text, "", null, AlertType.NONE, false);
        }

        public static Block code(String lang, String code) {
            return new Block(BlockType.CODE, code, lang, null, AlertType.NONE, false);
        }

        public static Block displayMath(String latex) {
            return new Block(BlockType.DISPLAY_MATH, latex, "", null, AlertType.NONE, false);
        }

        public static Block table(TableData table) {
            return new Block(BlockType.TABLE, "", "", table, AlertType.NONE, false);
        }

        public static Block quote(AlertType alertType, String content) {
            return new Block(BlockType.QUOTE, content, "", null, alertType, false);
        }

        public static Block think(String content, boolean streamingOpen) {
            return new Block(BlockType.THINK, content, "", null, AlertType.NONE, streamingOpen);
        }
    }

    private static final class FenceOpen {
        final char ch;
        final int length;
        final String info;

        FenceOpen(char ch, int length, String info) {
            this.ch = ch;
            this.length = length;
            this.info = info;
        }
    }

    private interface InlineSink {
        void onText(String text);
        void onCode(String code);
        void onMath(String latex);
        void onLink(String label, String url);
        void onBold(String innerRaw);
        void onItalic(String innerRaw);
        void onBoldItalic(String innerRaw);
        void onStrikethrough(String innerRaw);
        void onUnderline(String innerRaw);
        void onHighlight(String innerRaw);
        void onSuperscript(String innerRaw);
        void onSubscript(String innerRaw);
        void onLineBreak();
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

    /**
     * 将 Markdown 源码拆解为代码块、块级公式、原生表格、连续引用/Alert 提示卡与普通段落（纯 JVM 可测）。
     * 严格保证围栏代码块内的一切内容原样保留，不被公式、HTML 或表格解析误伤。
     */
    public static List<Block> parseBlocks(String rawMarkdown) {
        if (rawMarkdown == null || rawMarkdown.isEmpty()) {
            return Collections.emptyList();
        }
        String normalized = rawMarkdown.replace("\r\n", "\n").replace('\r', '\n');
        String[] lines = normalized.split("\n", -1);

        List<Block> blocks = new ArrayList<>();
        boolean inCodeBlock = false;
        char codeFenceChar = '`';
        int codeFenceLen = 3;
        String codeLang = "";
        StringBuilder codeBuf = new StringBuilder();

        boolean inCarousel = false;
        char carouselFenceChar = '`';
        int carouselFenceLen = 4;

        boolean inHtmlComment = false;

        boolean inThinkBlock = false;
        String thinkCloseTag = "";
        StringBuilder thinkBuf = new StringBuilder();

        boolean inDisplayMath = false;
        String displayMathClose = "";
        boolean displayMathKeepClose = false;
        StringBuilder mathBuf = new StringBuilder();

        StringBuilder proseBuf = new StringBuilder();

        int i = 0;
        while (i < lines.length) {
            String line = lines[i];
            String trimmed = line.trim();

            // 1. 代码围栏内部（仅匹配对应字符且长度 >= codeFenceLen 的闭合行）
            if (inCodeBlock) {
                if (isMatchingFenceClose(trimmed, codeFenceChar, codeFenceLen)) {
                    blocks.add(Block.code(codeLang, codeBuf.toString()));
                    inCodeBlock = false;
                    codeLang = "";
                    codeBuf.setLength(0);
                } else {
                    if (codeBuf.length() > 0) codeBuf.append('\n');
                    codeBuf.append(line);
                }
                i++;
                continue;
            }

            // 1.5 多行 <think> / <thought> 思考过程块收拢态
            if (inThinkBlock) {
                int closeIdx = indexOfIgnoreCase(line, thinkCloseTag, 0);
                if (closeIdx >= 0) {
                    String before = line.substring(0, closeIdx);
                    if (!before.trim().isEmpty()) {
                        if (thinkBuf.length() > 0) thinkBuf.append('\n');
                        thinkBuf.append(before);
                    }
                    String thoughtBody = thinkBuf.toString().trim();
                    if (!thoughtBody.isEmpty()) {
                        blocks.add(Block.think(thoughtBody, false));
                    }
                    thinkBuf.setLength(0);
                    inThinkBlock = false;
                    String after = line.substring(closeIdx + thinkCloseTag.length()).trim();
                    thinkCloseTag = "";
                    if (!after.isEmpty()) {
                        if (proseBuf.length() > 0) proseBuf.append('\n');
                        proseBuf.append(after);
                    }
                } else {
                    if (thinkBuf.length() > 0) thinkBuf.append('\n');
                    thinkBuf.append(line);
                }
                i++;
                continue;
            }

            // 2. 多行 HTML 注释收拢（非代码块状态）
            if (inHtmlComment) {
                int endIdx = line.indexOf("-->");
                if (endIdx >= 0) {
                    inHtmlComment = false;
                    String after = line.substring(endIdx + 3).trim();
                    if (!after.isEmpty()) {
                        if (proseBuf.length() > 0) proseBuf.append('\n');
                        proseBuf.append(after);
                    }
                }
                i++;
                continue;
            }

            // 3. 多行块级公式收拢态
            if (inDisplayMath) {
                int closeIdx = findDisplayMathCloseToken(line, displayMathClose);
                if (closeIdx >= 0) {
                    String before = displayMathKeepClose
                            ? line.substring(0, closeIdx + displayMathClose.length())
                            : line.substring(0, closeIdx);
                    if (!before.trim().isEmpty()) {
                        if (mathBuf.length() > 0) mathBuf.append('\n');
                        mathBuf.append(before);
                    }
                    String formula = mathBuf.toString().trim();
                    if (!formula.isEmpty()) {
                        blocks.add(Block.displayMath(formula));
                    }
                    mathBuf.setLength(0);
                    inDisplayMath = false;
                    displayMathKeepClose = false;
                    String after = line.substring(closeIdx + displayMathClose.length()).trim();
                    displayMathClose = "";
                    if (!after.isEmpty()) {
                        if (proseBuf.length() > 0) proseBuf.append('\n');
                        proseBuf.append(after);
                    }
                } else {
                    if (mathBuf.length() > 0) mathBuf.append('\n');
                    mathBuf.append(line);
                }
                i++;
                continue;
            }

            // 4. 若当前在 ````carousel 展开区，检测闭合四反引号
            if (inCarousel && isMatchingFenceClose(trimmed, carouselFenceChar, carouselFenceLen)) {
                inCarousel = false;
                i++;
                continue;
            }

            // 5. 围栏代码块开启：``` / ```` / ~~~
            FenceOpen fence = parseFenceOpen(trimmed);
            if (fence != null) {
                if ("carousel".equalsIgnoreCase(fence.info)) {
                    inCarousel = true;
                    carouselFenceChar = fence.ch;
                    carouselFenceLen = fence.length;
                } else {
                    flushProseBlock(blocks, proseBuf);
                    inCodeBlock = true;
                    codeFenceChar = fence.ch;
                    codeFenceLen = fence.length;
                    codeLang = fence.info;
                    codeBuf.setLength(0);
                }
                i++;
                continue;
            }

            // 6. 整行或多行 HTML 注释 <!-- ... -->（含 carousel 里的 <!-- slide -->）
            if (trimmed.startsWith("<!--")) {
                int endIdx = trimmed.indexOf("-->", 4);
                if (endIdx < 0) {
                    inHtmlComment = true;
                } else {
                    String after = trimmed.substring(endIdx + 3).trim();
                    if (!after.isEmpty()) {
                        if (proseBuf.length() > 0) proseBuf.append('\n');
                        proseBuf.append(after);
                    }
                }
                i++;
                continue;
            }

            // 6.5 <think>...</think> 与 <thought>...</thought> 思考块开启（支持单行/多行/流式未闭合）
            ThinkOpenMatch thinkOpen = matchThinkTagOpen(line);
            if (thinkOpen != null) {
                if (!thinkOpen.beforeText.trim().isEmpty()) {
                    if (proseBuf.length() > 0) proseBuf.append('\n');
                    proseBuf.append(thinkOpen.beforeText);
                }
                flushProseBlock(blocks, proseBuf);
                int sameLineClose = indexOfIgnoreCase(line, thinkOpen.closeTag, thinkOpen.contentStart);
                if (sameLineClose >= 0) {
                    String body = line.substring(thinkOpen.contentStart, sameLineClose).trim();
                    if (!body.isEmpty()) {
                        blocks.add(Block.think(body, false));
                    }
                    String after = line.substring(sameLineClose + thinkOpen.closeTag.length()).trim();
                    if (!after.isEmpty()) {
                        if (proseBuf.length() > 0) proseBuf.append('\n');
                        proseBuf.append(after);
                    }
                } else {
                    inThinkBlock = true;
                    thinkCloseTag = thinkOpen.closeTag;
                    thinkBuf.setLength(0);
                    String rest = line.substring(thinkOpen.contentStart);
                    if (!rest.trim().isEmpty()) {
                        thinkBuf.append(rest);
                    }
                }
                i++;
                continue;
            }

            // 7. 独立 <details> / </details> 壳行安静剥除，<summary> 行保留清晰标题
            if (DETAILS_OPEN_ONLY_PATTERN.matcher(trimmed).matches()
                    || DETAILS_CLOSE_ONLY_PATTERN.matcher(trimmed).matches()) {
                i++;
                continue;
            }
            Matcher summaryMatcher = SUMMARY_LINE_PATTERN.matcher(trimmed);
            if (summaryMatcher.matches()) {
                String summaryText = summaryMatcher.group(1) != null ? summaryMatcher.group(1).trim() : "";
                if (!summaryText.isEmpty()) {
                    if (proseBuf.length() > 0) proseBuf.append('\n');
                    proseBuf.append("**▸ ").append(summaryText).append("**");
                }
                i++;
                continue;
            }

            // 8. 独立 LaTeX 环境 \begin{equation} / \begin{align*} / \begin{aligned} / \begin{gather*} / \begin{cases}
            String envClose = LatexMathRenderer.matchStandaloneEnvironmentStart(line);
            if (envClose != null) {
                flushProseBlock(blocks, proseBuf);
                int sameLineClose = findDisplayMathCloseToken(trimmed, envClose);
                if (sameLineClose >= 0) {
                    String envFormula = trimmed.substring(0, sameLineClose + envClose.length()).trim();
                    blocks.add(Block.displayMath(envFormula));
                    String after = trimmed.substring(sameLineClose + envClose.length()).trim();
                    if (!after.isEmpty()) {
                        proseBuf.append(after);
                    }
                } else {
                    inDisplayMath = true;
                    displayMathClose = envClose;
                    displayMathKeepClose = true;
                    mathBuf.setLength(0);
                    mathBuf.append(line);
                }
                i++;
                continue;
            }

            // 9. 单行独立块级公式 $$...$$ 或 \[...\]（容忍前导空格）
            String singleMath = LatexMathRenderer.extractSingleLineDisplayMath(line);
            if (singleMath != null) {
                flushProseBlock(blocks, proseBuf);
                blocks.add(Block.displayMath(singleMath));
                i++;
                continue;
            }

            // 10. 多行块级公式起始行 $$ 或 \[
            if (trimmed.equals("$$")
                    || (trimmed.startsWith("$$") && findDisplayMathCloseToken(trimmed.substring(2), "$$") < 0)) {
                flushProseBlock(blocks, proseBuf);
                inDisplayMath = true;
                displayMathClose = "$$";
                displayMathKeepClose = false;
                mathBuf.setLength(0);
                String rest = trimmed.substring(2).trim();
                if (!rest.isEmpty()) {
                    mathBuf.append(rest);
                }
                i++;
                continue;
            }
            if (trimmed.equals("\\[")
                    || (trimmed.startsWith("\\[") && findDisplayMathCloseToken(trimmed.substring(2), "\\]") < 0)) {
                flushProseBlock(blocks, proseBuf);
                inDisplayMath = true;
                displayMathClose = "\\]";
                displayMathKeepClose = false;
                mathBuf.setLength(0);
                String rest = trimmed.substring(2).trim();
                if (!rest.isEmpty()) {
                    mathBuf.append(rest);
                }
                i++;
                continue;
            }

            // 11. 连续引用块与 GitHub Alerts（> [!NOTE] / [!TIP] / [!IMPORTANT] / [!WARNING] / [!CAUTION]）
            if (trimmed.equals(">") || trimmed.startsWith("> ")) {
                flushProseBlock(blocks, proseBuf);
                List<String> quoteLines = new ArrayList<>();
                int j = i;
                while (j < lines.length) {
                    String qt = lines[j].trim();
                    if (qt.equals(">")) {
                        quoteLines.add("");
                        j++;
                    } else if (qt.startsWith("> ")) {
                        quoteLines.add(qt.substring(2));
                        j++;
                    } else if (qt.startsWith(">")) {
                        quoteLines.add(qt.substring(1).trim());
                        j++;
                    } else {
                        break;
                    }
                }
                blocks.add(buildQuoteBlock(quoteLines));
                i = j;
                continue;
            }

            // 12. 标准 Markdown 表格（表头行 + 分隔行 |---| + 零或多行数据）
            if (i + 1 < lines.length && isTableHeaderAndSeparator(line, lines[i + 1])) {
                flushProseBlock(blocks, proseBuf);
                List<String> headers = splitTableRowCells(line);
                List<TableAlign> aligns = parseTableAlignments(lines[i + 1]);
                int colCount = Math.max(headers.size(), aligns.size());
                List<List<String>> rows = new ArrayList<>();
                int j = i + 2;
                while (j < lines.length) {
                    String rowLine = lines[j];
                    String rowTrimmed = rowLine.trim();
                    if (rowTrimmed.isEmpty()
                            || parseFenceOpen(rowTrimmed) != null
                            || parseHeadingLevel(rowTrimmed) > 0
                            || isHorizontalRuleLine(rowTrimmed)
                            || rowTrimmed.equals("$$")
                            || rowTrimmed.equals("\\[")
                            || LatexMathRenderer.extractSingleLineDisplayMath(rowLine) != null
                            || LatexMathRenderer.matchStandaloneEnvironmentStart(rowLine) != null
                            || !rowTrimmed.contains("|")) {
                        break;
                    }
                    List<String> cells = splitTableRowCells(rowLine);
                    if (cells.isEmpty()) break;
                    colCount = Math.max(colCount, cells.size());
                    rows.add(cells);
                    j++;
                }
                List<String> paddedHeaders = padRowCells(headers, colCount);
                List<TableAlign> paddedAligns = padTableAligns(aligns, colCount);
                List<List<String>> paddedRows = new ArrayList<>(rows.size());
                for (List<String> r : rows) {
                    paddedRows.add(Collections.unmodifiableList(padRowCells(r, colCount)));
                }
                blocks.add(Block.table(new TableData(paddedHeaders, paddedAligns, paddedRows)));
                i = j;
                continue;
            }

            // 13. 普通正文行
            if (proseBuf.length() > 0) proseBuf.append('\n');
            proseBuf.append(line);
            i++;
        }

        if (inCodeBlock) {
            blocks.add(Block.code(codeLang, codeBuf.toString()));
        } else if (inThinkBlock) {
            String thoughtBody = thinkBuf.toString().trim();
            if (!thoughtBody.isEmpty()) {
                blocks.add(Block.think(thoughtBody, true));
            }
        } else if (inDisplayMath) {
            String formula = mathBuf.toString().trim();
            if (!formula.isEmpty()) {
                blocks.add(Block.displayMath(formula));
            }
        } else {
            flushProseBlock(blocks, proseBuf);
        }
        return blocks;
    }

    /** 将单段行内 Markdown 转为清洗后的纯文本（纯 JVM 可测，走与 UI 同源词法机）。 */
    public static String renderInlineToPlainText(String text) {
        if (text == null || text.isEmpty()) return "";
        StringBuilder out = new StringBuilder(text.length());
        scanInline(text, new InlineSink() {
            @Override
            public void onText(String t) {
                out.append(t);
            }

            @Override
            public void onCode(String code) {
                out.append(code);
            }

            @Override
            public void onMath(String latex) {
                out.append(LatexMathRenderer.toReadablePlainText(latex));
            }

            @Override
            public void onLink(String label, String url) {
                out.append(renderInlineToPlainText(label));
            }

            @Override
            public void onBold(String innerRaw) {
                out.append(renderInlineToPlainText(innerRaw));
            }

            @Override
            public void onItalic(String innerRaw) {
                out.append(renderInlineToPlainText(innerRaw));
            }

            @Override
            public void onBoldItalic(String innerRaw) {
                out.append(renderInlineToPlainText(innerRaw));
            }

            @Override
            public void onStrikethrough(String innerRaw) {
                out.append(renderInlineToPlainText(innerRaw));
            }

            @Override
            public void onUnderline(String innerRaw) {
                out.append(renderInlineToPlainText(innerRaw));
            }

            @Override
            public void onHighlight(String innerRaw) {
                out.append(renderInlineToPlainText(innerRaw));
            }

            @Override
            public void onSuperscript(String innerRaw) {
                out.append(LatexMathRenderer.formatScriptPlain(renderInlineToPlainText(innerRaw), true));
            }

            @Override
            public void onSubscript(String innerRaw) {
                out.append(LatexMathRenderer.formatScriptPlain(renderInlineToPlainText(innerRaw), false));
            }

            @Override
            public void onLineBreak() {
                out.append('\n');
            }
        });
        return out.toString();
    }

    /** 将整篇 Markdown 转为清洗后的可读纯文本（保留代码块原样，供纯 JVM 端到端校验）。 */
    public static String renderMarkdownToPlainText(String rawMarkdown) {
        List<Block> blocks = parseBlocks(rawMarkdown);
        if (blocks.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < blocks.size(); i++) {
            Block b = blocks.get(i);
            if (i > 0 && sb.length() > 0 && sb.charAt(sb.length() - 1) != '\n') {
                sb.append('\n');
            }
            if (b.type == BlockType.CODE) {
                sb.append(b.content);
            } else if (b.type == BlockType.THINK) {
                sb.append("[思考过程] ");
                appendProseLinesPlain(sb, b.content);
            } else if (b.type == BlockType.DISPLAY_MATH) {
                sb.append(LatexMathRenderer.toReadablePlainText(b.content));
            } else if (b.type == BlockType.TABLE && b.table != null) {
                appendTablePlainText(sb, b.table);
            } else if (b.type == BlockType.QUOTE) {
                if (b.alertType != AlertType.NONE) {
                    sb.append('[').append(b.alertType.zhLabel).append("] ");
                }
                appendProseLinesPlain(sb, b.content);
            } else {
                appendProseLinesPlain(sb, b.content);
            }
        }
        return sb.toString();
    }

    /**
     * 轻量单行摘要净化（用于首页消息列表 subtitle、群聊预览、切换面板摘要等单行纯文本处）：
     * 优先跳过 `<think>...</think>` 思考过程草稿，彻底去掉 Markdown/LaTeX/HTML 源码噪声，
     * 折合为干净自然的一行大白话预览。
     */
    public static String toPlainSummary(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        List<Block> blocks = parseBlocks(raw);
        if (blocks.isEmpty()) return "";
        StringBuilder mainSb = new StringBuilder();
        boolean hasThinkOnly = false;
        for (Block b : blocks) {
            if (b.type == BlockType.THINK) {
                hasThinkOnly = true;
                continue;
            }
            if (mainSb.length() > 0) mainSb.append(' ');
            if (b.type == BlockType.CODE) {
                mainSb.append(b.content);
            } else if (b.type == BlockType.DISPLAY_MATH) {
                mainSb.append(LatexMathRenderer.toReadablePlainText(b.content));
            } else if (b.type == BlockType.TABLE && b.table != null) {
                appendTablePlainText(mainSb, b.table);
            } else if (b.type == BlockType.QUOTE) {
                if (b.alertType != AlertType.NONE) {
                    mainSb.append('[').append(b.alertType.zhLabel).append("] ");
                }
                appendProseLinesPlain(mainSb, b.content);
            } else {
                appendProseLinesPlain(mainSb, b.content);
            }
        }
        String rendered = mainSb.toString().trim();
        if (rendered.isEmpty() && hasThinkOnly) {
            return "思考中…";
        }
        if (rendered.isEmpty()) return "";
        return rendered.replace('\r', ' ')
                .replace('\n', ' ')
                .replace('\t', ' ')
                .replaceAll(" {2,}", " ")
                .trim();
    }

    private static void appendProseLinesPlain(StringBuilder sb, String prose) {
        if (prose == null || prose.isEmpty()) return;
        String[] lines = prose.split("\n", -1);
        for (int li = 0; li < lines.length; li++) {
            if (li > 0) sb.append('\n');
            String line = lines[li];
            String trimmed = line.trim();
            if (isHorizontalRuleLine(trimmed)) continue;
            int headingLevel = parseHeadingLevel(trimmed);
            if (headingLevel > 0) {
                sb.append(renderInlineToPlainText(trimmed.substring(headingLevel).trim()));
                continue;
            }
            TaskListItem task = parseTaskListItem(line);
            if (task != null) {
                sb.append(task.checked ? "☑ " : "☐ ").append(renderInlineToPlainText(task.content));
                continue;
            }
            UnorderedListItem ul = parseUnorderedListItem(line);
            if (ul != null) {
                sb.append("• ").append(renderInlineToPlainText(ul.content));
                continue;
            }
            OrderedListItem ol = parseOrderedListItem(line);
            if (ol != null) {
                sb.append(ol.marker).append(' ').append(renderInlineToPlainText(ol.content));
                continue;
            }
            sb.append(renderInlineToPlainText(line));
        }
    }

    private static void appendTablePlainText(StringBuilder sb, TableData table) {
        for (int c = 0; c < table.headers.size(); c++) {
            if (c > 0) sb.append('\t');
            sb.append(renderInlineToPlainText(table.headers.get(c)));
        }
        for (List<String> row : table.rows) {
            sb.append('\n');
            for (int c = 0; c < row.size(); c++) {
                if (c > 0) sb.append('\t');
                sb.append(renderInlineToPlainText(row.get(c)));
            }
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

            List<Block> blocks = parseBlocks(rawMarkdown);
            for (Block block : blocks) {
                if (block.type == BlockType.CODE) {
                    addCodeBlockView(ctx, container, block.codeLang, block.content, safeTheme, scaledSp, density);
                } else if (block.type == BlockType.THINK) {
                    addThinkBlockView(ctx, container, block.content, block.streamingOpen, safeTheme, scaledSp, density);
                } else if (block.type == BlockType.DISPLAY_MATH) {
                    View formulaView = LatexMathRenderer.buildDisplayFormulaView(
                            ctx, block.content, safeTheme, scaledSp, density);
                    if (formulaView != null) {
                        container.addView(formulaView);
                    }
                } else if (block.type == BlockType.TABLE && block.table != null) {
                    addTableView(ctx, container, block.table, safeTheme, scaledSp, defaultColor, density);
                } else if (block.type == BlockType.QUOTE) {
                    addQuoteOrAlertView(ctx, container, block.alertType, block.content, safeTheme, scaledSp, density);
                } else {
                    flushProse(ctx, container, block.content, safeTheme, scaledSp, defaultColor, density);
                }
            }
        }

        if (sources != null && sources.length() > 0) {
            View strip = SourceCardsViewBuilder.buildStrip(ctx, sources, safeTheme);
            if (strip != null) {
                container.addView(strip);
            }
        }
    }

    private static void flushProseBlock(List<Block> blocks, StringBuilder proseBuf) {
        String text = proseBuf.toString().trim();
        proseBuf.setLength(0);
        if (!text.isEmpty()) {
            blocks.add(Block.prose(text));
        }
    }

    private static void flushProse(
            Context ctx,
            LinearLayout container,
            String rawProse,
            ThemeManager theme,
            float scaledSp,
            int defaultColor,
            float density
    ) {
        String text = rawProse != null ? rawProse.trim() : "";
        if (text.isEmpty()) return;

        String[] lines = text.split("\n");
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        int mutedColor = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);
        int checkedColor = ThemeManager.parseColorSafe(theme.accentTextHex(),
                ThemeManager.parseColorSafe(theme.accent, Color.DKGRAY));

        for (String line : lines) {
            String trimmed = line.trim();

            if (isHorizontalRuleLine(trimmed)) {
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

            if (ssb.length() > 0) ssb.append('\n');

            int headingLevel = parseHeadingLevel(trimmed);
            if (headingLevel > 0) {
                float[] scales = {1.0f, 1.20f, 1.14f, 1.08f, 1.04f, 1.00f, 0.96f};
                String colorHex = headingLevel <= 4 ? theme.textPrimary : theme.textSecondary;
                appendHeading(ctx, ssb, trimmed.substring(headingLevel).trim(), scales[headingLevel], colorHex, theme);
                continue;
            }

            TaskListItem task = parseTaskListItem(line);
            if (task != null) {
                int start = ssb.length();
                ssb.append(indentForLevel(task.indentLevel)).append(task.checked ? "☑ " : "☐ ");
                ssb.setSpan(new ForegroundColorSpan(task.checked ? checkedColor : mutedColor),
                        start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new StyleSpan(Typeface.BOLD),
                        start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                appendInline(ctx, ssb, task.content, theme);
                continue;
            }

            UnorderedListItem ul = parseUnorderedListItem(line);
            if (ul != null) {
                int start = ssb.length();
                String bullet = ul.indentLevel == 0 ? "• " : (ul.indentLevel == 1 ? "◦ " : "▪ ");
                ssb.append(indentForLevel(ul.indentLevel)).append(bullet);
                ssb.setSpan(new ForegroundColorSpan(mutedColor),
                        start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new StyleSpan(Typeface.BOLD),
                        start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                appendInline(ctx, ssb, ul.content, theme);
                continue;
            }

            OrderedListItem ol = parseOrderedListItem(line);
            if (ol != null) {
                int start = ssb.length();
                ssb.append(indentForLevel(ol.indentLevel)).append(ol.marker).append(' ');
                ssb.setSpan(new ForegroundColorSpan(mutedColor),
                        start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new StyleSpan(Typeface.BOLD),
                        start, ssb.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                appendInline(ctx, ssb, ol.content, theme);
                continue;
            }

            appendInline(ctx, ssb, line, theme);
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
        if (text == null || text.isEmpty()) return;
        int codeBg = ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY);
        int codeFg = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int boldFg = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
        int highlightBg = ThemeManager.parseColorSafe(theme.amberSoftHex(), Color.YELLOW);
        int linkFg = ThemeManager.parseColorSafe(theme.accentTextHex(),
                ThemeManager.parseColorSafe(ThemeManager.LIGHT_ACCENT_TEXT, Color.BLUE));

        scanInline(text, new InlineSink() {
            @Override
            public void onText(String plain) {
                ssb.append(plain);
            }

            @Override
            public void onCode(String code) {
                int start = ssb.length();
                ssb.append('\u00A0').append(code).append('\u00A0');
                int end = ssb.length();
                ssb.setSpan(new TypefaceSpan("monospace"), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new BackgroundColorSpan(codeBg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new ForegroundColorSpan(codeFg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new RelativeSizeSpan(0.92f), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }

            @Override
            public void onMath(String latex) {
                LatexMathRenderer.appendInlineMath(ssb, latex);
            }

            @Override
            public void onLink(String label, String url) {
                int start = ssb.length();
                appendInline(ctx, ssb, label, theme);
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
            }

            @Override
            public void onBold(String innerRaw) {
                int start = ssb.length();
                appendInline(ctx, ssb, innerRaw, theme);
                int end = ssb.length();
                if (end > start) {
                    ssb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new ForegroundColorSpan(boldFg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }

            @Override
            public void onItalic(String innerRaw) {
                int start = ssb.length();
                appendInline(ctx, ssb, innerRaw, theme);
                int end = ssb.length();
                if (end > start) {
                    ssb.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }

            @Override
            public void onBoldItalic(String innerRaw) {
                int start = ssb.length();
                appendInline(ctx, ssb, innerRaw, theme);
                int end = ssb.length();
                if (end > start) {
                    ssb.setSpan(new StyleSpan(Typeface.BOLD_ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new ForegroundColorSpan(boldFg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }

            @Override
            public void onStrikethrough(String innerRaw) {
                int start = ssb.length();
                appendInline(ctx, ssb, innerRaw, theme);
                int end = ssb.length();
                if (end > start) {
                    ssb.setSpan(new StrikethroughSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }

            @Override
            public void onUnderline(String innerRaw) {
                int start = ssb.length();
                appendInline(ctx, ssb, innerRaw, theme);
                int end = ssb.length();
                if (end > start) {
                    ssb.setSpan(new UnderlineSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }

            @Override
            public void onHighlight(String innerRaw) {
                int start = ssb.length();
                appendInline(ctx, ssb, innerRaw, theme);
                int end = ssb.length();
                if (end > start) {
                    ssb.setSpan(new BackgroundColorSpan(highlightBg), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }

            @Override
            public void onSuperscript(String innerRaw) {
                int start = ssb.length();
                appendInline(ctx, ssb, innerRaw, theme);
                int end = ssb.length();
                if (end > start) {
                    ssb.setSpan(new SuperscriptSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new RelativeSizeSpan(HTML_SCRIPT_RELATIVE_SIZE), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }

            @Override
            public void onSubscript(String innerRaw) {
                int start = ssb.length();
                appendInline(ctx, ssb, innerRaw, theme);
                int end = ssb.length();
                if (end > start) {
                    ssb.setSpan(new SubscriptSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new RelativeSizeSpan(HTML_SCRIPT_RELATIVE_SIZE), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                }
            }

            @Override
            public void onLineBreak() {
                ssb.append('\n');
            }
        });
    }

    // ==================== 统一行内词法状态机（Android 与 JVM 同源） ====================

    private static void scanInline(String text, InlineSink sink) {
        if (text == null || text.isEmpty()) return;
        int i = 0;
        int n = text.length();
        StringBuilder plainBuf = new StringBuilder();

        while (i < n) {
            char c = text.charAt(i);

            // 1. 行内代码 `...`（最高优先级，内部原样不解析公式/HTML/实体）
            if (c == '`') {
                int tickCount = 1;
                while (i + tickCount < n && text.charAt(i + tickCount) == '`') {
                    tickCount++;
                }
                int close = findClosingBackticks(text, i + tickCount, tickCount);
                if (close >= i + tickCount) {
                    flushPlain(plainBuf, sink);
                    String code = text.substring(i + tickCount, close);
                    if (tickCount > 1 && code.length() >= 2 && code.startsWith(" ") && code.endsWith(" ")) {
                        code = code.substring(1, code.length() - 1);
                    }
                    sink.onCode(code);
                    i = close + tickCount;
                    continue;
                }
            }

            // 2. HTML 注释 <!-- ... --> 剥离
            if (c == '<' && text.startsWith("<!--", i)) {
                int endComment = text.indexOf("-->", i + 4);
                if (endComment >= 0) {
                    i = endComment + 3;
                    continue;
                }
            }

            // 3. 自动链接 <https://...> / <http://...>
            if (c == '<' && (text.startsWith("<https://", i) || text.startsWith("<http://", i))) {
                int gt = text.indexOf('>', i + 1);
                if (gt > i + 8) {
                    String autoUrl = text.substring(i + 1, gt).trim();
                    if (!autoUrl.contains(" ") && !autoUrl.contains("\n") && !autoUrl.contains("<")) {
                        flushPlain(plainBuf, sink);
                        sink.onLink(autoUrl, autoUrl);
                        i = gt + 1;
                        continue;
                    }
                }
            }

            // 4. 白名单安全 HTML 标签（绝不误伤 a < b && c > d 或 List<String>）
            if (c == '<') {
                int nextIdx = tryConsumeInlineHtmlTag(text, i, plainBuf, sink);
                if (nextIdx > i) {
                    i = nextIdx;
                    continue;
                }
            }

            // 5. Markdown 图片 ![说明](url) -> 清爽 [图片：说明]
            if (c == '!' && i + 1 < n && text.charAt(i + 1) == '[') {
                int[] linkBounds = parseMarkdownLinkAt(text, i + 1);
                if (linkBounds != null) {
                    String alt = text.substring(i + 2, linkBounds[0]).trim();
                    String url = text.substring(linkBounds[1], linkBounds[2]).trim();
                    String display = alt.isEmpty() ? "[图片]" : ("[图片：" + alt + "]");
                    flushPlain(plainBuf, sink);
                    if (isSafeExternalUrl(url)) {
                        sink.onLink(display, url);
                    } else {
                        sink.onText(display);
                    }
                    i = linkBounds[3];
                    continue;
                }
            }

            // 6. Markdown 链接 [标题](url)（本地 file:/// 等非 http/https 链接仅干净显示标题）
            if (c == '[') {
                int[] linkBounds = parseMarkdownLinkAt(text, i);
                if (linkBounds != null) {
                    String label = text.substring(i + 1, linkBounds[0]);
                    String url = text.substring(linkBounds[1], linkBounds[2]).trim();
                    flushPlain(plainBuf, sink);
                    sink.onLink(label, url);
                    i = linkBounds[3];
                    continue;
                }
            }

            // 7. 行内公式 \(...\) 先于反斜杠转义检查
            if (c == '\\' && i + 1 < n && text.charAt(i + 1) == '(') {
                LatexMathRenderer.InlineMathMatch match = LatexMathRenderer.matchInlineMathAt(text, i);
                if (match != null) {
                    flushPlain(plainBuf, sink);
                    sink.onMath(match.latex);
                    i = match.endIndexExclusive;
                    continue;
                }
            }

            // 8. Markdown 反斜杠转义：\$ \* \_ \# \[ \] \| \~ \`
            if (c == '\\' && i + 1 < n) {
                char next = text.charAt(i + 1);
                if (isMarkdownEscapable(next)) {
                    plainBuf.append(next);
                    i += 2;
                    continue;
                }
            }

            // 9. 行内数学公式 $...$ / 段中内嵌 $$...$$
            if (c == '$') {
                LatexMathRenderer.InlineMathMatch match = LatexMathRenderer.matchInlineMathAt(text, i);
                if (match != null) {
                    flushPlain(plainBuf, sink);
                    sink.onMath(match.latex);
                    i = match.endIndexExclusive;
                    continue;
                }
            }

            // 10. 删除线 ~~...~~
            if (c == '~' && i + 1 < n && text.charAt(i + 1) == '~') {
                int close = findClosingMarker(text, i + 2, "~~");
                if (close > i + 2) {
                    flushPlain(plainBuf, sink);
                    sink.onStrikethrough(text.substring(i + 2, close));
                    i = close + 2;
                    continue;
                }
            }

            // 11. 粗斜体 ***...***
            if (c == '*' && i + 2 < n && text.charAt(i + 1) == '*' && text.charAt(i + 2) == '*') {
                int close = findClosingMarker(text, i + 3, "***");
                if (close > i + 3) {
                    flushPlain(plainBuf, sink);
                    sink.onBoldItalic(text.substring(i + 3, close));
                    i = close + 3;
                    continue;
                }
            }

            // 12. 粗体 **...**
            if (c == '*' && i + 1 < n && text.charAt(i + 1) == '*') {
                int close = findClosingMarker(text, i + 2, "**");
                if (close > i + 2) {
                    flushPlain(plainBuf, sink);
                    sink.onBold(text.substring(i + 2, close));
                    i = close + 2;
                    continue;
                }
            }

            // 13. 边界安全的双下划线粗体 __...__（防 __init__ / foo__bar 误伤）
            if (c == '_' && i + 1 < n && text.charAt(i + 1) == '_' && isSafeUnderscoreOpen(text, i, 2)) {
                int close = findClosingUnderscore(text, i + 2, 2);
                if (close > i + 2) {
                    String inner = text.substring(i + 2, close);
                    if (!PYTHON_DUNDER_NAMES.contains(inner)) {
                        flushPlain(plainBuf, sink);
                        sink.onBold(inner);
                        i = close + 2;
                        continue;
                    }
                }
            }

            // 14. 斜体 *...*
            if (c == '*' && i + 1 < n && !Character.isWhitespace(text.charAt(i + 1))) {
                int close = findClosingSingleAsterisk(text, i + 1);
                if (close > i + 1) {
                    flushPlain(plainBuf, sink);
                    sink.onItalic(text.substring(i + 1, close));
                    i = close + 1;
                    continue;
                }
            }

            // 15. 边界安全的单下划线斜体 _..._（彻底放行 foo_bar_baz / C_V 等代码变量）
            if (c == '_' && isSafeUnderscoreOpen(text, i, 1)) {
                int close = findClosingUnderscore(text, i + 1, 1);
                if (close > i + 1) {
                    flushPlain(plainBuf, sink);
                    sink.onItalic(text.substring(i + 1, close));
                    i = close + 1;
                    continue;
                }
            }

            // 16. HTML 命名与数字实体解码 &times; / &#8594; / &#x2192;
            if (c == '&') {
                int[] nextIdx = new int[1];
                String decoded = tryDecodeHtmlEntityAt(text, i, nextIdx);
                if (decoded != null) {
                    plainBuf.append(decoded);
                    i = nextIdx[0];
                    continue;
                }
            }

            plainBuf.append(c);
            i++;
        }

        flushPlain(plainBuf, sink);
    }

    private static void flushPlain(StringBuilder plainBuf, InlineSink sink) {
        if (plainBuf.length() > 0) {
            sink.onText(plainBuf.toString());
            plainBuf.setLength(0);
        }
    }

    private static boolean isMarkdownEscapable(char c) {
        return c == '$' || c == '*' || c == '_' || c == '#'
                || c == '[' || c == ']' || c == '|' || c == '~' || c == '`';
    }

    private static boolean isWordCharForUnderscore(char c) {
        return Character.isLetterOrDigit(c) || c == '_';
    }

    private static boolean isSafeUnderscoreOpen(String text, int index, int count) {
        int n = text.length();
        if (index + count >= n) return false;
        if (index > 0 && isWordCharForUnderscore(text.charAt(index - 1))) return false;
        char after = text.charAt(index + count);
        return !Character.isWhitespace(after) && after != '_';
    }

    private static int findClosingUnderscore(String text, int from, int count) {
        int n = text.length();
        int i = from;
        while (i + count <= n) {
            char c = text.charAt(i);
            if (c == '`') {
                int closeTick = text.indexOf('`', i + 1);
                if (closeTick > i) {
                    i = closeTick + 1;
                    continue;
                }
            }
            if (c == '\\' && i + 1 < n) {
                i += 2;
                continue;
            }
            if (c == '$' || (c == '\\' && i + 1 < n && text.charAt(i + 1) == '(')) {
                LatexMathRenderer.InlineMathMatch m = LatexMathRenderer.matchInlineMathAt(text, i);
                if (m != null) {
                    i = m.endIndexExclusive;
                    continue;
                }
            }
            if (c == '_') {
                boolean match = true;
                for (int k = 1; k < count; k++) {
                    if (text.charAt(i + k) != '_') {
                        match = false;
                        break;
                    }
                }
                if (match) {
                    boolean prevValid = i > from && !Character.isWhitespace(text.charAt(i - 1)) && text.charAt(i - 1) != '_';
                    boolean nextValid = (i + count >= n) || !isWordCharForUnderscore(text.charAt(i + count));
                    if (prevValid && nextValid) {
                        return i;
                    }
                    i += count;
                    continue;
                }
            }
            i++;
        }
        return -1;
    }

    /** 解析 `[label](url)`，返回 `{labelClose, urlStart, urlEnd, afterCloseParen}`，支持 URL 内平衡括号。 */
    private static int[] parseMarkdownLinkAt(String text, int openBracket) {
        int n = text.length();
        if (openBracket < 0 || openBracket >= n || text.charAt(openBracket) != '[') return null;
        int labelClose = -1;
        int bDepth = 0;
        for (int i = openBracket + 1; i < n; i++) {
            char c = text.charAt(i);
            if (c == '\n') return null;
            if (c == '\\' && i + 1 < n) {
                i++;
                continue;
            }
            if (c == '[') bDepth++;
            else if (c == ']') {
                if (bDepth == 0) {
                    labelClose = i;
                    break;
                }
                bDepth--;
            }
        }
        if (labelClose <= openBracket + 1 || labelClose + 1 >= n || text.charAt(labelClose + 1) != '(') {
            return null;
        }
        int urlStart = labelClose + 2;
        int parenDepth = 1;
        for (int j = urlStart; j < n; j++) {
            char c = text.charAt(j);
            if (c == '\n') return null;
            if (c == '\\' && j + 1 < n) {
                j++;
                continue;
            }
            if (c == '(') parenDepth++;
            else if (c == ')') {
                parenDepth--;
                if (parenDepth == 0) {
                    if (j <= urlStart) return null;
                    return new int[]{labelClose, urlStart, j, j + 1};
                }
            }
        }
        return null;
    }

    private static int findClosingBackticks(String text, int from, int count) {
        int n = text.length();
        int i = from;
        while (i < n) {
            if (text.charAt(i) == '`') {
                int run = 1;
                while (i + run < n && text.charAt(i + run) == '`') {
                    run++;
                }
                if (run == count) {
                    return i;
                }
                i += run;
                continue;
            }
            i++;
        }
        return -1;
    }

    private static int findClosingMarker(String text, int from, String marker) {
        int n = text.length();
        int mLen = marker.length();
        int i = from;
        while (i + mLen <= n) {
            char c = text.charAt(i);
            if (c == '`') {
                int closeTick = text.indexOf('`', i + 1);
                if (closeTick > i) {
                    i = closeTick + 1;
                    continue;
                }
            }
            if (c == '\\' && i + 1 < n && isMarkdownEscapable(text.charAt(i + 1))) {
                i += 2;
                continue;
            }
            if (c == '$' || (c == '\\' && i + 1 < n && text.charAt(i + 1) == '(')) {
                LatexMathRenderer.InlineMathMatch m = LatexMathRenderer.matchInlineMathAt(text, i);
                if (m != null) {
                    i = m.endIndexExclusive;
                    continue;
                }
            }
            if (text.startsWith(marker, i)) {
                return i;
            }
            i++;
        }
        return -1;
    }

    private static int findClosingSingleAsterisk(String text, int from) {
        int n = text.length();
        int i = from;
        while (i < n) {
            char c = text.charAt(i);
            if (c == '`') {
                int closeTick = text.indexOf('`', i + 1);
                if (closeTick > i) {
                    i = closeTick + 1;
                    continue;
                }
            }
            if (c == '\\' && i + 1 < n && isMarkdownEscapable(text.charAt(i + 1))) {
                i += 2;
                continue;
            }
            if (c == '$' || (c == '\\' && i + 1 < n && text.charAt(i + 1) == '(')) {
                LatexMathRenderer.InlineMathMatch m = LatexMathRenderer.matchInlineMathAt(text, i);
                if (m != null) {
                    i = m.endIndexExclusive;
                    continue;
                }
            }
            if (c == '*') {
                if (i + 1 < n && text.charAt(i + 1) == '*') {
                    i += 2;
                    continue;
                }
                if (i > from && !Character.isWhitespace(text.charAt(i - 1))) {
                    return i;
                }
            }
            i++;
        }
        return -1;
    }

    // ==================== 白名单 HTML 标签与 HTML 实体解码 ====================

    private static boolean isSupportedInlineHtmlTag(String tagName) {
        return "span".equals(tagName)
                || "sub".equals(tagName) || "sup".equals(tagName)
                || "strong".equals(tagName) || "b".equals(tagName)
                || "em".equals(tagName) || "i".equals(tagName)
                || "u".equals(tagName)
                || "s".equals(tagName) || "del".equals(tagName) || "strike".equals(tagName)
                || "code".equals(tagName) || "mark".equals(tagName)
                || "a".equals(tagName)
                || "details".equals(tagName) || "summary".equals(tagName);
    }

    private static int tryConsumeInlineHtmlTag(String text, int start, StringBuilder plainBuf, InlineSink sink) {
        int n = text.length();
        if (start + 2 >= n || text.charAt(start) != '<') return -1;

        int nameStart = start + 1;
        boolean closingTag = false;
        if (text.charAt(nameStart) == '/') {
            closingTag = true;
            nameStart++;
        }
        int nameEnd = nameStart;
        while (nameEnd < n && Character.isLetter(text.charAt(nameEnd))) {
            nameEnd++;
        }
        if (nameEnd == nameStart) return -1;
        String tagName = text.substring(nameStart, nameEnd).toLowerCase(Locale.ROOT);
        if (nameEnd < n) {
            char afterName = text.charAt(nameEnd);
            if (afterName != '>' && afterName != '/' && !Character.isWhitespace(afterName)) {
                return -1;
            }
        }

        if (!"br".equals(tagName) && !"hr".equals(tagName) && !isSupportedInlineHtmlTag(tagName)) {
            return -1;
        }

        int openTagEnd = findHtmlTagClose(text, nameEnd);
        if (openTagEnd < 0) return -1;

        if (closingTag) {
            return openTagEnd + 1;
        }

        if ("br".equals(tagName) || "hr".equals(tagName)) {
            flushPlain(plainBuf, sink);
            sink.onLineBreak();
            return openTagEnd + 1;
        }

        if ("details".equals(tagName)) {
            return openTagEnd + 1;
        }

        if ("span".equals(tagName)) {
            int[] closeRange = findMatchingHtmlCloseTag(text, openTagEnd + 1, "span");
            flushPlain(plainBuf, sink);
            if (closeRange != null) {
                String inner = text.substring(openTagEnd + 1, closeRange[0]);
                scanInline(inner, sink);
                return closeRange[1];
            }
            return openTagEnd + 1;
        }

        if ("a".equals(tagName)) {
            int[] closeRange = findMatchingHtmlCloseTag(text, openTagEnd + 1, "a");
            if (closeRange == null) return -1;
            String attrSlice = text.substring(nameEnd, openTagEnd);
            String href = decodeSimpleEntities(extractHtmlAttribute(attrSlice, "href"));
            String inner = text.substring(openTagEnd + 1, closeRange[0]);
            flushPlain(plainBuf, sink);
            sink.onLink(inner, href);
            return closeRange[1];
        }

        int[] closeRange = findMatchingHtmlCloseTag(text, openTagEnd + 1, tagName);
        if (closeRange == null) return -1;
        String inner = text.substring(openTagEnd + 1, closeRange[0]);
        flushPlain(plainBuf, sink);
        switch (tagName) {
            case "sup":
                sink.onSuperscript(inner);
                break;
            case "sub":
                sink.onSubscript(inner);
                break;
            case "strong":
            case "b":
            case "summary":
                sink.onBold(inner);
                break;
            case "em":
            case "i":
                sink.onItalic(inner);
                break;
            case "u":
                sink.onUnderline(inner);
                break;
            case "s":
            case "del":
            case "strike":
                sink.onStrikethrough(inner);
                break;
            case "mark":
                sink.onHighlight(inner);
                break;
            case "code":
                sink.onCode(decodeSimpleEntities(inner));
                break;
            default:
                scanInline(inner, sink);
                break;
        }
        return closeRange[1];
    }

    private static String extractHtmlAttribute(String attrs, String attrName) {
        if (attrs == null || attrs.isEmpty() || attrName == null) return "";
        String lower = attrs.toLowerCase(Locale.ROOT);
        int idx = lower.indexOf(attrName.toLowerCase(Locale.ROOT));
        while (idx >= 0) {
            boolean leftOk = idx == 0 || Character.isWhitespace(attrs.charAt(idx - 1));
            int eqPos = idx + attrName.length();
            while (eqPos < attrs.length() && Character.isWhitespace(attrs.charAt(eqPos))) eqPos++;
            if (leftOk && eqPos < attrs.length() && attrs.charAt(eqPos) == '=') {
                int valStart = eqPos + 1;
                while (valStart < attrs.length() && Character.isWhitespace(attrs.charAt(valStart))) valStart++;
                if (valStart >= attrs.length()) return "";
                char q = attrs.charAt(valStart);
                if (q == '"' || q == '\'') {
                    int valEnd = attrs.indexOf(q, valStart + 1);
                    return valEnd > valStart ? attrs.substring(valStart + 1, valEnd).trim() : "";
                }
                int valEnd = valStart;
                while (valEnd < attrs.length() && !Character.isWhitespace(attrs.charAt(valEnd))
                        && attrs.charAt(valEnd) != '>') {
                    valEnd++;
                }
                return attrs.substring(valStart, valEnd).trim();
            }
            idx = lower.indexOf(attrName.toLowerCase(Locale.ROOT), idx + 1);
        }
        return "";
    }

    private static String decodeSimpleEntities(String raw) {
        if (raw == null || !raw.contains("&")) return raw != null ? raw : "";
        StringBuilder sb = new StringBuilder(raw.length());
        int i = 0;
        int n = raw.length();
        int[] next = new int[1];
        while (i < n) {
            if (raw.charAt(i) == '&') {
                String dec = tryDecodeHtmlEntityAt(raw, i, next);
                if (dec != null) {
                    sb.append(dec);
                    i = next[0];
                    continue;
                }
            }
            sb.append(raw.charAt(i));
            i++;
        }
        return sb.toString();
    }

    /** 尝试在指定位置解码单个 HTML 实体（命名 / 十进制 / 十六进制），不合法时返回 null 原样放行。 */
    static String tryDecodeHtmlEntityAt(String text, int start, int[] outNextIndex) {
        if (text == null || start < 0 || start >= text.length() || text.charAt(start) != '&') {
            return null;
        }
        int semi = text.indexOf(';', start + 1);
        if (semi < 0 || semi - start > 12 || semi == start + 1) {
            return null;
        }
        String body = text.substring(start + 1, semi);
        if (body.charAt(0) == '#') {
            if (body.length() < 2) return null;
            try {
                int cp;
                if (body.charAt(1) == 'x' || body.charAt(1) == 'X') {
                    if (body.length() < 3) return null;
                    cp = Integer.parseInt(body.substring(2), 16);
                } else {
                    cp = Integer.parseInt(body.substring(1), 10);
                }
                if (cp >= 0x20 && cp <= 0x10FFFF && !Character.isSurrogate((char) Math.min(cp, 0xFFFF))) {
                    if (cp == 0x00A0) {
                        outNextIndex[0] = semi + 1;
                        return " ";
                    }
                    outNextIndex[0] = semi + 1;
                    return new String(Character.toChars(cp));
                }
            } catch (NumberFormatException ignored) {
                return null;
            }
            return null;
        }
        String mapped = HTML_ENTITIES.get(body);
        if (mapped == null) {
            mapped = HTML_ENTITIES.get(body.toLowerCase(Locale.ROOT));
        }
        if (mapped != null) {
            outNextIndex[0] = semi + 1;
            return mapped;
        }
        return null;
    }

    private static int findHtmlTagClose(String text, int from) {
        int n = text.length();
        char quote = 0;
        for (int i = from; i < n; i++) {
            char c = text.charAt(i);
            if (quote != 0) {
                if (c == quote) quote = 0;
                continue;
            }
            if (c == '"' || c == '\'') {
                quote = c;
            } else if (c == '>') {
                return i;
            } else if (c == '<') {
                return -1;
            }
        }
        return -1;
    }

    private static int[] findMatchingHtmlCloseTag(String text, int from, String tagName) {
        int n = text.length();
        int depth = 1;
        int i = from;
        while (i < n) {
            int lt = text.indexOf('<', i);
            if (lt < 0 || lt + 2 >= n) return null;
            boolean isClose = text.charAt(lt + 1) == '/';
            int ns = lt + (isClose ? 2 : 1);
            int ne = ns;
            while (ne < n && Character.isLetter(text.charAt(ne))) ne++;
            if (ne > ns) {
                String candidate = text.substring(ns, ne).toLowerCase(Locale.ROOT);
                if (tagName.equals(candidate) && ne < n) {
                    char after = text.charAt(ne);
                    if (after == '>' || after == '/' || Character.isWhitespace(after)) {
                        int gt = findHtmlTagClose(text, ne);
                        if (gt >= 0) {
                            if (isClose) {
                                depth--;
                                if (depth == 0) {
                                    return new int[]{lt, gt + 1};
                                }
                            } else {
                                depth++;
                            }
                            i = gt + 1;
                            continue;
                        }
                    }
                }
            }
            i = lt + 1;
        }
        return null;
    }

    // ==================== <think> / <thought> 解析辅助 ====================

    private static final class ThinkOpenMatch {
        final String beforeText;
        final int contentStart;
        final String closeTag;

        ThinkOpenMatch(String beforeText, int contentStart, String closeTag) {
            this.beforeText = beforeText;
            this.contentStart = contentStart;
            this.closeTag = closeTag;
        }
    }

    private static ThinkOpenMatch matchThinkTagOpen(String line) {
        if (line == null || !line.contains("<")) return null;
        int n = line.length();
        boolean inCode = false;
        for (int i = 0; i < n; i++) {
            char c = line.charAt(i);
            if (c == '`') {
                inCode = !inCode;
                continue;
            }
            if (inCode || c != '<') continue;
            if (startsWithIgnoreCase(line, i, "<think")) {
                int gt = matchSimpleOpenTagEnd(line, i + 6);
                if (gt >= 0) {
                    return new ThinkOpenMatch(line.substring(0, i), gt + 1, "</think>");
                }
            } else if (startsWithIgnoreCase(line, i, "<thought")) {
                int gt = matchSimpleOpenTagEnd(line, i + 8);
                if (gt >= 0) {
                    return new ThinkOpenMatch(line.substring(0, i), gt + 1, "</thought>");
                }
            }
        }
        return null;
    }

    private static int matchSimpleOpenTagEnd(String line, int afterTagName) {
        if (afterTagName >= line.length()) return -1;
        char ch = line.charAt(afterTagName);
        if (ch != '>' && !Character.isWhitespace(ch)) return -1;
        return findHtmlTagClose(line, afterTagName);
    }

    private static boolean startsWithIgnoreCase(String s, int offset, String prefix) {
        if (offset < 0 || offset + prefix.length() > s.length()) return false;
        return s.regionMatches(true, offset, prefix, 0, prefix.length());
    }

    private static int indexOfIgnoreCase(String haystack, String needle, int fromIndex) {
        if (haystack == null || needle == null || needle.isEmpty()) return -1;
        int max = haystack.length() - needle.length();
        for (int i = Math.max(0, fromIndex); i <= max; i++) {
            if (haystack.regionMatches(true, i, needle, 0, needle.length())) {
                return i;
            }
        }
        return -1;
    }

    // ==================== 块级结构解析辅助（围栏/引用/Alert/列表/标题/表格） ====================

    private static FenceOpen parseFenceOpen(String trimmed) {
        if (trimmed == null || trimmed.length() < 3) return null;
        char first = trimmed.charAt(0);
        if (first != '`' && first != '~') return null;
        int count = 0;
        while (count < trimmed.length() && trimmed.charAt(count) == first) {
            count++;
        }
        if (count < 3) return null;
        String info = trimmed.substring(count).trim();
        if (first == '`' && info.indexOf('`') >= 0) return null;
        return new FenceOpen(first, count, info);
    }

    private static boolean isMatchingFenceClose(String trimmed, char fenceChar, int minLen) {
        if (trimmed == null || trimmed.length() < minLen) return false;
        int count = 0;
        while (count < trimmed.length() && trimmed.charAt(count) == fenceChar) {
            count++;
        }
        return count >= minLen && trimmed.substring(count).trim().isEmpty();
    }

    private static Block buildQuoteBlock(List<String> quoteLines) {
        if (quoteLines == null || quoteLines.isEmpty()) {
            return Block.quote(AlertType.NONE, "");
        }
        AlertType alert = AlertType.NONE;
        String first = quoteLines.get(0).trim();
        String firstUpper = first.toUpperCase(Locale.ROOT);
        String remainderFirstLine = null;
        if (firstUpper.startsWith("[!NOTE]")) {
            alert = AlertType.NOTE;
            remainderFirstLine = first.substring(7).trim();
        } else if (firstUpper.startsWith("[!TIP]")) {
            alert = AlertType.TIP;
            remainderFirstLine = first.substring(6).trim();
        } else if (firstUpper.startsWith("[!IMPORTANT]")) {
            alert = AlertType.IMPORTANT;
            remainderFirstLine = first.substring(12).trim();
        } else if (firstUpper.startsWith("[!WARNING]")) {
            alert = AlertType.WARNING;
            remainderFirstLine = first.substring(10).trim();
        } else if (firstUpper.startsWith("[!CAUTION]")) {
            alert = AlertType.CAUTION;
            remainderFirstLine = first.substring(10).trim();
        }

        StringBuilder sb = new StringBuilder();
        int startIdx = 0;
        if (alert != AlertType.NONE) {
            startIdx = 1;
            if (remainderFirstLine != null && !remainderFirstLine.isEmpty()) {
                sb.append(remainderFirstLine);
            }
        }
        for (int i = startIdx; i < quoteLines.size(); i++) {
            if (sb.length() > 0) sb.append('\n');
            sb.append(quoteLines.get(i));
        }
        return Block.quote(alert, sb.toString().trim());
    }

    private static boolean isHorizontalRuleLine(String trimmed) {
        if (trimmed == null || trimmed.isEmpty()) return false;
        if (HORIZONTAL_RULE_HTML_PATTERN.matcher(trimmed).matches()) return true;
        if (trimmed.length() < 3) return false;
        char first = trimmed.charAt(0);
        if (first != '-' && first != '*' && first != '_') return false;
        int count = 0;
        for (int i = 0; i < trimmed.length(); i++) {
            char c = trimmed.charAt(i);
            if (c == first) count++;
            else if (!Character.isWhitespace(c)) return false;
        }
        return count >= 3;
    }

    private static int parseHeadingLevel(String trimmed) {
        if (trimmed == null || trimmed.isEmpty() || trimmed.charAt(0) != '#') return 0;
        int level = 0;
        while (level < trimmed.length() && level < 6 && trimmed.charAt(level) == '#') {
            level++;
        }
        if (level == 0) return 0;
        if (level < trimmed.length() && trimmed.charAt(level) == ' ') {
            return level;
        }
        return 0;
    }

    private static int countIndentLevel(String line) {
        int spaces = 0;
        for (int i = 0; i < line.length(); i++) {
            char c = line.charAt(i);
            if (c == ' ') spaces++;
            else if (c == '\t') spaces += 2;
            else break;
        }
        return Math.min(4, spaces / 2);
    }

    private static String indentForLevel(int level) {
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i <= level; i++) {
            sb.append("  ");
        }
        return sb.toString();
    }

    private static final class TaskListItem {
        final int indentLevel;
        final boolean checked;
        final String content;

        TaskListItem(int indentLevel, boolean checked, String content) {
            this.indentLevel = indentLevel;
            this.checked = checked;
            this.content = content;
        }
    }

    private static final class UnorderedListItem {
        final int indentLevel;
        final String content;

        UnorderedListItem(int indentLevel, String content) {
            this.indentLevel = indentLevel;
            this.content = content;
        }
    }

    private static final class OrderedListItem {
        final int indentLevel;
        final String marker;
        final String content;

        OrderedListItem(int indentLevel, String marker, String content) {
            this.indentLevel = indentLevel;
            this.marker = marker;
            this.content = content;
        }
    }

    private static TaskListItem parseTaskListItem(String line) {
        if (line == null) return null;
        String trimmed = line.trim();
        if (trimmed.length() < 6) return null;
        char bullet = trimmed.charAt(0);
        if ((bullet != '-' && bullet != '*' && bullet != '+') || trimmed.charAt(1) != ' ') {
            return null;
        }
        if (trimmed.charAt(2) != '[' || trimmed.charAt(4) != ']') return null;
        char state = trimmed.charAt(3);
        if (state != ' ' && state != 'x' && state != 'X') return null;
        if (trimmed.length() > 5 && trimmed.charAt(5) != ' ') return null;
        String content = trimmed.length() > 5 ? trimmed.substring(6) : "";
        return new TaskListItem(countIndentLevel(line), state != ' ', content);
    }

    private static UnorderedListItem parseUnorderedListItem(String line) {
        if (line == null) return null;
        String trimmed = line.trim();
        if (trimmed.length() < 2) return null;
        char bullet = trimmed.charAt(0);
        if ((bullet == '-' || bullet == '*' || bullet == '+') && trimmed.charAt(1) == ' ') {
            return new UnorderedListItem(countIndentLevel(line), trimmed.substring(2));
        }
        return null;
    }

    private static OrderedListItem parseOrderedListItem(String line) {
        if (line == null) return null;
        String trimmed = line.trim();
        int i = 0;
        while (i < trimmed.length() && Character.isDigit(trimmed.charAt(i))) i++;
        if (i == 0 || i + 1 >= trimmed.length() || trimmed.charAt(i) != '.' || trimmed.charAt(i + 1) != ' ') {
            return null;
        }
        return new OrderedListItem(countIndentLevel(line), trimmed.substring(0, i + 1), trimmed.substring(i + 2).trim());
    }

    private static int findDisplayMathCloseToken(String line, String closeToken) {
        if (line == null || closeToken == null || closeToken.isEmpty()) return -1;
        int idx = 0;
        while (idx < line.length()) {
            int found = line.indexOf(closeToken, idx);
            if (found < 0) return -1;
            if ("$$".equals(closeToken) && found > 0 && line.charAt(found - 1) == '\\') {
                idx = found + 2;
                continue;
            }
            return found;
        }
        return -1;
    }

    private static boolean isTableHeaderAndSeparator(String headerLine, String sepLine) {
        if (headerLine == null || sepLine == null) return false;
        String hTrim = headerLine.trim();
        String sTrim = sepLine.trim();
        if (!hTrim.contains("|") || !sTrim.contains("|") || !sTrim.contains("-")) {
            return false;
        }
        List<TableAlign> aligns = parseTableAlignments(sepLine);
        if (aligns == null || aligns.isEmpty()) return false;
        List<String> headers = splitTableRowCells(headerLine);
        if (headers.isEmpty()) return false;
        return aligns.size() >= 2 || (hTrim.startsWith("|") && hTrim.endsWith("|") && sTrim.startsWith("|") && sTrim.endsWith("|"));
    }

    private static List<TableAlign> parseTableAlignments(String sepLine) {
        if (sepLine == null) return null;
        String trimmed = sepLine.trim();
        if (!trimmed.contains("|")) return null;
        List<String> rawCells = splitTableRowCells(trimmed);
        if (rawCells.isEmpty()) return null;
        List<TableAlign> aligns = new ArrayList<>(rawCells.size());
        int totalDashes = 0;
        for (String cell : rawCells) {
            String c = cell.trim();
            if (c.isEmpty()) return null;
            boolean leftColon = c.startsWith(":");
            boolean rightColon = c.endsWith(":");
            int start = leftColon ? 1 : 0;
            int end = rightColon ? c.length() - 1 : c.length();
            if (end <= start) return null;
            int dashes = 0;
            for (int k = start; k < end; k++) {
                if (c.charAt(k) != '-') return null;
                dashes++;
            }
            totalDashes += dashes;
            if (leftColon && rightColon) {
                aligns.add(TableAlign.CENTER);
            } else if (rightColon) {
                aligns.add(TableAlign.RIGHT);
            } else {
                aligns.add(TableAlign.LEFT);
            }
        }
        return totalDashes >= 2 ? aligns : null;
    }

    static List<String> splitTableRowCells(String line) {
        if (line == null) return Collections.emptyList();
        String trimmed = line.trim();
        if (trimmed.isEmpty() || !trimmed.contains("|")) return Collections.emptyList();

        int start = trimmed.startsWith("|") ? 1 : 0;
        int end = trimmed.length();
        if (end > start && trimmed.charAt(end - 1) == '|' && !isEscapedPipe(trimmed, end - 1)) {
            end--;
        }

        List<String> cells = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        boolean inCode = false;
        int i = start;
        while (i < end) {
            char c = trimmed.charAt(i);
            if (c == '\\' && i + 1 < end && trimmed.charAt(i + 1) == '|') {
                cur.append('|');
                i += 2;
                continue;
            }
            if (c == '`') {
                inCode = !inCode;
                cur.append(c);
                i++;
                continue;
            }
            if (!inCode && c == '$') {
                LatexMathRenderer.InlineMathMatch m = LatexMathRenderer.matchInlineMathAt(trimmed, i);
                if (m != null && m.endIndexExclusive <= end) {
                    cur.append(trimmed, i, m.endIndexExclusive);
                    i = m.endIndexExclusive;
                    continue;
                }
            }
            if (!inCode && c == '|') {
                cells.add(cur.toString().trim());
                cur.setLength(0);
                i++;
                continue;
            }
            cur.append(c);
            i++;
        }
        cells.add(cur.toString().trim());
        return cells;
    }

    private static boolean isEscapedPipe(String s, int idx) {
        int slashes = 0;
        for (int i = idx - 1; i >= 0 && s.charAt(i) == '\\'; i--) {
            slashes++;
        }
        return (slashes % 2) == 1;
    }

    private static List<String> padRowCells(List<String> row, int colCount) {
        List<String> out = new ArrayList<>(colCount);
        for (int i = 0; i < colCount; i++) {
            out.add(i < row.size() ? row.get(i) : "");
        }
        return out;
    }

    private static List<TableAlign> padTableAligns(List<TableAlign> aligns, int colCount) {
        List<TableAlign> out = new ArrayList<>(colCount);
        for (int i = 0; i < colCount; i++) {
            out.add(i < aligns.size() ? aligns.get(i) : TableAlign.LEFT);
        }
        return out;
    }

    // ==================== 原生 Android 视图构建 ====================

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

    private static void addTableView(
            Context ctx,
            LinearLayout container,
            TableData table,
            ThemeManager theme,
            float baseSp,
            int defaultTextColor,
            float density
    ) {
        int borderColor = ThemeManager.parseColorSafe(theme.border, Color.LTGRAY);
        int headerBgColor = ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY);
        int surfaceColor = ThemeManager.parseColorSafe(theme.surface, Color.WHITE);
        int zebraColor = theme.isDark
                ? ThemeManager.parseColorSafe("#191D1B", surfaceColor)
                : ThemeManager.parseColorSafe("#FAF9F5", surfaceColor);
        int headerTextColor = ThemeManager.parseColorSafe(theme.textPrimary, defaultTextColor);
        int dividerPx = Math.max(1, Math.round(0.6f * density));

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(surfaceColor);
        cardBg.setStroke(dividerPx, borderColor);
        cardBg.setCornerRadius(Math.round(10 * density));
        card.setBackground(cardBg);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        int vMargin = Math.round(6 * density);
        cardLp.setMargins(0, vMargin, 0, vMargin);
        card.setLayoutParams(cardLp);

        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(true);
        hsv.setFillViewport(true);

        TableLayout tableLayout = new TableLayout(ctx);
        tableLayout.setStretchAllColumns(false);
        tableLayout.setShrinkAllColumns(false);

        int hPad = Math.round(10 * density);
        int vPad = Math.round(7 * density);
        int maxCellPx = Math.round(240 * density);
        float cellSp = Math.max(11.5f, baseSp * 0.93f);

        TableRow headerRow = new TableRow(ctx);
        headerRow.setBackgroundColor(headerBgColor);
        for (int c = 0; c < table.headers.size(); c++) {
            SpannableStringBuilder cellSsb = new SpannableStringBuilder();
            appendInline(ctx, cellSsb, table.headers.get(c), theme);
            TextView tv = buildTableCellView(
                    ctx, cellSsb, cellSp, headerTextColor, true,
                    c < table.alignments.size() ? table.alignments.get(c) : TableAlign.LEFT,
                    hPad, vPad, maxCellPx);
            headerRow.addView(tv);
        }
        tableLayout.addView(headerRow);

        for (int r = 0; r < table.rows.size(); r++) {
            View rowDivider = new View(ctx);
            rowDivider.setBackgroundColor(borderColor);
            tableLayout.addView(rowDivider, new TableLayout.LayoutParams(
                    TableLayout.LayoutParams.MATCH_PARENT, dividerPx));

            List<String> rowCells = table.rows.get(r);
            TableRow tr = new TableRow(ctx);
            tr.setBackgroundColor((r % 2 == 1) ? zebraColor : surfaceColor);
            for (int c = 0; c < rowCells.size(); c++) {
                SpannableStringBuilder cellSsb = new SpannableStringBuilder();
                appendInline(ctx, cellSsb, rowCells.get(c), theme);
                TextView tv = buildTableCellView(
                        ctx, cellSsb, cellSp, defaultTextColor, false,
                        c < table.alignments.size() ? table.alignments.get(c) : TableAlign.LEFT,
                        hPad, vPad, maxCellPx);
                tr.addView(tv);
            }
            tableLayout.addView(tr);
        }

        hsv.addView(tableLayout);
        card.addView(hsv);
        container.addView(card);
    }

    private static TextView buildTableCellView(
            Context ctx,
            CharSequence text,
            float sizeSp,
            int textColor,
            boolean bold,
            TableAlign align,
            int hPad,
            int vPad,
            int maxWidthPx
    ) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(sizeSp);
        if (bold) {
            tv.setTypeface(null, Typeface.BOLD);
        }
        tv.setPadding(hPad, vPad, hPad, vPad);
        tv.setMaxWidth(maxWidthPx);
        int gravity = Gravity.CENTER_VERTICAL
                | (align == TableAlign.CENTER ? Gravity.CENTER_HORIZONTAL
                : (align == TableAlign.RIGHT ? Gravity.END : Gravity.START));
        tv.setGravity(gravity);
        if (hasClickableLinks(text)) {
            tv.setLinksClickable(true);
            tv.setMovementMethod(LinkMovementMethod.getInstance());
            tv.setHighlightColor(Color.TRANSPARENT);
        } else {
            tv.setTextIsSelectable(true);
        }
        return tv;
    }

    private static void addQuoteOrAlertView(
            Context ctx,
            LinearLayout container,
            AlertType alertType,
            String content,
            ThemeManager theme,
            float sizeSp,
            float density
    ) {
        boolean isAlert = alertType != null && alertType != AlertType.NONE;

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        rlp.setMargins(0, Math.round(5 * density), 0, Math.round(5 * density));
        row.setLayoutParams(rlp);

        String barHex = theme.borderStrong;
        String cardBgHex = null;
        String labelHex = theme.textPrimary;
        if (isAlert) {
            switch (alertType) {
                case TIP:
                    barHex = theme.greenTextHex();
                    cardBgHex = theme.greenSoftHex();
                    labelHex = theme.greenTextHex();
                    break;
                case WARNING:
                    barHex = theme.amberTextHex();
                    cardBgHex = theme.amberSoftHex();
                    labelHex = theme.amberTextHex();
                    break;
                case CAUTION:
                    barHex = theme.redTextHex();
                    cardBgHex = theme.redSoftHex();
                    labelHex = theme.redTextHex();
                    break;
                case IMPORTANT:
                case NOTE:
                default:
                    barHex = theme.accentTextHex();
                    cardBgHex = theme.accentSoftHex();
                    labelHex = theme.accentTextHex();
                    break;
            }
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(ThemeManager.parseColorSafe(cardBgHex, Color.LTGRAY));
            bg.setCornerRadius(Math.round(10 * density));
            row.setBackground(bg);
            int padH = Math.round(10 * density);
            int padV = Math.round(8 * density);
            row.setPadding(padH, padV, padH, padV);
        }

        View bar = new View(ctx);
        bar.setBackgroundColor(ThemeManager.parseColorSafe(barHex, Color.GRAY));
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(
                Math.round((isAlert ? 3f : 2.5f) * density), LinearLayout.LayoutParams.MATCH_PARENT);
        blp.setMarginEnd(Math.round(9 * density));
        bar.setLayoutParams(blp);
        row.addView(bar);

        LinearLayout bodyCol = new LinearLayout(ctx);
        bodyCol.setOrientation(LinearLayout.VERTICAL);
        bodyCol.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        if (isAlert) {
            TextView tvTag = new TextView(ctx);
            tvTag.setText(alertType.zhLabel);
            tvTag.setTextColor(ThemeManager.parseColorSafe(labelHex, Color.BLACK));
            tvTag.setTextSize(Math.max(11.5f, sizeSp * 0.90f));
            tvTag.setTypeface(null, Typeface.BOLD);
            tvTag.setPadding(0, 0, 0, Math.round(3 * density));
            bodyCol.addView(tvTag);
        }

        if (content != null && !content.isEmpty()) {
            int bodyColor = ThemeManager.parseColorSafe(
                    isAlert ? theme.textPrimary : theme.textSecondary, Color.GRAY);
            flushProse(ctx, bodyCol, content, theme, sizeSp * 0.95f, bodyColor, density);
        }

        row.addView(bodyCol);
        container.addView(row);
    }

    /** 折叠式思考过程胶囊（DSH Go / DeepSeek 风格）：默认 1 行紧凑折叠，点击展开/收起。 */
    private static void addThinkBlockView(
            Context ctx,
            LinearLayout container,
            String thoughtContent,
            boolean streamingOpen,
            ThemeManager theme,
            float baseSp,
            float density
    ) {
        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ThemeManager.parseColorSafe(theme.inputBg, Color.LTGRAY));
        bg.setStroke(Math.max(1, Math.round(0.5f * density)),
                ThemeManager.parseColorSafe(theme.border, Color.GRAY));
        bg.setCornerRadius(Math.round(10 * density));
        card.setBackground(bg);

        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.setMargins(0, Math.round(5 * density), 0, Math.round(5 * density));
        card.setLayoutParams(clp);

        LinearLayout header = new LinearLayout(ctx);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        int hp = Math.round(10 * density);
        int vp = Math.round(7 * density);
        header.setPadding(hp, vp, hp, vp);

        String collapsedLabel = streamingOpen ? "▸ 思考中…（点击展开）" : "▸ 思考过程（点击展开）";
        String expandedLabel = streamingOpen ? "▾ 思考中…（点击收起）" : "▾ 思考过程（点击收起）";

        TextView tvToggle = new TextView(ctx);
        tvToggle.setText(collapsedLabel);
        tvToggle.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvToggle.setTextSize(Math.max(11.5f, baseSp * 0.88f));
        tvToggle.setTypeface(null, Typeface.BOLD);
        tvToggle.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(tvToggle);

        int charCount = thoughtContent != null ? thoughtContent.length() : 0;
        if (charCount > 0) {
            TextView tvMeta = new TextView(ctx);
            tvMeta.setText(charCount + " 字");
            tvMeta.setTextColor(ThemeManager.parseColorSafe(theme.textMuted, Color.GRAY));
            tvMeta.setTextSize(10.8f);
            header.addView(tvMeta);
        }
        card.addView(header);

        View divider = new View(ctx);
        divider.setBackgroundColor(ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
        divider.setLayoutParams(new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(0.5f * density))));
        divider.setVisibility(View.GONE);
        card.addView(divider);

        LinearLayout bodyBox = new LinearLayout(ctx);
        bodyBox.setOrientation(LinearLayout.VERTICAL);
        bodyBox.setPadding(hp, Math.round(6 * density), hp, Math.round(8 * density));
        bodyBox.setVisibility(View.GONE);
        card.addView(bodyBox);

        final boolean[] expanded = {false};
        final boolean[] rendered = {false};
        header.setOnClickListener(v -> {
            expanded[0] = !expanded[0];
            if (expanded[0] && !rendered[0]) {
                rendered[0] = true;
                renderInto(ctx, bodyBox, thoughtContent, theme, Math.max(11.5f, baseSp * 0.90f), theme.textSecondary);
            }
            divider.setVisibility(expanded[0] ? View.VISIBLE : View.GONE);
            bodyBox.setVisibility(expanded[0] ? View.VISIBLE : View.GONE);
            tvToggle.setText(expanded[0] ? expandedLabel : collapsedLabel);
        });

        container.addView(card);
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
        String safeCode = code != null ? code : "";
        String normLang = lang == null || lang.isEmpty() ? "code" : lang.toLowerCase(Locale.ROOT);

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
        tvLang.setText(normLang);
        tvLang.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
        tvLang.setTextSize(11f);
        tvLang.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        tvLang.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        header.addView(tvLang);

        // mermaid / svg / html 代码块在顶栏额外提供醒目「可视化预览」入口
        VisualPreviewKind previewKind = CodeSyntaxHighlighter.resolveVisualPreviewKind(normLang);
        if (previewKind != null) {
            TextView btnPreview = new TextView(ctx);
            btnPreview.setText("可视化预览");
            btnPreview.setTextColor(ThemeManager.parseColorSafe(theme.accentTextHex(), Color.BLUE));
            btnPreview.setTextSize(11f);
            btnPreview.setTypeface(null, Typeface.BOLD);
            GradientDrawable pbg = new GradientDrawable();
            pbg.setColor(ThemeManager.parseColorSafe(theme.accentSoftHex(), Color.LTGRAY));
            pbg.setCornerRadius(Math.round(8 * density));
            btnPreview.setBackground(pbg);
            btnPreview.setPadding(Math.round(8 * density), Math.round(2 * density),
                    Math.round(8 * density), Math.round(2 * density));
            LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            plp.setMarginEnd(Math.round(8 * density));
            btnPreview.setLayoutParams(plp);
            btnPreview.setOnClickListener(v -> {
                boolean handled = dispatchVisualPreview(ctx, previewKind, safeCode, theme);
                if (!handled) {
                    Toast.makeText(ctx, "可视化精排组件暂未就绪，可先点右侧复制源码", Toast.LENGTH_SHORT).show();
                }
            });
            header.addView(btnPreview);
        }

        TextView btnCopy = new TextView(ctx);
        btnCopy.setText("复制");
        btnCopy.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        btnCopy.setTextSize(11.5f);
        btnCopy.setTypeface(null, Typeface.BOLD);
        btnCopy.setPadding(Math.round(6 * density), Math.round(2 * density), Math.round(2 * density), Math.round(2 * density));
        btnCopy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ShellMind Code", safeCode));
                btnCopy.setText("已复制");
                btnCopy.postDelayed(() -> btnCopy.setText("复制"), 1600);
            } else {
                Toast.makeText(ctx, "复制失败", Toast.LENGTH_SHORT).show();
            }
        });
        header.addView(btnCopy);
        card.addView(header);

        int totalLines = CodeSyntaxHighlighter.countLines(safeCode);
        boolean collapsible = totalLines > CODE_COLLAPSE_THRESHOLD_LINES;
        String previewText = collapsible ? CodeSyntaxHighlighter.takeFirstLines(safeCode, CODE_PREVIEW_LINES) : safeCode;

        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);

        TextView tvCode = new TextView(ctx);
        tvCode.setText(CodeSyntaxHighlighter.highlight(normLang, previewText, theme));
        tvCode.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
        tvCode.setTextSize(Math.max(11f, baseSp * 0.86f));
        tvCode.setTypeface(Typeface.MONOSPACE);
        tvCode.setLineSpacing(Math.round(2f * density), 1.0f);
        tvCode.setPadding(hp, Math.round(8 * density), hp, Math.round(8 * density));
        tvCode.setTextIsSelectable(true);

        hsv.addView(tvCode);
        card.addView(hsv);

        if (collapsible) {
            View sep = new View(ctx);
            sep.setBackgroundColor(ThemeManager.parseColorSafe(theme.border, Color.LTGRAY));
            sep.setLayoutParams(new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, Math.max(1, Math.round(0.5f * density))));
            card.addView(sep);

            TextView btnExpand = new TextView(ctx);
            String expandLabel = "展开全部 " + totalLines + " 行";
            String collapseLabel = "收起代码（仅看前 " + CODE_PREVIEW_LINES + " 行）";
            btnExpand.setText(expandLabel);
            btnExpand.setGravity(Gravity.CENTER);
            btnExpand.setTextColor(ThemeManager.parseColorSafe(theme.accentTextHex(), Color.BLUE));
            btnExpand.setTextSize(11.8f);
            btnExpand.setTypeface(null, Typeface.BOLD);
            btnExpand.setPadding(hp, Math.round(7 * density), hp, Math.round(7 * density));

            final boolean[] expanded = {false};
            btnExpand.setOnClickListener(v -> {
                expanded[0] = !expanded[0];
                tvCode.setText(CodeSyntaxHighlighter.highlight(
                        normLang, expanded[0] ? safeCode : previewText, theme));
                btnExpand.setText(expanded[0] ? collapseLabel : expandLabel);
            });
            card.addView(btnExpand);
        }

        container.addView(card);
    }
}
