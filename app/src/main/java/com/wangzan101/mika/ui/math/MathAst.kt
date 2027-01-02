package com.wangzan101.mika.ui.math

/**
 * Parsed LaTeX math expression tree.
 * Pure data with no Android or Compose runtime dependency so it can be unit-tested on the JVM.
 */
sealed interface MathNode {
    data class Row(val items: List<MathNode>) : MathNode
    data class Text(val value: String, val style: MathStyle = MathStyle.Normal) : MathNode
    data class Number(val value: String) : MathNode
    data class Ident(val value: String, val italic: Boolean = true) : MathNode
    data class Operator(val symbol: String, val spaced: Boolean = true) : MathNode
    data class Space(val em: Float) : MathNode
    data class Script(
        val base: MathNode,
        val sub: MathNode? = null,
        val sup: MathNode? = null,
    ) : MathNode
    data class Fraction(
        val numerator: MathNode,
        val denominator: MathNode,
        val style: FracStyle = FracStyle.Auto,
    ) : MathNode
    data class Root(
        val radicand: MathNode,
        val index: MathNode? = null,
    ) : MathNode
    data class BigOp(
        val symbol: String,
        val sub: MathNode? = null,
        val sup: MathNode? = null,
        val wordOp: Boolean = false,
        val stackedInDisplay: Boolean = true,
    ) : MathNode
    data class Delimited(
        val left: String,
        val right: String,
        val content: MathNode,
    ) : MathNode
    data class Accent(
        val kind: AccentKind,
        val content: MathNode,
    ) : MathNode
    data class Matrix(
        val rows: List<List<MathNode>>,
        val leftDelim: String = "",
        val rightDelim: String = "",
        val align: MatrixAlign = MatrixAlign.Center,
    ) : MathNode
}

enum class MathStyle { Normal, Bold, Italic, Blackboard, Calligraphic, Monospace }
enum class FracStyle { Auto, Display, Text }
enum class AccentKind { Hat, Bar, Overline, Underline, Vec, Tilde, Dot, Ddot }
enum class MatrixAlign { Center, Left, Aligned }
