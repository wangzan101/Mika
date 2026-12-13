package com.wangzan101.mika.voice.model.adapters

import android.content.Context
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsModel
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.core.model.TtsResponse
import com.wangzan101.mika.voice.Wav
import com.wangzan101.mika.voice.model.ResolvedVoiceModel
import com.wangzan101.mika.voice.model.TtsProtocol
import com.wangzan101.mika.voice.model.VoiceCapability
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voice.ondevice.OnDeviceSttException
import com.wangzan101.mika.voice.ondevice.OnDeviceVoices
import com.wangzan101.mika.voice.ondevice.UyghurSpeechText
import com.wangzan101.mika.voice.ondevice.VoicePackCatalog
import com.wangzan101.mika.voice.ondevice.VoicePackStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * Speech from an installed voice pack (`endpoint` is the pack id): offline, one whole WAV per request.
 * The only family so far is the Meta MMS Uyghur voice, so text goes through [UyghurSpeechText] first.
 * A missing pack is [VoiceModelError.PackMissing], anything else [VoiceModelError.OnDeviceFailed]; both let the
 * fallback chain move on and neither is a network error.
 */
class OnDeviceTtsAdapter(
    private val catalog: () -> VoicePackCatalog,
    private val store: VoicePackStore,
    private val voices: OnDeviceVoices,
) : TtsAdapter {
    override val protocol = TtsProtocol.OnDevice

    override fun create(context: Context, model: ResolvedVoiceModel, capabilities: TtsCapabilities): TtsModel {
        val binding = model.model.tts ?: throw VoiceModelError.Unsupported(VoiceCapability.TTS)
        if (binding.protocol != protocol) throw VoiceModelError.Unsupported(VoiceCapability.TTS, binding.protocol.name)
        if (!voices.abiSupported()) throw VoiceModelError.Unsupported(VoiceCapability.TTS, protocol.name)
        val packId = binding.endpoint.ifBlank { model.model.id }
        return object : TtsModel {
            override val name = packId
            override val capabilities = TtsCapabilities(voices = null, maxChars = capabilities.maxChars, formats = setOf("wav"))

            override suspend fun synthesize(request: TtsRequest): TtsResponse = withContext(Dispatchers.Default) {
                // 每次现查:文件后来才下好也能直接用,删掉了就报「需要下载」
                val entry = try {
                    catalog().entry(packId)
                } catch (e: Exception) {
                    throw VoiceModelError.OnDeviceFailed("Voice pack catalog is unavailable", e)
                } ?: throw VoiceModelError.PackMissing(packId)
                val pack = store.installedAny(entry) ?: throw VoiceModelError.PackMissing(packId)
                val speed = (request.speed ?: 1f).coerceIn(0.5f, 2f)
                var rate = Wav.RATE
                val parts = mutableListOf<ShortArray>()
                try {
                    for (segment in UyghurSpeechText.segments(request.text)) {
                        ensureActive()
                        val (pcm, sampleRate) = voices.synthesize(pack, segment.text, speed)
                        rate = sampleRate
                        parts += pcm
                        parts += ShortArray(sampleRate * segment.pauseMs / 1000)
                    }
                } catch (e: OnDeviceSttException) {
                    throw VoiceModelError.from(e, packId)
                } catch (e: OutOfMemoryError) {
                    voices.release()
                    throw VoiceModelError.OnDeviceFailed("Out of memory synthesizing with $packId", e)
                }
                // 一个能读的字都没有(全是别的文字):给一小段静音,不当成失败
                val pcm = ShortArray(parts.sumOf { it.size }.coerceAtLeast(rate / 10))
                var at = 0
                for (part in parts) {
                    part.copyInto(pcm, at)
                    at += part.size
                }
                TtsResponse(Wav.encode(pcm, rate), "audio/wav", rate, pcm.size * 1000L / rate)
            }
        }
    }
}
