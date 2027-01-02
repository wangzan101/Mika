package com.wangzan101.mika.ui.math

/**
 * Recursive-descent parser for a practical LaTeX math subset (fractions, radicals, scripts,
 * big operators with limits, matrices/cases/aligned, Greek letters, accents, sized delimiters).
 *
 * Returns null on incomplete, malformed, overly nested, or unsupported commands so callers can
 * fall back cleanly to displaying the raw LaTeX source verbatim.
 */
object MathParser {
    private const val MAX_DEPTH = 24
    private const val MAX_TOKENS = 1024

    fun parse(latex: String): MathNode? {
        val trimmed = latex.trim()
        if (trimmed.isEmpty()) return null
        val tokens = tokenize(trimmed) ?: return null
        if (tokens.isEmpty()) return null
        val state = State(tokens)
        val node = state.parseSequence(stopOn = null, depth = 0) ?: return null
        if (!state.atEnd) return null
        return node
    }

    private sealed interface Tok {
        data class Cmd(val name: String) : Tok
        data class Ch(val c: Char) : Tok
        data object LBrace : Tok
        data object RBrace : Tok
        data object LBracket : Tok
        data object RBracket : Tok
        data object Caret : Tok
        data object Underscore : Tok
        data object Amp : Tok
        data object RowBreak : Tok
        /** Raw text extracted inside \text{...}, \mathrm{...}, etc. */
        data class RawText(val cmd: String, val value: String) : Tok
    }

    private fun tokenize(src: String): List<Tok>? {
        val out = ArrayList<Tok>()
        var i = 0
        val n = src.length
        while (i < n) {
            if (out.size >= MAX_TOKENS) return null
            val c = src[i]
            when {
                c.isWhitespace() -> i++
                c == '%' -> {
                    // LaTeX line comment
                    while (i < n && src[i] != '\n') i++
                }
                c == '{' -> { out += Tok.LBrace; i++ }
                c == '}' -> { out += Tok.RBrace; i++ }
                c == '[' -> { out += Tok.LBracket; i++ }
                c == ']' -> { out += Tok.RBracket; i++ }
                c == '^' -> { out += Tok.Caret; i++ }
                c == '_' -> { out += Tok.Underscore; i++ }
                c == '&' -> { out += Tok.Amp; i++ }
                c == '~' -> { out += Tok.Cmd(" "); i++ }
                c == '\\' -> {
                    if (i + 1 >= n) return null
                    val next = src[i + 1]
                    if (next == '\\') {
                        out += Tok.RowBreak
                        i += 2
                        // Optional vertical spacing like \\[4pt]
                        var j = i
                        while (j < n && src[j] == ' ') j++
                        if (j < n && src[j] == '[') {
                            val close = src.indexOf(']', j + 1)
                            if (close < 0) return null
                            i = close + 1
                        }
                    } else if (next.isLetter()) {
                        var j = i + 1
                        while (j < n && src[j].isLetter()) j++
                        val name = src.substring(i + 1, j)
                        i = j
                        if (name in RAW_TEXT_CMDS) {
                            while (i < n && src[i].isWhitespace()) i++
                            if (i >= n || src[i] != '{') return null
                            val extracted = readBalancedBraces(src, i) ?: return null
                            out += Tok.RawText(name, extracted.first)
                            i = extracted.second
                        } else {
                            out += Tok.Cmd(name)
                        }
                    } else {
                        out += Tok.Cmd(next.toString())
                        i += 2
                    }
                }
                else -> { out += Tok.Ch(c); i++ }
            }
        }
        return out
    }

    /** Reads `{...}` starting at [openIndex], returning `(innerText, indexAfterClose)` or null. */
    private fun readBalancedBraces(src: String, openIndex: Int): Pair<String, Int>? {
        var depth = 0
        var i = openIndex
        val sb = StringBuilder()
        while (i < src.length) {
            val c = src[i]
            if (c == '\\' && i + 1 < src.length) {
                val next = src[i + 1]
                if (next in "{}$%&_#\\") {
                    if (depth > 0) sb.append(next)
                    i += 2
                    continue
                }
            }
            if (c == '{') {
                if (depth > 0) sb.append(c)
                depth++
            } else if (c == '}') {
                depth--
                if (depth == 0) return sb.toString() to (i + 1)
                sb.append(c)
            } else if (depth > 0) {
                sb.append(c)
            }
            i++
        }
        return null
    }

    private enum class StopKind { RBrace, Right, EndEnv, CellOrRow }

    private class State(private val tokens: List<Tok>) {
        var pos = 0
        val atEnd: Boolean get() = pos >= tokens.size
        private fun peek(offset: Int = 0): Tok? = tokens.getOrNull(pos + offset)
        private fun take(): Tok? = if (pos < tokens.size) tokens[pos++] else null

        fun parseSequence(stopOn: StopKind?, depth: Int): MathNode? {
            if (depth > MAX_DEPTH) return null
            val items = ArrayList<MathNode>()
            while (!atEnd) {
                val t = peek() ?: break
                if (shouldStop(t, stopOn)) break
                val atom = parseAtomWithScripts(depth, prev = items.lastOrNull()) ?: return null
                items += atom
            }
            return when (items.size) {
                0 -> MathNode.Row(emptyList())
                1 -> items[0]
                else -> MathNode.Row(items)
            }
        }

        private fun shouldStop(t: Tok, stopOn: StopKind?): Boolean = when (stopOn) {
            null -> false
            StopKind.RBrace -> t is Tok.RBrace
            StopKind.Right -> t is Tok.Cmd && t.name == "right"
            StopKind.EndEnv -> t is Tok.Cmd && t.name == "end"
            StopKind.CellOrRow -> t is Tok.Amp || t is Tok.RowBreak || (t is Tok.Cmd && t.name == "end")
        }

        private fun parseAtomWithScripts(depth: Int, prev: MathNode?): MathNode? {
            var base = parseAtom(depth, prev) ?: return null
            var sub: MathNode? = null
            var sup: MathNode? = null
            var limitsOverride: Boolean? = null

            while (!atEnd) {
                when (val t = peek()) {
                    is Tok.Cmd -> {
                        if (t.name == "limits") {
                            take(); limitsOverride = true
                        } else if (t.name == "nolimits") {
                            take(); limitsOverride = false
                        } else break
                    }
                    is Tok.Underscore -> {
                        if (sub != null) return null
                        take()
                        sub = parseRequiredArg(depth + 1) ?: return null
                    }
                    is Tok.Caret -> {
                        if (sup != null) return null
                        take()
                        sup = parseRequiredArg(depth + 1) ?: return null
                    }
                    is Tok.Ch -> {
                        if (t.c != '\'') break
                        var primes = 0
                        while (peek() == Tok.Ch('\'')) { take(); primes++ }
                        val primeText = when (primes) {
                            1 -> "′"
                            2 -> "″"
                            3 -> "‴"
                            else -> "′".repeat(primes)
                        }
                        val primeNode = MathNode.Operator(primeText, spaced = false)
                        sup = if (sup == null) primeNode else MathNode.Row(listOf(sup, primeNode))
                    }
                    else -> break
                }
            }

            if (base is MathNode.BigOp && (sub != null || sup != null || limitsOverride != null)) {
                return base.copy(
                    sub = sub ?: base.sub,
                    sup = sup ?: base.sup,
                    stackedInDisplay = limitsOverride ?: base.stackedInDisplay,
                )
            }
            if (sub != null || sup != null) {
                base = MathNode.Script(base, sub = sub, sup = sup)
            }
            return base
        }

        /** Parses a single TeX argument: either `{ ... }` or one single atom token. */
        private fun parseRequiredArg(depth: Int): MathNode? {
            if (depth > MAX_DEPTH || atEnd) return null
            return when (peek()) {
                is Tok.LBrace -> parseGroup(depth)
                is Tok.RBrace, is Tok.Caret, is Tok.Underscore, is Tok.Amp, is Tok.RowBreak -> null
                else -> parseAtom(depth, prev = null)
            }
        }

        private fun parseGroup(depth: Int): MathNode? {
            if (depth > MAX_DEPTH || take() !is Tok.LBrace) return null
            val content = parseSequence(StopKind.RBrace, depth + 1) ?: return null
            if (take() !is Tok.RBrace) return null
            return content
        }

        private fun parseAtom(depth: Int, prev: MathNode?): MathNode? {
            if (depth > MAX_DEPTH) return null
            val t = peek() ?: return null
            return when (t) {
                is Tok.LBrace -> parseGroup(depth)
                is Tok.RBrace, is Tok.Amp, is Tok.RowBreak -> null
                is Tok.Caret, is Tok.Underscore -> null
                is Tok.LBracket -> { take(); MathNode.Operator("[", spaced = false) }
                is Tok.RBracket -> { take(); MathNode.Operator("]", spaced = false) }
                is Tok.RawText -> {
                    take()
                    val style = when (t.cmd) {
                        "textbf" -> MathStyle.Bold
                        "textit" -> MathStyle.Italic
                        "texttt", "mathtt" -> MathStyle.Monospace
                        else -> MathStyle.Normal
                    }
                    MathNode.Text(t.value, style)
                }
                is Tok.Ch -> parseCharAtom(prev)
                is Tok.Cmd -> parseCommand(depth)
            }
        }

        private fun parseCharAtom(prev: MathNode?): MathNode {
            val first = (take() as Tok.Ch).c
            if (first.isDigit()) {
                val sb = StringBuilder().append(first)
                while (true) {
                    val next = (peek() as? Tok.Ch)?.c ?: break
                    if (next.isDigit()) {
                        sb.append(next); take()
                    } else if (next == '.' && (peek(1) as? Tok.Ch)?.c?.isDigit() == true) {
                        sb.append(next); take()
                    } else break
                }
                return MathNode.Number(sb.toString())
            }
            if (first in 'a'..'z' || first in 'A'..'Z') {
                return MathNode.Ident(first.toString(), italic = true)
            }
            return when (first) {
                '-' -> {
                    val unary = isUnaryContext(prev)
                    MathNode.Operator("−", spaced = !unary)
                }
                '+' -> {
                    val unary = isUnaryContext(prev)
                    MathNode.Operator("+", spaced = !unary)
                }
                '*' -> MathNode.Operator("∗", spaced = true)
                '=' -> MathNode.Operator("=", spaced = true)
                '<' -> MathNode.Operator("<", spaced = true)
                '>' -> MathNode.Operator(">", spaced = true)
                ',' -> MathNode.Operator(",", spaced = false)
                ';' -> MathNode.Operator(";", spaced = false)
                ':' -> MathNode.Operator(":", spaced = true)
                '!' -> MathNode.Operator("!", spaced = false)
                '/' -> MathNode.Operator("/", spaced = false)
                '(', ')', '|' -> MathNode.Operator(first.toString(), spaced = false)
                else -> MathNode.Text(first.toString())
            }
        }

        private fun isUnaryContext(prev: MathNode?): Boolean = when (prev) {
            null -> true
            is MathNode.Operator -> prev.symbol !in setOf(")", "]", "}", "|", "!", "′", "″", "‴")
            else -> false
        }

        private fun parseCommand(depth: Int): MathNode? {
            val name = (take() as Tok.Cmd).name
            // Style hints (no-op modifiers)
            if (name in STYLE_HINTS) return MathNode.Space(0f)

            // Spacing commands
            SPACES[name]?.let { return MathNode.Space(it) }

            // Fractions
            when (name) {
                "frac", "cfrac" -> return parseFraction(FracStyle.Auto, depth)
                "dfrac" -> return parseFraction(FracStyle.Display, depth)
                "tfrac" -> return parseFraction(FracStyle.Text, depth)
                "binom", "dbinom", "tbinom" -> {
                    val top = parseRequiredArg(depth + 1) ?: return null
                    val bot = parseRequiredArg(depth + 1) ?: return null
                    return MathNode.Matrix(
                        rows = listOf(listOf(top), listOf(bot)),
                        leftDelim = "(",
                        rightDelim = ")",
                        align = MatrixAlign.Center,
                    )
                }
                "sqrt" -> {
                    var index: MathNode? = null
                    if (peek() is Tok.LBracket) {
                        take()
                        val idxItems = ArrayList<MathNode>()
                        while (!atEnd && peek() !is Tok.RBracket) {
                            idxItems += parseAtomWithScripts(depth + 1, idxItems.lastOrNull()) ?: return null
                        }
                        if (take() !is Tok.RBracket) return null
                        index = when (idxItems.size) {
                            0 -> null
                            1 -> idxItems[0]
                            else -> MathNode.Row(idxItems)
                        }
                    }
                    val radicand = parseRequiredArg(depth + 1) ?: return null
                    return MathNode.Root(radicand, index)
                }
                "left" -> return parseLeftRight(depth)
                "right" -> return null // unmatched \right
                "big", "Big", "bigg", "Bigg", "bigl", "bigr", "Bigl", "Bigr", "biggl", "biggr", "Biggl", "Biggr" -> {
                    val d = readDelimiter() ?: return null
                    return if (d.isEmpty()) MathNode.Space(0f) else MathNode.Operator(d, spaced = false)
                }
                "begin" -> return parseEnvironment(depth)
                "end" -> return null // unmatched \end
                "not" -> return parseNot()
                "pmod" -> {
                    val arg = parseRequiredArg(depth + 1) ?: return null
                    return MathNode.Row(
                        listOf(
                            MathNode.Space(0.45f),
                            MathNode.Operator("(", spaced = false),
                            MathNode.Text("mod"),
                            MathNode.Space(0.25f),
                            arg,
                            MathNode.Operator(")", spaced = false),
                        ),
                    )
                }
                "mod" -> {
                    val arg = parseRequiredArg(depth + 1) ?: return null
                    return MathNode.Row(
                        listOf(
                            MathNode.Space(0.45f),
                            MathNode.Text("mod"),
                            MathNode.Space(0.25f),
                            arg,
                        ),
                    )
                }
            }

            // Styled wrappers: \mathbf, \mathbb, \mathcal, \mathrm, \mathit, \bm, \boldsymbol
            STYLED_WRAPPERS[name]?.let { style ->
                val inner = parseRequiredArg(depth + 1) ?: return null
                return applyStyle(inner, style)
            }

            // Accents: \hat, \vec, \bar, \overline, \underline, \tilde, \dot, \ddot
            ACCENTS[name]?.let { kind ->
                val inner = parseRequiredArg(depth + 1) ?: return null
                return MathNode.Accent(kind, inner)
            }

            // Big operators
            BIG_OPS[name]?.let { spec ->
                return MathNode.BigOp(
                    symbol = spec.symbol,
                    wordOp = spec.wordOp,
                    stackedInDisplay = spec.stackedInDisplay,
                )
            }

            // Named upright functions (\sin, \cos, \log, ...)
            if (name in NAMED_FUNCTIONS) {
                return MathNode.Text(name, MathStyle.Normal)
            }

            // Greek letters
            GREEK_ITALIC[name]?.let { return MathNode.Ident(it, italic = true) }
            GREEK_UPRIGHT[name]?.let { return MathNode.Ident(it, italic = false) }

            // Binary / relation / arrow operators
            SPACED_OPERATORS[name]?.let { return MathNode.Operator(it, spaced = true) }
            UNSPACED_SYMBOLS[name]?.let { return MathNode.Operator(it, spaced = false) }

            // Unsupported command -> return null so caller preserves raw LaTeX source verbatim.
            return null
        }

        private fun parseFraction(style: FracStyle, depth: Int): MathNode? {
            val num = parseRequiredArg(depth + 1) ?: return null
            val den = parseRequiredArg(depth + 1) ?: return null
            return MathNode.Fraction(num, den, style)
        }

        private fun parseLeftRight(depth: Int): MathNode? {
            val left = readDelimiter() ?: return null
            val inner = parseSequence(StopKind.Right, depth + 1) ?: return null
            val rightCmd = take() as? Tok.Cmd ?: return null
            if (rightCmd.name != "right") return null
            val right = readDelimiter() ?: return null
            return MathNode.Delimited(left, right, inner)
        }

        private fun readDelimiter(): String? = when (val t = take()) {
            is Tok.Ch -> when (t.c) {
                '.' -> ""
                '(', ')', '|' -> t.c.toString()
                '/' -> "/"
                else -> null
            }
            is Tok.LBracket -> "["
            is Tok.RBracket -> "]"
            is Tok.Cmd -> DELIM_CMDS[t.name]
            else -> null
        }

        private fun parseNot(): MathNode? = when (val next = take()) {
            is Tok.Ch -> when (next.c) {
                '=' -> MathNode.Operator("≠", spaced = true)
                '<' -> MathNode.Operator("≮", spaced = true)
                '>' -> MathNode.Operator("≯", spaced = true)
                else -> null
            }
            is Tok.Cmd -> when (next.name) {
                "in" -> MathNode.Operator("∉", spaced = true)
                "subset" -> MathNode.Operator("⊄", spaced = true)
                "subseteq" -> MathNode.Operator("⊈", spaced = true)
                "equiv" -> MathNode.Operator("≢", spaced = true)
                "sim" -> MathNode.Operator("≁", spaced = true)
                "approx" -> MathNode.Operator("≉", spaced = true)
                "mid" -> MathNode.Operator("∤", spaced = true)
                else -> null
            }
            else -> null
        }

        private fun parseEnvironment(depth: Int): MathNode? {
            val envName = readEnvName() ?: return null
            val spec = ENVIRONMENTS[envName] ?: return null
            // \begin{array}{ccc} carries a required column-spec brace group.
            if (envName == "array") {
                if (peek() !is Tok.LBrace) return null
                parseGroup(depth + 1) ?: return null
            }
            val rows = ArrayList<List<MathNode>>()
            var currentRow = ArrayList<MathNode>()
            while (!atEnd) {
                val cell = parseSequence(StopKind.CellOrRow, depth + 1) ?: return null
                currentRow += cell
                when (val sep = peek()) {
                    is Tok.Amp -> { take() }
                    is Tok.RowBreak -> {
                        take()
                        rows += currentRow
                        currentRow = ArrayList()
                    }
                    is Tok.Cmd -> {
                        if (sep.name != "end") return null
                        take()
                        val endName = readEnvName() ?: return null
                        if (endName != envName) return null
                        if (currentRow.any { it !is MathNode.Row || it.items.isNotEmpty() } || rows.isEmpty()) {
                            rows += currentRow
                        }
                        return MathNode.Matrix(rows, spec.left, spec.right, spec.align)
                    }
                    else -> return null
                }
            }
            return null
        }

        private fun readEnvName(): String? {
            if (take() !is Tok.LBrace) return null
            val sb = StringBuilder()
            while (!atEnd) {
                val t = take() ?: return null
                when (t) {
                    is Tok.RBrace -> return sb.toString().takeIf { it.isNotEmpty() }
                    is Tok.Ch -> sb.append(t.c)
                    else -> return null
                }
            }
            return null
        }

        private fun applyStyle(node: MathNode, style: MathStyle): MathNode = when (node) {
            is MathNode.Row -> MathNode.Row(node.items.map { applyStyle(it, style) })
            is MathNode.Ident -> styledText(node.value, style)
            is MathNode.Number -> MathNode.Text(node.value, style)
            is MathNode.Text -> styledText(node.value, style)
            is MathNode.Script -> node.copy(base = applyStyle(node.base, style))
            else -> node
        }

        private fun styledText(text: String, style: MathStyle): MathNode = when (style) {
            MathStyle.Blackboard -> MathNode.Text(text.map { BLACKBOARD[it] ?: it.toString() }.joinToString(""), MathStyle.Bold)
            MathStyle.Calligraphic -> MathNode.Text(text.map { CALLIGRAPHIC[it] ?: it.toString() }.joinToString(""), MathStyle.Italic)
            MathStyle.Normal -> MathNode.Text(text, MathStyle.Normal)
            MathStyle.Bold -> MathNode.Text(text, MathStyle.Bold)
            MathStyle.Italic -> MathNode.Text(text, MathStyle.Italic)
            MathStyle.Monospace -> MathNode.Text(text, MathStyle.Monospace)
        }
    }

    private data class BigOpSpec(val symbol: String, val wordOp: Boolean = false, val stackedInDisplay: Boolean = true)
    private data class EnvSpec(val left: String, val right: String, val align: MatrixAlign)

    private val RAW_TEXT_CMDS = setOf("text", "textrm", "textbf", "textit", "texttt", "mbox", "operatorname")
    private val STYLE_HINTS = setOf("displaystyle", "textstyle", "scriptstyle", "scriptscriptstyle")

    private val SPACES = mapOf(
        "," to 0.17f,
        ":" to 0.22f,
        ";" to 0.28f,
        "!" to -0.14f,
        " " to 0.28f,
        "thinspace" to 0.17f,
        "enspace" to 0.5f,
        "quad" to 1.0f,
        "qquad" to 2.0f,
    )

    private val STYLED_WRAPPERS = mapOf(
        "mathrm" to MathStyle.Normal,
        "mathbf" to MathStyle.Bold,
        "boldsymbol" to MathStyle.Bold,
        "bm" to MathStyle.Bold,
        "mathit" to MathStyle.Italic,
        "mathbb" to MathStyle.Blackboard,
        "mathcal" to MathStyle.Calligraphic,
        "mathtt" to MathStyle.Monospace,
    )

    private val ACCENTS = mapOf(
        "hat" to AccentKind.Hat,
        "widehat" to AccentKind.Hat,
        "bar" to AccentKind.Bar,
        "overline" to AccentKind.Overline,
        "underline" to AccentKind.Underline,
        "vec" to AccentKind.Vec,
        "overrightarrow" to AccentKind.Vec,
        "tilde" to AccentKind.Tilde,
        "widetilde" to AccentKind.Tilde,
        "dot" to AccentKind.Dot,
        "ddot" to AccentKind.Ddot,
    )

    private val BIG_OPS = mapOf(
        "sum" to BigOpSpec("∑"),
        "prod" to BigOpSpec("∏"),
        "coprod" to BigOpSpec("∐"),
        "bigcup" to BigOpSpec("⋃"),
        "bigcap" to BigOpSpec("⋂"),
        "bigoplus" to BigOpSpec("⨁"),
        "bigotimes" to BigOpSpec("⨂"),
        "bigvee" to BigOpSpec("⋁"),
        "bigwedge" to BigOpSpec("⋀"),
        "int" to BigOpSpec("∫", stackedInDisplay = false),
        "iint" to BigOpSpec("∬", stackedInDisplay = false),
        "iiint" to BigOpSpec("∭", stackedInDisplay = false),
        "oint" to BigOpSpec("∮", stackedInDisplay = false),
        "lim" to BigOpSpec("lim", wordOp = true),
        "limsup" to BigOpSpec("lim sup", wordOp = true),
        "liminf" to BigOpSpec("lim inf", wordOp = true),
        "max" to BigOpSpec("max", wordOp = true),
        "min" to BigOpSpec("min", wordOp = true),
        "sup" to BigOpSpec("sup", wordOp = true),
        "inf" to BigOpSpec("inf", wordOp = true),
        "det" to BigOpSpec("det", wordOp = true),
        "argmax" to BigOpSpec("arg max", wordOp = true),
        "argmin" to BigOpSpec("arg min", wordOp = true),
    )

    private val NAMED_FUNCTIONS = setOf(
        "sin", "cos", "tan", "cot", "sec", "csc",
        "arcsin", "arccos", "arctan", "sinh", "cosh", "tanh", "coth",
        "log", "ln", "lg", "exp", "arg", "deg", "dim", "gcd", "hom", "ker", "Pr", "bmod",
    )

    private val GREEK_ITALIC = mapOf(
        "alpha" to "α", "beta" to "β", "gamma" to "γ", "delta" to "δ",
        "epsilon" to "ϵ", "varepsilon" to "ε", "zeta" to "ζ", "eta" to "η",
        "theta" to "θ", "vartheta" to "ϑ", "iota" to "ι", "kappa" to "κ",
        "lambda" to "λ", "mu" to "μ", "nu" to "ν", "xi" to "ξ",
        "omicron" to "ο", "pi" to "π", "varpi" to "ϖ", "rho" to "ρ",
        "varrho" to "ϱ", "sigma" to "σ", "varsigma" to "ς", "tau" to "τ",
        "upsilon" to "υ", "phi" to "ϕ", "varphi" to "φ", "chi" to "χ",
        "psi" to "ψ", "omega" to "ω", "ell" to "ℓ",
    )

    private val GREEK_UPRIGHT = mapOf(
        "Gamma" to "Γ", "Delta" to "Δ", "Theta" to "Θ", "Lambda" to "Λ",
        "Xi" to "Ξ", "Pi" to "Π", "Sigma" to "Σ", "Upsilon" to "Υ",
        "Phi" to "Φ", "Psi" to "Ψ", "Omega" to "Ω",
    )

    private val SPACED_OPERATORS = mapOf(
        "pm" to "±", "mp" to "∓", "times" to "×", "div" to "÷", "cdot" to "·",
        "ast" to "∗", "star" to "⋆", "circ" to "∘", "bullet" to "•",
        "oplus" to "⊕", "otimes" to "⊗", "odot" to "⊙",
        "le" to "≤", "leq" to "≤", "ge" to "≥", "geq" to "≥",
        "ne" to "≠", "neq" to "≠", "approx" to "≈", "equiv" to "≡",
        "sim" to "∼", "simeq" to "≃", "cong" to "≅", "propto" to "∝",
        "ll" to "≪", "gg" to "≫",
        "in" to "∈", "notin" to "∉", "ni" to "∋",
        "subset" to "⊂", "subseteq" to "⊆", "supset" to "⊃", "supseteq" to "⊇",
        "cup" to "∪", "cap" to "∩", "setminus" to "∖",
        "land" to "∧", "wedge" to "∧", "lor" to "∨", "vee" to "∨",
        "to" to "→", "rightarrow" to "→", "leftarrow" to "←", "gets" to "←",
        "leftrightarrow" to "↔", "Rightarrow" to "⇒", "Leftarrow" to "⇐",
        "Leftrightarrow" to "⇔", "iff" to "⟺", "implies" to "⟹",
        "longrightarrow" to "⟶", "longleftarrow" to "⟵", "longleftrightarrow" to "⟷",
        "mapsto" to "↦", "mid" to "∣", "nmid" to "∤", "parallel" to "∥", "perp" to "⊥",
        "colon" to ":",
    )

    private val UNSPACED_SYMBOLS = mapOf(
        "cdots" to "⋯", "ldots" to "…", "dots" to "…", "vdots" to "⋮", "ddots" to "⋱",
        "emptyset" to "∅", "varnothing" to "∅",
        "forall" to "∀", "exists" to "∃", "nexists" to "∄", "neg" to "¬", "lnot" to "¬",
        "infty" to "∞", "partial" to "∂", "nabla" to "∇",
        "angle" to "∠", "triangle" to "△", "square" to "□", "degree" to "°",
        "prime" to "′", "dagger" to "†", "ddagger" to "‡",
        "hbar" to "ℏ", "Re" to "ℜ", "Im" to "ℑ", "aleph" to "ℵ", "wp" to "℘",
        "therefore" to "∴", "because" to "∵",
        "uparrow" to "↑", "downarrow" to "↓", "updownarrow" to "↕",
        "Uparrow" to "⇑", "Downarrow" to "⇓",
        "vert" to "|", "lvert" to "|", "rvert" to "|",
        "|" to "‖", "Vert" to "‖", "lVert" to "‖", "rVert" to "‖",
        "langle" to "⟨", "rangle" to "⟩", "lfloor" to "⌊", "rfloor" to "⌋", "lceil" to "⌈", "rceil" to "⌉",
        "{" to "{", "}" to "}", "%" to "%", "$" to "$", "&" to "&", "#" to "#", "_" to "_",
        "backslash" to "\\",
    )

    private val DELIM_CMDS = mapOf(
        "{" to "{", "}" to "}",
        "|" to "‖", "Vert" to "‖", "lVert" to "‖", "rVert" to "‖",
        "vert" to "|", "lvert" to "|", "rvert" to "|",
        "langle" to "⟨", "rangle" to "⟩",
        "lfloor" to "⌊", "rfloor" to "⌋",
        "lceil" to "⌈", "rceil" to "⌉",
        "backslash" to "\\",
    )

    private val ENVIRONMENTS = mapOf(
        "matrix" to EnvSpec("", "", MatrixAlign.Center),
        "smallmatrix" to EnvSpec("", "", MatrixAlign.Center),
        "pmatrix" to EnvSpec("(", ")", MatrixAlign.Center),
        "bmatrix" to EnvSpec("[", "]", MatrixAlign.Center),
        "Bmatrix" to EnvSpec("{", "}", MatrixAlign.Center),
        "vmatrix" to EnvSpec("|", "|", MatrixAlign.Center),
        "Vmatrix" to EnvSpec("‖", "‖", MatrixAlign.Center),
        "cases" to EnvSpec("{", "", MatrixAlign.Left),
        "dcases" to EnvSpec("{", "", MatrixAlign.Left),
        "aligned" to EnvSpec("", "", MatrixAlign.Aligned),
        "align" to EnvSpec("", "", MatrixAlign.Aligned),
        "align*" to EnvSpec("", "", MatrixAlign.Aligned),
        "split" to EnvSpec("", "", MatrixAlign.Aligned),
        "gather" to EnvSpec("", "", MatrixAlign.Center),
        "gather*" to EnvSpec("", "", MatrixAlign.Center),
        "gathered" to EnvSpec("", "", MatrixAlign.Center),
        "array" to EnvSpec("", "", MatrixAlign.Center),
    )

    private val BLACKBOARD = mapOf(
        'C' to "ℂ", 'H' to "ℍ", 'N' to "ℕ", 'P' to "ℙ", 'Q' to "ℚ", 'R' to "ℝ", 'Z' to "ℤ",
        'A' to "𝔸", 'B' to "𝔹", 'D' to "𝔻", 'E' to "𝔼", 'F' to "𝔽", 'G' to "𝔾", 'I' to "𝕀",
        'J' to "𝕁", 'K' to "𝕂", 'L' to "𝕃", 'M' to "𝕄", 'O' to "𝕆", 'S' to "𝕊", 'T' to "𝕋",
        'U' to "𝕌", 'V' to "𝕍", 'W' to "𝕎", 'X' to "𝕏", 'Y' to "𝕐",
    )

    private val CALLIGRAPHIC = mapOf(
        'A' to "𝒜", 'B' to "ℬ", 'C' to "𝒞", 'D' to "𝒟", 'E' to "ℰ", 'F' to "ℱ", 'G' to "𝒢",
        'H' to "ℋ", 'I' to "ℐ", 'J' to "𝒥", 'K' to "𝒦", 'L' to "ℒ", 'M' to "ℳ", 'N' to "𝒩",
        'O' to "𝒪", 'P' to "𝒫", 'Q' to "𝒬", 'R' to "ℛ", 'S' to "𝒮", 'T' to "𝒯", 'U' to "𝒰",
        'V' to "𝒱", 'W' to "𝒲", 'X' to "𝒳", 'Y' to "𝒴", 'Z' to "𝒵",
    )
}
