package com.wangzan101.mika.voice.ondevice

import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Limits a multilingual CTC model to the letters of one language, so that noisy or short speech is not
 * written in another script. The model adds one float32 per token to its output ([VoicePackFile.vocabBias]
 * is where those floats start in the file); tokens outside the language get a large negative value there.
 * The original floats are kept next to the model, so the limit can be lifted again.
 */
object CtcScript {
    private const val UYGHUR = "ئاەبپتجچخدرزژسشغفقكگڭلمنھوۇۆۈۋېىي"
    private const val OFF = -1e4f

    /** Model language codes that have a letter set here. */
    fun supports(code: String?) = code == "ug"

    /** Whether [token] stays: control tokens (`<blank>`), and pieces made only of the language's letters and word breaks. */
    internal fun keeps(token: String): Boolean =
        (token.length > 1 && token.startsWith("<") && token.endsWith(">")) ||
            (token.isNotEmpty() && token.all { it in UYGHUR || it == '\u2581' || it == ' ' })

    /** Token ids of `tokens.txt` (`token id` per line) that stay. */
    internal fun kept(tokens: List<String>): Set<Int> = tokens.mapNotNull { line ->
        val cut = line.lastIndexOf(' ')
        val id = line.substring(cut + 1).trim().toIntOrNull()
        if (cut >= 0 && id != null && keeps(line.substring(0, cut))) id else null
    }.toSet()

    /**
     * Makes [model] recognize only [code]'s letters (null or unsupported: every language again).
     * Returns true when the file was rewritten and a loaded recognizer has to be reloaded.
     */
    fun apply(model: File, offset: Long, tokens: File, code: String?): Boolean {
        val wanted = code?.takeIf(::supports).orEmpty()
        val state = File(model.path + ".script")
        val saved = File(model.path + ".bias")
        if (!saved.isFile && wanted.isEmpty()) return false
        if (saved.isFile && state.isFile && state.readText() == wanted) return false
        val lines = tokens.readLines().filter { it.isNotEmpty() }
        RandomAccessFile(model, "rw").use { file ->
            if (!saved.isFile) {
                val bytes = ByteArray(lines.size * 4)
                file.seek(offset)
                file.readFully(bytes)
                val tmp = File(saved.path + ".tmp")
                tmp.writeBytes(bytes)
                check(tmp.renameTo(saved)) { "cannot save ${saved.name}" }
            }
            val bias = ByteBuffer.wrap(saved.readBytes()).order(ByteOrder.LITTLE_ENDIAN)
            check(bias.capacity() == lines.size * 4) { "${saved.name} does not match ${tokens.name}" }
            if (wanted.isNotEmpty()) {
                val kept = kept(lines)
                for (id in lines.indices) if (id !in kept) bias.putFloat(id * 4, bias.getFloat(id * 4) + OFF)
            }
            state.delete()
            file.seek(offset)
            file.write(bias.array())
        }
        state.writeText(wanted)
        return true
    }
}
