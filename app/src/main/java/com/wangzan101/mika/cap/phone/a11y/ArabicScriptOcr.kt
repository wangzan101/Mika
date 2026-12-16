package com.wangzan101.mika.cap.phone.a11y

import android.content.Context
import android.graphics.Bitmap
import com.wangzan101.mika.diag.MikaLog
import com.googlecode.tesseract.android.TessBaseAPI
import com.wangzan101.mika.core.screen.uistate.VisibleTextLine
import com.wangzan101.mika.core.screen.uistate.normalize
import com.wangzan101.mika.i18n.AppLanguage
import java.io.File

/**
 * Reads Arabic-script Uyghur on screen. ML Kit's bundled recognizers only know Chinese and Latin, so Uyghur text in
 * apps with a poor accessibility tree was invisible. Tesseract (`assets/tessdata/uig.traineddata`, tessdata_fast)
 * runs as a third recognizer, only while the app language is Uyghur, and only its Arabic-script lines are kept.
 */
internal class ArabicScriptOcr(private val context: Context) {
    private var api: TessBaseAPI? = null
    private var broken = false

    fun enabled(): Boolean = AppLanguage.resolved(context).let { it == AppLanguage.Uyghur || it == AppLanguage.UyghurLatin }

    /** Blocking; call off the main thread. Empty when the engine cannot start. Does not recycle [bitmap]. */
    @Synchronized
    fun read(bitmap: Bitmap): List<VisibleTextLine> {
        val tess = engine() ?: return emptyList()
        val found = mutableListOf<ArabicScriptLines.Raw>()
        try {
            tess.setImage(bitmap)
            tess.getUTF8Text()
            val lines = tess.resultIterator ?: return emptyList()
            try {
                lines.begin()
                do {
                    val text = lines.getUTF8Text(LEVEL) ?: continue
                    val box = lines.getBoundingRect(LEVEL) ?: continue
                    found += ArabicScriptLines.Raw(text, box.left, box.top, box.right, box.bottom, lines.confidence(LEVEL))
                } while (lines.next(LEVEL))
            } finally {
                lines.delete()
            }
        } finally {
            tess.clear()
        }
        return ArabicScriptLines.keep(found).map {
            VisibleTextLine(it.text, listOf(
                normalize(it.left, bitmap.width), normalize(it.top, bitmap.height),
                normalize(it.right, bitmap.width), normalize(it.bottom, bitmap.height),
            ), it.confidence / 100f)
        }
    }

    private fun engine(): TessBaseAPI? {
        api?.let { return it }
        if (broken) return null
        return try {
            val root = File(context.filesDir, "tesseract")
            val data = File(root, "tessdata/$LANGUAGE.traineddata")
            val size = context.assets.openFd("tessdata/$LANGUAGE.traineddata").use { it.length }
            if (!data.isFile || data.length() != size) {
                data.parentFile?.mkdirs()
                val part = File(data.path + ".part")
                context.assets.open("tessdata/$LANGUAGE.traineddata").use { input -> part.outputStream().use { input.copyTo(it) } }
                check(part.renameTo(data)) { "cannot place $data" }
            }
            val tess = TessBaseAPI()
            check(tess.init(root.path, LANGUAGE, TessBaseAPI.OEM_LSTM_ONLY)) { "tesseract init failed" }
            tess.pageSegMode = TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT
            tess.also { api = it }
        } catch (e: Throwable) {
            // 缺原生库(非 arm 设备)或数据放不下:只是少一个识别器,另外两套照常
            MikaLog.w(TAG, "Arabic-script recognizer unavailable", e)
            broken = true
            null
        }
    }

    private companion object {
        const val TAG = "ArabicScriptOcr"
        const val LANGUAGE = "uig"
        const val LEVEL = TessBaseAPI.PageIteratorLevel.RIL_TEXTLINE
    }
}

/** Pure line rules, kept apart from the native engine so they can be unit-tested. */
internal object ArabicScriptLines {
    data class Raw(val text: String, val left: Int, val top: Int, val right: Int, val bottom: Int, val confidence: Float)

    /** Tesseract mean line confidence is 0–100. */
    private const val MIN_CONFIDENCE = 50f
    private const val MIN_LETTERS = 3

    fun arabic(c: Char) = Character.UnicodeScript.of(c.code) == Character.UnicodeScript.ARABIC

    /** Lines that really are Arabic-script text: enough letters, mostly Arabic, confident; stray symbols at the ends go. */
    fun keep(lines: List<Raw>): List<Raw> = lines.mapNotNull { raw ->
        val text = raw.text.trim().trim { !it.isLetterOrDigit() && it !in ".،؟!:؛)(»«" }.trim()
        val letters = text.filter(Char::isLetter)
        val script = letters.count(::arabic)
        if (script < MIN_LETTERS || script * 2 < letters.length || raw.confidence < MIN_CONFIDENCE) return@mapNotNull null
        if (raw.right <= raw.left || raw.bottom <= raw.top) return@mapNotNull null
        raw.copy(text = text)
    }

    /**
     * The Chinese/Latin recognizers turn Arabic script into stray Latin letters and symbols. Drop their lines that sit
     * inside an Arabic-script line, unless they carry CJK text (an app name next to Uyghur words is real).
     */
    fun merge(others: List<VisibleTextLine>, arabicLines: List<VisibleTextLine>): List<VisibleTextLine> {
        if (arabicLines.isEmpty()) return others
        return others.filterNot { line ->
            line.text.none(::cjk) && arabicLines.any { inside(line.bounds, it.bounds) >= 0.6 }
        } + arabicLines
    }

    private fun cjk(c: Char) = when (Character.UnicodeScript.of(c.code)) {
        Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA, Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL -> true
        else -> false
    }

    private fun inside(a: List<Int>, b: List<Int>): Double {
        if (a.size != 4 || b.size != 4) return 0.0
        val w = (minOf(a[2], b[2]) - maxOf(a[0], b[0])).coerceAtLeast(0)
        val h = (minOf(a[3], b[3]) - maxOf(a[1], b[1])).coerceAtLeast(0)
        val area = (a[2] - a[0]).toLong() * (a[3] - a[1])
        return if (area > 0) w.toLong() * h / area.toDouble() else 0.0
    }
}
