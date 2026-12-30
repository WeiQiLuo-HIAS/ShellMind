package io.github.shellmind;

import android.app.Dialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import android.text.style.StyleSpan;
import android.text.style.SubscriptSpan;
import android.text.style.SuperscriptSpan;
import android.view.Gravity;
import android.view.View;
import android.view.Window;
import android.view.WindowManager;
import android.widget.HorizontalScrollView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 原生零依赖 LaTeX 数学与化学公式解析及排版引擎：
 * - 纯 Java 词法/语法 AST 层（零 Android View 依赖），支持完整花括号平衡解析、上下标、
 *   顶层堆叠分式、分段 cases 环境、多行 equation/align/aligned/gather 环境、
 *   化学式 \ce{...}（含反应箭头条件）、单位宏 \pu{...}、重音符、希腊字母与安全 $...$ 防误判守卫；
 * - Android 原生 Span/View 渲染层，自动适配亮/暗主题与字号缩放，零 WebView、流式零闪烁。
 */
public final class LatexMathRenderer {

    private static final float SCRIPT_RELATIVE_SIZE = 0.76f;

    private static final Map<String, String> SYMBOL_COMMANDS = new HashMap<>();
    private static final Set<String> FUNCTION_COMMANDS = new HashSet<>();
    private static final Set<String> TRANSPARENT_COMMANDS = new HashSet<>();
    private static final Set<String> TEXT_STYLE_COMMANDS = new HashSet<>();
    private static final Set<String> BOLD_STYLE_COMMANDS = new HashSet<>();
    private static final Set<String> ITALIC_STYLE_COMMANDS = new HashSet<>();
    private static final Set<String> SPACED_BINARY_SYMBOLS = new HashSet<>();
    private static final Set<String> STANDALONE_MATH_ENVS = new HashSet<>();
    private static final Map<Character, Character> UNICODE_SUPERSCRIPT = new HashMap<>();
    private static final Map<Character, Character> UNICODE_SUBSCRIPT = new HashMap<>();
    private static final Map<Character, String> BLACKBOARD_BOLD = new HashMap<>();

    static {
        // 运算符与关系符
        SYMBOL_COMMANDS.put("times", "×");
        SYMBOL_COMMANDS.put("cdot", "·");
        SYMBOL_COMMANDS.put("cdotp", "·");
        SYMBOL_COMMANDS.put("div", "÷");
        SYMBOL_COMMANDS.put("pm", "±");
        SYMBOL_COMMANDS.put("mp", "∓");
        SYMBOL_COMMANDS.put("approx", "≈");
        SYMBOL_COMMANDS.put("neq", "≠");
        SYMBOL_COMMANDS.put("ne", "≠");
        SYMBOL_COMMANDS.put("leq", "≤");
        SYMBOL_COMMANDS.put("le", "≤");
        SYMBOL_COMMANDS.put("leqslant", "≤");
        SYMBOL_COMMANDS.put("geq", "≥");
        SYMBOL_COMMANDS.put("ge", "≥");
        SYMBOL_COMMANDS.put("geqslant", "≥");
        SYMBOL_COMMANDS.put("ll", "≪");
        SYMBOL_COMMANDS.put("gg", "≫");
        SYMBOL_COMMANDS.put("equiv", "≡");
        SYMBOL_COMMANDS.put("sim", "∼");
        SYMBOL_COMMANDS.put("simeq", "≃");
        SYMBOL_COMMANDS.put("cong", "≅");
        SYMBOL_COMMANDS.put("propto", "∝");
        SYMBOL_COMMANDS.put("infty", "∞");
        SYMBOL_COMMANDS.put("partial", "∂");
        SYMBOL_COMMANDS.put("nabla", "∇");
        SYMBOL_COMMANDS.put("sum", "∑");
        SYMBOL_COMMANDS.put("prod", "∏");
        SYMBOL_COMMANDS.put("int", "∫");
        SYMBOL_COMMANDS.put("iint", "∬");
        SYMBOL_COMMANDS.put("iiint", "∭");
        SYMBOL_COMMANDS.put("oint", "∮");
        SYMBOL_COMMANDS.put("forall", "∀");
        SYMBOL_COMMANDS.put("exists", "∃");
        SYMBOL_COMMANDS.put("nexists", "∄");
        SYMBOL_COMMANDS.put("in", "∈");
        SYMBOL_COMMANDS.put("notin", "∉");
        SYMBOL_COMMANDS.put("ni", "∋");
        SYMBOL_COMMANDS.put("subset", "⊂");
        SYMBOL_COMMANDS.put("supset", "⊃");
        SYMBOL_COMMANDS.put("subseteq", "⊆");
        SYMBOL_COMMANDS.put("supseteq", "⊇");
        SYMBOL_COMMANDS.put("cup", "∪");
        SYMBOL_COMMANDS.put("cap", "∩");
        SYMBOL_COMMANDS.put("emptyset", "∅");
        SYMBOL_COMMANDS.put("varnothing", "∅");
        SYMBOL_COMMANDS.put("perp", "⊥");
        SYMBOL_COMMANDS.put("parallel", "∥");
        SYMBOL_COMMANDS.put("angle", "∠");
        SYMBOL_COMMANDS.put("triangle", "△");
        SYMBOL_COMMANDS.put("degree", "°");
        SYMBOL_COMMANDS.put("circ", "°");
        SYMBOL_COMMANDS.put("bullet", "•");
        SYMBOL_COMMANDS.put("ast", "∗");
        SYMBOL_COMMANDS.put("star", "∗");
        SYMBOL_COMMANDS.put("oplus", "⊕");
        SYMBOL_COMMANDS.put("otimes", "⊗");
        SYMBOL_COMMANDS.put("dagger", "†");
        SYMBOL_COMMANDS.put("ddagger", "‡");
        SYMBOL_COMMANDS.put("AA", "Å");
        SYMBOL_COMMANDS.put("angstrom", "Å");
        SYMBOL_COMMANDS.put("hbar", "ℏ");
        SYMBOL_COMMANDS.put("ell", "ℓ");
        SYMBOL_COMMANDS.put("Re", "ℜ");
        SYMBOL_COMMANDS.put("Im", "ℑ");
        SYMBOL_COMMANDS.put("aleph", "ℵ");
        SYMBOL_COMMANDS.put("prime", "′");
        SYMBOL_COMMANDS.put("dots", "…");
        SYMBOL_COMMANDS.put("ldots", "…");
        SYMBOL_COMMANDS.put("cdots", "…");
        SYMBOL_COMMANDS.put("vdots", "⋮");
        SYMBOL_COMMANDS.put("ddots", "⋱");
        SYMBOL_COMMANDS.put("therefore", "∴");
        SYMBOL_COMMANDS.put("because", "∵");
        SYMBOL_COMMANDS.put("neg", "¬");
        SYMBOL_COMMANDS.put("lnot", "¬");
        SYMBOL_COMMANDS.put("wedge", "∧");
        SYMBOL_COMMANDS.put("land", "∧");
        SYMBOL_COMMANDS.put("vee", "∨");
        SYMBOL_COMMANDS.put("lor", "∨");
        SYMBOL_COMMANDS.put("mid", "∣");
        SYMBOL_COMMANDS.put("langle", "⟨");
        SYMBOL_COMMANDS.put("rangle", "⟩");
        SYMBOL_COMMANDS.put("lceil", "⌈");
        SYMBOL_COMMANDS.put("rceil", "⌉");
        SYMBOL_COMMANDS.put("lfloor", "⌊");
        SYMBOL_COMMANDS.put("rfloor", "⌋");
        SYMBOL_COMMANDS.put("backslash", "\\");

        // 箭头（化学反应与数学）
        SYMBOL_COMMANDS.put("rightarrow", "→");
        SYMBOL_COMMANDS.put("to", "→");
        SYMBOL_COMMANDS.put("longrightarrow", "→");
        SYMBOL_COMMANDS.put("leftarrow", "←");
        SYMBOL_COMMANDS.put("gets", "←");
        SYMBOL_COMMANDS.put("longleftarrow", "←");
        SYMBOL_COMMANDS.put("leftrightarrow", "↔");
        SYMBOL_COMMANDS.put("longleftrightarrow", "↔");
        SYMBOL_COMMANDS.put("Rightarrow", "⇒");
        SYMBOL_COMMANDS.put("implies", "⇒");
        SYMBOL_COMMANDS.put("Longrightarrow", "⇒");
        SYMBOL_COMMANDS.put("Leftarrow", "⇐");
        SYMBOL_COMMANDS.put("Longleftarrow", "⇐");
        SYMBOL_COMMANDS.put("Leftrightarrow", "⇔");
        SYMBOL_COMMANDS.put("iff", "⇔");
        SYMBOL_COMMANDS.put("Longleftrightarrow", "⇔");
        SYMBOL_COMMANDS.put("rightleftharpoons", "⇌");
        SYMBOL_COMMANDS.put("leftrightharpoons", "⇌");
        SYMBOL_COMMANDS.put("mapsto", "↦");
        SYMBOL_COMMANDS.put("uparrow", "↑");
        SYMBOL_COMMANDS.put("downarrow", "↓");
        SYMBOL_COMMANDS.put("updownarrow", "↕");
        SYMBOL_COMMANDS.put("Uparrow", "⇑");
        SYMBOL_COMMANDS.put("Downarrow", "⇓");
        SYMBOL_COMMANDS.put("nearrow", "↗");
        SYMBOL_COMMANDS.put("searrow", "↘");

        // 希腊字母小写
        SYMBOL_COMMANDS.put("alpha", "α");
        SYMBOL_COMMANDS.put("beta", "β");
        SYMBOL_COMMANDS.put("gamma", "γ");
        SYMBOL_COMMANDS.put("delta", "δ");
        SYMBOL_COMMANDS.put("epsilon", "ϵ");
        SYMBOL_COMMANDS.put("varepsilon", "ε");
        SYMBOL_COMMANDS.put("zeta", "ζ");
        SYMBOL_COMMANDS.put("eta", "η");
        SYMBOL_COMMANDS.put("theta", "θ");
        SYMBOL_COMMANDS.put("vartheta", "ϑ");
        SYMBOL_COMMANDS.put("iota", "ι");
        SYMBOL_COMMANDS.put("kappa", "κ");
        SYMBOL_COMMANDS.put("lambda", "λ");
        SYMBOL_COMMANDS.put("mu", "μ");
        SYMBOL_COMMANDS.put("nu", "ν");
        SYMBOL_COMMANDS.put("xi", "ξ");
        SYMBOL_COMMANDS.put("omicron", "ο");
        SYMBOL_COMMANDS.put("pi", "π");
        SYMBOL_COMMANDS.put("varpi", "ϖ");
        SYMBOL_COMMANDS.put("rho", "ρ");
        SYMBOL_COMMANDS.put("varrho", "ϱ");
        SYMBOL_COMMANDS.put("sigma", "σ");
        SYMBOL_COMMANDS.put("varsigma", "ς");
        SYMBOL_COMMANDS.put("tau", "τ");
        SYMBOL_COMMANDS.put("upsilon", "υ");
        SYMBOL_COMMANDS.put("phi", "ϕ");
        SYMBOL_COMMANDS.put("varphi", "φ");
        SYMBOL_COMMANDS.put("chi", "χ");
        SYMBOL_COMMANDS.put("psi", "ψ");
        SYMBOL_COMMANDS.put("omega", "ω");

        // 希腊字母大写
        SYMBOL_COMMANDS.put("Gamma", "Γ");
        SYMBOL_COMMANDS.put("Delta", "Δ");
        SYMBOL_COMMANDS.put("Theta", "Θ");
        SYMBOL_COMMANDS.put("Lambda", "Λ");
        SYMBOL_COMMANDS.put("Xi", "Ξ");
        SYMBOL_COMMANDS.put("Pi", "Π");
        SYMBOL_COMMANDS.put("Sigma", "Σ");
        SYMBOL_COMMANDS.put("Upsilon", "Υ");
        SYMBOL_COMMANDS.put("Phi", "Φ");
        SYMBOL_COMMANDS.put("Psi", "Ψ");
        SYMBOL_COMMANDS.put("Omega", "Ω");

        // 空白命令
        SYMBOL_COMMANDS.put("quad", "  ");
        SYMBOL_COMMANDS.put("qquad", "    ");
        SYMBOL_COMMANDS.put("enspace", " ");
        SYMBOL_COMMANDS.put("thinspace", " ");
        SYMBOL_COMMANDS.put("medspace", " ");
        SYMBOL_COMMANDS.put("thickspace", " ");

        // 常见正体函数名
        String[] funcs = {
                "sin", "cos", "tan", "cot", "sec", "csc",
                "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh", "coth",
                "log", "ln", "lg", "exp", "lim", "limsup", "liminf",
                "max", "min", "sup", "inf", "det", "arg", "deg", "gcd", "Pr", "mod", "bmod"
        };
        Collections.addAll(FUNCTION_COMMANDS, funcs);

        // 透明修饰命令
        String[] transparent = {
                "left", "right", "middle",
                "big", "Big", "bigg", "Bigg",
                "bigl", "bigr", "Bigl", "Bigr", "biggl", "biggr", "Biggl", "Biggr",
                "bigm", "Bigm", "biggm", "Biggm",
                "displaystyle", "textstyle", "scriptstyle", "scriptscriptstyle",
                "limits", "nolimits", "nonumber", "notag",
                "mathord", "mathop", "mathbin", "mathrel", "mathopen", "mathclose", "mathpunct",
                "allowbreak", "linebreak", "nobreak"
        };
        Collections.addAll(TRANSPARENT_COMMANDS, transparent);

        // 字体与文本样式包装命令
        Collections.addAll(TEXT_STYLE_COMMANDS,
                "text", "mathrm", "textrm", "rm", "textup", "textnormal",
                "mathsf", "mathtt", "texttt", "operatorname", "mbox", "hbox", "unit");
        Collections.addAll(BOLD_STYLE_COMMANDS,
                "mathbf", "textbf", "bf", "boldsymbol", "bm", "mathbfit");
        Collections.addAll(ITALIC_STYLE_COMMANDS,
                "mathit", "textit", "it", "emph");

        // 二元运算符自动保持清晰间距
        Collections.addAll(SPACED_BINARY_SYMBOLS,
                "×", "÷", "±", "∓", "≈", "≠", "≤", "≥", "≪", "≫", "≡", "∼", "≃", "≅", "∝",
                "→", "←", "↔", "⇒", "⇐", "⇔", "⇌", "↦", "∈", "∉", "⊂", "⊃", "⊆", "⊇", "∪", "∩");

        // 可独立作为块级公式的 LaTeX 环境名（不带 $$ 外壳时也能自动识别）
        Collections.addAll(STANDALONE_MATH_ENVS,
                "equation", "equation*",
                "align", "align*", "aligned",
                "gather", "gather*", "gathered",
                "multline", "multline*",
                "cases", "dcases", "rcases",
                "split", "eqnarray", "eqnarray*");

        // 100% 跨平台字体覆盖的纯文本上下标数字/符号映射
        UNICODE_SUPERSCRIPT.put('0', '⁰');
        UNICODE_SUPERSCRIPT.put('1', '¹');
        UNICODE_SUPERSCRIPT.put('2', '²');
        UNICODE_SUPERSCRIPT.put('3', '³');
        UNICODE_SUPERSCRIPT.put('4', '⁴');
        UNICODE_SUPERSCRIPT.put('5', '⁵');
        UNICODE_SUPERSCRIPT.put('6', '⁶');
        UNICODE_SUPERSCRIPT.put('7', '⁷');
        UNICODE_SUPERSCRIPT.put('8', '⁸');
        UNICODE_SUPERSCRIPT.put('9', '⁹');
        UNICODE_SUPERSCRIPT.put('+', '⁺');
        UNICODE_SUPERSCRIPT.put('-', '⁻');

        UNICODE_SUBSCRIPT.put('0', '₀');
        UNICODE_SUBSCRIPT.put('1', '₁');
        UNICODE_SUBSCRIPT.put('2', '₂');
        UNICODE_SUBSCRIPT.put('3', '₃');
        UNICODE_SUBSCRIPT.put('4', '₄');
        UNICODE_SUBSCRIPT.put('5', '₅');
        UNICODE_SUBSCRIPT.put('6', '₆');
        UNICODE_SUBSCRIPT.put('7', '₇');
        UNICODE_SUBSCRIPT.put('8', '₈');
        UNICODE_SUBSCRIPT.put('9', '₉');
        UNICODE_SUBSCRIPT.put('+', '₊');
        UNICODE_SUBSCRIPT.put('-', '₋');

        BLACKBOARD_BOLD.put('R', "ℝ");
        BLACKBOARD_BOLD.put('N', "ℕ");
        BLACKBOARD_BOLD.put('Z', "ℤ");
        BLACKBOARD_BOLD.put('Q', "ℚ");
        BLACKBOARD_BOLD.put('C', "ℂ");
        BLACKBOARD_BOLD.put('H', "ℍ");
        BLACKBOARD_BOLD.put('P', "ℙ");
    }

    private LatexMathRenderer() {}

    /** 纯 JVM 行内样式片段节点。 */
    public static final class StyledRun {
        public final String text;
        public final boolean italic;
        public final boolean bold;
        public final boolean subscript;
        public final boolean superscript;

        public StyledRun(String text, boolean italic, boolean bold, boolean subscript, boolean superscript) {
            this.text = text != null ? text : "";
            this.italic = italic;
            this.bold = bold;
            this.subscript = subscript;
            this.superscript = superscript;
        }

        public boolean sameStyle(StyledRun other) {
            return other != null
                    && this.italic == other.italic
                    && this.bold == other.bold
                    && this.subscript == other.subscript
                    && this.superscript == other.superscript;
        }

        @Override
        public String toString() {
            return "StyledRun{" + text
                    + (italic ? ",I" : "")
                    + (bold ? ",B" : "")
                    + (subscript ? ",SUB" : "")
                    + (superscript ? ",SUP" : "")
                    + '}';
        }
    }

    /** 块级公式单行中的水平片段节点（支持真实上下堆叠分数、带条件箭头与分段大括号 cases）。 */
    public static final class DisplaySegment {
        public enum Type {
            INLINE,
            FRACTION,
            STACKED_ARROW,
            CASES
        }

        public final Type type;
        public final List<StyledRun> inlineRuns;
        public final String numeratorLatex;
        public final String denominatorLatex;
        public final List<StyledRun> numeratorRuns;
        public final List<StyledRun> denominatorRuns;
        public final String arrowSymbol;
        public final List<StyledRun> aboveRuns;
        public final List<StyledRun> belowRuns;
        public final List<List<StyledRun>> caseRows;

        private DisplaySegment(
                Type type,
                List<StyledRun> inlineRuns,
                String numeratorLatex,
                String denominatorLatex,
                List<StyledRun> numeratorRuns,
                List<StyledRun> denominatorRuns,
                String arrowSymbol,
                List<StyledRun> aboveRuns,
                List<StyledRun> belowRuns,
                List<List<StyledRun>> caseRows
        ) {
            this.type = type;
            this.inlineRuns = inlineRuns != null ? Collections.unmodifiableList(inlineRuns) : Collections.emptyList();
            this.numeratorLatex = numeratorLatex != null ? numeratorLatex : "";
            this.denominatorLatex = denominatorLatex != null ? denominatorLatex : "";
            this.numeratorRuns = numeratorRuns != null ? Collections.unmodifiableList(numeratorRuns) : Collections.emptyList();
            this.denominatorRuns = denominatorRuns != null ? Collections.unmodifiableList(denominatorRuns) : Collections.emptyList();
            this.arrowSymbol = arrowSymbol != null ? arrowSymbol : "";
            this.aboveRuns = aboveRuns != null ? Collections.unmodifiableList(aboveRuns) : Collections.emptyList();
            this.belowRuns = belowRuns != null ? Collections.unmodifiableList(belowRuns) : Collections.emptyList();
            this.caseRows = caseRows != null ? Collections.unmodifiableList(caseRows) : Collections.emptyList();
        }

        public static DisplaySegment inline(List<StyledRun> runs) {
            return new DisplaySegment(Type.INLINE, runs, "", "", null, null, "", null, null, null);
        }

        public static DisplaySegment fraction(
                String numLatex,
                String denLatex,
                List<StyledRun> numRuns,
                List<StyledRun> denRuns
        ) {
            return new DisplaySegment(Type.FRACTION, null, numLatex, denLatex, numRuns, denRuns, "", null, null, null);
        }

        public static DisplaySegment stackedArrow(
                String arrowSymbol,
                List<StyledRun> aboveRuns,
                List<StyledRun> belowRuns
        ) {
            return new DisplaySegment(Type.STACKED_ARROW, null, "", "", null, null, arrowSymbol, aboveRuns, belowRuns, null);
        }

        public static DisplaySegment cases(List<List<StyledRun>> rows) {
            return new DisplaySegment(Type.CASES, null, "", "", null, null, "", null, null, rows);
        }

        public String toReadableText() {
            if (type == Type.FRACTION) {
                return formatInlineFractionPlain(runsToPlainText(numeratorRuns), runsToPlainText(denominatorRuns));
            }
            if (type == Type.STACKED_ARROW) {
                String above = runsToPlainText(aboveRuns).trim();
                String below = runsToPlainText(belowRuns).trim();
                if (above.isEmpty() && below.isEmpty()) {
                    return " " + arrowSymbol + " ";
                }
                if (below.isEmpty()) {
                    return " —[" + above + "]" + arrowSymbol + " ";
                }
                return " —[" + above + " / " + below + "]" + arrowSymbol + " ";
            }
            if (type == Type.CASES) {
                StringBuilder sb = new StringBuilder("{ ");
                for (int i = 0; i < caseRows.size(); i++) {
                    if (i > 0) sb.append(" ; ");
                    sb.append(runsToPlainText(caseRows.get(i)));
                }
                return sb.toString().trim();
            }
            return runsToPlainText(inlineRuns);
        }
    }

    /** 块级公式解析后的一整行。 */
    public static final class DisplayLine {
        public final List<DisplaySegment> segments;

        public DisplayLine(List<DisplaySegment> segments) {
            this.segments = segments != null ? Collections.unmodifiableList(segments) : Collections.emptyList();
        }

        public boolean hasStackedStructure() {
            for (DisplaySegment seg : segments) {
                if (seg.type == DisplaySegment.Type.FRACTION
                        || seg.type == DisplaySegment.Type.STACKED_ARROW
                        || seg.type == DisplaySegment.Type.CASES) {
                    return true;
                }
            }
            return false;
        }

        public String toReadableText() {
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < segments.size(); i++) {
                DisplaySegment seg = segments.get(i);
                String part = seg.toReadableText();
                if (part.isEmpty()) continue;
                if (sb.length() > 0) {
                    char prev = sb.charAt(sb.length() - 1);
                    char next = part.charAt(0);
                    boolean prevSpaceOrOpen = Character.isWhitespace(prev) || prev == '(' || prev == '[' || prev == '{';
                    boolean nextSpaceOrClose = Character.isWhitespace(next) || next == ')' || next == ']' || next == '}'
                            || next == ',' || next == '.' || next == ';' || next == ':';
                    if (!prevSpaceOrOpen && !nextSpaceOrClose
                            && (seg.type != DisplaySegment.Type.INLINE
                            || segments.get(i - 1).type != DisplaySegment.Type.INLINE)) {
                        sb.append(' ');
                    }
                }
                sb.append(part);
            }
            return normalizeOutputSpacing(sb.toString());
        }
    }

    /** 严格守卫下的行内公式定界符匹配结果（不含定界符本身）。 */
    public static final class InlineMathMatch {
        public final int startIndex;
        public final int endIndexExclusive;
        public final String latex;

        public InlineMathMatch(int startIndex, int endIndexExclusive, String latex) {
            this.startIndex = startIndex;
            this.endIndexExclusive = endIndexExclusive;
            this.latex = latex != null ? latex : "";
        }
    }

    /**
     * 检查一行是否以独立数学环境 `\begin{equation}` / `\begin{align*}` / `\begin{cases}` 等开头；
     * 若命中返回对应的闭合标记（如 `\end{align*}`），否则返回 null。
     */
    public static String matchStandaloneEnvironmentStart(String line) {
        if (line == null) return null;
        String trimmed = line.trim();
        if (!trimmed.startsWith("\\begin{")) return null;
        int endBrace = trimmed.indexOf('}', 7);
        if (endBrace <= 7) return null;
        String envName = trimmed.substring(7, endBrace).trim();
        if (STANDALONE_MATH_ENVS.contains(envName)) {
            return "\\end{" + envName + "}";
        }
        return null;
    }

    /**
     * 在文本指定位置尝试匹配行内数学公式（支持 `$...$`、`\(...\)` 以及段中内嵌 `$$...$$`）。
     * 对 `$...$` 严格执行防误判守卫，彻底放行 `$100`、`$5 to $10`、`$HOME` 等价格与 Shell 变量。
     */
    public static InlineMathMatch matchInlineMathAt(String text, int start) {
        if (text == null || start < 0 || start >= text.length()) {
            return null;
        }
        int n = text.length();

        // 1. \( ... \)
        if (text.charAt(start) == '\\' && start + 1 < n && text.charAt(start + 1) == '(') {
            if (isEscapedByBackslash(text, start)) return null;
            int close = findClosingParenMath(text, start + 2);
            if (close > start + 2) {
                String inner = text.substring(start + 2, close).trim();
                if (!inner.isEmpty()) {
                    return new InlineMathMatch(start, close + 2, inner);
                }
            }
            return null;
        }

        // 2. 段中内嵌 $$ ... $$
        if (text.charAt(start) == '$' && start + 1 < n && text.charAt(start + 1) == '$') {
            if (isEscapedByBackslash(text, start)) return null;
            int close = findClosingDoubleDollar(text, start + 2);
            if (close > start + 2) {
                String inner = text.substring(start + 2, close).trim();
                if (!inner.isEmpty()) {
                    return new InlineMathMatch(start, close + 2, inner);
                }
            }
            return null;
        }

        // 3. $ ... $ （严格防误判守卫）
        if (text.charAt(start) == '$') {
            if (isEscapedByBackslash(text, start)) return null;
            if (start + 1 >= n) return null;
            char firstAfterOpen = text.charAt(start + 1);
            if (Character.isWhitespace(firstAfterOpen) || firstAfterOpen == '$') {
                return null;
            }
            int close = findClosingSingleDollar(text, start);
            if (close > start + 1) {
                String inner = text.substring(start + 1, close);
                if (!inner.trim().isEmpty()) {
                    return new InlineMathMatch(start, close + 1, inner);
                }
            }
        }
        return null;
    }

    /**
     * 判断一整行（容忍前后缩进空格）是否为单行独立块级公式 `$$...$$` 或 `\[...\]`，
     * 若匹配返回内部 LaTeX 源码，否则返回 null。
     */
    public static String extractSingleLineDisplayMath(String line) {
        if (line == null) return null;
        String trimmed = line.trim();
        if (trimmed.length() > 4 && trimmed.startsWith("$$") && trimmed.endsWith("$$")) {
            int firstClose = findClosingDoubleDollar(trimmed, 2);
            if (firstClose == trimmed.length() - 2) {
                String inner = trimmed.substring(2, trimmed.length() - 2).trim();
                return inner.isEmpty() ? null : inner;
            }
        }
        if (trimmed.length() > 4 && trimmed.startsWith("\\[") && trimmed.endsWith("\\]")) {
            int firstClose = findClosingBracketMath(trimmed, 2);
            if (firstClose == trimmed.length() - 2) {
                String inner = trimmed.substring(2, trimmed.length() - 2).trim();
                return inner.isEmpty() ? null : inner;
            }
        }
        return null;
    }

    /** 解析行内 LaTeX 为结构化 StyledRun 列表（纯 JVM 可测）。 */
    public static List<StyledRun> parseInlineRuns(String latex) {
        if (latex == null || latex.isEmpty()) {
            return Collections.emptyList();
        }
        String cleaned = stripNonCasesEnvironmentWrappers(latex);
        List<StyledRun> out = new ArrayList<>();
        Parser p = new Parser(cleaned);
        p.parseInto(out, new StyleCtx(false, false, false, false, false));
        return mergeAndTrimRuns(out);
    }

    /** 将行内或块级 LaTeX 转为干净可读的纯文本（纯 JVM 可测，绝不残留 LaTeX 控制符）。 */
    public static String toReadablePlainText(String latex) {
        if (latex == null || latex.isEmpty()) return "";
        List<DisplayLine> lines = parseDisplayLines(latex);
        if (lines.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) sb.append('\n');
            sb.append(lines.get(i).toReadableText());
        }
        return sb.toString().trim();
    }

    /**
     * 解析块级公式为单行水平段列表（供单测直接校验顶层 `\frac` / `cases` 堆叠节点）。
     */
    public static List<DisplaySegment> parseDisplaySegments(String latex) {
        List<DisplayLine> lines = parseDisplayLines(latex);
        if (lines.isEmpty()) return Collections.emptyList();
        if (lines.size() == 1) return lines.get(0).segments;
        List<DisplaySegment> all = new ArrayList<>();
        for (int i = 0; i < lines.size(); i++) {
            if (i > 0) {
                all.add(DisplaySegment.inline(Collections.singletonList(
                        new StyledRun("\n", false, false, false, false))));
            }
            all.addAll(lines.get(i).segments);
        }
        return all;
    }

    /** 解析块级公式为多行 DisplayLine AST（保留顶层 cases、\frac 与带条件反应箭头）。 */
    public static List<DisplayLine> parseDisplayLines(String latex) {
        if (latex == null || latex.trim().isEmpty()) {
            return Collections.emptyList();
        }
        String normalized = stripNonCasesEnvironmentWrappers(latex.replace("\r\n", "\n"));
        List<String> rawLines = splitTopLevelLinesPreservingCases(normalized);
        List<DisplayLine> result = new ArrayList<>();
        for (String rawLine : rawLines) {
            String trimmedLine = rawLine.trim();
            if (trimmedLine.isEmpty()) continue;
            List<DisplaySegment> segments = parseSingleDisplayLine(trimmedLine);
            if (!segments.isEmpty()) {
                result.add(new DisplayLine(segments));
            }
        }
        return result;
    }

    /** 将行内 LaTeX 渲染为 Android SpannableStringBuilder（真实上下标 + 斜体变量 + 符号）。 */
    public static SpannableStringBuilder renderInlineMath(String latex) {
        SpannableStringBuilder ssb = new SpannableStringBuilder();
        appendInlineMath(ssb, latex);
        return ssb;
    }

    /** 将行内 LaTeX 追加到既有 SpannableStringBuilder 中。 */
    public static void appendInlineMath(SpannableStringBuilder ssb, String latex) {
        if (ssb == null || latex == null || latex.isEmpty()) return;
        List<StyledRun> runs = parseInlineRuns(latex);
        appendRunsToSpannable(ssb, runs);
    }

    /**
     * 构建原生块级公式卡片 View：
     * - 柔和圆角底卡 + 横向可滚容器（短公式居中、长公式顺滑横滑不截断）；
     * - 顶层 `\frac{num}{den}` 渲染为真正的上下堆叠分数（居中分子 + 横分数线 + 居中分母）；
     * - `\begin{cases}...\end{cases}` 渲染为左侧清晰分段括号 + 右侧垂直条件列；
     * - 100% 跟随 ThemeManager 亮/暗配色与字号缩放。
     */
    public static View buildDisplayFormulaView(
            Context ctx,
            String latex,
            ThemeManager theme,
            float baseSp,
            float density
    ) {
        ThemeManager safeTheme = theme != null ? theme : ThemeManager.lightPalette();
        float safeDensity = density > 0f ? density : 2.5f;
        int textColor = ThemeManager.parseColorSafe(safeTheme.textPrimary, Color.BLACK);
        int bgColor = ThemeManager.parseColorSafe(safeTheme.inputBg, Color.LTGRAY);
        int borderColor = ThemeManager.parseColorSafe(safeTheme.border, Color.GRAY);
        int mutedColor = ThemeManager.parseColorSafe(safeTheme.textMuted, Color.GRAY);
        int accentColor = ThemeManager.parseColorSafe(safeTheme.accentTextHex(), textColor);

        LinearLayout card = new LinearLayout(ctx);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable cardBg = new GradientDrawable();
        cardBg.setColor(bgColor);
        cardBg.setStroke(Math.max(1, Math.round(0.6f * safeDensity)), borderColor);
        cardBg.setCornerRadius(Math.round(10 * safeDensity));
        card.setBackground(cardBg);

        LinearLayout.LayoutParams cardLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        int vMargin = Math.round(6 * safeDensity);
        cardLp.setMargins(0, vMargin, 0, vMargin);
        card.setLayoutParams(cardLp);

        // 右上角极轻操作栏：复制公式原码 + 放大精排（走统一 RichVisualPreviewHook）
        String rawLatex = latex != null ? latex.trim() : "";
        LinearLayout actionRow = new LinearLayout(ctx);
        actionRow.setOrientation(LinearLayout.HORIZONTAL);
        actionRow.setGravity(Gravity.END | Gravity.CENTER_VERTICAL);
        actionRow.setPadding(Math.round(10 * safeDensity), Math.round(5 * safeDensity),
                Math.round(10 * safeDensity), 0);

        TextView btnCopy = new TextView(ctx);
        btnCopy.setText("复制公式");
        btnCopy.setTextColor(mutedColor);
        btnCopy.setTextSize(10.8f);
        btnCopy.setPadding(Math.round(6 * safeDensity), Math.round(2 * safeDensity),
                Math.round(6 * safeDensity), Math.round(2 * safeDensity));
        btnCopy.setOnClickListener(v -> {
            ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(ClipData.newPlainText("ShellMind LaTeX", rawLatex));
                btnCopy.setText("已复制");
                btnCopy.postDelayed(() -> btnCopy.setText("复制公式"), 1600);
            } else {
                Toast.makeText(ctx, "复制失败", Toast.LENGTH_SHORT).show();
            }
        });
        actionRow.addView(btnCopy);

        TextView sep = new TextView(ctx);
        sep.setText("·");
        sep.setTextColor(mutedColor);
        sep.setTextSize(10.8f);
        sep.setPadding(Math.round(2 * safeDensity), 0, Math.round(2 * safeDensity), 0);
        actionRow.addView(sep);

        TextView btnZoom = new TextView(ctx);
        btnZoom.setText("放大精排");
        btnZoom.setTextColor(accentColor);
        btnZoom.setTextSize(10.8f);
        btnZoom.setTypeface(null, Typeface.BOLD);
        btnZoom.setPadding(Math.round(6 * safeDensity), Math.round(2 * safeDensity),
                Math.round(2 * safeDensity), Math.round(2 * safeDensity));
        btnZoom.setOnClickListener(v -> {
            boolean handled = MarkdownRenderer.dispatchVisualPreview(
                    ctx, MarkdownRenderer.VisualPreviewKind.LATEX_DISPLAY, rawLatex, safeTheme);
            if (!handled) {
                showNativeFormulaZoomDialog(ctx, rawLatex, safeTheme, baseSp, safeDensity);
            }
        });
        actionRow.addView(btnZoom);
        card.addView(actionRow);

        HorizontalScrollView hsv = new HorizontalScrollView(ctx);
        hsv.setHorizontalScrollBarEnabled(false);
        hsv.setFillViewport(true);
        int hPad = Math.round(12 * safeDensity);
        int vPadTop = Math.round(4 * safeDensity);
        int vPadBottom = Math.round(11 * safeDensity);
        hsv.setPadding(hPad, vPadTop, hPad, vPadBottom);

        LinearLayout linesCol = buildDisplayFormulaLinesColumn(ctx, latex, baseSp * 1.06f, textColor, safeDensity);
        hsv.addView(linesCol);
        card.addView(hsv);
        return card;
    }

    private static LinearLayout buildDisplayFormulaLinesColumn(
            Context ctx,
            String latex,
            float formulaSp,
            int textColor,
            float safeDensity
    ) {
        LinearLayout linesCol = new LinearLayout(ctx);
        linesCol.setOrientation(LinearLayout.VERTICAL);
        linesCol.setGravity(Gravity.CENTER_HORIZONTAL);
        linesCol.setLayoutParams(new HorizontalScrollView.LayoutParams(
                HorizontalScrollView.LayoutParams.WRAP_CONTENT,
                HorizontalScrollView.LayoutParams.WRAP_CONTENT
        ));

        List<DisplayLine> lines = parseDisplayLines(latex);
        if (lines.isEmpty()) {
            TextView tv = createFormulaTextView(ctx, toReadablePlainText(latex), formulaSp, textColor, safeDensity);
            linesCol.addView(tv);
        } else {
            for (int li = 0; li < lines.size(); li++) {
                DisplayLine line = lines.get(li);
                View lineView = buildDisplayLineView(ctx, line, formulaSp, textColor, safeDensity);
                if (li > 0) {
                    LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT
                    );
                    lp.topMargin = Math.round(6 * safeDensity);
                    lineView.setLayoutParams(lp);
                }
                linesCol.addView(lineView);
            }
        }
        return linesCol;
    }

    /** 原生大字号公式放大兜底弹窗（在离线 WebView 精排模块未挂接时仍提供清晰缩放与源码复制）。 */
    private static void showNativeFormulaZoomDialog(
            Context ctx,
            String rawLatex,
            ThemeManager theme,
            float baseSp,
            float density
    ) {
        if (ctx == null) return;
        try {
            Dialog dlg = new Dialog(ctx, theme.isDark
                    ? android.R.style.Theme_DeviceDefault_Dialog
                    : android.R.style.Theme_DeviceDefault_Light_Dialog);
            dlg.requestWindowFeature(Window.FEATURE_NO_TITLE);

            LinearLayout root = new LinearLayout(ctx);
            root.setOrientation(LinearLayout.VERTICAL);
            GradientDrawable bg = new GradientDrawable();
            bg.setColor(ThemeManager.parseColorSafe(theme.surface, Color.WHITE));
            bg.setStroke(Math.max(1, Math.round(0.8f * density)),
                    ThemeManager.parseColorSafe(theme.border, Color.GRAY));
            bg.setCornerRadius(Math.round(14 * density));
            root.setBackground(bg);
            int pad = Math.round(16 * density);
            root.setPadding(pad, Math.round(14 * density), pad, Math.round(14 * density));

            LinearLayout top = new LinearLayout(ctx);
            top.setOrientation(LinearLayout.HORIZONTAL);
            top.setGravity(Gravity.CENTER_VERTICAL);
            TextView title = new TextView(ctx);
            title.setText("公式放大预览");
            title.setTextColor(ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK));
            title.setTextSize(15f);
            title.setTypeface(null, Typeface.BOLD);
            title.setLayoutParams(new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
            top.addView(title);

            TextView close = new TextView(ctx);
            close.setText("关闭");
            close.setTextColor(ThemeManager.parseColorSafe(theme.textSecondary, Color.GRAY));
            close.setTextSize(13f);
            close.setPadding(Math.round(8 * density), Math.round(4 * density), 0, Math.round(4 * density));
            close.setOnClickListener(v -> dlg.dismiss());
            top.addView(close);
            root.addView(top);

            ScrollView vScroll = new ScrollView(ctx);
            LinearLayout.LayoutParams vlp = new LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
            vlp.topMargin = Math.round(12 * density);
            vlp.bottomMargin = Math.round(12 * density);
            vScroll.setLayoutParams(vlp);

            HorizontalScrollView hScroll = new HorizontalScrollView(ctx);
            hScroll.setFillViewport(true);
            int textColor = ThemeManager.parseColorSafe(theme.textPrimary, Color.BLACK);
            LinearLayout zoomed = buildDisplayFormulaLinesColumn(
                    ctx, rawLatex, Math.max(18f, baseSp * 1.35f), textColor, density);
            zoomed.setPadding(Math.round(8 * density), Math.round(12 * density),
                    Math.round(8 * density), Math.round(12 * density));
            hScroll.addView(zoomed);
            vScroll.addView(hScroll);
            root.addView(vScroll);

            TextView btnCopy = new TextView(ctx);
            btnCopy.setText("复制 LaTeX 原码");
            btnCopy.setGravity(Gravity.CENTER);
            btnCopy.setTextColor(ThemeManager.parseColorSafe(theme.accentTextHex(), textColor));
            btnCopy.setTextSize(13f);
            btnCopy.setTypeface(null, Typeface.BOLD);
            GradientDrawable copyBg = new GradientDrawable();
            copyBg.setColor(ThemeManager.parseColorSafe(theme.accentSoftHex(), Color.LTGRAY));
            copyBg.setCornerRadius(Math.round(10 * density));
            btnCopy.setBackground(copyBg);
            btnCopy.setPadding(Math.round(12 * density), Math.round(9 * density),
                    Math.round(12 * density), Math.round(9 * density));
            btnCopy.setOnClickListener(v -> {
                ClipboardManager cm = (ClipboardManager) ctx.getSystemService(Context.CLIPBOARD_SERVICE);
                if (cm != null) {
                    cm.setPrimaryClip(ClipData.newPlainText("ShellMind LaTeX", rawLatex));
                    Toast.makeText(ctx, "已复制 LaTeX 原码", Toast.LENGTH_SHORT).show();
                }
            });
            root.addView(btnCopy);

            dlg.setContentView(root);
            Window win = dlg.getWindow();
            if (win != null) {
                win.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
                win.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.WRAP_CONTENT);
            }
            dlg.show();
        } catch (Throwable ignored) {
            Toast.makeText(ctx, "公式预览暂不可用", Toast.LENGTH_SHORT).show();
        }
    }

    private static View buildDisplayLineView(
            Context ctx,
            DisplayLine line,
            float formulaSp,
            int textColor,
            float density
    ) {
        if (!line.hasStackedStructure()) {
            SpannableStringBuilder ssb = new SpannableStringBuilder();
            for (DisplaySegment seg : line.segments) {
                appendRunsToSpannable(ssb, seg.inlineRuns);
            }
            TextView tv = createFormulaTextView(ctx, ssb, formulaSp, textColor, density);
            tv.setGravity(Gravity.CENTER_HORIZONTAL);
            return tv;
        }

        LinearLayout row = new LinearLayout(ctx);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL | Gravity.CENTER_HORIZONTAL);
        row.setBaselineAligned(false);

        for (DisplaySegment seg : line.segments) {
            if (seg.type == DisplaySegment.Type.FRACTION) {
                row.addView(buildFractionView(ctx, seg, formulaSp, textColor, density));
            } else if (seg.type == DisplaySegment.Type.STACKED_ARROW) {
                row.addView(buildStackedArrowView(ctx, seg, formulaSp, textColor, density));
            } else if (seg.type == DisplaySegment.Type.CASES) {
                row.addView(buildCasesView(ctx, seg, formulaSp, textColor, density));
            } else {
                SpannableStringBuilder ssb = new SpannableStringBuilder();
                appendRunsToSpannable(ssb, seg.inlineRuns);
                if (ssb.length() > 0) {
                    row.addView(createFormulaTextView(ctx, ssb, formulaSp, textColor, density));
                }
            }
        }
        return row;
    }

    private static View buildFractionView(
            Context ctx,
            DisplaySegment frac,
            float formulaSp,
            int textColor,
            float density
    ) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        int sideMargin = Math.round(4 * density);
        colLp.setMargins(sideMargin, 0, sideMargin, 0);
        col.setLayoutParams(colLp);

        float partSp = formulaSp * 0.94f;
        int partHPad = Math.round(6 * density);
        int partVPad = Math.round(2 * density);

        SpannableStringBuilder numSsb = new SpannableStringBuilder();
        appendRunsToSpannable(numSsb, frac.numeratorRuns);
        TextView tvNum = createFormulaTextView(ctx, numSsb, partSp, textColor, density);
        tvNum.setGravity(Gravity.CENTER_HORIZONTAL);
        tvNum.setPadding(partHPad, 0, partHPad, partVPad);

        SpannableStringBuilder denSsb = new SpannableStringBuilder();
        appendRunsToSpannable(denSsb, frac.denominatorRuns);
        TextView tvDen = createFormulaTextView(ctx, denSsb, partSp, textColor, density);
        tvDen.setGravity(Gravity.CENTER_HORIZONTAL);
        tvDen.setPadding(partHPad, partVPad, partHPad, 0);

        int unspec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        tvNum.measure(unspec, unspec);
        tvDen.measure(unspec, unspec);
        int barWidth = Math.max(
                Math.round(28 * density),
                Math.max(tvNum.getMeasuredWidth(), tvDen.getMeasuredWidth())
        );

        col.addView(tvNum);

        View bar = new View(ctx);
        bar.setBackgroundColor(textColor);
        LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(
                barWidth,
                Math.max(1, Math.round(1.1f * density))
        );
        bar.setLayoutParams(barLp);
        col.addView(bar);

        col.addView(tvDen);

        return col;
    }

    private static View buildStackedArrowView(
            Context ctx,
            DisplaySegment arrowSeg,
            float formulaSp,
            int textColor,
            float density
    ) {
        LinearLayout col = new LinearLayout(ctx);
        col.setOrientation(LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER_HORIZONTAL);
        LinearLayout.LayoutParams colLp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        int sideMargin = Math.round(5 * density);
        colLp.setMargins(sideMargin, 0, sideMargin, 0);
        col.setLayoutParams(colLp);

        float labelSp = formulaSp * 0.78f;
        if (!arrowSeg.aboveRuns.isEmpty()) {
            SpannableStringBuilder aboveSsb = new SpannableStringBuilder();
            appendRunsToSpannable(aboveSsb, arrowSeg.aboveRuns);
            TextView tvAbove = createFormulaTextView(ctx, aboveSsb, labelSp, textColor, density);
            tvAbove.setGravity(Gravity.CENTER_HORIZONTAL);
            tvAbove.setPadding(Math.round(4 * density), 0, Math.round(4 * density), 0);
            col.addView(tvAbove);
        }

        TextView tvArrow = createFormulaTextView(ctx, "——" + arrowSeg.arrowSymbol, formulaSp, textColor, density);
        tvArrow.setGravity(Gravity.CENTER_HORIZONTAL);
        col.addView(tvArrow);

        if (!arrowSeg.belowRuns.isEmpty()) {
            SpannableStringBuilder belowSsb = new SpannableStringBuilder();
            appendRunsToSpannable(belowSsb, arrowSeg.belowRuns);
            TextView tvBelow = createFormulaTextView(ctx, belowSsb, labelSp, textColor, density);
            tvBelow.setGravity(Gravity.CENTER_HORIZONTAL);
            tvBelow.setPadding(Math.round(4 * density), 0, Math.round(4 * density), 0);
            col.addView(tvBelow);
        }
        return col;
    }

    private static View buildCasesView(
            Context ctx,
            DisplaySegment casesSeg,
            float formulaSp,
            int textColor,
            float density
    ) {
        LinearLayout wrap = new LinearLayout(ctx);
        wrap.setOrientation(LinearLayout.HORIZONTAL);
        wrap.setGravity(Gravity.CENTER_VERTICAL);
        wrap.setBaselineAligned(false);
        LinearLayout.LayoutParams wlp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
        );
        wlp.setMargins(Math.round(4 * density), 0, Math.round(2 * density), 0);
        wrap.setLayoutParams(wlp);

        // 左侧竖直大括号样式
        TextView brace = createFormulaTextView(ctx, "{", formulaSp * 1.45f, textColor, density);
        brace.setPadding(0, 0, Math.round(6 * density), 0);
        wrap.addView(brace);

        LinearLayout rowsCol = new LinearLayout(ctx);
        rowsCol.setOrientation(LinearLayout.VERTICAL);
        rowsCol.setGravity(Gravity.START);

        for (int i = 0; i < casesSeg.caseRows.size(); i++) {
            SpannableStringBuilder rowSsb = new SpannableStringBuilder();
            appendRunsToSpannable(rowSsb, casesSeg.caseRows.get(i));
            TextView tv = createFormulaTextView(ctx, rowSsb, formulaSp * 0.96f, textColor, density);
            tv.setGravity(Gravity.START);
            if (i > 0) {
                LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.WRAP_CONTENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                );
                lp.topMargin = Math.round(3 * density);
                tv.setLayoutParams(lp);
            }
            rowsCol.addView(tv);
        }
        wrap.addView(rowsCol);
        return wrap;
    }

    private static TextView createFormulaTextView(
            Context ctx,
            CharSequence text,
            float sizeSp,
            int textColor,
            float density
    ) {
        TextView tv = new TextView(ctx);
        tv.setText(text);
        tv.setTextColor(textColor);
        tv.setTextSize(sizeSp);
        tv.setIncludeFontPadding(true);
        tv.setLineSpacing(Math.round(2 * density), 1.0f);
        tv.setTextIsSelectable(true);
        return tv;
    }

    private static void appendRunsToSpannable(SpannableStringBuilder ssb, List<StyledRun> runs) {
        if (runs == null || runs.isEmpty()) return;
        for (StyledRun run : runs) {
            if (run.text.isEmpty()) continue;
            int start = ssb.length();
            ssb.append(run.text);
            int end = ssb.length();
            if (end <= start) continue;

            if (run.bold && run.italic) {
                ssb.setSpan(new StyleSpan(Typeface.BOLD_ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (run.bold) {
                ssb.setSpan(new StyleSpan(Typeface.BOLD), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (run.italic) {
                ssb.setSpan(new StyleSpan(Typeface.ITALIC), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }

            if (run.superscript) {
                ssb.setSpan(new SuperscriptSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new RelativeSizeSpan(SCRIPT_RELATIVE_SIZE), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            } else if (run.subscript) {
                ssb.setSpan(new SubscriptSpan(), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                ssb.setSpan(new RelativeSizeSpan(SCRIPT_RELATIVE_SIZE), start, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
            }
        }
    }

    // ==================== 界定符扫描器 ====================

    private static boolean isEscapedByBackslash(String text, int index) {
        int count = 0;
        for (int i = index - 1; i >= 0 && text.charAt(i) == '\\'; i--) {
            count++;
        }
        return (count % 2) == 1;
    }

    private static int findClosingParenMath(String text, int from) {
        int n = text.length();
        for (int i = from; i + 1 < n; i++) {
            char c = text.charAt(i);
            if (c == '\n') return -1;
            if (c == '\\') {
                if (text.charAt(i + 1) == ')') {
                    return i;
                }
                i++;
            }
        }
        return -1;
    }

    private static int findClosingBracketMath(String text, int from) {
        int n = text.length();
        for (int i = from; i + 1 < n; i++) {
            if (text.charAt(i) == '\\') {
                if (text.charAt(i + 1) == ']') {
                    return i;
                }
                i++;
            }
        }
        return -1;
    }

    private static int findClosingDoubleDollar(String text, int from) {
        int n = text.length();
        for (int i = from; i + 1 < n; i++) {
            char c = text.charAt(i);
            if (c == '\\') {
                i++;
                continue;
            }
            if (c == '$' && text.charAt(i + 1) == '$') {
                return i;
            }
        }
        return -1;
    }

    private static int findClosingSingleDollar(String text, int openIndex) {
        int n = text.length();
        int braceDepth = 0;
        for (int j = openIndex + 1; j < n; j++) {
            char c = text.charAt(j);
            if (c == '\n') return -1;
            if (c == '\\') {
                if (j + 1 < n) j++;
                continue;
            }
            if (c == '{') {
                braceDepth++;
                continue;
            }
            if (c == '}') {
                if (braceDepth > 0) braceDepth--;
                continue;
            }
            if (c == '$' && braceDepth == 0) {
                // 闭合 $ 前紧跟空白说明遇到的是新的价格/变量起始（如 $HOME 与 $HOME、$5 to $10），绝非当前公式闭合
                if (Character.isWhitespace(text.charAt(j - 1))) {
                    return -1;
                }
                // 闭合 $ 后紧跟阿拉伯数字说明是价格（如 $5-$10），绝非公式
                if (j + 1 < n && text.charAt(j + 1) >= '0' && text.charAt(j + 1) <= '9') {
                    return -1;
                }
                // 防 $HOME/$PATH 或 $USER:$GROUP 误判为行内公式
                String candidate = text.substring(openIndex + 1, j);
                if (looksLikeShellVarSequence(candidate, text, j)) {
                    return -1;
                }
                return j;
            }
        }
        return -1;
    }

    private static boolean looksLikeShellVarSequence(String candidate, String fullText, int closeIndex) {
        if (closeIndex + 1 >= fullText.length()) return false;
        char after = fullText.charAt(closeIndex + 1);
        if (!((after >= 'A' && after <= 'Z') || (after >= 'a' && after <= 'z') || after == '_')) {
            return false;
        }
        if (candidate.contains("\\") || candidate.contains("_") || candidate.contains("^") || candidate.contains("=")) {
            return false;
        }
        char last = candidate.charAt(candidate.length() - 1);
        if (last == '/' || last == ':' || last == '@' || last == '.') {
            for (int i = 0; i < candidate.length() - 1; i++) {
                char ch = candidate.charAt(i);
                if (!(Character.isLetterOrDigit(ch) || ch == '_' || ch == '/' || ch == ':' || ch == '.')) {
                    return false;
                }
            }
            return true;
        }
        return false;
    }

    // ==================== 块级多行、cases 与顶层分式切分 ====================

    private static boolean isCasesEnvName(String env) {
        return "cases".equals(env) || "dcases".equals(env) || "rcases".equals(env);
    }

    private static String stripNonCasesEnvironmentWrappers(String latex) {
        if (latex == null || latex.isEmpty()) return "";
        String s = latex;
        StringBuilder out = new StringBuilder(s.length());
        int n = s.length();
        int i = 0;
        while (i < n) {
            if (s.charAt(i) == '\\' && (s.startsWith("\\begin{", i) || s.startsWith("\\end{", i))) {
                boolean isBegin = s.startsWith("\\begin{", i);
                int nameStart = i + (isBegin ? 7 : 5);
                int nameEnd = s.indexOf('}', nameStart);
                if (nameEnd > nameStart) {
                    String env = s.substring(nameStart, nameEnd).trim();
                    if (isCasesEnvName(env)) {
                        // cases 环境保留到 DisplayLine 切分阶段做专属原生大括号排版
                        out.append(s, i, nameEnd + 1);
                        i = nameEnd + 1;
                        continue;
                    }
                    if (isBegin && ("pmatrix".equals(env) || "bmatrix".equals(env))) {
                        out.append("pmatrix".equals(env) ? "( " : "[ ");
                    } else if (!isBegin && ("pmatrix".equals(env) || "bmatrix".equals(env))) {
                        out.append("pmatrix".equals(env) ? " )" : " ]");
                    }
                    i = nameEnd + 1;
                    if (isBegin && "array".equals(env) && i < n && s.charAt(i) == '{') {
                        int colEnd = findMatchingBrace(s, i);
                        if (colEnd > i) i = colEnd + 1;
                    }
                    continue;
                }
            }
            out.append(s.charAt(i));
            i++;
        }
        return out.toString();
    }

    private static List<String> splitTopLevelLinesPreservingCases(String src) {
        List<String> lines = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int braceDepth = 0;
        int casesDepth = 0;
        int n = src.length();
        for (int i = 0; i < n; i++) {
            char c = src.charAt(i);
            if (c == '\\') {
                if (src.startsWith("\\begin{", i)) {
                    int ne = src.indexOf('}', i + 7);
                    if (ne > i + 7 && isCasesEnvName(src.substring(i + 7, ne).trim())) {
                        casesDepth++;
                        cur.append(src, i, ne + 1);
                        i = ne;
                        continue;
                    }
                } else if (src.startsWith("\\end{", i)) {
                    int ne = src.indexOf('}', i + 5);
                    if (ne > i + 5 && isCasesEnvName(src.substring(i + 5, ne).trim())) {
                        if (casesDepth > 0) casesDepth--;
                        cur.append(src, i, ne + 1);
                        i = ne;
                        continue;
                    }
                }
                if (i + 1 < n) {
                    char next = src.charAt(i + 1);
                    if (next == '\\' && braceDepth == 0 && casesDepth == 0) {
                        lines.add(cur.toString());
                        cur.setLength(0);
                        i++;
                        if (i + 1 < n && src.charAt(i + 1) == '[') {
                            int closeBracket = src.indexOf(']', i + 2);
                            if (closeBracket > i + 1) i = closeBracket;
                        }
                        continue;
                    }
                    cur.append(c).append(next);
                    i++;
                    continue;
                }
            }
            if (c == '\n' && braceDepth == 0 && casesDepth == 0) {
                lines.add(cur.toString());
                cur.setLength(0);
                continue;
            }
            if (c == '{') braceDepth++;
            else if (c == '}' && braceDepth > 0) braceDepth--;
            cur.append(c);
        }
        if (cur.length() > 0) {
            lines.add(cur.toString());
        }
        return lines;
    }

    private static List<String> splitCasesRows(String body) {
        List<String> rows = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        int braceDepth = 0;
        int n = body.length();
        for (int i = 0; i < n; i++) {
            char c = body.charAt(i);
            if (c == '\\' && i + 1 < n) {
                char next = body.charAt(i + 1);
                if (next == '\\' && braceDepth == 0) {
                    String r = cur.toString().trim();
                    if (!r.isEmpty()) rows.add(r);
                    cur.setLength(0);
                    i++;
                    if (i + 1 < n && body.charAt(i + 1) == '[') {
                        int cb = body.indexOf(']', i + 2);
                        if (cb > i + 1) i = cb;
                    }
                    continue;
                }
                cur.append(c).append(next);
                i++;
                continue;
            }
            if (c == '{') braceDepth++;
            else if (c == '}' && braceDepth > 0) braceDepth--;
            cur.append(c);
        }
        String tail = cur.toString().trim();
        if (!tail.isEmpty()) rows.add(tail);
        return rows;
    }

    private static List<DisplaySegment> parseSingleDisplayLine(String line) {
        List<DisplaySegment> segments = new ArrayList<>();
        Parser p = new Parser(line);
        List<StyledRun> curRuns = new ArrayList<>();
        StyleCtx rootCtx = new StyleCtx(false, false, false, false, false);

        while (!p.eof()) {
            // 检测顶层 \begin{cases}...\end{cases}
            if (p.src.startsWith("\\begin{", p.pos)) {
                int ne = p.src.indexOf('}', p.pos + 7);
                if (ne > p.pos + 7) {
                    String env = p.src.substring(p.pos + 7, ne).trim();
                    if (isCasesEnvName(env)) {
                        String endToken = "\\end{" + env + "}";
                        int endIdx = p.src.indexOf(endToken, ne + 1);
                        String innerBody = endIdx >= 0
                                ? p.src.substring(ne + 1, endIdx)
                                : p.src.substring(ne + 1);
                        p.pos = endIdx >= 0 ? endIdx + endToken.length() : p.len;
                        if (!curRuns.isEmpty()) {
                            segments.add(DisplaySegment.inline(mergeAndTrimRuns(curRuns)));
                            curRuns = new ArrayList<>();
                        }
                        List<String> rawCaseRows = splitCasesRows(innerBody);
                        List<List<StyledRun>> parsedRows = new ArrayList<>(rawCaseRows.size());
                        for (String rr : rawCaseRows) {
                            List<StyledRun> runs = parseInlineRuns(rr);
                            if (!runs.isEmpty()) parsedRows.add(runs);
                        }
                        if (!parsedRows.isEmpty()) {
                            segments.add(DisplaySegment.cases(parsedRows));
                        }
                        continue;
                    }
                }
            }

            if (p.peek() == '\\') {
                int saved = p.pos;
                String cmd = p.readCommandName();
                if ("frac".equals(cmd) || "dfrac".equals(cmd) || "tfrac".equals(cmd) || "cfrac".equals(cmd)) {
                    String num = p.readGroupOrAtom();
                    String den = p.readGroupOrAtom();
                    if (!curRuns.isEmpty()) {
                        segments.add(DisplaySegment.inline(mergeAndTrimRuns(curRuns)));
                        curRuns = new ArrayList<>();
                    }
                    List<StyledRun> numRuns = parseInlineRuns(num);
                    List<StyledRun> denRuns = parseInlineRuns(den);
                    segments.add(DisplaySegment.fraction(num, den, numRuns, denRuns));
                    continue;
                }
                if ("xrightarrow".equals(cmd) || "xleftarrow".equals(cmd)) {
                    String below = p.readOptionalBracketGroup();
                    String above = p.readGroupOrAtom();
                    if (!curRuns.isEmpty()) {
                        segments.add(DisplaySegment.inline(mergeAndTrimRuns(curRuns)));
                        curRuns = new ArrayList<>();
                    }
                    String arrow = "xrightarrow".equals(cmd) ? "→" : "←";
                    segments.add(DisplaySegment.stackedArrow(
                            arrow,
                            above.isEmpty() ? Collections.emptyList() : parseInlineRuns(above),
                            below.isEmpty() ? Collections.emptyList() : parseInlineRuns(below)
                    ));
                    continue;
                }
                p.pos = saved;
            }
            p.parseOneToken(curRuns, rootCtx);
        }

        if (!curRuns.isEmpty()) {
            List<StyledRun> merged = mergeAndTrimRuns(curRuns);
            if (!merged.isEmpty()) {
                segments.add(DisplaySegment.inline(merged));
            }
        }
        return segments;
    }

    // ==================== 花括号平衡递归下降解析器 ====================

    private static final class StyleCtx {
        final boolean textMode;
        final boolean italic;
        final boolean bold;
        final boolean subscript;
        final boolean superscript;

        StyleCtx(boolean textMode, boolean italic, boolean bold, boolean subscript, boolean superscript) {
            this.textMode = textMode;
            this.italic = italic;
            this.bold = bold;
            this.subscript = subscript;
            this.superscript = superscript;
        }

        StyleCtx withTextMode(boolean tm) {
            return new StyleCtx(tm, tm ? false : italic, bold, subscript, superscript);
        }

        StyleCtx withBold(boolean b, boolean keepItalic) {
            return new StyleCtx(keepItalic ? textMode : true, keepItalic && italic, b, subscript, superscript);
        }

        StyleCtx withItalic(boolean it) {
            return new StyleCtx(false, it, bold, subscript, superscript);
        }

        StyleCtx withSubscript() {
            return new StyleCtx(textMode, italic, bold, true, false);
        }

        StyleCtx withSuperscript() {
            return new StyleCtx(textMode, italic, bold, false, true);
        }
    }

    private static final class Parser {
        final String src;
        final int len;
        int pos;

        Parser(String src) {
            this.src = src != null ? src : "";
            this.len = this.src.length();
            this.pos = 0;
        }

        boolean eof() {
            return pos >= len;
        }

        char peek() {
            return src.charAt(pos);
        }

        void skipSpaces() {
            while (pos < len && Character.isWhitespace(src.charAt(pos))) {
                pos++;
            }
        }

        String readCommandName() {
            if (pos >= len || src.charAt(pos) != '\\') return "";
            pos++;
            if (pos >= len) return "";
            char first = src.charAt(pos);
            if (!Character.isLetter(first)) {
                pos++;
                return String.valueOf(first);
            }
            int start = pos;
            while (pos < len && Character.isLetter(src.charAt(pos))) {
                pos++;
            }
            return src.substring(start, pos);
        }

        String readOptionalBracketGroup() {
            int saved = pos;
            skipSpaces();
            if (pos >= len || src.charAt(pos) != '[') {
                pos = saved;
                return "";
            }
            pos++;
            int start = pos;
            int depth = 1;
            while (pos < len && depth > 0) {
                char c = src.charAt(pos);
                if (c == '\\' && pos + 1 < len) {
                    pos += 2;
                    continue;
                }
                if (c == '[') depth++;
                else if (c == ']') {
                    depth--;
                    if (depth == 0) {
                        String content = src.substring(start, pos);
                        pos++;
                        return content;
                    }
                }
                pos++;
            }
            return src.substring(start, pos);
        }

        String readGroupOrAtom() {
            skipSpaces();
            if (pos >= len) return "";
            char c = src.charAt(pos);
            if (c == '{') {
                int endBrace = findMatchingBrace(src, pos);
                if (endBrace > pos) {
                    String inner = src.substring(pos + 1, endBrace);
                    pos = endBrace + 1;
                    return inner;
                } else {
                    String inner = src.substring(pos + 1);
                    pos = len;
                    return inner;
                }
            }
            if (c == '\\') {
                int start = pos;
                String cmd = readCommandName();
                if ((TEXT_STYLE_COMMANDS.contains(cmd) || BOLD_STYLE_COMMANDS.contains(cmd)
                        || ITALIC_STYLE_COMMANDS.contains(cmd) || "ce".equals(cmd) || "pu".equals(cmd))
                        && pos < len) {
                    int beforeArg = pos;
                    skipSpaces();
                    if (pos < len && src.charAt(pos) == '{') {
                        int endBrace = findMatchingBrace(src, pos);
                        pos = endBrace > pos ? endBrace + 1 : len;
                        return src.substring(start, pos);
                    }
                    pos = beforeArg;
                }
                return src.substring(start, pos);
            }
            int cp = src.codePointAt(pos);
            int charCount = Character.charCount(cp);
            String atom = src.substring(pos, pos + charCount);
            pos += charCount;
            return atom;
        }

        void parseInto(List<StyledRun> out, StyleCtx ctx) {
            while (!eof()) {
                parseOneToken(out, ctx);
            }
        }

        void parseOneToken(List<StyledRun> out, StyleCtx ctx) {
            if (eof()) return;
            char c = peek();

            // 空白处理
            if (Character.isWhitespace(c)) {
                if (ctx.textMode) {
                    appendRun(out, " ", ctx, false);
                    pos++;
                } else {
                    skipSpaces();
                    appendSpaceIfNeeded(out, ctx);
                }
                return;
            }

            // 对齐符 &（在 aligned / cases 环境中转为清晰间距）
            if (c == '&') {
                pos++;
                if (!ctx.textMode) {
                    appendSpaceIfNeeded(out, ctx);
                } else {
                    appendRun(out, "&", ctx, false);
                }
                return;
            }

            if (c == '~') {
                pos++;
                appendRun(out, " ", ctx, false);
                return;
            }

            if (c == '{') {
                String group = readGroupOrAtom();
                if (!group.isEmpty()) {
                    new Parser(group).parseInto(out, ctx);
                }
                return;
            }
            if (c == '}') {
                pos++;
                return;
            }

            if (c == '_') {
                pos++;
                String arg = readGroupOrAtom();
                if (!arg.isEmpty()) {
                    new Parser(arg).parseInto(out, ctx.withSubscript());
                }
                return;
            }

            if (c == '^') {
                pos++;
                String arg = readGroupOrAtom();
                String trimmedArg = arg.trim();
                if (trimmedArg.isEmpty()) return;
                if ("\\circ".equals(trimmedArg) || "\\degree".equals(trimmedArg) || "°".equals(trimmedArg)) {
                    appendRun(out, "°", new StyleCtx(true, false, ctx.bold, ctx.subscript, ctx.superscript), false);
                    return;
                }
                if ("\\prime".equals(trimmedArg)) {
                    appendRun(out, "′", new StyleCtx(true, false, ctx.bold, ctx.subscript, ctx.superscript), false);
                    return;
                }
                if ("\\prime\\prime".equals(trimmedArg)) {
                    appendRun(out, "″", new StyleCtx(true, false, ctx.bold, ctx.subscript, ctx.superscript), false);
                    return;
                }
                new Parser(arg).parseInto(out, ctx.withSuperscript());
                return;
            }

            if (c == '\\') {
                handleCommand(out, ctx);
                return;
            }

            if (isAsciiLetter(c)) {
                int start = pos;
                while (pos < len && isAsciiLetter(src.charAt(pos))) {
                    pos++;
                }
                String word = src.substring(start, pos);
                boolean shouldItalic;
                if (ctx.textMode) {
                    shouldItalic = false;
                } else if (ctx.italic) {
                    shouldItalic = true;
                } else {
                    shouldItalic = word.length() == 1 && !ctx.bold;
                }
                appendRun(out, word, ctx, shouldItalic);
                return;
            }

            if (!ctx.textMode && (c == '=' || c == '<' || c == '>' || c == '+')) {
                pos++;
                appendSpacedOperator(out, String.valueOf(c), ctx, false);
                return;
            }
            if (!ctx.textMode && c == '-') {
                pos++;
                boolean unary = isUnaryMinusContext(out);
                if (unary || ctx.superscript || ctx.subscript) {
                    appendRun(out, "-", ctx, false);
                } else {
                    appendSpacedOperator(out, "-", ctx, false);
                }
                return;
            }
            if (!ctx.textMode && c == '/') {
                pos++;
                appendRun(out, "/", ctx, false);
                return;
            }

            int cp = src.codePointAt(pos);
            int cc = Character.charCount(cp);
            String chStr = src.substring(pos, pos + cc);
            pos += cc;
            appendRun(out, chStr, ctx, false);
        }

        private void handleCommand(List<StyledRun> out, StyleCtx ctx) {
            // 行内遇到 \begin{cases}...\end{cases} 也优雅展开
            if (src.startsWith("\\begin{", pos)) {
                int ne = src.indexOf('}', pos + 7);
                if (ne > pos + 7 && isCasesEnvName(src.substring(pos + 7, ne).trim())) {
                    String env = src.substring(pos + 7, ne).trim();
                    String endToken = "\\end{" + env + "}";
                    int endIdx = src.indexOf(endToken, ne + 1);
                    String innerBody = endIdx >= 0 ? src.substring(ne + 1, endIdx) : src.substring(ne + 1);
                    pos = endIdx >= 0 ? endIdx + endToken.length() : len;
                    appendRun(out, "{ ", ctx, false);
                    List<String> rows = splitCasesRows(innerBody);
                    for (int ri = 0; ri < rows.size(); ri++) {
                        if (ri > 0) appendRun(out, " ; ", ctx, false);
                        new Parser(rows.get(ri)).parseInto(out, ctx);
                    }
                    return;
                }
            }

            String cmd = readCommandName();
            if (cmd.isEmpty()) return;

            if (cmd.length() == 1 && !Character.isLetter(cmd.charAt(0))) {
                char sym = cmd.charAt(0);
                switch (sym) {
                    case '%':
                    case '&':
                    case '_':
                    case '#':
                    case '{':
                    case '}':
                    case '$':
                        appendRun(out, String.valueOf(sym), ctx, false);
                        return;
                    case ',':
                    case ';':
                    case ':':
                    case ' ':
                        appendSpaceIfNeeded(out, ctx);
                        return;
                    case '!':
                        return;
                    case '|':
                        appendRun(out, "∥", ctx, false);
                        return;
                    case '\\':
                        appendRun(out, "\n", ctx, false);
                        return;
                    default:
                        appendRun(out, String.valueOf(sym), ctx, false);
                        return;
                }
            }

            if (TRANSPARENT_COMMANDS.contains(cmd)) {
                if ("left".equals(cmd) || "right".equals(cmd)) {
                    skipSpaces();
                    if (!eof() && peek() == '.') {
                        pos++;
                    }
                }
                return;
            }

            if ("frac".equals(cmd) || "dfrac".equals(cmd) || "tfrac".equals(cmd) || "cfrac".equals(cmd)) {
                String num = readGroupOrAtom();
                String den = readGroupOrAtom();
                List<StyledRun> numRuns = parseRunsWithCtx(num, ctx);
                List<StyledRun> denRuns = parseRunsWithCtx(den, ctx);
                boolean wrapNum = needsFractionParens(runsToPlainText(numRuns));
                boolean wrapDen = needsFractionParens(runsToPlainText(denRuns));
                if (wrapNum) appendRun(out, "(", ctx, false);
                out.addAll(numRuns);
                if (wrapNum) appendRun(out, ")", ctx, false);
                appendRun(out, " / ", ctx, false);
                if (wrapDen) appendRun(out, "(", ctx, false);
                out.addAll(denRuns);
                if (wrapDen) appendRun(out, ")", ctx, false);
                return;
            }

            if ("sqrt".equals(cmd)) {
                String degree = readOptionalBracketGroup();
                String radicand = readGroupOrAtom();
                if (!degree.isEmpty()) {
                    new Parser(degree).parseInto(out, ctx.withSuperscript());
                }
                appendRun(out, "√", ctx, false);
                List<StyledRun> radRuns = parseRunsWithCtx(radicand, ctx);
                String radPlain = runsToPlainText(radRuns).trim();
                boolean simpleRad = isSimpleRadicand(radPlain);
                if (!simpleRad) appendRun(out, "(", ctx, false);
                out.addAll(radRuns);
                if (!simpleRad) appendRun(out, ")", ctx, false);
                return;
            }

            if ("xrightarrow".equals(cmd) || "xleftarrow".equals(cmd)) {
                String below = readOptionalBracketGroup();
                String above = readGroupOrAtom();
                String arrow = "xrightarrow".equals(cmd) ? "→" : "←";
                String abovePlain = toReadablePlainText(above).trim();
                String belowPlain = toReadablePlainText(below).trim();
                if (abovePlain.isEmpty() && belowPlain.isEmpty()) {
                    appendSpacedOperator(out, arrow, ctx, true);
                } else if (belowPlain.isEmpty()) {
                    appendRun(out, " —[" + abovePlain + "]" + arrow + " ", ctx, false);
                } else {
                    appendRun(out, " —[" + abovePlain + " / " + belowPlain + "]" + arrow + " ", ctx, false);
                }
                return;
            }

            if ("ce".equals(cmd)) {
                String chem = readGroupOrAtom();
                parseChemExpr(chem, ctx, out);
                return;
            }

            if ("pu".equals(cmd)) {
                String unit = readGroupOrAtom();
                parsePhysicalUnitExpr(unit, ctx, out);
                return;
            }

            if (TEXT_STYLE_COMMANDS.contains(cmd)) {
                int saved = pos;
                skipSpaces();
                if (!eof() && peek() == '{') {
                    String content = readGroupOrAtom();
                    new Parser(content).parseInto(out, ctx.withTextMode(true));
                } else {
                    pos = saved;
                }
                return;
            }

            if (BOLD_STYLE_COMMANDS.contains(cmd)) {
                int saved = pos;
                skipSpaces();
                if (!eof() && peek() == '{') {
                    String content = readGroupOrAtom();
                    boolean keepItalic = "boldsymbol".equals(cmd) || "bm".equals(cmd) || "mathbfit".equals(cmd);
                    new Parser(content).parseInto(out, ctx.withBold(true, keepItalic));
                } else {
                    pos = saved;
                }
                return;
            }

            if (ITALIC_STYLE_COMMANDS.contains(cmd)) {
                int saved = pos;
                skipSpaces();
                if (!eof() && peek() == '{') {
                    String content = readGroupOrAtom();
                    new Parser(content).parseInto(out, ctx.withItalic(true));
                } else {
                    pos = saved;
                }
                return;
            }

            if ("mathbb".equals(cmd)) {
                String content = readGroupOrAtom();
                for (int i = 0; i < content.length(); i++) {
                    char ch = content.charAt(i);
                    String mapped = BLACKBOARD_BOLD.get(ch);
                    appendRun(out, mapped != null ? mapped : String.valueOf(ch), ctx.withBold(mapped == null, false), false);
                }
                return;
            }
            if ("mathcal".equals(cmd) || "mathfrak".equals(cmd) || "mathscr".equals(cmd)) {
                String content = readGroupOrAtom();
                new Parser(content).parseInto(out, ctx.withItalic(true));
                return;
            }

            if ("hat".equals(cmd) || "widehat".equals(cmd)
                    || "bar".equals(cmd) || "overline".equals(cmd)
                    || "vec".equals(cmd) || "tilde".equals(cmd) || "widetilde".equals(cmd)
                    || "dot".equals(cmd) || "ddot".equals(cmd)) {
                String content = readGroupOrAtom();
                List<StyledRun> innerRuns = parseRunsWithCtx(content, ctx);
                String comb = accentCombiningMark(cmd);
                if (innerRuns.size() == 1 && innerRuns.get(0).text.length() == 1 && !comb.isEmpty()) {
                    StyledRun r = innerRuns.get(0);
                    out.add(new StyledRun(r.text + comb, r.italic, r.bold, r.subscript, r.superscript));
                } else {
                    out.addAll(innerRuns);
                }
                return;
            }
            if ("boxed".equals(cmd) || "underline".equals(cmd) || "cancel".equals(cmd)) {
                String content = readGroupOrAtom();
                new Parser(content).parseInto(out, ctx);
                return;
            }
            if ("color".equals(cmd) || "textcolor".equals(cmd) || "colorbox".equals(cmd)) {
                readOptionalBracketGroup(); // 丢弃可选 [RGB]/[HTML]
                readGroupOrAtom();          // 丢弃颜色名称（如 red），绝不当正文打印
                skipSpaces();
                if (!eof() && peek() == '{') {
                    String content = readGroupOrAtom();
                    new Parser(content).parseInto(out, ctx);
                }
                return;
            }
            if ("label".equals(cmd) || "hspace".equals(cmd) || "vspace".equals(cmd)
                    || "phantom".equals(cmd) || "hphantom".equals(cmd) || "vphantom".equals(cmd)) {
                readGroupOrAtom();
                if ("hspace".equals(cmd)) appendSpaceIfNeeded(out, ctx);
                return;
            }
            if ("tag".equals(cmd)) {
                String tagVal = readGroupOrAtom();
                if (!tagVal.trim().isEmpty()) {
                    appendRun(out, "  (" + toReadablePlainText(tagVal).trim() + ")", ctx, false);
                }
                return;
            }
            if ("pmod".equals(cmd)) {
                String modArg = readGroupOrAtom();
                appendRun(out, " (mod ", ctx, false);
                new Parser(modArg).parseInto(out, ctx);
                appendRun(out, ")", ctx, false);
                return;
            }
            if ("binom".equals(cmd) || "dbinom".equals(cmd) || "tbinom".equals(cmd)) {
                String a = readGroupOrAtom();
                String b = readGroupOrAtom();
                appendRun(out, "C(", ctx, false);
                new Parser(a).parseInto(out, ctx);
                appendRun(out, ", ", ctx, false);
                new Parser(b).parseInto(out, ctx);
                appendRun(out, ")", ctx, false);
                return;
            }

            if (FUNCTION_COMMANDS.contains(cmd)) {
                appendRun(out, cmd, ctx.withTextMode(true), false);
                return;
            }

            String sym = SYMBOL_COMMANDS.get(cmd);
            if (sym != null) {
                if (!ctx.textMode && SPACED_BINARY_SYMBOLS.contains(sym)) {
                    appendSpacedOperator(out, sym, ctx, false);
                } else {
                    appendRun(out, sym, ctx, false);
                }
                return;
            }

            int saved = pos;
            skipSpaces();
            if (!eof() && peek() == '{') {
                String content = readGroupOrAtom();
                new Parser(content).parseInto(out, ctx);
            } else {
                pos = saved;
            }
        }
    }

    // ==================== 化学式 \ce{...} 与物理单位 \pu{...} 解析器 ====================

    private static void parseChemExpr(String chem, StyleCtx parentCtx, List<StyledRun> out) {
        if (chem == null || chem.isEmpty()) return;
        StyleCtx chemCtx = parentCtx.withTextMode(true);
        int n = chem.length();
        int i = 0;
        boolean afterElementOrClose = false;

        while (i < n) {
            char c = chem.charAt(i);

            if (Character.isWhitespace(c)) {
                appendSpaceIfNeeded(out, chemCtx);
                afterElementOrClose = false;
                while (i < n && Character.isWhitespace(chem.charAt(i))) i++;
                continue;
            }

            // 反应箭头（支持 ->[\Delta] / ->[上][下] / <=>[上][下] / <-> / <-）
            String arrowSym = null;
            int arrowLen = 0;
            if (chem.startsWith("<=>>", i) || chem.startsWith("<<=>", i)) {
                arrowSym = "⇌";
                arrowLen = 4;
            } else if (chem.startsWith("<=>", i)) {
                arrowSym = "⇌";
                arrowLen = 3;
            } else if (chem.startsWith("<->", i)) {
                arrowSym = "↔";
                arrowLen = 3;
            } else if (chem.startsWith("->", i)) {
                arrowSym = "→";
                arrowLen = 2;
            } else if (chem.startsWith("<-", i)) {
                arrowSym = "←";
                arrowLen = 2;
            }
            if (arrowSym != null) {
                i += arrowLen;
                int[] nextPos = new int[]{i};
                String above = readBracketGroupAt(chem, nextPos[0], nextPos);
                String below = above != null ? readBracketGroupAt(chem, nextPos[0], nextPos) : null;
                i = nextPos[0];
                if (above != null && !above.trim().isEmpty()) {
                    String aboveText = formatChemCondition(above);
                    String belowText = below != null ? formatChemCondition(below) : "";
                    if (belowText.isEmpty()) {
                        appendRun(out, " —[" + aboveText + "]" + arrowSym + " ", chemCtx, false);
                    } else {
                        appendRun(out, " —[" + aboveText + " / " + belowText + "]" + arrowSym + " ", chemCtx, false);
                    }
                } else {
                    appendSpacedOperator(out, arrowSym, chemCtx, false);
                }
                afterElementOrClose = false;
                continue;
            }

            if (c == '^') {
                i++;
                int[] nextPos = new int[1];
                String arg = readChemScriptArg(chem, i, nextPos);
                i = nextPos[0];
                if (!arg.isEmpty()) {
                    new Parser(arg).parseInto(out, chemCtx.withSuperscript());
                }
                afterElementOrClose = false;
                continue;
            }

            if (c == '_') {
                i++;
                int[] nextPos = new int[1];
                String arg = readChemScriptArg(chem, i, nextPos);
                i = nextPos[0];
                if (!arg.isEmpty()) {
                    new Parser(arg).parseInto(out, chemCtx.withSubscript());
                }
                afterElementOrClose = false;
                continue;
            }

            if (c == '\\') {
                Parser sub = new Parser(chem.substring(i));
                int startLen = sub.len;
                sub.handleCommand(out, chemCtx);
                i += Math.max(1, sub.pos > 0 ? sub.pos : startLen);
                afterElementOrClose = false;
                continue;
            }

            if (c >= '0' && c <= '9') {
                int start = i;
                while (i < n && chem.charAt(i) >= '0' && chem.charAt(i) <= '9') {
                    i++;
                }
                String digits = chem.substring(start, i);
                if (afterElementOrClose) {
                    boolean followedByChargeSign = i < n && (chem.charAt(i) == '+' || chem.charAt(i) == '-')
                            && (i + 1 >= n || Character.isWhitespace(chem.charAt(i + 1))
                            || chem.charAt(i + 1) == ')' || chem.charAt(i + 1) == ']');
                    if (followedByChargeSign) {
                        char sign = chem.charAt(i);
                        i++;
                        appendRun(out, digits + sign, chemCtx.withSuperscript(), false);
                        afterElementOrClose = false;
                    } else {
                        appendRun(out, digits, chemCtx.withSubscript(), false);
                    }
                } else {
                    appendRun(out, digits, chemCtx, false);
                }
                continue;
            }

            if ((c == '+' || c == '-') && afterElementOrClose
                    && (i + 1 >= n || Character.isWhitespace(chem.charAt(i + 1))
                    || chem.charAt(i + 1) == ')' || chem.charAt(i + 1) == ']')) {
                appendRun(out, String.valueOf(c), chemCtx.withSuperscript(), false);
                afterElementOrClose = false;
                i++;
                continue;
            }

            if (c == '+') {
                appendSpacedOperator(out, "+", chemCtx, false);
                afterElementOrClose = false;
                i++;
                continue;
            }

            if (c == '{' || c == '}') {
                i++;
                continue;
            }

            appendRun(out, String.valueOf(c), chemCtx, false);
            afterElementOrClose = isAsciiLetter(c) || c == ')' || c == ']';
            i++;
        }
    }

    private static String formatChemCondition(String raw) {
        if (raw == null || raw.trim().isEmpty()) return "";
        List<StyledRun> condRuns = new ArrayList<>();
        if (raw.contains("\\")) {
            new Parser(raw.trim()).parseInto(condRuns, new StyleCtx(true, false, false, false, false));
        } else {
            parseChemExpr(raw.trim(), new StyleCtx(true, false, false, false, false), condRuns);
        }
        return runsToPlainText(mergeAndTrimRuns(condRuns)).trim();
    }

    private static String readBracketGroupAt(String s, int start, int[] outNextPos) {
        int n = s.length();
        if (start >= n || s.charAt(start) != '[') return null;
        int i = start + 1;
        int depth = 1;
        while (i < n && depth > 0) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < n) {
                i += 2;
                continue;
            }
            if (c == '[') depth++;
            else if (c == ']') {
                depth--;
                if (depth == 0) {
                    outNextPos[0] = i + 1;
                    return s.substring(start + 1, i);
                }
            }
            i++;
        }
        outNextPos[0] = n;
        return s.substring(start + 1);
    }

    /** 解析 mhchem 物理量与单位宏 \pu{...}，支持科学计数法 1.2e-3、指数 m^3 / L-1、温度 °C。 */
    private static void parsePhysicalUnitExpr(String unit, StyleCtx parentCtx, List<StyledRun> out) {
        if (unit == null || unit.isEmpty()) return;
        StyleCtx uCtx = parentCtx.withTextMode(true);
        int n = unit.length();
        int i = 0;
        boolean afterUnitLetter = false;

        while (i < n) {
            char c = unit.charAt(i);

            if (Character.isWhitespace(c)) {
                appendSpaceIfNeeded(out, uCtx);
                afterUnitLetter = false;
                while (i < n && Character.isWhitespace(unit.charAt(i))) i++;
                continue;
            }

            // 科学计数法：数字后面紧跟 e-3 / E+5 / e3
            if ((c >= '0' && c <= '9') || c == '.') {
                int numStart = i;
                while (i < n && ((unit.charAt(i) >= '0' && unit.charAt(i) <= '9') || unit.charAt(i) == '.')) {
                    i++;
                }
                String num = unit.substring(numStart, i);
                appendRun(out, num, uCtx, false);

                if (i < n && (unit.charAt(i) == 'e' || unit.charAt(i) == 'E')) {
                    int expStart = i + 1;
                    int j = expStart;
                    if (j < n && (unit.charAt(j) == '+' || unit.charAt(j) == '-')) j++;
                    int digitStart = j;
                    while (j < n && unit.charAt(j) >= '0' && unit.charAt(j) <= '9') j++;
                    if (j > digitStart) {
                        String exp = unit.substring(expStart, j);
                        if (exp.startsWith("+")) exp = exp.substring(1);
                        appendRun(out, " × 10", uCtx, false);
                        appendRun(out, exp, uCtx.withSuperscript(), false);
                        i = j;
                    }
                }
                afterUnitLetter = false;
                continue;
            }

            // 显式上标 ^3 / ^{-3} / ^\circ
            if (c == '^') {
                i++;
                if (i < n && unit.startsWith("\\circ", i)) {
                    appendRun(out, "°", uCtx, false);
                    i += 5;
                    afterUnitLetter = false;
                    continue;
                }
                int[] nextPos = new int[1];
                String arg = readChemScriptArg(unit, i, nextPos);
                i = nextPos[0];
                if (!arg.isEmpty()) {
                    if ("\\circ".equals(arg.trim()) || "°".equals(arg.trim())) {
                        appendRun(out, "°", uCtx, false);
                    } else {
                        new Parser(arg).parseInto(out, uCtx.withSuperscript());
                    }
                }
                afterUnitLetter = false;
                continue;
            }

            // 紧跟单位字母后的紧凑指数：如 L-1 -> L⁻¹、s-2 -> s⁻²、m3 -> m³
            if (afterUnitLetter && (c == '-' || (c >= '0' && c <= '9'))) {
                int start = i;
                if (c == '-') i++;
                int dStart = i;
                while (i < n && unit.charAt(i) >= '0' && unit.charAt(i) <= '9') i++;
                if (i > dStart) {
                    appendRun(out, unit.substring(start, i), uCtx.withSuperscript(), false);
                    afterUnitLetter = false;
                    continue;
                }
                i = start;
            }

            // 乘号 * 或 //（斜杠）
            if (c == '*') {
                appendSpacedOperator(out, "·", uCtx, false);
                afterUnitLetter = false;
                i++;
                continue;
            }
            if (c == '/' && i + 1 < n && unit.charAt(i + 1) == '/') {
                appendRun(out, "/", uCtx, false);
                afterUnitLetter = false;
                i += 2;
                continue;
            }

            if (c == '\\') {
                Parser sub = new Parser(unit.substring(i));
                int startLen = sub.len;
                sub.handleCommand(out, uCtx);
                i += Math.max(1, sub.pos > 0 ? sub.pos : startLen);
                afterUnitLetter = false;
                continue;
            }

            if (c == '{' || c == '}') {
                i++;
                continue;
            }

            appendRun(out, String.valueOf(c), uCtx, false);
            afterUnitLetter = isAsciiLetter(c) || c == ')';
            i++;
        }
    }

    private static String readChemScriptArg(String chem, int start, int[] outNextPos) {
        int n = chem.length();
        if (start >= n) {
            outNextPos[0] = n;
            return "";
        }
        if (chem.charAt(start) == '{') {
            int endBrace = findMatchingBrace(chem, start);
            if (endBrace > start) {
                outNextPos[0] = endBrace + 1;
                return chem.substring(start + 1, endBrace);
            }
            outNextPos[0] = n;
            return chem.substring(start + 1);
        }
        int i = start;
        while (i < n && (Character.isDigit(chem.charAt(i)) || chem.charAt(i) == '+' || chem.charAt(i) == '-')) {
            i++;
        }
        if (i == start) i = start + 1;
        outNextPos[0] = i;
        return chem.substring(start, i);
    }

    // ==================== 辅助工具 ====================

    private static List<StyledRun> parseRunsWithCtx(String latex, StyleCtx ctx) {
        List<StyledRun> out = new ArrayList<>();
        if (latex == null || latex.isEmpty()) return out;
        new Parser(latex).parseInto(out, ctx);
        return mergeAndTrimRuns(out);
    }

    private static int findMatchingBrace(String s, int openIndex) {
        if (openIndex < 0 || openIndex >= s.length() || s.charAt(openIndex) != '{') return -1;
        int depth = 1;
        int n = s.length();
        for (int i = openIndex + 1; i < n; i++) {
            char c = s.charAt(i);
            if (c == '\\' && i + 1 < n) {
                i++;
                continue;
            }
            if (c == '{') depth++;
            else if (c == '}') {
                depth--;
                if (depth == 0) return i;
            }
        }
        return -1;
    }

    private static boolean isAsciiLetter(char c) {
        return (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z');
    }

    private static String accentCombiningMark(String cmd) {
        switch (cmd) {
            case "hat":
            case "widehat":
                return "\u0302";
            case "bar":
            case "overline":
                return "\u0304";
            case "vec":
                return "\u20D7";
            case "tilde":
            case "widetilde":
                return "\u0303";
            case "dot":
                return "\u0307";
            case "ddot":
                return "\u0308";
            default:
                return "";
        }
    }

    private static void appendRun(List<StyledRun> out, String text, StyleCtx ctx, boolean italicOverride) {
        if (text == null || text.isEmpty()) return;
        StyledRun next = new StyledRun(text, italicOverride, ctx.bold, ctx.subscript, ctx.superscript);
        if (!out.isEmpty()) {
            StyledRun prev = out.get(out.size() - 1);
            if (prev.sameStyle(next)) {
                out.set(out.size() - 1, new StyledRun(
                        prev.text + next.text, prev.italic, prev.bold, prev.subscript, prev.superscript));
                return;
            }
        }
        out.add(next);
    }

    private static void appendSpaceIfNeeded(List<StyledRun> out, StyleCtx ctx) {
        if (out.isEmpty()) return;
        StyledRun last = out.get(out.size() - 1);
        if (last.text.isEmpty()) return;
        char ch = last.text.charAt(last.text.length() - 1);
        if (Character.isWhitespace(ch) || ch == '(' || ch == '[' || ch == '{') return;
        appendRun(out, " ", ctx, false);
    }

    private static void appendSpacedOperator(List<StyledRun> out, String op, StyleCtx ctx, boolean alwaysPad) {
        if (ctx.subscript || ctx.superscript) {
            appendRun(out, op, ctx, false);
            return;
        }
        boolean needLeftSpace = alwaysPad;
        if (!out.isEmpty()) {
            String prev = out.get(out.size() - 1).text;
            if (!prev.isEmpty()) {
                char lastCh = prev.charAt(prev.length() - 1);
                needLeftSpace = !Character.isWhitespace(lastCh) && lastCh != '(' && lastCh != '[' && lastCh != '{';
            }
        }
        String piece = (needLeftSpace ? " " : "") + op + " ";
        appendRun(out, piece, ctx, false);
    }

    private static boolean isUnaryMinusContext(List<StyledRun> out) {
        if (out.isEmpty()) return true;
        String lastText = out.get(out.size() - 1).text;
        for (int i = lastText.length() - 1; i >= 0; i--) {
            char ch = lastText.charAt(i);
            if (Character.isWhitespace(ch)) continue;
            return ch == '=' || ch == '(' || ch == '[' || ch == '{' || ch == ',' || ch == '+'
                    || ch == '-' || ch == '×' || ch == '·' || ch == '÷' || ch == '<' || ch == '>'
                    || ch == '≤' || ch == '≥' || ch == '≈' || ch == '≠' || ch == '→' || ch == '⇌';
        }
        return true;
    }

    private static List<StyledRun> mergeAndTrimRuns(List<StyledRun> raw) {
        if (raw == null || raw.isEmpty()) return Collections.emptyList();
        List<StyledRun> merged = new ArrayList<>(raw.size());
        for (StyledRun r : raw) {
            if (r == null || r.text.isEmpty()) continue;
            String collapsed = collapseExtraSpaces(r.text, merged.isEmpty() ? null : merged.get(merged.size() - 1));
            if (collapsed.isEmpty()) continue;
            StyledRun cleaned = new StyledRun(collapsed, r.italic, r.bold, r.subscript, r.superscript);
            if (!merged.isEmpty() && merged.get(merged.size() - 1).sameStyle(cleaned)) {
                StyledRun prev = merged.get(merged.size() - 1);
                merged.set(merged.size() - 1, new StyledRun(
                        prev.text + cleaned.text, prev.italic, prev.bold, prev.subscript, prev.superscript));
            } else {
                merged.add(cleaned);
            }
        }
        while (!merged.isEmpty()) {
            StyledRun first = merged.get(0);
            String trimmed = ltrimSpaces(first.text);
            if (trimmed.isEmpty()) {
                merged.remove(0);
            } else if (!trimmed.equals(first.text)) {
                merged.set(0, new StyledRun(trimmed, first.italic, first.bold, first.subscript, first.superscript));
                break;
            } else {
                break;
            }
        }
        while (!merged.isEmpty()) {
            int lastIdx = merged.size() - 1;
            StyledRun last = merged.get(lastIdx);
            String trimmed = rtrimSpaces(last.text);
            if (trimmed.isEmpty()) {
                merged.remove(lastIdx);
            } else if (!trimmed.equals(last.text)) {
                merged.set(lastIdx, new StyledRun(trimmed, last.italic, last.bold, last.subscript, last.superscript));
                break;
            } else {
                break;
            }
        }
        return merged;
    }

    private static String collapseExtraSpaces(String text, StyledRun prev) {
        StringBuilder sb = new StringBuilder(text.length());
        boolean prevSpace = prev != null && !prev.text.isEmpty()
                && prev.text.charAt(prev.text.length() - 1) == ' ';
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == ' ') {
                if (prevSpace) continue;
                prevSpace = true;
                sb.append(' ');
            } else {
                prevSpace = false;
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static String ltrimSpaces(String s) {
        int i = 0;
        while (i < s.length() && s.charAt(i) == ' ') i++;
        return s.substring(i);
    }

    private static String rtrimSpaces(String s) {
        int i = s.length();
        while (i > 0 && s.charAt(i - 1) == ' ') i--;
        return s.substring(0, i);
    }

    private static boolean needsFractionParens(String plain) {
        if (plain == null) return false;
        String t = plain.trim();
        if (t.length() <= 1) return false;
        if (t.startsWith("(") && t.endsWith(")")) return false;
        int depth = 0;
        for (int i = 0; i < t.length(); i++) {
            char c = t.charAt(i);
            if (c == '(' || c == '[') depth++;
            else if ((c == ')' || c == ']') && depth > 0) depth--;
            else if (depth == 0) {
                if (c == '+' || c == '=' || c == '/' || c == '×' || c == '÷' || c == '±') {
                    return true;
                }
                if (c == '-' && i > 0) {
                    return true;
                }
            }
        }
        return false;
    }

    private static boolean isSimpleRadicand(String plain) {
        if (plain == null || plain.isEmpty()) return true;
        if (plain.length() == 1) return true;
        for (int i = 0; i < plain.length(); i++) {
            char c = plain.charAt(i);
            if (!Character.isDigit(c) && c != '.') {
                return false;
            }
        }
        return true;
    }

    private static String formatInlineFractionPlain(String num, String den) {
        String n = num != null ? num.trim() : "";
        String d = den != null ? den.trim() : "";
        if (needsFractionParens(n)) n = "(" + n + ")";
        if (needsFractionParens(d)) d = "(" + d + ")";
        return n + " / " + d;
    }

    /** 将 StyledRun 列表格式化为干净纯文本（先合并连续上下标片段，支持安全 Unicode 数字上下标）。 */
    public static String runsToPlainText(List<StyledRun> runs) {
        if (runs == null || runs.isEmpty()) return "";
        StringBuilder sb = new StringBuilder();
        int n = runs.size();
        int i = 0;
        while (i < n) {
            StyledRun run = runs.get(i);
            if (run.text.isEmpty()) {
                i++;
                continue;
            }
            if (run.superscript || run.subscript) {
                boolean isSup = run.superscript;
                StringBuilder scriptBuf = new StringBuilder(run.text);
                int j = i + 1;
                while (j < n) {
                    StyledRun next = runs.get(j);
                    if ((isSup && next.superscript) || (!isSup && next.subscript)) {
                        scriptBuf.append(next.text);
                        j++;
                    } else {
                        break;
                    }
                }
                sb.append(formatScriptPlain(scriptBuf.toString(), isSup));
                i = j;
            } else {
                sb.append(run.text);
                i++;
            }
        }
        return normalizeOutputSpacing(sb.toString());
    }

    static String formatScriptPlain(String text, boolean superscript) {
        if (text == null || text.isEmpty()) return "";
        Map<Character, Character> table = superscript ? UNICODE_SUPERSCRIPT : UNICODE_SUBSCRIPT;
        StringBuilder mapped = new StringBuilder(text.length());
        boolean allMapped = true;
        for (int i = 0; i < text.length(); i++) {
            Character m = table.get(text.charAt(i));
            if (m == null) {
                allMapped = false;
                break;
            }
            mapped.append(m);
        }
        if (allMapped) {
            return mapped.toString();
        }
        if (!superscript) {
            boolean hasCjk = false;
            for (int i = 0; i < text.length(); i++) {
                if (Character.UnicodeScript.of(text.charAt(i)) == Character.UnicodeScript.HAN) {
                    hasCjk = true;
                    break;
                }
            }
            return hasCjk ? text : ("_" + text);
        }
        return text.length() == 1 ? ("^" + text) : ("^(" + text + ")");
    }

    private static String normalizeOutputSpacing(String raw) {
        if (raw == null || raw.isEmpty()) return "";
        return raw.replaceAll(" {2,}", " ")
                .replace("( ", "(")
                .replace(" )", ")")
                .trim();
    }
}
