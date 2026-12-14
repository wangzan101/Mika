package com.wangzan101.mika.voice.ondevice

import android.os.Build
import com.k2fsa.sherpa.onnx.OfflineTts
import com.k2fsa.sherpa.onnx.OfflineTtsConfig
import com.k2fsa.sherpa.onnx.OfflineTtsModelConfig
import com.k2fsa.sherpa.onnx.OfflineTtsVitsModelConfig
import java.io.File

/** A loaded on-device voice. [synthesize] blocks; call it off the main thread. */
interface OnDeviceTtsEngine : AutoCloseable {
    val sampleRate: Int

    /** Mono 16-bit PCM at [sampleRate]; empty when nothing in [text] can be read. */
    fun synthesize(text: String, speed: Float): ShortArray
}

/**
 * On-device voices, one loaded model per pack, kept until [release] (memory pressure, pack deleted or replaced).
 * Voice packs whose [VoicePackEntry.kind] is [VoicePackEntry.TTS] are loaded here; the recognition side
 * ([OnDeviceEngines]) never sees them.
 */
class OnDeviceVoices(private val load: (InstalledVoicePack, EngineOptions) -> OnDeviceTtsEngine = ::sherpaVits) {
    private class Loaded(val version: Int, val engine: OnDeviceTtsEngine)

    private val lock = Any()
    private val loaded = HashMap<String, Loaded>()

    fun abiSupported(): Boolean = SHERPA_ABI in Build.SUPPORTED_ABIS

    /** Synthesis and release share one lock: a model is never freed mid-sentence. */
    fun synthesize(pack: InstalledVoicePack, text: String, speed: Float): Pair<ShortArray, Int> = synchronized(lock) {
        val current = loaded[pack.entry.id]?.takeIf { it.version == pack.entry.version } ?: run {
            loaded.remove(pack.entry.id)?.engine?.close()
            Loaded(pack.entry.version, load(pack, EngineOptions.default())).also { loaded[pack.entry.id] = it }
        }
        current.engine.synthesize(text, speed) to current.engine.sampleRate
    }

    fun release() = synchronized(lock) {
        loaded.values.forEach { runCatching { it.engine.close() } }
        loaded.clear()
    }

    fun release(packId: String) = synchronized(lock) {
        loaded.remove(packId)?.let { runCatching { it.engine.close() } }
        Unit
    }

    companion object {
        const val VITS = "vits"
        private const val SHERPA_ABI = "arm64-v8a"

        /** Shared by the app; `MikaApp.onTrimMemory` releases it under memory pressure. */
        val shared: OnDeviceVoices by lazy { OnDeviceVoices() }

        /** sherpa-onnx `OfflineTts` with a character-level VITS model (Meta MMS): files by role `model` and `tokens`. */
        private fun sherpaVits(pack: InstalledVoicePack, options: EngineOptions): OnDeviceTtsEngine {
            if (pack.entry.family != VITS) {
                throw OnDeviceSttException(OnDeviceSttException.Kind.Unsupported, "voice family ${pack.entry.family}")
            }
            val model = pack.file("model")
            val tokens = pack.file("tokens")
            listOf(model, tokens).firstOrNull { !it.isFile }?.let {
                throw OnDeviceSttException(OnDeviceSttException.Kind.Missing, "voice pack ${pack.entry.id} is missing ${it.name}")
            }
            val config = OfflineTtsConfig(
                model = OfflineTtsModelConfig(
                    vits = OfflineTtsVitsModelConfig(model = model.path, tokens = tokens.path),
                    numThreads = options.threads,
                ),
            )
            val tts = try {
                OfflineTts(assetManager = null, config = config)
            } catch (e: UnsatisfiedLinkError) {
                throw OnDeviceSttException(OnDeviceSttException.Kind.Unsupported, "native library unavailable", e)
            } catch (e: OutOfMemoryError) {
                throw OnDeviceSttException(OnDeviceSttException.Kind.OutOfMemory, "out of memory loading ${pack.entry.id}", e)
            } catch (e: Throwable) {
                throw OnDeviceSttException(OnDeviceSttException.Kind.Corrupt, "failed to load ${pack.entry.id}: ${e.message}", e)
            }
            return object : OnDeviceTtsEngine {
                override val sampleRate = tts.sampleRate()

                override fun synthesize(text: String, speed: Float): ShortArray {
                    val audio = tts.generate(text = text, sid = 0, speed = speed)
                    return ShortArray(audio.samples.size) { (audio.samples[it].coerceIn(-1f, 1f) * Short.MAX_VALUE).toInt().toShort() }
                }

                override fun close() = tts.release()
            }
        }
    }
}
