package com.wangzan101.mika.voice.ondevice

/**
 * Turns reply text into what the MMS Uyghur voice can read. The model only knows Arabic-script Uyghur letters,
 * space and hyphen: Latin-script Uyghur (ULY) is converted back to Arabic script, numbers are spelled out,
 * punctuation becomes pauses between [Segment]s, and everything else is dropped.
 */
object UyghurSpeechText {
    /** One stretch to synthesize, then [pauseMs] of silence. */
    data class Segment(val text: String, val pauseMs: Int)

    const val SHORT_PAUSE_MS = 180
    const val LONG_PAUSE_MS = 350

    private const val LETTERS = "ئابپتجچخدرزژسشغفقكگڭلمنھوۇۆۈۋېىي" + "ە"
    private const val LONG_BREAKS = ".!?؟。！？\n…"
    private const val SHORT_BREAKS = "،,؛;:：，、()（）«»\"“”—"

    private val vowels = mapOf('a' to 'ا', 'e' to 'ە', 'é' to 'ې', 'ë' to 'ې', 'i' to 'ى', 'o' to 'و', 'u' to 'ۇ', 'ö' to 'ۆ', 'ü' to 'ۈ')
    private val digraphs = mapOf("ch" to 'چ', "sh" to 'ش', "zh" to 'ژ', "gh" to 'غ', "ng" to 'ڭ')
    private val consonants = mapOf(
        'b' to 'ب', 'p' to 'پ', 't' to 'ت', 'j' to 'ج', 'x' to 'خ', 'd' to 'د', 'r' to 'ر', 'z' to 'ز', 's' to 'س',
        'f' to 'ف', 'q' to 'ق', 'k' to 'ك', 'g' to 'گ', 'l' to 'ل', 'm' to 'م', 'n' to 'ن', 'h' to 'ھ', 'w' to 'ۋ',
        'v' to 'ۋ', 'y' to 'ي', 'c' to 'ك',
    )
    /** Look-alike Arabic letters other keyboards produce, mapped to the Uyghur ones the model was trained on. */
    private val lookAlikes = mapOf('ی' to 'ي', 'ک' to 'ك', 'ه' to 'ھ', 'ہ' to 'ھ', 'ۀ' to 'ە', 'ة' to 'ە')

    private val ones = listOf("نۆل", "بىر", "ئىككى", "ئۈچ", "تۆت", "بەش", "ئالتە", "يەتتە", "سەككىز", "توققۇز")
    private val tens = listOf("", "ئون", "يىگىرمە", "ئوتتۇز", "قىرىق", "ئەللىك", "ئاتمىش", "يەتمىش", "سەكسەن", "توقسان")
    private val scales = listOf("" to 1L, "مىڭ" to 1_000L, "مىليون" to 1_000_000L, "مىليارد" to 1_000_000_000L)
    private val number = Regex("""\d+(?:\.\d+)?""")

    fun segments(text: String): List<Segment> {
        val spelled = number.replace(text.lowercase()) { " ${spell(it.value)} " }.replace("%", " پىرسەنت ")
        val out = mutableListOf<Segment>()
        val current = StringBuilder()
        fun flush(pause: Int) {
            val clean = clean(current.toString())
            current.clear()
            if (clean.isNotEmpty()) out += Segment(clean, pause)
            else if (out.isNotEmpty() && pause > out.last().pauseMs) out[out.lastIndex] = out.last().copy(pauseMs = pause)
        }
        for (c in spelled) when (c) {
            in LONG_BREAKS -> flush(LONG_PAUSE_MS)
            in SHORT_BREAKS -> flush(SHORT_PAUSE_MS)
            else -> current.append(c)
        }
        flush(LONG_PAUSE_MS)
        return out
    }

    /** Arabic-script text only: Latin runs converted, look-alikes mapped, unknown characters dropped. */
    private fun clean(part: String): String {
        val arabic = Regex("[a-zéëöü']+").replace(part) { fromLatin(it.value) }
        val kept = buildString {
            for (raw in arabic) {
                // the voice has no token for ژ; ج is the closest sound it knows
                val c = (lookAlikes[raw] ?: raw).let { if (it == 'ژ') 'ج' else it }
                when {
                    c in LETTERS -> append(c)
                    c == '-' -> append('-')
                    else -> append(' ')
                }
            }
        }
        return kept.split(' ', '\t').filter { w -> w.any { it != '-' } }.joinToString(" ")
    }

    private val latin = mapOf(
        'ا' to "a", 'ە' to "e", 'ب' to "b", 'پ' to "p", 'ت' to "t", 'ج' to "j", 'چ' to "ch", 'خ' to "x", 'د' to "d", 'ر' to "r",
        'ز' to "z", 'ژ' to "zh", 'س' to "s", 'ش' to "sh", 'غ' to "gh", 'ف' to "f", 'ق' to "q", 'ك' to "k", 'گ' to "g", 'ڭ' to "ng",
        'ل' to "l", 'م' to "m", 'ن' to "n", 'ھ' to "h", 'و' to "o", 'ۇ' to "u", 'ۆ' to "ö", 'ۈ' to "ü", 'ۋ' to "w", 'ې' to "ë",
        'ى' to "i", 'ي' to "y", '،' to ",", '؛' to ";", '؟' to "?",
    )
    /** Letter pairs that would read as one Latin digraph when written next to each other; an apostrophe keeps them apart. */
    private val split = setOf("n" to "g", "n" to "gh", "s" to "h", "z" to "h", "g" to "h", "c" to "h")

    /**
     * Arabic-script Uyghur written in the Latin script (ULY), the same rules as the interface translation
     * (`tools/uyghur/ug_latn.py`); other text stays. The first letter is a capital.
     */
    fun toLatin(text: String): String {
        val out = StringBuilder()
        var last: String? = null
        for (raw in text) {
            val ch = lookAlikes[raw] ?: raw
            when {
                // the hamza seat is silent at the start of a word and marks a break inside one
                ch == 'ئ' -> if (last != null) out.append('\'')
                ch in latin -> {
                    val cur = latin.getValue(ch)
                    if (last != null && (last to cur) in split) out.append('\'')
                    out.append(cur)
                    last = cur.takeIf { it.first().isLetter() }
                    continue
                }
                else -> { out.append(raw); last = null }
            }
        }
        val first = out.indexOfFirst { it.isLetter() }
        if (first >= 0) out.setCharAt(first, out[first].uppercaseChar())
        return out.toString()
    }

    /** ULY → Arabic script. A vowel at the start of a word, after another vowel or after an apostrophe takes ئ. */
    fun fromLatin(word: String): String = buildString {
        var needsHamza = true
        var i = 0
        while (i < word.length) {
            val c = word[i]
            val vowel = vowels[c]
            val pair = if (i + 1 < word.length) digraphs[word.substring(i, i + 2)] else null
            when {
                c == '\'' -> needsHamza = true
                vowel != null -> {
                    if (needsHamza) append('ئ')
                    append(vowel)
                    needsHamza = true
                }
                pair != null -> {
                    append(pair)
                    needsHamza = false
                    i++
                }
                else -> {
                    consonants[c]?.let(::append)
                    needsHamza = false
                }
            }
            i++
        }
    }

    /** A number in Uyghur words; too long or zero-led ones digit by digit, decimals as «whole چېكىت digits». */
    fun spell(number: String): String {
        val whole = number.substringBefore('.')
        val fraction = number.substringAfter('.', "")
        val digits = { s: String -> s.map { ones[it - '0'] }.joinToString(" ") }
        val head = if (whole.length > 12 || (whole.length > 1 && whole[0] == '0')) digits(whole) else words(whole.toLong())
        return if (fraction.isEmpty()) head else "$head چېكىت ${digits(fraction)}"
    }

    private fun words(n: Long): String {
        if (n == 0L) return ones[0]
        val parts = mutableListOf<String>()
        var rest = n
        for ((name, value) in scales.reversed()) {
            val group = (rest / value).toInt()
            rest %= value
            if (group == 0) continue
            val hundreds = group / 100
            val ten = group / 10 % 10
            val one = group % 10
            // «مىڭ» and «يۈز» alone already mean one thousand / one hundred
            val bare = group == 1 && value == 1_000L
            if (hundreds > 0) parts += (if (hundreds == 1) "" else ones[hundreds] + " ") + "يۈز"
            if (ten > 0) parts += tens[ten]
            if (one > 0 && !bare) parts += ones[one]
            if (name.isNotEmpty()) parts += name
        }
        return parts.joinToString(" ")
    }
}
