package io.github.shellmind;

import org.junit.Test;

import java.io.File;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

/**
 * 全场景原生富文本渲染引擎（LatexMathRenderer + MarkdownRenderer + CodeSyntaxHighlighter）综合单测：
 * 1. 逐条验证机主实机截图中的全部 LaTeX 公式与混排句子零源码残留 + 顶层堆叠分数 AST；
 * 2. 验证多行 LaTeX 环境、\ce 化学式、\pu 单位、重音符、\color/\textcolor 清洗；
 * 3. 验证完整 GFM 语法（1~6 级标题、删除线、粗斜体、边界安全下划线、复选框、GitHub Alerts、表格、图片、转义、多围栏）；
 * 4. 验证白名单 HTML 标签、HTML 实体解码、以及价格/变量/比较符/泛型/代码块零误伤；
 * 5. 验证 CodeSyntaxHighlighter（多语言着色 + diff 增删行 + 超长折叠）、<think> 折叠块、toPlainSummary 与 RichVisualPreviewHook。
 */
public class LatexMathRendererTest {

    private static File resolveRepoRoot() {
        File[] candidates = {new File("."), new File(".."), new File("../..")};
        for (File c : candidates) {
            if (new File(c, "README.md").isFile()
                    && new File(c, "app/src/main/java/io/github/shellmind/MarkdownRenderer.java").isFile()) {
                return c;
            }
        }
        fail("Cannot locate ShellMind repository root");
        return new File(".");
    }

    private static String readRepoFile(String relPath) throws Exception {
        File f = new File(resolveRepoRoot(), relPath);
        assertTrue("Expected file to exist: " + f.getAbsolutePath(), f.isFile());
        return new String(Files.readAllBytes(f.toPath()), StandardCharsets.UTF_8);
    }

    // ==================== 1. 机主原截图全段真实公式与句子 ====================

    @Test
    public void screenshotRealSentencesAndFormulasRenderCleanlyWithoutRawLatex() {
        String fullReply = ""
                + "1. **算实际份数 $N$：**\n"
                + "  $$N = \\frac{m_{\\text{糖烯}}}{25.63}$$\n"
                + "代入实测值：$N = 245.0 / 25.63 = 9.56$\n"
                + "- 催化剂用量：$1.31 \\times N\\text{ mg}$\n"
                + "- 溶剂体积：$1.818 \\times N\\text{ mL}$\n"
                + "- 若测得总重 $W$，则单份为 **$W / N$ 克**。";

        List<MarkdownRenderer.Block> blocks = MarkdownRenderer.parseBlocks(fullReply);
        assertEquals(3, blocks.size());
        assertEquals(MarkdownRenderer.BlockType.PROSE, blocks.get(0).type);
        assertEquals(MarkdownRenderer.BlockType.DISPLAY_MATH, blocks.get(1).type);
        assertEquals(MarkdownRenderer.BlockType.PROSE, blocks.get(2).type);

        // 校验块级公式堆叠分数 AST：N = [分子 m+下标糖烯 / 分母 25.63]
        String displayLatex = blocks.get(1).content;
        assertEquals("N = \\frac{m_{\\text{糖烯}}}{25.63}", displayLatex);
        List<LatexMathRenderer.DisplaySegment> segs = LatexMathRenderer.parseDisplaySegments(displayLatex);
        assertEquals(2, segs.size());
        assertEquals(LatexMathRenderer.DisplaySegment.Type.INLINE, segs.get(0).type);
        assertEquals("N =", segs.get(0).toReadableText());
        assertEquals(LatexMathRenderer.DisplaySegment.Type.FRACTION, segs.get(1).type);

        LatexMathRenderer.DisplaySegment frac = segs.get(1);
        assertEquals(2, frac.numeratorRuns.size());
        assertEquals("m", frac.numeratorRuns.get(0).text);
        assertTrue(frac.numeratorRuns.get(0).italic);
        assertFalse(frac.numeratorRuns.get(0).subscript);
        assertEquals("糖烯", frac.numeratorRuns.get(1).text);
        assertTrue(frac.numeratorRuns.get(1).subscript);
        assertFalse(frac.numeratorRuns.get(1).italic);

        assertEquals(1, frac.denominatorRuns.size());
        assertEquals("25.63", frac.denominatorRuns.get(0).text);
        assertFalse(frac.denominatorRuns.get(0).italic);

        // 逐条检验所有行内句子
        assertEquals("算实际份数 N：", MarkdownRenderer.renderInlineToPlainText("**算实际份数 $N$：**"));
        assertEquals("N = 245.0 / 25.63 = 9.56",
                MarkdownRenderer.renderInlineToPlainText("$N = 245.0 / 25.63 = 9.56$"));
        assertEquals("1.31 × N mg",
                MarkdownRenderer.renderInlineToPlainText("$1.31 \\times N\\text{ mg}$"));
        assertEquals("1.818 × N mL",
                MarkdownRenderer.renderInlineToPlainText("$1.818 \\times N\\text{ mL}$"));
        assertEquals("W", MarkdownRenderer.renderInlineToPlainText("$W$"));
        assertEquals("W / N 克", MarkdownRenderer.renderInlineToPlainText("**$W / N$ 克**"));

        // 检验单字母斜体与正体单位区分
        List<LatexMathRenderer.StyledRun> catRuns = LatexMathRenderer.parseInlineRuns("1.31 \\times N\\text{ mg}");
        boolean foundItalicN = false;
        boolean foundUprightMg = false;
        for (LatexMathRenderer.StyledRun r : catRuns) {
            if ("N".equals(r.text) && r.italic) foundItalicN = true;
            if (r.text.contains("mg") && !r.italic) foundUprightMg = true;
        }
        assertTrue("Variable N should be italic", foundItalicN);
        assertTrue("Unit mg inside \\text{} should stay upright", foundUprightMg);

        // 整篇输出零 LaTeX 源码残留
        String plain = MarkdownRenderer.renderMarkdownToPlainText(fullReply);
        assertFalse(plain.contains("$"));
        assertFalse(plain.contains("\\frac"));
        assertFalse(plain.contains("\\text"));
        assertFalse(plain.contains("\\times"));
        assertFalse(plain.contains("{"));
        assertFalse(plain.contains("}"));
        assertTrue(plain.contains("算实际份数 N："));
        assertTrue(plain.contains("N = m糖烯 / 25.63"));
        assertTrue(plain.contains("1.31 × N mg"));
        assertTrue(plain.contains("1.818 × N mL"));
        assertTrue(plain.contains("W / N 克"));
    }

    // ==================== 2. 科研化学公式、多行环境、\ce / \pu / 重音 / 颜色 ====================

    @Test
    public void scientificLatexChemistryUnitsEnvironmentsAndAccents() {
        assertEquals("mol/m³", LatexMathRenderer.toReadablePlainText("\\mathrm{mol/m^3}"));
        assertEquals("C_V", LatexMathRenderer.toReadablePlainText("C_V"));
        assertEquals("10⁻⁵", LatexMathRenderer.toReadablePlainText("10^{-5}"));
        assertEquals("37°C", LatexMathRenderer.toReadablePlainText("37^\\circ\\text{C}"));
        assertEquals("α + β = Δ", LatexMathRenderer.toReadablePlainText("\\alpha + \\beta = \\Delta"));
        assertEquals("A ⇌ B", LatexMathRenderer.toReadablePlainText("A \\rightleftharpoons B"));
        assertEquals("1 / (1 + e^(-x))",
                LatexMathRenderer.runsToPlainText(LatexMathRenderer.parseInlineRuns("\\frac{1}{1 + e^{-x}}")));
        assertEquals("³√8 + √(a² + b²)",
                LatexMathRenderer.toReadablePlainText("\\sqrt[3]{8} + \\sqrt{a^2 + b^2}"));
        assertEquals("A —[Pd/C / H₂]→ B",
                LatexMathRenderer.toReadablePlainText("A \\xrightarrow[H_2]{\\text{Pd/C}} B"));

        // 化学宏 \ce 与物理单位宏 \pu
        assertEquals("H₂O", LatexMathRenderer.toReadablePlainText("\\ce{H2O}"));
        assertEquals("Cu²⁺", LatexMathRenderer.toReadablePlainText("\\ce{Cu^{2+}}"));
        assertEquals("Fe₂O₃", LatexMathRenderer.toReadablePlainText("\\ce{Fe2O3}"));
        assertEquals("A + B —[Δ]→ C", LatexMathRenderer.toReadablePlainText("\\ce{A + B ->[\\Delta] C}"));
        assertEquals("25.63 mg", LatexMathRenderer.toReadablePlainText("\\pu{25.63 mg}"));
        assertEquals("1.2 × 10⁻³ mol/L", LatexMathRenderer.toReadablePlainText("\\pu{1.2e-3 mol/L}"));
        assertEquals("J mol⁻¹ K⁻¹", LatexMathRenderer.toReadablePlainText("\\pu{J mol-1 K-1}"));

        // 重音符与分式变体
        assertEquals("x\u0302", LatexMathRenderer.toReadablePlainText("\\hat{x}"));
        assertEquals("x\u0304", LatexMathRenderer.toReadablePlainText("\\overline{x}"));
        assertEquals("v\u20D7", LatexMathRenderer.toReadablePlainText("\\vec{v}"));
        assertEquals("x\u0303", LatexMathRenderer.toReadablePlainText("\\tilde{x}"));
        assertEquals("x\u0307", LatexMathRenderer.toReadablePlainText("\\dot{x}"));
        assertEquals("a / b", LatexMathRenderer.toReadablePlainText("\\dfrac{a}{b}"));

        // \color / \textcolor 剥离颜色名，绝不把 red 当正文打印
        String colored = LatexMathRenderer.toReadablePlainText("\\textcolor{red}{关键结论} + \\color{blue} x");
        assertTrue(colored.contains("关键结论"));
        assertTrue(colored.contains("x"));
        assertFalse(colored.contains("red"));
        assertFalse(colored.contains("blue"));

        // 多行 aligned 环境清洗 &、\\、\nonumber、\tag
        String alignedMd = "\\begin{align*}\n"
                + "a &= b + c \\nonumber \\\\\n"
                + "d &= e + f \\tag{1}\n"
                + "\\end{align*}";
        List<MarkdownRenderer.Block> alignBlocks = MarkdownRenderer.parseBlocks(alignedMd);
        assertEquals(1, alignBlocks.size());
        assertEquals(MarkdownRenderer.BlockType.DISPLAY_MATH, alignBlocks.get(0).type);
        String alignPlain = LatexMathRenderer.toReadablePlainText(alignBlocks.get(0).content);
        assertFalse(alignPlain.contains("\\begin"));
        assertFalse(alignPlain.contains("&"));
        assertFalse(alignPlain.contains("\\nonumber"));
        assertTrue(alignPlain.contains("a = b + c"));
        assertTrue(alignPlain.contains("d = e + f"));
        assertTrue(alignPlain.contains("(1)"));

        // \begin{cases} 分段条件节点
        String casesLatex = "f(x) = \\begin{cases} x, & x \\ge 0 \\\\ -x, & x < 0 \\end{cases}";
        List<LatexMathRenderer.DisplaySegment> caseSegs = LatexMathRenderer.parseDisplaySegments(casesLatex);
        assertEquals(2, caseSegs.size());
        assertEquals(LatexMathRenderer.DisplaySegment.Type.CASES, caseSegs.get(1).type);
        assertEquals(2, caseSegs.get(1).caseRows.size());
        String casesPlain = LatexMathRenderer.toReadablePlainText(casesLatex);
        assertTrue(casesPlain.contains("{"));
        assertTrue(casesPlain.contains("x ≥ 0"));
        assertTrue(casesPlain.contains("-x"));
        assertFalse(casesPlain.contains("\\begin"));
        assertFalse(casesPlain.contains("&"));

        // 段中内嵌 $$...$$ 与 \(...\) 及 \[...\]
        assertEquals("按公式 N = m / 25.63 计算，且 a × b",
                MarkdownRenderer.renderInlineToPlainText("按公式 $$N = \\frac{m}{25.63}$$ 计算，且 \\(a \\times b\\)"));
        List<MarkdownRenderer.Block> bracketBlocks = MarkdownRenderer.parseBlocks("\\[\nE = mc^2\n\\]");
        assertEquals(1, bracketBlocks.size());
        assertEquals(MarkdownRenderer.BlockType.DISPLAY_MATH, bracketBlocks.get(0).type);
        assertEquals("E = mc²", LatexMathRenderer.toReadablePlainText(bracketBlocks.get(0).content));
    }

    // ==================== 3. 安全守卫：价格、变量、比较符、泛型、下划线与代码块零误伤 ====================

    @Test
    public void guardsPreservePricesShellVarsComparisonsGenericsUnderscoresAndCode() {
        // 价格、转义 \$ 与 Shell 变量绝不误判为公式
        assertEquals("预算 $100 左右", MarkdownRenderer.renderInlineToPlainText("预算 $100 左右"));
        assertEquals("价格 $100 到 $200", MarkdownRenderer.renderInlineToPlainText("价格 \\$100 到 \\$200"));
        assertEquals("区间 $5 to $10 合适", MarkdownRenderer.renderInlineToPlainText("区间 $5 to $10 合适"));
        assertEquals("目录 $HOME 与 $HOME/$PATH",
                MarkdownRenderer.renderInlineToPlainText("目录 $HOME 与 $HOME/$PATH"));

        // 比较符与 Java 泛型绝不被 HTML 清洗误删
        assertEquals("条件 a < b && c > d 且 List<String> 和 Map<String, Integer>",
                MarkdownRenderer.renderInlineToPlainText("条件 a < b && c > d 且 List<String> 和 Map<String, Integer>"));

        // 代码标识符下划线不被斜体/粗体误伤，但边界安全 _斜体_ 与 __粗体__ 生效
        assertEquals("变量 foo_bar_baz 和 __init__ 保持原样，而 斜体 与 粗体 生效",
                MarkdownRenderer.renderInlineToPlainText("变量 foo_bar_baz 和 __init__ 保持原样，而 _斜体_ 与 __粗体__ 生效"));

        // 行内代码与三类代码围栏（``` / ```` / ~~~）内一切公式和 HTML 均原样保留
        assertEquals("代码 $x$ 和 H<sub>2</sub>O 和 &times; 均不转义",
                MarkdownRenderer.renderInlineToPlainText("代码 `$x$` 和 `H<sub>2</sub>O` 和 `&times;` 均不转义"));

        String fenced = "```python\n"
                + "price = \"$x$\"\n"
                + "html = \"<span abbr='PALS'>PALS</span>\"\n"
                + "```\n"
                + "~~~bash\n"
                + "echo $HOME $$N$$\n"
                + "~~~\n"
                + "````markdown\n"
                + "```java\nint x = 1;\n```\n"
                + "````";
        List<MarkdownRenderer.Block> blocks = MarkdownRenderer.parseBlocks(fenced);
        assertEquals(3, blocks.size());
        assertEquals(MarkdownRenderer.BlockType.CODE, blocks.get(0).type);
        assertTrue(blocks.get(0).content.contains("\"$x$\""));
        assertTrue(blocks.get(0).content.contains("<span abbr='PALS'>"));
        assertEquals("bash", blocks.get(1).codeLang);
        assertTrue(blocks.get(1).content.contains("$$N$$"));
        assertEquals("markdown", blocks.get(2).codeLang);
        assertTrue(blocks.get(2).content.contains("```java"));
    }

    // ==================== 4. 完整 GFM（标题/删除线/复选框/Alerts/表格/图片/转义/carousel） ====================

    @Test
    public void fullGfmHeadingsListsAlertsTablesImagesEscapesAndCarousel() {
        String md = ""
                + "#### 四级实验标题\n"
                + "###### 六级补充说明\n"
                + "- [ ] 未完成测试\n"
                + "  - [x] 已完成子项 ~~旧参数~~ ***重点***\n"
                + "> [!WARNING]\n"
                + "> 反应放热，请控温在 $0^\\circ\\text{C}$ 以下。\n"
                + "> 严禁密闭加热。\n\n"
                + "| 试剂 | 用量 | 备注 |\n"
                + "|:---|:---:|---:|\n"
                + "| 糖烯 | $m_{\\text{糖烯}}$ | $|x| < 1$<br><span abbr=\"PALS\" title=\"正电子\">PALS</span> |\n"
                + "| 催化剂 | **$1.31 \\times N\\text{ mg}$** | 见 [notes.md](file:///C:/a/notes.md) |\n\n"
                + "图见 ![反应路线](https://example.org/scheme.png) 与 <https://example.org/guide>。\n"
                + "转义验证：\\*不是斜体\\* \\#不是标题 \\~不是删除线\n"
                + "````carousel\n"
                + "第一页内容\n"
                + "<!-- slide -->\n"
                + "第二页内容\n"
                + "````";

        List<MarkdownRenderer.Block> blocks = MarkdownRenderer.parseBlocks(md);
        MarkdownRenderer.Block quoteBlock = null;
        MarkdownRenderer.Block tableBlock = null;
        for (MarkdownRenderer.Block b : blocks) {
            if (b.type == MarkdownRenderer.BlockType.QUOTE) quoteBlock = b;
            if (b.type == MarkdownRenderer.BlockType.TABLE) tableBlock = b;
        }
        assertNotNull("GitHub Alert quote block must be parsed", quoteBlock);
        assertEquals(MarkdownRenderer.AlertType.WARNING, quoteBlock.alertType);
        assertEquals("注意", quoteBlock.alertType.zhLabel);
        assertTrue(quoteBlock.content.contains("严禁密闭加热"));
        assertFalse(quoteBlock.content.contains("[!WARNING]"));

        assertNotNull("Markdown table must be parsed", tableBlock);
        assertEquals(3, tableBlock.table.headers.size());
        assertEquals(MarkdownRenderer.TableAlign.LEFT, tableBlock.table.alignments.get(0));
        assertEquals(MarkdownRenderer.TableAlign.CENTER, tableBlock.table.alignments.get(1));
        assertEquals(MarkdownRenderer.TableAlign.RIGHT, tableBlock.table.alignments.get(2));
        assertEquals(2, tableBlock.table.rows.size());
        // 验证 $|x| < 1$ 中的竖线没有误拆表格列
        assertEquals(3, tableBlock.table.rows.get(0).size());
        assertEquals("|x| < 1\nPALS",
                MarkdownRenderer.renderInlineToPlainText(tableBlock.table.rows.get(0).get(2)));
        assertEquals("1.31 × N mg",
                MarkdownRenderer.renderInlineToPlainText(tableBlock.table.rows.get(1).get(1)));
        assertEquals("见 notes.md",
                MarkdownRenderer.renderInlineToPlainText(tableBlock.table.rows.get(1).get(2)));

        String plain = MarkdownRenderer.renderMarkdownToPlainText(md);
        assertTrue(plain.contains("四级实验标题"));
        assertTrue(plain.contains("六级补充说明"));
        assertFalse(plain.contains("####"));
        assertFalse(plain.contains("######"));
        assertTrue(plain.contains("☐ 未完成测试"));
        assertTrue(plain.contains("☑ 已完成子项 旧参数 重点"));
        assertFalse(plain.contains("~~"));
        assertTrue(plain.contains("[注意]"));
        assertTrue(plain.contains("0°C"));
        assertTrue(plain.contains("[图片：反应路线]"));
        assertFalse(plain.contains("!["));
        assertFalse(plain.contains("file:///"));
        assertTrue(plain.contains("https://example.org/guide"));
        assertTrue(plain.contains("*不是斜体* #不是标题 ~不是删除线"));
        assertTrue(plain.contains("第一页内容"));
        assertTrue(plain.contains("第二页内容"));
        assertFalse(plain.contains("<!-- slide -->"));
        assertFalse(plain.contains("````"));
    }

    // ==================== 5. 白名单 HTML 标签与 HTML 实体解码 ====================

    @Test
    public void safeHtmlTagsAndEntitiesDecodeCleanly() {
        String htmlLine = "采用 <span abbr=\"PALS\" title=\"Positron Annihilation Lifetime Spectroscopy｜正电子湮灭寿命谱\">PALS</span> "
                + "测得 H<sub>2</sub>O 与 fac-Ir(ppy)<sub>3</sub> 及 Cu<sup>2+</sup>（10<sup>-3</sup>），"
                + "<b>粗</b> <i>斜</i> <u>下划</u> <del>删</del> <mark>亮</mark> "
                + "<a href=\"https://example.org/paper\">论文</a><!-- 隐藏注释 -->"
                + " 实体：2&times;3&divide;6&plusmn;0.1&deg;C &micro;m &rarr;&larr;&harr; &le;&ge;&ne;&approx; &alpha;&Delta; &#8594;&#x2192;&mdash;&hellip;";

        String out = MarkdownRenderer.renderInlineToPlainText(htmlLine);
        assertFalse(out.contains("<span"));
        assertFalse(out.contains("<sub>"));
        assertFalse(out.contains("<sup>"));
        assertFalse(out.contains("隐藏注释"));
        assertFalse(out.contains("&times;"));
        assertFalse(out.contains("&#x2192;"));
        assertTrue(out.contains("采用 PALS 测得 H₂O 与 fac-Ir(ppy)₃ 及 Cu²⁺（10⁻³）"));
        assertTrue(out.contains("粗 斜 下划 删 亮 论文"));
        assertTrue(out.contains("2×3÷6±0.1°C µm →←↔ ≤≥≠≈ αΔ →→—…"));

        String detailsMd = "<details>\n<summary>点击查看核磁数据</summary>\nδ 7.26 (s, 1H)\n</details>";
        String detailsPlain = MarkdownRenderer.renderMarkdownToPlainText(detailsMd);
        assertFalse(detailsPlain.contains("<details>"));
        assertFalse(detailsPlain.contains("<summary>"));
        assertTrue(detailsPlain.contains("▸ 点击查看核磁数据"));
        assertTrue(detailsPlain.contains("δ 7.26 (s, 1H)"));
    }

    // ==================== 6. CodeSyntaxHighlighter、Diff、<think> 折叠与 RichVisualPreviewHook ====================

    @Test
    public void codeSyntaxHighlighterDiffCollapseThinkAndPreviewHook() {
        // Java 语法高亮 Token
        List<CodeSyntaxHighlighter.HighlightToken> javaToks = CodeSyntaxHighlighter.tokenize(
                "java", "@Override\npublic int add(String a) { // sum\n  return 42;\n}");
        boolean hasAnn = false, hasKw = false, hasType = false, hasCmt = false, hasNum = false;
        for (CodeSyntaxHighlighter.HighlightToken t : javaToks) {
            if (t.type == CodeSyntaxHighlighter.TokenType.TYPE_OR_ANNOTATION) hasAnn = true;
            if (t.type == CodeSyntaxHighlighter.TokenType.KEYWORD) hasKw = true;
            if (t.type == CodeSyntaxHighlighter.TokenType.COMMENT) hasCmt = true;
            if (t.type == CodeSyntaxHighlighter.TokenType.NUMBER) hasNum = true;
            if (t.type == CodeSyntaxHighlighter.TokenType.TYPE_OR_ANNOTATION) hasType = true;
        }
        assertTrue(hasAnn && hasKw && hasType && hasCmt && hasNum);

        // JSON 属性键 vs 字符串值
        List<CodeSyntaxHighlighter.HighlightToken> jsonToks = CodeSyntaxHighlighter.tokenize(
                "json", "{\"status\": \"ok\", \"count\": 10, \"flag\": true}");
        boolean hasPropKey = false, hasStr = false, hasBoolKw = false;
        for (CodeSyntaxHighlighter.HighlightToken t : jsonToks) {
            if (t.type == CodeSyntaxHighlighter.TokenType.PROPERTY_KEY) hasPropKey = true;
            if (t.type == CodeSyntaxHighlighter.TokenType.STRING) hasStr = true;
            if (t.type == CodeSyntaxHighlighter.TokenType.KEYWORD) hasBoolKw = true;
        }
        assertTrue(hasPropKey && hasStr && hasBoolKw);

        // Bash / PowerShell / Python / SQL / XML / Rust / Go / C 均能产出有效 Token
        assertFalse(CodeSyntaxHighlighter.tokenize("python", "def f(x): # c\n  return 'hi'").isEmpty());
        assertFalse(CodeSyntaxHighlighter.tokenize("bash", "export PATH=$HOME/bin # env").isEmpty());
        assertFalse(CodeSyntaxHighlighter.tokenize("powershell", "Get-ChildItem $env:HOME").isEmpty());
        assertFalse(CodeSyntaxHighlighter.tokenize("sql", "SELECT count FROM users WHERE id = 1 -- ok").isEmpty());
        assertFalse(CodeSyntaxHighlighter.tokenize("xml", "<root id=\"1\"><!-- ok --></root>").isEmpty());
        assertFalse(CodeSyntaxHighlighter.tokenize("rust", "#[derive(Debug)]\npub fn main() {}").isEmpty());
        assertFalse(CodeSyntaxHighlighter.tokenize("go", "func main() { return }").isEmpty());
        assertFalse(CodeSyntaxHighlighter.tokenize("c", "#include <stdio.h>\nint main() { return 0; }").isEmpty());

        // Diff 逐行分类
        assertTrue(CodeSyntaxHighlighter.isDiffLanguage("diff"));
        assertTrue(CodeSyntaxHighlighter.isDiffLanguage("patch"));
        String diff = "diff --git a/A.java b/A.java\n"
                + "--- a/A.java\n"
                + "+++ b/A.java\n"
                + "@@ -1,2 +1,2 @@\n"
                + "-int oldVal = 1;\n"
                + "+int newVal = 2;\n"
                + " return;";
        List<CodeSyntaxHighlighter.DiffLine> dLines = CodeSyntaxHighlighter.parseDiffLines(diff);
        assertEquals(7, dLines.size());
        assertEquals(CodeSyntaxHighlighter.DiffLineKind.META, dLines.get(0).kind);
        assertEquals(CodeSyntaxHighlighter.DiffLineKind.META, dLines.get(1).kind);
        assertEquals(CodeSyntaxHighlighter.DiffLineKind.META, dLines.get(2).kind);
        assertEquals(CodeSyntaxHighlighter.DiffLineKind.HUNK, dLines.get(3).kind);
        assertEquals(CodeSyntaxHighlighter.DiffLineKind.DEL, dLines.get(4).kind);
        assertEquals(CodeSyntaxHighlighter.DiffLineKind.ADD, dLines.get(5).kind);
        assertEquals(CodeSyntaxHighlighter.DiffLineKind.CONTEXT, dLines.get(6).kind);

        // 超长代码行统计与前 16 行截断
        StringBuilder longCode = new StringBuilder();
        for (int i = 1; i <= 25; i++) {
            if (i > 1) longCode.append('\n');
            longCode.append("line ").append(i);
        }
        assertEquals(25, CodeSyntaxHighlighter.countLines(longCode.toString()));
        String preview16 = CodeSyntaxHighlighter.takeFirstLines(longCode.toString(), 16);
        assertEquals(16, CodeSyntaxHighlighter.countLines(preview16));
        assertTrue(preview16.endsWith("line 16"));

        // 可视化预览语言识别
        assertEquals(MarkdownRenderer.VisualPreviewKind.MERMAID,
                CodeSyntaxHighlighter.resolveVisualPreviewKind("mermaid"));
        assertEquals(MarkdownRenderer.VisualPreviewKind.SVG,
                CodeSyntaxHighlighter.resolveVisualPreviewKind("svg"));
        assertEquals(MarkdownRenderer.VisualPreviewKind.HTML,
                CodeSyntaxHighlighter.resolveVisualPreviewKind("html"));
        assertNull(CodeSyntaxHighlighter.resolveVisualPreviewKind("java"));

        // <think> 与流式未闭合 <thought> 折叠块解析
        String withThink = "<think>\n先算份数 $N = 9.56$\n</think>\n**结论**：称取 $1.31 \\times N\\text{ mg}$";
        List<MarkdownRenderer.Block> thinkBlocks = MarkdownRenderer.parseBlocks(withThink);
        assertEquals(2, thinkBlocks.size());
        assertEquals(MarkdownRenderer.BlockType.THINK, thinkBlocks.get(0).type);
        assertFalse(thinkBlocks.get(0).streamingOpen);
        assertTrue(thinkBlocks.get(0).content.contains("$N = 9.56$"));
        assertEquals(MarkdownRenderer.BlockType.PROSE, thinkBlocks.get(1).type);

        // 首页单行摘要 toPlainSummary 自动跳过 <think> 并净化公式/Markdown
        String summary = MarkdownRenderer.toPlainSummary(withThink);
        assertEquals("结论：称取 1.31 × N mg", summary);
        assertFalse(summary.contains("先算份数"));
        assertFalse(summary.contains("**"));
        assertFalse(summary.contains("$"));

        // 流式尚未闭合 <thought> 容错
        List<MarkdownRenderer.Block> streamingThink = MarkdownRenderer.parseBlocks("<thought>\n正在推导步骤 1...");
        assertEquals(1, streamingThink.size());
        assertEquals(MarkdownRenderer.BlockType.THINK, streamingThink.get(0).type);
        assertTrue(streamingThink.get(0).streamingOpen);
        assertEquals("思考中…", MarkdownRenderer.toPlainSummary("<thought>\n正在推导步骤 1..."));

        // RichVisualPreviewHook 挂接与恢复
        MarkdownRenderer.RichVisualPreviewHook prevHook = MarkdownRenderer.getRichVisualPreviewHook();
        try {
            AtomicReference<MarkdownRenderer.VisualPreviewKind> capturedKind = new AtomicReference<>();
            AtomicReference<String> capturedSrc = new AtomicReference<>();
            MarkdownRenderer.setRichVisualPreviewHook((ctx, kind, source, theme) -> {
                capturedKind.set(kind);
                capturedSrc.set(source);
                return true;
            });
            assertNotNull(MarkdownRenderer.getRichVisualPreviewHook());
            assertTrue(MarkdownRenderer.getRichVisualPreviewHook().openPreview(
                    null, MarkdownRenderer.VisualPreviewKind.MERMAID, "graph TD; A-->B;", ThemeManager.lightPalette()));
            assertEquals(MarkdownRenderer.VisualPreviewKind.MERMAID, capturedKind.get());
            assertEquals("graph TD; A-->B;", capturedSrc.get());
        } finally {
            MarkdownRenderer.setRichVisualPreviewHook(prevHook);
        }
    }

    // ==================== 7. 全 App 渲染链路收口与零彩色 Emoji 守卫 ====================

    @Test
    public void allAppTextPagesWiredToMarkdownRendererAndNewEnginesContainZeroColorEmoji() throws Exception {
        String turnReplySrc = readRepoFile("app/src/main/java/io/github/shellmind/TurnReplyActivity.java");
        String reportSrc = readRepoFile("app/src/main/java/io/github/shellmind/DesktopReportActivity.java");
        String paneSrc = readRepoFile("app/src/main/java/io/github/shellmind/RemoteConversationPane.java");
        String viewsSrc = readRepoFile("app/src/main/java/io/github/shellmind/MobileRedesignViews.java");
        String switcherSrc = readRepoFile("app/src/main/java/io/github/shellmind/QuickSpaceSwitcherSheet.java");
        String chatSrc = readRepoFile("app/src/main/java/io/github/shellmind/RemoteCodexChat.java");
        String latexSrc = readRepoFile("app/src/main/java/io/github/shellmind/LatexMathRenderer.java");
        String highlightSrc = readRepoFile("app/src/main/java/io/github/shellmind/CodeSyntaxHighlighter.java");

        assertTrue(turnReplySrc.contains("MarkdownRenderer.renderInto("));
        assertTrue(reportSrc.contains("MarkdownRenderer.renderInto("));
        assertTrue(paneSrc.contains("MarkdownRenderer.renderInto("));
        assertTrue(viewsSrc.contains("MarkdownRenderer.toPlainSummary("));
        assertTrue(switcherSrc.contains("MarkdownRenderer.toPlainSummary("));
        assertTrue(chatSrc.contains("MarkdownRenderer.toPlainSummary("));

        assertFalse("LatexMathRenderer.java must have zero color emoji", MonoIcons.containsColorEmoji(latexSrc));
        assertFalse("CodeSyntaxHighlighter.java must have zero color emoji", MonoIcons.containsColorEmoji(highlightSrc));
        assertEquals(61, BuildConfig.VERSION_CODE);
        assertEquals("4.7.2", BuildConfig.VERSION_NAME);
    }
}
