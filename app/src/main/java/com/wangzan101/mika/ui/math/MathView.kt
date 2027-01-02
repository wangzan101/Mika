package com.wangzan101.mika.ui.math

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.InlineTextContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.Placeholder
import androidx.compose.ui.text.PlaceholderVerticalAlign
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.max
import kotlin.math.min

/**
 * Pure Jetpack Compose box-model math renderer.
 *
 * Every [MathNode] is measured into a [MathBox] carrying exact pixel `width`, `ascent` (above
 * baseline), and `descent` (below baseline), plus a draw closure on [DrawScope]. Because layout
 * metrics are known synchronously during composition, both display blocks and inline formulas
 * (`InlineTextContent`) align cleanly on the mathematical axis without WebViews or subcomposition
 * (`BoxWithConstraints`), making them safe inside `BlockQuote`, `TableBlock`, and `JustifiedText`.
 */
internal class MathBox(
    val width: Float,
    val ascent: Float,
    val descent: Float,
    val draw: DrawScope.(x: Float, baselineY: Float) -> Unit,
) {
    val height: Float get() = ascent + descent
}

internal object MathLayout {
    private const val DISPLAY_SCALE = 1.08f
    private const val SCRIPT_SCALE = 0.70f
    private const val FRAC_DISPLAY_SCALE = 0.88f
    private const val FRAC_INLINE_SCALE = 0.74f
    private const val ROOT_INDEX_SCALE = 0.58f
    private const val MIN_FONT_SP = 9f
    private const val AXIS_RATIO = 0.28f
    private const val X_HEIGHT_CHARS = "acemnorsuvwxzαεϵικνοπρστυω∞"
    private const val TALL_CHARS = "bdfhkltβδζθλξφϕψℓ()[]{}|‖/!?"
    private const val DESCENDER_CHARS = "gjpqyβγζημξρφϕχψ,;()[]{}|‖"
    private const val DEEP_SYMBOL_CHARS = "∑∏∐∫∬∭∮⋃⋂⨁⨂⋁⋀"

    fun measure(
        node: MathNode,
        measurer: TextMeasurer,
        baseStyle: TextStyle,
        color: Color,
        density: Density,
        displayMode: Boolean,
    ): MathBox {
        val baseSp = (if (baseStyle.fontSize.isSp) baseStyle.fontSize.value else 15.5f) *
            if (displayMode) DISPLAY_SCALE else 1f
        val ctx = Ctx(measurer, color, density, minPx = with(density) { MIN_FONT_SP.sp.toPx() })
        val fontPx = with(density) { baseSp.sp.toPx() }
        return ctx.layout(node, fontPx, displayMode)
    }

    private class Ctx(
        val measurer: TextMeasurer,
        val color: Color,
        val density: Density,
        val minPx: Float,
    ) {
        private val minStrokePx: Float = with(density) { 1.15.dp.toPx() }

        private fun pxToSp(px: Float) = with(density) { px.toSp() }
        private fun axis(fontPx: Float) = fontPx * AXIS_RATIO
        private fun stroke(fontPx: Float) = max(minStrokePx, fontPx * 0.056f)
        private fun scriptSize(fontPx: Float) = max(minPx, fontPx * SCRIPT_SCALE)

        fun layout(node: MathNode, fontPx: Float, display: Boolean): MathBox = when (node) {
            is MathNode.Row -> layoutRow(node.items, fontPx, display)
            is MathNode.Text -> layoutGlyph(
                text = node.value,
                fontPx = fontPx,
                family = when {
                    node.style == MathStyle.Monospace -> FontFamily.Monospace
                    node.value.any { it.code > 0x024F } -> FontFamily.Default
                    else -> FontFamily.Serif
                },
                weight = if (node.style == MathStyle.Bold || node.style == MathStyle.Blackboard) FontWeight.Bold else FontWeight.Normal,
                italic = node.style == MathStyle.Italic || node.style == MathStyle.Calligraphic,
            )
            is MathNode.Number -> layoutGlyph(node.value, fontPx, FontFamily.Serif, FontWeight.Normal, italic = false)
            is MathNode.Ident -> layoutGlyph(
                node.value, fontPx, FontFamily.Serif, FontWeight.Normal, italic = node.italic,
                rightPad = if (node.italic) fontPx * 0.05f else 0f,
            )
            is MathNode.Operator -> layoutOperator(node, fontPx)
            is MathNode.Space -> MathBox(width = node.em * fontPx, ascent = 0f, descent = 0f) { _, _ -> }
            is MathNode.Script -> layoutScript(node, fontPx, display)
            is MathNode.Fraction -> layoutFraction(node, fontPx, display)
            is MathNode.Root -> layoutRoot(node, fontPx, display)
            is MathNode.BigOp -> layoutBigOp(node, fontPx, display)
            is MathNode.Delimited -> layoutDelimited(node.left, node.right, layout(node.content, fontPx, display), fontPx)
            is MathNode.Accent -> layoutAccent(node, fontPx, display)
            is MathNode.Matrix -> layoutMatrix(node, fontPx, display)
        }

        private fun layoutGlyph(
            text: String,
            fontPx: Float,
            family: FontFamily,
            weight: FontWeight,
            italic: Boolean,
            leftPad: Float = 0f,
            rightPad: Float = 0f,
        ): MathBox {
            if (text.isEmpty()) return MathBox(0f, 0f, 0f) { _, _ -> }
            val result = measurer.measure(
                text = text,
                style = TextStyle(
                    color = color,
                    fontSize = pxToSp(fontPx),
                    fontFamily = family,
                    fontWeight = weight,
                    fontStyle = if (italic) FontStyle.Italic else FontStyle.Normal,
                ),
                softWrap = false,
                maxLines = 1,
            )
            val base = result.firstBaseline
            val w = result.size.width.toFloat()
            val h = result.size.height.toFloat()
            val (tightAsc, tightDesc) = tightGlyphBounds(text, fontPx, base, (h - base).coerceAtLeast(0f))
            return MathBox(
                width = leftPad + w + rightPad,
                ascent = tightAsc,
                descent = tightDesc,
            ) { x, baselineY ->
                drawText(result, topLeft = Offset(x + leftPad, baselineY - base))
            }
        }

        /**
         * Estimates tight typographic ink ascent/descent so superscripts, subscripts, radicals,
         * and accents sit tightly against the glyph instead of Android's tall font line-box padding,
         * while `drawText` remains anchored on the exact [firstBaseline].
         */
        private fun tightGlyphBounds(text: String, fontPx: Float, rawAscent: Float, rawDescent: Float): Pair<Float, Float> {
            val allXHeight = text.all { it in X_HEIGHT_CHARS }
            val hasTall = !allXHeight && text.any { it.isUpperCase() || it.isDigit() || it in TALL_CHARS || it.code > 0x024F }
            val hasDescender = text.any { it in DESCENDER_CHARS }
            val hasDeepSymbol = text.any { it in DEEP_SYMBOL_CHARS }
            val asc = when {
                hasDeepSymbol -> rawAscent * 0.90f
                allXHeight -> min(rawAscent, fontPx * 0.52f)
                hasTall -> min(rawAscent, fontPx * 0.74f)
                else -> min(rawAscent, fontPx * 0.66f)
            }
            val desc = when {
                hasDeepSymbol -> rawDescent * 0.90f
                hasDescender -> min(rawDescent, fontPx * 0.22f)
                else -> min(rawDescent, fontPx * 0.04f)
            }
            return asc to desc
        }

        private fun layoutOperator(node: MathNode.Operator, fontPx: Float): MathBox {
            val pad = if (node.spaced) fontPx * 0.20f else 0f
            val rightExtra = if (node.symbol == "," || node.symbol == ";") fontPx * 0.16f else 0f
            // Prefer Default font for broad Unicode math symbol coverage (arrows, relations, set ops).
            val family = if (node.symbol.all { it.code < 0x0080 }) FontFamily.Serif else FontFamily.Default
            return layoutGlyph(node.symbol, fontPx, family, FontWeight.Normal, italic = false, leftPad = pad, rightPad = pad + rightExtra)
        }

        private fun layoutRow(items: List<MathNode>, fontPx: Float, display: Boolean): MathBox {
            if (items.isEmpty()) return MathBox(0f, fontPx * 0.7f, fontPx * 0.2f) { _, _ -> }
            val boxes = items.map { layout(it, fontPx, display) }
            var totalW = 0f
            var maxAsc = 0f
            var maxDesc = 0f
            val xs = FloatArray(boxes.size)
            boxes.forEachIndexed { idx, b ->
                xs[idx] = totalW
                totalW = (totalW + b.width).coerceAtLeast(0f)
                maxAsc = max(maxAsc, b.ascent)
                maxDesc = max(maxDesc, b.descent)
            }
            return MathBox(totalW, maxAsc, maxDesc) { x, baselineY ->
                boxes.forEachIndexed { idx, b -> b.draw(this, x + xs[idx], baselineY) }
            }
        }

        private fun layoutScript(node: MathNode.Script, fontPx: Float, display: Boolean): MathBox {
            val base = layout(node.base, fontPx, display)
            val sPx = scriptSize(fontPx)
            val sup = node.sup?.let { layout(it, sPx, false) }
            val sub = node.sub?.let { layout(it, sPx, false) }
            val kern = fontPx * 0.04f

            // Classic TeX-inspired shifts: standard x-height/cap bases sit tightly at ~0.42em up / ~0.24em down;
            // taller bases (parenthesized fractions, matrices) lift/lower scripts to clear the outer height.
            var supUp = sup?.let { max(fontPx * 0.42f, base.ascent - fontPx * 0.28f + it.descent) } ?: 0f
            var subDown = sub?.let { max(fontPx * 0.24f, base.descent + it.ascent * 0.55f - fontPx * 0.14f) } ?: 0f

            if (sup != null && sub != null) {
                val minGap = fontPx * 0.12f
                val supBot = -supUp + sup.descent
                val subTop = subDown - sub.ascent
                if (supBot + minGap > subTop) {
                    val push = (supBot + minGap - subTop) / 2f
                    supUp += push
                    subDown += push
                }
            }

            val scriptW = max(sup?.width ?: 0f, sub?.width ?: 0f)
            val width = base.width + kern + scriptW
            val ascent = max(base.ascent, sup?.let { supUp + it.ascent } ?: 0f)
            val descent = max(base.descent, sub?.let { subDown + it.descent } ?: 0f)
            return MathBox(width, ascent, descent) { x, baselineY ->
                base.draw(this, x, baselineY)
                sup?.draw(this, x + base.width + kern, baselineY - supUp)
                sub?.draw(this, x + base.width + kern, baselineY + subDown)
            }
        }

        private fun layoutFraction(node: MathNode.Fraction, fontPx: Float, display: Boolean): MathBox {
            val useDisplay = when (node.style) {
                FracStyle.Display -> true
                FracStyle.Text -> false
                FracStyle.Auto -> display
            }
            val childPx = max(minPx, fontPx * if (useDisplay) FRAC_DISPLAY_SCALE else FRAC_INLINE_SCALE)
            val num = layout(node.numerator, childPx, false)
            val den = layout(node.denominator, childPx, false)
            val ruleH = stroke(fontPx)
            val gap = fontPx * if (useDisplay) 0.16f else 0.12f
            val padX = fontPx * 0.14f
            val sideMargin = fontPx * 0.08f
            val ax = axis(fontPx)

            val barW = max(num.width, den.width) + 2f * padX
            val totalW = barW + 2f * sideMargin
            val numBaselineOffset = ax + ruleH / 2f + gap + num.descent
            val denBaselineOffset = -ax + ruleH / 2f + gap + den.ascent
            val ascent = numBaselineOffset + num.ascent
            val descent = max(0f, denBaselineOffset + den.descent)
            val numXOff = sideMargin + (barW - num.width) / 2f
            val denXOff = sideMargin + (barW - den.width) / 2f

            return MathBox(totalW, ascent, descent) { x, baselineY ->
                num.draw(this, x + numXOff, baselineY - numBaselineOffset)
                val barY = baselineY - ax
                drawLine(
                    color = color,
                    start = Offset(x + sideMargin, barY),
                    end = Offset(x + sideMargin + barW, barY),
                    strokeWidth = ruleH,
                    cap = StrokeCap.Butt,
                )
                den.draw(this, x + denXOff, baselineY + denBaselineOffset)
            }
        }

        private fun layoutRoot(node: MathNode.Root, fontPx: Float, display: Boolean): MathBox {
            val rad = layout(node.radicand, fontPx, display)
            val idx = node.index?.let { layout(it, max(minPx, fontPx * ROOT_INDEX_SCALE), false) }
            val sw = stroke(fontPx)
            val topGap = fontPx * 0.14f
            val botPad = fontPx * 0.04f
            val rightPad = fontPx * 0.10f
            val innerH = rad.height + topGap + botPad
            val tickW = (fontPx * 0.56f).coerceIn(innerH * 0.18f, fontPx * 0.90f)
            val idxLeft = idx?.let { max(0f, it.width - tickW * 0.35f) + fontPx * 0.06f } ?: 0f

            val barAboveBase = rad.ascent + topGap + sw / 2f
            val botBelowBase = rad.descent + botPad
            val idxBaseAbove = (botBelowBase * -0.15f) + (barAboveBase + botBelowBase) * 0.45f
            val ascent = max(barAboveBase + sw / 2f, idx?.let { idxBaseAbove + it.ascent } ?: 0f)
            val descent = botBelowBase + sw / 2f
            val width = idxLeft + tickW + rad.width + rightPad

            return MathBox(width, ascent, descent) { x, baselineY ->
                val rx = x + idxLeft
                val barY = baselineY - barAboveBase
                val botY = baselineY + botBelowBase
                val midY = barY + (botY - barY) * 0.58f

                idx?.draw(this, x + idxLeft + tickW * 0.35f - idx.width - fontPx * 0.04f, baselineY - idxBaseAbove)

                val path = Path().apply {
                    moveTo(rx, midY + (botY - midY) * 0.12f)
                    lineTo(rx + tickW * 0.24f, midY)
                    lineTo(rx + tickW * 0.56f, botY)
                    lineTo(rx + tickW, barY)
                    lineTo(rx + tickW + rad.width + rightPad * 0.6f, barY)
                }
                drawPath(
                    path = path,
                    color = color,
                    style = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Miter),
                )
                rad.draw(this, rx + tickW + fontPx * 0.04f, baselineY)
            }
        }

        private fun layoutBigOp(node: MathNode.BigOp, fontPx: Float, display: Boolean): MathBox {
            val opFontPx = if (node.wordOp) fontPx else fontPx * if (display) 1.42f else 1.15f
            val opFamily = if (node.wordOp) FontFamily.Serif else FontFamily.Default
            val opRaw = layoutGlyph(node.symbol, opFontPx, opFamily, FontWeight.Normal, italic = false)
            // Center large operator symbols vertically on the math axis.
            val ax = axis(fontPx)
            val opShiftY = if (node.wordOp) 0f else (opRaw.ascent - opRaw.descent) / 2f - ax
            val op = MathBox(opRaw.width, opRaw.ascent - opShiftY, opRaw.descent + opShiftY) { x, baselineY ->
                opRaw.draw(this, x, baselineY + opShiftY)
            }

            if (node.sub == null && node.sup == null) {
                val pad = fontPx * 0.12f
                return MathBox(op.width + 2 * pad, op.ascent, op.descent) { x, baselineY ->
                    op.draw(this, x + pad, baselineY)
                }
            }

            val sPx = scriptSize(fontPx)
            val sup = node.sup?.let { layout(it, sPx, false) }
            val sub = node.sub?.let { layout(it, sPx, false) }

            if (display && node.stackedInDisplay) {
                val vGap = fontPx * 0.14f
                val sidePad = fontPx * 0.14f
                val colW = max(op.width, max(sup?.width ?: 0f, sub?.width ?: 0f))
                val supOff = sup?.let { op.ascent + vGap + it.descent } ?: 0f
                val subOff = sub?.let { op.descent + vGap + it.ascent } ?: 0f
                val ascent = sup?.let { supOff + it.ascent } ?: op.ascent
                val descent = sub?.let { subOff + it.descent } ?: op.descent
                return MathBox(colW + 2 * sidePad, ascent, descent) { x, baselineY ->
                    val cx = x + sidePad + colW / 2f
                    op.draw(this, cx - op.width / 2f, baselineY)
                    sup?.draw(this, cx - sup.width / 2f, baselineY - supOff)
                    sub?.draw(this, cx - sub.width / 2f, baselineY + subOff)
                }
            } else {
                // Inline mode or integral: attach limits to the right of the operator.
                val kern = fontPx * 0.08f
                val rightPad = fontPx * 0.14f
                val supUp = sup?.let { max(fontPx * 0.42f, op.ascent - fontPx * 0.22f + it.descent) } ?: 0f
                val subDown = sub?.let { max(fontPx * 0.28f, op.descent + it.ascent * 0.60f - fontPx * 0.12f) } ?: 0f
                val scriptW = max(sup?.width ?: 0f, sub?.width ?: 0f)
                val ascent = max(op.ascent, sup?.let { supUp + it.ascent } ?: 0f)
                val descent = max(op.descent, sub?.let { subDown + it.descent } ?: 0f)
                return MathBox(op.width + kern + scriptW + rightPad, ascent, descent) { x, baselineY ->
                    op.draw(this, x, baselineY)
                    sup?.draw(this, x + op.width + kern, baselineY - supUp)
                    sub?.draw(this, x + op.width + kern, baselineY + subDown)
                }
            }
        }

        private fun layoutAccent(node: MathNode.Accent, fontPx: Float, display: Boolean): MathBox {
            val base = layout(node.content, fontPx, display)
            val sw = stroke(fontPx)
            val gap = fontPx * 0.12f
            return when (node.kind) {
                AccentKind.Underline -> {
                    val lineBelow = base.descent + gap + sw / 2f
                    MathBox(base.width, base.ascent, lineBelow + sw / 2f) { x, baselineY ->
                        base.draw(this, x, baselineY)
                        drawLine(
                            color = color,
                            start = Offset(x, baselineY + lineBelow),
                            end = Offset(x + base.width, baselineY + lineBelow),
                            strokeWidth = sw,
                        )
                    }
                }
                AccentKind.Bar, AccentKind.Overline -> {
                    val lineAbove = base.ascent + gap + sw / 2f
                    MathBox(base.width, lineAbove + sw / 2f, base.descent) { x, baselineY ->
                        base.draw(this, x, baselineY)
                        val pad = if (node.kind == AccentKind.Bar) base.width * 0.08f else 0f
                        drawLine(
                            color = color,
                            start = Offset(x + pad, baselineY - lineAbove),
                            end = Offset(x + base.width - pad, baselineY - lineAbove),
                            strokeWidth = sw,
                        )
                    }
                }
                AccentKind.Hat -> {
                    val accentH = fontPx * 0.22f
                    val topAbove = base.ascent + gap + accentH
                    MathBox(base.width, topAbove + sw / 2f, base.descent) { x, baselineY ->
                        base.draw(this, x, baselineY)
                        val yBot = baselineY - base.ascent - gap
                        val yTop = yBot - accentH
                        val cx = x + base.width / 2f
                        val halfW = min(base.width * 0.45f, fontPx * 0.45f).coerceAtLeast(fontPx * 0.18f)
                        val path = Path().apply {
                            moveTo(cx - halfW, yBot)
                            lineTo(cx, yTop)
                            lineTo(cx + halfW, yBot)
                        }
                        drawPath(path, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
                AccentKind.Vec -> {
                    val arrowH = fontPx * 0.22f
                    val midAbove = base.ascent + gap + arrowH * 0.5f
                    MathBox(base.width, base.ascent + gap + arrowH + sw / 2f, base.descent) { x, baselineY ->
                        base.draw(this, x, baselineY)
                        val y = baselineY - midAbove
                        val leftX = x + base.width * 0.05f
                        val rightX = max(x + base.width * 0.95f, leftX + fontPx * 0.42f)
                        val head = fontPx * 0.14f
                        drawLine(color, Offset(leftX, y), Offset(rightX, y), strokeWidth = sw, cap = StrokeCap.Round)
                        val path = Path().apply {
                            moveTo(rightX - head, y - head * 0.75f)
                            lineTo(rightX, y)
                            lineTo(rightX - head, y + head * 0.75f)
                        }
                        drawPath(path, color, style = Stroke(sw, cap = StrokeCap.Round, join = StrokeJoin.Round))
                    }
                }
                AccentKind.Tilde -> {
                    val waveH = fontPx * 0.18f
                    val topAbove = base.ascent + gap + waveH
                    MathBox(base.width, topAbove + sw / 2f, base.descent) { x, baselineY ->
                        base.draw(this, x, baselineY)
                        val yMid = baselineY - base.ascent - gap - waveH / 2f
                        val halfW = min(base.width * 0.46f, fontPx * 0.48f).coerceAtLeast(fontPx * 0.20f)
                        val cx = x + base.width / 2f
                        val path = Path().apply {
                            moveTo(cx - halfW, yMid + waveH * 0.35f)
                            cubicTo(
                                cx - halfW * 0.4f, yMid - waveH * 0.75f,
                                cx + halfW * 0.4f, yMid + waveH * 0.75f,
                                cx + halfW, yMid - waveH * 0.35f,
                            )
                        }
                        drawPath(path, color, style = Stroke(sw, cap = StrokeCap.Round))
                    }
                }
                AccentKind.Dot, AccentKind.Ddot -> {
                    val r = max(sw * 0.75f, fontPx * 0.065f)
                    val cyAbove = base.ascent + gap + r
                    MathBox(base.width, cyAbove + r, base.descent) { x, baselineY ->
                        base.draw(this, x, baselineY)
                        val cx = x + base.width / 2f
                        val cy = baselineY - cyAbove
                        if (node.kind == AccentKind.Dot) {
                            drawCircle(color, radius = r, center = Offset(cx, cy))
                        } else {
                            val dx = r * 2.2f
                            drawCircle(color, radius = r, center = Offset(cx - dx, cy))
                            drawCircle(color, radius = r, center = Offset(cx + dx, cy))
                        }
                    }
                }
            }
        }

        private fun layoutMatrix(node: MathNode.Matrix, fontPx: Float, display: Boolean): MathBox {
            val cellFontPx = if (display) fontPx * 0.94f else max(minPx, fontPx * 0.80f)
            val cols = node.rows.maxOfOrNull { it.size } ?: 0
            if (cols == 0) return MathBox(0f, 0f, 0f) { _, _ -> }

            val grid = node.rows.map { row ->
                List(cols) { c ->
                    val cell = row.getOrNull(c) ?: MathNode.Space(0f)
                    layout(cell, cellFontPx, false)
                }
            }
            val colWidths = FloatArray(cols) { c -> grid.maxOf { it[c].width } }
            val rowAscents = FloatArray(grid.size) { r -> max(cellFontPx * 0.70f, grid[r].maxOf { it.ascent }) }
            val rowDescents = FloatArray(grid.size) { r -> max(cellFontPx * 0.22f, grid[r].maxOf { it.descent }) }

            val rowGap = cellFontPx * 0.28f
            val colGap = when (node.align) {
                MatrixAlign.Aligned -> cellFontPx * 0.16f
                MatrixAlign.Left -> cellFontPx * 0.55f
                MatrixAlign.Center -> cellFontPx * 0.68f
            }
            val innerW = colWidths.sum() + colGap * (cols - 1).coerceAtLeast(0)
            val innerH = (0 until grid.size).sumOf { (rowAscents[it] + rowDescents[it]).toDouble() }.toFloat() +
                rowGap * (grid.size - 1).coerceAtLeast(0)
            val ax = axis(fontPx)
            val padX = cellFontPx * 0.18f

            val content = MathBox(
                width = innerW + 2 * padX,
                ascent = ax + innerH / 2f,
                descent = max(0f, innerH / 2f - ax),
            ) { x, baselineY ->
                var y = baselineY - ax - innerH / 2f
                grid.forEachIndexed { r, row ->
                    val rowBaselineY = y + rowAscents[r]
                    var cx = x + padX
                    row.forEachIndexed { c, cell ->
                        val cellX = when (node.align) {
                            MatrixAlign.Center -> cx + (colWidths[c] - cell.width) / 2f
                            MatrixAlign.Left -> cx
                            MatrixAlign.Aligned -> if (c % 2 == 0) cx + (colWidths[c] - cell.width) else cx
                        }
                        cell.draw(this, cellX, rowBaselineY)
                        cx += colWidths[c] + colGap
                    }
                    y += rowAscents[r] + rowDescents[r] + rowGap
                }
            }

            return if (node.leftDelim.isEmpty() && node.rightDelim.isEmpty()) content
            else layoutDelimited(node.leftDelim, node.rightDelim, content, fontPx)
        }

        private fun layoutDelimited(left: String, right: String, inner: MathBox, fontPx: Float): MathBox {
            val tall = inner.height > fontPx * 1.35f
            val lBox = if (left.isEmpty()) null else layoutDelimiter(left, inner, fontPx, tall)
            val rBox = if (right.isEmpty()) null else layoutDelimiter(right, inner, fontPx, tall)
            val gap = fontPx * 0.06f
            val lw = lBox?.let { it.width + gap } ?: 0f
            val rw = rBox?.let { it.width + gap } ?: 0f
            val width = lw + inner.width + rw
            val ascent = max(inner.ascent, max(lBox?.ascent ?: 0f, rBox?.ascent ?: 0f))
            val descent = max(inner.descent, max(lBox?.descent ?: 0f, rBox?.descent ?: 0f))
            return MathBox(width, ascent, descent) { x, baselineY ->
                lBox?.draw(this, x, baselineY)
                inner.draw(this, x + lw, baselineY)
                rBox?.draw(this, x + lw + inner.width + gap, baselineY)
            }
        }

        private fun layoutDelimiter(delim: String, inner: MathBox, fontPx: Float, tall: Boolean): MathBox {
            if (!tall) {
                val family = if (delim.all { it.code < 0x0080 }) FontFamily.Serif else FontFamily.Default
                return layoutGlyph(delim, fontPx, family, FontWeight.Normal, italic = false)
            }
            val sw = stroke(fontPx)
            val padY = fontPx * 0.06f
            val asc = inner.ascent + padY
            val desc = inner.descent + padY
            val h = asc + desc
            val w = when (delim) {
                "|" -> max(sw * 2.5f, fontPx * 0.24f)
                "‖" -> max(sw * 4.5f, fontPx * 0.36f)
                "{", "}" -> (fontPx * 0.44f).coerceIn(h * 0.10f, fontPx * 0.60f)
                else -> (fontPx * 0.36f).coerceIn(h * 0.09f, fontPx * 0.52f)
            }
            return MathBox(w, asc, desc) { x, baselineY ->
                val top = baselineY - asc
                val bot = baselineY + desc
                val mid = (top + bot) / 2f
                val st = Stroke(width = sw, cap = StrokeCap.Round, join = StrokeJoin.Round)
                when (delim) {
                    "(" -> {
                        val p = Path().apply {
                            moveTo(x + w * 0.85f, top)
                            cubicTo(x + w * 0.10f, top + h * 0.25f, x + w * 0.10f, bot - h * 0.25f, x + w * 0.85f, bot)
                        }
                        drawPath(p, color, style = st)
                    }
                    ")" -> {
                        val p = Path().apply {
                            moveTo(x + w * 0.15f, top)
                            cubicTo(x + w * 0.90f, top + h * 0.25f, x + w * 0.90f, bot - h * 0.25f, x + w * 0.15f, bot)
                        }
                        drawPath(p, color, style = st)
                    }
                    "[" -> {
                        val p = Path().apply {
                            moveTo(x + w * 0.85f, top); lineTo(x + w * 0.25f, top)
                            lineTo(x + w * 0.25f, bot); lineTo(x + w * 0.85f, bot)
                        }
                        drawPath(p, color, style = st)
                    }
                    "]" -> {
                        val p = Path().apply {
                            moveTo(x + w * 0.15f, top); lineTo(x + w * 0.75f, top)
                            lineTo(x + w * 0.75f, bot); lineTo(x + w * 0.15f, bot)
                        }
                        drawPath(p, color, style = st)
                    }
                    "{" -> {
                        val p = Path().apply {
                            moveTo(x + w * 0.88f, top)
                            cubicTo(x + w * 0.45f, top, x + w * 0.48f, mid - h * 0.04f, x + w * 0.14f, mid)
                            cubicTo(x + w * 0.48f, mid + h * 0.04f, x + w * 0.45f, bot, x + w * 0.88f, bot)
                        }
                        drawPath(p, color, style = st)
                    }
                    "}" -> {
                        val p = Path().apply {
                            moveTo(x + w * 0.12f, top)
                            cubicTo(x + w * 0.55f, top, x + w * 0.52f, mid - h * 0.04f, x + w * 0.86f, mid)
                            cubicTo(x + w * 0.52f, mid + h * 0.04f, x + w * 0.55f, bot, x + w * 0.12f, bot)
                        }
                        drawPath(p, color, style = st)
                    }
                    "|" -> drawLine(color, Offset(x + w / 2f, top), Offset(x + w / 2f, bot), strokeWidth = sw, cap = StrokeCap.Round)
                    "‖" -> {
                        val dx = max(sw * 1.15f, w * 0.18f)
                        drawLine(color, Offset(x + w / 2f - dx, top), Offset(x + w / 2f - dx, bot), strokeWidth = sw, cap = StrokeCap.Round)
                        drawLine(color, Offset(x + w / 2f + dx, top), Offset(x + w / 2f + dx, bot), strokeWidth = sw, cap = StrokeCap.Round)
                    }
                    "⟨" -> {
                        val p = Path().apply { moveTo(x + w * 0.85f, top); lineTo(x + w * 0.18f, mid); lineTo(x + w * 0.85f, bot) }
                        drawPath(p, color, style = st)
                    }
                    "⟩" -> {
                        val p = Path().apply { moveTo(x + w * 0.15f, top); lineTo(x + w * 0.82f, mid); lineTo(x + w * 0.15f, bot) }
                        drawPath(p, color, style = st)
                    }
                    "⌊" -> {
                        val p = Path().apply { moveTo(x + w * 0.25f, top); lineTo(x + w * 0.25f, bot); lineTo(x + w * 0.85f, bot) }
                        drawPath(p, color, style = st)
                    }
                    "⌋" -> {
                        val p = Path().apply { moveTo(x + w * 0.75f, top); lineTo(x + w * 0.75f, bot); lineTo(x + w * 0.15f, bot) }
                        drawPath(p, color, style = st)
                    }
                    "⌈" -> {
                        val p = Path().apply { moveTo(x + w * 0.85f, top); lineTo(x + w * 0.25f, top); lineTo(x + w * 0.25f, bot) }
                        drawPath(p, color, style = st)
                    }
                    "⌉" -> {
                        val p = Path().apply { moveTo(x + w * 0.15f, top); lineTo(x + w * 0.75f, top); lineTo(x + w * 0.75f, bot) }
                        drawPath(p, color, style = st)
                    }
                    else -> {
                        drawLine(color, Offset(x + w * 0.8f, top), Offset(x + w * 0.2f, bot), strokeWidth = sw, cap = StrokeCap.Round)
                    }
                }
            }
        }
    }
}

/** Centered, horizontally scrollable block-level math formula (`$$...$$` / `\[...\]`). */
@Composable
internal fun MathBlockView(
    raw: String,
    node: MathNode,
    style: TextStyle,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val box = remember(node, style.fontSize, color, density) {
        MathLayout.measure(node, measurer, style, color, density, displayMode = true)
    }
    val padPx = with(density) { 6.dp.toPx() }
    val widthDp = with(density) { (box.width + padPx * 2).toDp() }
    val heightDp = with(density) { (box.height + padPx * 2).toDp() }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .horizontalScroll(rememberScrollState())
            .padding(vertical = 6.dp)
            .testTag("math-block")
            .semantics { contentDescription = raw },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(Modifier.size(width = widthDp, height = heightDp)) {
            box.draw(this, padPx, padPx + box.ascent)
        }
    }
}

/**
 * Builds Compose [InlineTextContent] entries for every inline formula referenced in a block's
 * [AnnotatedString]. Each box is symmetrically padded around its mathematical axis so
 * [PlaceholderVerticalAlign.TextCenter] aligns the formula baseline cleanly with surrounding prose.
 */
@Composable
internal fun rememberInlineMathContent(
    inlineMath: Map<String, MathNode>,
    style: TextStyle,
    color: Color,
): Map<String, InlineTextContent> {
    if (inlineMath.isEmpty()) return emptyMap()
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val fontPx = with(density) { (if (style.fontSize.isSp) style.fontSize.value else 15.5f).sp.toPx() }
    val axisPx = fontPx * 0.28f
    val padX = with(density) { 1.5.dp.toPx() }

    return remember(inlineMath, style.fontSize, color, density) {
        inlineMath.mapValues { (_, node) ->
            val box = MathLayout.measure(node, measurer, style, color, density, displayMode = false)
            val aboveAxis = max(box.ascent - axisPx, fontPx * 0.44f)
            val belowAxis = max(box.descent + axisPx, fontPx * 0.44f)
            val half = max(aboveAxis, belowAxis) + fontPx * 0.06f
            val totalW = box.width + padX * 2f
            val totalH = max(half * 2f, box.height + fontPx * 0.12f)
            val baselineY = half + axisPx
            val widthSp = with(density) { totalW.toSp() }
            val heightSp = with(density) { totalH.toSp() }
            InlineTextContent(
                placeholder = Placeholder(
                    width = widthSp,
                    height = heightSp,
                    placeholderVerticalAlign = PlaceholderVerticalAlign.TextCenter,
                ),
            ) {
                Canvas(Modifier.fillMaxSize()) {
                    box.draw(this, padX, baselineY)
                }
            }
        }
    }
}
