package com.wangzan101.mika.voice.cascade

import android.content.Context
import android.util.Log
import com.wangzan101.mika.core.agent.Turn
import com.wangzan101.mika.core.frontdesk.DeskBackground
import com.wangzan101.mika.core.frontdesk.LlmBrain
import com.wangzan101.mika.core.model.ChatModel
import com.wangzan101.mika.core.model.ToolSpec
import com.wangzan101.mika.core.model.StreamingTtsModel
import com.wangzan101.mika.core.model.TtsAudioPart
import com.wangzan101.mika.core.model.TtsCapabilities
import com.wangzan101.mika.core.model.TtsRequest
import com.wangzan101.mika.core.model.usage.ConversationMeter
import com.wangzan101.mika.frontdesk.deskModel
import com.wangzan101.mika.settings.VoiceSettings
import com.wangzan101.mika.voice.Pcm16
import com.wangzan101.mika.voice.model.CallEngine
import com.wangzan101.mika.voice.model.SttSelection
import com.wangzan101.mika.voice.model.SttSelectionController
import com.wangzan101.mika.voice.model.VoiceErrorCategory
import com.wangzan101.mika.voice.model.VoiceModelEnvironment
import com.wangzan101.mika.voice.model.VoiceModelError
import com.wangzan101.mika.voice.model.VoiceModelRef
import com.wangzan101.mika.voice.model.VoiceSelections
import com.wangzan101.mika.voice.model.adapters.SttHooks
import com.wangzan101.mika.voice.ondevice.OnDeviceCatalog

/** Which call is asking: the in-app voice call or an AI phone call (which may have its own models). */
enum class CallUse { InApp, Phone }

/** Why a standard call cannot start; each one has a settings page that fixes it. */
enum class StandardBlocker { NoListenModel, ListenNotConfigured, NoSpeakModel, SpeakNotConfigured, NoThinkModel }

/**
 * Builds standard (listen → think → speak) calls from the voice selections. Device speech recognition cannot hear
 * a call's audio, so listening always uses a service model.
 */
class CascadeEngine(private val context: Context, private val environment: VoiceModelEnvironment = VoiceModelEnvironment.get(context)) {
    private val selections: VoiceSelections get() = environment.catalog.state.value.selections

    fun engine(use: CallUse): CallEngine = when (use) {
        CallUse.InApp -> selections.resolvedEngine
        CallUse.Phone -> selections.resolvedCallEngine
    }

    /**
     * 通话听写用哪个模型。手机自带识别听不到通话的声音;本机语音包只用一次出整句的([OnDeviceCatalog.callCapable],
     * Whisper 这类逐字生成的太慢,5 秒语音要 4 秒左右),只有不能用的时得到 [StandardBlocker.NoListenModel]。
     */
    fun listenRef(use: CallUse): VoiceModelRef? {
        val shared = (selections.stt as? SttSelection.Model)?.ref
            ?.takeIf { it != SttSelectionController.SYSTEM_STT_REF && listenableInCall(it) }
        return when (use) {
            CallUse.InApp -> shared
            CallUse.Phone -> when (val own = selections.callStt) {
                null -> shared
                // AI 电话自己选的是通话用不了的语音包:照实说没有可用的,不悄悄改用语音输入那一个
                else -> own.takeIf(::listenableInCall)
            }
        }
    }

    private fun listenableInCall(ref: VoiceModelRef) = !OnDeviceCatalog.isOnDevice(ref) || OnDeviceCatalog.callCapable(ref)

    /**
     * 通话听写的备援链。链头是本机语音包时,语音输入选的云端模型接在后面:本机加载失败、解码超时
     * 或包被删了,这句话改走云端,电话不断。其余照语音输入那条链;通话用不了的语音包都不进链。
     */
    private fun listenBackups(listen: VoiceModelRef): List<VoiceModelRef> {
        val chain = environment.stt.backupsFor(listen).filter(::listenableInCall)
        if (!OnDeviceCatalog.isOnDevice(listen)) return chain
        val cloud = (selections.stt as? SttSelection.Model)?.ref
            ?.takeIf { it != listen && it != SttSelectionController.SYSTEM_STT_REF && !OnDeviceCatalog.isOnDevice(it) && configured(it) }
        return (chain + listOfNotNull(cloud)).distinct()
    }

    fun speakRef(use: CallUse): VoiceModelRef? = when (use) {
        CallUse.InApp -> selections.tts
        CallUse.Phone -> selections.callTts ?: selections.tts
    }

    /** The phone's own voice when calls have their own speak model, else the voice chosen for reading aloud. */
    private fun voice(use: CallUse): String? =
        selections.callTtsVoice.takeIf { use == CallUse.Phone && selections.callTts != null && it.isNotBlank() }
            ?: VoiceSettings.get(context).state.value.voice.takeIf { it.isNotBlank() && !(use == CallUse.Phone && selections.callTts != null) }

    /** 和前台用同一个思考模型(见 [deskModel])。 */
    private fun thinkModel(): ChatModel? = deskModel(context)

    /** The first thing missing, or null when a standard call can start. Reads no secrets. */
    fun blocker(use: CallUse): StandardBlocker? {
        val listen = listenRef(use) ?: return StandardBlocker.NoListenModel
        if (!configured(listen)) return StandardBlocker.ListenNotConfigured
        val speak = speakRef(use) ?: return StandardBlocker.NoSpeakModel
        if (!configured(speak)) return StandardBlocker.SpeakNotConfigured
        if (thinkModel() == null) return StandardBlocker.NoThinkModel
        return null
    }

    private fun configured(ref: VoiceModelRef): Boolean = runCatching {
        val snapshot = environment.catalog.state.value
        val service = snapshot.services.firstOrNull { it.id == ref.serviceId } ?: return false
        snapshot.models.any { it.serviceId == ref.serviceId && it.id == ref.modelId } &&
            environment.accountResolver.credentialsConfigured(service)
    }.getOrDefault(false)

    /**
     * Opens a standard call. [instructions] are the call's own rules (phone policy, or the in-app voice rules);
     * [tools] are offered to the thinking model and surface as function calls. Throws [VoiceModelError] when
     * something is missing. [prior] seeds the thinking model's history with the conversation so far (only when the
     * brain has none yet); [background] is fetched before every model call (the front desk's task board and memory).
     */
    fun open(
        use: CallUse,
        instructions: String,
        tools: List<ToolSpec>,
        language: String?,
        prior: List<Turn> = emptyList(),
        background: DeskBackground? = null,
        meter: ConversationMeter? = null,
        /** 电话的思考模型(沿用「通话方式 › 想」的选择,按本通电话的思考档位建);null 用前台模型。 */
        thinkOverride: ChatModel? = null,
    ): CascadeVoiceSession {
        blocker(use)?.let { throw VoiceModelError.IncompleteConfig("Standard call is not ready: $it") }
        val listen = listenRef(use)!!
        // 电话要的是快:主模型设了深度思考(max)时一句回复要好几秒,电话里统一用 low
        val think = thinkOverride ?: (if (use == CallUse.Phone) deskModel(context, mainEffort = "low") else thinkModel())
            ?: throw VoiceModelError.IncompleteConfig("No chat model")
        // 选的就是朗读/语音输入那一个时带上它的备援链(见 backupsFor),AI 电话自己另选的不带
        val speakOne = speaker(use)
        val backups = listenBackups(listen)
        // 本机语音包:拨号时就在后台加载模型(约 2 秒),不压在第一句话上
        environment.stt.prewarm(listen)
        // 口语说明只放一次:前台的口语提示词自己已经带着。
        val system = if (instructions.startsWith(LlmBrain.SPOKEN_STYLE)) instructions else LlmBrain.SPOKEN_STYLE + "\n\n" + instructions
        val brain = LlmBrain(think, system, tools, background = background, log = { Log.w(TAG, it) }, recordRequest = use == CallUse.InApp)
        brain.seed(prior)
        val s = selections
        return CascadeVoiceSession(
            brain = brain,
            listen = { feed -> environment.stt.start(context, listen, language, SttHooks(recorder = feed), backups) },
            speak = speakOne,
            // 电话里没预合成的句子边合成边播(朗读服务支持流式 PCM 时)
            speakStream = if (use == CallUse.Phone) streamSpeaker(use) else null,
            // 电话断句要快:对方说完 0.7 秒就算一句(设置里的静音时长是给 App 里语音通话的,更短时照用户的)
            silenceMs = (if (use == CallUse.Phone) minOf(s.silenceMs, PHONE_SILENCE_MS) else s.silenceMs)
                .coerceIn(VoiceSelections.MIN_SILENCE_MS, VoiceSelections.MAX_SILENCE_MS),
            // Phone line echoes Mika's own voice back and the bridge plays behind schedule:
            // never let that cut Mika off, and ignore the echo tail before listening again.
            // 实测回声比 Mika 送出的声音晚不到 1 秒,完全不听的尾巴缩到 1.5 秒,再 1.5 秒只认更响更长的声音
            bargeIn = s.bargeIn && use != CallUse.Phone,
            echoTailMs = if (use == CallUse.Phone) 1_500L else 0L,
            strictTailMs = if (use == CallUse.Phone) 1_500L else 0L,
            // 一句话最长 10 秒就强制结束,交给识别和模型
            maxUtteranceMs = if (use == CallUse.Phone) 10_000 else 30_000,
            // 电话下行底噪只有 3e-5 左右,而对方轻声说话(实测「有什么事吗」)只有 0.002 上下,
            // 原来 0.004 的开口门限把轻声的后半句整句漏掉、0.0028 的保持门限把它当静音切掉。
            // 改成开口 0.0008(仍是底噪的 25 倍以上)、保持 0.00056,相对门限 15% → 5%:先大声后小声也还算一句。
            minStartLevel = if (use == CallUse.Phone) PHONE_MIN_START else null,
            relativeKeep = if (use == CallUse.Phone) PHONE_RELATIVE_KEEP else 0f,
            minFloor = if (use == CallUse.Phone) 0.00002f else null,
            meter = meter,
        )
    }

    /**
     * 离线测「听」。把一段 16 kHz 录音按电话里完全一样的路子(通话的听写模型 + 备援链)转写一次,
     * 返回文字和耗时;调试测「听」时用。
     */
    suspend fun benchListen(pcm: ShortArray, language: String?): Pair<String, Long> {
        val listen = listenRef(CallUse.Phone) ?: error("no phone listen model")
        val backups = listenBackups(listen)
        environment.stt.prewarm(listen)
        val feed = FeedRecorder()
        val started = System.currentTimeMillis()
        val session = environment.stt.start(context, listen, language, SttHooks(recorder = feed), backups)
        feed.feed(pcm)
        val released = System.currentTimeMillis()
        session.release()
        var text = ""
        session.events.collect { e ->
            when (e) {
                is com.wangzan101.mika.voice.SpeechEvent.Final -> text = e.text
                is com.wangzan101.mika.voice.SpeechEvent.Failed -> text = "<failed ${e.why}>"
                else -> Unit
            }
        }
        Log.i(TAG, "bench listen=${listen.modelId} backups=${backups.map { it.modelId }} open=${released - started}ms")
        return text to (System.currentTimeMillis() - released)
    }

    /** 用这条用途选的朗读模型合成一句,出 PCM。通话里和拨号前的预合成([prefetcher])共用。 */
    private fun speaker(use: CallUse): suspend (String) -> CascadeVoiceSession.PcmAudioOut {
        val tts = environment.tts.createSpeaker(context, speakRef(use)!!, TtsCapabilities())
        val voice = voice(use)
        val speed = VoiceSettings.get(context).state.value.speed.takeIf { it > 0f && it != 1f }
        return { text ->
            val response = tts.synthesize(TtsRequest(text, voice = voice, speed = speed, format = "wav"))
            val wav = Pcm16.parseWav(response.bytes)
                ?: throw VoiceModelError.Protocol(VoiceErrorCategory.UNSUPPORTED, "Speech is not WAV audio")
            CascadeVoiceSession.PcmAudioOut(Pcm16.toBytes(wav.samples), wav.sampleRate)
        }
    }

    /**
     * 能边合成边出声的朗读(OpenAI Speech 兼容接口回 audio/pcm 分块)。语速不是 1、或朗读模型不支持流式时为 null,
     * 通话照旧整句合成。流式请求被拒时 [StreamingTtsModel.streamAudio] 自己退回整句合成,交一份完整音频。
     */
    private fun streamSpeaker(use: CallUse): ((String) -> kotlinx.coroutines.flow.Flow<CascadeVoiceSession.PcmAudioOut>)? = runCatching {
        val speed = VoiceSettings.get(context).state.value.speed.takeIf { it > 0f && it != 1f }
        if (speed != null) return@runCatching null
        val tts = environment.tts.createSpeaker(context, speakRef(use)!!, TtsCapabilities(formats = setOf("wav", "mp3", "pcm")))
            as? StreamingTtsModel ?: return@runCatching null
        val voice = voice(use)
        val stream: (String) -> kotlinx.coroutines.flow.Flow<CascadeVoiceSession.PcmAudioOut> = { text ->
            kotlinx.coroutines.flow.flow {
                tts.streamAudio(TtsRequest(text, voice = voice, format = "wav")).collect { part ->
                    when (part) {
                        is TtsAudioPart.Pcm -> emit(CascadeVoiceSession.PcmAudioOut(monoPcm(part.bytes, part.channels), part.sampleRate))
                        is TtsAudioPart.Complete -> {
                            val wav = Pcm16.parseWav(part.response.bytes)
                                ?: throw VoiceModelError.Protocol(VoiceErrorCategory.UNSUPPORTED, "Speech is not WAV audio")
                            emit(CascadeVoiceSession.PcmAudioOut(Pcm16.toBytes(wav.samples), wav.sampleRate))
                        }
                    }
                }
            }
        }
        Log.i(TAG, "phone speech streaming on")
        stream
    }.onFailure { Log.w(TAG, "stream speaker failed: ${it.message}") }.getOrNull()

    /**
     * 拨号时就开始合成要说的句子(开场、来意、垫话),接通后交给通话([CascadeVoiceSession.adoptPrefetched])。
     * [ttsText] 是朗读前的改写,要和通话里一致。朗读没配好时为 null。
     */
    fun prefetcher(use: CallUse, scope: kotlinx.coroutines.CoroutineScope, ttsText: (String) -> String): SpeechPrefetch? {
        // 拨号时就把「听」的本机模型加载上,不压在接通后第一句话上
        listenRef(use)?.let { ref ->
            environment.stt.prewarm(ref)
            Log.i(TAG, "listen prewarm at dial: ${ref.modelId}")
        }
        return runCatching { if (speakRef(use) == null) null else SpeechPrefetch(speaker(use), ttsText, scope) }
            .onFailure { Log.w(TAG, "prefetch speaker failed: ${it.message}") }.getOrNull()
    }

    internal companion object {
        /** 双声道 PCM16 取左声道;单声道原样。 */
        internal fun monoPcm(bytes: ByteArray, channels: Int): ByteArray {
            if (channels <= 1) return bytes
            val frame = channels * 2
            val out = ByteArray(bytes.size / frame * 2)
            var o = 0
            var i = 0
            while (i + frame <= bytes.size) { out[o] = bytes[i]; out[o + 1] = bytes[i + 1]; o += 2; i += frame }
            return out
        }
        const val TAG = "MikaCascade"
        const val PHONE_SILENCE_MS = 700
        /** 见 [open] 里的说明;单测 UtterancePhoneLevelsTest 按实测电平验证。 */
        const val PHONE_MIN_START = 0.0008f
        const val PHONE_RELATIVE_KEEP = 0.05f
    }
}
