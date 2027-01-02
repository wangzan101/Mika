package com.wangzan101.mika.ui.math

/**
 * Extracts LaTeX math spans (`$$...$$`, `\[...\]`, `$...$`, `\(...\)`) from Markdown before
 * CommonMark parses it, protecting fenced/indented/inline code blocks and currency amounts
 * (`$5 and $10`, `$100-$200`).
 *
 * Extracted formulas are replaced with unique private-use placeholders so CommonMark does not
 * reinterpret `_`, `*`, or `\\` inside LaTeX as emphasis or escapes. Formulas that fail to parse
 * keep [MathEntry.node] == null and are restored verbatim as raw LaTeX source.
 */
internal object MathExtractor {
    private const val SENTINEL_START = '\uE010'
    private const val SENTINEL_END = '\uE011'
    private val FENCE_LINE = Regex("""^((?: {0,3}> ?)*) {0,3}(`{3,}|~{3,})(.*)$""")
    private val QUOTE_PREFIX = Regex("""^((?: {0,3}> ?)+)""")

    data class MathEntry(
        val id: String,
        val rawLatex: String,
        val rawWithDelimiters: String,
        val display: Boolean,
        val node: MathNode?,
    )

    data class Extracted(
        val markdown: String,
        val entries: Map<String, MathEntry>,
    ) {
        val hasMath: Boolean get() = entries.isNotEmpty()
    }

    fun placeholder(id: String): String = "$SENTINEL_START$id$SENTINEL_END"

    fun findPlaceholder(text: String, startIndex: Int = 0): MatchResult? = PLACEHOLDER_RE.find(text, startIndex)

    fun extractSolePlaceholderId(text: String): String? {
        val trimmed = text.trim()
        val m = SOLE_PLACEHOLDER_RE.matchEntire(trimmed) ?: return null
        return m.groupValues[1]
    }

    private val PLACEHOLDER_RE = Regex("""\uE010(m\d+)\uE011""")
    private val SOLE_PLACEHOLDER_RE = Regex("""^\uE010(m\d+)\uE011$""")

    fun extract(markdown: String): Extracted {
        if ('$' !in markdown && '\\' !in markdown) return Extracted(markdown, emptyMap())
        // Avoid colliding with literal PUA characters if the input somehow contains them.
        if (SENTINEL_START in markdown || SENTINEL_END in markdown) return Extracted(markdown, emptyMap())

        val entries = LinkedHashMap<String, MathEntry>()
        val out = StringBuilder(markdown.length)
        var i = 0
        val n = markdown.length
        var lineStart = true
        var prevLineBlank = true
        var fenceChar: Char? = null
        var fenceLen = 0
        var nextId = 0

        fun addEntry(rawLatex: String, rawWithDelimiters: String, display: Boolean): MathEntry {
            val id = "m${nextId++}"
            val node = MathParser.parse(rawLatex)
            return MathEntry(id, rawLatex, rawWithDelimiters, display, node).also { entries[id] = it }
        }

        while (i < n) {
            if (lineStart) {
                val lineEnd = markdown.indexOf('\n', i).let { if (it < 0) n else it }
                val line = markdown.substring(i, lineEnd)

                // Track fenced code blocks (including inside blockquotes).
                val fenceMatch = FENCE_LINE.matchEntire(line)
                if (fenceMatch != null) {
                    val run = fenceMatch.groupValues[2]
                    val rest = fenceMatch.groupValues[3]
                    if (fenceChar == null) {
                        if (run[0] == '~' || '`' !in rest) {
                            fenceChar = run[0]
                            fenceLen = run.length
                        }
                    } else if (run[0] == fenceChar && run.length >= fenceLen && rest.isBlank()) {
                        fenceChar = null
                        fenceLen = 0
                    }
                    out.append(line)
                    if (lineEnd < n) out.append('\n')
                    i = if (lineEnd < n) lineEnd + 1 else n
                    prevLineBlank = false
                    lineStart = true
                    continue
                }

                if (fenceChar != null) {
                    out.append(line)
                    if (lineEnd < n) out.append('\n')
                    i = if (lineEnd < n) lineEnd + 1 else n
                    lineStart = true
                    continue
                }

                // Indented code block line (4+ spaces or tab after blank line / start of doc).
                if (prevLineBlank && (line.startsWith("    ") || line.startsWith("\t"))) {
                    out.append(line)
                    if (lineEnd < n) out.append('\n')
                    i = if (lineEnd < n) lineEnd + 1 else n
                    // Indented code continues across consecutive indented or blank lines.
                    prevLineBlank = true
                    lineStart = true
                    continue
                }

                if (line.isBlank()) {
                    out.append(line)
                    if (lineEnd < n) out.append('\n')
                    i = if (lineEnd < n) lineEnd + 1 else n
                    prevLineBlank = true
                    lineStart = true
                    continue
                }
            }

            if (fenceChar != null) {
                out.append(markdown[i])
                lineStart = markdown[i] == '\n'
                i++
                continue
            }

            val c = markdown[i]

            if (c == '\n') {
                out.append('\n')
                i++
                lineStart = true
                prevLineBlank = false
                continue
            }

            // Inline code span (`...` or ``...``)
            if (c == '`') {
                val ticks = runLength(markdown, i, '`')
                val close = findClosingBackticks(markdown, i + ticks, ticks)
                if (close >= 0) {
                    out.append(markdown, i, close + ticks)
                    i = close + ticks
                    lineStart = false
                    prevLineBlank = false
                    continue
                }
                out.append(markdown, i, i + ticks)
                i += ticks
                lineStart = false
                prevLineBlank = false
                continue
            }

            // Backslash sequences: check \[...\] and \(...\) before general escape handling.
            if (c == '\\' && i + 1 < n) {
                val next = markdown[i + 1]
                if (next == '[') {
                    val close = findClosingBracketMath(markdown, i + 2)
                    if (close >= 0) {
                        val rawInner = markdown.substring(i + 2, close)
                        val quotePrefix = currentLineQuotePrefix(markdown, i)
                        val cleanInner = stripQuotePrefixes(rawInner, quotePrefix)
                        val rawAll = markdown.substring(i, close + 2)
                        val entry = addEntry(cleanInner, rawAll, display = !isInsideTableLine(markdown, i))
                        emitMathPlaceholder(out, entry, markdown, i, close + 2, quotePrefix)
                        i = close + 2
                        lineStart = false
                        prevLineBlank = false
                        continue
                    }
                } else if (next == '(') {
                    val close = findClosingParenMath(markdown, i + 2)
                    if (close >= 0) {
                        val rawInner = markdown.substring(i + 2, close)
                        val rawAll = markdown.substring(i, close + 2)
                        val entry = addEntry(rawInner, rawAll, display = false)
                        out.append(placeholder(entry.id))
                        i = close + 2
                        lineStart = false
                        prevLineBlank = false
                        continue
                    }
                }
                // General Markdown backslash escape (including \\, \$, etc.): emit both characters untouched.
                out.append(c).append(next)
                i += 2
                lineStart = false
                prevLineBlank = false
                continue
            }

            // Dollar math: $$...$$ (display) or $...$ (inline)
            if (c == '$') {
                if (i + 1 < n && markdown[i + 1] == '$') {
                    val close = findClosingDoubleDollar(markdown, i + 2)
                    if (close >= 0) {
                        val rawInner = markdown.substring(i + 2, close)
                        if (rawInner.isNotBlank()) {
                            val quotePrefix = currentLineQuotePrefix(markdown, i)
                            val cleanInner = stripQuotePrefixes(rawInner, quotePrefix)
                            val rawAll = markdown.substring(i, close + 2)
                            val entry = addEntry(cleanInner, rawAll, display = !isInsideTableLine(markdown, i))
                            emitMathPlaceholder(out, entry, markdown, i, close + 2, quotePrefix)
                            i = close + 2
                            lineStart = false
                            prevLineBlank = false
                            continue
                        }
                    }
                    // Unclosed or empty $$: emit both '$' literally so inline scanner does not misread them.
                    out.append("$$")
                    i += 2
                    lineStart = false
                    prevLineBlank = false
                    continue
                } else {
                    val close = findClosingInlineDollar(markdown, i + 1)
                    if (close >= 0) {
                        val rawInner = markdown.substring(i + 1, close)
                        val rawAll = markdown.substring(i, close + 1)
                        val entry = addEntry(rawInner, rawAll, display = false)
                        out.append(placeholder(entry.id))
                        i = close + 1
                        lineStart = false
                        prevLineBlank = false
                        continue
                    }
                }
            }

            out.append(c)
            i++
            lineStart = false
            prevLineBlank = false
        }

        return Extracted(out.toString(), entries)
    }

    /**
     * Returns index ranges inside [source] occupied by closed math spans or trailing unclosed
     * math openers (`$$`, `\[`, `\(`, `$`) so [com.wangzan101.mika.ui.StreamingMarkdown] does not
     * auto-close `_`, `*`, or `~` inside LaTeX expressions while a reply is still streaming.
     */
    fun streamingMathRanges(source: String): List<IntRange> {
        if ('$' !in source && '\\' !in source) return emptyList()
        val ranges = ArrayList<IntRange>()
        var i = 0
        val n = source.length
        var lineStart = true
        var fenceChar: Char? = null
        var fenceLen = 0
        while (i < n) {
            if (lineStart) {
                val lineEnd = source.indexOf('\n', i).let { if (it < 0) n else it }
                val line = source.substring(i, lineEnd)
                val fenceMatch = FENCE_LINE.matchEntire(line)
                if (fenceMatch != null) {
                    val run = fenceMatch.groupValues[2]
                    val rest = fenceMatch.groupValues[3]
                    if (fenceChar == null) {
                        if (run[0] == '~' || '`' !in rest) { fenceChar = run[0]; fenceLen = run.length }
                    } else if (run[0] == fenceChar && run.length >= fenceLen && rest.isBlank()) {
                        fenceChar = null; fenceLen = 0
                    }
                    i = if (lineEnd < n) lineEnd + 1 else n
                    lineStart = true
                    continue
                }
            }
            if (fenceChar != null) {
                lineStart = source[i] == '\n'
                i++
                continue
            }
            val c = source[i]
            if (c == '\n') { lineStart = true; i++; continue }
            lineStart = false
            if (c == '`') {
                val ticks = runLength(source, i, '`')
                val close = findClosingBackticks(source, i + ticks, ticks)
                i = if (close >= 0) close + ticks else i + ticks
                continue
            }
            if (c == '\\' && i + 1 < n) {
                val next = source[i + 1]
                if (next == '[') {
                    val close = findClosingBracketMath(source, i + 2)
                    if (close >= 0) {
                        ranges += i until (close + 2)
                        i = close + 2
                    } else {
                        ranges += i until n
                        return ranges
                    }
                    continue
                }
                if (next == '(') {
                    val close = findClosingParenMath(source, i + 2)
                    if (close >= 0) {
                        ranges += i until (close + 2)
                        i = close + 2
                    } else {
                        ranges += i until n
                        return ranges
                    }
                    continue
                }
                i += 2
                continue
            }
            if (c == '$') {
                if (i + 1 < n && source[i + 1] == '$') {
                    val close = findClosingDoubleDollar(source, i + 2)
                    if (close >= 0) {
                        ranges += i until (close + 2)
                        i = close + 2
                    } else {
                        ranges += i until n
                        return ranges
                    }
                    continue
                } else {
                    val close = findClosingInlineDollar(source, i + 1)
                    if (close >= 0) {
                        ranges += i until (close + 1)
                        i = close + 1
                        continue
                    } else if (looksLikeTrailingStreamingInlineMath(source, i)) {
                        ranges += i until n
                        return ranges
                    }
                }
            }
            i++
        }
        return ranges
    }

    /** Only mask an unclosed `$` near the streaming tail when it looks like LaTeX, not currency (`$100`). */
    private fun looksLikeTrailingStreamingInlineMath(source: String, dollarIndex: Int): Boolean {
        val after = dollarIndex + 1
        if (after >= source.length) return false
        val first = source[after]
        if (first.isWhitespace()) return false
        val tail = source.substring(after)
        if ("\n\n" in tail) return false
        // Currency like "$100" or "$9.99" without LaTeX commands/scripts is not treated as unclosed math.
        if (first.isDigit() && '\\' !in tail && '^' !in tail && '_' !in tail && '{' !in tail) return false
        return '\\' in tail || '^' in tail || '_' in tail || '{' in tail || '=' in tail
    }

    private fun emitMathPlaceholder(
        out: StringBuilder,
        entry: MathEntry,
        markdown: String,
        start: Int,
        end: Int,
        quotePrefix: String,
    ) {
        if (!entry.display || entry.node == null) {
            out.append(placeholder(entry.id))
            return
        }
        // Ensure block math stands in its own CommonMark paragraph so it becomes MdBlock.Math even
        // when written on the same line as surrounding text, while preserving blockquote nesting.
        val hasBeforeOnLine = hasNonPrefixContentBeforeOnLine(markdown, start, quotePrefix)
        val hasAfterOnLine = hasContentAfterOnLine(markdown, end)
        if (hasBeforeOnLine) {
            out.append('\n').append(quotePrefix).append('\n').append(quotePrefix)
        } else if (out.isNotEmpty() && !endsWithBlankLine(out, quotePrefix)) {
            // If immediately following another paragraph line inside the same block, separate with a blank line.
            if (prevLineHasContent(markdown, start, quotePrefix)) {
                out.append('\n').append(quotePrefix)
            }
        }
        out.append(placeholder(entry.id))
        if (hasAfterOnLine) {
            out.append('\n').append(quotePrefix).append('\n').append(quotePrefix)
        } else if (nextLineHasContent(markdown, end)) {
            out.append('\n').append(quotePrefix)
        }
    }

    private fun currentLineQuotePrefix(source: String, index: Int): String {
        val lineStart = source.lastIndexOf('\n', (index - 1).coerceAtLeast(0)).let { if (index == 0) 0 else it + 1 }
        val lineUpTo = source.substring(lineStart, index)
        return QUOTE_PREFIX.find(lineUpTo)?.groupValues?.get(1).orEmpty()
    }

    private fun stripQuotePrefixes(inner: String, quotePrefix: String): String {
        if (quotePrefix.isEmpty()) return inner
        return inner.lines().joinToString("\n") { line ->
            QUOTE_PREFIX.find(line)?.let { line.substring(it.range.last + 1) } ?: line
        }
    }

    private fun isInsideTableLine(source: String, index: Int): Boolean {
        val lineStart = source.lastIndexOf('\n', (index - 1).coerceAtLeast(0)).let { if (index == 0) 0 else it + 1 }
        val lineEnd = source.indexOf('\n', index).let { if (it < 0) source.length else it }
        val line = source.substring(lineStart, lineEnd).trimStart()
        return line.startsWith("|")
    }

    private fun hasNonPrefixContentBeforeOnLine(source: String, index: Int, quotePrefix: String): Boolean {
        val lineStart = source.lastIndexOf('\n', (index - 1).coerceAtLeast(0)).let { if (index == 0) 0 else it + 1 }
        val before = source.substring(lineStart, index).removePrefix(quotePrefix)
        return before.isNotBlank()
    }

    private fun hasContentAfterOnLine(source: String, index: Int): Boolean {
        val lineEnd = source.indexOf('\n', index).let { if (it < 0) source.length else it }
        return source.substring(index, lineEnd).isNotBlank()
    }

    private fun prevLineHasContent(source: String, index: Int, quotePrefix: String): Boolean {
        val lineStart = source.lastIndexOf('\n', (index - 1).coerceAtLeast(0)).let { if (index == 0) 0 else it + 1 }
        if (lineStart <= 0) return false
        val prevEnd = lineStart - 1
        val prevStart = source.lastIndexOf('\n', (prevEnd - 1).coerceAtLeast(0)).let { if (prevEnd == 0) 0 else it + 1 }
        val prevLine = source.substring(prevStart, prevEnd).removePrefix(quotePrefix)
        return prevLine.isNotBlank()
    }

    private fun nextLineHasContent(source: String, end: Int): Boolean {
        val lineEnd = source.indexOf('\n', end)
        if (lineEnd < 0 || lineEnd + 1 >= source.length) return false
        val nextEnd = source.indexOf('\n', lineEnd + 1).let { if (it < 0) source.length else it }
        val nextLine = source.substring(lineEnd + 1, nextEnd)
        val stripped = QUOTE_PREFIX.find(nextLine)?.let { nextLine.substring(it.range.last + 1) } ?: nextLine
        return stripped.isNotBlank()
    }

    private fun endsWithBlankLine(out: StringBuilder, quotePrefix: String): Boolean {
        val s = out.toString()
        return s.endsWith("\n\n") || (quotePrefix.isNotEmpty() && s.endsWith("\n$quotePrefix\n$quotePrefix"))
    }

    private fun findClosingDoubleDollar(source: String, start: Int): Int {
        var i = start
        val n = source.length
        while (i + 1 < n) {
            if (source[i] == '\\') { i += 2; continue }
            if (source[i] == '$' && source[i + 1] == '$') return i
            i++
        }
        return -1
    }

    private fun findClosingBracketMath(source: String, start: Int): Int {
        var i = start
        val n = source.length
        while (i + 1 < n) {
            if (source[i] == '\\') {
                if (source[i + 1] == ']') return i
                i += 2
                continue
            }
            i++
        }
        return -1
    }

    private fun findClosingParenMath(source: String, start: Int): Int {
        var i = start
        val n = source.length
        while (i + 1 < n) {
            if (source[i] == '\n' && source[i + 1] == '\n') return -1
            if (source[i] == '\\') {
                if (source[i + 1] == ')') return i
                i += 2
                continue
            }
            i++
        }
        return -1
    }

    /**
     * Scans for the closing `$` of an inline `$...$` span using Pandoc / GitHub-Flavored Math
     * currency guards:
     * - Character after opening `$` cannot be whitespace.
     * - Character before closing `$` cannot be whitespace or an unescaped backslash.
     * - Character immediately after closing `$` cannot be an ASCII digit or `$`.
     * - Span cannot cross a blank line.
     */
    private fun findClosingInlineDollar(source: String, start: Int): Int {
        val n = source.length
        if (start >= n || source[start].isWhitespace()) return -1
        var i = start
        while (i < n) {
            val c = source[i]
            if (c == '\\') { i += 2; continue }
            if (c == '\n' && i + 1 < n && source[i + 1] == '\n') return -1
            if (c == '$') {
                val prev = source[i - 1]
                val next = source.getOrNull(i + 1)
                if (!prev.isWhitespace() && next != '$' && (next == null || next !in '0'..'9')) {
                    return i
                }
                // Encountered a disallowed `$` (e.g. second currency sign like "$5 and $10").
                return -1
            }
            i++
        }
        return -1
    }

    private fun runLength(source: String, start: Int, ch: Char): Int {
        var end = start
        while (end < source.length && source[end] == ch) end++
        return end - start
    }

    private fun findClosingBackticks(source: String, start: Int, count: Int): Int {
        var i = start
        val n = source.length
        while (i < n) {
            if (source[i] == '\n' && i + 1 < n && source[i + 1] == '\n') return -1
            if (source[i] == '`') {
                val run = runLength(source, i, '`')
                if (run == count) return i
                i += run
            } else {
                i++
            }
        }
        return -1
    }
}
