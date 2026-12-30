package io.github.shellmind;

import android.graphics.Color;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.BackgroundColorSpan;
import android.text.style.ForegroundColorSpan;
import android.text.style.StyleSpan;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 零依赖原生代码语法着色与 Diff 增删高亮引擎（亮/暗双态自适应，纯 JVM 词法层可单测）：
 * - 支持 Java/Kotlin、Python、JS/TS、JSON、Bash/Shell、PowerShell、XML/HTML/SVG、SQL、C/C++、Rust、Go；
 * - 支持 diff / patch 红绿增删整行高亮与 @@ 块头强调；
 * - 纯轻量单遍词法扫描，避免复杂回溯正则导致长代码块卡顿。
 */
public final class CodeSyntaxHighlighter {

    public enum TokenType {
        KEYWORD,
        STRING,
        COMMENT,
        NUMBER,
        TYPE_OR_ANNOTATION,
        PROPERTY_KEY,
        VARIABLE
    }

    /** 单个高亮词法区间 [start, end)（纯 JVM 可测）。 */
    public static final class HighlightToken {
        public final int start;
        public final int end;
        public final TokenType type;

        public HighlightToken(int start, int end, TokenType type) {
            this.start = start;
            this.end = end;
            this.type = type;
        }
    }

    public enum DiffLineKind {
        CONTEXT,
        ADD,
        DEL,
        HUNK,
        META
    }

    /** Diff 逐行解析模型（纯 JVM 可测）。 */
    public static final class DiffLine {
        public final int start;
        public final int end;
        public final DiffLineKind kind;
        public final String text;

        public DiffLine(int start, int end, DiffLineKind kind, String text) {
            this.start = start;
            this.end = end;
            this.kind = kind;
            this.text = text != null ? text : "";
        }
    }

    private enum LangFamily {
        PLAIN,
        DIFF,
        JAVA,
        PYTHON,
        JS_TS,
        JSON,
        SHELL,
        POWERSHELL,
        XML_HTML,
        SQL,
        C_CPP,
        RUST,
        GO
    }

    private static final Map<LangFamily, Set<String>> KEYWORDS = new HashMap<>();

    static {
        KEYWORDS.put(LangFamily.JAVA, setOf(
                "abstract", "assert", "boolean", "break", "byte", "case", "catch", "char", "class",
                "const", "continue", "default", "do", "double", "else", "enum", "extends", "final",
                "finally", "float", "for", "goto", "if", "implements", "import", "instanceof", "int",
                "interface", "long", "native", "new", "null", "package", "private", "protected", "public",
                "return", "short", "static", "strictfp", "super", "switch", "synchronized", "this",
                "throw", "throws", "transient", "true", "false", "try", "void", "volatile", "while",
                "var", "val", "fun", "object", "override", "sealed", "record", "yield", "when"
        ));
        KEYWORDS.put(LangFamily.PYTHON, setOf(
                "False", "None", "True", "and", "as", "assert", "async", "await", "break", "class",
                "continue", "def", "del", "elif", "else", "except", "finally", "for", "from", "global",
                "if", "import", "in", "is", "lambda", "nonlocal", "not", "or", "pass", "raise", "return",
                "try", "while", "with", "yield", "match", "case", "self"
        ));
        KEYWORDS.put(LangFamily.JS_TS, setOf(
                "async", "await", "break", "case", "catch", "class", "const", "continue", "debugger",
                "default", "delete", "do", "else", "enum", "export", "extends", "false", "finally",
                "for", "from", "function", "if", "implements", "import", "in", "instanceof", "interface",
                "let", "new", "null", "of", "package", "private", "protected", "public", "readonly",
                "return", "static", "super", "switch", "this", "throw", "true", "try", "type", "typeof",
                "undefined", "var", "void", "while", "with", "yield", "as", "keyof", "any", "never",
                "unknown", "string", "number", "boolean"
        ));
        KEYWORDS.put(LangFamily.JSON, setOf("true", "false", "null"));
        KEYWORDS.put(LangFamily.SHELL, setOf(
                "if", "then", "else", "elif", "fi", "for", "in", "do", "done", "while", "until",
                "case", "esac", "function", "return", "local", "export", "unset", "readonly",
                "set", "shift", "exit", "break", "continue", "source", "echo", "cd", "pwd",
                "true", "false", "sudo", "grep", "awk", "sed", "curl", "git", "adb"
        ));
        KEYWORDS.put(LangFamily.POWERSHELL, setOf(
                "function", "param", "begin", "process", "end", "if", "elseif", "else", "switch",
                "for", "foreach", "while", "do", "until", "break", "continue", "return", "try",
                "catch", "finally", "throw", "trap", "class", "enum", "using", "in", "exit",
                "true", "false", "null"
        ));
        KEYWORDS.put(LangFamily.SQL, setOf(
                "select", "from", "where", "insert", "into", "values", "update", "set", "delete",
                "create", "table", "index", "view", "drop", "alter", "add", "column", "join",
                "inner", "left", "right", "outer", "full", "cross", "on", "as", "and", "or", "not",
                "in", "is", "null", "like", "between", "exists", "distinct", "order", "by", "group",
                "having", "limit", "offset", "union", "all", "asc", "desc", "case", "when", "then",
                "else", "end", "primary", "key", "foreign", "references", "default", "constraint",
                "count", "sum", "avg", "min", "max", "begin", "commit", "rollback", "transaction"
        ));
        KEYWORDS.put(LangFamily.C_CPP, setOf(
                "auto", "bool", "break", "case", "catch", "char", "class", "const", "constexpr",
                "continue", "default", "delete", "do", "double", "else", "enum", "explicit", "extern",
                "false", "float", "for", "friend", "goto", "if", "inline", "int", "long", "mutable",
                "namespace", "new", "noexcept", "nullptr", "operator", "override", "private", "protected",
                "public", "register", "return", "short", "signed", "sizeof", "static", "struct", "switch",
                "template", "this", "throw", "true", "try", "typedef", "typename", "union", "unsigned",
                "using", "virtual", "void", "volatile", "while", "size_t", "uint8_t", "uint32_t", "int64_t"
        ));
        KEYWORDS.put(LangFamily.RUST, setOf(
                "as", "async", "await", "break", "const", "continue", "crate", "dyn", "else", "enum",
                "extern", "false", "fn", "for", "if", "impl", "in", "let", "loop", "match", "mod",
                "move", "mut", "pub", "ref", "return", "self", "Self", "static", "struct", "super",
                "trait", "true", "type", "unsafe", "use", "where", "while", "Some", "None", "Ok", "Err",
                "i8", "i16", "i32", "i64", "u8", "u16", "u32", "u64", "usize", "f32", "f64", "bool", "str"
        ));
        KEYWORDS.put(LangFamily.GO, setOf(
                "break", "case", "chan", "const", "continue", "default", "defer", "else", "fallthrough",
                "for", "func", "go", "goto", "if", "import", "interface", "map", "package", "range",
                "return", "select", "struct", "switch", "type", "var", "true", "false", "nil", "iota",
                "string", "int", "int64", "uint", "byte", "rune", "float64", "bool", "error", "any",
                "make", "len", "cap", "append", "delete", "new"
        ));
    }

    private CodeSyntaxHighlighter() {}

    private static Set<String> setOf(String... items) {
        return Collections.unmodifiableSet(new HashSet<>(Arrays.asList(items)));
    }

    /** 判断代码块语言是否为 diff / patch。 */
    public static boolean isDiffLanguage(String lang) {
        return resolveFamily(lang) == LangFamily.DIFF;
    }

    /** 判断代码块语言是否支持「可视化预览」按钮（mermaid / svg / html）。 */
    public static boolean isVisualPreviewLanguage(String lang) {
        if (lang == null) return false;
        String low = lang.trim().toLowerCase(Locale.ROOT);
        return "mermaid".equals(low) || "svg".equals(low) || "html".equals(low) || "htm".equals(low);
    }

    /** 将代码块语言映射到富媒体可视化预览类型（非可视化语言返回 null）。 */
    public static MarkdownRenderer.VisualPreviewKind resolveVisualPreviewKind(String lang) {
        if (lang == null) return null;
        String low = lang.trim().toLowerCase(Locale.ROOT);
        if ("mermaid".equals(low)) return MarkdownRenderer.VisualPreviewKind.MERMAID;
        if ("svg".equals(low)) return MarkdownRenderer.VisualPreviewKind.SVG;
        if ("html".equals(low) || "htm".equals(low)) return MarkdownRenderer.VisualPreviewKind.HTML;
        return null;
    }

    /** 统计代码行数（至少为 1 行，空串为 0）。 */
    public static int countLines(String code) {
        if (code == null || code.isEmpty()) return 0;
        int lines = 1;
        for (int i = 0; i < code.length(); i++) {
            if (code.charAt(i) == '\n') lines++;
        }
        return lines;
    }

    /** 截取代码前 maxLines 行（用于超长代码块默认折叠预览）。 */
    public static String takeFirstLines(String code, int maxLines) {
        if (code == null || code.isEmpty() || maxLines <= 0) return "";
        int lines = 0;
        for (int i = 0; i < code.length(); i++) {
            if (code.charAt(i) == '\n') {
                lines++;
                if (lines >= maxLines) {
                    return code.substring(0, i);
                }
            }
        }
        return code;
    }

    /** 按行解析 Diff / Patch 源码为结构化 DiffLine 列表（纯 JVM 可测）。 */
    public static List<DiffLine> parseDiffLines(String code) {
        if (code == null || code.isEmpty()) return Collections.emptyList();
        List<DiffLine> out = new ArrayList<>();
        int n = code.length();
        int lineStart = 0;
        while (lineStart <= n) {
            int nl = code.indexOf('\n', lineStart);
            int lineEnd = nl >= 0 ? nl : n;
            String line = code.substring(lineStart, lineEnd);
            DiffLineKind kind = classifyDiffLine(line);
            out.add(new DiffLine(lineStart, lineEnd, kind, line));
            if (nl < 0) break;
            lineStart = nl + 1;
        }
        return out;
    }

    private static DiffLineKind classifyDiffLine(String line) {
        if (line == null || line.isEmpty()) return DiffLineKind.CONTEXT;
        if (line.startsWith("@@")) return DiffLineKind.HUNK;
        if (line.startsWith("+++") || line.startsWith("---")
                || line.startsWith("diff --git") || line.startsWith("index ")
                || line.startsWith("new file mode") || line.startsWith("deleted file mode")
                || line.startsWith("rename from") || line.startsWith("rename to")) {
            return DiffLineKind.META;
        }
        if (line.startsWith("+")) return DiffLineKind.ADD;
        if (line.startsWith("-")) return DiffLineKind.DEL;
        return DiffLineKind.CONTEXT;
    }

    /**
     * 对代码源码执行轻量词法分词并产出有序无重叠的高亮区间列表（纯 JVM 可测）。
     * 对 diff/patch 请配合 {@link #parseDiffLines(String)} 使用。
     */
    public static List<HighlightToken> tokenize(String lang, String code) {
        if (code == null || code.isEmpty()) return Collections.emptyList();
        LangFamily family = resolveFamily(lang);
        if (family == LangFamily.PLAIN || family == LangFamily.DIFF) {
            return Collections.emptyList();
        }
        if (family == LangFamily.XML_HTML) {
            return tokenizeXmlHtml(code);
        }
        return tokenizeCodeFamily(family, code);
    }

    /** 将代码渲染为亮/暗双态高亮 SpannableStringBuilder（Android UI 层）。 */
    public static SpannableStringBuilder highlight(String lang, String code, ThemeManager theme) {
        String safeCode = code != null ? code : "";
        SpannableStringBuilder ssb = new SpannableStringBuilder(safeCode);
        if (safeCode.isEmpty()) return ssb;

        ThemeManager t = theme != null ? theme : ThemeManager.lightPalette();
        boolean dark = t.isDark;

        if (isDiffLanguage(lang)) {
            applyDiffSpans(ssb, safeCode, dark, t);
            return ssb;
        }

        List<HighlightToken> tokens = tokenize(lang, safeCode);
        if (tokens.isEmpty()) return ssb;

        int kwColor = ThemeManager.parseColorSafe(dark ? "#C792EA" : "#7C3AED", Color.MAGENTA);
        int strColor = ThemeManager.parseColorSafe(dark ? "#8BD49C" : "#157A4B", Color.GREEN);
        int cmtColor = ThemeManager.parseColorSafe(dark ? "#7A857F" : "#7D857E", Color.GRAY);
        int numColor = ThemeManager.parseColorSafe(dark ? "#F7A971" : "#B45309", Color.RED);
        int typeColor = ThemeManager.parseColorSafe(dark ? "#7AD4BC" : "#0F6258", Color.BLUE);
        int keyColor = ThemeManager.parseColorSafe(dark ? "#82AAFF" : "#1D4ED8", Color.BLUE);
        int varColor = ThemeManager.parseColorSafe(dark ? "#FFCB6B" : "#9A3412", Color.DKGRAY);

        for (HighlightToken tok : tokens) {
            if (tok.start < 0 || tok.end > safeCode.length() || tok.start >= tok.end) continue;
            int color;
            boolean bold = false;
            boolean italic = false;
            switch (tok.type) {
                case KEYWORD:
                    color = kwColor;
                    bold = true;
                    break;
                case STRING:
                    color = strColor;
                    break;
                case COMMENT:
                    color = cmtColor;
                    italic = true;
                    break;
                case NUMBER:
                    color = numColor;
                    break;
                case TYPE_OR_ANNOTATION:
                    color = typeColor;
                    break;
                case PROPERTY_KEY:
                    color = keyColor;
                    break;
                case VARIABLE:
                default:
                    color = varColor;
                    break;
            }
            ssb.setSpan(new ForegroundColorSpan(color), tok.start, tok.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            if (bold) {
                ssb.setSpan(new StyleSpan(Typeface.BOLD), tok.start, tok.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (italic) {
                ssb.setSpan(new StyleSpan(Typeface.ITALIC), tok.start, tok.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
        return ssb;
    }

    private static void applyDiffSpans(SpannableStringBuilder ssb, String code, boolean dark, ThemeManager theme) {
        int addBg = ThemeManager.parseColorSafe(dark ? "#163322" : "#E6F6EC", Color.GREEN);
        int addFg = ThemeManager.parseColorSafe(dark ? "#7EE787" : "#116329", Color.GREEN);
        int delBg = ThemeManager.parseColorSafe(dark ? "#3B181C" : "#FFEBE9", Color.RED);
        int delFg = ThemeManager.parseColorSafe(dark ? "#FFA198" : "#A40E26", Color.RED);
        int hunkBg = ThemeManager.parseColorSafe(dark ? "#1B2B3A" : "#EAF2F8", Color.LTGRAY);
        int hunkFg = ThemeManager.parseColorSafe(dark ? "#79C0FF" : "#0A4D78", Color.BLUE);
        int metaFg = ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY);

        List<DiffLine> lines = parseDiffLines(code);
        for (DiffLine dl : lines) {
            if (dl.start >= dl.end) continue;
            switch (dl.kind) {
                case ADD:
                    ssb.setSpan(new BackgroundColorSpan(addBg), dl.start, dl.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new ForegroundColorSpan(addFg), dl.start, dl.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                case DEL:
                    ssb.setSpan(new BackgroundColorSpan(delBg), dl.start, dl.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new ForegroundColorSpan(delFg), dl.start, dl.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                case HUNK:
                    ssb.setSpan(new BackgroundColorSpan(hunkBg), dl.start, dl.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new ForegroundColorSpan(hunkFg), dl.start, dl.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new StyleSpan(Typeface.BOLD), dl.start, dl.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                case META:
                    ssb.setSpan(new ForegroundColorSpan(metaFg), dl.start, dl.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    ssb.setSpan(new StyleSpan(Typeface.BOLD), dl.start, dl.end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                    break;
                case CONTEXT:
                default:
                    break;
            }
        }
    }

    // ==================== 词法扫描实现 ====================

    private static LangFamily resolveFamily(String lang) {
        if (lang == null || lang.trim().isEmpty()) return LangFamily.PLAIN;
        String low = lang.trim().toLowerCase(Locale.ROOT);
        switch (low) {
            case "diff":
            case "patch":
                return LangFamily.DIFF;
            case "java":
            case "kotlin":
            case "kt":
            case "kts":
                return LangFamily.JAVA;
            case "python":
            case "py":
            case "py3":
                return LangFamily.PYTHON;
            case "js":
            case "javascript":
            case "jsx":
            case "ts":
            case "typescript":
            case "tsx":
            case "mjs":
            case "cjs":
                return LangFamily.JS_TS;
            case "json":
            case "jsonc":
            case "json5":
                return LangFamily.JSON;
            case "bash":
            case "sh":
            case "shell":
            case "zsh":
                return LangFamily.SHELL;
            case "powershell":
            case "ps1":
            case "pwsh":
                return LangFamily.POWERSHELL;
            case "xml":
            case "html":
            case "htm":
            case "svg":
                return LangFamily.XML_HTML;
            case "sql":
            case "sqlite":
            case "mysql":
            case "postgres":
            case "postgresql":
                return LangFamily.SQL;
            case "c":
            case "cpp":
            case "c++":
            case "cc":
            case "cxx":
            case "h":
            case "hpp":
                return LangFamily.C_CPP;
            case "rust":
            case "rs":
                return LangFamily.RUST;
            case "go":
            case "golang":
                return LangFamily.GO;
            default:
                return LangFamily.PLAIN;
        }
    }

    private static List<HighlightToken> tokenizeCodeFamily(LangFamily family, String code) {
        List<HighlightToken> out = new ArrayList<>();
        Set<String> kwSet = KEYWORDS.get(family);
        if (kwSet == null) kwSet = Collections.emptySet();

        boolean supportsSlashSlash = family == LangFamily.JAVA || family == LangFamily.JS_TS
                || family == LangFamily.C_CPP || family == LangFamily.RUST
                || family == LangFamily.GO || family == LangFamily.JSON;
        boolean supportsBlockComment = family == LangFamily.JAVA || family == LangFamily.JS_TS
                || family == LangFamily.C_CPP || family == LangFamily.RUST
                || family == LangFamily.GO || family == LangFamily.SQL || family == LangFamily.JSON;
        boolean supportsHashComment = family == LangFamily.PYTHON || family == LangFamily.SHELL
                || family == LangFamily.POWERSHELL;
        boolean supportsDashComment = family == LangFamily.SQL;
        boolean supportsBacktickStr = family == LangFamily.JS_TS || family == LangFamily.GO || family == LangFamily.SHELL;
        boolean supportsShellVars = family == LangFamily.SHELL || family == LangFamily.POWERSHELL;
        boolean caseInsensitiveKw = family == LangFamily.SQL || family == LangFamily.POWERSHELL;

        int n = code.length();
        int i = 0;

        while (i < n) {
            char c = code.charAt(i);

            // 1. 注释
            if (supportsSlashSlash && c == '/' && i + 1 < n && code.charAt(i + 1) == '/') {
                int end = findLineEnd(code, i + 2);
                out.add(new HighlightToken(i, end, TokenType.COMMENT));
                i = end;
                continue;
            }
            if (supportsBlockComment && c == '/' && i + 1 < n && code.charAt(i + 1) == '*') {
                int close = code.indexOf("*/", i + 2);
                int end = close >= 0 ? close + 2 : n;
                out.add(new HighlightToken(i, end, TokenType.COMMENT));
                i = end;
                continue;
            }
            if (supportsHashComment && c == '#') {
                int end = findLineEnd(code, i + 1);
                out.add(new HighlightToken(i, end, TokenType.COMMENT));
                i = end;
                continue;
            }
            if (supportsDashComment && c == '-' && i + 1 < n && code.charAt(i + 1) == '-') {
                int end = findLineEnd(code, i + 2);
                out.add(new HighlightToken(i, end, TokenType.COMMENT));
                i = end;
                continue;
            }
            if (family == LangFamily.POWERSHELL && c == '<' && i + 1 < n && code.charAt(i + 1) == '#') {
                int close = code.indexOf("#>", i + 2);
                int end = close >= 0 ? close + 2 : n;
                out.add(new HighlightToken(i, end, TokenType.COMMENT));
                i = end;
                continue;
            }

            // 2. Python 三引号字符串
            if (family == LangFamily.PYTHON && (code.startsWith("\"\"\"", i) || code.startsWith("'''", i))) {
                String delim = code.substring(i, i + 3);
                int close = code.indexOf(delim, i + 3);
                int end = close >= 0 ? close + 3 : n;
                out.add(new HighlightToken(i, end, TokenType.STRING));
                i = end;
                continue;
            }

            // 3. 字符串（双引号 / 单引号 / 反引号）
            if (c == '"' || c == '\'' || (supportsBacktickStr && c == '`')) {
                int end = scanQuotedString(code, i, c);
                TokenType strType = TokenType.STRING;
                if (family == LangFamily.JSON && c == '"') {
                    int k = end;
                    while (k < n && (code.charAt(k) == ' ' || code.charAt(k) == '\t')) k++;
                    if (k < n && code.charAt(k) == ':') {
                        strType = TokenType.PROPERTY_KEY;
                    }
                }
                out.add(new HighlightToken(i, end, strType));
                i = end;
                continue;
            }

            // 4. 注解 / 预处理 / Rust 属性
            if ((family == LangFamily.JAVA || family == LangFamily.PYTHON || family == LangFamily.JS_TS)
                    && c == '@' && i + 1 < n && isIdentStart(code.charAt(i + 1))) {
                int end = scanIdentEnd(code, i + 1);
                out.add(new HighlightToken(i, end, TokenType.TYPE_OR_ANNOTATION));
                i = end;
                continue;
            }
            if (family == LangFamily.C_CPP && c == '#' && isLineStartAllowingSpaces(code, i)) {
                int end = i + 1;
                while (end < n && Character.isWhitespace(code.charAt(end)) && code.charAt(end) != '\n') end++;
                end = scanIdentEnd(code, end);
                if (end > i + 1) {
                    out.add(new HighlightToken(i, end, TokenType.TYPE_OR_ANNOTATION));
                    i = end;
                    continue;
                }
            }
            if (family == LangFamily.RUST && c == '#' && i + 1 < n && code.charAt(i + 1) == '[') {
                int close = code.indexOf(']', i + 2);
                if (close > i) {
                    out.add(new HighlightToken(i, close + 1, TokenType.TYPE_OR_ANNOTATION));
                    i = close + 1;
                    continue;
                }
            }

            // 5. Shell / PowerShell 变量 $VAR / ${VAR}
            if (supportsShellVars && c == '$' && i + 1 < n) {
                char next = code.charAt(i + 1);
                if (next == '{') {
                    int close = code.indexOf('}', i + 2);
                    if (close > i + 1) {
                        out.add(new HighlightToken(i, close + 1, TokenType.VARIABLE));
                        i = close + 1;
                        continue;
                    }
                } else if (isIdentStart(next) || next == '?' || next == '@' || next == '*') {
                    int end = isIdentStart(next) ? scanIdentEnd(code, i + 1) : (i + 2);
                    out.add(new HighlightToken(i, end, TokenType.VARIABLE));
                    i = end;
                    continue;
                }
            }

            // 6. 数字字面量（整数/小数/十六进制/科学计数）
            if (c >= '0' && c <= '9' && (i == 0 || !isIdentPart(code.charAt(i - 1)))) {
                int end = scanNumberEnd(code, i);
                out.add(new HighlightToken(i, end, TokenType.NUMBER));
                i = end;
                continue;
            }

            // 7. 标识符、关键字与大写类型名
            if (isIdentStart(c)) {
                int end = scanIdentEnd(code, i);
                String word = code.substring(i, end);
                // PowerShell Cmdlet 如 Get-ChildItem / Set-Location
                if (family == LangFamily.POWERSHELL && end < n && code.charAt(end) == '-'
                        && end + 1 < n && isIdentStart(code.charAt(end + 1))) {
                    int cmdEnd = scanIdentEnd(code, end + 1);
                    out.add(new HighlightToken(i, cmdEnd, TokenType.TYPE_OR_ANNOTATION));
                    i = cmdEnd;
                    continue;
                }
                String lookup = caseInsensitiveKw ? word.toLowerCase(Locale.ROOT) : word;
                if (kwSet.contains(lookup)) {
                    out.add(new HighlightToken(i, end, TokenType.KEYWORD));
                } else if ((family == LangFamily.JAVA || family == LangFamily.JS_TS
                        || family == LangFamily.C_CPP || family == LangFamily.RUST || family == LangFamily.GO)
                        && looksLikeTypeName(word)) {
                    out.add(new HighlightToken(i, end, TokenType.TYPE_OR_ANNOTATION));
                }
                i = end;
                continue;
            }

            i++;
        }
        return out;
    }

    private static List<HighlightToken> tokenizeXmlHtml(String code) {
        List<HighlightToken> out = new ArrayList<>();
        int n = code.length();
        int i = 0;
        while (i < n) {
            if (code.startsWith("<!--", i)) {
                int close = code.indexOf("-->", i + 4);
                int end = close >= 0 ? close + 3 : n;
                out.add(new HighlightToken(i, end, TokenType.COMMENT));
                i = end;
                continue;
            }
            if (code.charAt(i) == '<') {
                int gt = code.indexOf('>', i + 1);
                if (gt < 0) break;
                int p = i + 1;
                if (p < gt && (code.charAt(p) == '/' || code.charAt(p) == '!' || code.charAt(p) == '?')) {
                    p++;
                }
                int nameStart = p;
                while (p < gt && (isIdentPart(code.charAt(p)) || code.charAt(p) == '-' || code.charAt(p) == ':')) {
                    p++;
                }
                if (p > nameStart) {
                    out.add(new HighlightToken(nameStart, p, TokenType.KEYWORD));
                }
                while (p < gt) {
                    char ch = code.charAt(p);
                    if (ch == '"' || ch == '\'') {
                        int strEnd = scanQuotedString(code, p, ch);
                        int clamped = Math.min(strEnd, gt);
                        out.add(new HighlightToken(p, clamped, TokenType.STRING));
                        p = clamped;
                        continue;
                    }
                    if (isIdentStart(ch)) {
                        int attrStart = p;
                        while (p < gt && (isIdentPart(code.charAt(p)) || code.charAt(p) == '-' || code.charAt(p) == ':')) {
                            p++;
                        }
                        out.add(new HighlightToken(attrStart, p, TokenType.PROPERTY_KEY));
                        continue;
                    }
                    p++;
                }
                i = gt + 1;
                continue;
            }
            i++;
        }
        return out;
    }

    private static int findLineEnd(String s, int from) {
        int nl = s.indexOf('\n', from);
        return nl >= 0 ? nl : s.length();
    }

    private static int scanQuotedString(String s, int start, char quote) {
        int n = s.length();
        int i = start + 1;
        while (i < n) {
            char c = s.charAt(i);
            if (c == '\\' && quote != '`' && i + 1 < n) {
                i += 2;
                continue;
            }
            if (c == quote) {
                return i + 1;
            }
            if (c == '\n' && quote != '`') {
                return i;
            }
            i++;
        }
        return n;
    }

    private static int scanNumberEnd(String s, int start) {
        int n = s.length();
        int i = start;
        if (i + 1 < n && s.charAt(i) == '0' && (s.charAt(i + 1) == 'x' || s.charAt(i + 1) == 'X')) {
            i += 2;
            while (i < n && (isHexDigit(s.charAt(i)) || s.charAt(i) == '_')) i++;
            return i;
        }
        while (i < n && ((s.charAt(i) >= '0' && s.charAt(i) <= '9') || s.charAt(i) == '_')) i++;
        if (i + 1 < n && s.charAt(i) == '.' && s.charAt(i + 1) >= '0' && s.charAt(i + 1) <= '9') {
            i++;
            while (i < n && ((s.charAt(i) >= '0' && s.charAt(i) <= '9') || s.charAt(i) == '_')) i++;
        }
        if (i < n && (s.charAt(i) == 'e' || s.charAt(i) == 'E')) {
            int j = i + 1;
            if (j < n && (s.charAt(j) == '+' || s.charAt(j) == '-')) j++;
            if (j < n && s.charAt(j) >= '0' && s.charAt(j) <= '9') {
                i = j;
                while (i < n && s.charAt(i) >= '0' && s.charAt(i) <= '9') i++;
            }
        }
        while (i < n && (s.charAt(i) == 'L' || s.charAt(i) == 'l' || s.charAt(i) == 'f'
                || s.charAt(i) == 'F' || s.charAt(i) == 'd' || s.charAt(i) == 'D' || s.charAt(i) == 'u')) {
            i++;
        }
        return i;
    }

    private static boolean isHexDigit(char c) {
        return (c >= '0' && c <= '9') || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    private static boolean isIdentStart(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z') || c == '_';
    }

    private static boolean isIdentPart(char c) {
        return isIdentStart(c) || (c >= '0' && c <= '9');
    }

    private static int scanIdentEnd(String s, int start) {
        int i = start;
        int n = s.length();
        while (i < n && isIdentPart(s.charAt(i))) i++;
        return i;
    }

    private static boolean isLineStartAllowingSpaces(String s, int idx) {
        for (int i = idx - 1; i >= 0; i--) {
            char c = s.charAt(i);
            if (c == '\n') return true;
            if (c != ' ' && c != '\t') return false;
        }
        return true;
    }

    private static boolean looksLikeTypeName(String word) {
        if (word.length() < 2) return false;
        char first = word.charAt(0);
        if (first < 'A' || first > 'Z') return false;
        boolean hasLower = false;
        for (int i = 1; i < word.length(); i++) {
            char ch = word.charAt(i);
            if (ch >= 'a' && ch <= 'z') {
                hasLower = true;
                break;
            }
        }
        return hasLower;
    }
}
