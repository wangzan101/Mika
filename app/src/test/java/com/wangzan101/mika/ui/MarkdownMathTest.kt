package com.wangzan101.mika.ui

import androidx.compose.ui.text.font.FontStyle
import com.wangzan101.mika.ui.math.AccentKind
import com.wangzan101.mika.ui.math.MathNode
import com.wangzan101.mika.ui.math.MathParser
import com.wangzan101.mika.ui.viewer.findInBlocks
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarkdownMathTest {
    private val d = "$"

    @Test
    fun blockMathDelimitersProduceMathBlocks() {
        val md = """
            前文说明。

            $$
            \sum_{i=1}^{n} i^2 = \frac{n(n+1)(2n+1)}{6}
            $$

            中间文字。

            \[
            x = \frac{-b \pm \sqrt{b^2 - 4ac}}{2a}
            \]

            后文说明。
        """.trimIndent()

        val blocks = MarkdownModel.parse(md)
        assertEquals(5, blocks.size)
        assertEquals("前文说明。", (blocks[0] as MdBlock.Para).text.text)
        val sumBlock = blocks[1] as MdBlock.Math
        assertTrue(sumBlock.raw.contains("\\sum_{i=1}^{n}"))
        assertEquals("中间文字。", (blocks[2] as MdBlock.Para).text.text)
        val quadBlock = blocks[3] as MdBlock.Math
        assertTrue(quadBlock.raw.contains("\\sqrt{b^2 - 4ac}"))
        assertEquals("后文说明。", (blocks[4] as MdBlock.Para).text.text)
    }

    @Test
    fun singleLineBlockMathAndQuoteBlockMathWork() {
        val inlineDisplay = MarkdownModel.parse("结论如下：${d}${d}E = mc^2${d}${d} 请记住。")
        assertEquals(3, inlineDisplay.size)
        assertEquals("结论如下：", (inlineDisplay[0] as MdBlock.Para).text.text)
        assertEquals("E = mc^2", (inlineDisplay[1] as MdBlock.Math).raw)
        assertEquals("请记住。", (inlineDisplay[2] as MdBlock.Para).text.text)

        val quoted = MarkdownModel.parse("> 推导：\n>\n> ${d}${d}\n> \\frac{a}{b}\n> ${d}${d}")
        val quote = quoted.single() as MdBlock.Quote
        assertEquals(2, quote.blocks.size)
        assertTrue(quote.blocks[1] is MdBlock.Math)
    }

    @Test
    fun inlineMathMixesWithMarkdownAcrossBlocks() {
        val md = """
            ## 公式 ${d}\alpha + \beta${d}

            设 **变量** ${d}a_i + b_j = c${d} 且 \(x^2 \le y^2\)，见 [说明](https://example.com)。

            - 列表中的 ${d}\sqrt{2}${d}

            | 名称 | 表达式 |
            | --- | --- |
            | 欧拉 | ${d}e^{i\pi} + 1 = 0${d} |
        """.trimIndent()

        val blocks = MarkdownModel.parse(md)
        val heading = blocks[0] as MdBlock.Heading
        assertEquals(1, heading.inlineMath.size)
        assertTrue(heading.text.text.contains("\\alpha + \\beta"))

        val para = blocks[1] as MdBlock.Para
        assertEquals(2, para.inlineMath.size)
        assertTrue(para.text.text.contains("a_i + b_j = c"))
        assertTrue(para.text.text.contains("x^2 \\le y^2"))
        // Underscores inside inline math must not create stray italic spans.
        assertTrue(para.text.spanStyles.none { it.item.fontStyle == FontStyle.Italic })
        // Bold and link outside math remain intact.
        assertTrue(para.text.spanStyles.any { para.text.text.substring(it.start, it.end) == "变量" })
        assertEquals(1, para.text.getLinkAnnotations(0, para.text.length).size)

        val list = blocks[2] as MdBlock.ListBlock
        val listPara = list.items.single().single() as MdBlock.Para
        assertEquals(1, listPara.inlineMath.size)

        val table = blocks[3] as MdBlock.Table
        assertEquals(1, table.inlineMath.size)
    }

    @Test
    fun codeBlocksInlineCodeEscapesAndCurrencyStayLiteral() {
        val md = """
            价格从 ${d}5 涨到 ${d}10，区间 ${d}100-${d}200，对比 US${d}50 和 HK${d}60，总计 ${d}99.95。

            转义符号 \${d}x^2\${d} 和行内代码 `${d}a + b${d}`、`\(x^2\)`、`\[y\]` 不渲染。

            ```tex
            $$
            \frac{1}{2}
            $$
            ```

                ${d}${d}x + y${d}${d}
        """.trimIndent()

        val blocks = MarkdownModel.parse(md)
        val pricePara = blocks[0] as MdBlock.Para
        assertTrue("currency must not parse as math", pricePara.inlineMath.isEmpty())
        assertTrue(pricePara.text.text.contains("${d}5"))
        assertTrue(pricePara.text.text.contains("${d}10"))

        val escapePara = blocks[1] as MdBlock.Para
        assertTrue("escaped dollars and inline code must not parse as math", escapePara.inlineMath.isEmpty())
        assertTrue(escapePara.text.text.contains("${d}x^2${d}"))

        val fenced = blocks[2] as MdBlock.Code
        assertEquals("tex", fenced.language)
        assertTrue(fenced.code.contains("\\frac{1}{2}"))

        val indented = blocks[3] as MdBlock.Code
        assertEquals("${d}${d}x + y${d}${d}", indented.code)
    }

    @Test
    fun parserCoversCoreMathConstructs() {
        assertTrue(MathParser.parse("""\frac{a+b}{c-d}""") is MathNode.Fraction)
        val nestedRoot = MathParser.parse("""\sqrt[3]{\frac{x^2}{y_1}}""") as MathNode.Root
        assertNotNull(nestedRoot.index)
        assertTrue(nestedRoot.radicand is MathNode.Fraction)

        val sum = MathParser.parse("""\sum_{i=1}^{n}""") as MathNode.BigOp
        assertEquals("∑", sum.symbol)
        assertNotNull(sum.sub)
        assertNotNull(sum.sup)

        val matrix = MathParser.parse("""\begin{pmatrix} 1 & 2 \\ 3 & 4 \end{pmatrix}""") as MathNode.Matrix
        assertEquals("(", matrix.leftDelim)
        assertEquals(")", matrix.rightDelim)
        assertEquals(2, matrix.rows.size)
        assertEquals(2, matrix.rows[0].size)

        val cases = MathParser.parse("""\begin{cases} x & x \ge 0 \\ -x & x < 0 \end{cases}""") as MathNode.Matrix
        assertEquals("{", cases.leftDelim)
        assertEquals("", cases.rightDelim)
        assertEquals(2, cases.rows.size)

        val accent = MathParser.parse("""\vec{v}""") as MathNode.Accent
        assertEquals(AccentKind.Vec, accent.kind)

        val delim = MathParser.parse("""\left( \frac{1}{2} \right)""") as MathNode.Delimited
        assertEquals("(", delim.left)
        assertEquals(")", delim.right)

        assertNotNull(MathParser.parse("""\forall x \in \mathbb{R},\; \hat{x} \approx \mathcal{O}(n \log n) \text{ for } n \ge 1"""))
        assertNotNull(MathParser.parse("""\int_0^\infty e^{-x^2}\,dx = \frac{\sqrt{\pi}}{2}"""))
        assertNotNull(MathParser.parse("""f''(x) + \lim_{h \to 0} \frac{f(x+h)-f(x)}{h}"""))
    }

    @Test
    fun unsupportedMalformedAndDeeplyNestedFormulasFallBackToRawSource() {
        assertNull(MathParser.parse("""\unsupportedmacro{x}"""))
        assertNull(MathParser.parse("""\frac{a}"""))
        assertNull(MathParser.parse("""\begin{pmatrix} 1 & 2"""))
        assertNull(MathParser.parse("{".repeat(40) + "x" + "}".repeat(40)))

        val md = """
            正常公式 ${d}a^2 + b^2 = c^2${d}，不支持的 ${d}\unknownmacro{x}${d} 和残缺 ${d}\frac{a}${d} 保留源码。

            $$
            \unsupportedblock{1}{2}
            $$

            后续正文不受影响。
        """.trimIndent()

        val blocks = MarkdownModel.parse(md)
        val first = blocks[0] as MdBlock.Para
        assertEquals(1, first.inlineMath.size)
        assertTrue(first.text.text.contains("${d}\\unknownmacro{x}${d}"))
        assertTrue(first.text.text.contains("${d}\\frac{a}${d}"))

        // Unsupported block falls back to raw paragraph without crashing.
        val fallbackBlock = blocks[1] as MdBlock.Para
        assertTrue(fallbackBlock.text.text.contains("\\unsupportedblock{1}{2}"))
        assertEquals("后续正文不受影响。", (blocks[2] as MdBlock.Para).text.text)
    }

    @Test
    fun streamingIncompleteMathKeepsRawSourceWithoutCorruptingUnderscoresOrBrackets() {
        val partialBlock = MarkdownModel.parseStreaming("推导：\n\n${d}${d}\\sum_{i=1}^{n")
        val blockText = MarkdownModel.toPlainText("推导：\n\n${d}${d}\\sum_{i=1}^{n")
        assertTrue(partialBlock.isNotEmpty())
        assertTrue(blockText.contains("\\sum_{i=1}^{n"))

        val partialBracket = MarkdownModel.parseStreaming("看公式：\\[a_1 + b_2")
        val bracketPara = partialBracket.single() as MdBlock.Para
        // StreamingMarkdown must not treat \[ as an unfinished Markdown link or auto-close _.
        assertTrue(bracketPara.text.text.contains("[a_1 + b_2"))
        assertTrue(bracketPara.text.spanStyles.none { it.item.fontStyle == FontStyle.Italic })

        val partialInline = MarkdownModel.parseStreaming("**重点** 计算 ${d}\\alpha_1 + \\beta_2")
        val inlinePara = partialInline.single() as MdBlock.Para
        assertTrue(inlinePara.inlineMath.isEmpty())
        assertTrue(inlinePara.text.text.contains("\\alpha_1 + \\beta_2"))
        assertTrue(inlinePara.text.spanStyles.any { inlinePara.text.text.substring(it.start, it.end) == "重点" })

        // Once closed, streaming immediately parses the formula.
        val closed = MarkdownModel.parseStreaming("**重点** 计算 ${d}\\alpha_1 + \\beta_2${d}")
        val closedPara = closed.single() as MdBlock.Para
        assertEquals(1, closedPara.inlineMath.size)
    }

    @Test
    fun plainTextAndFindInBlocksIncludeMathContent() {
        val md = "勾股定理 ${d}a^2 + b^2 = c^2${d}。\n\n${d}${d}\n\\frac{n(n+1)}{2}\n${d}${d}"
        val plain = MarkdownModel.toPlainText(md)
        assertTrue(plain.contains("a^2 + b^2 = c^2"))
        assertTrue(plain.contains("\\frac{n(n+1)}{2}"))

        val blocks = MarkdownModel.parse(md)
        val hits = findInBlocks(blocks, "n(n+1)")
        assertEquals(1, hits.hits.size)
        assertEquals(1, hits.hits.single().block)
    }
}
